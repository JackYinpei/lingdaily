package com.qcy.lingdaily.core.model

import java.util.UUID
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 零母语挑战: how much of what the learner said in a rehearsal was Chinese, counted from their
 * subtitles and typed lines. English counts by word and Chinese at 1.5 characters a word (about
 * the length of a Chinese word), so a word weighs the same in either language. Same rules and
 * numbers as the iOS app's `NativeLanguageScore`.
 */
class NativeLanguageScore(lines: List<Pair<UUID, String>>) {
    data class Piece(val text: String, val isChinese: Boolean)

    /** A learner line with Chinese in it, cut into pieces so the Chinese can be marked. */
    data class Spot(val id: UUID, val pieces: List<Piece>) {
        val text: String get() = pieces.joinToString("") { it.text }
    }

    enum class Tier(val seal: String) {
        PERFECT("全英通关"), NEARLY("几乎全英"), MOSTLY("英多中少"), MIXED("中英混搭"), NATIVE("再接再厉");

        companion object {
            fun of(percent: Int): Tier = when {
                percent <= 0 -> PERFECT
                percent <= 5 -> NEARLY
                percent <= 15 -> MOSTLY
                percent <= 40 -> MIXED
                else -> NATIVE
            }
        }
    }

    val englishWords: Int
    val chineseCharacters: Int
    val spots: List<Spot>

    init {
        var english = 0
        var chinese = 0
        val found = mutableListOf<Spot>()
        for ((id, text) in lines) {
            english += englishWordCount(text)
            val characters = text.codePoints().filter { isHan(it) }.count().toInt()
            chinese += characters
            if (characters > 0) found += Spot(id, pieces(text))
        }
        englishWords = english
        chineseCharacters = chinese
        spots = found
    }

    constructor(session: PracticeSession) : this(session.learnerMessages.map { it.id to it.text })

    val chineseWords: Double get() = chineseCharacters / CHARACTERS_PER_WORD
    val totalWords: Double get() = englishWords + chineseWords
    val isRated: Boolean get() = totalWords >= MINIMUM_WORDS

    /** Whole percent of Chinese: any Chinese at all is at least 1, any English keeps it under 100. */
    val nativePercent: Int
        get() = when {
            chineseCharacters == 0 -> 0
            englishWords == 0 -> 100
            else -> min(99, max(1, (chineseWords / totalWords * 100).roundToInt()))
        }

    val score: Int get() = 100 - nativePercent
    val tier: Tier get() = Tier.of(nativePercent)

    /** Separate bits of Chinese across all lines. */
    val chineseBits: Int get() = spots.sumOf { spot -> spot.pieces.count { it.isChinese } }

    companion object {
        const val CHARACTERS_PER_WORD = 1.5

        /** Less than about two short sentences is too little to rate. */
        const val MINIMUM_WORDS = 8.0

        fun isHan(codePoint: Int): Boolean = codePoint == 0x3007 || codePoint in 0x3400..0x4DBF || codePoint in 0x4E00..0x9FFF ||
            codePoint in 0xF900..0xFAFF || codePoint in 0x20000..0x2EBEF || codePoint in 0x30000..0x3134F

        /** Full-width and CJK punctuation, which belongs to the Chinese next to it. */
        private fun isCJKPunctuation(codePoint: Int): Boolean = codePoint in 0x3000..0x303F || codePoint in 0xFF00..0xFFEF

        private fun isEnglishLetter(codePoint: Int): Boolean = codePoint < 0x250 && Character.isLetter(codePoint)

        /** Runs of letters (with apostrophes, as in "I'm") that hold at least one Latin letter. */
        fun englishWordCount(text: String): Int {
            var count = 0
            var inWord = false
            for (codePoint in text.codePoints()) {
                if (isEnglishLetter(codePoint)) {
                    if (!inWord) {
                        count++
                        inWord = true
                    }
                } else if (!(inWord && (codePoint == '\''.code || codePoint == 0x2019))) {
                    inWord = false
                }
            }
            return count
        }

        /**
         * The line cut into Chinese and other pieces. Punctuation after Chinese, and spaces
         * between two Chinese pieces, stay with the Chinese.
         */
        fun pieces(text: String): List<Piece> {
            val runs = mutableListOf<Piece>()
            val current = StringBuilder()
            var chinese = false
            for (codePoint in text.codePoints()) {
                val belongs = isHan(codePoint) || (chinese && isCJKPunctuation(codePoint))
                if (belongs != chinese && current.isNotEmpty()) {
                    runs += Piece(current.toString(), chinese)
                    current.clear()
                }
                chinese = belongs
                current.appendCodePoint(codePoint)
            }
            if (current.isNotEmpty()) runs += Piece(current.toString(), chinese)

            val merged = mutableListOf<Piece>()
            for ((index, run) in runs.withIndex()) {
                val bridges = !run.isChinese && run.text.isNotEmpty() && run.text.all { it.isWhitespace() } &&
                    index > 0 && runs[index - 1].isChinese && index + 1 < runs.size && runs[index + 1].isChinese
                val piece = if (bridges) Piece(run.text, true) else run
                val last = merged.lastOrNull()
                if (last != null && last.isChinese == piece.isChinese) merged[merged.lastIndex] = Piece(last.text + piece.text, piece.isChinese)
                else merged += piece
            }
            return merged
        }
    }
}

/**
 * Where a rehearsal stands against the learner's earlier ones: the best score in the same
 * scenario and the run of rehearsals with no Chinese at all. Only rated rehearsals count,
 * and only those before this one, so an old summary reads the same as it did then.
 */
class ZeroNativeStanding private constructor(
    val score: NativeLanguageScore,
    /** The best score in earlier finished rehearsals of this scenario; null for the first one rated. */
    val previousBest: Int?,
    /** Rated rehearsals in a row with no Chinese, ending with this one; 0 when this one had some. */
    val streak: Int,
    /** The streak of 2 or more that this rehearsal ended, else 0. */
    val endedStreak: Int,
) {
    val isNewRecord: Boolean get() = previousBest != null && score.score > previousBest

    companion object {
        /** Null when the rehearsal is too short to rate. */
        fun of(session: PracticeSession, sessions: List<PracticeSession>): ZeroNativeStanding? {
            val score = NativeLanguageScore(session)
            if (!score.isRated) return null
            val earlier = sessions
                .filter { it.id != session.id && it.phase == PracticeSession.Phase.COMPLETED && it.createdAt < session.createdAt }
                .sortedByDescending { it.createdAt }
                .map { it to NativeLanguageScore(it) }
                .filter { it.second.isRated }
            val run = earlier.takeWhile { it.second.nativePercent == 0 }.size
            return ZeroNativeStanding(
                score = score,
                previousBest = earlier.filter { it.first.scenario.id == session.scenario.id }.maxOfOrNull { it.second.score },
                streak = if (score.nativePercent == 0) run + 1 else 0,
                endedStreak = if (score.nativePercent == 0 || run < 2) 0 else run,
            )
        }
    }
}
