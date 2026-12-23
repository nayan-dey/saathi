package com.yumelabs.saathi

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * One Gemini Live session over a WebSocket (the BidiGenerateContent endpoint).
 * Up: 16 kHz microphone audio, JPEG pictures of the screen, tool results, typed text.
 * Down: 24 kHz speech, transcripts of both sides, and requests to run a tool.
 * Listener methods are called on a network thread.
 */
class GeminiLive(
    private val apiKey: String,
    model: String,
    private val listener: Listener,
) {
    interface Listener {
        fun onReady()
        fun onAudio(pcm: ByteArray)
        fun onInterrupted()
        fun onTurnComplete()
        fun onHeard(text: String)
        fun onSaid(text: String)
        fun onToolCall(id: String, name: String, args: JSONObject)
        fun onToolCancelled(ids: List<String>)

        /** Something the user should know that does not end the session. */
        fun onNotice(text: String)
        fun onClosed(reason: String)
    }

    private val modelPath = if (model.startsWith("models/")) model else "models/$model"
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    @Volatile private var socket: WebSocket? = null
    @Volatile private var ready = false
    @Volatile private var finished = false

    /** True when the connection was made with the bare setup, which limits how long it lasts. */
    @Volatile private var trimmed = false

    /** True when the model would not accept the request for a transcript of the user's speech. */
    @Volatile private var deaf = false

    /** True when the model would not accept actions it has to wait on. */
    @Volatile private var notWaiting = false

    fun connect() = open(attempt = 0)

    private fun open(attempt: Int) {
        val url = "wss://generativelanguage.googleapis.com/ws/" +
            "google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=" +
            URLEncoder.encode(apiKey, "UTF-8")
        socket = client.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
            private var opened = false

            override fun onOpen(webSocket: WebSocket, response: Response) {
                opened = true
                webSocket.send(setupMessage(attempt).toString())
            }

            override fun onMessage(webSocket: WebSocket, text: String) = handle(text)

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) = handle(bytes.utf8())

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
                ended(webSocket, reason.ifBlank { "Gemini closed the connection (code $code)." }, attempt, opened)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                ended(webSocket, reason.ifBlank { "Gemini closed the connection (code $code)." }, attempt, opened)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val reason = if (response != null) {
                    "Gemini refused the connection (HTTP ${response.code} ${response.message})."
                } else {
                    "Could not reach Gemini: ${t.message ?: t.javaClass.simpleName}"
                }
                // A connection that never opened was not turned down over the setup, so no retry.
                ended(webSocket, reason, attempt, opened = false)
            }
        })
    }

    /**
     * The setup asks for three optional things: a transcript of what the user says, actions the
     * model waits on, and trimming of old context, without which a session that includes the
     * screen ends after two minutes. If Gemini closes the connection before it is ready, the
     * setup is sent again with one fewer of them each time, in that order, down to only the
     * fields every Live model accepts.
     */
    private fun ended(webSocket: WebSocket, reason: String, attempt: Int, opened: Boolean) {
        if (webSocket !== socket || finished) return
        if (!ready && opened && attempt < LAST_ATTEMPT && !isAccountProblem(reason)) {
            open(attempt + 1)
            return
        }
        finished = true
        ready = false
        listener.onClosed(explain(reason))
    }

    private fun isAccountProblem(reason: String): Boolean {
        val text = reason.lowercase()
        return listOf("api key", "api_key", "unauthenticated", "permission", "quota", "exhausted", "billing", "not found")
            .any { it in text }
    }

    /** Puts a plain sentence in front of Google's own wording for the common failures. */
    private fun explain(reason: String): String {
        if (reason.startsWith("Could not reach")) return reason // no network: nothing to do with the key
        val text = reason.lowercase()
        val hint = when {
            "api key" in text || "api_key" in text || "unauthenticated" in text || "http 401" in text ||
                "http 403" in text || "permission" in text ->
                "Google did not accept the API key. Check it in step 1."
            "quota" in text || "exhausted" in text || "http 429" in text ->
                "The free allowance for this model is used up for now. Wait a minute, or pick another model."
            "not found" in text || "not supported" in text || "http 404" in text ->
                "This key cannot use the model ${modelPath.removePrefix("models/")}. " +
                    "Tap \"Check key and find models\" and pick one from the list."
            else -> return reason
        }
        return "$hint ($reason)"
    }

    private fun setupMessage(attempt: Int): JSONObject {
        val setup = JSONObject()
            .put("model", modelPath)
            .put("generationConfig", JSONObject().put("responseModalities", JSONArray().put("AUDIO")))
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", Tools.SYSTEM_PROMPT))))
            .put("tools", JSONArray().put(JSONObject().put("functionDeclarations", Tools.declarations(waitForResult = attempt < 2))))
            .put("outputAudioTranscription", JSONObject())
        if (attempt == 0) setup.put("inputAudioTranscription", JSONObject())
        if (attempt < LAST_ATTEMPT) {
            setup.put("contextWindowCompression", JSONObject().put("slidingWindow", JSONObject()))
        }
        deaf = attempt >= 1
        notWaiting = attempt >= 2
        trimmed = attempt == LAST_ATTEMPT
        return JSONObject().put("setup", setup)
    }

    private fun handle(text: String) {
        if (finished) return
        val json = try {
            JSONObject(text)
        } catch (_: Exception) {
            return
        }
        if (json.has("setupComplete")) {
            ready = true
            listener.onReady()
            if (deaf) {
                listener.onNotice("This model does not send back what it heard, so your own words will not be shown.")
            }
            if (notWaiting) {
                listener.onNotice("This model does not wait for each action to finish, so longer tasks may stop part way.")
            }
            if (trimmed) {
                listener.onNotice("This model turned down the long-session setting, so it may stop after about two minutes.")
            }
            return
        }
        json.optJSONObject("error")?.let { error ->
            val detail = listOf(error.optString("status"), error.optString("message")).filter { it.isNotBlank() }
            finished = true
            ready = false
            socket?.close(1000, null)
            listener.onClosed(explain(detail.joinToString(": ").ifBlank { "Gemini reported an error." }))
            return
        }
        if (json.has("goAway")) {
            listener.onNotice("Gemini is about to close this connection. Start a new session to carry on.")
        }
        json.optJSONObject("toolCall")?.optJSONArray("functionCalls")?.let { calls ->
            for (i in 0 until calls.length()) {
                val call = calls.optJSONObject(i) ?: continue
                val name = call.optString("name")
                if (name.isBlank()) continue
                listener.onToolCall(call.optString("id"), name, call.optJSONObject("args") ?: JSONObject())
            }
        }
        json.optJSONObject("toolCallCancellation")?.optJSONArray("ids")?.let { ids ->
            listener.onToolCancelled((0 until ids.length()).map { ids.optString(it) })
        }
        json.optJSONObject("serverContent")?.let { content ->
            if (content.optBoolean("interrupted", false)) listener.onInterrupted()
            content.optJSONObject("inputTranscription")?.optString("text")
                ?.takeIf { it.isNotEmpty() }?.let { listener.onHeard(it) }
            content.optJSONObject("outputTranscription")?.optString("text")
                ?.takeIf { it.isNotEmpty() }?.let { listener.onSaid(it) }
            content.optJSONObject("modelTurn")?.optJSONArray("parts")?.let { parts ->
                for (i in 0 until parts.length()) {
                    val inline = parts.optJSONObject(i)?.optJSONObject("inlineData") ?: continue
                    val data = inline.optString("data")
                    if (data.isEmpty() || !inline.optString("mimeType").startsWith("audio/")) continue
                    val pcm = try {
                        Base64.decode(data, Base64.DEFAULT)
                    } catch (_: IllegalArgumentException) {
                        continue
                    }
                    listener.onAudio(pcm)
                }
            }
            if (content.optBoolean("turnComplete", false)) listener.onTurnComplete()
        }
    }

    private fun send(message: JSONObject): Boolean {
        if (!ready || finished) return false
        return socket?.send(message.toString()) ?: false
    }

    fun sendAudio(pcm: ByteArray) {
        send(JSONObject().put("realtimeInput", JSONObject().put("audio", JSONObject()
            .put("mimeType", "audio/pcm;rate=${AudioIo.MIC_RATE}")
            .put("data", Base64.encodeToString(pcm, Base64.NO_WRAP)))))
    }

    /** Returns false when the picture was skipped because earlier data is still waiting to go out. */
    fun sendFrame(jpeg: ByteArray): Boolean {
        if ((socket?.queueSize() ?: 0L) > MAX_QUEUED_BYTES) return false
        return send(JSONObject().put("realtimeInput", JSONObject().put("video", JSONObject()
            .put("mimeType", "image/jpeg")
            .put("data", Base64.encodeToString(jpeg, Base64.NO_WRAP)))))
    }

    fun sendToolResponse(id: String, name: String, response: JSONObject) {
        val item = JSONObject().put("name", name).put("response", response)
        if (id.isNotEmpty()) item.put("id", id)
        send(JSONObject().put("toolResponse", JSONObject().put("functionResponses", JSONArray().put(item))))
    }

    /**
     * A typed instruction. gemini-4-live takes it as a finished user turn; the newer Live models
     * take text on the same stream as the microphone.
     */
    fun sendText(text: String) {
        val clean = text.take(4000)
        if ("gemini-4-live" in modelPath) {
            send(JSONObject().put("clientContent", JSONObject()
                .put("turns", JSONArray().put(JSONObject()
                    .put("role", "user")
                    .put("parts", JSONArray().put(JSONObject().put("text", clean)))))
                .put("turnComplete", true)))
        } else {
            send(JSONObject().put("realtimeInput", JSONObject().put("text", clean)))
        }
    }

    fun close() {
        finished = true
        ready = false
        socket?.close(1000, "bye")
        socket = null
        client.dispatcher.executorService.shutdown()
    }

    companion object {
        private const val MAX_QUEUED_BYTES = 1_500_000L
        private const val LAST_ATTEMPT = 3

        /** Asks Google which models this key can use for a live session. Also proves the key works. */
        suspend fun listLiveModels(apiKey: String): Result<List<String>> = withContext(Dispatchers.IO) {
            runCatching {
                val request = Request.Builder()
                    .url("https://generativelanguage.googleapis.com/v1beta/models?pageSize=1000")
                    .header("x-goog-api-key", apiKey)
                    .build()
                val client = OkHttpClient.Builder().callTimeout(20, TimeUnit.SECONDS).build()
                client.newCall(request).execute().use { response ->
                    val body = response.body?.string().orEmpty()
                    val json = try {
                        JSONObject(body)
                    } catch (_: Exception) {
                        JSONObject()
                    }
                    if (!response.isSuccessful) {
                        val message = json.optJSONObject("error")?.optString("message").orEmpty()
                        throw IllegalStateException(message.ifBlank { "Google answered HTTP ${response.code}." })
                    }
                    val models = json.optJSONArray("models") ?: JSONArray()
                    (0 until models.length()).mapNotNull { index ->
                        val model = models.optJSONObject(index) ?: return@mapNotNull null
                        val methods = model.optJSONArray("supportedGenerationMethods") ?: return@mapNotNull null
                        val live = (0 until methods.length()).any { methods.optString(it) == "bidiGenerateContent" }
                        if (live) model.optString("name").removePrefix("models/").takeIf { it.isNotBlank() } else null
                    }
                        // Live models that only translate or transcribe cannot hold a conversation.
                        .filterNot { "translate" in it || "transcribe" in it }
                        .sortedByDescending { it == Prefs.DEFAULT_MODEL }
                }
            }
        }
    }
}
