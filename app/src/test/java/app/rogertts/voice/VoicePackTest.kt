package app.rogertts.voice

import app.rogertts.voice.TtsVoice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    private val config = """
        "zonos3":
        - code: "zh_x"
          name: "测试音色"
          locale: "zh-CN"
          gender: 0
          avatar: "zh_x.png"
          desc: "导入测试"
        - code: "zh_missing"
          name: "没文件"
          locale: "zh-CN"
          gender: 0
          avatar: null
          desc: ""
        "microsoft":
        - code: "ms_y"
          name: "别的引擎"
          locale: "zh-CN"
          gender: 1
          avatar: null
          desc: ""
    """.trimIndent().toByteArray()

    private val engines = """
        engines:
        - code: "zonos3"
          name: "谷神星 TTS"
        - code: "microsoft"
          name: "微软"
    """.trimIndent().toByteArray()

    @Test
    fun importsZonosSpeakerAndSkipsOthers() {
        val root = tempDir()
        val pack = zip(
            "config.yaml" to config,
            "engines.yaml" to engines,
            "zonos3/zh_x/voice.npy" to npy,
            "zonos3/avatar/zh_x.png" to byteArrayOf(1, 2, 3),
        )
        val r = VoicePack.importZip(ByteArrayInputStream(pack), root, tempDir(), emptySet())
        assertEquals(null, r.error)
        assertEquals(1, r.added)
        assertEquals(2, r.skippedOtherEngines)
        val parsed = VoicePack.parse(root, emptySet()).voices
        assertEquals(1, parsed.size)
        assertEquals("zh_x", parsed[0].id)
        assertEquals("测试音色", parsed[0].name)
        assertEquals(896, parsed[0].embedding.readBytes().size)
        assertTrue(parsed[0].avatar!!.isFile)
        // engines.yaml keeps both the zonos3 declaration and the pack's own engine row
        val declared = VoicePack.parse(root, emptySet()).engines
        assertTrue("zonos3" in declared)
        assertTrue("microsoft" in declared)
    }

    @Test
    fun collidingCodeIsRenamed() {
        val root = tempDir()
        val pack = zip("config.yaml" to config, "zonos3/zh_x/voice.npy" to npy)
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
            "我的音色包/config.yaml" to config,
            "我的音色包/zonos3/zh_x/voice.npy" to npy,
        )
        val r = VoicePack.importZip(ByteArrayInputStream(pack), root, tempDir(), emptySet())
        assertEquals(null, r.error)
        assertEquals(1, r.added)
    }

    @Test
    fun gbkConfigIsDecoded() {
        val root = tempDir()
        val gbk = config.toString(Charsets.UTF_8).replace("测试音色", "测试音色")
        val pack = zip(
            "config.yaml" to gbk.toByteArray(charset("GB18030")),
            "zonos3/zh_x/voice.npy" to npy,
        )
        VoicePack.importZip(ByteArrayInputStream(pack), root, tempDir(), emptySet())
        val v = VoicePack.parse(root, emptySet()).voices.single()
        assertEquals("测试音色", v.name)
    }

    @Test
    fun zipSlipEntryIsIgnored() {
        val root = tempDir()
        val pack = zip(
            "config.yaml" to config,
            "zonos3/zh_x/voice.npy" to npy,
            "../evil.txt" to "x".toByteArray(),
        )
        VoicePack.importZip(ByteArrayInputStream(pack), root, tempDir(), emptySet())
        assertFalse(File(root.parentFile, "evil.txt").exists())
        assertEquals(1, VoicePack.parse(root, emptySet()).voices.size)
    }

    @Test
    fun missingConfigIsAnError() {
        val r = VoicePack.importZip(ByteArrayInputStream(zip("a.txt" to byteArrayOf(1))), tempDir(), tempDir(), emptySet())
        assertEquals(0, r.added)
        assertTrue(r.error != null)
    }

    @Test
    fun exportThenImportRoundTrips() {
        val source = tempDir()
        val voices = listOf(
            TtsVoice(
                id = "zh_1", name = "音色一", locale = "zh-CN", gender = 0, desc = "说明",
                embedding = File(source, "a.npy").apply { writeBytes(npy) },
                avatar = null, builtin = true,
            ),
            TtsVoice(
                id = "en_1", name = "Voice One", locale = "en-US", gender = 1, desc = "",
                embedding = File(source, "b.npy").apply { writeBytes(ByteArray(896) { 7 }) },
                avatar = File(source, "en_1.png").apply { writeBytes(byteArrayOf(9, 9)) },
                builtin = false,
            ),
        )
        val out = ByteArrayOutputStream()
        VoicePack.exportZip(out, voices)
        val target = tempDir()
        val r = VoicePack.importZip(ByteArrayInputStream(out.toByteArray()), target, tempDir(), emptySet())
        assertEquals(null, r.error)
        assertEquals(2, r.added)
        val back = VoicePack.parse(target, emptySet()).voices.associateBy { it.id }
        assertEquals(setOf("zh_1", "en_1"), back.keys)
        assertEquals("音色一", back["zh_1"]!!.name)
        assertEquals("Voice One", back["en_1"]!!.name)
        assertEquals(1, back["en_1"]!!.gender)
        assertTrue(back["en_1"]!!.avatar!!.isFile)
        assertEquals(7.toByte(), back["en_1"]!!.embedding.readBytes()[0])
    }

    @Test
    fun deleteRemovesImportedButNotBuiltin() {
        val root = tempDir()
        val builtin = TtsVoice("zh_b", "内置", "zh-CN", 0, "", File(root, "zonos3/zh_b/voice.npy").apply { parentFile!!.mkdirs(); writeBytes(npy) }, null, true)
        val imported = TtsVoice("zh_i", "导入", "zh-CN", 0, "", File(root, "zonos3/zh_i/voice.npy").apply { parentFile!!.mkdirs(); writeBytes(npy) }, null, false)
        VoicePack.writeConfig(root, listOf(
            VoicePack.SpeakerRow("zh_b", "内置"), VoicePack.SpeakerRow("zh_i", "导入"),
        ))
        assertFalse(VoicePack.deleteVoice(root, builtin, setOf("zh_b")))
        assertTrue(VoicePack.deleteVoice(root, imported, setOf("zh_b")))
        val left = VoicePack.parse(root, setOf("zh_b")).voices
        assertEquals(listOf("zh_b"), left.map { it.id })
        assertFalse(File(root, "zonos3/zh_i/voice.npy").exists())
    }
    @Test fun parsesMultiTtsClassTags() {
        val dir = tempDir()
        File(dir, "config.yaml").writeText(
            """
            bdetts:
            - !!org.nobody.multitts.tts.speaker.Speaker
              code: v1
              name: 测试
              gender: 0
            """.trimIndent() + "\n",
        )
        val parsed = VoicePack.parse(dir, emptySet())
        assertEquals(0, parsed.voices.size)
    }

}
