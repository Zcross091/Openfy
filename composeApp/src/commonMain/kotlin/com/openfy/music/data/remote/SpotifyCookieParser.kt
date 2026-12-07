package com.openfy.music.data.remote

/**
 * Port of ShadeTube's parseSpDc().
 * Extracts and validates the sp_dc cookie value from a Cookie header or JS document.cookie string.
 *
 * Valid sp_dc: length >= 40, printable ASCII only (0x20-0x7E), no quotes/comma/semicolon/backslash.
 */
object SpotifyCookieParser {

    fun parseSpDc(cookieHeader: String?): String? {
        if (cookieHeader.isNullOrBlank()) return null
        return parseSpDcFromRaw(cookieHeader)
    }

    fun parseSpDcFromSources(cookieManagerHeader: String?, jsDocumentCookie: String?): String? {
        val fromHeader = parseSpDc(cookieManagerHeader)
        if (fromHeader != null && isValidSpDc(fromHeader)) return fromHeader
        val fromJs = parseSpDc(jsDocumentCookie)
        if (fromJs != null && isValidSpDc(fromJs)) return fromJs
        return null
    }

    private fun parseSpDcFromRaw(raw: String): String? {
        val lower = raw.lowercase()
        var idx = lower.indexOf("sp_dc")
        if (idx < 0) return null

        // Move past "sp_dc"
        var cursor = idx + "sp_dc".length

        // Skip optional separator: '=', whitespace, tab
        while (cursor < raw.length && raw[cursor].isWhitespace()) cursor++
        if (cursor < raw.length && raw[cursor] == '=') cursor++
        while (cursor < raw.length && raw[cursor].isWhitespace()) cursor++

        // Extract value until terminator: space, quote, semicolon, comma
        val sb = StringBuilder()
        while (cursor < raw.length) {
            val c = raw[cursor]
            if (c == ' ' || c == '"' || c == '\'' || c == ';' || c == ',' || c == '\\') break
            sb.append(c)
            cursor++
        }
        return sb.toString().trim().takeIf { it.isNotEmpty() }
    }

    private fun isValidSpDc(value: String): Boolean {
        if (value.length < 40) return false
        // Printable ASCII range: 0x20 (space) to 0x7E (~)
        return value.all { it.code in 0x20..0x7E } &&
               value.none { it == '"' || it == ',' || it == ';' || it == '\\' }
    }
}
