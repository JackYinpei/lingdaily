package com.qcy.lingdaily.ui.practice

import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.qcy.lingdaily.app.AppContainer
import com.qcy.lingdaily.core.audio.wavFile
import com.qcy.lingdaily.core.network.AIProviderKind
import com.qcy.lingdaily.core.network.LiveWebSocketClient
import com.qcy.lingdaily.core.network.PartnerVoice
import com.qcy.lingdaily.core.network.PracticeNetworkException
import com.qcy.lingdaily.core.network.VoiceSample
import com.qcy.lingdaily.core.realtime.LiveConnectionConfig
import com.qcy.lingdaily.core.realtime.LiveEvent
import com.qcy.lingdaily.core.realtime.LiveProtocolException
import com.qcy.lingdaily.ui.AppIcons
import com.qcy.lingdaily.ui.Brand
import com.qcy.lingdaily.ui.Hairline
import com.qcy.lingdaily.ui.LocalApp
import com.qcy.lingdaily.ui.LocalNavigator
import com.qcy.lingdaily.ui.ReadableColumn
import com.qcy.lingdaily.ui.Screen
import com.qcy.lingdaily.ui.ScreenScaffold
import com.qcy.lingdaily.ui.SurfaceCard
import com.qcy.lingdaily.ui.Type
import com.qcy.lingdaily.ui.semibold

/**
 * 试听 for 「对方的声音」: the realtime model says `VoiceSample.LINE` once in a voice, over its own
 * socket. The sample is kept on this device (per provider, model and voice), so hearing it
 * again costs nothing. Everything here runs on the main thread.
 */
class VoicePreviewController(private val app: AppContainer) {
    sealed interface State {
        data object Idle : State
        data class Loading(val id: String) : State
        data class Playing(val id: String) : State
    }

    var state by mutableStateOf<State>(State.Idle)
        private set
    var errorMessage by mutableStateOf<String?>(null)
        private set

    private var generation = 0L
    private var client: LiveWebSocketClient? = null
    private var timeout: Job? = null
    private var player: MediaPlayer? = null
    private var focus: AudioFocusRequest? = null
    private val audioManager = app.context.getSystemService(AudioManager::class.java)

    fun isLoading(voice: PartnerVoice) = state == State.Loading(voice.id)
    fun isPlaying(voice: PartnerVoice) = state == State.Playing(voice.id)

    fun play(voice: PartnerVoice) {
        stop()
        errorMessage = null
        val config = try {
            app.api.voiceSampleConnection(voice)
        } catch (error: PracticeNetworkException) {
            errorMessage = error.message
            return
        }
        val current = ++generation
        val file = cacheFile(config, voice)
        if (file.isFile && file.length() > 0) {
            start(file, voice, current)
            return
        }
        state = State.Loading(voice.id)
        app.speech.stopAll()
        val socket = LiveWebSocketClient(ContextCompat.getMainExecutor(app.context))
        client = socket
        val collector = VoiceSample.Collector()

        fun fail(message: String) {
            if (generation != current) return
            closeSocket()
            state = State.Idle
            errorMessage = message
        }
        timeout = app.scope.launch {
            delay(SAMPLE_TIMEOUT_MS)
            fail("试听等太久了，请检查网络后再试。")
        }
        try {
            socket.connect(config, 1L, handler = handler@{ event, _ ->
                if (generation != current) return@handler
                if (event is LiveEvent.SetupComplete) {
                    try {
                        socket.sendText(VoiceSample.request, 1L)
                    } catch (_: LiveProtocolException) {
                        return@handler fail(FAILED)
                    }
                }
                val more = try {
                    collector.consume(event)
                } catch (_: LiveProtocolException) {
                    return@handler fail(FAILED)
                }
                if (more || !collector.finished) return@handler
                val pcm = collector.pcm
                closeSocket()
                app.scope.launch {
                    val saved = withContext(Dispatchers.IO) {
                        runCatching {
                            file.parentFile?.mkdirs()
                            file.writeBytes(wavFile(pcm, sampleRate = 24_000))
                        }.isSuccess
                    }
                    if (generation != current) return@launch
                    if (saved) start(file, voice, current) else fail(FAILED)
                }
            }, failure = { _, diagnostics ->
                fail("试听没有连上：" + diagnostics.message.replace("已有内容已保留。", ""))
            })
        } catch (_: Exception) {
            fail(FAILED)
        }
    }

