package app.rogertts.util

import java.security.MessageDigest

/**
 * One digest per thread: a sentence needs one small SHA-1 for its seed, and
 * `MessageDigest.getInstance` is a JCA provider lookup plus an object each time.
 */
private val digests = object : ThreadLocal<MessageDigest>() {
    override fun initialValue(): MessageDigest = MessageDigest.getInstance("SHA-1")
}

/** SHA-1 of [text], in hex: the file name of something kept under what it was made from. */
fun sha1(text: String): String = sha1Bytes(text).hex()

/** SHA-1 of [text] as raw bytes, for callers that need only a few of them. */
fun sha1Bytes(text: String): ByteArray {
    // ThreadLocal.get() is nullable in Kotlin's view of it; initialValue() makes it non-null.
    val digest = digests.get() ?: MessageDigest.getInstance("SHA-1").also { digests.set(it) }
    digest.reset()
    return digest.digest(text.toByteArray())
}

fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }
