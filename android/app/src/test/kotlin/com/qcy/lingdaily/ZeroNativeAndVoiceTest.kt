package com.qcy.lingdaily

import java.util.UUID
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import com.qcy.lingdaily.core.model.AppJson
import com.qcy.lingdaily.core.model.NativeLanguageScore
import com.qcy.lingdaily.core.model.NativeLanguageScore.Piece
import com.qcy.lingdaily.core.model.PracticeMessage.Role
import com.qcy.lingdaily.core.model.PracticeSession
import com.qcy.lingdaily.core.model.ZeroNativeStanding
import com.qcy.lingdaily.core.network.AIProviderConfiguration
import com.qcy.lingdaily.core.network.AIProviderKind
import com.qcy.lingdaily.core.network.AISettings
import com.qcy.lingdaily.core.network.DirectAI
import com.qcy.lingdaily.core.network.PartnerVoice
import com.qcy.lingdaily.core.network.PracticeApiClient
import com.qcy.lingdaily.core.network.PracticeNetworkException
import com.qcy.lingdaily.core.network.VoiceSample
import com.qcy.lingdaily.core.realtime.LiveCodec
import com.qcy.lingdaily.core.realtime.LiveEvent
import com.qcy.lingdaily.core.realtime.LiveProtocolException
import com.qcy.lingdaily.core.realtime.OpenAIRealtimeCodec

/** The same cases as the iOS `ZeroNativeAndVoiceTests`, so both apps score and sound alike. */
class ZeroNativeAndVoiceTest {
    private fun parse(json: String) = Json.parseToJsonElement(json).jsonObject

    /** A finished Live rehearsal in which the learner said `lines`. */
    private fun rehearsal(lines: List<String>, scenario: String = "deadline", at: Long, completed: Boolean = true): PracticeSession {
        var session = PracticeSession.start(testScenario(id = scenario), useAI = true, now = at).beginLive(now = at)
        lines.forEachIndexed { index, line -> session = session.liveTranscript(UUID.randomUUID(), Role.USER, line, now = at + index + 1).must() }
        if (completed) session = session.liveComplete(2, now = at + 60).must()
        return session
    }

    private fun score(vararg lines: String) = NativeLanguageScore(lines.map { UUID.randomUUID() to it })

    // ---- 对方的声音 ----

    @Test
    fun everyVoiceHasACounterpartOnBothProviders() {
        assertEquals(DirectAI.GEMINI_ALL_VOICES.sorted(), PartnerVoice.all.map { it.id }.sorted())
        assertEquals((DirectAI.OPENAI_FEMALE_VOICES + DirectAI.OPENAI_MALE_VOICES).sorted(), PartnerVoice.all.map { it.openAI }.sorted())
        assertEquals("女声 · 干脆", PartnerVoice.withId("Kore")?.label(AIProviderKind.GEMINI))
        assertEquals("中性 · 平和", PartnerVoice.withId("Zephyr")?.label(AIProviderKind.OPENAI))
        assertEquals("ash", PartnerVoice.withId("Puck")?.name(AIProviderKind.OPENAI))
        assertNull(PartnerVoice.withId("Nobody"))
        // Without a pick, OpenAI plays the counterpart of the partner's own Gemini voice.
        assertEquals(DirectAI.openAIVoiceForPartner("Alex"), PartnerVoice.own("Alex").openAI)
        assertEquals(DirectAI.openAIVoiceForPartner("Someone New"), PartnerVoice.own("Someone New").openAI)
    }

    @Test
    fun callsUseTheRehearsalsVoiceThenThePreferenceThenThePartnersOwn() {
        val settings = AISettings(gemini = AIProviderConfiguration(apiKey = "test-key"))
        var preferred: PartnerVoice? = null
        val api = PracticeApiClient(aiSettings = { settings }, preferredVoice = { preferred })
        val plain = PracticeSession.start(testScenario(), useAI = true)
        assertNull(plain.voice)
        assertEquals("Puck", api.liveConnection(plain).geminiVoice)
        assertEquals("ash", api.liveConnection(plain).openAIVoice)

        preferred = PartnerVoice.withId("Kore")
        assertEquals("Kore", api.liveConnection(plain).geminiVoice)
        assertEquals("sage", api.liveConnection(plain).openAIVoice)
        assertEquals("Kore", api.voiceFor(plain).id)

        val picked = PracticeSession.start(testScenario(), useAI = true, voice = "Orus")
        assertEquals("Orus", picked.voice)
        assertEquals("Orus", api.liveConnection(picked).geminiVoice)
        assertEquals("ballad", api.liveConnection(picked).openAIVoice)
        assertNull(PracticeSession.start(testScenario(), useAI = true, voice = "Nobody").voice)
    }

