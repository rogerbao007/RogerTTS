package app.rogertts.voice

/**
 * The two languages the voice speaks. Decides which default voice a request gets and
 * how digits and symbols are read out.
 */
enum class Language(val code: String, val label: String) {
    ZH("zh", "中文"),
    EN("en", "English");

    companion object {
        fun fromTag(tag: String?): Language? = when {
            tag == null -> null
            tag.startsWith("zh") -> ZH
            tag.startsWith("en") -> EN
            else -> null
        }
    }
}
