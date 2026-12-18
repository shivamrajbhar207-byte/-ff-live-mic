package com.fflivemic.app

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator

/** Alerts when live viewer/like totals cross configured milestones. */
class StreamMilestoneAlerts(
    context: Context,
    private val onAlert: (String) -> Unit
) {
    private val appContext = context.applicationContext
    private val vibrator = appContext.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    private var enabled = false
    private var previousViewers: Long? = null
    private var previousLikes: Long? = null
    private var previousSubscribers: Long? = null
    private var toneGenerator: ToneGenerator? = null

    fun setEnabled(value: Boolean) {
        enabled = value
        if (!value) reset()
    }

    /** First sample is only a baseline; it does not create a false milestone alert. */
    fun reset() {
        previousViewers = null
        previousLikes = null
        previousSubscribers = null
    }

    fun onStats(viewers: Long?, likes: Long?, subscribers: Long? = null) {
        if (!enabled) {
            previousViewers = viewers
            previousLikes = likes
            previousSubscribers = subscribers
            return
        }

        val viewerMilestone = crossed(previousViewers, viewers, VIEWER_STEP)
        val likeMilestone = crossed(previousLikes, likes, LIKE_STEP)
        val subscriberIncrease = if (previousSubscribers != null && subscribers != null && subscribers > previousSubscribers!!) {
            subscribers - previousSubscribers!!
        } else 0L
        previousViewers = viewers
        previousLikes = likes
        previousSubscribers = subscribers

        if (subscriberIncrease > 0L) {
            fire("🎉 नए Subscriber! कुल Subscribers: $subscribers (+$subscriberIncrease)")
        }
        if (viewerMilestone != null) {
            fire("🎉 ${viewerMilestone} लाइव दर्शक पूरे हुए!")
        }
        if (likeMilestone != null) {
            fire("👍 ${likeMilestone} लाइक पूरे हुए!")
        }
    }

    private fun crossed(previous: Long?, current: Long?, step: Long): Long? {
        if (previous == null || current == null || current <= previous || step <= 0L) return null
        val before = previous / step
        val after = current / step
        return if (after > before) after * step else null
    }

    private fun fire(message: String) {
        onAlert(message)
        try {
            val tone = toneGenerator ?: ToneGenerator(AudioManager.STREAM_NOTIFICATION, 70)
                .also { toneGenerator = it }
            tone.startTone(ToneGenerator.TONE_PROP_ACK, 220)
        } catch (_: Exception) { }
        try {
            vibrator?.let {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    it.vibrate(VibrationEffect.createOneShot(180L, VibrationEffect.DEFAULT_AMPLITUDE))
                } else {
                    @Suppress("DEPRECATION")
                    it.vibrate(180L)
                }
            }
        } catch (_: Exception) { }
    }

    fun shutdown() {
        try { toneGenerator?.release() } catch (_: Exception) { }
        toneGenerator = null
    }

    companion object {
        private const val VIEWER_STEP = 10L
        private const val LIKE_STEP = 100L
    }
}
