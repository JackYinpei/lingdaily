package com.qcy.lingdaily.core.network

import java.io.ByteArrayOutputStream
import com.qcy.lingdaily.core.model.PracticeSession
import com.qcy.lingdaily.core.realtime.LiveEvent
import com.qcy.lingdaily.core.realtime.LiveProtocolException

/**
 * The eight prebuilt voices a partner can speak with (「对方的声音」). `id` is the Gemini name,
 * which rehearsals and settings store; OpenAI plays its counterpart, so a pick survives a
 * change of provider. Same table as the iOS app's `PartnerVoice`.
 */
class PartnerVoice private constructor(
    val id: String,
    val openAI: String,
    private val geminiKind: Kind,
    private val geminiTone: String,
    private val openAIKind: Kind,
    private val openAITone: String,
) {
    enum class Kind(val title: String) { FEMALE("女声"), MALE("男声"), NEUTRAL("中性") }

    fun name(provider: AIProviderKind): String = if (provider == AIProviderKind.GEMINI) id else openAI

    /** e.g. 女声 · 轻快 */
    fun label(provider: AIProviderKind): String =
        if (provider == AIProviderKind.GEMINI) "${geminiKind.title} · $geminiTone" else "${openAIKind.title} · $openAITone"

    override fun equals(other: Any?): Boolean = other is PartnerVoice && other.id == id
    override fun hashCode(): Int = id.hashCode()
    override fun toString(): String = id

    companion object {
        val all: List<PartnerVoice> = listOf(
            PartnerVoice("Aoede", "coral", Kind.FEMALE, "轻快", Kind.FEMALE, "温暖"),
            PartnerVoice("Kore", "sage", Kind.FEMALE, "干脆", Kind.FEMALE, "平静"),
            PartnerVoice("Leda", "shimmer", Kind.FEMALE, "年轻", Kind.FEMALE, "清亮"),
            PartnerVoice("Zephyr", "alloy", Kind.FEMALE, "明亮", Kind.NEUTRAL, "平和"),
            PartnerVoice("Puck", "ash", Kind.MALE, "活泼", Kind.MALE, "爽朗"),
            PartnerVoice("Charon", "echo", Kind.MALE, "沉稳", Kind.MALE, "柔和"),
            PartnerVoice("Fenrir", "verse", Kind.MALE, "热情", Kind.MALE, "生动"),
            PartnerVoice("Orus", "ballad", Kind.MALE, "坚定", Kind.MALE, "抒情"),
        )

        /** 「我的 → 对方的声音」: one voice for every partner; empty lets each keep their own. Same key as iOS. */
        const val PREFERENCE_KEY = "partnerVoice"

        fun withId(id: String?): PartnerVoice? = all.firstOrNull { it.id == id }

        /** The partner's own voice, used when nobody picks one (the same on both providers here). */
        fun own(partner: String?): PartnerVoice = withId(DirectAI.voiceForPartner(partner)) ?: all[0]

        /** What a rehearsal sounds like: its own pick, else the preference, else the partner's own voice. */
        fun current(session: PracticeSession, preferred: PartnerVoice?): PartnerVoice =
            withId(session.voice) ?: preferred ?: own(session.scenario.partner)

        /**
         * What the preparation page stores for the learner's pick: nothing while it is simply the
         * partner's own voice and no preference would replace it.
         */
        fun stored(pick: PartnerVoice, partner: String?, preferred: PartnerVoice?): String? =
            if (preferred == null && pick == own(partner)) null else pick.id
    }
}

/**
 * 试听: a short line said once in the chosen voice over the same realtime model as a call,
 * so the learner hears what the partner will sound like. Same text as iOS.
 */
object VoiceSample {
    const val LINE = "Hi! This is how I'll sound when we talk."
    const val INSTRUCTION = "You record short voice samples for a language-learning app. When you receive a line, say exactly that line once, in English, in a warm, natural, conversational tone, then stop. Do not add, translate or explain anything."
    val request: String get() = "Say this line: \"$LINE\""

    /** About 20 s of 24 kHz PCM16; a sample longer than that is not a sample. */
    const val MAX_BYTES = 24_000 * 2 * 20

    /** Collects the sample's audio until the model finishes its turn. */
    class Collector {
        private val buffer = ByteArrayOutputStream()
        var finished = false
            private set
        val pcm: ByteArray get() = buffer.toByteArray()

        /** False once the sample is complete; throws when it failed or ran too long. */
        fun consume(event: LiveEvent): Boolean {
            if (finished) return false
            when (event) {
                is LiveEvent.Audio -> {
                    buffer.write(event.pcm)
                    if (buffer.size() > MAX_BYTES) throw LiveProtocolException.overloaded()
                }
                LiveEvent.TurnComplete -> {
                    finished = true
                    if (buffer.size() == 0) throw LiveProtocolException.invalid()
                    return false
                }
                LiveEvent.Interrupted -> buffer.reset()
                else -> Unit
            }
            return true
        }
    }
}
