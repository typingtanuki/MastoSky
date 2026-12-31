package com.mastosky.app

private const val BASE64_URL_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

internal fun ByteArray.toBase64UrlNoPadding(): String = buildString((size * 4 + 2) / 3) {
    var index = 0
    while (index + 2 < size) {
        val first = this@toBase64UrlNoPadding[index++].toInt() and 0xff
        val second = this@toBase64UrlNoPadding[index++].toInt() and 0xff
        val third = this@toBase64UrlNoPadding[index++].toInt() and 0xff
        append(BASE64_URL_ALPHABET[first ushr 2])
        append(BASE64_URL_ALPHABET[((first and 0x03) shl 4) or (second ushr 4)])
        append(BASE64_URL_ALPHABET[((second and 0x0f) shl 2) or (third ushr 6)])
        append(BASE64_URL_ALPHABET[third and 0x3f])
    }
    when (size - index) {
        1 -> {
            val first = this@toBase64UrlNoPadding[index].toInt() and 0xff
            append(BASE64_URL_ALPHABET[first ushr 2])
            append(BASE64_URL_ALPHABET[(first and 0x03) shl 4])
        }
        2 -> {
            val first = this@toBase64UrlNoPadding[index++].toInt() and 0xff
            val second = this@toBase64UrlNoPadding[index].toInt() and 0xff
            append(BASE64_URL_ALPHABET[first ushr 2])
            append(BASE64_URL_ALPHABET[((first and 0x03) shl 4) or (second ushr 4)])
            append(BASE64_URL_ALPHABET[(second and 0x0f) shl 2])
        }
    }
}
