package com.qcy.lingdaily.ui.practice

import android.os.Build
import android.provider.Settings
import android.view.HapticFeedbackConstants
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.UUID
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.qcy.lingdaily.core.model.NativeLanguageScore
import com.qcy.lingdaily.core.model.PracticeSession
import com.qcy.lingdaily.core.model.SummaryLine
import com.qcy.lingdaily.core.model.ZeroNativeStanding
import com.qcy.lingdaily.ui.AppIcons
import com.qcy.lingdaily.ui.Brand
import com.qcy.lingdaily.ui.SurfaceCard
import com.qcy.lingdaily.ui.Type
import com.qcy.lingdaily.ui.medium
import com.qcy.lingdaily.ui.semibold

/** 系统「移除动画」 (animator duration scale 0): motion is skipped and the final state shown. */
@Composable
fun reducedMotion(): Boolean {
    val context = LocalContext.current
    return remember { Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }
}

/**
 * 零母语挑战 on the summary: the score counts up, then a vermilion seal is pressed onto the
 * card with a thud, and a new record or a streak pops in. Right after a rehearsal it plays
 * once; an old summary (or 移除动画) shows the final state at once.
 */
@Composable
fun ZeroNativeCard(session: PracticeSession, sessions: List<PracticeSession>, celebrates: Boolean) {
    val colors = Brand.colors
    val standing = remember(session.id) { ZeroNativeStanding.of(session, sessions) }
    if (standing == null) {
        val score = remember(session.id) { NativeLanguageScore(session) }
        if (score.totalWords > 0) {
            SurfaceCard(Modifier.semantics(mergeDescendants = true) {}.testTag("zero-native-unrated"), spacing = 6.dp) {
                Text("零母语挑战", style = Type.headline, color = colors.ink)
                Text("这次说得还太少，打不了分。多说两三句英文，下次就有成绩了。", style = Type.subheadline, color = colors.secondary)
            }
        }
        return
    }
    val score = standing.score
    val view = LocalView.current
    val animates = celebrates && !reducedMotion()
    // Survives the page being rebuilt (for example on rotation), so the seal is pressed only once.
    var played by rememberSaveable(session.id) { mutableStateOf(!animates) }
    val progress = remember { Animatable(if (played) 1f else 0f) }
    val stamp = remember { Animatable(if (played) 1f else 0f) }
    val splash = remember { Animatable(if (played) 1f else 0f) }
    val thud = remember { Animatable(0f) }
    val badges = remember { Animatable(if (played) 1f else 0f) }
    val lines = badgeLines(standing)

    LaunchedEffect(session.id) {
        if (played) return@LaunchedEffect
        played = true
        delay(250)
        progress.animateTo(1f, tween(1000, easing = FastOutSlowInEasing))
        launch { stamp.animateTo(1f, spring(dampingRatio = 0.55f, stiffness = 600f)) }
        delay(140)
        view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        launch { splash.animateTo(1f, tween(700, easing = LinearEasing)) }
        thud.animateTo(1f, spring(dampingRatio = 0.35f, stiffness = Spring.StiffnessHigh))
        thud.animateTo(0f, spring(dampingRatio = 0.6f, stiffness = Spring.StiffnessMedium))
        delay(250)
        if (lines.isEmpty()) return@LaunchedEffect
        launch { badges.animateTo(1f, spring(dampingRatio = 0.58f, stiffness = 400f)) }
        if (standing.isNewRecord || standing.streak >= 2) {
            view.performHapticFeedback(if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.LONG_PRESS)
        }
    }

    val shape = RoundedCornerShape(20.dp)
    Box(Modifier.fillMaxWidth().offset(y = (3 * thud.value).dp).testTag("zero-native-card")
        .clearAndSetSemantics { contentDescription = spoken(standing) }) {
        Column(
            Modifier.fillMaxWidth().clip(shape).background(colors.surface).border(1.dp, colors.line, shape).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text("零母语挑战", style = Type.headline, color = colors.ink)
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("${(progress.value * score.score).roundToInt()}", color = colors.ink,
                    style = TextStyle(fontSize = 58.sp, lineHeight = 60.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Serif))
                Text("分", style = Type.title3.semibold, color = colors.ink, modifier = Modifier.padding(bottom = 8.dp))
            }
            Text(tagline(score), style = Type.subheadline, color = colors.ink, modifier = Modifier.padding(end = 84.dp))
            MixBar(score.score / 100f, progress.value)
            Text("英文 ${score.englishWords} 词 · 中文 ${score.chineseCharacters} 字 · 母语占比 ${score.nativePercent}%",
                style = Type.caption, color = colors.secondary)
            if (lines.isNotEmpty()) {
                Column(
                    Modifier.graphicsLayer {
                        val value = badges.value
                        alpha = value.coerceIn(0f, 1f)
                        scaleX = 0.6f + 0.4f * value
                        scaleY = 0.6f + 0.4f * value
                        transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, 0.5f)
                    },
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) { for (line in lines) BadgeRow(line) }
            }
            Text("按你说的字幕和打的字统计：英文按词，中文约 1.5 个字算一个词。", style = Type.caption2, color = colors.secondary)
        }
        Box(Modifier.align(Alignment.TopEnd).padding(top = 14.dp, end = 14.dp).size(96.dp), contentAlignment = Alignment.Center) {
            if (splash.value > 0f && splash.value < 1f) InkSplash(splash.value, score.score)
            val value = stamp.value
            SealStamp(score.tier.seal, solid = score.tier == NativeLanguageScore.Tier.PERFECT, modifier = Modifier.graphicsLayer {
                val scale = 2.6f - 1.6f * value
                scaleX = scale
                scaleY = scale
                rotationZ = -32f + 23f * value
                alpha = (value * 0.92f).coerceIn(0f, 0.92f)
            })
        }
    }
}

