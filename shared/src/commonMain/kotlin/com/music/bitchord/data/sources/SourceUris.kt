package com.music.bitchord.data.sources

/*
 * The `bitchord://source?…` URIs a source-backed track plays under, read and
 * written as Android's Uri did: Uri.encode on the way in (UTF-8, everything
 * but letters, digits and _-!.~'()* percent-encoded), getQueryParameter on
 * the way out (the first match, '+' read as a space).
 */

private const val HEX = "0123456789ABCDEF"

/** `android.net.Uri.encode(text)`. */
fun uriEncode(text: String): String = buildString {
    for (byte in text.encodeToByteArray()) {
        val c = byte.toInt() and 0xff
        val ch = c.toChar()
        if (ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' || ch in "_-!.~'()*") {
            append(ch)
        } else {
            append('%').append(HEX[c shr 4]).append(HEX[c and 0xf])
        }
    }
}

/** `Uri.parse(uri).getQueryParameter(key)`. */
fun uriQueryParameter(uri: String, key: String): String? {
    val query = uri.substringBefore('#').substringAfter('?', "").takeIf { it.isNotEmpty() } ?: return null
    val encodedKey = uriEncode(key) // Android matches the encoded key against the raw query
    for (pair in query.split('&')) {
        val name = pair.substringBefore('=')
        if (name == encodedKey) return uriDecode(pair.substringAfter('=', ""))
    }
    return null
}

/** `Uri.parse(uri).authority`, still encoded. */
fun uriAuthority(uri: String): String? {
    val rest = uri.substringAfter("://", "").takeIf { uri.contains("://") } ?: return null
    return rest.takeWhile { it != '/' && it != '?' && it != '#' }.takeIf { it.isNotEmpty() }
}

/**
 * Percent-decoding with '+' as a space. A malformed escape is kept as written; Android's decoder
 * treats one differently, but these URIs are always built by [uriEncode], which writes none.
 */
private fun uriDecode(text: String): String {
    val out = ArrayList<Byte>(text.length)
    var i = 0
    while (i < text.length) {
        val ch = text[i]
        val hi = if (ch == '%' && i + 2 < text.length) HEX.indexOf(text[i + 1].uppercaseChar()) else -1
        val lo = if (hi >= 0) HEX.indexOf(text[i + 2].uppercaseChar()) else -1
        when {
            ch == '+' -> { out += ' '.code.toByte(); i++ }
            lo >= 0 -> { out += ((hi shl 4) + lo).toByte(); i += 3 }
            else -> {
                // A plain run, up to the next escape or plus, as UTF-8 (surrogate pairs kept together).
                var end = i + 1
                while (end < text.length && text[end] != '%' && text[end] != '+') end++
                text.substring(i, end).encodeToByteArray().forEach { out += it }
                i = end
            }
        }
    }
    return out.toByteArray().decodeToString()
}
