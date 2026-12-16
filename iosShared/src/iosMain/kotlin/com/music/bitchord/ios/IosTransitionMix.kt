package com.music.bitchord.ios

import com.music.bitchord.playback.TransitionFilter
import com.music.bitchord.playback.automix.TransitionBeatRepeat
import com.music.bitchord.playback.automix.TransitionCrush
import com.music.bitchord.playback.automix.TransitionEcho
import com.music.bitchord.playback.automix.TransitionFlanger
import com.music.bitchord.playback.automix.TransitionPhaser
import com.music.bitchord.playback.automix.TransitionReverb
import com.music.bitchord.playback.automix.TransitionRide
import com.music.bitchord.playback.automix.TransitionStereo
import com.music.bitchord.playback.automix.TransitionTexture
import com.music.bitchord.playback.automix.TransitionTextureEffect
import com.music.bitchord.playback.automix.TransitionVibrato
import com.music.bitchord.playback.smart.TransitionPlan
import com.music.bitchord.playback.smart.TransitionStyle
import com.music.bitchord.playback.smart.echoTailSeconds
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * One planned transition, mixed sample by sample: the desktop engine's blend (DesktopAudioEngine
 * `armIncomingBlend` and `blend`) on the shared effects, so a mix sounds the same on both.
 *
 * The planner's gains and filter rides over [fadeFrames]; then echo, a beat-roll, a reverb tail or
 * a texture on the outgoing side as the plan calls for, ringing out over the incoming track for
 * [totalFrames] in all. Stereo at [rate].
 */
internal class IosTransitionMix(val plan: TransitionPlan, private val rate: Int) {
    private val channels = 2
    val fadeFrames: Long = (plan.fadeSeconds * rate).toLong().coerceAtLeast(1)

    private val djStyle = plan.transitionStyle == TransitionStyle.DJ_BLEND || plan.transitionStyle == TransitionStyle.DJ_FILTER
    private val noEcho = plan.echoSeconds <= 0.0
    // The beat-roll and reverb tail are the subtler alternative to a planned echo: only on a smart
    // DJ transition the planner gave no echo to, and never stacked with one.
    private val beatRepeat = if (noEcho && djStyle && plan.beatSeconds > 0.0 && plan.transitionBeats >= 4) {
        val division = if (plan.beatSeconds < EIGHTH_NOTE_MAX_BEAT_SECONDS) 2.0 else 1.0
        TransitionBeatRepeat(rate, channels).also { it.configure(plan.beatSeconds / division) }
    } else {
        null
    }
    private val reverb = if (noEcho && djStyle) TransitionReverb(rate, channels).also { it.reset() } else null
    private val texture: TransitionTextureEffect? = if (noEcho && djStyle) newTexture(chooseTexture(plan)) else null
    private val echo = if (plan.echoSeconds > 0.0) TransitionEcho(rate, channels).also { it.configure(plan.echoSeconds) } else null

    val totalFrames: Long = fadeFrames +
        (echoTailSeconds(plan.echoSeconds) * rate).toLong() +
        (
            (if (beatRepeat != null) ROLL_TAIL_SECONDS else 0.0) +
                (if (reverb != null) REVERB_TAIL_SECONDS else 0.0) +
                (if (texture != null) TEXTURE_TAIL_SECONDS else 0.0)
            ).times(rate).toLong()

    private var done = 0L
    private var latched = false
    private val outgoingFilter = TransitionFilter().also { it.configure(channels, rate) }
    private val incomingFilter = TransitionFilter().also { it.configure(channels, rate) }
    private val gains = FloatArray(2)

    /** How far the fade is, 0 to 1 (past 1 in the effects' tail). */
    val progress: Float get() = done.toFloat() / fadeFrames
    val finished: Boolean get() = done >= totalFrames
    val remaining: Long get() = totalFrames - done

    /** Where the player shows the incoming track: the planner's handoff, halfway by default. */
    val handoffAt: Float = TransitionRide.handoffAt(plan)

