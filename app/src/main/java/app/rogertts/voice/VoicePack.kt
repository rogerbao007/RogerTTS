package app.rogertts.voice

import app.rogertts.util.Json
import org.yaml.snakeyaml.Yaml
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * The voice pack format on disk (`rogertts/1`): `pack.json` (format, name, one row per
 * voice) beside `voices/<id>/voice.npy` (the 192-float speaker embedding), an optional
 * `voices/<id>/codes.npy` (the reference clip's ZAC-1 codes, int32 [frames, 10], read
 * only when the voice is in reference mode) and an optional `avatars/<id>.png`.
 *
 * Pure file code so it can be unit-tested on the JVM; [VoiceStore] adds the Android
 * parts (assets, filesDir). Older installs and MultiTTS packs used `config.yaml` +
 * `zonos3/<code>/voice.npy`; [migrateLegacy] converts that layout once and it is never
 * written again — MultiTTS compatibility was dropped because the new fields (codes,
 * cfgScale, seed) have nowhere to live in its YAML schema.
 */
object VoicePack {
    const val FORMAT = "rogertts/1"
    const val MODE_EMBEDDING = "embedding"
    const val MODE_REFERENCE = "reference"

    private const val MAX_ENTRY_BYTES = 4L * 1024 * 1024
    private const val MAX_TOTAL_BYTES = 32L * 1024 * 1024

    class Parsed(val voices: List<TtsVoice>)

    /** What an import did, for the message on the settings page. */
    data class ImportResult(val added: Int, val skipped: Int = 0, val error: String? = null)

    private class CacheEntry(
        val dir: File,
        val length: Long,
        val modified: Long,
        val builtinIds: Set<String>,
        val parsed: Parsed,
    )

    private val cacheLock = Any()

    @Volatile
    private var cache: CacheEntry? = null

    private fun packFile(dir: File): File = File(dir, "pack.json")

    private fun voiceDir(dir: File, id: String): File = File(dir, "voices/$id")

    fun parse(dir: File, builtinIds: Set<String>): Parsed {
        // Parsing stats one voice.npy per speaker (~1400 with a 700-voice pack) while the
        // answer only changes when pack.json does, so key the memo on pack.json itself
        // and let every writer invalidate it explicitly.
        val file = packFile(dir)
        val exists = file.isFile
        val length = if (exists) file.length() else -1L
        val modified = if (exists) file.lastModified() else 0L
        synchronized(cacheLock) {
            val hit = cache
            if (hit != null && hit.dir == dir && hit.length == length && hit.modified == modified &&
                hit.builtinIds == builtinIds
            ) {
                return hit.parsed
            }
            val parsed = parseUncached(dir, builtinIds)
            cache = CacheEntry(dir, length, modified, builtinIds, parsed)
            return parsed
        }
    }

    /** Drops the memoized [parse] result; any writer of pack.json calls this. */
    fun invalidateCache() {
        synchronized(cacheLock) { cache = null }
    }

    private fun parseUncached(dir: File, builtinIds: Set<String>): Parsed {
        val manifest = runCatching { Json.parse(packFile(dir).readText()) as? Map<*, *> }.getOrNull()
            ?: return Parsed(emptyList())
        val rows = manifest["voices"] as? List<*> ?: return Parsed(emptyList())
        val out = mutableListOf<TtsVoice>()
        for (row in rows) {
            val m = row as? Map<*, *> ?: continue
            val id = m["id"] as? String ?: continue
            val folder = voiceDir(dir, id)
            val npy = File(folder, "voice.npy")
            if (!npy.isFile) continue
            val codes = File(folder, "codes.npy").takeIf { it.isFile }
            val avatar = File(dir, "avatars/$id.png").takeIf { it.isFile }
            val mode = (m["mode"] as? String)?.takeIf { it == MODE_REFERENCE || it == MODE_EMBEDDING }
                ?: MODE_EMBEDDING
            out += TtsVoice(
                id = id,
                name = m["name"] as? String ?: id,
                locale = (m["locale"] as? String)?.takeIf { it.isNotBlank() } ?: "zh-CN",
                gender = (m["gender"] as? Number)?.toInt() ?: 0,
                desc = m["desc"] as? String ?: "",
                embedding = npy,
                codes = codes,
                avatar = avatar,
                builtin = id in builtinIds,
                mode = mode,
                cfgScale = (m["cfgScale"] as? Number)?.toFloat()?.coerceIn(0f, 5f) ?: 1f,
                seed = (m["seed"] as? Number)?.toLong() ?: 0L,
            )
        }
        return Parsed(out)
    }

    /** The pack name stored in pack.json (what an export keeps). */
    fun packName(dir: File): String =
        runCatching { (Json.parse(packFile(dir).readText()) as? Map<*, *>)?.get("name") as? String }
            .getOrNull()?.takeIf { it.isNotBlank() } ?: "RogerTTS"

