import AVFoundation
import Combine
import CryptoKit
import SwiftUI
import UIKit

/// 试听 for 「对方的声音」: the realtime model says `VoiceSample.line` once in a voice. The sample is
/// kept on this device (per provider, model and voice), so hearing it again costs nothing.
@MainActor
final class VoicePreviewController: NSObject, ObservableObject, AVAudioPlayerDelegate {
    enum State: Equatable { case idle, loading(String), playing(String) }
    @Published private(set) var state: State = .idle
    @Published private(set) var errorMessage: String?
    private var generation = 0
    private var recording: SampleRecording?
    private var player: AVAudioPlayer?
    private var sessionActive = false

    func isLoading(_ voice: PartnerVoice) -> Bool { state == .loading(voice.id) }
    func isPlaying(_ voice: PartnerVoice) -> Bool { state == .playing(voice.id) }

    func play(_ voice: PartnerVoice, using api: any PracticeServing) {
        stop()
        errorMessage = nil
        let spec: LiveConnectionSpec
        do { spec = try api.voiceSampleConnection(for: voice) } catch {
            errorMessage = error.localizedDescription
            return
        }
        generation += 1
        let current = generation
        let file = Self.cacheFile(spec: spec, voice: voice)
        if let saved = try? Data(contentsOf: file), !saved.isEmpty {
            start(saved, voice: voice)
            return
        }
        state = .loading(voice.id)
        let recording = SampleRecording(spec: spec)
        self.recording = recording
        Task { [weak self] in
            do {
                let wav = VoiceSample.wav(try await recording.run())
                guard let self, self.generation == current else { return }
                try? FileManager.default.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
                try? wav.write(to: file, options: .atomic)
                self.recording = nil
                self.start(wav, voice: voice)
            } catch {
                guard let self, self.generation == current, !(error is CancellationError) else { return }
                self.recording = nil
                self.state = .idle
                self.errorMessage = Self.message(for: error)
            }
        }
    }

    func stop() {
        generation += 1
        recording?.cancel()
        recording = nil
        player?.stop()
        player = nil
        state = .idle
        deactivate()
    }

    private func start(_ wav: Data, voice: PartnerVoice) {
        do {
            PodcastPlayer.shared.pause()
            let session = AVAudioSession.sharedInstance()
            try session.setCategory(.playback, mode: .spokenAudio, options: [.duckOthers])
            try session.setActive(true)
            sessionActive = true
            let player = try AVAudioPlayer(data: wav)
            player.delegate = self
            self.player = player
            guard player.play() else { throw PracticeNetworkError.invalidReply }
            state = .playing(voice.id)
        } catch {
            player = nil
            state = .idle
            deactivate()
            errorMessage = "试听暂时播放不了，请稍后再试。"
        }
    }

    nonisolated func audioPlayerDidFinishPlaying(_ player: AVAudioPlayer, successfully flag: Bool) {
        let finished = ObjectIdentifier(player)
        Task { @MainActor [weak self] in
            guard let self, let current = self.player, ObjectIdentifier(current) == finished else { return }
            self.player = nil
            self.state = .idle
            self.deactivate()
        }
    }

    private func deactivate() {
        guard sessionActive else { return }
        sessionActive = false
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
    }

    private static func message(for error: Error) -> String {
        if let failure = error as? SampleRecording.Failure { return failure.message }
        if case let .server(message) = error as? LiveProtocolError { return message }
        return "试听没有成功，请检查网络、API Key 和实时语音模型后再试。"
    }

    private static func cacheFile(spec: LiveConnectionSpec, voice: PartnerVoice) -> URL {
        let key = [spec.provider.rawValue, spec.model, voice.name(for: spec.provider), VoiceSample.line].joined(separator: "\u{0}")
        let name = SHA256.hash(data: Data(key.utf8)).map { String(format: "%02x", $0) }.joined().prefix(40)
        let caches = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0]
        return caches.appendingPathComponent("voice-samples", isDirectory: true).appendingPathComponent("\(name).wav")
    }
}

/// One sample over its own socket: setup, one line, the audio of the reply, then hang up.
@MainActor
private final class SampleRecording {
    struct Failure: Error { let message: String }
    private let spec: LiveConnectionSpec
    private let client = LiveWebSocketClient()
    private var collector = VoiceSample.Collector()
    private var continuation: CheckedContinuation<Data, Error>?
    private var timeout: Task<Void, Never>?

    init(spec: LiveConnectionSpec) { self.spec = spec }

