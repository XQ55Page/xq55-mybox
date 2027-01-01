package com.xq55.mybox

import android.os.Build
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

enum class NoteState { WRITING, SENDING, SENT, FAILED, BUSY }

/**
 * A note about an app, sent to XQ55.com's contact form when the person taps Send, and at no other time.
 * The site mails it to its owner and keeps nothing. Sending goes on when the phone is turned.
 */
object QuickNote {
    /** The site takes 1500 characters: the rest is for the app and device details. */
    const val MAX_NOTE = 1000

    private const val API = "https://xq55.com/wp-json/xq55x/v1/"
    /** The site asks for an address. Nothing is ever read or sent from this one. */
    private const val NO_ADDRESS = "no-reply@xq55.com"
    /** The site refuses a note sent less than 4 seconds after its pass was made, as a robot would. */
    private const val PASS_READY_MS = 5_000L
    private const val PASS_OLD_MS = 60 * 60_000L
    private const val TIMEOUT_MS = 15_000
    private const val TOO_MANY = 429

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val current = MutableStateFlow(NoteState.WRITING)
    val state: StateFlow<NoteState> = current.asStateFlow()

    private class Pass(val time: Long, val signature: String, val madeAt: Long)
    @Volatile private var pass: Pass? = null

    internal var connect: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection }

    /** What was written and has not arrived: sent and on its way, or left with Back. The next dialog about [app] starts with it. */
    class Draft(val app: String, val note: String, val email: String)
    private var draft: Draft? = null
    private var closed = false

    /** The dialog about [app] is open: what it starts with, when an earlier note about it did not arrive. */
    @Synchronized
    fun open(app: String): Draft? = draft?.takeIf { it.app == app }?.also { closed = false }

    /** The dialog was closed. An answer that comes later is not for the next one. */
    @Synchronized
    fun close() {
        closed = current.value == NoteState.SENDING
        if (!closed) draft = null
        writeAgain()
    }

    /** Back was pressed, which is easily done by mistake: what was written stays for the next time, while the store runs. */
    @Synchronized
    fun leave(app: String, note: String, email: String) {
        if (current.value != NoteState.SENDING && current.value != NoteState.SENT && note.isNotBlank()) {
            draft = Draft(app, note, email)
            writeAgain()
        } else close()
    }

    @Synchronized
    private fun finish(result: NoteState) {
        if (result == NoteState.SENT) draft = null
        current.value = if (closed) NoteState.WRITING else result
        closed = false
    }

    private fun writeAgain() {
        current.compareAndSet(NoteState.SENT, NoteState.WRITING)
        current.compareAndSet(NoteState.FAILED, NoteState.WRITING)
        current.compareAndSet(NoteState.BUSY, NoteState.WRITING)
    }

    /** Gets the site's pass while the note is being written, so that sending does not wait for it. */
    fun prepare(): Job = scope.launch {
        try {
            freshPass()
        } catch (e: IOException) {
            XLog.w("note: no pass yet, will ask again when sending", e)
        } catch (e: JSONException) {
            XLog.w("note: damaged pass, will ask again when sending", e)
        }
    }

    /** [report]: the details shown under the note. */
    fun send(app: String, note: String, email: String, report: String): Job? {
        val before = current.value
        if (before == NoteState.SENDING || !current.compareAndSet(before, NoteState.SENDING)) return null
        synchronized(this) {
            draft = Draft(app, note, email)
            closed = false
        }
        return scope.launch {
            val result = try {
                deliver(app, note, email, report)
            } catch (e: IOException) {
                XLog.w("note: not sent, network", e)
                NoteState.FAILED
            } catch (e: JSONException) {
                XLog.w("note: not sent, unexpected answer", e)
                NoteState.FAILED
            }
            finish(result)
        }
    }

    private suspend fun deliver(app: String, note: String, email: String, report: String): NoteState {
        val pass = freshPass()
        delay(PASS_READY_MS - (SystemClock.elapsedRealtime() - pass.madeAt))
        val body = JSONObject()
            .put("name", "XQ55 My Box").put("email", email.ifEmpty { NO_ADDRESS })
            .put("topic", "ملاحظة على $app").put("device", "${Build.MANUFACTURER} ${Build.MODEL}")
            .put("msg", listOfNotNull(note.take(MAX_NOTE), report, "لم يكتب بريدا للرد".takeIf { email.isEmpty() }).joinToString("\n\n"))
            .put("website", "").put("t", pass.time).put("s", pass.signature)
        val (code, answer) = request("contact", body)
        if (code == HttpURLConnection.HTTP_OK && JSONObject(answer).optBoolean("ok")) return NoteState.SENT
        this.pass = null // whatever was wrong, the next try starts anew
        XLog.w("note: refused, HTTP $code")
        return if (code == TOO_MANY) NoteState.BUSY else NoteState.FAILED
    }

    private fun freshPass(): Pass {
        pass?.let { if (SystemClock.elapsedRealtime() - it.madeAt < PASS_OLD_MS) return it }
        val (code, answer) = request("contact-token", null)
        if (code != HttpURLConnection.HTTP_OK) throw IOException("HTTP $code")
        val o = JSONObject(answer)
        return Pass(o.getLong("t"), o.getString("s"), SystemClock.elapsedRealtime()).also { pass = it }
    }

    /** Posts [body], or reads when there is none: the answer's code and text. */
    private fun request(path: String, body: JSONObject?): Pair<Int, String> {
        val conn = connect(URL(API + path)).apply {
            connectTimeout = TIMEOUT_MS
            readTimeout = TIMEOUT_MS
            useCaches = false
        }
        try {
            if (body != null) {
                conn.requestMethod = "POST"
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                conn.outputStream.use { it.write(body.toString().toByteArray()) }
            }
            val code = conn.responseCode
            val stream = if (code < HttpURLConnection.HTTP_BAD_REQUEST) conn.inputStream else conn.errorStream
            return code to stream?.bufferedReader()?.use { it.readText() }.orEmpty()
        } finally {
            conn.disconnect()
        }
    }

    internal fun resetForTest() {
        pass = null
        draft = null
        closed = false
        current.value = NoteState.WRITING
    }
}
