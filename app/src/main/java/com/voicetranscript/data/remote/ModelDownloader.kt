package com.voicetranscript.data.remote

import com.voicetranscript.Engine
import com.voicetranscript.ModelFile
import com.voicetranscript.WhisperModel
import com.voicetranscript.data.filesystem.WhisperModelManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ModelDownloader @Inject constructor(
    private val okHttpClient: OkHttpClient,
    private val whisperModelManager: WhisperModelManager
) {
    fun downloadModel(model: WhisperModel): Flow<DownloadState> = flow {
        model.writeLock.withLock {
            val modelFile = whisperModelManager.getModelFile(model)
            if (modelFile.exists()) {
                emit(DownloadState.Success(modelFile.absolutePath))
                return@withLock
            }

            // Erst unter .part laden und am Ende umbenennen: ein abgebrochener Download gilt nie als fertig.
            // Bei Fehlern bleibt .part liegen, damit "Erneut versuchen" dort weitermacht.
            val partFile = whisperModelManager.getPartFile(model)
            try {
                emit(DownloadState.Downloading(0f))
                if (model.engine == Engine.PARAKEET) partFile.mkdirs()
                model.files.forEach {
                    val target = if (model.engine == Engine.PARAKEET) File(partFile, it.name) else partFile
                    downloadResumable(okHttpClient, it.url, target)
                    verifySha256(target, it)
                }
                if (!partFile.renameTo(modelFile)) throw IOException("Rename failed")
                emit(DownloadState.Success(modelFile.absolutePath))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                emit(DownloadState.Error(e.message ?: "Unknown error"))
            }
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

/** Deletes [target] on a mismatch, otherwise every retry would resume the same corrupt file. */
private suspend fun verifySha256(target: File, file: ModelFile) {
    val digest = MessageDigest.getInstance("SHA-256")
    target.inputStream().use { input ->
        val buffer = ByteArray(64 * 1024)
        var bytesRead: Int
        while (input.read(buffer).also { bytesRead = it } != -1) {
            currentCoroutineContext().ensureActive()
            digest.update(buffer, 0, bytesRead)
        }
    }
    if (digest.digest().joinToString("") { "%02x".format(it) } != file.sha256) {
        target.delete()
        throw IOException("Datei ${file.name} beschädigt (falsche Prüfsumme)")
    }
}
