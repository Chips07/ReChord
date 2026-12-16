package com.music.bitchord.data.lyrics

import java.util.Locale

/** The phone's and the desktop's call, with a Locale. */
fun translationLanguageName(code: String, inLocale: Locale): String =
    translationLanguageName(code, inLocale.toLanguageTag())
