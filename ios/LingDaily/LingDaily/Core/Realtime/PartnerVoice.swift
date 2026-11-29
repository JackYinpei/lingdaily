import Foundation

/// The eight prebuilt voices a partner can speak with (「对方的声音」). `id` is the Gemini name,
/// which rehearsals and settings store; OpenAI plays its counterpart, so a pick survives a
/// change of provider. Same table as Android's `PartnerVoice`.
struct PartnerVoice: Equatable, Hashable, Identifiable {
    enum Kind { case female, male, neutral }

    let id: String
    let openAI: String
    private let geminiKind: Kind
    private let geminiTone: String
    private let openAIKind: Kind
    private let openAITone: String

    func name(for provider: AIProviderKind) -> String { provider == .gemini ? id : openAI }

    /// e.g. 女声 · 轻快
    func label(for provider: AIProviderKind) -> String {
        let (kind, tone) = provider == .gemini ? (geminiKind, geminiTone) : (openAIKind, openAITone)
        let gender: String
        switch kind {
        case .female: gender = "女声"
        case .male: gender = "男声"
        case .neutral: gender = "中性"
        }
        return "\(gender) · \(tone)"
    }

    static let all: [PartnerVoice] = [
        .init(id: "Aoede", openAI: "coral", geminiKind: .female, geminiTone: "轻快", openAIKind: .female, openAITone: "温暖"),
        .init(id: "Kore", openAI: "sage", geminiKind: .female, geminiTone: "干脆", openAIKind: .female, openAITone: "平静"),
        .init(id: "Leda", openAI: "shimmer", geminiKind: .female, geminiTone: "年轻", openAIKind: .female, openAITone: "清亮"),
        .init(id: "Zephyr", openAI: "alloy", geminiKind: .female, geminiTone: "明亮", openAIKind: .neutral, openAITone: "平和"),
        .init(id: "Puck", openAI: "ash", geminiKind: .male, geminiTone: "活泼", openAIKind: .male, openAITone: "爽朗"),
        .init(id: "Charon", openAI: "echo", geminiKind: .male, geminiTone: "沉稳", openAIKind: .male, openAITone: "柔和"),
        .init(id: "Fenrir", openAI: "verse", geminiKind: .male, geminiTone: "热情", openAIKind: .male, openAITone: "生动"),
        .init(id: "Orus", openAI: "ballad", geminiKind: .male, geminiTone: "坚定", openAIKind: .male, openAITone: "抒情"),
    ]

    static func with(id: String?) -> PartnerVoice? { all.first { $0.id == id } }

    /// The partner's own voice on this provider, used when nobody picks one.
    static func own(for partner: String, provider: AIProviderKind) -> PartnerVoice {
        switch provider {
        case .gemini:
            let name = LiveInstructions.voiceForPartner(partner)
            return all.first { $0.id == name } ?? all[0]
        case .openai:
            let name = LiveInstructions.openAIVoiceForPartner(partner)
            return all.first { $0.openAI == name } ?? all[0]
        }
    }

    /// 「我的 → 对方的声音」: one voice for every partner; nil lets each keep their own.
    static let preferenceKey = "partnerVoice"

    static func preferred(defaults: UserDefaults = .standard) -> PartnerVoice? {
        with(id: defaults.string(forKey: preferenceKey))
    }

    /// What a rehearsal sounds like: its own pick, else the preference, else the partner's own voice.
    static func current(for session: PracticeSession, preferred: PartnerVoice?, provider: AIProviderKind) -> PartnerVoice {
        with(id: session.voice) ?? preferred ?? own(for: session.scenario.partner, provider: provider)
    }

    /// What the preparation page stores for the learner's pick: nothing while it is simply the
    /// partner's own voice and no preference would replace it.
    static func stored(_ pick: PartnerVoice, partner: String, provider: AIProviderKind, preferred: PartnerVoice?) -> String? {
        preferred == nil && pick == own(for: partner, provider: provider) ? nil : pick.id
    }
}

/// 试听: a short line said once in the chosen voice over the same realtime model as a call,
/// so the learner hears what the partner will sound like.
enum VoiceSample {
    static let line = "Hi! This is how I'll sound when we talk."
    static let instruction = "You record short voice samples for a language-learning app. When you receive a line, say exactly that line once, in English, in a warm, natural, conversational tone, then stop. Do not add, translate or explain anything."
    static var request: String { "Say this line: \"\(line)\"" }
    /// About 20 s of 24 kHz PCM16; a sample longer than that is not a sample.
    static let maxBytes = 24_000 * 2 * 20

    /// Collects the sample's audio until the model finishes its turn.
    struct Collector {
        private(set) var pcm = Data()
        private(set) var finished = false

        /// False once the sample is complete (or too long to be one).
        mutating func consume(_ event: LiveEvent) throws -> Bool {
            guard !finished else { return false }
            switch event {
            case .audio(let chunk):
                pcm.append(chunk)
                guard pcm.count <= VoiceSample.maxBytes else { throw LiveProtocolError.overloaded }
            case .turnComplete:
                finished = true
                guard !pcm.isEmpty else { throw LiveProtocolError.invalid }
                return false
            case .interrupted:
                pcm.removeAll()
            default:
                break
            }
            return true
        }
    }

    /// RIFF/WAVE around raw 24 kHz mono PCM16.
    static func wav(_ pcm: Data, sampleRate: Int = 24_000) -> Data {
        var header = Data()
        func append32(_ value: UInt32) { withUnsafeBytes(of: value.littleEndian) { header.append(contentsOf: $0) } }
        func append16(_ value: UInt16) { withUnsafeBytes(of: value.littleEndian) { header.append(contentsOf: $0) } }
        header.append(contentsOf: Array("RIFF".utf8)); append32(UInt32(36 + pcm.count))
        header.append(contentsOf: Array("WAVEfmt ".utf8)); append32(16); append16(1); append16(1)
        append32(UInt32(sampleRate)); append32(UInt32(sampleRate * 2)); append16(2); append16(16)
        header.append(contentsOf: Array("data".utf8)); append32(UInt32(pcm.count))
        return header + pcm
    }
}
