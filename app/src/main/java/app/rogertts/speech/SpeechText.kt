package app.rogertts.speech

import app.rogertts.util.sha1Bytes
import app.rogertts.voice.Language

/**
 * What the text-to-speech engine sends to the model: the cleaned text, split where a
 * reader would breathe (see [speechPieces]), and a seed derived from content so the same
 * text in the same voice sounds the same every time it is spoken.
 */

/** Our own scene-break mark from the book format; not a word, so never read aloud. */
private const val SCENE_BREAK = "\u2042"

/**
 * The sampling seed: content-addressed, so the same sentence in the same voice is stable.
 *
 * The first six bytes of the digest as one 48-bit number — bit for bit the value the first
 * twelve hex characters used to be parsed back into, without formatting and parsing them.
 */
fun seedOf(voiceId: String, language: Language, text: String): Long {
    val digest = sha1Bytes("$voiceId|${language.code}|$text")
    var seed = 0L
    for (i in 0 until SEED_BYTES) seed = (seed shl 8) or (digest[i].toLong() and 0xFF)
    return seed
}

private const val SEED_BYTES = 6

private val URL_RE = Regex("""https?://[\w\-._~:/?#\[\]@!${'$'}&'*+,;=%]+""")
private val SPACES_RE = Regex("""\s+""")
private val BARE_BREAK_RE = Regex("""([^\s\p{P}])[ \t]*(?:\n|\z)""")

/**
 * A layout space with Chinese on at least one side and Chinese or a dash, ellipsis or
 * curly quote (U+2010–U+206F) on the other: "押花。 ——大概". Between two Latin words, or
 * a quote and a Latin word, the space is a word break and stays.
 */
private val CJK_GAP_RE = Regex(
    """(?<=[一-鿿぀-ヿ　-〿＀-￯])\s+(?=[一-鿿぀-ヿ　-〿＀-￯\u2010-\u206F])""" +
        """|(?<=[\u2010-\u206F])\s+(?=[一-鿿぀-ヿ　-〿＀-￯])"""
)

/**
 * The text as the voice gets it: the book's own words and punctuation, untouched where
 * the model can make sense of them. Dashes, ellipses, quotation marks and brackets are
 * how a book marks a pause, a trailing-off or a voice changing, and the model was
 * trained on text that has them; deleting them ran "他说——我不去" together as
 * "他说我不去". So the pauses are the model's to judge, and only three things change:
 * a link and our own scene-break mark go (they are not words), a paragraph that ends
 * without punctuation gets a full stop, and layout spaces between Chinese characters go.
 */
fun cleanForTts(text: String, stripEmoji: Boolean = false, dropBrackets: Boolean = false): String {
    var t = text
    if (dropBrackets) t = t.replace(BRACKETS_RE, "")
    if (stripEmoji) t = t.replace(EMOJI_RE, "")
    return t
    .replace(URL_RE, "")
    .replace(SCENE_BREAK, "")
    // A chunk can span paragraphs, and one ending without punctuation (a heading, a
    // line of verse) would otherwise run straight into the next with no pause at all.
    .replace(BARE_BREAK_RE) { m ->
        val last = m.groupValues[1]
        last + if (last[0].code in 0x2E80..0x9FFF) "。" else ". "
    }
    .replace(SPACES_RE, " ")
    .trim()
    .replace(CJK_GAP_RE, "")
}

private val BRACKETS_RE = Regex("""[（(\[【〔「『][^）)\]】〕」』]*[）)\]】〕」』]""")
private val EMOJI_RE = Regex("""[\x{1F000}-\x{1FAFF}\x{2600}-\x{27BF}\x{2B00}-\x{2BFF}\x{FE0F}\x{200D}\x{20E3}]""")

/**
 * Splits a Chinese passage into runs of Latin words and the rest, so the Latin runs can
 * go to the English voice ("我打开了 iPhone 的设置" -> 我打开了 / iPhone / 的设置).
 * Returns pairs of (text, isLatinRun); a run is Latin only when it has two or more
 * letters, so a lone "A" or a number stays with the Chinese voice.
 */