    private fun rowOf(v: TtsVoice): Map<String, Any?> {
        val m = LinkedHashMap<String, Any?>()
        m["id"] = v.id
        m["name"] = v.name
        m["locale"] = v.locale
        m["gender"] = v.gender
        m["desc"] = v.desc
        if (v.mode != MODE_EMBEDDING) m["mode"] = v.mode
        if (v.cfgScale != 1f) m["cfgScale"] = v.cfgScale
        if (v.seed != 0L) m["seed"] = v.seed
        return m
    }

    private fun manifestOf(voices: List<TtsVoice>, name: String): String = Json.write(
        linkedMapOf<String, Any?>(
            "format" to FORMAT,
            "name" to name.ifBlank { "RogerTTS" },
            "voices" to voices.map { rowOf(it) },
        ),
    ) + "\n"

    /** Writes pack.json from [voices]; the voice files themselves must already be in place. */
    fun writePack(root: File, voices: List<TtsVoice>, name: String = "") {
        packFile(root).apply { parentFile?.mkdirs(); writeText(manifestOf(voices, name)) }
        invalidateCache()
    }

    /**
     * Reads a `rogertts/1` zip: `pack.json`, `voices/<id>/voice.npy`, an optional
     * `codes.npy` and `avatars/<id>.png`, then copies every voice into [root], renaming
     * a colliding id to `id_2`. A pack wrapped in one extra folder is found too.
     */
    fun importZip(input: InputStream, root: File, tmp: File, builtinIds: Set<String>): ImportResult {
        tmp.deleteRecursively()
        tmp.mkdirs()
        try {
            val skippedFiles = unzip(input, tmp)
            val manifestFile = findManifest(tmp) ?: return ImportResult(
                0, skippedFiles.size, "压缩包里没有 pack.json（跳过 ${skippedFiles.size} 个文件）",
            )
            val base = manifestFile.parentFile!!
            val manifest = runCatching { Json.parse(manifestFile.readText()) as? Map<*, *> }.getOrNull()
                ?: return ImportResult(0, 0, "pack.json 解析失败")
            val format = manifest["format"] as? String
            if (format != null && format != FORMAT) return ImportResult(0, 0, "不支持的音色包格式：$format")
            val rows = manifest["voices"] as? List<*> ?: emptyList<Any?>()
            val existing = parse(root, builtinIds).voices
            val out = existing.toMutableList()
            val used = existing.map { it.id }.toMutableSet()
            var added = 0
            var skipped = skippedFiles.size
            for (row in rows) {
                val m = row as? Map<*, *> ?: continue
                val code = m["id"] as? String ?: continue
                val srcDir = File(base, "voices/$code")
                val npy = File(srcDir, "voice.npy")
                if (!npy.isFile) { skipped++; continue }
                var newCode = code
                var n = 2
                while (newCode in used) newCode = "${code}_${n++}"
                used += newCode
                val destDir = voiceDir(root, newCode)
                destDir.mkdirs()
                val destNpy = File(destDir, "voice.npy")
                npy.copyTo(destNpy, overwrite = true)
                var codes: File? = null
                File(srcDir, "codes.npy").takeIf { it.isFile }?.let { src ->
                    val dest = File(destDir, "codes.npy")
                    src.copyTo(dest, overwrite = true)
                    codes = dest
                }
                var avatar: File? = null
                File(base, "avatars/$code.png").takeIf { it.isFile }?.let { src ->
                    val dest = File(root, "avatars/$newCode.png")
                    dest.parentFile?.mkdirs()
                    src.copyTo(dest, overwrite = true)
                    avatar = dest
                }
                val mode = (m["mode"] as? String)?.takeIf { it == MODE_REFERENCE || it == MODE_EMBEDDING }
                    ?: MODE_EMBEDDING
                out += TtsVoice(
                    id = newCode,
                    name = m["name"] as? String ?: newCode,
                    locale = (m["locale"] as? String)?.takeIf { it.isNotBlank() } ?: "zh-CN",
                    gender = (m["gender"] as? Number)?.toInt() ?: 0,
                    desc = m["desc"] as? String ?: "",
                    embedding = destNpy,
                    codes = codes,
                    avatar = avatar,
                    builtin = false,
                    mode = mode,
                    cfgScale = (m["cfgScale"] as? Number)?.toFloat()?.coerceIn(0f, 5f) ?: 1f,
                    seed = (m["seed"] as? Number)?.toLong() ?: 0L,
                )
                added++
            }
            if (added > 0) writePack(root, out, manifest["name"] as? String ?: "")
            if (added == 0) {
                return ImportResult(0, skipped, "包里没有可用的音色（需要 voices/<id>/voice.npy）")
            }
            return ImportResult(added, skipped)
        } catch (e: Exception) {
            return ImportResult(0, 0, e.message ?: "导入失败")
        } finally {
            tmp.deleteRecursively()
        }
    }

    private fun findManifest(dir: File): File? {
        if (packFile(dir).isFile) return packFile(dir)
        // A pack wrapped in one extra folder: look one level down.
        val sub = dir.listFiles { f -> f.isDirectory }?.firstOrNull { packFile(it).isFile }
        return sub?.let { packFile(it) }
    }

