package com.vislupus.dream_records.transcription

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Base64
import com.vislupus.dream_records.config.AppConfig
import com.vislupus.dream_records.data.settings.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit

/** The three speech-to-text providers the user can choose from. */
enum class Provider(
    val id: String,
    val displayName: String,
    /** Used when the model field in Settings is empty. */
    val defaultModel: String,
    /** One-tap choices shown under the model field in Settings. */
    val suggestedModels: List<String>,
) {
    GEMINI(
        AppConfig.Transcription.Gemini.ID, AppConfig.Transcription.Gemini.DISPLAY_NAME,
        AppConfig.Transcription.Gemini.DEFAULT_MODEL, AppConfig.Transcription.Gemini.SUGGESTED_MODELS,
    ),
    GROQ(
        AppConfig.Transcription.Groq.ID, AppConfig.Transcription.Groq.DISPLAY_NAME,
        AppConfig.Transcription.Groq.DEFAULT_MODEL, AppConfig.Transcription.Groq.SUGGESTED_MODELS,
    ),
    ELEVENLABS(
        AppConfig.Transcription.ElevenLabs.ID, AppConfig.Transcription.ElevenLabs.DISPLAY_NAME,
        AppConfig.Transcription.ElevenLabs.DEFAULT_MODEL, AppConfig.Transcription.ElevenLabs.SUGGESTED_MODELS,
    );

    fun apiKey(s: Settings): String = when (this) {
        GEMINI -> s.geminiApiKey
        GROQ -> s.groqApiKey
        ELEVENLABS -> s.elevenLabsApiKey
    }

    /** The model ID as typed in Settings; empty means "use [defaultModel]". */
    fun modelSetting(s: Settings): String = when (this) {
        GEMINI -> s.geminiModel
        GROQ -> s.groqModel
        ELEVENLABS -> s.elevenLabsModel
    }

    /**
     * The model ID requests are sent with: what Settings holds, or the default when that is empty.
     * Google AI Studio shows Gemini IDs as "models/<id>"; the prefix is dropped so a pasted ID works.
     */
    fun model(s: Settings): String =
        modelSetting(s).trim().let { if (this == GEMINI) it.removePrefix("models/") else it }.ifBlank { defaultModel }

    fun hasKey(s: Settings): Boolean = apiKey(s).isNotBlank()

    /** A copy of [s] with this provider's key and model replaced (used to test values not saved yet). */
    fun withCredentials(s: Settings, apiKey: String, model: String): Settings = when (this) {
        GEMINI -> s.copy(geminiApiKey = apiKey, geminiModel = model)
        GROQ -> s.copy(groqApiKey = apiKey, groqModel = model)
        ELEVENLABS -> s.copy(elevenLabsApiKey = apiKey, elevenLabsModel = model)
    }
}

/** [httpCode] is set when the provider answered with an HTTP error. */
class TranscriptionException(message: String, val httpCode: Int? = null) : Exception(message)

/** Outcome of "Test connection" in Settings. */
sealed interface ConnectionTest {
    /** The provider accepted the key and [model]. */
    data class Ok(val model: String) : ConnectionTest

    /** [detail] is the provider's own error text (may be empty). */
    data class Failed(val reason: Reason, val model: String, val detail: String = "") : ConnectionTest

    enum class Reason { NO_KEY, OFFLINE, NETWORK, BAD_KEY, BAD_MODEL, OTHER }
}

/**
 * Sends an audio file to the chosen provider and returns the transcript.
 * All network calls run on Dispatchers.IO. Keys and model IDs come from Settings.
 */
class TranscriptionService(private val context: Context) {

