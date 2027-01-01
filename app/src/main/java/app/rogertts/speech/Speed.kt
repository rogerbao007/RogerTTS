package app.rogertts.voice

import sonic.Sonic

/**
 * Speeds speech up or down without changing its pitch (Sonic, the same algorithm
 * MultiTTS drives through SoundTouch). At 1.0 nothing is processed: the samples pass
 * straight through, bit for bit.
 */
class Speed(rate: Float, pitch: Float = 1f, sampleRate: Int = 44_100) {
    private val sonic: Sonic? = if (rate == 1f && pitch == 1f) null else Sonic(sampleRate, 1).apply {
        setSpeed(rate)
        setPitch(pitch)
    }
    private val out = ShortArray(BLOCK)

    /** Feeds [count] samples; whatever is ready comes out through [emit]. */
    fun feed(input: ShortArray, count: Int, emit: (ShortArray, Int) -> Unit) {
        val s = sonic ?: run { emit(input, count); return }
        s.writeShortToStream(input, count)
        drain(emit)
    }

    /** Ends the stream: the tail still held back comes out through [emit]. */
    fun flush(emit: (ShortArray, Int) -> Unit) {
        val s = sonic ?: return
        s.flushStream()
        drain(emit)
    }

    private fun drain(emit: (ShortArray, Int) -> Unit) {
        val s = sonic ?: return
        while (true) {
            val n = s.readShortFromStream(out, out.size)
            if (n <= 0) return
            emit(out, n)
        }
    }

    private companion object {
        const val BLOCK = 8192
    }
}
