package fr.tvluncher.launcher.fire

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.tanh
import kotlin.random.Random

/**
 * A wood fire, synthesised live: a soft low roar, irregular crackles that
 * sometimes come in bursts, and now and then a louder pop with a low thump.
 *
 * Generated rather than played from a file so it never loops audibly, costs no
 * APK space, and stops instantly. One small thread fills a streaming AudioTrack;
 * at 22 kHz mono that is a few percent of one core on a TV box.
 * scripts/fire/crackle.py is the reference version used to tune it.
 */
class FireSound {

    @Volatile
    private var running = false
    private var thread: Thread? = null

    /** 0..1, applied to the track; the crackle is meant to sit under speech. */
    @Volatile
    var volume = DEFAULT_VOLUME

    fun start() {
        if (running) return
        running = true
        thread = Thread({ run() }, "FireSound").apply {
            priority = Thread.NORM_PRIORITY
            start()
        }
    }

    fun stop() {
        running = false
        thread?.interrupt()
        thread = null
    }

    private fun run() {
        val minBuffer = AudioTrack.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT,
        )
        val track = try {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build()
                )
                .setBufferSizeInBytes(maxOf(minBuffer, CHUNK * 2 * 4))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        } catch (e: Exception) {
            Log.w(TAG, "No audio track", e)
            running = false
            return
        }

        val synth = Synth()
        val buffer = ShortArray(CHUNK)
        try {
            track.play()
            var applied = -1f
            while (running) {
                if (applied != volume) {
                    applied = volume
                    track.setVolume(applied)
                }
                for (i in buffer.indices) buffer[i] = (synth.sample() * Short.MAX_VALUE).toInt().toShort()
                if (track.write(buffer, 0, buffer.size) < 0) break
            }
        } catch (e: Exception) {
            Log.w(TAG, "Fire sound stopped", e)
        } finally {
            runCatching { track.pause(); track.flush() }
            track.release()
        }
    }

    /** The algorithm of scripts/fire/crackle.py, with a fixed voice pool instead of a list. */
    private class Synth {
        private val random = Random(System.nanoTime())
        private var brown = 0.0
        private var lowPass = 0.0
        private var previous = 0.0
        private var hpPrevious = 0.0
        private var time = 0.0
        private var gust = 0.6
        private var gustTarget = 0.6
        private var burst = 0.0

        // Fixed pool of voices: no allocation on the audio thread.
        private val amp = DoubleArray(VOICES)
        private val decay = DoubleArray(VOICES)
        private val isPop = BooleanArray(VOICES)
        private val phase = DoubleArray(VOICES)
        private val freq = DoubleArray(VOICES)
        private val thump = DoubleArray(VOICES)
        private val thumpDecay = exp(-1.0 / (SAMPLE_RATE * 0.04))

        private fun white() = random.nextDouble() * 2 - 1

        private fun voice(a: Double, tauSeconds: Double, pop: Boolean) {
            // Reuse the quietest slot.
            var slot = 0
            for (i in 1 until VOICES) if (amp[i] + thump[i] < amp[slot] + thump[slot]) slot = i
            amp[slot] = a
            decay[slot] = exp(-1.0 / (SAMPLE_RATE * tauSeconds))
            isPop[slot] = pop
            phase[slot] = 0.0
            freq[slot] = 90 + 80 * random.nextDouble()
            thump[slot] = if (pop) 0.35 else 0.0
        }

        fun sample(): Float {
            val w = white()
            brown = brown * 0.996 + w * 0.03
            lowPass += (brown - lowPass) * 0.08
            time += 1.0 / SAMPLE_RATE
            if (random.nextDouble() < 1.0 / SAMPLE_RATE) gustTarget = 0.45 + random.nextDouble() * 0.5
            gust += (gustTarget - gust) * 0.00004
            val roar = lowPass * 0.32 * gust * (0.85 + 0.15 * sin(time * 2.1))
            val hiss = (w - previous) * 0.012
            previous = w

            val rate = 7.0 + burst * 90.0
            burst *= 0.9996
            if (random.nextDouble() < rate / SAMPLE_RATE) {
                voice(0.04 + 0.55 * random.nextDouble().pow(3.2), 0.0008 + 0.004 * random.nextDouble(), pop = false)
                if (random.nextDouble() < 0.08) burst = 1.0
            }
            if (random.nextDouble() < 0.35 / SAMPLE_RATE) {
                voice(0.5 + 0.4 * random.nextDouble(), 0.003, pop = true)
            }

            var out = roar + hiss
            for (i in 0 until VOICES) {
                if (amp[i] < 0.002 && thump[i] < 0.002) continue
                val hp = white() - hpPrevious
                var s = amp[i] * hp * 0.5
                if (isPop[i]) {
                    phase[i] += 2 * PI * freq[i] / SAMPLE_RATE
                    s += thump[i] * sin(phase[i])
                    thump[i] *= thumpDecay
                }
                out += s
                amp[i] *= decay[i]
            }
            hpPrevious = white()
            return (tanh(out * 1.4) * 0.8).toFloat()
        }
    }

    private companion object {
        const val TAG = "FireSound"
        const val SAMPLE_RATE = 22_050
        const val CHUNK = 1_024
        const val VOICES = 12
        const val DEFAULT_VOLUME = 0.55f
    }
}