    private val http = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(AppConfig.Transcription.HTTP_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .writeTimeout(AppConfig.Transcription.HTTP_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .build()

    /** Same client, but a connection test gives up quickly instead of waiting minutes. */
    private val testHttp by lazy {
        http.newBuilder().callTimeout(AppConfig.Transcription.TEST_TIMEOUT_SECONDS, TimeUnit.SECONDS).build()
    }

    /** Audio to upload: a recording on disk, or the generated clip used by the connection test. */
    private class Audio(val name: String, val mime: String, val body: RequestBody, val bytes: () -> ByteArray)

    fun isOnline(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    /** @return Pair(transcript, sourceLabel) */
    suspend fun transcribe(provider: Provider, file: File, settings: Settings): Pair<String, String> =
        withContext(Dispatchers.IO) {
            if (!file.exists()) throw TranscriptionException("audio file missing")
            if (file.length() > AppConfig.Transcription.MAX_UPLOAD_BYTES) throw TranscriptionException("file too large")
            val mime = AppConfig.Recording.MIME_TYPE
            val audio = Audio(file.name, mime, file.asRequestBody(mime.toMediaType())) { file.readBytes() }
            val model = provider.model(settings)
            val json = execute(http, request(provider, audio, settings))
            val text = when (provider) {
                Provider.GEMINI -> parseGemini(json)
                Provider.GROQ, Provider.ELEVENLABS -> json.optString("text").trim()
            }
            // Never report success with nothing in it — and never wipe the existing transcript with "".
            if (text.isBlank()) throw TranscriptionException("the model returned an empty transcript")
            text to if (provider == Provider.GROQ) "groq:$model" else model
        }

    /**
     * Checks that the provider accepts the API key and the model ID in [settings] by sending a short
     * silent clip through the same request a real transcription uses. Never throws.
     */
    suspend fun testConnection(provider: Provider, settings: Settings): ConnectionTest =
        withContext(Dispatchers.IO) {
            val model = provider.model(settings)
            if (!provider.hasKey(settings)) return@withContext ConnectionTest.Failed(ConnectionTest.Reason.NO_KEY, model)
            if (!isOnline()) return@withContext ConnectionTest.Failed(ConnectionTest.Reason.OFFLINE, model)
            val wav = silentWav(AppConfig.Transcription.TEST_CLIP_SECONDS, AppConfig.Transcription.TEST_CLIP_SAMPLE_RATE_HZ)
            val audio = Audio("connection_test.wav", "audio/wav", wav.toRequestBody("audio/wav".toMediaType())) { wav }
            try {
                // Any successful answer counts: silence has no words, so the transcript itself is not checked.
                execute(testHttp, request(provider, audio, settings))
                ConnectionTest.Ok(model)
            } catch (e: TranscriptionException) {
                ConnectionTest.Failed(classifyFailure(e.httpCode, e.message.orEmpty()), model, e.message.orEmpty())
            } catch (e: IOException) {
                ConnectionTest.Failed(ConnectionTest.Reason.NETWORK, model, e.message ?: e.javaClass.simpleName)
            } catch (e: Exception) {
                ConnectionTest.Failed(ConnectionTest.Reason.OTHER, model, e.message ?: e.javaClass.simpleName)
            }
        }

    private fun request(provider: Provider, audio: Audio, s: Settings): Request = when (provider) {
        Provider.GEMINI -> geminiRequest(audio, s)
        Provider.GROQ -> groqRequest(audio, s)
        Provider.ELEVENLABS -> elevenLabsRequest(audio, s)
    }

    // ------------------------------------------------------------- Gemini
    private fun geminiRequest(audio: Audio, s: Settings): Request {
        val cfg = AppConfig.Transcription.Gemini
        val audioB64 = Base64.encodeToString(audio.bytes(), Base64.NO_WRAP)
        val langHint = if (s.spokenLanguage.isNotBlank()) " The language spoken is '${s.spokenLanguage}'." else ""
        val body = JSONObject().put(
            "contents", JSONArray().put(
                JSONObject().put(
                    "parts", JSONArray()
                        .put(JSONObject().put("text", AppConfig.Transcription.PROMPT + langHint + " Return only the transcript."))
                        .put(
                            JSONObject().put(
                                "inline_data",
                                JSONObject().put("mime_type", audio.mime).put("data", audioB64),
                            )
                        )
                )
            )
        )
        return Request.Builder()
            .url("${cfg.ENDPOINT}${Provider.GEMINI.model(s)}:generateContent")
            .addHeader("x-goog-api-key", s.geminiApiKey)
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
    }

    private fun parseGemini(json: JSONObject): String {
        val candidate = json.optJSONArray("candidates")?.optJSONObject(0)
            ?: throw TranscriptionException("no candidates (${json.optJSONObject("promptFeedback")?.optString("blockReason") ?: "empty response"})")
        val parts = candidate.optJSONObject("content")?.optJSONArray("parts")
            ?: throw TranscriptionException("no content (finishReason: ${candidate.optString("finishReason", "?")})")
        return parseGeminiParts(parts)
    }

    /**
     * Dedicated transcription models (gemini-3.5-transcribe) put the transcript in an
     * `audioTranscription` part next to an empty `text` part:
     *   parts: [ {"text": ""}, {"audioTranscription": {"text": "..."}} ]
     * General models (e.g. gemini-3.5-flash-lite) return it as plain `text`.
     * Thinking parts (`"thought": true`) are skipped.
     */
    private fun parseGeminiParts(parts: JSONArray): String {
        val transcription = StringBuilder()
        val plain = StringBuilder()
        for (i in 0 until parts.length()) {
            val p = parts.optJSONObject(i) ?: continue
            val at = p.optJSONObject("audioTranscription") ?: p.optJSONObject("audio_transcription")
            if (at != null) transcription.append(at.optString("text"))
            else if (!p.optBoolean("thought", false)) plain.append(p.optString("text"))
        }
        return transcription.toString().trim().ifBlank { plain.toString().trim() }
    }

    // --------------------------------------------------------------- Groq
    private fun groqRequest(audio: Audio, s: Settings): Request {
        val cfg = AppConfig.Transcription.Groq
        val form = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("file", audio.name, audio.body)
            .addFormDataPart("model", Provider.GROQ.model(s))
            .addFormDataPart("response_format", "json")
            .addFormDataPart("temperature", "0")
            .addFormDataPart("prompt", AppConfig.Transcription.PROMPT)
        if (s.spokenLanguage.isNotBlank()) form.addFormDataPart("language", s.spokenLanguage)
        return Request.Builder()
            .url(cfg.ENDPOINT)
            .addHeader("Authorization", "Bearer ${s.groqApiKey}")
            .post(form.build())
            .build()
    }

    // ---------------------------------------------------------- ElevenLabs
    private fun elevenLabsRequest(audio: Audio, s: Settings): Request {
        val cfg = AppConfig.Transcription.ElevenLabs
        val form = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("file", audio.name, audio.body)
            .addFormDataPart("model_id", Provider.ELEVENLABS.model(s))
            .addFormDataPart("tag_audio_events", "false")
            .addFormDataPart("diarize", "false")
        if (s.spokenLanguage.isNotBlank()) form.addFormDataPart("language_code", s.spokenLanguage)
        return Request.Builder()
            .url(cfg.ENDPOINT)
            .addHeader("xi-api-key", s.elevenLabsApiKey)
            .post(form.build())
            .build()
    }

    private fun execute(client: OkHttpClient, req: Request): JSONObject {
        client.newCall(req).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                val msg = apiErrorMessage(text)
                throw TranscriptionException("HTTP ${resp.code}${if (!msg.isNullOrBlank()) ": $msg" else ""}", resp.code)
            }
            return try { JSONObject(text) } catch (e: Exception) { throw TranscriptionException("bad JSON response") }
        }
    }
}

/**
 * Pulls the human-readable message out of a provider's error body:
 *   Gemini, Groq : {"error": {"message": "..."}}
 *   ElevenLabs   : {"detail": {"message": "...", "param": "model_id"}}, {"detail": "..."}
 *                  or {"detail": [{"loc": ["body", "model_id"], "msg": "..."}]}
 */
internal fun apiErrorMessage(body: String): String? {
    val json = try { JSONObject(body) } catch (_: Exception) { return null }
    return errorText(json.opt("error")) ?: errorText(json.opt("detail"))
}

private fun errorText(node: Any?): String? = when (node) {
    is String -> node
    is JSONArray -> errorText(node.opt(0))
    is JSONObject -> {
        val msg = node.text("message").ifBlank { node.text("msg") }
        // Name the offending field when the message itself does not (e.g. "model_id: Field required").
        val loc = node.optJSONArray("loc")
        val field = node.text("param").ifBlank { loc?.let { it.optString(it.length() - 1) }.orEmpty() }
        if (msg.isNotBlank() && field.isNotBlank() && !msg.contains(field, ignoreCase = true)) "$field: $msg" else msg
    }
    else -> null
}?.takeIf { it.isNotBlank() }

/** optString() turns a JSON null into the text "null"; this returns "" for it instead. */
private fun JSONObject.text(name: String): String = if (isNull(name)) "" else optString(name)

/** Turns an HTTP error from a provider into "the key is wrong", "the model is wrong" or "something else". */
internal fun classifyFailure(httpCode: Int?, message: String): ConnectionTest.Reason {
    val m = message.lowercase()
    val mentionsKey = "api key" in m || "api_key" in m || "apikey" in m
    return when {
        httpCode == 401 -> ConnectionTest.Reason.BAD_KEY
        httpCode == 400 && mentionsKey -> ConnectionTest.Reason.BAD_KEY   // Gemini rejects a bad key with HTTP 400
        httpCode == 404 -> ConnectionTest.Reason.BAD_MODEL
        (httpCode == 400 || httpCode == 422) && "model" in m -> ConnectionTest.Reason.BAD_MODEL
        httpCode == 403 -> ConnectionTest.Reason.BAD_KEY
        else -> ConnectionTest.Reason.OTHER   // e.g. 402 no credits, 429 quota — the provider's message is shown
    }
}

/** A valid 16-bit mono PCM WAV file containing only silence. */
internal fun silentWav(seconds: Int, sampleRateHz: Int): ByteArray {
    val dataSize = seconds * sampleRateHz * 2
    val buf = ByteBuffer.allocate(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN)
    buf.put("RIFF".toByteArray(Charsets.US_ASCII)).putInt(36 + dataSize).put("WAVE".toByteArray(Charsets.US_ASCII))
    buf.put("fmt ".toByteArray(Charsets.US_ASCII)).putInt(16)
        .putShort(1)                    // PCM
        .putShort(1)                    // mono
        .putInt(sampleRateHz)
        .putInt(sampleRateHz * 2)       // bytes per second
        .putShort(2)                    // bytes per sample frame
        .putShort(16)                   // bits per sample
    buf.put("data".toByteArray(Charsets.US_ASCII)).putInt(dataSize)
    return buf.array()                  // the samples stay zero = silence
}
