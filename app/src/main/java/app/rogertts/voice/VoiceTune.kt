package app.rogertts.voice

import app.rogertts.util.Json
import java.io.File

/**
 * Per-voice overrides of the synthesis parameters, as the voice's own "tune" page edits
 * them. Every field is nullable on purpose: null means "follow the global setting / the
 * model's own default", so only what the user actually touched is stored and a later
 * change of a global default (or of the voice pack's cfgScale/seed) still flows through.
 *
 * Pure Kotlin (only [Json] and [File]) so the JVM unit tests can exercise the whole
 * read/write/resolve path without Android.
 */
data class VoiceTune(
    /** Overrides Prefs.speedPercent (50..200). */
    val speedPercent: Int? = null,
    /** Overrides Prefs.pitchPercent (70..130). */
    val pitchPercent: Int? = null,
    /** Overrides Prefs.maxSentenceLength (32..256). */
    val maxSentenceLength: Int? = null,
    /** Speaker-CFG strength; null follows the voice pack's own cfgScale (1 = off). */
    val cfgScale: Float? = null,
    /** Replaces the voice pack's sampling-seed offset; null keeps the pack's seed. */
    val seed: Long? = null,
    /** [VoicePack.MODE_EMBEDDING] or [VoicePack.MODE_REFERENCE]; null follows the voice. */
    val mode: String? = null,
    val temperature: Float? = null,
    val topK: Int? = null,
    val topP: Float? = null,
    val minP: Float? = null,
    val repPenalty: Float? = null,
    val repWindow: Int? = null,
    val repCodebooks: Int? = null,
    val greedy: Boolean? = null,
    val leadFrames: Int? = null,
    val tailFrames: Int? = null,
    val loudnessLufs: Float? = null,
    val fmaxHz: Float? = null,
) {
    fun isEmpty(): Boolean = this == VoiceTune()

    /** How many parameters this voice overrides (what the page shows as "已覆盖 N 项"). */
    fun overrideCount(): Int = listOf(
        speedPercent, pitchPercent, maxSentenceLength, cfgScale, seed, mode,
        temperature, topK, topP, minP, repPenalty, repWindow, repCodebooks, greedy,
        leadFrames, tailFrames, loudnessLufs, fmaxHz,
    ).count { it != null }

    /**
     * Clamps every field into the range its slider offers. Done on write and again on read
     * so a hand-edited or future-format JSON file can never hand the engine a value that
     * would make synthesis fail or produce nonsense.
     */
    fun clamped(): VoiceTune = copy(
        speedPercent = speedPercent?.coerceIn(VoiceTuneDefaults.SPEED_MIN, VoiceTuneDefaults.SPEED_MAX),
        pitchPercent = pitchPercent?.coerceIn(VoiceTuneDefaults.PITCH_MIN, VoiceTuneDefaults.PITCH_MAX),
        maxSentenceLength = maxSentenceLength?.coerceIn(
            VoiceTuneDefaults.MAX_SENTENCE_MIN, VoiceTuneDefaults.MAX_SENTENCE_MAX,
        ),
        cfgScale = cfgScale?.finite()?.coerceIn(0f, 5f),
        seed = seed,
        mode = mode?.takeIf { it == VoicePack.MODE_EMBEDDING || it == VoicePack.MODE_REFERENCE },
        temperature = temperature?.finite()?.coerceIn(0.1f, 2f),
        topK = topK?.coerceIn(0, 200),
        topP = topP?.finite()?.coerceIn(0f, 1f),
        minP = minP?.finite()?.coerceIn(0f, 1f),
        repPenalty = repPenalty?.finite()?.coerceIn(1f, 3f),
        repWindow = repWindow?.coerceIn(0, 256),
        repCodebooks = repCodebooks?.coerceIn(0, 10),
        greedy = greedy,
        leadFrames = leadFrames?.coerceIn(0, 30),
        tailFrames = tailFrames?.coerceIn(0, 30),
        loudnessLufs = loudnessLufs?.finite()?.coerceIn(-30f, -10f),
        fmaxHz = fmaxHz?.finite()?.coerceIn(4000f, 22000f),
    )

    /** Only the non-null fields go to disk, keeping the file small and self-describing. */
    fun toJsonMap(): Map<String, Any?> {
        val m = LinkedHashMap<String, Any?>()
        speedPercent?.let { m["speedPercent"] = it }
        pitchPercent?.let { m["pitchPercent"] = it }
        maxSentenceLength?.let { m["maxSentenceLength"] = it }
        cfgScale?.let { m["cfgScale"] = it }
        seed?.let { m["seed"] = it }
        mode?.let { m["mode"] = it }
        temperature?.let { m["temperature"] = it }
        topK?.let { m["topK"] = it }
        topP?.let { m["topP"] = it }
        minP?.let { m["minP"] = it }
        repPenalty?.let { m["repPenalty"] = it }
        repWindow?.let { m["repWindow"] = it }
        repCodebooks?.let { m["repCodebooks"] = it }
        greedy?.let { m["greedy"] = it }
        leadFrames?.let { m["leadFrames"] = it }
        tailFrames?.let { m["tailFrames"] = it }
        loudnessLufs?.let { m["loudnessLufs"] = it }
        fmaxHz?.let { m["fmaxHz"] = it }
        return m
    }

    companion object {
        /** A tune object from a parsed JSON map; unknown keys and wrong types become "follow default". */
        fun fromJsonMap(m: Map<*, *>): VoiceTune = VoiceTune(
            speedPercent = m.int("speedPercent"),
            pitchPercent = m.int("pitchPercent"),
            maxSentenceLength = m.int("maxSentenceLength"),
            cfgScale = m.float("cfgScale"),
            seed = m.long("seed"),
            mode = m["mode"] as? String,
            temperature = m.float("temperature"),
            topK = m.int("topK"),
            topP = m.float("topP"),
            minP = m.float("minP"),
            repPenalty = m.float("repPenalty"),
            repWindow = m.int("repWindow"),
            repCodebooks = m.int("repCodebooks"),
            greedy = m["greedy"] as? Boolean,
            leadFrames = m.int("leadFrames"),
            tailFrames = m.int("tailFrames"),
            loudnessLufs = m.float("loudnessLufs"),
            fmaxHz = m.float("fmaxHz"),
        ).clamped()

        private fun Map<*, *>.int(key: String): Int? = (this[key] as? Number)?.toInt()
        private fun Map<*, *>.long(key: String): Long? = (this[key] as? Number)?.toLong()
        private fun Map<*, *>.float(key: String): Float? = (this[key] as? Number)?.toFloat()
    }
}

