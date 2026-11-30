package app.genkan.feedback

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Genkan's own UI sounds, made in code: short sine tones with quick attacks and soft decays, so
 * nothing third-party ships and each cue is a few milliseconds of 16-bit mono. Quiet by design:
 * the loudest peak is [PEAK] of full scale.
 */
object UiSounds {
    const val RATE = 44_100
    const val PEAK = 0.35

    /** One tone of a cue: its frequency, length, and how fast it fades. */
    private data class Tone(val hz: Double, val ms: Int, val decay: Double, val startMs: Int = 0)

    private fun tones(cue: Cue): List<Tone> = when (cue) {
        Cue.MOVE -> listOf(Tone(2_400.0, 18, 220.0))
        Cue.CONSOLE -> listOf(Tone(880.0, 45, 60.0), Tone(1_320.0, 45, 60.0, 30))
        Cue.END -> listOf(Tone(140.0, 60, 45.0))
        Cue.SELECT -> listOf(Tone(988.0, 60, 40.0), Tone(1_480.0, 80, 35.0, 45))
        Cue.BACK -> listOf(Tone(1_200.0, 40, 70.0), Tone(800.0, 50, 60.0, 25))
        Cue.OPEN -> listOf(Tone(660.0, 70, 40.0), Tone(990.0, 70, 40.0, 20))
        Cue.CLOSE -> listOf(Tone(990.0, 50, 60.0), Tone(660.0, 60, 55.0, 20))
        Cue.FAVOURITE_ON -> listOf(Tone(1_319.0, 90, 30.0), Tone(1_976.0, 120, 25.0, 60))
        Cue.FAVOURITE_OFF -> listOf(Tone(1_319.0, 70, 45.0), Tone(988.0, 90, 40.0, 50))
        Cue.DOWNLOAD_START -> listOf(Tone(740.0, 60, 45.0))
        Cue.DOWNLOAD_DONE -> listOf(Tone(784.0, 80, 30.0), Tone(1_175.0, 80, 30.0, 70), Tone(1_568.0, 140, 22.0, 140))
        Cue.ERROR -> listOf(Tone(220.0, 90, 30.0), Tone(196.0, 120, 28.0, 70))
    }

    /** [cue]'s samples: the tones mixed, a 2 ms attack each, scaled so the loudest is [PEAK]. */
    fun samples(cue: Cue): ShortArray {
        val parts = tones(cue)
        val total = parts.maxOf { it.startMs + it.ms } * RATE / 1000
        val mix = DoubleArray(total)
        for (tone in parts) {
            val start = tone.startMs * RATE / 1000
            val length = tone.ms * RATE / 1000
            val attack = 2 * RATE / 1000
            for (i in 0 until length) {
                val t = i.toDouble() / RATE
                val envelope = (i.toDouble() / attack).coerceAtMost(1.0) * exp(-tone.decay * t)
                mix[start + i] += sin(2 * PI * tone.hz * t) * envelope
            }
        }
        val loudest = mix.maxOf { kotlin.math.abs(it) }.takeIf { it > 0 } ?: 1.0
        return ShortArray(total) { (mix[it] / loudest * PEAK * Short.MAX_VALUE).roundToInt().toShort() }
    }

    /** [samples] as a WAV file (16-bit PCM, mono, [RATE]), for SoundPool. */
    fun wav(samples: ShortArray): ByteArray {
        val data = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        samples.forEach { data.putShort(it) }
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(36 + samples.size * 2); put("WAVE".toByteArray())
            put("fmt ".toByteArray()); putInt(16); putShort(1); putShort(1); putInt(RATE); putInt(RATE * 2); putShort(2); putShort(16)
            put("data".toByteArray()); putInt(samples.size * 2)
        }
        return ByteArrayOutputStream().apply { write(header.array()); write(data.array()) }.toByteArray()
    }
}
