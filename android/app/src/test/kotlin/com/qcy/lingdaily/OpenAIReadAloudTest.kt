package com.qcy.lingdaily

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.qcy.lingdaily.core.network.DirectAI
import com.qcy.lingdaily.core.network.OpenAIReadAloud
import com.qcy.lingdaily.core.network.OpenAIReadAloud.Step

class OpenAIReadAloudTest {
    private val line = "Could I get a large latte, please?"

    @Test
    fun readsTheLineAsDataInOneOutOfBandResponse() {
        val take = OpenAIReadAloud.Take(line, "ash")
        val update = Json.parseToJsonElement((take.receive("""{"type":"session.created","session":{}}""") as Step.Send).message).jsonObject
        val session = update.getValue("session").jsonObject
        assertEquals("realtime", session.getValue("type").jsonPrimitive.content)
        assertEquals("ash", session.getValue("audio").jsonObject.getValue("output").jsonObject.getValue("voice").jsonPrimitive.content)
        assertTrue(session.getValue("instructions").jsonPrimitive.content.contains("word for word"))
        assertFalse(session.getValue("instructions").jsonPrimitive.content.contains(line))

        val create = Json.parseToJsonElement((take.receive("""{"type":"session.updated"}""") as Step.Send).message).jsonObject
        val response = create.getValue("response").jsonObject
        assertEquals("none", response.getValue("conversation").jsonPrimitive.content)
        val content = response.getValue("input").jsonArray.single().jsonObject.getValue("content").jsonArray.single().jsonObject
        assertEquals(line, content.getValue("text").jsonPrimitive.content)
        assertEquals(Step.Wait, take.receive("""{"type":"session.updated"}"""))

        val pcm = ByteArray(960) { (it % 7).toByte() }
        val half = pcm.size / 2
        for (chunk in listOf(pcm.copyOfRange(0, half), pcm.copyOfRange(half, pcm.size))) {
            assertEquals(Step.Wait, take.receive("""{"type":"response.output_audio.delta","delta":"${Base64.getEncoder().encodeToString(chunk)}"}"""))
        }
        take.receive("""{"type":"response.output_audio_transcript.done","transcript":"Could I get a large latte, please?"}""")
        val done = take.receive("""{"type":"response.done","response":{"status":"completed"}}""") as Step.Done
        assertArrayEquals(pcm, done.pcm)
        assertEquals(line, done.transcript)
    }

    @Test
    fun failsIncompleteOrSilentTakesAndMapsOnlyTheErrorCode() {
        val silent = OpenAIReadAloud.Take(line, "ash")
        assertTrue(silent.receive("""{"type":"response.done","response":{"status":"completed"}}""") is Step.Failed)
        val incomplete = OpenAIReadAloud.Take(line, "ash")
        incomplete.receive("""{"type":"response.output_audio.delta","delta":"AAAA"}""")
        assertTrue(incomplete.receive("""{"type":"response.done","response":{"status":"incomplete"}}""") is Step.Failed)

        val rejected = OpenAIReadAloud.Take(line, "ash")
            .receive("""{"type":"error","error":{"type":"invalid_request_error","code":"invalid_api_key","message":"Incorrect API key provided: sk-secret"}}""") as Step.Failed
        assertTrue(rejected.error.message!!.contains("API Key"))
        assertFalse(rejected.error.message!!.contains("sk-secret"))
        assertTrue(OpenAIReadAloud.mapError("model_not_found").message!!.contains(OpenAIReadAloud.MODEL))
        assertTrue(OpenAIReadAloud.mapError("rate_limit_exceeded").message!!.contains("429"))
        assertTrue(OpenAIReadAloud.Take(line, "ash").receive("not json") is Step.Failed)
    }

    @Test
    fun acceptsTheSameWordsAndRejectsAChangedLine() {
        assertEquals(1.0, OpenAIReadAloud.similarity(line, "could I get a large latte please"), 0.0)
        assertEquals(1.0, OpenAIReadAloud.similarity("标普500指数上涨1.2%。", "标普５００指数上涨1.2%"), 0.0)
        assertTrue(OpenAIReadAloud.similarity(line, "Could I get a large coffee, please?") < OpenAIReadAloud.MIN_SIMILARITY)
        assertTrue(OpenAIReadAloud.similarity(line, "Sure! Could I get a large latte, please? Happy to help.") < OpenAIReadAloud.MIN_SIMILARITY)
        assertEquals(0.0, OpenAIReadAloud.similarity(line, ""), 0.0)
    }

    @Test
    fun takesPcmOutOfGeminiTtsWavReplies() {
        val pcm = ByteArray(480) { it.toByte() }
        fun wav(rate: Int, channels: Int = 1): ByteArray {
            val buffer = ByteBuffer.allocate(44 + 12 + pcm.size).order(ByteOrder.LITTLE_ENDIAN)
            buffer.put("RIFF".toByteArray()).putInt(36 + 12 + pcm.size).put("WAVEfmt ".toByteArray())
            buffer.putInt(16).putShort(1).putShort(channels.toShort()).putInt(rate).putInt(rate * 2 * channels).putShort((2 * channels).toShort()).putShort(16)
            buffer.put("LIST".toByteArray()).putInt(4).put("INFO".toByteArray())
            buffer.put("data".toByteArray()).putInt(pcm.size).put(pcm)
            return buffer.array()
        }
        assertArrayEquals(pcm, DirectAI.wavPcm24k(wav(24_000)))
        assertNull(DirectAI.wavPcm24k(wav(16_000)))
        assertNull(DirectAI.wavPcm24k(wav(24_000, channels = 2)))
        val reply = """{"candidates":[{"content":{"parts":[{"inlineData":{"mimeType":"audio/wav","data":"${Base64.getEncoder().encodeToString(wav(24_000))}"}}]}}]}"""
        assertArrayEquals(pcm, DirectAI.extractGeminiAudioPcm(reply))
    }
}
