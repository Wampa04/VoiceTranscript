package com.voicetranscript

import android.content.ContextWrapper
import com.sun.net.httpserver.HttpServer
import com.voicetranscript.data.filesystem.WhisperModelManager
import com.voicetranscript.data.remote.ModelDownloader
import com.voicetranscript.data.remote.ModelDownloader.DownloadState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetSocketAddress
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch

/** Download, verification and deletion on a real directory and HTTP server. */
class ModelStorageTest {
    @get:Rule
    val filesDir = TemporaryFolder()

    private val content = ByteArray(100_000) { (it % 251).toByte() }
    private val sha256 = MessageDigest.getInstance("SHA-256").digest(content).joinToString("") { "%02x".format(it) }
    private val ranges = mutableListOf<String?>()
    private val stall = CountDownLatch(1)

    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { ex ->
            ranges += ex.requestHeaders.getFirst("Range")
            val start = ranges.last()?.removePrefix("bytes=")?.removeSuffix("-")?.toInt() ?: 0
            if (start >= content.size) {
                ex.sendResponseHeaders(416, -1)
            } else {
                ex.sendResponseHeaders(if (start > 0) 206 else 200, (content.size - start).toLong())
                val half = (content.size - start) / 2
                ex.responseBody.write(content, start, half)
                ex.responseBody.flush()
                if (ex.requestURI.path == "/stall") stall.await()
                ex.responseBody.write(content, start + half, content.size - start - half)
            }
            ex.close()
        }
        start()
    }

    private val manager by lazy {
        WhisperModelManager(object : ContextWrapper(null) {
            override fun getFilesDir() = this@ModelStorageTest.filesDir.root
        })
    }
    private val modelsDir by lazy { File(filesDir.root, "whisper_models").apply { mkdirs() } }

    private fun file(name: String, hash: String = sha256) =
        ModelFile("http://127.0.0.1:${server.address.port}/$name", hash)

    private fun whisper(file: ModelFile) = WhisperModel("W", "W", Engine.WHISPER, "", "ggml-w.bin", listOf(file))

    private fun parakeet(vararg files: ModelFile) =
        WhisperModel("P", "P", Engine.PARAKEET, "", "parakeet-p", files.toList())

    private fun download(model: WhisperModel) =
        runBlocking { ModelDownloader(OkHttpClient(), manager).downloadModel(model).last() }

    @After
    fun tearDown() {
        stall.countDown()
        server.stop(0)
    }

    @Test
    fun resumesPartFileAndInstallsModel() {
        File(modelsDir, "ggml-w.bin.part").writeBytes(content.copyOf(40_000))
        val target = File(modelsDir, "ggml-w.bin")
        assertEquals(DownloadState.Success(target.absolutePath), download(whisper(file("w.bin"))))
        assertEquals(listOf<String?>("bytes=40000-"), ranges)
        assertArrayEquals(content, target.readBytes())
        assertEquals(listOf("ggml-w.bin"), modelsDir.list()!!.toList())
    }

    @Test
    fun resumesPartDirectoryAndInstallsModel() {
        val part = File(modelsDir, "parakeet-p.part").apply { mkdirs() }
        File(part, "a").writeBytes(content)
        File(part, "b").writeBytes(content.copyOf(40_000))
        val target = File(modelsDir, "parakeet-p")
        assertEquals(DownloadState.Success(target.absolutePath), download(parakeet(file("a"), file("b"))))
        assertEquals(listOf<String?>("bytes=100000-", "bytes=40000-"), ranges)
        assertArrayEquals(content, File(target, "b").readBytes())
        assertFalse(part.exists())
    }

    @Test
    fun wrongHashDeletesOnlyThatFileAndNextAttemptStartsClean() {
        val error = download(parakeet(file("a"), file("b", "0".repeat(64))))
        assertEquals(DownloadState.Error("Datei b beschädigt (falsche Prüfsumme)"), error)
        assertFalse(File(modelsDir, "parakeet-p").exists())
        assertEquals(listOf("a"), File(modelsDir, "parakeet-p.part").list()!!.toList())

        assertTrue(download(parakeet(file("a"), file("b"))) is DownloadState.Success)
        assertEquals(listOf(null, null, "bytes=100000-", null), ranges)
    }

    @Test
    fun installedModelIsNeitherLoadedNorHashedAgain() {
        File(modelsDir, "ggml-w.bin").writeText("installed by an older version")
        assertTrue(download(whisper(file("w.bin"))) is DownloadState.Success)
        assertTrue(ranges.isEmpty())
    }

    @Test
    fun partialDownloadIsStoredButNotInstalledAndCanBeDeleted() {
        val model = parakeet(file("a"))
        assertFalse(manager.hasModelData(model))
        File(modelsDir, "parakeet-p.part").mkdirs()
        File(modelsDir, "parakeet-p.part/a").writeText("x")
        assertTrue(manager.hasModelData(model))
        assertFalse(manager.isModelDownloaded(model))
        runBlocking { manager.deleteModel(model) }
        assertFalse(manager.hasModelData(model))
    }

    @Test
    fun deletingRemovesInstalledModelAndPartData() {
        File(modelsDir, "ggml-w.bin").writeText("x")
        File(modelsDir, "ggml-w.bin.part").writeText("x")
        runBlocking { manager.deleteModel(whisper(file("w.bin"))) }
        assertEquals(0, modelsDir.list()!!.size)
    }

    @Test
    fun deletingWaitsUntilCancelledDownloadStoppedWriting() = runBlocking {
        val model = whisper(file("stall"))
        val part = File(modelsDir, "ggml-w.bin.part")
        val download = launch(Dispatchers.Default) {
            ModelDownloader(OkHttpClient(), manager).downloadModel(model).collect {}
        }
        withTimeout(10_000) { while (part.length() == 0L) delay(10) }
        download.cancel()
        val deletion = launch(Dispatchers.Default) { manager.deleteModel(model) }
        delay(200)
        assertTrue("deleted under the running writer", part.exists() && deletion.isActive)
        stall.countDown()
        withTimeout(10_000) { deletion.join() }
        assertEquals(0, modelsDir.list()!!.size)
    }
}
