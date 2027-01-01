package app.rogertts.voice

import app.rogertts.voice.TtsVoice
import org.yaml.snakeyaml.Yaml
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * The MultiTTS voice-pack format on disk: `config.yaml` (engine -> speakers),
 * `engines.yaml` (engine declarations), `<engine>/<code>/voice.npy` (a speaker embedding,
 * 896 bytes for zonos3) and `<engine>/avatar/<code>.png`. Pure file code so it can be
 * unit-tested on the JVM; [VoiceStore] adds the Android parts (assets, filesDir).
 */
object VoicePack {
    const val ENGINE = "zonos3"
    const val ENGINE_NAME = "RogerTTS"

    class Parsed(val voices: List<TtsVoice>, val engines: Set<String>)

    private const val MAX_ENTRY_BYTES = 4L * 1024 * 1024
    private const val MAX_TOTAL_BYTES = 32L * 1024 * 1024

    private class CacheEntry(
        val dir: File,
        val length: Long,
        val modified: Long,
        val enginesLength: Long,
        val enginesModified: Long,
        val builtinIds: Set<String>,
        val parsed: Parsed,
    )

    private val cacheLock = Any()

    @Volatile
    private var cache: CacheEntry? = null

    /** What an import did, for the message on the settings page. */
    data class ImportResult(val added: Int, val skippedOtherEngines: Int, val error: String? = null)

    class SpeakerRow(
        val code: String,
        val name: String = code,
        val locale: String = "zh-CN",
        val gender: Int = 0,
        val desc: String = "",
        val avatar: String? = null,
        val engine: String = ENGINE,
        val engineName: String = ENGINE_NAME,
    )

    fun parse(dir: File, builtinIds: Set<String>): Parsed {
        // Parsing walks two YAML files and stats one voice.npy per speaker — ~1400 stats with the
        // 700-voice packs people import — while the answer only changes when config.yaml does.
        // So key the cache on config.yaml itself and let every writer invalidate it explicitly.
        val configFile = File(dir, "config.yaml")
        val exists = configFile.isFile
        val length = if (exists) configFile.length() else -1L
        val modified = if (exists) configFile.lastModified() else 0L
        // The engine declarations live in engines.yaml, which a MultiTTS pack can replace without
        // touching config.yaml: keying on both files keeps a cached [Parsed] from hiding them.
        val enginesFile = File(dir, "engines.yaml")
        val enginesExists = enginesFile.isFile
        val enginesLength = if (enginesExists) enginesFile.length() else -1L
        val enginesModified = if (enginesExists) enginesFile.lastModified() else 0L
        synchronized(cacheLock) {
            val hit = cache
            if (hit != null && hit.dir == dir &&
                hit.length == length && hit.modified == modified &&
                hit.enginesLength == enginesLength && hit.enginesModified == enginesModified &&
                hit.builtinIds == builtinIds
            ) {
                return hit.parsed
            }
            val parsed = parseUncached(dir, builtinIds)
            cache = CacheEntry(dir, length, modified, enginesLength, enginesModified, builtinIds, parsed)
            return parsed
        }
    }

    /** Drops the memoized [parse] result; any writer of config.yaml calls this. */
    fun invalidateCache() {
        synchronized(cacheLock) { cache = null }
    }

    private fun parseUncached(dir: File, builtinIds: Set<String>): Parsed {
        val config = readYaml(File(dir, "config.yaml")) as? Map<*, *> ?: return Parsed(emptyList(), emptySet())
        val engines = readYaml(File(dir, "engines.yaml"))
            ?.let { (it as? Map<*, *>)?.get("engines") as? List<*> }
            ?.mapNotNull { (it as? Map<*, *>)?.get("code") as? String }
            ?.toSet() ?: emptySet()
        val out = mutableListOf<TtsVoice>()
        for ((engineKey, list) in config) {
            val engine = engineKey as? String ?: continue
            val rows = list as? List<*> ?: continue
            for (row in rows) {
                val m = row as? Map<*, *> ?: continue
                val code = m.str("code") ?: continue
                val npy = File(dir, "$engine/$code/voice.npy")
                if (!npy.isFile) continue
                val avatar = m.str("avatar")?.takeIf { it.isNotBlank() && it != "null" }
                    ?.let { File(dir, "$engine/avatar/$it") }?.takeIf { it.isFile }
                out += TtsVoice(
                    id = code,
                    name = m.str("name") ?: code,
                    locale = m.str("locale")?.takeIf { it.isNotBlank() } ?: "zh-CN",
                    gender = m.str("gender")?.toIntOrNull() ?: 0,
                    desc = m.str("desc") ?: "",
                    embedding = npy,
                    avatar = avatar,
                    builtin = engine == ENGINE && code in builtinIds,
                )
            }
        }
        return Parsed(out, engines)
    }