    func run() async throws -> Data {
        try await withCheckedThrowingContinuation { continuation in
            self.continuation = continuation
            timeout = Task { [weak self] in
                try? await Task.sleep(nanoseconds: 30_000_000_000)
                guard !Task.isCancelled else { return }
                self?.finish(.failure(Failure(message: "试听等太久了，请检查网络后再试。")))
            }
            Task { [weak self] in
                guard let self else { return }
                do {
                    try await self.client.connect(self.spec, generation: 1,
                        handler: { [weak self] event, _ in self?.receive(event) },
                        failure: { [weak self] _, diagnostics in
                            let message = diagnostics.message.replacingOccurrences(of: "已有内容已保留。", with: "")
                            self?.finish(.failure(Failure(message: "试听没有连上：\(message)")))
                        })
                } catch {
                    self.finish(.failure(error))
                }
            }
        }
    }

    func cancel() { finish(.failure(CancellationError())) }

    private func receive(_ event: LiveEvent) {
        if case .setupComplete = event {
            Task { [weak self] in
                guard let self else { return }
                do { try await self.client.sendText(VoiceSample.request, generation: 1) } catch { self.finish(.failure(error)) }
            }
        }
        do {
            if try !collector.consume(event), collector.finished { finish(.success(collector.pcm)) }
        } catch {
            finish(.failure(error))
        }
    }

    private func finish(_ result: Result<Data, Error>) {
        guard let continuation else { return }
        self.continuation = nil
        timeout?.cancel()
        let client = client
        Task { await client.close() }
        continuation.resume(with: result)
    }
}

/// One voice as a capsule: name, what it sounds like, and whether it is playing.
private struct VoiceChip: View {
    let voice: PartnerVoice
    let provider: AIProviderKind
    let isOwn: Bool
    let selected: Bool
    @ObservedObject var preview: VoicePreviewController
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: 10) {
                VoiceStatusIcon(loading: preview.isLoading(voice), playing: preview.isPlaying(voice), selected: selected)
                VStack(alignment: .leading, spacing: 1) {
                    HStack(spacing: 4) {
                        Text(voice.name(for: provider)).font(.subheadline.weight(.semibold)).foregroundColor(Brand.ink)
                        if isOwn { Text("原声").font(.caption2.weight(.semibold)).foregroundColor(Brand.accent) }
                    }
                    Text(voice.label(for: provider)).font(.caption).foregroundColor(Brand.secondary).lineLimit(1)
                }
            }
            .padding(.leading, 12).padding(.trailing, 16).frame(minHeight: 52)
            .background(Brand.surface)
            .clipShape(Capsule())
            .overlay(Capsule().stroke(selected ? Brand.accent : Brand.line, lineWidth: selected ? 1.5 : 1))
        }
        .buttonStyle(.plain)
        .accessibilityElement(children: .combine)
        .accessibilityLabel("\(voice.name(for: provider))，\(voice.label(for: provider))\(isOwn ? "，原声" : "")")
        .accessibilityHint("选用并试听")
        .accessibilityAddTraits(selected ? .isSelected : [])
        .accessibilityIdentifier("voice-\(voice.id)")
    }
}

/// A speaker that turns into a spinner while the sample is made and pulses while it plays.
private struct VoiceStatusIcon: View {
    let loading: Bool
    let playing: Bool
    let selected: Bool
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var pulse = false

    var body: some View {
        ZStack {
            if loading {
                ProgressView().scaleEffect(0.75)
            } else {
                Image(systemName: playing ? "speaker.wave.2.fill" : "speaker.wave.1")
                    .font(.footnote.weight(.semibold))
                    .foregroundColor(playing || selected ? Brand.accent : Brand.secondary)
                    .scaleEffect(pulse ? 1.18 : 1)
            }
        }
        .frame(width: 22, height: 22)
        .onAppear { animate(playing) }
        .onChange(of: playing) { animate($0) }
    }

    private func animate(_ playing: Bool) {
        if playing && !reduceMotion {
            withAnimation(.easeInOut(duration: 0.45).repeatForever(autoreverses: true)) { pulse = true }
        } else {
            withAnimation(.easeOut(duration: 0.15)) { pulse = false }
        }
    }
}

/// 「声音」 on the preparation page: tapping a voice picks it for this rehearsal and plays a sample.
struct RehearsalVoicePicker: View {
    let partner: String
    let provider: AIProviderKind
    @Binding var selection: PartnerVoice
    @ObservedObject var preview: VoicePreviewController
    @Environment(\.practiceService) private var api