private fun Float.finite(): Float? = if (isFinite()) this else null

/** The model/runtime defaults a voice uses when it has no override for a parameter. */
object VoiceTuneDefaults {
    const val SPEED_MIN = 50
    const val SPEED_MAX = 200
    const val PITCH_MIN = 70
    const val PITCH_MAX = 130
    const val MAX_SENTENCE_MIN = 32
    const val MAX_SENTENCE_MAX = 256

    // Must match zonos3_generation().sampling (tts_jni.cpp reads the same registry defaults).
    const val TEMPERATURE = 0.75f
    const val TOP_K = 80
    const val TOP_P = 0.69f
    const val MIN_P = 0f
    const val REP_PENALTY = 2.4f
    const val REP_WINDOW = 96
    const val REP_CODEBOOKS = 6
    const val GREEDY = false

    const val CFG_SCALE = 1f
    const val LEAD_FRAMES = 3
    const val TAIL_FRAMES = 6
    const val LOUDNESS_LUFS = -19f
    const val FMAX_HZ = 18000f
}

/**
 * Everything one synthesis of [voice] needs, with the voice's overrides applied on top of
 * the global preferences (or the model defaults). Built per request, so a change on the
 * tune page takes effect on the very next sentence or audition.
 */
data class ResolvedTune(
    val speedPercent: Int,
    val pitchPercent: Int,
    val maxSentenceLength: Int,
    val cfgScale: Float,
    val seedOffset: Long,
    /** True when the voice should speak from its reference codes instead of the embedding. */
    val useReference: Boolean,
    /** Silence-prefill frames for a passage opening (continuations keep their join at 0). */
    val leadFrames: Int,
    val tailFrames: Int,
    val loudnessLufs: Float,
    val fmaxHz: Float,
    val temperature: Float,
    val topK: Int,
    val topP: Float,
    val minP: Float,
    val repPenalty: Float,
    val repWindow: Int,
    val repCodebooks: Int,
    val greedy: Boolean,
)

/**
 * Mixes [this] (the voice's overrides) with the global speech settings and the voice
 * pack's own cfgScale/seed/mode. A reference-mode override only holds when the voice
 * actually carries a codes file: without it there is nothing to condition on, and the
 * embedding row is the only thing that can speak.
 */
