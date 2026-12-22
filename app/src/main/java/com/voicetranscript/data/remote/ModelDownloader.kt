package com.voicetranscript.data.remote

import com.voicetranscript.data.filesystem.WhisperModelManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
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
        // Bei Fehlern bleibt .part liegen, damit "Erneut versuchen" dort weitermacht.
        val partFile = File(modelFile.path + ".part")
        try {
            emit(DownloadState.Downloading(0f))
            if (whisperModelManager.isParakeet(modelName)) {
                partFile.mkdirs()
                parakeetFiles.forEach { downloadResumable(okHttpClient, "$parakeetUrl/$it", File(partFile, it)) }
            } else {
                downloadResumable(okHttpClient, "$baseUrl/ggml-$modelName.bin", partFile)
            }
            if (!partFile.renameTo(modelFile)) throw IOException("Rename failed")
            emit(DownloadState.Success(modelFile.absolutePath))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emit(DownloadState.Error(e.message ?: "Unknown error"))
        }
    }.flowOn(Dispatchers.IO)

    sealed class DownloadState {
        data class Downloading(val progress: Float) : DownloadState()
        data class Success(val path: String) : DownloadState()
        data class Error(val message: String) : DownloadState()
    }
}

/**
 * Lädt [url] nach [target] und setzt einen vorhandenen Teil-Download per HTTP-Range fort
 * (Android kappt die Verbindung z.B. bei ausgeschaltetem Bildschirm).
 */
internal suspend fun FlowCollector<ModelDownloader.DownloadState>.downloadResumable(
    client: OkHttpClient,
    url: String,
    target: File
) {
    val existing = if (target.exists()) target.length() else 0L
    val request = Request.Builder().url(url)
        .apply { if (existing > 0) header("Range", "bytes=$existing-") }
        .build()
    client.newCall(request).execute().use { response ->
        if (response.code == 416) {
            // 416 auf "bytes=$existing-" heißt: Datei ist nicht größer als existing, also fertig.
            // Das HF-CDN schickt dabei keinen Content-Range; nennt ein Server eine andere Größe,
            // passt die Teildatei nicht und wird beim nächsten Versuch neu geladen.
            val size = response.header("Content-Range")?.substringAfter("*/", "")?.toLongOrNull()
            if (size == null || size == existing) return
            target.delete()
        }
        // Ohne URL: die signierte CDN-Adresse ist für die UI-Fehlermeldung zu lang.
        if (!response.isSuccessful) throw IOException("HTTP ${response.code} beim Laden von ${target.name}")

        val body = response.body ?: throw IOException("Empty response body")
        // 200 statt 206: Server ignoriert Range, also von vorn überschreiben.
        val resumed = response.code == 206
        var downloadedBytes = if (resumed) existing else 0L
        val totalBytes = body.contentLength().let { if (it > 0) it + downloadedBytes else it }

        FileOutputStream(target, resumed).use { output ->
            body.byteStream().use { input ->
                val buffer = ByteArray(8192)
                var bytesRead: Int
                while (input.read(buffer).also { bytesRead = it } != -1) {
                    output.write(buffer, 0, bytesRead)
                    downloadedBytes += bytesRead
                    if (totalBytes > 0) {
                        emit(ModelDownloader.DownloadState.Downloading(downloadedBytes.toFloat() / totalBytes))
                    }
                }
            }
        }
    }
}
