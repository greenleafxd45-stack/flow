package io.github.aedev.flow.applock

import android.os.SystemClock
import io.github.aedev.flow.data.profile.ProfileRepository
import io.github.aedev.flow.data.profile.isLocked
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.inject.Inject
import javax.inject.Singleton

/** Salted PBKDF2 hashing for a profile's own PIN. Only the salt and the hash are ever stored. */
internal object ProfileLockCrypto {
    const val MIN_PIN = 4
    const val MAX_PIN = 12
    private const val ITERATIONS = 120_000
    private const val KEY_BITS = 256
    private const val SALT_BYTES = 16

    fun isValidPin(pin: String): Boolean = pin.length in MIN_PIN..MAX_PIN && pin.all { it in '0'..'9' }

    fun newSalt(): ByteArray = ByteArray(SALT_BYTES).also { SecureRandom().nextBytes(it) }

    fun hash(
        pin: String,
        salt: ByteArray,
    ): ByteArray {
        val spec = PBEKeySpec(pin.toCharArray(), salt, ITERATIONS, KEY_BITS)
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    fun encode(bytes: ByteArray): String = Base64.getEncoder().withoutPadding().encodeToString(bytes)

    fun matches(
        pin: String,
        saltBase64: String,
        hashBase64: String,
    ): Boolean =
        try {
            MessageDigest.isEqual(hash(pin, Base64.getDecoder().decode(saltBase64)), Base64.getDecoder().decode(hashBase64))
        } catch (e: IllegalArgumentException) {
            false
        }
}

/**
 * The PIN each profile can have of its own. A profile with a PIN asks for it when Flow opens as that
 * profile, and before anyone switches to it. Wrong guesses are slowed down: every fifth one in a row
 * makes the next tries wait, longer each time.
 */
@Singleton
class ProfileLock
    @Inject
    constructor(
        private val profiles: ProfileRepository,
    ) {
        sealed interface Attempt {
            /** The PIN is right, or the profile has no lock at all. */
            data object Unlocked : Attempt

            data class Wrong(
                val triesLeft: Int,
            ) : Attempt

            /** Too many wrong tries: nothing is checked for [seconds] more seconds. */
            data class Wait(
                val seconds: Int,
            ) : Attempt
        }

        private val failures = HashMap<String, Int>()
        private val waitingUntil = HashMap<String, Long>()

        suspend fun verify(
            profileId: String,
            pin: String,
        ): Attempt {
            val profile = profiles.profile(profileId)
            if (profile == null || !profile.isLocked) return Attempt.Unlocked
            val now = SystemClock.elapsedRealtime()
            val until = synchronized(this) { waitingUntil[profileId] ?: 0L }
            if (now < until) return Attempt.Wait(((until - now + 999) / 1000).toInt())
            val correct = withContext(Dispatchers.Default) { ProfileLockCrypto.matches(pin, profile.lockSalt, profile.lockHash) }
            if (correct) {
                synchronized(this) {
                    failures.remove(profileId)
                    waitingUntil.remove(profileId)
                }
                return Attempt.Unlocked
            }
            val misses = synchronized(this) { ((failures[profileId] ?: 0) + 1).also { failures[profileId] = it } }
            if (misses % TRIES_BEFORE_WAIT != 0) return Attempt.Wrong(TRIES_BEFORE_WAIT - misses % TRIES_BEFORE_WAIT)
            val round = misses / TRIES_BEFORE_WAIT
            val seconds = minOf(MAX_WAIT_SECONDS, BASE_WAIT_SECONDS shl minOf(round - 1, 6))
            synchronized(this) { waitingUntil[profileId] = SystemClock.elapsedRealtime() + seconds * 1000L }
            return Attempt.Wait(seconds)
        }

        /** Gives [profileId] the PIN [pin]; false when it isn't 4 to 12 digits. */
        suspend fun setPin(
            profileId: String,
            pin: String,
        ): Boolean {
            if (!ProfileLockCrypto.isValidPin(pin)) return false
            val salt = ProfileLockCrypto.newSalt()
            val hash = withContext(Dispatchers.Default) { ProfileLockCrypto.hash(pin, salt) }
            val saved = profiles.setLock(profileId, ProfileLockCrypto.encode(salt), ProfileLockCrypto.encode(hash))
            forget(profileId)
            return saved
        }

        suspend fun removeLock(profileId: String) {
            profiles.setLock(profileId, "", "")
            forget(profileId)
        }

        /** Call after [verify] said Unlocked and before switching to [profileId], so its first start doesn't ask again. */
        suspend fun grantPass(profileId: String) = profiles.grantLockPass(profileId)

        suspend fun consumePass(profileId: String): Boolean = profiles.consumeLockPass(profileId)

        private fun forget(profileId: String) =
            synchronized(this) {
                failures.remove(profileId)
                waitingUntil.remove(profileId)
            }

        companion object {
            const val MIN_PIN = ProfileLockCrypto.MIN_PIN
            const val MAX_PIN = ProfileLockCrypto.MAX_PIN
            private const val TRIES_BEFORE_WAIT = 5
            private const val BASE_WAIT_SECONDS = 30
            private const val MAX_WAIT_SECONDS = 15 * 60
        }
    }