private enum class BadgeStyle { RECORD, STREAK, PLAIN }

private data class Badge(val text: String, val style: BadgeStyle)

private fun badgeLines(standing: ZeroNativeStanding): List<Badge> = buildList {
    val score = standing.score.score
    val best = standing.previousBest
    if (best != null) {
        when {
            standing.isNewRecord -> add(Badge("新纪录 · 比这个场景之前的最好成绩多 ${score - best} 分", BadgeStyle.RECORD))
            score == 100 && best == 100 -> add(Badge("这个场景又是满分", BadgeStyle.PLAIN))
            else -> add(Badge("这个场景的最好成绩是 $best 分", BadgeStyle.PLAIN))
        }
    }
    when {
        standing.streak >= 2 -> add(Badge("零母语连胜 ${standing.streak} 场", BadgeStyle.STREAK))
        standing.streak == 1 -> add(Badge("零母语连胜从这一场开始", BadgeStyle.PLAIN))
        standing.endedStreak >= 2 -> add(Badge("零母语连胜停在了 ${standing.endedStreak} 场，下一场再接上", BadgeStyle.PLAIN))
    }
}

private fun tagline(score: NativeLanguageScore): String = when (score.tier) {
    NativeLanguageScore.Tier.PERFECT -> "一个中文字都没说。"
    NativeLanguageScore.Tier.NEARLY -> "只冒出 ${score.chineseBits} 处中文，差一点就是满分。"
    NativeLanguageScore.Tier.MOSTLY -> "大部分是英文，还有 ${score.chineseBits} 处中文。"
    NativeLanguageScore.Tier.MIXED -> "中文占了 ${score.nativePercent}%，试试把它们换成简单的英文。"
    NativeLanguageScore.Tier.NATIVE -> "这次中文比英文多。先用最简单的英文开口，也算数。"
}

private fun spoken(standing: ZeroNativeStanding): String {
    val score = standing.score
    return buildList {
        add("零母语挑战 ${score.score} 分")
        add("母语占比百分之 ${score.nativePercent}")
        add(score.tier.seal)
        add(tagline(score))
        if (standing.isNewRecord) add("新纪录")
        if (standing.streak >= 2) add("零母语连胜 ${standing.streak} 场")
    }.joinToString("，")
}

