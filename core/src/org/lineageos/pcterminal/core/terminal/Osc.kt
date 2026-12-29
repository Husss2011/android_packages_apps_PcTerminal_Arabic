package org.lineageos.pcterminal.core.terminal

import java.io.ByteArrayOutputStream
import java.util.Base64

/** The payloads of the operating system commands [Terminal] takes besides the title (OSC 7, 8 and 52). */
object Osc {
    private const val FILE_SCHEME = "file://"

    /** Schemes a hyperlink may open on Android; a file: link names a file inside the container. */
    private val OPENABLE_SCHEMES = setOf("http", "https", "mailto")

    /** The path of "file://host/path" with its %XX escapes decoded; null when it is not such a URL. */
    fun parseFileUrl(url: String): String? {
        if (!url.startsWith(FILE_SCHEME)) return null
        val rest = url.substring(FILE_SCHEME.length)
        val slash = rest.indexOf('/')
        if (slash < 0) return null
        return decodePercent(rest.substring(slash))?.takeIf { it.startsWith("/") && '\u0000' !in it }
    }

    /** Whether Android should open a hyperlink's address (the person Ctrl+clicked it). */
    fun isOpenable(address: String): Boolean = address.substringBefore(':', "").lowercase() in OPENABLE_SCHEMES

    fun encodeBase64(text: String): String = Base64.getEncoder().encodeToString(text.toByteArray(Charsets.UTF_8))

    /** The UTF-8 text of base64 data (padding optional); null when it is not base64. */
    fun decodeBase64(data: String): String? =
        runCatching { String(Base64.getDecoder().decode(data.trim()), Charsets.UTF_8) }.getOrNull()

    private fun decodePercent(text: String): String? {
        val bytes = ByteArrayOutputStream()
        var i = 0
        while (i < text.length) {
            if (text[i] != '%') {
                val codePoint = text.codePointAt(i)
                bytes.write(String(Character.toChars(codePoint)).toByteArray(Charsets.UTF_8))
                i += Character.charCount(codePoint)
                continue
            }
            val hex = text.substring(i + 1, (i + 3).coerceAtMost(text.length))
            if (hex.length != 2 || !hex.all { it in HEX_DIGITS }) return null
            bytes.write(hex.toInt(16))
            i += 3
        }
        return String(bytes.toByteArray(), Charsets.UTF_8)
    }

    private val HEX_DIGITS = ('0'..'9') + ('a'..'f') + ('A'..'F')
}