fun VoiceTune.resolve(
    voice: TtsVoice,
    globalSpeedPercent: Int,
    globalPitchPercent: Int,
    globalMaxSentenceLength: Int,
): ResolvedTune {
    val hasCodes = voice.codes != null && voice.codes.isFile
    val useReference = when (mode) {
        VoicePack.MODE_REFERENCE -> hasCodes
        VoicePack.MODE_EMBEDDING -> false
        else -> voice.usesCodes
    }
    return ResolvedTune(
        speedPercent = speedPercent ?: globalSpeedPercent,
        pitchPercent = pitchPercent ?: globalPitchPercent,
        maxSentenceLength = maxSentenceLength ?: globalMaxSentenceLength,
        cfgScale = (cfgScale ?: voice.cfgScale).coerceIn(0f, 5f),
        seedOffset = seed ?: voice.seed,
        useReference = useReference,
        leadFrames = (leadFrames ?: VoiceTuneDefaults.LEAD_FRAMES).coerceIn(0, 30),
        tailFrames = (tailFrames ?: VoiceTuneDefaults.TAIL_FRAMES).coerceIn(0, 30),
        loudnessLufs = (loudnessLufs ?: VoiceTuneDefaults.LOUDNESS_LUFS).coerceIn(-30f, -10f),
        fmaxHz = (fmaxHz ?: VoiceTuneDefaults.FMAX_HZ).coerceIn(4000f, 22000f),
        temperature = (temperature ?: VoiceTuneDefaults.TEMPERATURE).coerceIn(0.1f, 2f),
        topK = (topK ?: VoiceTuneDefaults.TOP_K).coerceIn(0, 200),
        topP = (topP ?: VoiceTuneDefaults.TOP_P).coerceIn(0f, 1f),
        minP = (minP ?: VoiceTuneDefaults.MIN_P).coerceIn(0f, 1f),
        repPenalty = (repPenalty ?: VoiceTuneDefaults.REP_PENALTY).coerceIn(1f, 3f),
        repWindow = (repWindow ?: VoiceTuneDefaults.REP_WINDOW).coerceIn(0, 256),
        repCodebooks = (repCodebooks ?: VoiceTuneDefaults.REP_CODEBOOKS).coerceIn(0, 10),
        greedy = greedy ?: VoiceTuneDefaults.GREEDY,
    )
}

/**
 * Per-voice tunes on disk: one small JSON file (`{"voices":{"<id>":{...}}}`) next to the
 * voice packs, keyed by voice id. Kept in memory after the first read, so the synthesis
 * path (the TTS service calls it per piece) never touches the disk; a missing or corrupt
 * file simply means "no overrides", never a crash.
 */
class VoiceTuneStore(private val file: File) {
    private val lock = Any()
    private var loaded: MutableMap<String, VoiceTune>? = null

    private fun load(): MutableMap<String, VoiceTune> {
        loaded?.let { return it }
        val map = LinkedHashMap<String, VoiceTune>()
        runCatching {
            if (file.isFile) {
                val root = Json.parse(file.readText()) as? Map<*, *>
                val voices = root?.get("voices") as? Map<*, *>
                voices?.forEach { (k, v) ->
                    val id = k as? String ?: return@forEach
                    val raw = v as? Map<*, *> ?: return@forEach
                    val tune = VoiceTune.fromJsonMap(raw)
                    if (!tune.isEmpty()) map[id] = tune
                }
            }
        }
        loaded = map
        return map
    }

    /** This voice's overrides; an empty [VoiceTune] when it has none (or the file is unreadable). */
    fun get(voiceId: String): VoiceTune = synchronized(lock) { load()[voiceId] ?: VoiceTune() }

    /** A copy of every stored tune, for the settings view model's state. */
    fun all(): Map<String, VoiceTune> = synchronized(lock) { HashMap(load()) }

    /** Stores [tune] for [voiceId]; an empty tune removes the entry so the voice follows globals again. */
    fun put(voiceId: String, tune: VoiceTune) {
        synchronized(lock) {
            val clamped = tune.clamped()
            val map = load()
            if (clamped.isEmpty()) map.remove(voiceId) else map[voiceId] = clamped
            save(map)
        }
    }

    /** Drops every override of [voiceId] (the page's "恢复默认"). */
    fun clear(voiceId: String) {
        synchronized(lock) {
            val map = load()
            if (map.remove(voiceId) != null || file.isFile) save(map)
        }
    }

    private fun save(map: Map<String, VoiceTune>) {
        runCatching {
            file.parentFile?.mkdirs()
            val voices = LinkedHashMap<String, Any?>()
            for ((id, tune) in map) {
                if (!tune.isEmpty()) voices[id] = tune.toJsonMap()
            }
            val text = Json.write(linkedMapOf("voices" to voices)) + "\n"
            // Write a sibling temp file and rename it over the target: a process killed mid-write
            // must not leave half a JSON that the next launch would discard as corrupt.
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(file)) {
                file.writeText(text)
                tmp.delete()
            }
        }
    }
}