    fun stop() {
        generation++
        closeSocket()
        releasePlayer()
        state = State.Idle
    }

    private fun closeSocket() {
        timeout?.cancel()
        timeout = null
        client?.close()
        client = null
    }

    private fun start(file: File, voice: PartnerVoice, current: Long) {
        app.podcast.pause()
        app.speech.stopAll()
        val created = MediaPlayer()
        try {
            created.setAudioAttributes(ATTRIBUTES)
            created.setDataSource(file.path)
            created.setOnCompletionListener { if (generation == current) stop() }
            created.setOnErrorListener { _, _, _ ->
                if (generation == current) {
                    stop()
                    errorMessage = "试听暂时播放不了，请稍后再试。"
                }
                true
            }
            created.prepare()
            val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK).setAudioAttributes(ATTRIBUTES).build()
            if (audioManager.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) focus = request
            player = created
            created.start()
            state = State.Playing(voice.id)
        } catch (_: Exception) {
            created.release()
            file.delete()
            releasePlayer()
            state = State.Idle
            errorMessage = "试听暂时播放不了，请稍后再试。"
        }
    }

    private fun releasePlayer() {
        player?.let { runCatching { it.release() } }
        player = null
        focus?.let { audioManager.abandonAudioFocusRequest(it) }
        focus = null
    }

    private fun cacheFile(config: LiveConnectionConfig, voice: PartnerVoice): File {
        val key = listOf(config.provider.name, config.model, voice.name(config.provider), VoiceSample.LINE).joinToString("\u0000")
        val name = MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }.take(40)
        return File(File(app.context.cacheDir, "voice-samples"), "$name.wav")
    }

    private companion object {
        const val SAMPLE_TIMEOUT_MS = 30_000L
        const val FAILED = "试听没有成功，请检查网络、API Key 和实时语音模型后再试。"
        val ATTRIBUTES: AudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    }
}

/** One controller per page; the sample stops when the page goes away. */
@Composable
fun rememberVoicePreview(): VoicePreviewController {
    val app = LocalApp.current
    val preview = remember { VoicePreviewController(app) }
    DisposableEffect(preview) { onDispose { preview.stop() } }
    return preview
}

/** A speaker that turns into a spinner while the sample is made and pulses while it plays. */
@Composable
private fun VoiceStatusIcon(loading: Boolean, playing: Boolean, selected: Boolean) {
    val colors = Brand.colors
    Box(Modifier.size(22.dp), contentAlignment = Alignment.Center) {
        if (loading) {
            CircularProgressIndicator(Modifier.size(16.dp), color = colors.secondary, strokeWidth = 2.dp)
        } else {
            val pulse = if (playing && !reducedMotion()) {
                rememberInfiniteTransition(label = "voice").animateFloat(1f, 1.18f,
                    infiniteRepeatable(tween(450), RepeatMode.Reverse), label = "pulse").value
            } else 1f
            Icon(AppIcons.VolumeUp, null, Modifier.size(18.dp).scale(pulse),
                tint = if (playing || selected) colors.accent else colors.secondary)
        }
    }
}

@Composable
private fun VoiceChip(voice: PartnerVoice, provider: AIProviderKind, isOwn: Boolean, selected: Boolean,
                      preview: VoicePreviewController, onClick: () -> Unit) {
    val colors = Brand.colors
    Row(
        Modifier.heightIn(min = 52.dp).clip(CircleShape).background(colors.surface)
            .border(if (selected) 1.5.dp else 1.dp, if (selected) colors.accent else colors.line, CircleShape)
            .clickable(role = Role.RadioButton, onClick = onClick)
            .semantics(mergeDescendants = true) {
                this.selected = selected
                contentDescription = "${voice.name(provider)}，${voice.label(provider)}${if (isOwn) "，原声" else ""}，选用并试听"
            }
            .testTag("voice-${voice.id}")
            .padding(start = 12.dp, end = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        VoiceStatusIcon(preview.isLoading(voice), preview.isPlaying(voice), selected)
        Column {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(voice.name(provider), style = Type.subheadline.semibold, color = colors.ink)
                if (isOwn) Text("原声", style = Type.caption2.semibold, color = colors.accent)
            }
            Text(voice.label(provider), style = Type.caption, color = colors.secondary, maxLines = 1)
        }
    }
}