    var body: some View {
        let own = PartnerVoice.own(for: partner, provider: provider)
        VStack(alignment: .leading, spacing: 10) {
            Text("声音").font(.headline).foregroundColor(Brand.ink)
            ScrollViewReader { reader in
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 10) {
                        // The partner's own voice leads; the rest keep the catalog order.
                        ForEach([own] + PartnerVoice.all.filter { $0 != own }) { voice in
                            VoiceChip(voice: voice, provider: provider, isOwn: voice == own, selected: voice == selection, preview: preview) {
                                if voice != selection { UISelectionFeedbackGenerator().selectionChanged() }
                                selection = voice
                                preview.play(voice, using: api)
                            }
                            .id(voice.id)
                        }
                    }
                    .padding(.horizontal, 20).padding(.vertical, 1)
                }
                .padding(.horizontal, -20)
                .onAppear { reader.scrollTo(selection.id) }
                .onChange(of: own) { _ in reader.scrollTo(selection.id) }
            }
            Text(preview.errorMessage ?? "语音通话里 \(partner) 用这个声音。点一下试听，「原声」是 \(partner) 本来的声音。")
                .font(.caption).foregroundColor(preview.errorMessage == nil ? Brand.secondary : Brand.accent)
                .fixedSize(horizontal: false, vertical: true)
        }
        .onDisappear { preview.stop() }
    }
}

/// 「我的 → 对方的声音」: one voice for every partner, or each keeps their own.
struct VoiceSettingsView: View {
    @EnvironmentObject private var aiSettings: AISettingsStore
    @Environment(\.dismiss) private var dismiss
    @Environment(\.practiceService) private var api
    @AppStorage(PartnerVoice.preferenceKey) private var preferredID = ""
    @StateObject private var preview = VoicePreviewController()

    private var provider: AIProviderKind { aiSettings.settings.provider }

    var body: some View {
        ZStack {
            PageBackground()
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    Text("选一个声音后，所有对方都用它说话；准备对话时还能为这一场单独换。试听由你的实时语音模型生成一句，保存在本机。")
                        .font(.subheadline).foregroundColor(Brand.secondary).lineSpacing(3)
                        .fixedSize(horizontal: false, vertical: true)
                    VStack(spacing: 0) {
                        row(title: "跟随角色", subtitle: "每个人用自己的声音", selected: PartnerVoice.with(id: preferredID) == nil,
                            identifier: "voice-follow-partner") {
                            preview.stop()
                            preferredID = ""
                        }
                        ForEach(PartnerVoice.all) { voice in
                            Brand.line.frame(height: 1)
                            row(title: voice.name(for: provider), subtitle: voice.label(for: provider), selected: preferredID == voice.id,
                                voice: voice, identifier: "voice-\(voice.id)") {
                                preferredID = voice.id
                                preview.play(voice, using: api)
                            }
                        }
                    }
                    .surfaceCard(padding: 0)
                    if let message = preview.errorMessage {
                        Text(message).font(.caption).foregroundColor(Brand.accent).fixedSize(horizontal: false, vertical: true)
                    }
                    Text("文字对话的朗读用的是手机自带的声音，不受这里影响。").font(.caption).foregroundColor(Brand.secondary)
                }
                .padding(.horizontal, 20).padding(.top, 20).padding(.bottom, 32)
                .readableColumn()
            }
        }
        .navigationBack(title: "对方的声音") { dismiss() }
        .onDisappear { preview.stop() }
    }

    private func row(title: String, subtitle: String, selected: Bool, voice: PartnerVoice? = nil, identifier: String,
                     action: @escaping () -> Void) -> some View {
        Button {
            if !selected { UISelectionFeedbackGenerator().selectionChanged() }
            action()
        } label: {
            HStack(spacing: 12) {
                if let voice {
                    VoiceStatusIcon(loading: preview.isLoading(voice), playing: preview.isPlaying(voice), selected: selected)
                } else {
                    Image(systemName: "person.2").font(.footnote).foregroundColor(selected ? Brand.accent : Brand.secondary)
                        .frame(width: 22, height: 22)
                }
                VStack(alignment: .leading, spacing: 2) {
                    Text(title).font(.subheadline.weight(.semibold)).foregroundColor(Brand.ink)
                    Text(subtitle).font(.caption).foregroundColor(Brand.secondary)
                }
                Spacer(minLength: 8)
                if selected {
                    Image(systemName: "checkmark").font(.footnote.weight(.bold)).foregroundColor(Brand.accent)
                }
            }
            .padding(.horizontal, 16).frame(minHeight: 56).contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(selected ? .isSelected : [])
        .accessibilityIdentifier(identifier)
    }
}