    @Test
    fun thePreparationPageStoresAVoiceOnlyWhenItChangesSomething() {
        val puck = PartnerVoice.withId("Puck")!!
        val kore = PartnerVoice.withId("Kore")!!
        assertEquals(puck, PartnerVoice.own("Alex"))
        assertNull(PartnerVoice.stored(puck, "Alex", null))
        assertEquals("Kore", PartnerVoice.stored(kore, "Alex", null))
        // With a preference set, his own voice has to be written down or the preference would win.
        assertEquals("Puck", PartnerVoice.stored(puck, "Alex", kore))
        assertEquals("Kore", PartnerVoice.stored(kore, "Alex", kore))
    }

    @Test
    fun theVoiceIsSyncedAndOmittedWhenUnset() {
        val picked = PracticeSession.start(testScenario(), useAI = true, voice = "Fenrir")
        val encoded = AppJson.encodeToString(PracticeSession.serializer(), picked)
        assertEquals("Fenrir", parse(encoded)["voice"]?.jsonPrimitive?.content)
        assertEquals("Fenrir", AppJson.decodeFromString(PracticeSession.serializer(), encoded).voice)
        assertNull(parse(AppJson.encodeToString(PracticeSession.serializer(), PracticeSession.start(testScenario(), useAI = true)))["voice"])
    }

    @Test
    fun voiceSampleSetupsHaveTheVoiceAndNoTools() {
        val setup = parse(LiveCodec.sampleSetup("models/live-test", "Kore"))["setup"]!!.jsonObject
        assertEquals("models/live-test", setup["model"]?.jsonPrimitive?.content)
        val voice = setup["generationConfig"]!!.jsonObject["speechConfig"]!!.jsonObject["voiceConfig"]!!.jsonObject["prebuiltVoiceConfig"]!!
            .jsonObject["voiceName"]?.jsonPrimitive?.content
        assertEquals("Kore", voice)
        assertNull(setup["tools"])
        assertNull(setup["inputAudioTranscription"])

        val update = parse(OpenAIRealtimeCodec.sampleSessionUpdate("sage"))["session"]!!.jsonObject
        assertEquals(VoiceSample.INSTRUCTION, update["instructions"]?.jsonPrimitive?.content)
        assertEquals("sage", update["audio"]!!.jsonObject["output"]!!.jsonObject["voice"]?.jsonPrimitive?.content)
        assertNull(update["tools"])

        val api = PracticeApiClient(aiSettings = { AISettings(gemini = AIProviderConfiguration(apiKey = "test-key")) })
        val config = api.voiceSampleConnection(PartnerVoice.withId("Kore")!!)
        assertTrue(config.sample)
        assertEquals("Kore", config.geminiVoice)
        assertEquals("sage", config.openAIVoice)
        assertThrows(PracticeNetworkException::class.java) { PracticeApiClient().voiceSampleConnection(PartnerVoice.all[0]) }
    }

    @Test
    fun theSampleCollectorKeepsAudioUntilTheTurnEnds() {
        val collector = VoiceSample.Collector()
        assertTrue(collector.consume(LiveEvent.SetupComplete))
        assertTrue(collector.consume(LiveEvent.Audio(byteArrayOf(1, 0))))
        assertTrue(collector.consume(LiveEvent.Interrupted))
        assertTrue(collector.consume(LiveEvent.Audio(byteArrayOf(2, 0, 3, 0))))
        assertFalse(collector.consume(LiveEvent.TurnComplete))
        assertTrue(collector.finished)
        assertEquals(listOf<Byte>(2, 0, 3, 0), collector.pcm.toList())
        assertFalse("Nothing is added after the turn", collector.consume(LiveEvent.Audio(byteArrayOf(9, 9))))
        assertThrows(LiveProtocolException::class.java) { VoiceSample.Collector().consume(LiveEvent.TurnComplete) }
    }

    // ---- 零母语 ----