/** 「声音」 on the preparation page: tapping a voice picks it for this rehearsal and plays a sample. */
@Composable
fun RehearsalVoicePicker(partner: String, provider: AIProviderKind, selection: PartnerVoice,
                         preview: VoicePreviewController, onSelect: (PartnerVoice) -> Unit) {
    val colors = Brand.colors
    val haptics = LocalHapticFeedback.current
    val own = PartnerVoice.own(partner)
    // The partner's own voice leads, then a preference that replaces it; the rest keep the catalog order.
    val voices = remember(own) {
        listOf(own) + listOfNotNull(selection.takeIf { it != own }) + PartnerVoice.all.filter { it != own && it != selection }
    }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("声音", style = Type.headline, color = colors.ink)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            for (voice in voices) {
                VoiceChip(voice, provider, isOwn = voice == own, selected = voice == selection, preview = preview) {
                    if (voice != selection) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onSelect(voice)
                    preview.play(voice)
                }
            }
        }
        val error = preview.errorMessage
        Text(error ?: "语音通话里 $partner 用这个声音。点一下试听，「原声」是 $partner 本来的声音。",
            style = Type.caption, color = if (error == null) colors.secondary else colors.accent)
    }
}

/** 「我的 → 对方的声音」: one voice for every partner, or each keeps their own. */
@Composable
fun VoiceSettingsScreen(screen: Screen.Voices) {
    val app = LocalApp.current
    val navigator = LocalNavigator.current
    val settings = app.settings
    val colors = Brand.colors
    val haptics = LocalHapticFeedback.current
    val provider = app.aiSettings.settings.provider
    val preview = rememberVoicePreview()
    val preferred = PartnerVoice.withId(settings.partnerVoice)

    @Composable
    fun VoiceRow(title: String, subtitle: String, selected: Boolean, voice: PartnerVoice?, tag: String, onClick: () -> Unit) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp)
                .clickable(role = Role.RadioButton) {
                    if (!selected) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onClick()
                }
                .semantics(mergeDescendants = true) { this.selected = selected }
                .testTag(tag)
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (voice != null) VoiceStatusIcon(preview.isLoading(voice), preview.isPlaying(voice), selected)
            else Icon(AppIcons.Person, null, Modifier.size(20.dp), tint = if (selected) colors.accent else colors.secondary)
            Column(Modifier.weight(1f)) {
                Text(title, style = Type.subheadline.semibold, color = colors.ink)
                Text(subtitle, style = Type.caption, color = colors.secondary)
            }
            if (selected) Icon(AppIcons.Check, null, Modifier.size(18.dp), tint = colors.accent)
        }
    }

    ScreenScaffold(title = "对方的声音", onBack = { navigator.close(screen) }) {
        ReadableColumn(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text("选一个声音后，所有对方都用它说话；准备对话时还能为这一场单独换。试听由你的实时语音模型生成一句，保存在本机。",
                    style = Type.subheadline, color = colors.secondary)
                SurfaceCard(padding = 0.dp) {
                    VoiceRow("跟随角色", "每个人用自己的声音", preferred == null, null, "voice-follow-partner") {
                        preview.stop()
                        settings.partnerVoice = ""
                    }
                    for (voice in PartnerVoice.all) {
                        Hairline()
                        VoiceRow(voice.name(provider), voice.label(provider), preferred == voice, voice, "voice-${voice.id}") {
                            settings.partnerVoice = voice.id
                            preview.play(voice)
                        }
                    }
                }
                preview.errorMessage?.let { Text(it, style = Type.caption, color = colors.accent) }
                Text("没有英语朗读引擎时，文字对话的朗读也用这个声音。", style = Type.caption, color = colors.secondary)
                Spacer(Modifier.width(1.dp))
            }
        }
    }
}