@Composable
private fun BadgeRow(badge: Badge) {
    val colors = Brand.colors
    val plain = badge.style == BadgeStyle.PLAIN
    Row(
        Modifier.then(if (plain) Modifier else Modifier.border(1.dp, colors.accent.copy(alpha = 0.5f), CircleShape).padding(horizontal = 10.dp, vertical = 5.dp)),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        when (badge.style) {
            BadgeStyle.RECORD -> Icon(AppIcons.Trophy, null, Modifier.size(14.dp), tint = colors.accent)
            BadgeStyle.STREAK -> Icon(AppIcons.Flame, null, Modifier.size(14.dp), tint = colors.accent)
            BadgeStyle.PLAIN -> Unit
        }
        Text(badge.text, style = if (plain) Type.caption else Type.caption.semibold, color = if (plain) colors.secondary else colors.accent)
    }
}

/** English in ink, Chinese in the accent, filling from the left. */
@Composable
private fun MixBar(englishShare: Float, progress: Float) {
    val colors = Brand.colors
    Canvas(Modifier.fillMaxWidth().height(8.dp).clip(CircleShape)) {
        drawRect(colors.line)
        val english = size.width * englishShare * progress
        drawRect(colors.ink, size = Size(english, size.height))
        drawRect(colors.accent, topLeft = Offset(english, 0f), size = Size(size.width * (1 - englishShare) * progress, size.height))
    }
}

/**
 * A square seal of four characters. `solid` is a 白文 seal (characters cut out of a red square),
 * kept for a perfect score; the others are 朱文 (red characters inside a red frame). Little gaps
 * where the ink did not take make it look pressed rather than printed.
 */
@Composable
fun SealStamp(text: String, solid: Boolean, modifier: Modifier = Modifier, size: Dp = 88.dp) {
    val colors = Brand.colors
    val characters = text.take(4).map { it.toString() } + List(maxOf(0, 4 - text.length)) { "" }
    val seed = text.sumOf { it.code }
    Box(
        modifier.size(size)
            .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
            .drawWithContent {
                val corner = CornerRadius(size.toPx() * 0.1f)
                if (solid) drawRoundRect(colors.accent, cornerRadius = corner)
                else {
                    val outer = size.toPx() * 0.055f
                    drawRoundRect(colors.accent, topLeft = Offset(outer / 2, outer / 2),
                        size = Size(this.size.width - outer, this.size.height - outer), cornerRadius = corner, style = Stroke(outer))
                    val inset = size.toPx() * 0.085f
                    drawRoundRect(colors.accent, topLeft = Offset(inset, inset), size = Size(this.size.width - inset * 2, this.size.height - inset * 2),
                        cornerRadius = CornerRadius(size.toPx() * 0.06f), style = Stroke(size.toPx() * 0.016f))
                }
                drawContent()
                var random = seed.toLong() * 6364136223846793005L + 1442695040888963407L
                fun next(): Float {
                    random = random * 6364136223846793005L + 1442695040888963407L
                    return ((random ushr 33) % 10_000).toFloat() / 10_000f
                }
                repeat(34) {
                    val radius = (0.35f + next() * 0.8f) * density
                    drawCircle(Color.Black, radius, Offset(next() * this.size.width, next() * this.size.height), blendMode = BlendMode.Clear)
                }
            }
            .clearAndSetSemantics {},
        contentAlignment = Alignment.Center,
    ) {
        val glyph = TextStyle(fontSize = (size.value * 0.31f).sp, lineHeight = (size.value * 0.36f).sp,
            fontWeight = FontWeight.Black, fontFamily = FontFamily.Serif, color = if (solid) colors.surface else colors.accent)
        Column(Modifier.padding(size * 0.13f), verticalArrangement = Arrangement.Center) {
            for (row in 0..1) Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                for (column in 0..1) Box(Modifier.weight(1f).fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(characters[row * 2 + column], style = glyph, maxLines = 1)
                }
            }
        }
    }
}

