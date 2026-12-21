package com.voicetranscript

import com.sun.net.httpserver.HttpServer
import com.voicetranscript.data.remote.downloadResumable
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress

class DownloadResumableTest {
    private val content = ByteArray(100_000) { (it % 251).toByte() }
    private var honorRange = true
    private var sendContentRangeOn416 = true
    private val ranges = mutableListOf<String?>()

    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/f") { ex ->
            val range = ex.requestHeaders.getFirst("Range")
            ranges += range
            val start = range?.removePrefix("bytes=")?.removeSuffix("-")?.toInt()
            when {
                !honorRange || start == null -> {
                    ex.sendResponseHeaders(200, content.size.toLong())
                    ex.responseBody.use { it.write(content) }
                }
                start >= content.size -> {
                    if (sendContentRangeOn416) ex.responseHeaders.add("Content-Range", "bytes */${content.size}")
                    ex.sendResponseHeaders(416, -1)
                    ex.close()
                }
                else -> {
                    ex.sendResponseHeaders(206, (content.size - start).toLong())
                    ex.responseBody.use { it.write(content, start, content.size - start) }
                }
            }
        }
        start()
    }
    private val url = "http://127.0.0.1:${server.address.port}/f"
    private val target = File.createTempFile("model", ".part")

    @After
    fun tearDown() {
        server.stop(0)
        target.delete()
    }

    private fun download() = runBlocking {
        flow { downloadResumable(OkHttpClient(), url, target) }.collect {}
    }

    @Test
    fun resumesFromPartialFile() {
        target.writeBytes(content.copyOf(40_000))
        download()
        assertEquals("bytes=40000-", ranges.single())
        assertArrayEquals(content, target.readBytes())
    }

    @Test
    fun overwritesWhenServerIgnoresRange() {
        honorRange = false
        target.writeBytes(content.copyOf(40_000))
        download()
        assertArrayEquals(content, target.readBytes())
    }

    @Test
    fun keepsCompleteFileOn416() {
        target.writeBytes(content)
        download()
        assertArrayEquals(content, target.readBytes())
    }

    @Test
    fun keepsCompleteFileOn416WithoutContentRange() {
        // Das HF-CDN (xet) schickt bei 416 keinen Content-Range-Header.
        sendContentRangeOn416 = false
        target.writeBytes(content)
        download()
        assertArrayEquals(content, target.readBytes())
    }

    @Test
    fun deletesPartialFileWhenServerReportsOtherSize() {
        target.writeBytes(content + ByteArray(10))
        val error = runCatching { download() }.exceptionOrNull()
        assertEquals("HTTP 416 beim Laden von ${target.name}", error?.message)
        assertEquals(false, target.exists())
    }

    @Test
    fun startsFreshWithoutPartialFile() {
        target.delete()
        download()
        assertEquals(null, ranges.single())
        assertArrayEquals(content, target.readBytes())
    }
}
