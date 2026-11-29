import Combine
import SwiftUI
import UIKit

/// 零母语挑战 on the summary: the score counts up, then a vermilion seal is pressed onto the
/// card with a thud, and a new record or a streak pops in. Right after a rehearsal it plays
/// once; an old summary (or 减弱动态效果) shows the final state at once.
struct ZeroNativeCard: View {
    /// Worked out once per summary: it reads every earlier rehearsal in the archive.
    private final class Standing: ObservableObject {
        let value: ZeroNativeStanding?
        let score: NativeLanguageScore
        init(session: PracticeSession, among sessions: [PracticeSession]) {
            value = ZeroNativeStanding(session: session, among: sessions)
            score = value?.score ?? NativeLanguageScore(session: session)
        }
    }

    let celebrates: Bool
    @StateObject private var standing: Standing
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var progress: Double = 0
    @State private var stamped = false
    /// When the seal landed; the specks of ink fly for `InkSplash.duration` after it.
    @State private var splashStart: Date?
    @State private var splashDone = false
    @State private var thud = false
    @State private var badges = false
    @State private var played = false

    init(session: PracticeSession, among sessions: [PracticeSession], celebrates: Bool) {
        self.celebrates = celebrates
        _standing = StateObject(wrappedValue: Standing(session: session, among: sessions))
    }

    var body: some View {
        if let standing = standing.value {
            card(standing)
        } else if standing.score.totalWords > 0 {
            VStack(alignment: .leading, spacing: 6) {
                Text("零母语挑战").font(.headline).foregroundColor(Brand.ink)
                Text("这次说得还太少，打不了分。多说两三句英文，下次就有成绩了。")
                    .font(.subheadline).foregroundColor(Brand.secondary).fixedSize(horizontal: false, vertical: true)
            }
            .frame(maxWidth: .infinity, alignment: .leading).surfaceCard()
            .accessibilityElement(children: .combine)
            .accessibilityIdentifier("zero-native-unrated")
        }
    }

    private func card(_ standing: ZeroNativeStanding) -> some View {
        let score = standing.score
        return VStack(alignment: .leading, spacing: 14) {
            Text("零母语挑战").font(.headline).foregroundColor(Brand.ink)
            HStack(alignment: .firstTextBaseline, spacing: 4) {
                Text("0").modifier(CountingNumber(value: progress * Double(score.score)))
                    .font(.system(size: 60, weight: .bold, design: .serif)).foregroundColor(Brand.ink)
                    .monospacedDigit()
                Text("分").font(.title3.weight(.semibold)).foregroundColor(Brand.ink)
            }
            .padding(.top, -6)
            Text(Self.tagline(score)).font(.subheadline).foregroundColor(Brand.ink)
                .fixedSize(horizontal: false, vertical: true)
                .padding(.trailing, 84)
            MixBar(englishShare: Double(score.score) / 100, progress: progress)
            Text("英文 \(score.englishWords) 词 · 中文 \(score.chineseCharacters) 字 · 母语占比 \(score.nativePercent)%")
                .font(.caption).foregroundColor(Brand.secondary)
            if !badgeLines(standing).isEmpty {
                VStack(alignment: .leading, spacing: 8) {
                    ForEach(badgeLines(standing), id: \.text) { badge in BadgeRow(badge: badge) }
                }
                .scaleEffect(badges ? 1 : 0.6, anchor: .leading)
                .opacity(badges ? 1 : 0)
            }
            Text("按你说的字幕和打的字统计：英文按词，中文约 1.5 个字算一个词。")
                .font(.caption2).foregroundColor(Brand.secondary).fixedSize(horizontal: false, vertical: true)
        }
        .padding(20)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(Brand.surface)
        .clipShape(RoundedRectangle(cornerRadius: 20, style: .continuous))
        .overlay(RoundedRectangle(cornerRadius: 20, style: .continuous).stroke(Brand.line, lineWidth: 1))
        .overlay(alignment: .topTrailing) {
            ZStack {
                if let splashStart, !splashDone {
                    TimelineView(.animation) { timeline in
                        InkSplash(progress: min(1, timeline.date.timeIntervalSince(splashStart) / InkSplash.duration), seed: score.score)
                    }
                }
                SealStamp(text: score.tier.seal, solid: score.tier == .perfect)
                    .scaleEffect(stamped ? 1 : 2.6)
                    .rotationEffect(.degrees(stamped ? -9 : -32))
                    .opacity(stamped ? 0.92 : 0)
            }
            .frame(width: 96, height: 96)
            .padding(.top, 14).padding(.trailing, 14)
        }
        .offset(y: thud ? 3 : 0)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(Self.spoken(standing))
        .accessibilityIdentifier("zero-native-card")
        .task { await play(standing) }
    }