/** Specks of ink thrown out when the seal lands; they fly out and fade as `progress` goes 0 → 1. */
@Composable
private fun InkSplash(progress: Float, seed: Int) {
    val accent = Brand.colors.accent
    Canvas(Modifier.requiredSize(180.dp)) {
        val centre = Offset(size.width / 2, size.height / 2)
        val fade = sin(progress * PI).toFloat()
        for (index in 0 until 10) {
            val angle = index / 10.0 * 2 * PI + (seed % 7) * 0.3
            val reach = (40 + (index * 37 + seed) % 23) * (0.55f + 0.45f * progress) * density
            val radius = (if (index % 3 == 0) 4.0f else 2.6f) * (1 - 0.5f * progress) * density
            drawCircle(accent.copy(alpha = 0.85f * fade), radius,
                Offset(centre.x + (cos(angle) * reach).toFloat(), centre.y + (sin(angle) * reach).toFloat()))
        }
        val ring = (44 + 22 * progress) * density
        drawRoundRect(accent.copy(alpha = 0.35f * fade), topLeft = Offset(centre.x - ring, centre.y - ring), size = Size(ring * 2, ring * 2),
            cornerRadius = CornerRadius(ring * 0.2f), style = Stroke(2 * density))
    }
}

/** A learner line with its Chinese marked in the accent. */
@Composable
fun chineseMarked(text: String): AnnotatedString {
    val colors = Brand.colors
    return buildAnnotatedString {
        for (piece in NativeLanguageScore.pieces(text)) {
            if (piece.isChinese) {
                pushStyle(SpanStyle(color = colors.accent, fontWeight = FontWeight.SemiBold, textDecoration = TextDecoration.Underline))
                append(piece.text)
                pop()
            } else append(piece.text)
        }
    }
}

/** 冒出中文的地方: every line where Chinese came up; a tap shows how to say the whole line in English. */
@Composable
fun ChineseSpotsSection(score: NativeLanguageScore, lines: List<SummaryLine>, reviewing: Boolean, hasTextModel: Boolean) {
    if (score.spots.isEmpty()) return
    val colors = Brand.colors
    var open by remember { mutableStateOf(emptySet<UUID>()) }
    Column(Modifier.testTag("chinese-spots"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("冒出中文的地方", style = Type.headline, color = colors.ink, modifier = Modifier.weight(1f))
            Text("${score.chineseBits} 处", style = Type.caption.semibold, color = colors.accent)
        }
        Text("点一句，看看英文怎么说。", style = Type.caption, color = colors.secondary)
        for (spot in score.spots) {
            val expanded = spot.id in open
            val line = lines.firstOrNull { it.id == spot.id }
            val turn by animateFloatAsState(if (expanded) 180f else 0f, label = "chevron")
            SurfaceCard(
                Modifier.clickable(role = Role.Button) { open = if (expanded) open - spot.id else open + spot.id }
                    .testTag("chinese-spot-${spot.id}"),
                padding = 14.dp, spacing = 8.dp,
            ) {
                Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(chineseMarked(spot.text), style = Type.english(Type.body), color = colors.ink, modifier = Modifier.weight(1f))
                    Icon(AppIcons.ExpandMore, if (expanded) "收起" else "看英文说法", Modifier.padding(top = 2.dp).size(20.dp).rotate(turn),
                        tint = colors.secondary)
                }
                AnimatedVisibility(expanded, enter = fadeIn(), exit = fadeOut()) {
                    if (line != null && !line.isOwnWords) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("英文可以说", style = Type.caption.medium, color = colors.accent)
                            SelectionContainer { Text(line.text, style = Type.english(Type.body), color = colors.ink) }
                            if (line.meaning.isNotEmpty()) Text(line.meaning, style = Type.caption, color = colors.secondary)
                        }
                    } else {
                        Text(when {
                            reviewing -> "正在整理英文说法…"
                            hasTextModel -> "这句还没有整理出英文说法。"
                            else -> "在「接口设置」配置文字模型后，可以看到英文说法。"
                        }, style = Type.caption, color = colors.secondary)
                    }
                }
            }
        }
    }
}
