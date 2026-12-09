package com.byayzen

import android.util.Base64
import android.util.Log
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.utils.ExtractorApi
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.newExtractorLink
import java.net.URI

class VidMody : ExtractorApi() {
    override val name = "VidMody"
    override val mainUrl = "https://player.vidmody.com"
    override val requiresReferer = true

    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        invoke(url, referer, subtitleCallback, callback)
    }

    suspend fun invoke(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        val userAgent =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

        try {
            val isVixolity = url.contains("vixolity.com", ignoreCase = true)
            val sourceLabel = if (isVixolity) "Vixolity" else "Vidmody"
            val namePrefix = if (isVixolity) "Vixolity " else "VidMody "

            val parsedUri = runCatching { URI(url) }.getOrNull()
            val playerOrigin = if (parsedUri?.scheme != null && parsedUri.host != null) {
                "${parsedUri.scheme}://${parsedUri.host}"
            } else if (isVixolity) {
                "https://pl.vixolity.com"
            } else {
                "https://player.vidmody.com"
            }
            val playerReferer = "$playerOrigin/"

            val m3u8Url: String? = if (url.contains("/vs/", ignoreCase = true)) {
                url
            } else {
                val headers = mapOf(
                    "User-Agent" to userAgent,
                    "Referer" to (referer ?: "")
                )
                val html = app.get(url, headers = headers).text

                var resolved: String? = null
                val match = Regex("""\('([0-9a-fA-F]+)',\s*(\d+)\)""").find(html)
                if (match != null) {
                    val hexStr = match.groupValues[1]
                    val key = match.groupValues[2].toInt()
                    val decrypted = decrypt(hexStr, key)

                    val kaynakMatch = Regex(""""kaynak"\s*:\s*"([^"]+)"""").find(decrypted)
                    if (kaynakMatch != null) {
                        resolved = kaynakMatch.groupValues[1].replace("\\/", "/")
                    }

                    if (resolved == null) {
                        val vsMatch = Regex("""(https?:\\?/\\?/ha\.vixolity\.com\\?/vs\\?/[^"'\s\\]+)""")
                            .find(decrypted)
                        if (vsMatch != null) {
                            resolved = vsMatch.groupValues[1].replace("\\/", "/")
                        }
                    }

                    if (resolved == null) {
                        val fileMatch = Regex("""file:\s*['"](.*?)['"]""").find(decrypted)
                        if (fileMatch != null) {
                            resolved = decodeHexUrl(fileMatch.groupValues[1])
                        }
                    }
                }

                if (resolved == null) {
                    val directMatch = Regex("""(https?:\\?/\\?/ha\.vixolity\.com\\?/vs\\?/[^"'\s\\]+)""")
                        .find(html)
                    if (directMatch != null) {
                        resolved = directMatch.groupValues[1].replace("\\/", "/")
                    }
                }

                resolved
            }

            if (m3u8Url.isNullOrBlank()) return

            val m3u8Headers = mapOf(
                "User-Agent" to userAgent,
                "Origin" to playerOrigin,
                "Referer" to playerReferer
            )
            val m3u8Content = app.get(m3u8Url, headers = m3u8Headers).text

            val audioTracks = linkedMapOf<String, String>()
            val audioRegex =
                Regex("""#EXT-X-MEDIA:TYPE=AUDIO.*?NAME="([^"]+)".*?URI=".*?index-(a\d+)\.gif"""")
            for (audioMatch in audioRegex.findAll(m3u8Content)) {
                audioTracks[audioMatch.groupValues[1]] = audioMatch.groupValues[2]
            }

            val lines = m3u8Content.lines()
            val seenLinks = linkedSetOf<String>()

            for ((index, line) in lines.withIndex()) {
                if (!line.contains("#EXT-X-STREAM-INF")) continue
                val nextLine = lines.getOrNull(index + 1)?.trim()
                if (nextLine.isNullOrEmpty()) continue

                val resMatch = Regex("""RESOLUTION=(\d+x\d+)""").find(line)
                val height = resMatch?.groupValues?.getOrNull(1)?.split("x")?.lastOrNull()?.toIntOrNull()
                val (qualityInt, qualityLabel) = when {
                    height == null -> Qualities.Unknown.value to "Unknown"
                    height >= 1000 -> Qualities.P1080.value to "1080p"
                    height >= 700 -> Qualities.P720.value to "720p"
                    height >= 480 -> Qualities.P480.value to "480p"
                    else -> Qualities.P360.value to "360p"
                }

                if (audioTracks.isNotEmpty() && Regex("""-a\d+\.gif""").containsMatchIn(nextLine)) {
                    for ((langName, audioCode) in audioTracks) {
                        val finalUrl = nextLine.replace(Regex("""-a\d+\.gif"""), "-$audioCode.gif")
                        if (seenLinks.add("$finalUrl$qualityLabel$langName")) {
                            callback.invoke(
                                newExtractorLink(
                                    source = sourceLabel,
                                    name = "$namePrefix$langName",
                                    url = finalUrl,
                                    type = ExtractorLinkType.M3U8
                                ) {
                                    this.referer = playerReferer
                                    this.quality = qualityInt
                                }
                            )
                        }
                    }
                } else {
                    if (seenLinks.add("$nextLine$qualityLabel")) {
                        callback.invoke(
                            newExtractorLink(
                                source = sourceLabel,
                                name = sourceLabel,
                                url = nextLine,
                                type = ExtractorLinkType.M3U8
                            ) {
                                this.referer = playerReferer
                                this.quality = qualityInt
                            }
                        )
                    }
                }
            }

            if (seenLinks.isEmpty()) {
                callback.invoke(
                    newExtractorLink(
                        source = sourceLabel,
                        name = sourceLabel,
                        url = m3u8Url,
                        type = ExtractorLinkType.M3U8
                    ) {
                        this.referer = playerReferer
                        this.quality = Qualities.Unknown.value
                    }
                )
            }
        } catch (e: Exception) {
            Log.d("VidMody", "Error: ${e.message}")
        }
    }

    private fun decrypt(hex: String, key: Int): String {
        return try {
            val sb = StringBuilder()
            for (i in 0 until hex.length step 2) {
                val str = hex.substring(i, i + 2)
                sb.append(str.toInt(16).toChar())
            }
            val reversed = sb.reverse().toString()
            val decodedBytes = Base64.decode(reversed, Base64.DEFAULT)
            val intermediate = String(decodedBytes, Charsets.ISO_8859_1)
            val shifted = buildString {
                for (ch in intermediate) {
                    append((ch.code - key).toChar())
                }
            }
            if (shifted.contains("file:")) {
                shifted
            } else {
                try {
                    val innerBytes = Base64.decode(shifted, Base64.DEFAULT)
                    val innerText = String(innerBytes, Charsets.UTF_8)
                    if (innerText.contains("kaynak") || innerText.contains("http") || innerText.contains("function")) {
                        innerText
                    } else {
                        shifted
                    }
                } catch (_: Exception) {
                    shifted
                }
            }
        } catch (_: Exception) {
            ""
        }
    }

    private fun decodeHexUrl(input: String): String? {
        return try {
            val cleanHex = input.replace(Regex("[^0-9a-fA-F]"), "")
            val sb = StringBuilder()
            for (i in 0 until cleanHex.length step 2) {
                val str = cleanHex.substring(i, i + 2)
                sb.append(str.toInt(16).toChar())
            }
            val url = sb.toString()
            if (url.startsWith("http")) url else null
        } catch (_: Exception) {
            null
        }
    }
}
