package io.github.aedev.flow.data.recommendation.pulse

import io.github.aedev.flow.data.model.Video
import kotlinx.serialization.Serializable
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.math.tanh

/** Why Pulse put a video on Home. Each reason has its own card colour. */
enum class PulseReason { INTEREST, CHANNEL, REDISCOVER, SMALL_CREATOR, EXPLORE }

/** Home as Pulse ordered it: [videos] in order, and why each one is there. */
data class PulseFeed(
    val videos: List<Video> = emptyList(),
    val reasons: Map<String, PulseReason> = emptyMap(),
)

enum class PulseTier { SMALL, MID, BIG }

/** What Pulse has learned about one channel from how the viewer treats its videos. */
@Serializable
data class PulseChannel(
    val name: String = "",
    val clicks: Int = 0,
    /** Clicks within a few seconds of the card appearing: the viewer knew this channel on sight. */
    val instantClicks: Int = 0,
    val watches: Int = 0,
    val watchFraction: Double = 0.0,
    val watchSeconds: Double = 0.0,
    val likes: Int = 0,
    /** Likes within a minute of opening the video. */
    val fastLikes: Int = 0,
    val skips: Int = 0,
    val firstSeen: Long = 0L,
    val lastSeen: Long = 0L,
    /** Calendar days on which the viewer did something good with this channel; how regular it is. */
    val activeDays: Int = 0,
    val lastActiveDay: Long = -1L,
    /** Smoothed view count of this channel's videos the viewer met: a stand-in for size, since lists carry no subscriber counts. */
    val viewsEma: Double = 0.0,
)

/**
 * One interest. [weight] is what was learned as of [updated]. A topic met on one day only is trusted a quarter as
 * much and forgotten within days; it earns its full weight and a long memory by coming back on more days.
 */
@Serializable
data class PulseTopic(
    val weight: Double = 0.0,
    val updated: Long = 0L,
    val days: Int = 0,
    val lastDay: Long = -1L,
    /** How much was added today; capped, so a binge on one topic can't swamp the profile. */
    val dayGain: Double = 0.0,
)

@Serializable
data class PulseState(
    val channels: Map<String, PulseChannel> = emptyMap(),
    val topics: Map<String, PulseTopic> = emptyMap(),
)

internal object PulseTuning {
    const val DAY_MS = 86_400_000L
    const val INSTANT_CLICK_MS = 4_000L
    const val FAST_LIKE_MS = 60_000L

    /** The most one topic can gain in a calendar day, however many videos were watched. */
    const val TOPIC_DAILY_CAP = 1.5
    const val MAX_CHANNELS = 800
    const val MAX_TOPICS = 1_500
    const val SMALL_VIEWS = 50_000L
    const val MID_VIEWS = 500_000L

    /** How many cards back the spreading rules look. */
    const val WINDOW = 6
}

internal fun halfLifeDays(days: Int): Double =
    when {
        days >= 3 -> 45.0
        days == 2 -> 14.0
        else -> 2.5
    }

/** How far a topic is trusted by how many separate days it has been met on: 0.25, 0.625, then 1. */
internal fun stability(days: Int): Double = (0.25 + 0.375 * (days - 1)).coerceIn(0.25, 1.0)

private fun decayed(
    topic: PulseTopic,
    now: Long,
): Double {
    val elapsed = max(0L, now - topic.updated).toDouble() / PulseTuning.DAY_MS
    return topic.weight * 0.5.pow(elapsed / halfLifeDays(topic.days))
}

/** What a topic counts for in ranking right now: decayed, and held back while it is only a one-day interest. */
internal fun PulseTopic.effective(now: Long): Double {
    val value = decayed(this, now)
    return if (value > 0) value * stability(max(days, 1)) else value
}

internal fun PulseTopic.learn(
    gain: Double,
    now: Long,
): PulseTopic {
    val today = now / PulseTuning.DAY_MS
    val base = decayed(this, now)
    val sameDay = lastDay == today
    val spent = if (sameDay) dayGain else 0.0
    val applied = if (gain > 0) min(gain, max(0.0, PulseTuning.TOPIC_DAILY_CAP - spent)) else gain
    val grows = gain > 0 && applied > 0
    return PulseTopic(
        weight = (base + applied).coerceIn(-3.0, 6.0),
        updated = now,
        days = if (grows && !sameDay) days + 1 else days,
        lastDay = if (grows) today else lastDay,
        dayGain = if (gain > 0) spent + applied else if (sameDay) dayGain else 0.0,
    )
}

internal fun PulseChannel.engagement(): Double =
    clicks * 0.5 + instantClicks * 0.8 + watchFraction * 1.5 + likes * 1.5 + fastLikes * 1.0 +
        sqrt(watchSeconds / 600.0) - skips * 0.8

internal fun tierOf(
    video: Video,
    channel: PulseChannel?,
): PulseTier {
    val views = channel?.viewsEma?.takeIf { it > 0 } ?: video.viewCount.toDouble()
    return when {
        views >= PulseTuning.MID_VIEWS -> PulseTier.BIG
        views >= PulseTuning.SMALL_VIEWS -> PulseTier.MID
        else -> PulseTier.SMALL
    }
}

internal data class PulseScored(
    val video: Video,
    val score: Double,
    val reason: PulseReason,
    val tier: PulseTier,
    /** The topic that fits this video best, so a run of one topic can be broken up. */
    val cluster: String?,
)

