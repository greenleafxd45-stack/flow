package io.github.aedev.flow.applock

import android.app.KeyguardManager
import android.content.Context
import android.os.SystemClock
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.aedev.flow.data.local.PlayerPreferences
import io.github.aedev.flow.data.profile.ActiveProfile
import io.github.aedev.flow.data.profile.ProfileRepository
import io.github.aedev.flow.data.profile.isLocked
import io.github.aedev.flow.di.ApplicationScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Whether Flow must ask for the phone's unlock before showing anything. It locks at the first start
 * of the process and after Flow has been away from the screen for the chosen time. PiP is not away:
 * the wait starts there, but only opening the full app can lock. Main thread only.
 *
 * A profile with a PIN of its own locks the same way, whether or not the app lock is on, and asks for
 * that PIN instead of the phone's unlock (see [ProfileLock]). Starting right after a switch to it that
 * just took its PIN does not ask twice.
 */
@Singleton
class AppLock
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val preferences: PlayerPreferences,
        private val profiles: dagger.Lazy<ProfileRepository>,
        @ApplicationScope private val scope: CoroutineScope,
    ) : DefaultLifecycleObserver {
        private val away = AwayClock()
        private var authenticating = false
        private var checkAfterAuthentication = false

        private val _settings = MutableStateFlow<AppLockSettings?>(null)
        val settings: StateFlow<AppLockSettings?> = _settings.asStateFlow()

        private val _locked = MutableStateFlow<Boolean?>(null)

        /** Null until the setting is first read, so nothing is shown or opened before then. */
        val locked: StateFlow<Boolean?> = _locked.asStateFlow()

        private val _profileLocked = MutableStateFlow(false)

        /** Whether the profile running now has a PIN of its own. */
        val profileLocked: StateFlow<Boolean> = _profileLocked.asStateFlow()

        fun install() {
            ProcessLifecycleOwner.get().lifecycle.addObserver(this)
            scope.launch(Dispatchers.Main.immediate) {
                val profileHasLock =
                    profiles
                        .get()
                        .state
                        .map { registry -> registry.profiles.firstOrNull { it.id == registry.activeId }?.isLocked == true }
                        .distinctUntilChanged()
                combine(preferences.appLockSettings, profileHasLock, ::Pair).collect { (current, profileHasPin) ->
                    val isFirstRead = _settings.value == null
                    _settings.value = current
                    _profileLocked.value = profileHasPin
                    when {
                        isFirstRead -> {
                            val needsProfilePin = profileHasPin && !spendLockPass()
                            _locked.value = (current.enabled && isDeviceSecure()) || needsProfilePin
                        }
                        !current.enabled && !profileHasPin -> unlock()
                    }
                }
            }
        }

        /** A switch that took the profile's PIN leaves a pass for this start; it is spent here, once. */
        private suspend fun spendLockPass(): Boolean {
            val running = ActiveProfile.get(context)
            return running.id.isNotBlank() && profiles.get().consumeLockPass(running.id)
        }

        /** The running profile's own PIN was entered, or its lock was reset with the phone's unlock. */
        fun unlockWithProfilePin() = unlock()

        /** The lock needs a PIN, pattern or password on the phone; without one there's nothing to ask for. */
        fun isDeviceSecure(): Boolean = context.getSystemService(KeyguardManager::class.java)?.isDeviceSecure == true

        suspend fun awaitUnlocked() {
            locked.first { it == false }
        }

        /** The phone's credential screen can be an activity of its own, and leaving for it is not leaving Flow. */
        fun beginAuthentication() {
            authenticating = true
        }

        fun endAuthentication(succeeded: Boolean) {
            authenticating = false
            val check = checkAfterAuthentication
            checkAfterAuthentication = false
            when {
                succeeded -> unlock()
                check -> lockIfAwayTooLong()
            }
        }

        /** A lock the phone can no longer ask for, because its screen lock was removed, gives way. */
        fun unlockIfDeviceInsecure() {
            if (!isDeviceSecure()) unlock()
        }

        fun onPictureInPictureChanged(isInPictureInPicture: Boolean) {
            if (isInPictureInPicture) away.left(now()) else lockIfAwayTooLong()
        }

        /** The flag lasts one trip out and back, so a prompt that never answers can't switch the lock off for good. */
        override fun onStart(owner: LifecycleOwner) {
            if (authenticating) {
                authenticating = false
                checkAfterAuthentication = true
            } else {
                lockIfAwayTooLong()
            }
        }

        override fun onStop(owner: LifecycleOwner) {
            away.left(now())
        }

        private fun lockIfAwayTooLong() {
            val current = _settings.value ?: return
            val awayTooLong = away.returned(now(), current.delayMinutes)
            val canAsk = (current.enabled && isDeviceSecure()) || _profileLocked.value
            if (awayTooLong && canAsk) _locked.value = true
        }

        private fun unlock() {
            away.reset()
            _locked.value = false
        }

        private fun now(): Long = SystemClock.elapsedRealtime()
    }
