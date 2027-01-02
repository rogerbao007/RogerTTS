package app.rogertts.speech

/** Receives 16-bit mono PCM at [NativeTts.SAMPLE_RATE] as the model produces it. Return false to stop. */
fun interface PcmSink {
    fun onPcm(pcm: ShortArray, count: Int): Boolean
}

/**
 * The quiet a passage opens with, in the model's 15 Hz frames: the silence the model is
 * given to start from (its "silence prefill"), kept in the sound. The model itself ends a
 * passage with barely 0.3 s of quiet and starts the next after about 0.25 s, while it
 * pauses 0.5-0.7 s between sentences inside one (measured 2026-12). Narration leaves a
 * paragraph break longer than a sentence break, about a second (Adobe's default pause,
 * Google Play Books' 0.5-2 s range), so a passage that opens a paragraph starts with ten
 * frames, and one that continues a paragraph with the model's default three, which
 * brings the break to a sentence's length. NONE: the default three, dropped, as the
 * official server does, for a piece joined onto the one before it.
 */
enum class Lead(val frames: Int) {
    NONE(0),
    SENTENCE(3),
    PARAGRAPH(10),
}

/**
 * ZONOS3-Mini through Zyphra's own runtime (app/src/main/cpp/tts_jni.cpp). One handle is
 * one loaded model; it speaks one passage at a time.
 */
internal object NativeTts {
    const val SAMPLE_RATE = 44_100
    const val STATUS_OK = 0
    const val STATUS_CANCELLED = -5

    init {
        System.loadLibrary("rogertts_tts")
    }

    /** Zero on failure. */
    external fun init(backbone: String, codec: String, threads: Int, npu: Boolean): Long

    /** 0 on a phone without an NPU we have a program for (npu.h). */
    external fun npuGeneration(): Int

    /** Whether it runs there, asked for or not. */
    external fun onNpu(handle: Long): Boolean

    /** Cumulative milliseconds the codec spent on the NPU since the model was opened. */
    external fun npuBusyMs(handle: Long): Double

    /**
     * Blocks until the passage is spoken, cancelled or failed. [voice] is a speaker
     * embedding file (.npy) used when [codes] is empty; [codes] is a reference-mode
     * `codes.npy` (int32 [frames, 10], empty = none), [language] "zh" or "en" (how digits
     * and symbols are read out), [maxFrames] the cap in the model's 15 Hz frames,
     * [leadFrames] the silence the passage opens with ([Lead]), [cfgScale] the speaker-CFG
     * strength (1 = off, the twin slot is only allocated when it is not 1), then the
     * per-voice tuning from the tune page: the sampler's [temperature], [topK], [topP],
     * [minP], [repPenalty], [repWindow], [repCodebooks], [greedy]; [tailFrames] the pause
     * kept after the speech ends; [loudnessLufs] and [fmaxHz] the loudness/brightness
     * condition rows. Passing the model defaults gives exactly the untuned behavior.
     */
    external fun synthesize(
        handle: Long,
        text: String,
        voice: String,
        codes: String,
        language: String,
        seed: Long,
        maxFrames: Int,
        leadFrames: Int,
        cfgScale: Float,
        temperature: Float,
        topK: Int,
        topP: Float,
        minP: Float,
        repPenalty: Float,
        repWindow: Int,
        repCodebooks: Int,
        greedy: Boolean,
        tailFrames: Int,
        loudnessLufs: Float,
        fmaxHz: Float,
        sink: PcmSink,
    ): Int

    /** Milliseconds the last passage spent in the backbone (CPU) and the codec: [backboneMs, codecMs]. */
    external fun lastStats(handle: Long): DoubleArray

    /** Warning lines the native engine wrote since the last call (LACI retries, codec errors...). */
    external fun takeNativeLog(): Array<String>

    /** Stops the running [synthesize] within one frame. Any thread. */
    external fun cancel(handle: Long)

    external fun free(handle: Long)
}
