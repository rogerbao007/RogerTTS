package app.rogertts.speech

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrimPolicyTest {

    @Test
    fun `running low and critical ignore the keep-model preference`() {
        assertTrue(TrimPolicy.shouldRelease(TrimPolicy.RUNNING_LOW, keepModel = false))
        assertTrue(TrimPolicy.shouldRelease(TrimPolicy.RUNNING_LOW, keepModel = true))
        assertTrue(TrimPolicy.shouldRelease(TrimPolicy.RUNNING_CRITICAL, keepModel = false))
        assertTrue(TrimPolicy.shouldRelease(TrimPolicy.RUNNING_CRITICAL, keepModel = true))
    }

    @Test
    fun `ui hidden and deeper levels honour it`() {
        assertTrue(TrimPolicy.shouldRelease(TrimPolicy.UI_HIDDEN, keepModel = false))
        assertTrue(TrimPolicy.shouldRelease(40, keepModel = false)) // TRIM_MEMORY_BACKGROUND
        assertTrue(TrimPolicy.shouldRelease(60, keepModel = false)) // TRIM_MEMORY_MODERATE
        assertTrue(TrimPolicy.shouldRelease(80, keepModel = false)) // TRIM_MEMORY_COMPLETE
        assertFalse(TrimPolicy.shouldRelease(TrimPolicy.UI_HIDDEN, keepModel = true))
        assertFalse(TrimPolicy.shouldRelease(40, keepModel = true))
        assertFalse(TrimPolicy.shouldRelease(80, keepModel = true))
    }

    @Test
    fun `moderate warnings and unknown levels do not cost a reload`() {
        assertFalse(TrimPolicy.shouldRelease(5, keepModel = false))  // TRIM_MEMORY_RUNNING_MODERATE
        assertFalse(TrimPolicy.shouldRelease(5, keepModel = true))
        assertFalse(TrimPolicy.shouldRelease(0, keepModel = false))
        assertFalse(TrimPolicy.shouldRelease(-1, keepModel = false))
    }
}
