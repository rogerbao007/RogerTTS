package app.rogertts.speech

/**
 * What an `onTrimMemory` level asks of the loaded model.
 *
 * Kept free of android types so it can be unit-tested on the JVM; the level constants below
 * mirror `android.content.ComponentCallbacks2` exactly.
 */
object TrimPolicy {

    /** `TRIM_MEMORY_RUNNING_LOW`: the process is running low on memory. */
    const val RUNNING_LOW = 10

    /** `TRIM_MEMORY_RUNNING_CRITICAL`: the system is out of memory. */
    const val RUNNING_CRITICAL = 15

    /** `TRIM_MEMORY_UI_HIDDEN`: the app's UI just went off screen. */
    const val UI_HIDDEN = 20

    /**
     * True when this trim level means "give the model back".
     *
     * The two RUNNING levels are a memory emergency and ignore the user's "keep the model
     * loaded" preference: being OOM-killed mid-sentence (and losing the first sentence after a
     * reload) costs more than honouring the preference does. From [UI_HIDDEN] upwards the app is
     * merely in the background, so the preference decides. Levels below RUNNING_LOW (the
     * moderate warnings) are not worth a reload.
     */
    fun shouldRelease(level: Int, keepModel: Boolean): Boolean = when {
        level == RUNNING_LOW || level == RUNNING_CRITICAL -> true
        level >= UI_HIDDEN -> !keepModel
        else -> false
    }
}
