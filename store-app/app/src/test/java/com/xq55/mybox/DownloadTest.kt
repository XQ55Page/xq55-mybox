package com.xq55.mybox

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** Downloads that are cut, continued or cancelled, and the apps the store tells about. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DownloadTest {
    private val bytes = ByteArray(300_000) { (it * 7 + it / 251).toByte() }
    private val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    private val out get() = File(RuntimeEnvironment.getApplication().cacheDir, "a.apk")
    private val asked = mutableListOf<Long>()

    private fun app(pkg: String = "com.xq55.test", size: Long = bytes.size.toLong()) =
        StoreApp(pkg, "Test", 2, "1.1", "https://github.com/a.apk", null, "", size, "", 26)

    @Before fun clean() { out.delete() }

    private class Fake(val code: Int, val range: String?, val body: InputStream) : HttpURLConnection(URL("https://github.com/")) {
        override fun getResponseCode() = code
        override fun getInputStream() = body
        override fun getHeaderField(name: String) = if (name == "Content-Range") range else null
        override fun getContentLengthLong() = -1L
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy() = false
    }

    /** Gives up to [stop], then the connection breaks. */
    private fun cut(from: Int, stop: Int) = object : InputStream() {
        var at = from
        override fun read(): Int = throw UnsupportedOperationException()
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (at >= stop) throw IOException("cut")
            val n = minOf(len, stop - at)
            bytes.copyInto(b, off, at, at + n); at += n
            return n
        }
    }

    private fun server(ranges: Boolean = true, stop: Int = bytes.size) = { _: String, from: Long ->
        asked += from
        val start = if (ranges) from.toInt() else 0
        Fake(if (start > 0) 206 else 200, if (start > 0) "bytes $start-${bytes.size - 1}/${bytes.size}" else null,
            if (stop < bytes.size) cut(start, stop) else ByteArrayInputStream(bytes, start, bytes.size - start))
    }

    private fun cutAt(stop: Int) = runBlocking {
        try { Installer.fetch(app(), out, server(stop = stop)); fail("not cut") } catch (_: IOException) {}
        assertEquals(stop.toLong(), out.length())
    }

    @Test fun aCutDownloadContinuesWhereItStopped() = runBlocking {
        cutAt(100_000)
        assertEquals(sha, Installer.fetch(app(), out, server()))
        assertArrayEquals(bytes, out.readBytes())
        assertEquals(listOf(0L, 100_000L), asked)
    }

    @Test fun aServerThatStartsOverIsFollowed() = runBlocking {
        cutAt(100_000)
        assertEquals(sha, Installer.fetch(app(), out, server(ranges = false)))
        assertArrayEquals(bytes, out.readBytes())
    }

    @Test fun aCompleteFileIsNotDownloadedAgain() = runBlocking {
        out.writeBytes(bytes)
        assertEquals(sha, Installer.fetch(app(), out, server()))
        assertTrue(asked.isEmpty())
    }

    @Test fun aShortAnswerIsNotTakenAsTheWholeFile() = runBlocking {
        val short = { _: String, _: Long -> Fake(200, null, ByteArrayInputStream(bytes, 0, 5000)) }
        try { Installer.fetch(app(), out, short); fail("accepted") } catch (_: IOException) {}
    }

    @Test fun aFileLargerThanTheIndexSaysIsRefused() = runBlocking {
        try { Installer.fetch(app(size = 1000), out, server()); fail("accepted") } catch (_: VerificationException) {}
    }

    @Test fun cancellingStopsTheDownload() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val endless = object : InputStream() {
            override fun read() = 0
            override fun read(b: ByteArray, off: Int, len: Int): Int { started.complete(Unit); Thread.sleep(1); return minOf(len, 10) }
        }
        val job = launch(Dispatchers.IO) { Installer.fetch(app(size = Long.MAX_VALUE), out, { _, _ -> Fake(200, null, endless) }) }
        started.await()
        job.cancel()
        job.join()
        assertTrue(job.isCancelled)
        Installer.cancel("com.xq55.nothing") // nothing under way: no effect
        assertNull(Installer.tasks.value["com.xq55.nothing"])
    }

    @Test fun aSilentNetworkGetsAnAnswerInTime() = runBlocking {
        assertEquals("here", StoreRepository.withDeadline(5_000) { "here" })
        val start = System.nanoTime()
        try { StoreRepository.withDeadline(200) { Thread.sleep(5_000); "late" }; fail("waited") } catch (_: IOException) {}
        assertTrue((System.nanoTime() - start) / 1_000_000 < 3_000)
        // A failure comes through as it is.
        try { StoreRepository.withDeadline(5_000) { throw IOException("cut") }; fail("accepted") } catch (e: IOException) { assertEquals("cut", e.message) }
    }

    @Test fun onlyAppsAddedLaterAreNew() {
        val ctx = RuntimeEnvironment.getApplication()
        val a = app("com.xq55.a"); val b = app("com.xq55.b"); val soon = app("com.xq55.soon").copy(available = false)
        assertTrue(Settings.newApps(ctx, listOf(a, soon)).isEmpty())
        assertEquals(listOf(b), Settings.newApps(ctx, listOf(a, b, soon)))
        assertTrue(Settings.newApps(ctx, listOf(a, b, soon)).isEmpty())
        val ready = soon.copy(available = true)
        assertEquals(listOf(ready), Settings.newApps(ctx, listOf(a, b, ready)))
    }
}