    private fun readYaml(file: File): Any? = runCatching {
        if (!file.isFile) return null
        val text = decode(file.readBytes())
        // MultiTTS writes Java class tags (`- !!org.nobody.multitts.tts.speaker.Speaker`);
        // we only need the plain maps, so drop the tags before parsing.
        Yaml().load<Any>(TAG_RE.replace(text, ""))
    }.getOrNull()

    private val TAG_RE = Regex("!![^\\s]+")

    /** MultiTTS packs are UTF-8; some tools save GBK, which Android's decoder guesses. */
    private fun decode(bytes: ByteArray): String = String(bytes, Charsets.UTF_8).let {
        if (it.contains('\uFFFD')) String(bytes, charset("GB18030")) else it
    }

    /**
     * Reads a MultiTTS-layout zip: `config.yaml` (+ optional `engines.yaml`), then copies
     * every speaker that has `<engine>/<code>/voice.npy` into [root], renaming a
     * colliding code to `code_2` the way MultiTTS's pack manager does.
     */
    fun importZip(input: InputStream, root: File, tmp: File, builtinIds: Set<String>): ImportResult {
        tmp.deleteRecursively()
        tmp.mkdirs()
        try {
            val skippedFiles = unzip(input, tmp)
            val configIn = findConfig(tmp) ?: return ImportResult(
                0, 0, "压缩包里没有 config.yaml（跳过 ${skippedFiles.size} 个文件）",
            )
            val config = readYaml(configIn) as? Map<*, *> ?: return ImportResult(0, 0, "config.yaml 解析失败")
            val enginesIn = (readYaml(File(configIn.parentFile, "engines.yaml")) as? Map<*, *>)
                ?.get("engines") as? List<*>
            val base = configIn.parentFile!!
            val existing = parse(root, builtinIds)
            val speakers = existing.voices.associateBy { it.id }.toMutableMap()
            var added = 0
            var skipped = 0
            for ((engineKey, list) in config) {
                val engine = engineKey as? String ?: continue
                val rows = list as? List<*> ?: continue
                for (row in rows) {
                    val m = row as? Map<*, *> ?: continue
                    val code = m.str("code") ?: continue
                    val npy = File(base, "$engine/$code/voice.npy")
                    if (!npy.isFile) { skipped++; continue }
                    var newCode = code
                    var n = 2
                    while (File(root, "$engine/$newCode/voice.npy").exists()) newCode = "${code}_${n++}"
                    val dest = File(root, "$engine/$newCode/voice.npy")
                    dest.parentFile?.mkdirs()
                    npy.copyTo(dest, overwrite = true)
                    var avatarName: String? = null
                    m.str("avatar")?.takeIf { it.isNotBlank() && it != "null" }?.let { av ->
                        val src = File(base, "$engine/avatar/$av")
                        if (src.isFile) {
                            val out = File(root, "$engine/avatar/$newCode.png")
                            out.parentFile?.mkdirs()
                            src.copyTo(out, overwrite = true)
                            avatarName = out.name
                        }
                    }
                    speakers[newCode] = TtsVoice(
                        id = newCode,
                        name = m.str("name") ?: newCode,
                        locale = m.str("locale")?.takeIf { it.isNotBlank() } ?: "zh-CN",
                        gender = m.str("gender")?.toIntOrNull() ?: 0,
                        desc = m.str("desc") ?: "",
                        embedding = dest,
                        avatar = avatarName?.let { File(root, "$engine/avatar/$it") },
                        builtin = false,
                    )
                    added++
                }
            }
            if (added > 0) {
                writeConfig(root, speakers.values.map { it.toSpeaker() })
                val known = parse(root, builtinIds).engines
                val incoming = enginesIn?.mapNotNull { row ->
                    val m = row as? Map<*, *> ?: return@mapNotNull null
                    val code = m.str("code") ?: return@mapNotNull null
                    if (code in known) null else SpeakerRow(code = code, engine = code, engineName = m.str("name") ?: code)
                } ?: emptyList()
                writeEngines(root, incoming)
            }
            if (added == 0 && skipped > 0) {
                val found = config.keys.filterIsInstance<String>().joinToString(", ")
                return ImportResult(0, skipped, "包里没有可用的音色（引擎：$found；需要 zonos3 的 voice.npy）")
            }
            return ImportResult(added, skipped)
        } catch (e: Exception) {
            return ImportResult(0, 0, e.message ?: "导入失败")
        } finally {
            tmp.deleteRecursively()
        }
    }

