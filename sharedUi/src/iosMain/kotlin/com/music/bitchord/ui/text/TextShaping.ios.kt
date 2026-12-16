package com.music.bitchord.ui.text

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import platform.Foundation.NSMakeRange
import platform.Foundation.NSNumber
import platform.Foundation.NSNumberFormatter
import platform.Foundation.NSNumberFormatterDecimalStyle
import platform.Foundation.NSString
import platform.Foundation.NSStringEnumerationByComposedCharacterSequences
import platform.Foundation.NSStringEnumerationByWords
import platform.Foundation.create
import platform.Foundation.enumerateSubstringsInRange

// ponytail: block ranges stand in for the Unicode Script property on iOS (no public API for it);
// exact for every letter of these scripts, approximate only for rare symbols.
actual fun scriptOf(codePoint: Int): Script = when (codePoint) {
    in 0x0041..0x005A, in 0x0061..0x007A, in 0x00C0..0x024F, in 0x1E00..0x1EFF, in 0x2C60..0x2C7F,
    in 0xA720..0xA7FF, in 0xFF21..0xFF3A, in 0xFF41..0xFF5A -> Script.LATIN
    in 0x0370..0x03FF, in 0x1F00..0x1FFF -> Script.GREEK
    in 0x0400..0x052F, in 0x1C80..0x1C8F, in 0x2DE0..0x2DFF, in 0xA640..0xA69F -> Script.CYRILLIC
    in 0x0530..0x058F, in 0xFB13..0xFB17 -> Script.ARMENIAN
    in 0x10A0..0x10FF, in 0x1C90..0x1CBF, in 0x2D00..0x2D2F -> Script.GEORGIAN
    in 0x1100..0x11FF, in 0x3130..0x318F, in 0xA960..0xA97F, in 0xAC00..0xD7AF, in 0xD7B0..0xD7FF -> Script.HANGUL
    in 0x2E80..0x2FDF, in 0x3005..0x3007, in 0x3021..0x3029, in 0x3038..0x303B, in 0x3400..0x4DBF,
    in 0x4E00..0x9FFF, in 0xF900..0xFAFF, in 0x20000..0x3134F -> Script.HAN
    in 0x3041..0x309F, in 0x1B001..0x1B11F -> Script.HIRAGANA
    in 0x30A1..0x30FF, in 0x31F0..0x31FF, in 0xFF66..0xFF9D -> Script.KATAKANA
    in 0x0300..0x036F, in 0x1AB0..0x1AFF, in 0x1DC0..0x1DFF, in 0x20D0..0x20FF, in 0xFE00..0xFE0F,
    in 0xFE20..0xFE2F -> Script.INHERITED
    in 0x0000..0x0040, in 0x005B..0x0060, in 0x007B..0x00BF, 0x00D7, 0x00F7, in 0x2000..0x206F,
    in 0x20A0..0x20CF, in 0x2100..0x2BFF, in 0x3000..0x3004, in 0x3008..0x3020, in 0x30FB..0x30FC,
    in 0xFE30..0xFE4F, in 0xFF01..0xFF20, in 0xFF3B..0xFF40, in 0xFF5B..0xFF65, in 0x1F000..0x1FAFF -> Script.COMMON
    else -> Script.OTHER
}

/** Digits, punctuation and combining marks inside the Hebrew and Arabic blocks: not strong, as on the JVM. */
private fun isWeakInRtlBlock(cp: Int): Boolean =
    cp in 0x0591..0x05C7 || cp == 0x05F3 || cp == 0x05F4 ||
        cp in 0x0600..0x060F || cp in 0x0610..0x061A || cp == 0x061B || cp == 0x061F ||
        cp in 0x064B..0x065F || cp in 0x0660..0x066D || cp == 0x0670 || cp in 0x06D6..0x06ED ||
        cp in 0x06F0..0x06F9 || cp in 0x08D3..0x08FF

actual fun strongDirection(codePoint: Int): StrongDirection = when {
    isWeakInRtlBlock(codePoint) -> StrongDirection.NONE
    codePoint in 0x0590..0x08FF || codePoint in 0xFB1D..0xFDFF || codePoint in 0xFE70..0xFEFF ||
        codePoint in 0x10800..0x10FFF || codePoint in 0x1E800..0x1EFFF -> StrongDirection.RTL
    codePoint < 0x10000 && codePoint.toChar().isLetter() -> StrongDirection.LTR
    codePoint >= 0x10000 && scriptOf(codePoint) != Script.OTHER -> StrongDirection.LTR
    else -> StrongDirection.NONE
}

@Suppress("CAST_NEVER_SUCCEEDS")
@OptIn(ExperimentalForeignApi::class)
private fun boundaries(text: String, options: ULong): IntArray {
    val out = mutableSetOf(0, text.length)
    (text as NSString).enumerateSubstringsInRange(NSMakeRange(0u, text.length.toULong()), options) { _, range, _, _ ->
        range.useContents { out += location.toInt(); out += (location + length).toInt() }
    }
    return out.sorted().toIntArray()
}

// ponytail: NSString word enumeration skips the spaces and punctuation BreakIterator also bounds;
// callers trim each piece, so the words come out the same.
actual fun wordBoundaries(text: String): IntArray = boundaries(text, NSStringEnumerationByWords)

actual fun graphemeBoundaries(text: String): IntArray = boundaries(text, NSStringEnumerationByComposedCharacterSequences)

// ponytail: strong directions plus rules N1/N2 for neutrals (default-LTR paragraph), not the full
// Unicode bidi algorithm; right for runs of Hebrew/Arabic words among Latin ones, which is what lyrics hold.
actual fun bidiLevels(text: String): ByteArray? {
    val dirs = ArrayList<StrongDirection>(text.length)
    var i = 0
    while (i < text.length) {
        val cp = codePointAt(text, i)
        repeat(charCount(cp)) { dirs += strongDirection(cp) }
        i += charCount(cp)
    }
    if (StrongDirection.RTL !in dirs) return null
    val paragraph = if (dirs.firstOrNull { it != StrongDirection.NONE } == StrongDirection.RTL) 1 else 0
    fun levelOf(d: StrongDirection) = if (d == StrongDirection.RTL) 1 else if (paragraph == 1) 2 else 0
    // Neutrals between two strong characters of one direction take that direction (rule N1);
    // otherwise the paragraph's (N2). So "(" or a digit opening a Hebrew word stays in its run.
    val nextStrong = arrayOfNulls<StrongDirection>(text.length)
    var upcoming: StrongDirection? = null
    for (i in text.length - 1 downTo 0) {
        if (dirs[i] != StrongDirection.NONE) upcoming = dirs[i]
        nextStrong[i] = upcoming
    }
    var previous: StrongDirection? = null
    return ByteArray(text.length) { i ->
        val d = dirs[i]
        if (d != StrongDirection.NONE) {
            previous = d
            levelOf(d).toByte()
        } else {
            val before = previous ?: if (paragraph == 1) StrongDirection.RTL else StrongDirection.LTR
            val after = nextStrong[i] ?: if (paragraph == 1) StrongDirection.RTL else StrongDirection.LTR
            (if (before == after) levelOf(before) else paragraph).toByte()
        }
    }
}

private val OFFSET_FORMAT = NSNumberFormatter().apply {
    numberStyle = NSNumberFormatterDecimalStyle
    minimumFractionDigits = 1u
    maximumFractionDigits = 1u
    positivePrefix = "+"
}

actual fun formatOffsetSeconds(seconds: Float): String =
    "${OFFSET_FORMAT.stringFromNumber(NSNumber(float = seconds)) ?: seconds.toString()} s"
