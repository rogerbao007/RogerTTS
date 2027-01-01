package app.rogertts.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class VoicePackTest {

    private fun tempDir(): File = Files.createTempDirectory("voicepack").toFile()

    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            for ((name, bytes) in entries) {
                z.putNextEntry(ZipEntry(name))
                z.write(bytes)
                z.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private val npy = ByteArray(896) { it.toByte() }
    private val codes = ByteArray(4 * 10 * 3) { it.toByte() }
    private val manifest = """
        {"format":"rogertts/1","name":"测试包","voices":[
          {"id":"zh_x","name":"测试音色","locale":"zh-CN","gender":0,"desc":"导入测试",
           "mode":"reference","cfgScale":2.5,"seed":42},
          {"id":"zh_missing","name":"没文件","locale":"zh-CN","gender":0,"desc":""}
        ]}
    """.trimIndent().toByteArray()

    @Test
    fun importsVoiceWithCodesAndPerVoiceParameters() {
        val root = tempDir()
        val pack = zip(
            "pack.json" to manifest,
            "voices/zh_x/voice.npy" to npy,
            "voices/zh_x/codes.npy" to codes,
            "avatars/zh_x.png" to byteArrayOf(1, 2, 3),
            "readme.txt" to "ignored".toByteArray(),
        )
        val r = VoicePack.importZip(ByteArrayInputStream(pack), root, tempDir(), emptySet())
        assertEquals(null, r.error)
        assertEquals(1, r.added)
        assertEquals(2, r.skipped) // zh_missing + readme.txt
        val v = VoicePack.parse(root, emptySet()).voices.single()
        assertEquals("zh_x", v.id)
        assertEquals("测试音色", v.name)
        assertEquals(896, v.embedding.readBytes().size)
        assertNotNull(v.codes)
        assertEquals(codes.size, v.codes!!.readBytes().size)
        assertTrue(v.usesCodes)
        assertEquals(2.5f, v.cfgScale)
        assertEquals(42L, v.seed)
        assertTrue(v.avatar!!.isFile)
    }

    @Test
    fun embeddingModeVoiceDoesNotUseCodes() {
        val root = tempDir()
        val pack = zip(
            "pack.json" to """
                {"format":"rogertts/1","voices":[{"id":"a","name":"A","locale":"zh-CN"}]}
            """.trimIndent().toByteArray(),
            "voices/a/voice.npy" to npy,
            "voices/a/codes.npy" to codes,
        )
        VoicePack.importZip(ByteArrayInputStream(pack), root, tempDir(), emptySet())
        val v = VoicePack.parse(root, emptySet()).voices.single()
        assertEquals(VoicePack.MODE_EMBEDDING, v.mode)
        assertFalse(v.usesCodes)
        assertEquals(1f, v.cfgScale)
        assertEquals(0L, v.seed)
    }

    @Test
    fun collidingIdIsRenamed() {
        val root = tempDir()
        val pack = zip("pack.json" to manifest, "voices/zh_x/voice.npy" to npy)
        assertEquals(1, VoicePack.importZip(ByteArrayInputStream(pack), root, tempDir(), emptySet()).added)
        val second = VoicePack.importZip(ByteArrayInputStream(pack), root, tempDir(), emptySet())
        assertEquals(1, second.added)
        val ids = VoicePack.parse(root, emptySet()).voices.map { it.id }.sorted()
        assertEquals(listOf("zh_x", "zh_x_2"), ids)
    }

    @Test
    fun packInsideOneFolderIsFound() {
        val root = tempDir()
        val pack = zip(
            "我的音色包/pack.json" to manifest,
            "我的音色包/voices/zh_x/voice.npy" to npy,
        )
        val r = VoicePack.importZip(ByteArrayInputStream(pack), root, tempDir(), emptySet())
        assertEquals(null, r.error)
        assertEquals(1, r.added)
    }

    @Test
    fun zipSlipEntryIsIgnored() {
        val root = tempDir()
        val pack = zip(
            "pack.json" to manifest,
            "voices/zh_x/voice.npy" to npy,
            "../evil.txt" to "x".toByteArray(),
        )
        VoicePack.importZip(ByteArrayInputStream(pack), root, tempDir(), emptySet())
        assertFalse(File(root.parentFile, "evil.txt").exists())
        assertEquals(1, VoicePack.parse(root, emptySet()).voices.size)
    }

    @Test
    fun missingManifestIsAnError() {
        val r = VoicePack.importZip(
            ByteArrayInputStream(zip("a.txt" to byteArrayOf(1))), tempDir(), tempDir(), emptySet(),
        )
        assertEquals(0, r.added)
        assertTrue(r.error != null)
    }

    @Test
    fun unknownFormatIsRefused() {
        val pack = zip(
            "pack.json" to """{"format":"other/9","voices":[{"id":"a"}]}""".toByteArray(),
            "voices/a/voice.npy" to npy,
        )
        val r = VoicePack.importZip(ByteArrayInputStream(pack), tempDir(), tempDir(), emptySet())
        assertEquals(0, r.added)
        assertTrue(r.error!!.contains("other/9"))
    }

    @Test
    fun exportThenImportRoundTrips() {
        val source = tempDir()
        val voices = listOf(
            TtsVoice(
                id = "zh_1", name = "音色一", locale = "zh-CN", gender = 0, desc = "说明",
                embedding = File(source, "a.npy").apply { writeBytes(npy) },
                avatar = null, builtin = true,
                mode = VoicePack.MODE_REFERENCE, cfgScale = 2f, seed = 7L,
            ),
            TtsVoice(
                id = "en_1", name = "Voice One", locale = "en-US", gender = 1, desc = "",
                embedding = File(source, "b.npy").apply { writeBytes(ByteArray(896) { 7 }) },
                codes = File(source, "b.codes.npy").apply { writeBytes(codes) },
                avatar = File(source, "en_1.png").apply { writeBytes(byteArrayOf(9, 9)) },
                builtin = false,
            ),
        )
        val out = ByteArrayOutputStream()
        VoicePack.exportZip(out, voices, "测试包")
        val target = tempDir()
        val r = VoicePack.importZip(ByteArrayInputStream(out.toByteArray()), target, tempDir(), emptySet())
        assertEquals(null, r.error)
        assertEquals(2, r.added)
        assertEquals("测试包", VoicePack.packName(target))
        val back = VoicePack.parse(target, emptySet()).voices.associateBy { it.id }
        assertEquals(setOf("zh_1", "en_1"), back.keys)
        assertEquals("音色一", back["zh_1"]!!.name)
        assertEquals(VoicePack.MODE_REFERENCE, back["zh_1"]!!.mode)
        assertEquals(2f, back["zh_1"]!!.cfgScale)
        assertEquals(7L, back["zh_1"]!!.seed)
        assertEquals("Voice One", back["en_1"]!!.name)
        assertEquals(1, back["en_1"]!!.gender)
        assertTrue(back["en_1"]!!.avatar!!.isFile)
        assertEquals(7.toByte(), back["en_1"]!!.embedding.readBytes()[0])
        assertEquals(codes.size, back["en_1"]!!.codes!!.readBytes().size)
        assertNull(back["zh_1"]!!.codes)
    }

    @Test
    fun deleteRemovesImportedButNotBuiltin() {
        val root = tempDir()
        val builtin = TtsVoice(
            "zh_b", "内置", "zh-CN", 0, "",
            embedding = File(root, "voices/zh_b/voice.npy").apply { parentFile!!.mkdirs(); writeBytes(npy) },
            builtin = true,
        )
        val imported = TtsVoice(
            "zh_i", "导入", "zh-CN", 0, "",
            embedding = File(root, "voices/zh_i/voice.npy").apply { parentFile!!.mkdirs(); writeBytes(npy) },
            builtin = false,
        )
        VoicePack.writePack(root, listOf(builtin, imported), "RogerTTS")
        assertFalse(VoicePack.deleteVoice(root, builtin, setOf("zh_b")))
        assertTrue(VoicePack.deleteVoice(root, imported, setOf("zh_b")))
        val left = VoicePack.parse(root, setOf("zh_b")).voices
        assertEquals(listOf("zh_b"), left.map { it.id })
        assertFalse(File(root, "voices/zh_i/voice.npy").exists())
    }

    @Test
    fun legacyLayoutIsMigratedOnce() {
        val root = tempDir()
        val legacy = File(root, "zonos3/zh_x").apply { mkdirs() }
        File(legacy, "voice.npy").writeBytes(npy)
        File(root, "zonos3/avatar").apply { mkdirs() }
        File(root, "zonos3/avatar/zh_x.png").writeBytes(byteArrayOf(1, 2))
        File(root, "config.yaml").writeText(
            """
            "zonos3":
            - code: "zh_x"
              name: "测试音色"
              locale: "zh-CN"
              gender: 1
              desc: "旧布局"
            "microsoft":
            - code: "ms_y"
              name: "别的引擎"
            """.trimIndent() + "\n",
        )
        File(root, "engines.yaml").writeText("engines:\n- code: \"zonos3\"\n")
        assertTrue(VoicePack.migrateLegacy(root, setOf("zh_x")))
        val v = VoicePack.parse(root, setOf("zh_x")).voices.single()
        assertEquals("zh_x", v.id)
        assertEquals("测试音色", v.name)
        assertEquals(1, v.gender)
        assertTrue(v.builtin)
        assertTrue(v.avatar!!.isFile)
        assertFalse(File(root, "config.yaml").exists())
        assertFalse(File(root, "zonos3").exists())
        // A second call sees pack.json and does nothing.
        assertFalse(VoicePack.migrateLegacy(root, setOf("zh_x")))
    }
}