fun scriptSegments(text: String): List<Pair<String, Boolean>> {
    val out = mutableListOf<Pair<String, Boolean>>()
    val buf = StringBuilder()
    var latin = false
    fun flush() {
        if (buf.isEmpty()) return
        val s = buf.toString()
        val isLatin = latin && s.count { it in 'A'..'Z' || it in 'a'..'z' } >= 2
        if (out.isNotEmpty() && out.last().second == isLatin) {
            out[out.lastIndex] = (out.last().first + s) to isLatin
        } else {
            out += s to isLatin
        }
        buf.clear()
    }
    for (c in text) {
        val letter = c in 'A'..'Z' || c in 'a'..'z'
        if (letter || (latin && (c == '\'' || c == '-' || c == ' '))) {
            if (!latin) { flush(); latin = true }
            buf.append(c)
        } else if (latin && c in ",.!?;:") {
            buf.append(c)
        } else {
            if (latin) { flush(); latin = false }
            buf.append(c)
        }
    }
    flush()
    return out
}

/**
 * An overlong passage, cut where a reader would breathe, for the voice only.
 *
 * Like MultiTTS's 句长限制: beyond [maxUnits] the text is spoken as consecutive pieces
 * split at sentence ends and at commas, semicolons and colons, joined into one stream.
 * A sentence that is itself too long is cut where the length runs out (a clause without
 * any punctuation would otherwise go to the model whole and take long to start), and a
 * last piece too short to be spoken safely (see [MIN_PIECE_UNITS]) rides with the one
 * before.
 */
fun speechPieces(text: String, maxUnits: Int = MAX_PIECE_UNITS): List<String> {
    if (units(text) <= maxUnits) return listOf(text)
    val clauses = mutableListOf<String>()
    var start = 0
    text.forEachIndexed { i, c ->
        if (c in BREAKS) {
            clauses += text.substring(start, i + 1)
            start = i + 1
        }
    }
    if (start < text.length) clauses += text.substring(start)

    val pieces = mutableListOf<String>()
    val current = StringBuilder()
    // Units already in `current`: adding a clause used to mean building the concatenation and
    // measuring it again, which re-walked the whole piece for every clause. Clauses end at
    // punctuation (except the last, which is never followed by another), so the sums are the
    // same as re-measuring the joined text.
    var currentUnits = 0
    fun flush() {
        if (current.isNotBlank()) pieces += current.toString().trim()
        current.clear()
        currentUnits = 0
    }
    for (clause in clauses) {
        val clauseUnits = units(clause)
        if (clauseUnits > maxUnits) {
            flush()
            pieces += cutLongClause(clause, maxUnits)
            continue
        }
        if (current.isNotEmpty() && currentUnits + clauseUnits > maxUnits) flush()
        current.append(clause)
        currentUnits += clauseUnits
    }
    flush()
    if (pieces.size >= 2 && units(pieces.last()) < MIN_PIECE_UNITS) {
        pieces[pieces.lastIndex - 1] += pieces.removeAt(pieces.lastIndex)
    }
    return pieces.filter { it.isNotBlank() }
}

/** Cuts a clause that has no punctuation of its own into pieces of at most [maxUnits] characters. */
private fun cutLongClause(clause: String, maxUnits: Int): List<String> {
    val out = mutableListOf<String>()
    var i = 0
    while (i < clause.length) {
        var count = 0
        var end = i
        while (end < clause.length && count < maxUnits) {
            val cp = clause.codePointAt(end)
            end += Character.charCount(cp)
            count++
        }
        out += clause.substring(i, end)
        i = end
    }
    return out
}

/** CJK characters count one each, Latin words four — about the time each takes to say. */
internal fun units(text: String): Int {
    var cjk = 0
    var words = 0
    var inWord = false
    for (c in text) {
        when {
            c.code in 0x3400..0x9FFF || c.code in 0x3040..0x30FF -> { cjk++; inWord = false }
            c.isLetterOrDigit() -> { if (!inWord) words++; inWord = true }
            else -> inWord = false
        }
    }
    return cjk + words * 4
}

/**
 * The longest a piece may sound, in the model's 15 Hz frames. Ordinary speech uses about
 * three and a half frames per Chinese character; twice that and a margin is still well
 * short of what a runaway produces, and a runaway is cut to a few seconds instead of a
 * minute. Never above the model's own default of 2000, which its context is sized for.
 */
internal fun maxFrames(text: String): Int = minOf(30 + 7 * units(text), 2000)

/** As long as a chunk is, but for one holding a single longer sentence: see `ChapterText.STRETCH`. */
private const val MAX_PIECE_UNITS = 160

/** Given a few words alone, the model tends to echo the tail of the last one. */
private const val MIN_PIECE_UNITS = 40
private val CLAUSE_BREAKS = setOf('，', '；', '：', ',', ';', ':')
/** Sentence ends join the clause marks when a passage is too long to be one piece. */
private val BREAKS = CLAUSE_BREAKS + setOf('。', '！', '？', '!', '?', '…', '.', '\n')
