package com.bluise.iptv.core

import java.net.URLDecoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Resolves M3U catchup templates (`default`, `append`, `shift`, `flussonic`, `xc`)
 * into playable catchup URLs and per-catchup Channel header overrides.
 */
object CatchupUrlBuilder {

    data class CatchupPlayRequest(
        val playbackChannel: Channel,
        val liveChannel: Channel,
        val program: EpgProgram,
        val isStartOver: Boolean
    )

    fun buildCatchupRequest(
        baseChannel: Channel,
        program: EpgProgram,
        isStartOver: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ): CatchupPlayRequest? {
        if (!baseChannel.hasCatchupSupport()) return null

        val safeStartMs = program.startMs
        if (safeStartMs <= 0L) return null

        val safeEndMs = resolveEndMs(program, isStartOver, nowMs)
        val rawSource = baseChannel.catchupSource?.trim().orEmpty()
        val mode = baseChannel.catchupType?.trim()?.lowercase(Locale.ROOT).orEmpty()

        val pipeIdx = rawSource.indexOf('|')
        val templatePart = if (pipeIdx != -1) rawSource.substring(0, pipeIdx).trim() else rawSource
        val pipeHeaderPart = if (pipeIdx != -1) rawSource.substring(pipeIdx + 1).trim() else ""

        val resolvedUrl = resolveUrl(
            baseUrl = baseChannel.url,
            mode = mode,
            templatePart = templatePart,
            startMs = safeStartMs,
            endMs = safeEndMs,
            nowMs = nowMs
        ) ?: return null

        val overrideHeaders = parsePipeHeaders(pipeHeaderPart)
        var effectiveUa = baseChannel.userAgent
        var effectiveCookie = baseChannel.cookie
        var effectiveReferer = baseChannel.referer
        val effectiveCustom = baseChannel.customHeaders?.let { HashMap(it) } ?: HashMap()

        if (overrideHeaders.isNotEmpty()) {
            overrideHeaders["User-Agent"]?.let { effectiveUa = it }
            overrideHeaders["Cookie"]?.let { effectiveCookie = it }
            overrideHeaders["Referer"]?.let { effectiveReferer = it }
            overrideHeaders.forEach { (k, v) ->
                if (k != "User-Agent" && k != "Cookie" && k != "Referer") {
                    effectiveCustom[k] = v
                }
            }
        } else if (resolvedUrl.contains("__hdnea__=", ignoreCase = true)) {
            // Query-signed catchup URL should not carry a mismatched live cookie
            effectiveCookie = null
        }

        val clonedChannel = baseChannel.copy(
            url = resolvedUrl,
            userAgent = effectiveUa,
            cookie = effectiveCookie,
            referer = effectiveReferer,
            customHeaders = if (effectiveCustom.isEmpty()) null else effectiveCustom
        )

        return CatchupPlayRequest(
            playbackChannel = clonedChannel,
            liveChannel = baseChannel,
            program = program,
            isStartOver = isStartOver
        )
    }

    private fun resolveEndMs(program: EpgProgram, isStartOver: Boolean, nowMs: Long): Long {
        if (isStartOver) {
            val clampedNow = (nowMs - 30_000L).coerceAtLeast(program.startMs + 10_000L)
            return if (program.endMs > program.startMs) {
                minOf(program.endMs, clampedNow)
            } else {
                clampedNow
            }
        }
        return if (program.endMs > program.startMs) {
            program.endMs
        } else {
            (program.startMs + 3_600_000L).coerceAtMost(nowMs)
        }
    }

    private fun resolveUrl(
        baseUrl: String,
        mode: String,
        templatePart: String,
        startMs: Long,
        endMs: Long,
        nowMs: Long
    ): String? {
        return when (mode) {
            "append" -> {
                if (templatePart.isBlank()) return null
                val expanded = expandTemplate(templatePart, startMs, endMs, nowMs)
                appendQueryOrSegment(baseUrl, expanded)
            }
            "shift" -> {
                if (templatePart.isNotBlank()) {
                    expandTemplate(templatePart, startMs, endMs, nowMs)
                } else {
                    val expanded = expandTemplate("utc={utc}&lutc={lutc}", startMs, endMs, nowMs)
                    appendQueryOrSegment(baseUrl, expanded)
                }
            }
            else -> {
                if (templatePart.isBlank()) return null
                expandTemplate(templatePart, startMs, endMs, nowMs)
            }
        }
    }

    private fun appendQueryOrSegment(baseUrl: String, suffix: String): String {
        val cleanBase = baseUrl.trim()
        val cleanSuffix = suffix.trim()
        if (cleanSuffix.startsWith("?") || cleanSuffix.startsWith("&")) {
            val stripped = cleanSuffix.substring(1)
            val joiner = if (cleanBase.contains("?")) "&" else "?"
            return "$cleanBase$joiner$stripped"
        }
        val joiner = if (cleanBase.contains("?")) "&" else "?"
        return "$cleanBase$joiner$cleanSuffix"
    }

