package app.rogertts.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class VoiceTest {

    @Test
    fun `every built-in voice ships its embedding`() {
        // VoiceStore copies assets/voices/<id>.npy into the voice pack; a missing one
        // would fail only when picked, so check the files here.
        val dir = File("src/main/assets/voices")
        val ids = listOf(
            "zh_male_1", "zh_male_2", "zh_female_1", "zh_female_2",
            "en_rupert", "en_wyatt", "en_imogen", "en_savannah",
        )
        for (id in ids) assertEquals(id, 896L, File(dir, "$id.npy").length())
    }

    @Test
    fun `a voice's language comes from its locale tag`() {
        val v = TtsVoice("zh_male_1", "男声", "zh-CN", 1, embedding = File("x.npy"))
        assertEquals(Language.ZH, v.language)
        assertEquals(Language.EN, v.copy(locale = "en-US").language)
        assertTrue(v.builtin.not())
    }
}
