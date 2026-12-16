package com.music.bitchord.data.innertube.potoken

import okio.ByteString.Companion.decodeBase64
import okio.ByteString.Companion.toByteString
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertNull

/** decodeBase64Lenient must answer exactly as okio's decodeBase64, which it replaced. */
class Base64LenientTest {
    private fun okio(text: String): ByteArray? = text.decodeBase64()?.toByteArray()

    @Test
    fun matchesOkioOnRandomInput() {
        val random = Random(7)
        repeat(300) {
            val bytes = random.nextBytes(random.nextInt(0, 64))
            val encoded = bytes.toByteString().base64()
            for (text in listOf(encoded, encoded.trimEnd('='), encoded.replace('+', '-').replace('/', '_'), " $encoded\n")) {
                assertContentEquals(okio(text), decodeBase64Lenient(text), text)
            }
        }
    }

    @Test
    fun ignoresNonZeroPadBitsLikeOkio() {
        for (text in listOf("QR==", "QUJ=", "QR", "QUJ", "a+b/")) {
            assertContentEquals(okio(text), decodeBase64Lenient(text), text)
        }
    }

    @Test
    fun rejectsWhatOkioRejects() {
        for (text in listOf("Q", "QU=J", "QU*J", "====Q")) {
            assertNull(okio(text), text)
            assertNull(decodeBase64Lenient(text), text)
        }
    }
}
