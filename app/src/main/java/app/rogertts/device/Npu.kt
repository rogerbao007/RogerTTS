package app.rogertts.device

import app.rogertts.speech.NativeTts
import app.rogertts.voice.Prefs
import javax.inject.Inject
import javax.inject.Singleton

/** The NPU as the settings page shows it. */
data class NpuState(
    /** What the reader chose. */
    val on: Boolean,
    /** Chosen, but it would not open, and the CPU is doing the work. */
    val failed: Boolean = false,
    /** Whether this phone has one we can use at all. */
    val supported: Boolean = true,
)

/**
 * Whether the models run on the phone's NPU: cooler and lighter on the battery than the CPU,
 * but new, and every generation of chip is a program of its own. So the user can turn it
 * off, and where wrong results have been reported (8 Gen 2's generation, llama.cpp issues
 * 31645 and 33009) it is off until they turn it on.
 */
@Singleton
class Npu @Inject constructor(private val prefs: Prefs) {
    private val generation: Int by lazy { if (DeviceProfile.supportsLocalModels) NativeTts.npuGeneration() else 0 }
    @Volatile private var failed = false

    /** The NPU program's generation this phone's chip needs (73..81), 0 when unsupported. */
    val program: Int get() = generation

    /** Whether the codec actually opened on the NPU last time; null before any engine opened. */
    @Volatile var actual: Boolean? = null
        private set

    val supported: Boolean get() = generation != 0

    /** For the engines, asked each time they are about to work. */
    fun wanted(): Boolean = generation != 0 && (prefs.npu ?: (generation >= 75))

    fun state(): NpuState {
        if (generation == 0) return NpuState(on = false, supported = false)
        val on = wanted()
        return NpuState(on = on, failed = on && failed, supported = true)
    }

    /** An engine has opened: did the NPU take it? */
    fun opened(wanted: Boolean, onNpu: Boolean) {
        failed = wanted && !onNpu
        actual = onNpu
    }

    fun set(on: Boolean) {
        failed = false
        prefs.npu = on
    }
}
