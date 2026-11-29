import Foundation
import XCTest
@testable import PracticeCore

final class ZeroNativeAndVoiceTests: XCTestCase {
    private func scenario(_ id: String = "deadline", partner: String = "Alex") -> PracticeScenario {
        .init(id: id, title: "Test", subtitle: "Test", category: "Test", symbol: "mic",
              partner: partner, partnerRole: "Colleague", setting: "Synthetic rehearsal",
              steps: (0..<3).map { .init(id: "\($0)", goal: "Goal \($0)", prompt: "Prompt", translation: "译文",
                                       hint: "提示", keywords: "word", expression: "Example", meaning: "含义") })
    }

    private func object(_ json: String) throws -> [String: Any] {
        try XCTUnwrap(JSONSerialization.jsonObject(with: Data(json.utf8)) as? [String: Any])
    }

    private func geminiVoice(_ setup: String) throws -> String? {
        let generation = (try object(setup)["setup"] as? [String: Any])?["generationConfig"] as? [String: Any]
        return ((((generation?["speechConfig"] as? [String: Any])?["voiceConfig"] as? [String: Any])?["prebuiltVoiceConfig"]) as? [String: Any])?["voiceName"] as? String
    }

    private func openAIVoice(_ update: String) throws -> String? {
        let audio = (try object(update)["session"] as? [String: Any])?["audio"] as? [String: Any]
        return (audio?["output"] as? [String: Any])?["voice"] as? String
    }

    /// A finished Live rehearsal in which the learner said `lines`.
    private func rehearsal(_ lines: [String], scenario id: String = "deadline", at time: TimeInterval,
                           completed: Bool = true) -> PracticeSession {
        let start = Date(timeIntervalSince1970: time)
        var session = PracticeSession(scenario: scenario(id), useAI: true, now: start)
        session.beginLive(now: start)
        for (index, line) in lines.enumerated() {
            XCTAssertTrue(session.liveTranscript(id: UUID(), role: .user, text: line, now: start.addingTimeInterval(Double(index + 1))))
        }
        if completed { XCTAssertTrue(session.liveComplete(taskIndex: 2, now: start.addingTimeInterval(60))) }
        return session
    }

    // MARK: 对方的声音

    func testEveryVoiceHasACounterpartOnBothProviders() {
        XCTAssertEqual(PartnerVoice.all.map(\.id).sorted(), LiveInstructions.geminiAllVoices.sorted())
        XCTAssertEqual(PartnerVoice.all.map(\.openAI).sorted(), LiveInstructions.openAIAllVoices.sorted())
        XCTAssertEqual(PartnerVoice.with(id: "Kore")?.label(for: .gemini), "女声 · 干脆")
        XCTAssertEqual(PartnerVoice.with(id: "Zephyr")?.label(for: .openai), "中性 · 平和")
        XCTAssertEqual(PartnerVoice.with(id: "Puck")?.name(for: .openai), "ash")
        XCTAssertNil(PartnerVoice.with(id: "Nobody"))
    }

    func testCallsUseTheRehearsalsVoiceThenThePreferenceThenThePartnersOwn() throws {
        let plain = PracticeSession(scenario: scenario(), useAI: true)
        XCTAssertNil(plain.voice)
        XCTAssertEqual(try geminiVoice(LiveCodec.geminiSetup(model: "m", session: plain)), "Puck", "Alex keeps his own voice")
        XCTAssertEqual(try openAIVoice(LiveCodec.openAISessionUpdate(session: plain)), "ash")

        let kore = PartnerVoice.with(id: "Kore")
        XCTAssertEqual(try geminiVoice(LiveCodec.geminiSetup(model: "m", session: plain, preferredVoice: kore)), "Kore")
        XCTAssertEqual(try openAIVoice(LiveCodec.openAISessionUpdate(session: plain, preferredVoice: kore)), "sage")

        let picked = PracticeSession(scenario: scenario(), useAI: true, voice: "Orus")
        XCTAssertEqual(picked.voice, "Orus")
        XCTAssertEqual(try geminiVoice(LiveCodec.geminiSetup(model: "m", session: picked, preferredVoice: kore)), "Orus")
        XCTAssertEqual(try openAIVoice(LiveCodec.openAISessionUpdate(session: picked, preferredVoice: kore)), "ballad")

        XCTAssertNil(PracticeSession(scenario: scenario(), useAI: true, voice: "Nobody").voice, "Only known voices are stored")
    }

