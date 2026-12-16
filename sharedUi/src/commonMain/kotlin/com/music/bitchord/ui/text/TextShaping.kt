package com.music.bitchord.ui.text

/*
 * What the lyrics need to know about text that Kotlin's standard library does
 * not say: scripts, bidi direction, word and grapheme boundaries. The JVM
 * actuals are the java.lang.Character / java.text calls this code made before
 * it became common, so Android and the desktop draw exactly as they did.
 */

/** The Unicode scripts the lyrics tell apart; everything else is [OTHER]. */
enum class Script { LATIN, GREEK, CYRILLIC, ARMENIAN, GEORGIAN, HANGUL, HAN, HIRAGANA, KATAKANA, COMMON, INHERITED, OTHER }

/** A code point's strong bidi direction: L, R/AL, or neither. */
enum class StrongDirection { LTR, RTL, NONE }

expect fun scriptOf(codePoint: Int): Script

expect fun strongDirection(codePoint: Int): StrongDirection

/** Boundaries of [text] as `BreakIterator.getWordInstance()` walks them, 0 and length included. */
expect fun wordBoundaries(text: String): IntArray

/** Boundaries of [text]'s user-perceived characters (grapheme clusters), 0 and length included. */
expect fun graphemeBoundaries(text: String): IntArray

/** Embedding level of every char of [text] (default-LTR paragraph); null when [text] needs no bidi. */
expect fun bidiLevels(text: String): ByteArray?

/** [seconds] signed with one decimal in the device's locale, then " s": "+0.5 s". */
expect fun formatOffsetSeconds(seconds: Float): String

fun codePointAt(text: CharSequence, index: Int): Int {
    val high = text[index]
    if (high.isHighSurrogate() && index + 1 < text.length) {
        val low = text[index + 1]
        if (low.isLowSurrogate()) return ((high.code - 0xD800) shl 10) + (low.code - 0xDC00) + 0x10000
    }
    return high.code
}

fun charCount(codePoint: Int): Int = if (codePoint >= 0x10000) 2 else 1

/**
 * Reorders [objects][start, start+count) from logical to visual order by their
 * [levels], as `java.text.Bidi.reorderVisually` does (Unicode rule L2): from the
 * highest level down to the lowest odd one, every run at or above it is reversed.
 */
fun reorderVisually(levels: ByteArray, levelStart: Int, objects: Array<Any>, objectStart: Int, count: Int) {
    if (count <= 1) return
    var highest = 0
    var lowestOdd = Int.MAX_VALUE
    for (i in 0 until count) {
        val level = levels[levelStart + i].toInt()
        if (level > highest) highest = level
        if (level % 2 == 1 && level < lowestOdd) lowestOdd = level
    }
    var level = highest
    while (level >= lowestOdd) {
        var i = 0
        while (i < count) {
            if (levels[levelStart + i] >= level) {
                var end = i
                while (end + 1 < count && levels[levelStart + end + 1] >= level) end++
                var a = objectStart + i
                var b = objectStart + end
                while (a < b) {
                    val t = objects[a]; objects[a] = objects[b]; objects[b] = t
                    a++; b--
                }
                i = end + 1
            } else {
                i++
            }
        }
        level--
    }
}