    /**
     * Copies only what a voice import needs out of the zip: pack.json, `voices/<id>/voice.npy`,
     * `voices/<id>/codes.npy` and `avatars/<id>.png`. Everything else is skipped while
     * streaming so a foreign archive cannot fill the phone's cache. Returns the skipped names.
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
        if (base == "pack.json") return parts.size <= 2
        if (base == "voice.npy" || base == "codes.npy") {
            return parts.size >= 3 && parts.size <= 4 && parts[parts.size - 3] == "voices"
        }
        if (base.endsWith(".png") && parts.size >= 2 && parts.size <= 3) {
            return parts[parts.size - 2] == "avatars"
        }
        return false
    }

    /** Writes the selected voices as a `rogertts/1` zip. */
    fun exportZip(out: OutputStream, selected: List<TtsVoice>, name: String = "") {
        ZipOutputStream(out.buffered()).use { zip ->
            fun put(name: String, bytes: ByteArray) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
            put("pack.json", manifestOf(selected, name).toByteArray())
            for (v in selected) {
                put("voices/${v.id}/voice.npy", v.embedding.readBytes())
                v.codes?.takeIf { it.isFile }?.let { put("voices/${v.id}/codes.npy", it.readBytes()) }
                v.avatar?.takeIf { it.isFile }?.let { put("avatars/${v.id}.png", it.readBytes()) }
            }
        }
    }

    /** Removes an imported speaker: its folder, avatar and manifest row. Built-ins are never removed. */
    fun deleteVoice(root: File, voice: TtsVoice, builtinIds: Set<String>): Boolean {
        if (voice.builtin) return false
        val name = packName(root)
        val remaining = parse(root, builtinIds).voices.filter { it.id != voice.id }
        voiceDir(root, voice.id).deleteRecursively()
        voice.avatar?.delete()
        writePack(root, remaining, name)
        return true
    }

    /** Deletes several non-builtin voices and rewrites pack.json once; returns how many went. */
    fun deleteVoices(root: File, voices: Collection<TtsVoice>, builtinIds: Set<String>): Int {
        val gone = voices.filter { !it.builtin }
        if (gone.isEmpty()) return 0
        val name = packName(root)
        val goneIds = gone.map { it.id }.toSet()
        val remaining = parse(root, builtinIds).voices.filter { it.id !in goneIds }
        for (v in gone) {
            voiceDir(root, v.id).deleteRecursively()
            v.avatar?.delete()
        }
        writePack(root, remaining, name)
        return gone.size
    }

    /**
     * Converts the old MultiTTS layout (`config.yaml` + `engines.yaml` +
     * `zonos3/<code>/voice.npy` + `zonos3/avatar/<code>.png`) into `rogertts/1` in place:
     * copies the voice files under `voices/`, writes pack.json, then removes the old
     * files. Returns true when a migration ran.
     */
    fun migrateLegacy(root: File, builtinIds: Set<String>): Boolean {
        if (packFile(root).isFile) return false
        val config = File(root, "config.yaml")
        if (!config.isFile) return false
        val voices = mutableListOf<TtsVoice>()
        val parsed = runCatching {
            Yaml().load<Any>(TAG_RE.replace(decode(config.readBytes()), ""))
        }.getOrNull() as? Map<*, *>
        if (parsed != null) {
            for ((engineKey, list) in parsed) {
                val engine = engineKey as? String ?: continue
                val rows = list as? List<*> ?: continue
                for (row in rows) {
                    val m = row as? Map<*, *> ?: continue
                    val code = m.str("code") ?: continue
                    val npy = File(root, "$engine/$code/voice.npy")
                    if (!npy.isFile) continue
                    val destDir = voiceDir(root, code)
                    destDir.mkdirs()
                    val destNpy = File(destDir, "voice.npy")
                    npy.copyTo(destNpy, overwrite = true)
                    var avatar: File? = null
                    File(root, "$engine/avatar/$code.png").takeIf { it.isFile }?.let { src ->
                        val dest = File(root, "avatars/$code.png")
                        dest.parentFile?.mkdirs()
                        src.copyTo(dest, overwrite = true)
                        avatar = dest
                    }
                    voices += TtsVoice(
                        id = code,
                        name = m.str("name") ?: code,
                        locale = m.str("locale")?.takeIf { it.isNotBlank() } ?: "zh-CN",
                        gender = m.str("gender")?.toIntOrNull() ?: 0,
                        desc = m.str("desc") ?: "",
                        embedding = destNpy,
                        avatar = avatar,
                        builtin = code in builtinIds,
                    )
                }
            }
        }
        writePack(root, voices, "RogerTTS")
        // The new layout is written; drop the old files only now.
        config.delete()
        File(root, "engines.yaml").delete()
        File(root, "zonos3").deleteRecursively()
        return true
    }

    private val TAG_RE = Regex("!![^\\s]+")

    /** MultiTTS packs are UTF-8; some tools save GBK, which Android's decoder guesses. */
    private fun decode(bytes: ByteArray): String = String(bytes, Charsets.UTF_8).let {
        if (it.contains('\uFFFD')) String(bytes, charset("GB18030")) else it
    }

    private fun Map<*, *>.str(key: String): String? = this[key]?.toString()
}
