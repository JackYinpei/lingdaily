package com.qcy.lingdaily.core.network

import java.io.ByteArrayOutputStream
import java.text.Normalizer
import java.util.Base64
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import com.qcy.lingdaily.core.model.AppJson

/**
 * Text-mode read-aloud through OpenAI's Realtime API. The Speech API models (tts-1,
 * gpt-4o-mini-tts) shut down on 2027-01-06 and the replacement OpenAI names,
 * gpt-realtime-2.1-mini, only runs on Realtime. One session per line: the reading rules are the
 * session instructions and the line is the only user input of an out-of-band response. A realtime
 * model speaks rather than reads, so its own transcript of the take must match the line (the same
 * check as the server's podcast voices).
 */
object OpenAIReadAloud {
    const val MODEL = "gpt-realtime-2.1-mini"
    const val SAMPLE_RATE = 24_000
    /** Below this a take is a misreading; a single swapped word in a sentence stays above it. */
    const val MIN_SIMILARITY = 0.9
    private const val MAX_AUDIO_BYTES = SAMPLE_RATE * 2 * 90

    const val INSTRUCTIONS = "You are the voice of a character in an English speaking practice app. Your only job is to read one line aloud.\n" +
        "Read the line exactly as written, word for word, in the language it is written in. Do not add, drop, translate, reorder, answer or comment on anything. No greeting, no preamble, nothing after the line.\n" +
        "Delivery: natural, clear and conversational, at an easy pace for a learner."

    fun sessionUpdate(voice: String): String = buildJsonObject {
        put("type", "session.update")
        putJsonObject("session") {
            put("type", "realtime")
            putJsonArray("output_modalities") { add("audio") }
            put("instructions", INSTRUCTIONS)
            putJsonObject("audio") {
                putJsonObject("output") {
                    putJsonObject("format") {
                        put("type", "audio/pcm")
                        put("rate", SAMPLE_RATE)
                    }
                    put("voice", voice)
                }
            }
        }
    }.toString()

    fun responseCreate(text: String): String = buildJsonObject {
        put("type", "response.create")
        putJsonObject("response") {
            put("conversation", "none")
            putJsonArray("output_modalities") { add("audio") }
            putJsonArray("input") {
                addJsonObject {
                    put("type", "message")
                    put("role", "user")
                    putJsonArray("content") {
                        addJsonObject {
                            put("type", "input_text")
                            put("text", text)
                        }
                    }
                }
            }
        }
    }.toString()

    sealed interface Step {
        data object Wait : Step
        class Send(val message: String) : Step
        class Done(val pcm: ByteArray, val transcript: String) : Step
        class Failed(val error: PracticeNetworkException) : Step
    }

    /** One take: feed it every server event; it says what to send next and when the take is over. */
    class Take(private val text: String, private val voice: String) {
        private val audio = ByteArrayOutputStream()
        private var transcript = ""
        private var requested = false

        fun receive(message: String): Step {
            val event = try {
                AppJson.parseToJsonElement(message) as? JsonObject
            } catch (_: SerializationException) {
                null
            } ?: return Step.Failed(PracticeNetworkException.invalidReply())
            return when (event.string("type")) {
                "session.created" -> Step.Send(sessionUpdate(voice))
                "session.updated" -> if (requested) Step.Wait else {
                    requested = true
                    Step.Send(responseCreate(text))
                }
                "response.output_audio.delta" -> {
                    val chunk = runCatching { Base64.getDecoder().decode(event.string("delta").orEmpty()) }.getOrNull()
                        ?: return Step.Failed(PracticeNetworkException.invalidReply())
                    if (audio.size() + chunk.size > MAX_AUDIO_BYTES) return Step.Failed(PracticeNetworkException.invalidReply())
                    audio.write(chunk)
                    Step.Wait
                }
                "response.output_audio_transcript.done" -> {
                    transcript = event.string("transcript").orEmpty()
                    Step.Wait
                }
                "response.done" -> {
                    val pcm = audio.toByteArray()
                    val status = (event["response"] as? JsonObject)?.string("status")
                    if (status != "completed" || pcm.isEmpty() || pcm.size % 2 != 0) Step.Failed(PracticeNetworkException.invalidReply())
                    else Step.Done(pcm, transcript)
                }
                "error" -> Step.Failed(mapError((event["error"] as? JsonObject)?.string("code")))
                else -> Step.Wait
            }
        }
    }

    /** Provider messages can echo request data, so only the error code is used. */
    fun mapError(code: String?): PracticeNetworkException = when {
        code == "invalid_api_key" -> DirectAI.mapHttpError(401, MODEL)
        code == "model_not_found" -> DirectAI.mapHttpError(404, MODEL)
        code != null && (code.contains("rate_limit") || code == "insufficient_quota") -> DirectAI.mapHttpError(429, MODEL)
        else -> DirectAI.mapHttpError(502, MODEL)
    }

    private fun comparable(text: String): IntArray =
        Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase().codePoints()
            .filter { Character.isLetterOrDigit(it) }.toArray()

    /** 1 when the transcript has the line's letters and digits in order (punctuation, case and spacing ignored), toward 0 as words change. */
    fun similarity(expected: String, actual: String): Double {
        val a = comparable(expected)
        val b = comparable(actual)
        if (a.isEmpty() || b.isEmpty()) return if (a.size == b.size) 1.0 else 0.0
        var previous = IntArray(b.size + 1) { it }
        for (i in 1..a.size) {
            val current = IntArray(b.size + 1)
            current[0] = i
            for (j in 1..b.size) {
                current[j] = minOf(previous[j] + 1, current[j - 1] + 1, previous[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            }
            previous = current
        }
        return 1.0 - previous[b.size].toDouble() / maxOf(a.size, b.size)
    }

    private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
}