    func testThePreparationPageStoresAVoiceOnlyWhenItChangesSomething() {
        let puck = PartnerVoice.with(id: "Puck")!, kore = PartnerVoice.with(id: "Kore")!
        XCTAssertEqual(PartnerVoice.own(for: "Alex", provider: .gemini), puck)
        XCTAssertEqual(PartnerVoice.own(for: "Alex", provider: .openai), puck)
        XCTAssertNil(PartnerVoice.stored(puck, partner: "Alex", provider: .gemini, preferred: nil))
        XCTAssertEqual(PartnerVoice.stored(kore, partner: "Alex", provider: .gemini, preferred: nil), "Kore")
        // With a preference set, his own voice has to be written down or the preference would win.
        XCTAssertEqual(PartnerVoice.stored(puck, partner: "Alex", provider: .gemini, preferred: kore), "Puck")
        XCTAssertEqual(PartnerVoice.stored(kore, partner: "Alex", provider: .gemini, preferred: kore), "Kore")

        let defaults = UserDefaults(suiteName: "voice-\(UUID())")!
        XCTAssertNil(PartnerVoice.preferred(defaults: defaults))
        defaults.set("Leda", forKey: PartnerVoice.preferenceKey)
        XCTAssertEqual(PartnerVoice.preferred(defaults: defaults)?.id, "Leda")
        defaults.set("", forKey: PartnerVoice.preferenceKey)
        XCTAssertNil(PartnerVoice.preferred(defaults: defaults))
    }

    func testTheVoiceIsSyncedAndKeptByOlderShapes() throws {
        let picked = PracticeSession(scenario: scenario(), useAI: true, voice: "Fenrir")
        let encoded = try CloudSyncCoding.encoder.encode(picked)
        XCTAssertEqual(try object(String(decoding: encoded, as: UTF8.self))["voice"] as? String, "Fenrir")
        XCTAssertEqual(try CloudSyncCoding.decoder.decode(PracticeSession.self, from: encoded).voice, "Fenrir")
        let plain = try CloudSyncCoding.encoder.encode(PracticeSession(scenario: scenario(), useAI: true))
        XCTAssertNil(try object(String(decoding: plain, as: UTF8.self))["voice"], "nil is omitted")
    }

    func testVoiceSampleSetupsHaveTheVoiceAndNoTools() throws {
        let kore = PartnerVoice.with(id: "Kore")!
        let config = AIProviderConfiguration(apiKey: "test-key", baseURL: "", textModel: "t", liveModel: "models/live-test")
        let gemini = try LiveConnectionSpec.sample(provider: .gemini, config: config, voice: kore)
        XCTAssertEqual(gemini.model, "live-test")
        XCTAssertEqual(try geminiVoice(gemini.setupMessage), "Kore")
        let setup = try object(gemini.setupMessage)["setup"] as? [String: Any]
        XCTAssertNil(setup?["tools"])
        XCTAssertNil(setup?["inputAudioTranscription"])
        let instruction = ((setup?["systemInstruction"] as? [String: Any])?["parts"] as? [[String: Any]])?.first?["text"] as? String
        XCTAssertEqual(instruction, VoiceSample.instruction)

        let openAI = try LiveConnectionSpec.sample(provider: .openai, config: config, voice: kore)
        XCTAssertEqual(try openAIVoice(openAI.setupMessage), "sage")
        XCTAssertEqual(openAI.headers["Authorization"], "Bearer test-key")
        XCTAssertNil((try object(openAI.setupMessage)["session"] as? [String: Any])?["tools"])

        XCTAssertThrowsError(try LiveConnectionSpec.sample(provider: .gemini, config: AIProviderConfiguration(), voice: kore))
    }

    func testTheSampleCollectorKeepsAudioUntilTheTurnEnds() throws {
        var collector = VoiceSample.Collector()
        XCTAssertTrue(try collector.consume(.setupComplete))
        XCTAssertTrue(try collector.consume(.audio(Data([1, 0]))))
        XCTAssertTrue(try collector.consume(.interrupted))
        XCTAssertTrue(try collector.consume(.audio(Data([2, 0, 3, 0]))))
        XCTAssertFalse(try collector.consume(.turnComplete))
        XCTAssertEqual(collector.pcm, Data([2, 0, 3, 0]))
        XCTAssertFalse(try collector.consume(.audio(Data([9, 9]))), "Nothing is added after the turn")

        var silent = VoiceSample.Collector()
        XCTAssertThrowsError(try silent.consume(.turnComplete), "A turn with no audio is a failed sample")

        let wav = VoiceSample.wav(Data([1, 0, 2, 0]))
        XCTAssertEqual(wav.count, 48)
        XCTAssertEqual(String(decoding: wav.prefix(4), as: UTF8.self), "RIFF")
        XCTAssertEqual(wav[24..<28], Data([0xC0, 0x5D, 0, 0]), "24 kHz")
    }

    // MARK: 零母语