    internal fun expandTemplate(
        template: String,
        startMs: Long,
        endMs: Long,
        nowMs: Long = System.currentTimeMillis()
    ): String {
        val out = StringBuilder(template.length + 32)
        var i = 0
        while (i < template.length) {
            val ch = template[i]
            val isDollar = ch == '$' && i + 1 < template.length && template[i + 1] == '{'
            if (isDollar || ch == '{') {
                val openIdx = if (isDollar) i + 1 else i
                val closeIdx = template.indexOf('}', openIdx + 1)
                if (closeIdx != -1) {
                    val token = template.substring(openIdx + 1, closeIdx).trim()
                    val replacement = evaluateToken(token, isDollar, startMs, endMs, nowMs)
                    if (replacement != null) {
                        out.append(replacement)
                        i = closeIdx + 1
                        continue
                    }
                }
            }
            out.append(ch)
            i++
        }
        return out.toString()
    }

    private fun evaluateToken(
        token: String,
        isDollarToken: Boolean,
        startMs: Long,
        endMs: Long,
        nowMs: Long
    ): String? {
        val startSec = startMs / 1000L
        val endSec = endMs / 1000L
        val durationSec = ((endMs - startMs) / 1000L).coerceAtLeast(1L)

        val colonIdx = token.indexOf(':')
        if (colonIdx != -1) {
            val key = token.substring(0, colonIdx).lowercase(Locale.ROOT)
            val fmt = token.substring(colonIdx + 1)
            return when (key) {
                "utc", "start" -> formatEpoch(startMs, fmt, utc = true)
                "utcend", "end" -> formatEpoch(endMs, fmt, utc = true)
                "lutc" -> formatEpoch(startMs, fmt, utc = false)
                "lutcend" -> formatEpoch(endMs, fmt, utc = false)
                "duration" -> if (fmt.equals("min", ignoreCase = true)) {
                    (durationSec / 60L).coerceAtLeast(1L).toString()
                } else {
                    durationSec.toString()
                }
                else -> null
            }
        }

        return when (token.lowercase(Locale.ROOT)) {
            "utc", "start" -> startSec.toString()
            "utcend", "end" -> endSec.toString()
            "lutc" -> (nowMs / 1000L).toString()
            "duration" -> durationSec.toString()
            "offset" -> ((nowMs - startMs) / 1000L).coerceAtLeast(0L).toString()
            "timestamp" -> if (isDollarToken) (nowMs / 1000L).toString() else null
            else -> null
        }
    }

    internal fun formatEpoch(epochMs: Long, rawFormat: String, utc: Boolean): String {
        val javaPattern = translateDatePattern(rawFormat)
        val sdf = SimpleDateFormat(javaPattern, Locale.US)
        sdf.timeZone = if (utc) TimeZone.getTimeZone("UTC") else TimeZone.getDefault()
        return sdf.format(Date(epochMs))
    }

    /**
     * Translates Kodi/strftime pattern tokens (`YmdTHMS`, `Y-m-d`) into SimpleDateFormat patterns
     * while preserving already-Java format strings (`yyyyMMdd'T'HHmmss`).
     */
    internal fun translateDatePattern(raw: String): String {
        if (raw.contains("yyyy", ignoreCase = false) ||
            raw.contains("dd", ignoreCase = false) ||
            raw.contains("mm", ignoreCase = false) ||
            raw.contains("ss", ignoreCase = false)
        ) {
            return raw
        }

        val out = StringBuilder(raw.length * 2)
        var i = 0
        while (i < raw.length) {
            val ch = raw[i]
            if (ch == '\'') {
                val closeIdx = raw.indexOf('\'', i + 1)
                if (closeIdx != -1) {
                    out.append(raw, i, closeIdx + 1)
                    i = closeIdx + 1
                    continue
                }
            }
            when (ch) {
                'Y' -> out.append("yyyy")
                'y' -> out.append("yy")
                'm' -> out.append("MM")
                'd' -> out.append("dd")
                'H' -> out.append("HH")
                'M' -> out.append("mm")
                'S' -> out.append("ss")
                in 'A'..'Z', in 'a'..'z' -> out.append('\'').append(ch).append('\'')
                else -> out.append(ch)
            }
            i++
        }
        return out.toString()
    }

    internal fun parsePipeHeaders(paramStr: String): Map<String, String> {
        if (paramStr.isBlank()) return emptyMap()
        val result = LinkedHashMap<String, String>()
        paramStr.split("&").forEach { part ->
            val eqIdx = part.indexOf('=')
            if (eqIdx <= 0) return@forEach
            val rawKey = part.substring(0, eqIdx).trim()
            val rawValue = part.substring(eqIdx + 1).trim()
            if (rawKey.isEmpty() || rawValue.isEmpty()) return@forEach

            val decoded = decodePercentOnly(rawValue)
            val canonical = when (rawKey.lowercase(Locale.ROOT)) {
                "user-agent", "useragent" -> "User-Agent"
                "cookie" -> "Cookie"
                "referer", "referrer" -> "Referer"
                "origin" -> "Origin"
                "authorization" -> "Authorization"
                else -> rawKey
            }
            result[canonical] = decoded
        }
        return result
    }

    private fun decodePercentOnly(value: String): String {
        if (!value.contains('%')) return value
        return runCatching {
            // Preserve literal '+' characters if not URL-encoded
            URLDecoder.decode(value.replace("+", "%2B"), "UTF-8")
        }.getOrDefault(value)
    }
}
