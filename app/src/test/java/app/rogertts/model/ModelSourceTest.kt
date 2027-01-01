package app.rogertts.model

import org.junit.Assert.assertEquals
import org.junit.Test

class ModelSourceTest {
    @Test
    fun `each source points at the same file in its own layout`() {
        val codec = ModelFile.CODEC
        assertEquals(
            "https://modelscope.cn/models/Zyphra/ZONOS3-Mini/resolve/master/gguf/zac-keep2.gguf",
            ModelSource.MODELSCOPE.url(codec),
        )
        assertEquals(
            "https://huggingface.co/Zyphra/ZONOS3-Mini/resolve/${codec.revision}/gguf/zac-keep2.gguf",
            ModelSource.HUGGINGFACE.url(codec),
        )
        assertEquals(
            "https://hf-mirror.com/Zyphra/ZONOS3-Mini/resolve/${codec.revision}/gguf/zac-keep2.gguf",
            ModelSource.HF_MIRROR.url(codec),
        )
    }
}