    private fun findConfig(dir: File): File? {
        if (File(dir, "config.yaml").isFile) return File(dir, "config.yaml")
        // A pack wrapped in one extra folder: look one level down.
        val sub = dir.listFiles { f -> f.isDirectory }?.firstOrNull { File(it, "config.yaml").isFile }
        return sub?.let { File(it, "config.yaml") }
    }

    /**
     * Copies only what a voice import needs out of the zip: config.yaml, engines.yaml,
     * `<engine>/<code>/voice.npy` and avatars. Real MultiTTS packs can be gigabytes of
     * engine models; extracting those would fill the phone's cache, so everything else
     * is skipped while streaming. Returns the names of the entries skipped.
     */
    private fun unzip(input: InputStream, dir: File): List<String> {
        val skipped = mutableListOf<String>()
        var written = 0L
        ZipInputStream(input.buffered()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val name = entry.name.replace('\\', '/')
                val target = File(dir, name).canonicalFile
                if (!target.path.startsWith(dir.canonicalPath + File.separator)) continue // zip-slip
                if (entry.isDirectory) { target.mkdirs(); continue }
                if (!isWanted(name) || entry.size > MAX_ENTRY_BYTES || written + entry.size.coerceAtLeast(0) > MAX_TOTAL_BYTES) {
                    skipped += name
                    zip.closeEntry()
                    continue
                }
                target.parentFile?.mkdirs()
                target.outputStream().use { out ->
                    val buf = ByteArray(8192)
                    while (true) {
                        val n = zip.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        written += n
                    }
                }
            }
        }
        return skipped
    }

    private fun isWanted(name: String): Boolean {
        val parts = name.split('/').filter { it.isNotEmpty() }
        val base = parts.lastOrNull() ?: return false
        if (base == "config.yaml" || base == "engines.yaml") return parts.size <= 3
        if (base == "voice.npy") return parts.size >= 3 && parts.size <= 4
        if (parts.size >= 2 && parts[parts.size - 2] == "avatar") return parts.size <= 4
        return false
    }

    /** Writes the selected voices as a MultiTTS-layout zip (`config.yaml` + `engines.yaml` + files). */
    fun exportZip(out: OutputStream, selected: List<TtsVoice>) {
        ZipOutputStream(out.buffered()).use { zip ->
            fun put(name: String, bytes: ByteArray) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
            put("config.yaml", configYaml(selected.map { it.toSpeaker() }).toByteArray())
            put("engines.yaml", enginesYaml().toByteArray())
            zip.putNextEntry(ZipEntry("$ENGINE/avatar/"))
            zip.closeEntry()
            for (v in selected) {
                zip.putNextEntry(ZipEntry("$ENGINE/${v.id}/"))
                zip.closeEntry()
                put("$ENGINE/${v.id}/voice.npy", v.embedding.readBytes())
                v.avatar?.takeIf { it.isFile }?.let { put("$ENGINE/avatar/${v.id}.png", it.readBytes()) }
            }
        }
    }

    /** Removes an imported speaker: its files and its config row. Built-ins are never removed. */
    fun deleteVoice(root: File, voice: TtsVoice, builtinIds: Set<String>): Boolean {
        if (voice.builtin) return false
        File(root, "$ENGINE/${voice.id}").deleteRecursively()
        voice.avatar?.delete()
        val remaining = parse(root, builtinIds).voices.filter { it.id != voice.id }
        writeConfig(root, remaining.map { it.toSpeaker() })
        return true
    }

    /** Deletes several non-builtin voices and rewrites config.yaml once; returns how many went. */
    fun deleteVoices(root: File, voices: Collection<TtsVoice>, builtinIds: Set<String>): Int {
        val gone = voices.filter { !it.builtin }
        if (gone.isEmpty()) return 0
        for (v in gone) {
            File(root, "$ENGINE/${v.id}").deleteRecursively()
            v.avatar?.delete()
        }
        val goneIds = gone.map { it.id }.toSet()
        val remaining = parse(root, builtinIds).voices.filter { it.id !in goneIds }
        writeConfig(root, remaining.map { it.toSpeaker() })
        return gone.size
    }

    // ── writing ──────────────────────────────────────────────────────────────

    private fun TtsVoice.toSpeaker() = SpeakerRow(
        code = id, name = name, locale = locale, gender = gender, desc = desc,
        avatar = avatar?.name, engine = ENGINE,
    )

    fun writeConfig(root: File, rows: Collection<SpeakerRow>) {
        File(root, "config.yaml").apply { parentFile?.mkdirs(); writeText(configYaml(rows)) }
        invalidateCache()
    }

    fun writeEngines(root: File, extra: List<SpeakerRow> = emptyList()) {
        File(root, "engines.yaml").writeText(enginesYaml(extra))
        // engines.yaml is one of the two files [parse] answers from, so writing it drops the memo.
        invalidateCache()
    }

    fun configYaml(rows: Collection<SpeakerRow>): String {
        val byEngine = rows.groupBy { it.engine }
        val sb = StringBuilder()
        for ((engine, list) in byEngine) {
            sb.append(q(engine)).append(":\n")
            for (r in list) {
                sb.append("- code: ").append(q(r.code)).append('\n')
                sb.append("  name: ").append(q(r.name)).append('\n')
                sb.append("  locale: ").append(q(r.locale)).append('\n')
                sb.append("  gender: ").append(r.gender).append('\n')
                sb.append("  type: 0\n")
                sb.append("  speed: 1.0\n")
                sb.append("  volume: 1.0\n")
                sb.append("  pitch: 1.0\n")
                sb.append("  sampleRate: 44100\n")
                sb.append("  avatar: ").append(r.avatar?.let { q(it) } ?: "null").append('\n')
                sb.append("  desc: ").append(q(r.desc)).append('\n')
                sb.append("  param: ").append(q(r.code)).append('\n')
            }
        }
        return sb.toString()
    }

    fun enginesYaml(extra: List<SpeakerRow> = emptyList()): String {
        val sb = StringBuilder("engines:\n")
        sb.append(engineBlock(ENGINE, ENGINE_NAME, "本地 ZONOS3-Mini 神经语音（离线）"))
        for (e in extra) sb.append(engineBlock(e.engine, e.engineName, ""))
        return sb.toString()
    }

    private fun engineBlock(code: String, name: String, note: String): String = buildString {
        append("- code: ").append(q(code)).append('\n')
        append("  name: ").append(q(name)).append('\n')
        append("  type: 0\n")
        append("  url: ''\n")
        append("  header: ''\n")
        append("  param: ''\n")
        append("  note: ").append(q(note)).append('\n')
    }

    /** A YAML scalar that is always safe: double-quoted, with `"` and `\` escaped. */
    private fun q(s: String): String = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    private fun Map<*, *>.str(key: String): String? = this[key]?.toString()
}
