package app.rogertts.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class VoiceTuneTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun voice(
        id: String = "v1",
        codes: File? = null,
        mode: String = VoicePack.MODE_EMBEDDING,
        cfgScale: Float = 1f,
        seed: Long = 0L,
    ) = TtsVoice(
        id, "声线", "zh-CN", 1, embedding = tmp.newFile("emb-$id.npy"),
        codes = codes, mode = mode, cfgScale = cfgScale, seed = seed,
    )

    @Test
    fun `an untuned voice resolves to the globals and model defaults`() {
        val v = voice(cfgScale = 1.2f, seed = 7L, mode = VoicePack.MODE_REFERENCE)
        val r = VoiceTune().resolve(v, 120, 95, 180)
        assertEquals(120, r.speedPercent)
        assertEquals(95, r.pitchPercent)
        assertEquals(180, r.maxSentenceLength)
        assertEquals(1.2f, r.cfgScale)
        assertEquals(7L, r.seedOffset)
        // Reference mode was asked for but the voice carries no codes file: embedding is the only speaker it has.
        assertFalse(r.useReference)
        assertEquals(VoiceTuneDefaults.LEAD_FRAMES, r.leadFrames)
        assertEquals(VoiceTuneDefaults.TAIL_FRAMES, r.tailFrames)
        assertEquals(VoiceTuneDefaults.LOUDNESS_LUFS, r.loudnessLufs)
        assertEquals(VoiceTuneDefaults.FMAX_HZ, r.fmaxHz)
        assertEquals(VoiceTuneDefaults.TEMPERATURE, r.temperature)
        assertEquals(VoiceTuneDefaults.TOP_K, r.topK)
        assertEquals(VoiceTuneDefaults.TOP_P, r.topP)
        assertEquals(VoiceTuneDefaults.MIN_P, r.minP)
        assertEquals(VoiceTuneDefaults.REP_PENALTY, r.repPenalty)
        assertEquals(VoiceTuneDefaults.REP_WINDOW, r.repWindow)
        assertEquals(VoiceTuneDefaults.REP_CODEBOOKS, r.repCodebooks)
        assertEquals(VoiceTuneDefaults.GREEDY, r.greedy)
    }

    @Test
    fun `every override wins over the global or the voice pack`() {
        val codes = tmp.newFile("codes.npy")
        val v = voice(codes = codes, cfgScale = 1.5f, seed = 3L)
        val t = VoiceTune(
            speedPercent = 150, pitchPercent = 80, maxSentenceLength = 64, cfgScale = 2f,
            seed = -9L, mode = VoicePack.MODE_REFERENCE, temperature = 1.1f, topK = 40,
            topP = 0.5f, minP = 0.05f, repPenalty = 1.8f, repWindow = 32, repCodebooks = 2,
            greedy = true, leadFrames = 0, tailFrames = 12, loudnessLufs = -16f, fmaxHz = 12000f,
        )
        val r = t.resolve(v, 100, 100, 200)
        assertEquals(150, r.speedPercent)
        assertEquals(80, r.pitchPercent)
        assertEquals(64, r.maxSentenceLength)
        assertEquals(2f, r.cfgScale)
        assertEquals(-9L, r.seedOffset)
        assertTrue(r.useReference)
        assertEquals(1.1f, r.temperature)
        assertEquals(40, r.topK)
        assertEquals(0.5f, r.topP)
        assertEquals(0.05f, r.minP)
        assertEquals(1.8f, r.repPenalty)
        assertEquals(32, r.repWindow)
        assertEquals(2, r.repCodebooks)
        assertTrue(r.greedy)
        assertEquals(0, r.leadFrames)
        assertEquals(12, r.tailFrames)
        assertEquals(-16f, r.loudnessLufs)
        assertEquals(12000f, r.fmaxHz)
    }

    @Test
    fun `mode override gates reference on the codes file`() {
        val withCodes = voice(id = "a", codes = tmp.newFile("a-codes.npy"))
        val noCodes = voice(id = "b")
        // Pack says embedding, user turns reference on: works when codes exist, ignored when not.
        val on = VoiceTune(mode = VoicePack.MODE_REFERENCE)
        assertTrue(on.resolve(withCodes, 100, 100, 200).useReference)
        assertFalse(on.resolve(noCodes, 100, 100, 200).useReference)
        // Pack says reference with codes, user turns embedding on: embedding wins.
        val packRef = voice(id = "c", codes = tmp.newFile("c-codes.npy"), mode = VoicePack.MODE_REFERENCE)
        assertFalse(VoiceTune(mode = VoicePack.MODE_EMBEDDING).resolve(packRef, 100, 100, 200).useReference)
        assertTrue(VoiceTune().resolve(packRef, 100, 100, 200).useReference)
    }

    @Test
    fun `clamping keeps out-of-range values inside the sliders' range`() {
        val t = VoiceTune(
            speedPercent = 999, pitchPercent = 1, maxSentenceLength = 5, cfgScale = 9f,
            temperature = 5f, topK = 500, topP = 3f, minP = -1f, repPenalty = 0f,
            repWindow = -4, repCodebooks = 99, leadFrames = 100, tailFrames = -1,
            loudnessLufs = 0f, fmaxHz = 50000f, mode = "nonsense", greedy = null,
        ).clamped()
        assertEquals(200, t.speedPercent)
        assertEquals(70, t.pitchPercent)
        assertEquals(32, t.maxSentenceLength)
        assertEquals(5f, t.cfgScale)
        assertEquals(2f, t.temperature)
        assertEquals(200, t.topK)
        assertEquals(1f, t.topP)
        assertEquals(0f, t.minP)
        assertEquals(1f, t.repPenalty)
        assertEquals(0, t.repWindow)
        assertEquals(10, t.repCodebooks)
        assertEquals(30, t.leadFrames)
        assertEquals(0, t.tailFrames)
        assertEquals(-10f, t.loudnessLufs)
        assertEquals(22000f, t.fmaxHz)
        assertNull(t.mode)
    }

    @Test
    fun `non-finite floats become follow-default, not NaN on disk`() {
        val t = VoiceTune(temperature = Float.NaN, cfgScale = Float.POSITIVE_INFINITY).clamped()
        assertNull(t.temperature)
        assertNull(t.cfgScale)
        assertTrue(VoiceTune(temperature = Float.NaN).isEmpty().not())
    }

    @Test
    fun `store round-trips a tune through the JSON file`() {
        val file = File(tmp.root, "voice_tune.json")
        val store = VoiceTuneStore(file)
        assertTrue(store.get("zh_male_1").isEmpty())
        store.put("zh_male_1", VoiceTune(speedPercent = 130, temperature = 0.9f, greedy = true, seed = -5L))
        store.put("en_wyatt", VoiceTune(topK = 50, fmaxHz = 16000f))

        // A fresh instance (next launch) reads the same values back from disk.
        val reloaded = VoiceTuneStore(file)
        val a = reloaded.get("zh_male_1")
        assertEquals(130, a.speedPercent)
        assertEquals(0.9f, a.temperature)
        assertEquals(true, a.greedy)
        assertEquals(-5L, a.seed)
        assertNull(a.topK)  // untouched fields stay absent
        assertEquals(50, reloaded.get("en_wyatt").topK)
        assertEquals(16000f, reloaded.get("en_wyatt").fmaxHz)
        assertEquals(2, reloaded.all().size)
        // Only non-null fields are serialized.
        val text = file.readText()
        assertFalse(text.contains("pitchPercent"))
    }

    @Test
    fun `putting an empty tune removes the voice entry`() {
        val file = File(tmp.root, "voice_tune.json")
        val store = VoiceTuneStore(file)
        store.put("v1", VoiceTune(pitchPercent = 110))
        store.put("v2", VoiceTune(pitchPercent = 115))
        store.put("v1", VoiceTune())
        assertTrue(store.get("v1").isEmpty())
        assertEquals(1, store.all().size)
        assertEquals(115, VoiceTuneStore(file).get("v2").pitchPercent)
    }

    @Test
    fun `clear drops one voice's overrides and leaves the rest`() {
        val file = File(tmp.root, "voice_tune.json")
        val store = VoiceTuneStore(file)
        store.put("v1", VoiceTune(cfgScale = 2f))
        store.put("v2", VoiceTune(cfgScale = 3f))
        store.clear("v1")
        assertTrue(store.get("v1").isEmpty())
        assertEquals(3f, VoiceTuneStore(file).get("v2").cfgScale)
        assertTrue(store.all().containsKey("v2"))
        assertFalse(store.all().containsKey("v1"))
    }

    @Test
    fun `values are clamped on the way in, so the file and the engine never see garbage`() {
        val file = File(tmp.root, "voice_tune.json")
        val store = VoiceTuneStore(file)
        store.put("v1", VoiceTune(temperature = 99f, leadFrames = 500))
        assertEquals(2f, VoiceTuneStore(file).get("v1").temperature)
        assertEquals(30, VoiceTuneStore(file).get("v1").leadFrames)
    }

    @Test
    fun `a corrupt file reads as no overrides and is repaired by the next write`() {
        val file = File(tmp.root, "voice_tune.json")
        file.writeText("{not json at all")
        val store = VoiceTuneStore(file)
        assertTrue(store.get("v1").isEmpty())
        assertTrue(store.all().isEmpty())
        store.put("v1", VoiceTune(topP = 0.8f))
        assertEquals(0.8f, VoiceTuneStore(file).get("v1").topP)
    }

    @Test
    fun `a file written by a newer version keeps the fields this one knows`() {
        val file = File(tmp.root, "voice_tune.json")
        file.writeText(
            """{"voices":{"v1":{"speedPercent":140,"futureKnob":42,"temperature":"oops","mode":"weird"}}}""",
        )
        val t = VoiceTuneStore(file).get("v1")
        assertEquals(140, t.speedPercent)
        assertNull(t.temperature)  // wrong type -> follow default
        assertNull(t.mode)         // unknown mode -> follow the voice pack
        assertNull(t.topK)
    }

    @Test
    fun `overrideCount counts only the overridden fields`() {
        assertEquals(0, VoiceTune().overrideCount())
        assertEquals(3, VoiceTune(speedPercent = 110, greedy = false, minP = 0f).overrideCount())
        // 0 and false are real overrides, not "missing".
        assertFalse(VoiceTune(minP = 0f).isEmpty())
        assertFalse(VoiceTune(greedy = false).isEmpty())
    }
}
