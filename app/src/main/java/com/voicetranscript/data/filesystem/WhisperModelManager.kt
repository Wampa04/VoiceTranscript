package com.voicetranscript.data.filesystem

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class WhisperModelManager @Inject constructor(
    @ApplicationContext private val context: Context
) {
    fun getModelsDirectory(): File {
        return File(context.filesDir, "whisper_models").apply {
            if (!exists()) mkdirs()
        }
    }

    /** Whisper: eine ggml-Datei. Parakeet: ein Verzeichnis mit encoder/decoder/joiner/tokens. */
    fun getModelFile(modelName: String): File {
        return if (isParakeet(modelName)) File(getModelsDirectory(), modelName)
        else File(getModelsDirectory(), "ggml-$modelName.bin")
    }

    fun isParakeet(modelName: String) = modelName.startsWith("parakeet")

    fun isModelDownloaded(modelName: String): Boolean {
        return getModelFile(modelName).exists()
    }

    fun deleteModel(modelName: String): Boolean {
        return getModelFile(modelName).deleteRecursively()
    }
}
