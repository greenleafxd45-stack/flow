package io.github.aedev.flow.data.recommendation.pulse

import android.content.Context
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.Serializer
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import io.github.aedev.flow.data.local.playerPreferencesDataStore
import io.github.aedev.flow.data.model.Video
import io.github.aedev.flow.data.profile.ProfileFiles
import io.github.aedev.flow.data.profile.StoreScope
import io.github.aedev.flow.data.recommendation.FlowNeuroEngine
import io.github.aedev.flow.data.recommendation.InteractionType
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.InputStream
import java.io.OutputStream
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Pulse: the second recommendation algorithm, a switch away from Flow's own. It learns only from what the viewer
 * does: which videos they open and how fast, how long they stay, which channels they come back to, how quickly
 * they like. It keeps what it learns on the device, in the running profile's private folder.
 *
 * It re-orders the videos Home already loaded; it never fetches anything of its own. A topic seen on one day
 * counts for little and fades in days; only topics that return on several days become lasting interests (see
 * [PulseTopic]). Channels the viewer used to watch and has not seen for a while are brought back, and small and
 * medium channels that fit the viewer's interests are lifted instead of leaving the feed to the biggest ones.
 */
class PulseEngine private constructor(
    context: Context,
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mutex = Mutex()
    private val loaded = CompletableDeferred<Unit>()
    private var state = PulseState()
    private var saveJob: Job? = null

    // Session memory: when a card appeared, when a video was opened, how often a video was shown.
    private val shownAt = LinkedHashMap<String, Long>()
    private val clickedAt = LinkedHashMap<String, Long>()
    private val timesShown = LinkedHashMap<String, Int>()

    private val store: DataStore<PulseState> by lazy {
        DataStoreFactory.create(
            serializer = PulseSerializer,
            produceFile = { ProfileFiles.dataStore(appContext, StoreScope.PROFILE_PRIVATE, "flow_pulse_v1.json") },
            scope = scope,
        )
    }

    /** Whether Home is ordered by Pulse. Off by default. */
    val enabled: Flow<Boolean> =
        appContext.playerPreferencesDataStore.data
            .map { it[ENABLED] ?: false }
            .distinctUntilChanged()

    suspend fun setEnabled(on: Boolean) {
        appContext.playerPreferencesDataStore.edit { it[ENABLED] = on }
    }

    init {
        scope.launch {
            state = runCatching { store.data.first() }.getOrDefault(PulseState())
            loaded.complete(Unit)
        }
    }

    /** These cards were shown. Remembered only to time a click and to tell a video the viewer keeps passing by. */
    fun onShown(ids: List<String>) {
        if (ids.isEmpty()) return
        val now = System.currentTimeMillis()
        synchronized(shownAt) {
            ids.forEach { id ->
                if (!shownAt.containsKey(id)) shownAt[id] = now
                timesShown[id] = (timesShown[id] ?: 0) + 1
            }
            trim(shownAt)
            trim(timesShown)
        }
    }

    /** Learns from [type] on [video]; [percentWatched] is 0 to 1 for a watch. Called only while Flow is learning. */
    fun onInteraction(
        video: Video,
        type: InteractionType,
        percentWatched: Float,
    ) {
        if (video.channelId.isBlank()) return
        scope.launch {
            loaded.await()
            val now = System.currentTimeMillis()
            val fraction = percentWatched.toDouble().coerceIn(0.0, 1.0)
            val minutes = if (video.duration > 0) video.duration * fraction / 60.0 else 0.0
            val appeared = synchronized(shownAt) { shownAt[video.id] }
            val opened = synchronized(clickedAt) { clickedAt[video.id] }
            val instant = type == InteractionType.CLICK && appeared != null && now - appeared <= PulseTuning.INSTANT_CLICK_MS
            val fast = type == InteractionType.LIKED && opened != null && now - opened <= PulseTuning.FAST_LIKE_MS
            if (type == InteractionType.CLICK) {
                synchronized(clickedAt) {
                    clickedAt[video.id] = now
                    trim(clickedAt)
                }
            }
            val signal = type.toSignal()
            var strength = interactionSignal(signal, fraction, minutes, instant, fast)
            if (video.isShort) strength *= 0.3
            mutex.withLock {
                state = learn(state, video, signal, strength, fraction, instant, fast, now)
            }
            scheduleSave()
        }
    }

    /**
     * Gives Home its Pulse order. Cards already placed keep their place, so the feed never jumps under the
     * viewer's thumb; only videos that are new since the last call are ranked, and they are added below.
     */
    suspend fun extend(
        feed: PulseFeed,
        incoming: List<Video>,
    ): PulseFeed = withContext(Dispatchers.Default) { extendOffMain(feed, incoming) }

    private suspend fun extendOffMain(
        feed: PulseFeed,
        incoming: List<Video>,
    ): PulseFeed {
        loaded.await()
        val now = System.currentTimeMillis()
        val byId = incoming.associateBy { it.id }
        val kept = feed.videos.mapNotNull { byId[it.id] }
        val keptIds = kept.mapTo(HashSet()) { it.id }
        val fresh = incoming.filter { it.id !in keptIds }
        val keptReasons = feed.reasons.filterKeys { it in keptIds }
        if (fresh.isEmpty()) return PulseFeed(kept, keptReasons)
        val snapshot = mutex.withLock { state }
        val shown = synchronized(shownAt) { HashMap(timesShown) }
        val scored =
            fresh.map { video ->
                val keys = keysOf(video.title)
                pulseScore(video, keys, snapshot, now, shown[video.id] ?: 0) { key -> FlowNeuroEngine.specificity(key) }
            }
        val ordered = spreadOut(scored.sortedByDescending { it.score }, kept.takeLast(PulseTuning.WINDOW)) { video ->
            tierOf(video, snapshot.channels[video.channelId])
        }
        return PulseFeed(
            videos = kept + ordered.map { it.video },
            reasons = keptReasons + ordered.associate { it.video.id to it.reason },
        )
    }

    /** Forgets everything Pulse learned in this profile. */
    suspend fun reset() {
        loaded.await()
        mutex.withLock { state = PulseState() }
        scheduleSave()
    }

    private fun learn(
        current: PulseState,
        video: Video,
        signal: PulseSignal,
        strength: Double,
        fraction: Double,
        instant: Boolean,
        fast: Boolean,
        now: Long,
    ): PulseState {
        val today = now / PulseTuning.DAY_MS
        val keys = keysOf(video.title).distinct().take(12)
        val share = if (keys.isEmpty()) 0.0 else strength / sqrt(keys.size.toDouble())
        val topics = HashMap(current.topics)
        keys.forEach { key ->
            val weight = FlowNeuroEngine.specificity(key).coerceIn(0.2, 1.0)
            topics[key] = (topics[key] ?: PulseTopic()).learn(share * weight, now)
        }
        val before = current.channels[video.channelId] ?: PulseChannel(name = video.channelName, firstSeen = now)
        val positive = strength > 0
        val after =
            before.copy(
                name = video.channelName.ifBlank { before.name },
                clicks = before.clicks + if (signal == PulseSignal.CLICK) 1 else 0,
                instantClicks = before.instantClicks + if (instant) 1 else 0,
                watches = before.watches + if (signal == PulseSignal.WATCH) 1 else 0,
                watchFraction = before.watchFraction + if (signal == PulseSignal.WATCH) fraction else 0.0,
                watchSeconds = before.watchSeconds + if (signal == PulseSignal.WATCH) video.duration * fraction else 0.0,
                likes = before.likes + if (signal == PulseSignal.LIKE || signal == PulseSignal.SAVE) 1 else 0,
                fastLikes = before.fastLikes + if (fast) 1 else 0,
                skips = before.skips + if (signal == PulseSignal.SKIP || signal == PulseSignal.DISLIKE) 1 else 0,
                lastSeen = now,
                activeDays = before.activeDays + if (positive && before.lastActiveDay != today) 1 else 0,
                lastActiveDay = if (positive) today else before.lastActiveDay,
                viewsEma =
                    if (video.viewCount <= 0) {
                        before.viewsEma
                    } else if (before.viewsEma <= 0) {
                        video.viewCount.toDouble()
                    } else {
                        0.7 * before.viewsEma + 0.3 * video.viewCount
                    },
            )
        val channels = HashMap(current.channels)
        channels[video.channelId] = after
        return prune(PulseState(channels, topics), now)
    }

    private fun prune(
        current: PulseState,
        now: Long,
    ): PulseState {
        val channels =
            if (current.channels.size <= PulseTuning.MAX_CHANNELS) {
                current.channels
            } else {
                current.channels.entries
                    .sortedByDescending { max(it.value.engagement(), 0.0) + it.value.lastSeen / 1e13 }
                    .take(PulseTuning.MAX_CHANNELS)
                    .associate { it.key to it.value }
            }
        val topics =
            if (current.topics.size <= PulseTuning.MAX_TOPICS) {
                current.topics
            } else {
                current.topics.entries
                    .sortedByDescending { kotlin.math.abs(it.value.effective(now)) }
                    .take(PulseTuning.MAX_TOPICS)
                    .associate { it.key to it.value }
            }
        return PulseState(channels, topics)
    }

    private fun scheduleSave() {
        saveJob?.cancel()
        saveJob =
            scope.launch {
                delay(SAVE_DELAY_MS)
                val snapshot = mutex.withLock { state }
                runCatching { store.updateData { snapshot } }.onFailure { Log.w(TAG, "Could not save Pulse", it) }
            }
    }

    private fun keysOf(title: String): List<String> =
        FlowNeuroEngine.keysFor(title).ifEmpty {
            title
                .lowercase()
                .split(Regex("[^\\p{L}\\p{N}]+"))
                .filter { it.length >= 4 }
        }

    private fun InteractionType.toSignal(): PulseSignal =
        when (this) {
            InteractionType.CLICK -> PulseSignal.CLICK
            InteractionType.WATCHED -> PulseSignal.WATCH
            InteractionType.LIKED -> PulseSignal.LIKE
            InteractionType.SAVED -> PulseSignal.SAVE
            InteractionType.SKIPPED -> PulseSignal.SKIP
            InteractionType.DISLIKED -> PulseSignal.DISLIKE
        }

    private fun <V> trim(map: LinkedHashMap<String, V>) {
        while (map.size > SESSION_MEMORY) map.remove(map.keys.first())
    }

    private object PulseSerializer : Serializer<PulseState> {
        private val json = Json { ignoreUnknownKeys = true }
        override val defaultValue = PulseState()

        override suspend fun readFrom(input: InputStream): PulseState =
            try {
                val text = input.bufferedReader().readText()
                if (text.isBlank()) defaultValue else json.decodeFromString(PulseState.serializer(), text)
            } catch (e: Exception) {
                Log.e(TAG, "Could not read Pulse, starting fresh", e)
                defaultValue
            }

        override suspend fun writeTo(
            t: PulseState,
            output: OutputStream,
        ) {
            output.write(json.encodeToString(PulseState.serializer(), t).toByteArray())
        }
    }

    companion object {
        private const val TAG = "PulseEngine"
        private const val SAVE_DELAY_MS = 3_000L
        private const val SESSION_MEMORY = 600
        private val ENABLED = booleanPreferencesKey("pulse_enabled")

        @Volatile
        private var instance: PulseEngine? = null

        fun get(context: Context): PulseEngine =
            instance ?: synchronized(this) {
                instance ?: PulseEngine(context).also { instance = it }
            }
    }
}