    @MainActor
    private func play(_ standing: ZeroNativeStanding) async {
        guard !played else { return }
        played = true
        guard celebrates, !reduceMotion else {
            progress = 1; stamped = true; badges = true
            return
        }
        try? await Task.sleep(nanoseconds: 250_000_000)
        withAnimation(.easeOut(duration: 1.0)) { progress = 1 }
        try? await Task.sleep(nanoseconds: 1_050_000_000)
        withAnimation(.spring(response: 0.28, dampingFraction: 0.62)) { stamped = true }
        try? await Task.sleep(nanoseconds: 140_000_000)
        UIImpactFeedbackGenerator(style: .heavy).impactOccurred()
        splashStart = Date()
        withAnimation(.spring(response: 0.12, dampingFraction: 0.35)) { thud = true }
        try? await Task.sleep(nanoseconds: 110_000_000)
        withAnimation(.spring(response: 0.25, dampingFraction: 0.6)) { thud = false }
        try? await Task.sleep(nanoseconds: 350_000_000)
        Task { @MainActor in
            try? await Task.sleep(nanoseconds: UInt64(InkSplash.duration * 1_000_000_000))
            splashDone = true
        }
        guard !badgeLines(standing).isEmpty else { return }
        withAnimation(.spring(response: 0.42, dampingFraction: 0.58)) { badges = true }
        if standing.isNewRecord || standing.streak >= 2 {
            UINotificationFeedbackGenerator().notificationOccurred(.success)
        }
    }

    struct Badge: Equatable {
        enum Style { case record, streak, plain }
        let text: String
        let style: Style
    }

    private func badgeLines(_ standing: ZeroNativeStanding) -> [Badge] {
        var lines: [Badge] = []
        let score = standing.score.score
        if let best = standing.previousBest {
            if standing.isNewRecord {
                lines.append(.init(text: "新纪录 · 比这个场景之前的最好成绩多 \(score - best) 分", style: .record))
            } else if score == 100 && best == 100 {
                lines.append(.init(text: "这个场景又是满分", style: .plain))
            } else {
                lines.append(.init(text: "这个场景的最好成绩是 \(best) 分", style: .plain))
            }
        }
        if standing.streak >= 2 {
            lines.append(.init(text: "零母语连胜 \(standing.streak) 场", style: .streak))
        } else if standing.streak == 1 {
            lines.append(.init(text: "零母语连胜从这一场开始", style: .plain))
        } else if standing.endedStreak >= 2 {
            lines.append(.init(text: "零母语连胜停在了 \(standing.endedStreak) 场，下一场再接上", style: .plain))
        }
        return lines
    }

    static func tagline(_ score: NativeLanguageScore) -> String {
        switch score.tier {
        case .perfect: return "一个中文字都没说。"
        case .nearly: return "只冒出 \(score.chineseBits) 处中文，差一点就是满分。"
        case .mostly: return "大部分是英文，还有 \(score.chineseBits) 处中文。"
        case .mixed: return "中文占了 \(score.nativePercent)%，试试把它们换成简单的英文。"
        case .native: return "这次中文比英文多。先用最简单的英文开口，也算数。"
        }
    }

    private static func spoken(_ standing: ZeroNativeStanding) -> String {
        let score = standing.score
        var parts = ["零母语挑战 \(score.score) 分", "母语占比百分之 \(score.nativePercent)", score.tier.seal, tagline(score)]
        if standing.isNewRecord { parts.append("新纪录") }
        if standing.streak >= 2 { parts.append("零母语连胜 \(standing.streak) 场") }
        return parts.joined(separator: "，")
    }
}

private struct BadgeRow: View {
    let badge: ZeroNativeCard.Badge
    var body: some View {
        HStack(spacing: 6) {
            switch badge.style {
            case .record:
                Image(systemName: "rosette").font(.caption.weight(.bold))
            case .streak:
                Image(systemName: "flame.fill").font(.caption.weight(.bold))
            case .plain:
                EmptyView()
            }
            Text(badge.text).font(.caption.weight(badge.style == .plain ? .regular : .semibold))
        }
        .foregroundColor(badge.style == .plain ? Brand.secondary : Brand.accent)
        .padding(.horizontal, badge.style == .plain ? 0 : 10).padding(.vertical, badge.style == .plain ? 0 : 5)
        .overlay(Capsule().stroke(badge.style == .plain ? Color.clear : Brand.accent.opacity(0.5), lineWidth: 1))
    }
}