    /**
     * Mixes [frames] of [leaving] (outgoing) and [arriving] (incoming), both interleaved stereo,
     * into [into].
     */
    fun mix(leaving: FloatArray, arriving: FloatArray, frames: Int, into: FloatArray) {
        var frame = 0
        while (frame < frames) {
            val p = done.toFloat() / fadeFrames
            val style = p.coerceIn(0f, 1f)
            TransitionRide.aim(plan, style, outgoingFilter, incomingFilter)
            outgoingFilter.advance()
            incomingFilter.advance()
            TransitionRide.gains(plan, style, gains)
            val out = gains[0]
            val inGain = gains[1]
            val outLevel = if (echo != null) TransitionRide.echoLevel(plan, p) else out
            // Equal-power gains sum past 1; the desktop's trim holds two peaks under 1.19.
            val trim = 1f / sqrt((outLevel + inGain).coerceAtLeast(1f))
            val stop = minOf(frames, frame + TransitionFilter.GLIDE_FRAMES)
            while (frame < stop) {
                for (channel in 0 until channels) {
                    val i = frame * channels + channel
                    var outgoing = outgoingFilter.filter(channel, leaving[i])
                    if (echo != null) {
                        val echoAt = TransitionRide.echoAt(plan)
                        val echoFrom = TransitionRide.echoFrom(plan)
                        if (p >= echoFrom) {
                            val send = if (p >= echoAt) 0f else ((p - echoFrom) / (echoAt - echoFrom)).coerceIn(0f, 1f)
                            val dry = 1f - ((p - echoAt) / TransitionRide.echoKill(plan)).coerceIn(0f, 1f)
                            outgoing = echo.process(outgoing, send, dry)
                        }
                    }
                    val incoming = incomingFilter.filter(channel, arriving[i])
                    // Post-fader sends on the outgoing side: they ring on once its dry has gone.
                    var fx = 0f
                    if (beatRepeat != null) {
                        if (p >= ROLL_START && !latched) {
                            beatRepeat.latch()
                            latched = true
                        }
                        val wet = beatRepeat.process(outgoing, 1f, 0f)
                        fx += wet * ((p - ROLL_START) / (1f - ROLL_START)).coerceIn(0f, 1f) * ROLL_SEND
                    }
                    if (reverb != null) {
                        val ramp = ((p - REVERB_START) / (1f - REVERB_START)).coerceIn(0f, 1f) * REVERB_SEND
                        if (ramp > 0f) fx += reverb.process(channel, outgoing) * ramp
                    }
                    if (texture != null) {
                        val ramp = ((p - TEXTURE_START) / (1f - TEXTURE_START)).coerceIn(0f, 1f) * TEXTURE_SEND
                        if (ramp > 0f) fx += texture.process(channel, outgoing) * ramp
                    }
                    into[i] = (outgoing * out + incoming * inGain + fx) * trim
                }
                frame++
                done++
            }
        }
    }

    private fun newTexture(kind: TransitionTexture): TransitionTextureEffect? = when (kind) {
        TransitionTexture.NONE -> null
        TransitionTexture.CRUSH -> TransitionCrush(rate, channels)
        TransitionTexture.PHASER -> TransitionPhaser(rate, channels)
        TransitionTexture.VIBRATO -> TransitionVibrato(rate, channels)
        TransitionTexture.STEREO -> TransitionStereo(rate, channels)
        TransitionTexture.FLANGER -> TransitionFlanger(rate, channels)
    }?.also { it.reset() }

    private companion object {
        const val EIGHTH_NOTE_MAX_BEAT_SECONDS = 0.4
        const val ROLL_START = 0.55f
        const val ROLL_SEND = 0.5f
        const val ROLL_TAIL_SECONDS = 0.9
        const val REVERB_TAIL_SECONDS = 1.4
        const val REVERB_START = 0.5f
        const val REVERB_SEND = 0.55f
        const val TEXTURE_START = 0.4f
        const val TEXTURE_SEND = 0.4f
        const val TEXTURE_TAIL_SECONDS = 0.6

        /**
         * One texture per transition, read from the pair (the desktop's choice): fast sparse material
         * the bit-crush, a tempo gap the phaser, slow sustained material the vibrato, two vocals the
         * stereo spread, otherwise the flanger.
         */
        fun chooseTexture(plan: TransitionPlan): TransitionTexture {
            val bpm = plan.outgoingBpm
            if (bpm <= 0.0) return TransitionTexture.FLANGER
            val gap = abs(plan.incomingBpm - plan.outgoingBpm)
            return when {
                plan.vocalOverlap >= 0.5 -> TransitionTexture.STEREO
                bpm >= 128.0 && plan.vocalOverlap <= 0.15 -> TransitionTexture.CRUSH
                gap > 4.0 -> TransitionTexture.PHASER
                bpm < 95.0 -> TransitionTexture.VIBRATO
                else -> TransitionTexture.FLANGER
            }
        }
    }
}