    @Test
    fun englishCountsByWordAndChineseByOneAndAHalfCharacters() {
        val english = score("I'm sorry, but I can't finish it by Friday.", "Could we push it to Monday?")
        assertEquals(15, english.englishWords)
        assertEquals(0, english.nativePercent)
        assertEquals(100, english.score)
        assertEquals(NativeLanguageScore.Tier.PERFECT, english.tier)
        assertTrue(english.isRated)
        assertTrue(english.spots.isEmpty())

        // 6 English words and 4 characters (2.67 words): 31%.
        val mixed = score("I want my 押金 back, 谢谢 please, okay?")
        assertEquals(6, mixed.englishWords)
        assertEquals(4, mixed.chineseCharacters)
        assertTrue(mixed.isRated)
        assertEquals(31, mixed.nativePercent)
        assertEquals(69, mixed.score)
        assertEquals(NativeLanguageScore.Tier.MIXED, mixed.tier)
        assertEquals(2, mixed.chineseBits)

        val chineseOnly = score("我不知道怎么说这个东西，太难了吧")
        assertEquals(100, chineseOnly.nativePercent)
        assertEquals(NativeLanguageScore.Tier.NATIVE, chineseOnly.tier)

        // One character in a long English answer still counts.
        assertEquals(1, score(List(200) { "word" }.joinToString(" ") + " 嗯").nativePercent)
        assertEquals(99, score("OK " + "我".repeat(300)).nativePercent)

        assertFalse("Three words are too few to rate", score("Sure, sounds good.").isRated)
        assertEquals(4, NativeLanguageScore.englishWordCount("café's naïve 3 x—y"))
    }

    @Test
    fun chineseIsCutOutWithItsPunctuationAndInnerSpaces() {
        assertEquals(listOf(Piece("Can I ", false), Piece("退 押金，", true), Piece("please?", false)),
            NativeLanguageScore.pieces("Can I 退 押金，please?"))
        assertEquals(listOf(Piece("嗯", true), Piece("… OK", false)), NativeLanguageScore.pieces("嗯… OK"))
        assertEquals(listOf(Piece("Hello.", false)), NativeLanguageScore.pieces("Hello."))
    }

    @Test
    fun tiersAndSeals() {
        assertEquals(
            listOf(NativeLanguageScore.Tier.PERFECT, NativeLanguageScore.Tier.NEARLY, NativeLanguageScore.Tier.NEARLY,
                NativeLanguageScore.Tier.MOSTLY, NativeLanguageScore.Tier.MOSTLY, NativeLanguageScore.Tier.MIXED,
                NativeLanguageScore.Tier.MIXED, NativeLanguageScore.Tier.NATIVE, NativeLanguageScore.Tier.NATIVE),
            listOf(0, 1, 5, 6, 15, 16, 40, 41, 100).map { NativeLanguageScore.Tier.of(it) },
        )
        assertEquals("全英通关", NativeLanguageScore.Tier.PERFECT.seal)
        assertTrue(NativeLanguageScore.Tier.entries.all { it.seal.length == 4 })
    }

    @Test
    fun recordsAndStreaksOnlyCountEarlierFinishedRatedRehearsals() {
        val clean = listOf("I'm sorry but the report is going to be late.", "Can I send it to you on Monday morning?")
        val slip = listOf("I'm sorry but the report is going to be late.", "Can I send it to you 下周一 morning?")
        val a = rehearsal(slip, at = 1_000_000)
        val b = rehearsal(clean, scenario = "hotel", at = 2_000_000)
        val short = rehearsal(listOf("Fine."), at = 2_500_000)
        val unfinished = rehearsal(slip, at = 2_700_000, completed = false)
        val c = rehearsal(clean, at = 3_000_000)
        val later = rehearsal(slip, at = 9_000_000)
        val all = listOf(later, c, unfinished, short, b, a)

        val first = ZeroNativeStanding.of(a, all)!!
        assertNull(first.previousBest)
        assertFalse(first.isNewRecord)
        assertEquals(0, first.streak)

        val second = ZeroNativeStanding.of(b, all)!!
        assertNull("Another scenario has its own record", second.previousBest)
        assertEquals(1, second.streak)

        val third = ZeroNativeStanding.of(c, all)!!
        assertEquals(100, third.score.score)
        assertEquals(NativeLanguageScore(a).score, third.previousBest)
        assertTrue(third.isNewRecord)
        assertEquals("The short and the unfinished rehearsals neither count nor break it", 2, third.streak)

        val broken = ZeroNativeStanding.of(later, all)!!
        assertEquals(0, broken.streak)
        assertEquals(2, broken.endedStreak)
        assertEquals(100, broken.previousBest)
        assertFalse(broken.isNewRecord)

        assertNull("Too short to rate", ZeroNativeStanding.of(short, all))
        assertNotNull(ZeroNativeStanding.of(unfinished, all))
    }
}