/// The number as it counts up; SwiftUI interpolates `value` between animation frames.
private struct CountingNumber: ViewModifier, Animatable {
    var value: Double
    var animatableData: Double {
        get { value }
        set { value = newValue }
    }
    func body(content: Content) -> some View {
        Text("\(Int(value.rounded()))")
    }
}

/// English in ink, Chinese in the accent, filling from the left.
private struct MixBar: View {
    let englishShare: Double
    let progress: Double

    var body: some View {
        GeometryReader { geometry in
            let width = geometry.size.width
            ZStack(alignment: .leading) {
                Capsule().fill(Brand.line)
                HStack(spacing: 0) {
                    Rectangle().fill(Brand.ink).frame(width: width * englishShare * progress)
                    Rectangle().fill(Brand.accent).frame(width: width * (1 - englishShare) * progress)
                }
                .clipShape(Capsule())
            }
        }
        .frame(height: 8)
        .accessibilityHidden(true)
    }
}

/// A square seal of four characters. `solid` is a 白文 seal (characters cut out of a red square),
/// kept for a perfect score; the others are 朱文 (red characters inside a red frame).
struct SealStamp: View {
    let text: String
    var solid = false
    var size: CGFloat = 88

    var body: some View {
        let characters = Array(text.prefix(4)).map(String.init) + Array(repeating: "", count: max(0, 4 - text.count))
        ZStack {
            if solid {
                RoundedRectangle(cornerRadius: size * 0.1, style: .continuous).fill(Brand.accent)
            } else {
                RoundedRectangle(cornerRadius: size * 0.1, style: .continuous).stroke(Brand.accent, lineWidth: size * 0.055)
                RoundedRectangle(cornerRadius: size * 0.06, style: .continuous).stroke(Brand.accent, lineWidth: size * 0.016)
                    .padding(size * 0.085)
            }
            VStack(spacing: 0) {
                HStack(spacing: 0) { glyph(characters[0]); glyph(characters[1]) }
                HStack(spacing: 0) { glyph(characters[2]); glyph(characters[3]) }
            }
            .padding(size * 0.13)
        }
        .frame(width: size, height: size)
        .compositingGroup()
        .mask(SealWear(seed: text.unicodeScalars.reduce(0) { $0 &+ Int($1.value) }))
        .accessibilityHidden(true)
    }

    private func glyph(_ character: String) -> some View {
        Text(character)
            .font(Self.font(size: size * 0.31))
            .foregroundColor(solid ? Brand.surface : Brand.accent)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .minimumScaleFactor(0.5)
    }

    private static func font(size: CGFloat) -> Font {
        for name in ["STSongti-SC-Black", "STSongti-SC-Bold"] where UIFont(name: name, size: size) != nil {
            return .custom(name, size: size)
        }
        return .system(size: size, weight: .heavy, design: .serif)
    }
}

/// Little gaps where the ink did not take, so the seal looks pressed rather than printed.
private struct SealWear: View {
    let seed: Int

    var body: some View {
        Canvas { context, size in
            context.fill(Path(CGRect(origin: .zero, size: size)), with: .color(.black))
            context.blendMode = .destinationOut
            var random = UInt64(truncatingIfNeeded: seed) &* 6364136223846793005 &+ 1442695040888963407
            func next() -> CGFloat {
                random = random &* 6364136223846793005 &+ 1442695040888963407
                return CGFloat((random >> 33) % 10_000) / 10_000
            }
            for _ in 0..<34 {
                let radius = 0.35 + next() * 0.8
                let point = CGPoint(x: next() * size.width, y: next() * size.height)
                context.fill(Path(ellipseIn: CGRect(x: point.x - radius, y: point.y - radius, width: radius * 2, height: radius * 2)),
                             with: .color(.black))
            }
        }
    }
}

/// Specks of ink thrown out when the seal lands; they fly out and fade as `progress` goes 0 → 1.
private struct InkSplash: View {
    static let duration = 0.7
    let progress: Double
    let seed: Int