/**
 * Scores [video] from what the viewer did, not from what YouTube pushes: how well its words match interests that
 * have lasted, how the viewer treats its channel, whether the channel is one they left behind, and a lift for
 * small and medium channels that already fit. [keys] are the video's topic keys; [specificity] says how telling a key is.
 */
internal fun pulseScore(
    video: Video,
    keys: List<String>,
    state: PulseState,
    now: Long,
    timesShown: Int,
    specificity: (String) -> Double,
): PulseScored {
    var topicSum = 0.0
    var bestValue = 0.0
    var cluster: String? = null
    for (key in keys) {
        val topic = state.topics[key] ?: continue
        val value = topic.effective(now) * specificity(key).coerceIn(0.2, 1.0)
        topicSum += value
        if (value > bestValue) {
            bestValue = value
            cluster = key
        }
    }
    val topic = tanh(topicSum / 2.0)
    val channelState = state.channels[video.channelId]
    val channel =
        channelState?.let { tanh(it.engagement() / 6.0) * (0.5 + 0.5 * min(1.0, it.activeDays / 4.0)) } ?: 0.0
    val daysAway = channelState?.let { max(0L, now - it.lastSeen).toDouble() / PulseTuning.DAY_MS } ?: 0.0
    val rediscover =
        if (channelState != null && channel > 0.25 && channelState.activeDays >= 2 && daysAway >= 10) {
            0.5 * min(1.0, daysAway / 30.0) * channel
        } else {
            0.0
        }
    val tier = tierOf(video, channelState)
    val relevance = max(0.0, topic) + max(0.0, channel)
    val lift =
        when (tier) {
            PulseTier.SMALL -> 0.30
            PulseTier.MID -> 0.15
            PulseTier.BIG -> 0.0
        } * (0.35 + min(1.0, relevance))
    val unknown = channelState == null || channelState.clicks + channelState.watches + channelState.likes == 0
    val explore = if (unknown) 0.25 * (0.3 + max(0.0, topic)) else 0.0
    val seen = 0.25 * min(2, timesShown)
    val jitter = (video.id.hashCode().toLong() and 0xFFFF).toDouble() / 0xFFFF * 0.02
    val score = topic + 0.9 * channel + rediscover + lift + explore - seen + jitter

    val parts =
        listOf(
            PulseReason.INTEREST to topic,
            PulseReason.CHANNEL to 0.9 * channel,
            PulseReason.REDISCOVER to rediscover,
            PulseReason.SMALL_CREATOR to if (tier == PulseTier.BIG) 0.0 else lift,
            PulseReason.EXPLORE to explore,
        )
    val reason = parts.maxByOrNull { it.second }?.takeIf { it.second > 0.0 }?.first ?: PulseReason.EXPLORE
    return PulseScored(video, score, reason, tier, cluster)
}

/**
 * Orders [scored] best first while spreading it out: no run of one channel, no run of one topic, and no more than
 * three big channels in any six cards. [tail] is what already sits above, so a new page continues the rhythm.
 */
internal fun spreadOut(
    scored: List<PulseScored>,
    tail: List<Video>,
    tierOf: (Video) -> PulseTier,
): List<PulseScored> {
    val remaining = scored.toMutableList()
    val out = ArrayList<PulseScored>(scored.size)
    val channels = ArrayDeque(tail.map { it.channelId })
    val tiers = ArrayDeque(tail.map(tierOf))
    val clusters = ArrayDeque<String?>()
    repeat(tail.size) { clusters.addLast(null) }
    while (channels.size > PulseTuning.WINDOW) {
        channels.removeFirst()
        tiers.removeFirst()
        clusters.removeFirst()
    }
    while (remaining.isNotEmpty()) {
        var bestIndex = 0
        var best = Double.NEGATIVE_INFINITY
        for ((index, candidate) in remaining.withIndex()) {
            var adjusted = candidate.score
            adjusted -= 0.45 * channels.count { it == candidate.video.channelId }
            if (candidate.cluster != null) adjusted -= 0.25 * clusters.count { it == candidate.cluster }
            if (candidate.tier == PulseTier.BIG && tiers.count { it == PulseTier.BIG } >= 3) adjusted -= 0.3
            if (adjusted > best) {
                best = adjusted
                bestIndex = index
            }
        }
        val picked = remaining.removeAt(bestIndex)
        out += picked
        channels.addLast(picked.video.channelId)
        tiers.addLast(picked.tier)
        clusters.addLast(picked.cluster)
        if (channels.size > PulseTuning.WINDOW) {
            channels.removeFirst()
            tiers.removeFirst()
            clusters.removeFirst()
        }
    }
    return out
}

/** How strongly one interaction teaches, before it is shared out over the video's topics. */
internal fun interactionSignal(
    kind: PulseSignal,
    fraction: Double,
    minutes: Double,
    instantClick: Boolean,
    fastLike: Boolean,
): Double =
    when (kind) {
        PulseSignal.CLICK -> 0.4 + if (instantClick) 0.4 else 0.0
        PulseSignal.WATCH -> 1.2 * fraction + 0.8 * ln(1.0 + minutes) / ln(61.0)
        PulseSignal.LIKE -> 1.5 + if (fastLike) 1.0 else 0.0
        PulseSignal.SAVE -> 1.2
        PulseSignal.SKIP -> -0.6
        PulseSignal.DISLIKE -> -2.0
    }

internal enum class PulseSignal { CLICK, WATCH, LIKE, SAVE, SKIP, DISLIKE }

