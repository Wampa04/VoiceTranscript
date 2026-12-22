package com.voicetranscript.data.filesystem

import android.content.Context
import com.voicetranscript.WhisperModel
import com.voicetranscript.parseModels
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.sync.withLock
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class WhisperModelManager @Inject constructor(
    @ApplicationContext private val context: Context
) {
    val models: List<WhisperModel> by lazy {
        parseModels(context.assets.open("models.json").bufferedReader().use { it.readText() })
    }

    fun getModelsDirectory(): File {
        return File(context.filesDir, "whisper_models").apply {
            if (!exists()) mkdirs()
        }
    }

    fun getModelFile(model: WhisperModel) = File(getModelsDirectory(), model.path)

    /** Unfinished download of [model], same kind (file or directory) as [getModelFile]. */
    fun getPartFile(model: WhisperModel) = File(getModelsDirectory(), model.path + ".part")

    fun isModelDownloaded(model: WhisperModel) = getModelFile(model).exists()

    /** Installed or partially downloaded, i.e. there is something to delete. */
    fun hasModelData(model: WhisperModel) = isModelDownloaded(model) || getPartFile(model).exists()

    /** Cancel a running download of [model] first; this waits until it has stopped writing. */
    suspend fun deleteModel(model: WhisperModel) = model.writeLock.withLock {
        getModelFile(model).deleteRecursively()
        getPartFile(model).deleteRecursively()
        Unit
    }
}
