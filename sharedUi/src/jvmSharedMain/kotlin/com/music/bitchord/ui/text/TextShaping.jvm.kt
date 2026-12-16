package com.music.bitchord.ui.text

import java.text.Bidi
import java.text.BreakIterator
import java.util.Locale

actual fun scriptOf(codePoint: Int): Script = when (Character.UnicodeScript.of(codePoint)) {
    Character.UnicodeScript.LATIN -> Script.LATIN
    Character.UnicodeScript.GREEK -> Script.GREEK
    Character.UnicodeScript.CYRILLIC -> Script.CYRILLIC
    Character.UnicodeScript.ARMENIAN -> Script.ARMENIAN
    Character.UnicodeScript.GEORGIAN -> Script.GEORGIAN
    Character.UnicodeScript.HANGUL -> Script.HANGUL
    Character.UnicodeScript.HAN -> Script.HAN
    Character.UnicodeScript.HIRAGANA -> Script.HIRAGANA
    Character.UnicodeScript.KATAKANA -> Script.KATAKANA
    Character.UnicodeScript.COMMON -> Script.COMMON
    Character.UnicodeScript.INHERITED -> Script.INHERITED
    else -> Script.OTHER
}

actual fun strongDirection(codePoint: Int): StrongDirection = when (Character.getDirectionality(codePoint)) {
    Character.DIRECTIONALITY_LEFT_TO_RIGHT -> StrongDirection.LTR
    Character.DIRECTIONALITY_RIGHT_TO_LEFT, Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC -> StrongDirection.RTL
    else -> StrongDirection.NONE
}

private fun boundaries(text: String, breaker: BreakIterator): IntArray {
    breaker.setText(text)
    val out = ArrayList<Int>()
    var at = breaker.first()
    while (at != BreakIterator.DONE) {
        out += at
        at = breaker.next()
    }
    return out.toIntArray()
}

actual fun wordBoundaries(text: String): IntArray = boundaries(text, BreakIterator.getWordInstance())

actual fun graphemeBoundaries(text: String): IntArray = boundaries(text, BreakIterator.getCharacterInstance())

actual fun bidiLevels(text: String): ByteArray? {
    if (!Bidi.requiresBidi(text.toCharArray(), 0, text.length)) return null
    val bidi = Bidi(text, Bidi.DIRECTION_DEFAULT_LEFT_TO_RIGHT)
    return ByteArray(text.length) { bidi.getLevelAt(it).toByte() }
}

actual fun formatOffsetSeconds(seconds: Float): String = String.format(Locale.getDefault(), "%+.1f s", seconds)
