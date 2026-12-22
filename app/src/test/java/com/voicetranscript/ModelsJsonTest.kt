package com.voicetranscript

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Checks the real file that ships in the APK. */
class ModelsJsonTest {
    private val json = File("src/main/assets/models.json").readText()
    private val models = parseModels(json)

    @Test
    fun modelsOfOlderAppVersionsKeepIdAndPath() {
        // v0.4.0 stored these ids in the settings and the models under these paths.
        val legacy = mapOf(
            "BASE" to "ggml-base-q8_0.bin",
            "SMALL_5BIT" to "ggml-small-q5_1.bin",
            "SMALL_8BIT" to "ggml-small-q8_0.bin",
            "PARAKEET_V3" to "parakeet-tdt-0.6b-v3-int8",
        )
        assertEquals(legacy, models.associate { it.id to it.path }.filterKeys { it in legacy })
        assertEquals("BASE", models.first().id) // default selection
    }

    @Test
    fun idsAndPathsAreUnique() {
        assertEquals(models.size, models.distinctBy { it.id }.size)
        assertEquals(models.size, models.distinctBy { it.path }.size)
    }

    @Test
    fun filesMatchTheEngine() {
        models.forEach { model ->
            when (model.engine) {
                Engine.WHISPER -> assertEquals(model.id, 1, model.files.size)
                Engine.PARAKEET -> assertEquals(
                    model.id,
                    setOf("encoder.int8.onnx", "decoder.int8.onnx", "joiner.int8.onnx", "tokens.txt"),
                    model.files.map { it.name }.toSet()
                )
            }
        }
    }

    @Test
    fun filesArePinnedToCommitAndHash() {
        val url = Regex("https://huggingface\\.co/[^/]+/[^/]+/resolve/[0-9a-f]{40}/[^/?]+")
        models.flatMap { it.files }.forEach {
            assertTrue(it.url, url.matches(it.url))
            assertTrue(it.url, Regex("[0-9a-f]{64}").matches(it.sha256))
        }
    }

    @Test
    fun unknownEngineFailsLoudly() {
        assertThrows(IllegalArgumentException::class.java) { parseModels(json.replace("\"WHISPER\"", "\"X\"")) }
    }
}
