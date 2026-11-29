import Foundation

/// 零母语挑战: how much of what the learner said in a rehearsal was Chinese, counted from their
/// subtitles and typed lines. English counts by word and Chinese at 1.5 characters a word (about
/// the length of a Chinese word), so a word weighs the same in either language. Same rules and
/// numbers as Android's `NativeLanguageScore`.
struct NativeLanguageScore: Equatable {
    struct Piece: Equatable {
        let text: String
        let isChinese: Bool
    }

    /// A learner line with Chinese in it, cut into pieces so the Chinese can be marked.
    struct Spot: Equatable, Identifiable {
        let id: UUID
        let pieces: [Piece]
    }

    enum Tier: Equatable {
        case perfect, nearly, mostly, mixed, native

        init(percent: Int) {
            switch percent {
            case ...0: self = .perfect
            case ...5: self = .nearly
            case ...15: self = .mostly
            case ...40: self = .mixed
            default: self = .native
            }
        }

        /// The four characters on the seal, two to a row.
        var seal: String {
            switch self {
            case .perfect: return "全英通关"
            case .nearly: return "几乎全英"
            case .mostly: return "英多中少"
            case .mixed: return "中英混搭"
            case .native: return "再接再厉"
            }
        }
    }

    static let charactersPerWord = 1.5
    /// Less than about two short sentences is too little to rate.
    static let minimumWords = 8.0

    let englishWords: Int
    let chineseCharacters: Int
    let spots: [Spot]

    init(lines: [(id: UUID, text: String)]) {
        var english = 0, chinese = 0
        var spots: [Spot] = []
        for line in lines {
            english += Self.englishWordCount(line.text)
            let characters = line.text.unicodeScalars.filter(Self.isHan).count
            chinese += characters
            if characters > 0 { spots.append(Spot(id: line.id, pieces: Self.pieces(of: line.text))) }
        }
        englishWords = english
        chineseCharacters = chinese
        self.spots = spots
    }

    init(session: PracticeSession) {
        self.init(lines: session.learnerMessages.map { (id: $0.id, text: $0.text) })
    }

    var chineseWords: Double { Double(chineseCharacters) / Self.charactersPerWord }
    var totalWords: Double { Double(englishWords) + chineseWords }
    var isRated: Bool { totalWords >= Self.minimumWords }

    /// Whole percent of Chinese: any Chinese at all is at least 1, any English keeps it under 100.
    var nativePercent: Int {
        guard chineseCharacters > 0 else { return 0 }
        guard englishWords > 0 else { return 100 }
        return min(99, max(1, Int((chineseWords / totalWords * 100).rounded())))
    }

    var score: Int { 100 - nativePercent }
    var tier: Tier { Tier(percent: nativePercent) }
    /// Separate bits of Chinese across all lines.
    var chineseBits: Int { spots.reduce(0) { $0 + $1.pieces.filter(\.isChinese).count } }

    // MARK: Counting

    static func isHan(_ scalar: Unicode.Scalar) -> Bool {
        switch scalar.value {
        case 0x3007, 0x3400...0x4DBF, 0x4E00...0x9FFF, 0xF900...0xFAFF, 0x20000...0x2EBEF, 0x30000...0x3134F: return true
        default: return false
        }
    }

    /// Full-width and CJK punctuation, which belongs to the Chinese next to it.
    private static func isCJKPunctuation(_ scalar: Unicode.Scalar) -> Bool {
        (0x3000...0x303F).contains(scalar.value) || (0xFF00...0xFFEF).contains(scalar.value)
    }

    private static func isEnglishLetter(_ scalar: Unicode.Scalar) -> Bool {
        scalar.value < 0x250 && scalar.properties.isAlphabetic
    }

    /// Runs of letters (with apostrophes, as in "I'm") that hold at least one Latin letter.
    static func englishWordCount(_ text: String) -> Int {
        var count = 0
        var inWord = false
        for scalar in text.unicodeScalars {
            if isEnglishLetter(scalar) {
                if !inWord { count += 1; inWord = true }
            } else if !(inWord && (scalar == "'" || scalar == "\u{2019}")) {
                inWord = false
            }
        }
        return count
    }

    /// The line cut into Chinese and other pieces. Punctuation after Chinese, and spaces
    /// between two Chinese pieces, stay with the Chinese.
    static func pieces(of text: String) -> [Piece] {
        var runs: [Piece] = []
        var current = ""
        var chinese = false
        for scalar in text.unicodeScalars {
            let belongs = isHan(scalar) || (chinese && isCJKPunctuation(scalar))
            if belongs != chinese, !current.isEmpty {
                runs.append(Piece(text: current, isChinese: chinese))
                current = ""
            }
            chinese = belongs
            current.unicodeScalars.append(scalar)
        }
        if !current.isEmpty { runs.append(Piece(text: current, isChinese: chinese)) }

        var merged: [Piece] = []
        for (index, run) in runs.enumerated() {
            let bridges = !run.isChinese && run.text.allSatisfy(\.isWhitespace)
                && index > 0 && runs[index - 1].isChinese && index + 1 < runs.count && runs[index + 1].isChinese
            let piece = bridges ? Piece(text: run.text, isChinese: true) : run
            if let last = merged.last, last.isChinese == piece.isChinese {
                merged[merged.count - 1] = Piece(text: last.text + piece.text, isChinese: piece.isChinese)
            } else {
                merged.append(piece)
            }
        }
        return merged
    }
}

/// Where a rehearsal stands against the learner's earlier ones: the best score in the same
/// scenario and the run of rehearsals with no Chinese at all. Only rated rehearsals count,
/// and only those before this one, so an old summary reads the same as it did then.
struct ZeroNativeStanding: Equatable {
    let score: NativeLanguageScore
    /// The best score in earlier finished rehearsals of this scenario; nil for the first one rated.
    let previousBest: Int?
    /// Rated rehearsals in a row with no Chinese, ending with this one; 0 when this one had some.
    let streak: Int
    /// The streak of 2 or more that this rehearsal ended, else 0.
    let endedStreak: Int

    var isNewRecord: Bool { previousBest.map { score.score > $0 } ?? false }

    init?(session: PracticeSession, among sessions: [PracticeSession]) {
        let score = NativeLanguageScore(session: session)
        guard score.isRated else { return nil }
        let earlier = sessions
            .filter { $0.id != session.id && $0.phase == .completed && $0.createdAt < session.createdAt }
            .sorted { $0.createdAt > $1.createdAt }
            .map { (session: $0, score: NativeLanguageScore(session: $0)) }
            .filter { $0.score.isRated }
        let run = earlier.prefix { $0.score.nativePercent == 0 }.count
        self.score = score
        previousBest = earlier.filter { $0.session.scenario.id == session.scenario.id }.map(\.score.score).max()
        streak = score.nativePercent == 0 ? run + 1 : 0
        endedStreak = score.nativePercent == 0 || run < 2 ? 0 : run
    }
}