    var body: some View {
        Canvas { context, size in
            guard progress > 0, progress < 1 else { return }
            let centre = CGPoint(x: size.width / 2, y: size.height / 2)
            let fade = sin(progress * .pi)
            for index in 0..<10 {
                let angle = Double(index) / 10 * 2 * .pi + Double(seed % 7) * 0.3
                let reach = (40 + Double((index * 37 + seed) % 23)) * (0.55 + 0.45 * progress)
                let radius = (index % 3 == 0 ? 4.0 : 2.6) * (1 - 0.5 * progress)
                let point = CGPoint(x: centre.x + cos(angle) * reach, y: centre.y + sin(angle) * reach)
                context.fill(Path(ellipseIn: CGRect(x: point.x - radius, y: point.y - radius, width: radius * 2, height: radius * 2)),
                             with: .color(Brand.accent.opacity(0.85 * fade)))
            }
            let ring = 44 + 22 * progress
            context.stroke(Path(roundedRect: CGRect(x: centre.x - ring, y: centre.y - ring, width: ring * 2, height: ring * 2),
                                cornerRadius: ring * 0.2),
                           with: .color(Brand.accent.opacity(0.35 * fade)), lineWidth: 2)
        }
        .frame(width: 180, height: 180)
        .allowsHitTesting(false)
        .accessibilityHidden(true)
    }
}

/// A learner line with its Chinese marked in the accent.
func chineseMarked(_ text: String, font: Font) -> Text {
    NativeLanguageScore.pieces(of: text).reduce(Text("")) { line, piece in
        piece.isChinese
            ? line + Text(piece.text).font(font.weight(.semibold)).foregroundColor(Brand.accent).underline(true, color: Brand.accent.opacity(0.45))
            : line + Text(piece.text).font(font).foregroundColor(Brand.ink)
    }
}

/// 冒出中文的地方: every line where Chinese came up; a tap shows how to say the whole line in English.
struct ChineseSpotsSection: View {
    let score: NativeLanguageScore
    let lines: [SummaryLine]
    let reviewing: Bool
    let hasTextModel: Bool
    @State private var open: Set<UUID> = []

    var body: some View {
        if !score.spots.isEmpty {
            VStack(alignment: .leading, spacing: 10) {
                HStack(alignment: .firstTextBaseline) {
                    Text("冒出中文的地方").font(.headline).foregroundColor(Brand.ink)
                    Spacer(minLength: 8)
                    Text("\(score.chineseBits) 处").font(.caption.weight(.semibold)).foregroundColor(Brand.accent)
                }
                Text("点一句，看看英文怎么说。").font(.caption).foregroundColor(Brand.secondary)
                ForEach(score.spots) { spot in row(spot) }
            }
            .accessibilityIdentifier("chinese-spots")
        }
    }

    private func row(_ spot: NativeLanguageScore.Spot) -> some View {
        let expanded = open.contains(spot.id)
        let line = lines.first { $0.id == spot.id }
        return Button {
            withAnimation(.easeOut(duration: 0.2)) {
                if expanded { open.remove(spot.id) } else { open.insert(spot.id) }
            }
        } label: {
            VStack(alignment: .leading, spacing: 8) {
                HStack(alignment: .top, spacing: 10) {
                    chineseMarked(spot.pieces.map(\.text).joined(), font: Brand.english(.body))
                        .lineSpacing(3).fixedSize(horizontal: false, vertical: true)
                        .frame(maxWidth: .infinity, alignment: .leading)
                    Image(systemName: "chevron.down").font(.caption.weight(.semibold)).foregroundColor(Brand.secondary)
                        .rotationEffect(.degrees(expanded ? 180 : 0)).padding(.top, 4)
                }
                if expanded { answer(line).transition(.opacity) }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .surfaceCard(padding: 14)
        .accessibilityHint(expanded ? "收起" : "看英文说法")
        .accessibilityIdentifier("chinese-spot-\(spot.id)")
    }

    @ViewBuilder private func answer(_ line: SummaryLine?) -> some View {
        if let line, !line.isOwnWords {
            VStack(alignment: .leading, spacing: 4) {
                Text("英文可以说").font(.caption.weight(.medium)).foregroundColor(Brand.accent)
                Text(line.text).font(Brand.english(.body)).foregroundColor(Brand.ink)
                    .lineSpacing(3).fixedSize(horizontal: false, vertical: true).textSelection(.enabled)
                if !line.meaning.isEmpty { Text(line.meaning).font(.caption).foregroundColor(Brand.secondary) }
            }
        } else {
            Text(reviewing ? "正在整理英文说法…" : hasTextModel ? "这句还没有整理出英文说法。" : "在「接口设置」配置文字模型后，可以看到英文说法。")
                .font(.caption).foregroundColor(Brand.secondary)
        }
    }
}