    func testEnglishCountsByWordAndChineseByOneAndAHalfCharacters() {
        let english = NativeLanguageScore(lines: [(UUID(), "I'm sorry, but I can't finish it by Friday."), (UUID(), "Could we push it to Monday?")])
        XCTAssertEqual(english.englishWords, 15)
        XCTAssertEqual(english.chineseCharacters, 0)
        XCTAssertEqual(english.nativePercent, 0)
        XCTAssertEqual(english.score, 100)
        XCTAssertEqual(english.tier, .perfect)
        XCTAssertTrue(english.isRated)
        XCTAssertTrue(english.spots.isEmpty)

        // 6 English words and 4 characters (2.67 words): 31%.
        let mixed = NativeLanguageScore(lines: [(UUID(), "I want my 押金 back, 谢谢 please, okay?")])
        XCTAssertEqual(mixed.englishWords, 6)
        XCTAssertEqual(mixed.chineseCharacters, 4)
        XCTAssertTrue(mixed.isRated)
        XCTAssertEqual(mixed.nativePercent, 31)
        XCTAssertEqual(mixed.score, 69)
        XCTAssertEqual(mixed.tier, .mixed)
        XCTAssertEqual(mixed.chineseBits, 2)

        let chineseOnly = NativeLanguageScore(lines: [(UUID(), "我不知道怎么说这个东西，太难了吧")])
        XCTAssertEqual(chineseOnly.nativePercent, 100)
        XCTAssertEqual(chineseOnly.tier, .native)

        // One character in a long English answer still counts.
        let words = Array(repeating: "word", count: 200).joined(separator: " ")
        XCTAssertEqual(NativeLanguageScore(lines: [(UUID(), words + " 嗯")]).nativePercent, 1)
        XCTAssertEqual(NativeLanguageScore(lines: [(UUID(), "OK " + String(repeating: "我", count: 300))]).nativePercent, 99)

        XCTAssertFalse(NativeLanguageScore(lines: [(UUID(), "Sure, sounds good.")]).isRated, "Three words are too few to rate")
        XCTAssertEqual(NativeLanguageScore.englishWordCount("café's naïve 3 x—y"), 4)
    }

    func testChineseIsCutOutWithItsPunctuationAndInnerSpaces() {
        XCTAssertEqual(NativeLanguageScore.pieces(of: "Can I 退 押金，please?"), [
            .init(text: "Can I ", isChinese: false), .init(text: "退 押金，", isChinese: true), .init(text: "please?", isChinese: false),
        ])
        XCTAssertEqual(NativeLanguageScore.pieces(of: "嗯… OK"), [
            .init(text: "嗯", isChinese: true), .init(text: "… OK", isChinese: false),
        ])
        XCTAssertEqual(NativeLanguageScore.pieces(of: "Hello."), [.init(text: "Hello.", isChinese: false)])
    }

    func testTiersAndSeals() {
        XCTAssertEqual([0, 1, 5, 6, 15, 16, 40, 41, 100].map { NativeLanguageScore.Tier(percent: $0) },
                       [.perfect, .nearly, .nearly, .mostly, .mostly, .mixed, .mixed, .native, .native])
        XCTAssertEqual(NativeLanguageScore.Tier.perfect.seal, "全英通关")
        XCTAssertTrue([NativeLanguageScore.Tier.perfect, .nearly, .mostly, .mixed, .native].allSatisfy { $0.seal.count == 4 })
    }

    func testRecordsAndStreaksOnlyCountEarlierFinishedRatedRehearsals() throws {
        let clean = ["I'm sorry but the report is going to be late.", "Can I send it to you on Monday morning?"]
        let slip = ["I'm sorry but the report is going to be late.", "Can I send it to you 下周一 morning?"]
        let a = rehearsal(slip, at: 1_000)
        let b = rehearsal(clean, scenario: "hotel", at: 2_000)
        let short = rehearsal(["Fine."], at: 2_500)
        let unfinished = rehearsal(slip, at: 2_700, completed: false)
        let c = rehearsal(clean, at: 3_000)
        let later = rehearsal(slip, at: 9_000)
        let all = [later, c, unfinished, short, b, a]

        let first = try XCTUnwrap(ZeroNativeStanding(session: a, among: all))
        XCTAssertNil(first.previousBest)
        XCTAssertFalse(first.isNewRecord)
        XCTAssertEqual(first.streak, 0)

        let second = try XCTUnwrap(ZeroNativeStanding(session: b, among: all))
        XCTAssertNil(second.previousBest, "Another scenario has its own record")
        XCTAssertEqual(second.streak, 1)

        let third = try XCTUnwrap(ZeroNativeStanding(session: c, among: all))
        XCTAssertEqual(third.score.score, 100)
        XCTAssertEqual(third.previousBest, a.flatMapScore)
        XCTAssertTrue(third.isNewRecord)
        XCTAssertEqual(third.streak, 2, "The short and the unfinished rehearsals neither count nor break it")

        let broken = try XCTUnwrap(ZeroNativeStanding(session: later, among: all))
        XCTAssertEqual(broken.streak, 0)
        XCTAssertEqual(broken.endedStreak, 2)
        XCTAssertEqual(broken.previousBest, 100)
        XCTAssertFalse(broken.isNewRecord)

        XCTAssertNil(ZeroNativeStanding(session: short, among: all), "Too short to rate")
    }
}

private extension PracticeSession {
    var flatMapScore: Int { NativeLanguageScore(session: self).score }
}
