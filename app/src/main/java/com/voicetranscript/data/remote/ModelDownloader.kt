package com.voicetranscript.data.remote

import com.voicetranscript.data.filesystem.WhisperModelManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ModelDownloader @Inject constructor(
    private val okHttpClient: OkHttpClient,
    private val whisperModelManager: WhisperModelManager
) {
    private val baseUrl = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main"
    private val parakeetUrl =
        "https://huggingface.co/csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8/resolve/main"

    // Kleine Dateien zuerst, damit der Fortschrittsbalken am Ende den großen Encoder zeigt.
    private val parakeetFiles =
        listOf("tokens.txt", "decoder.int8.onnx", "joiner.int8.onnx", "encoder.int8.onnx")

    fun downloadModel(modelName: String): Flow<DownloadState> = flow {
        val modelFile = whisperModelManager.getModelFile(modelName)
        if (modelFile.exists()) {
            emit(DownloadState.Success(modelFile.absolutePath))
            return@flow
        }

        // Erst unter .part laden und am Ende umbenennen: ein abgebrochener Download gilt nie als fertig.
        val partFile = File(modelFile.path + ".part")
        try {
            emit(DownloadState.Downloading(0f))
            partFile.deleteRecursively()
            if (whisperModelManager.isParakeet(modelName)) {
                partFile.mkdirs()
                parakeetFiles.forEach { download("$parakeetUrl/$it", File(partFile, it)) }
            } else {
                download("$baseUrl/ggml-$modelName.bin", partFile)
            }
            if (!partFile.renameTo(modelFile)) throw IOException("Rename failed")
            emit(DownloadState.Success(modelFile.absolutePath))
        } catch (e: Exception) {
            partFile.deleteRecursively()
            emit(DownloadState.Error(e.message ?: "Unknown error"))
        }
    }.flowOn(Dispatchers.IO)

    private suspend fun FlowCollector<DownloadState>.download(url: String, target: File) {
        val request = Request.Builder().url(url).build()
        okHttpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("Unexpected code $response")

            val body = response.body ?: throw IOException("Empty response body")
            val totalBytes = body.contentLength()
            var downloadedBytes = 0L

            target.outputStream().use { output ->
                body.byteStream().use { input ->
                    val buffer = ByteArray(8192)
                    var bytesRead: Int
                    while (input.read(buffer).also { bytesRead = it } != -1) {
                        output.write(buffer, 0, bytesRead)
                        downloadedBytes += bytesRead
                        if (totalBytes > 0) {
                            emit(DownloadState.Downloading(downloadedBytes.toFloat() / totalBytes))
                        }
                    }
                }
            }
        }
    }

    sealed class DownloadState {
        data class Downloading(val progress: Float) : DownloadState()
        data class Success(val path: String) : DownloadState()
        data class Error(val message: String) : DownloadState()
    }
}
