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
        val userAgent =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
        val isVixolity = url.contains("vixolity.com", ignoreCase = true)
        val labelSource = if (isVixolity) "Vixolity" else "Vidmody"
        val labelPrefix = if (isVixolity) "Vixolity " else "VidMody "

        val uri = runCatching { URI(url) }.getOrNull()
        val playerOrigin = if (uri?.scheme != null && uri.host != null) {
            "${uri.scheme}://${uri.host}"
        } else {
            if (isVixolity) "https://pl.vixolity.com" else mainUrl
        }
        val playerReferer = "$playerOrigin/"

        try {
            var m3u8Url: String? = null
            if (url.contains("/vs/", ignoreCase = true)) {
                m3u8Url = url
            } else {
                val refCandidates = listOfNotNull(
                    referer?.takeIf { it.isNotBlank() },
                    "https://hdfilmdelisi1.com/",
                    null
                ).distinct()

                var doc = ""
                for (ref in refCandidates) {
                    val hdrs = if (ref != null) {
                        mapOf("User-Agent" to userAgent, "Referer" to ref)
                    } else {
                        mapOf("User-Agent" to userAgent)
                    }
                    val respText = runCatching { app.get(url, headers = hdrs).text }.getOrNull() ?: ""
                    if (respText.isNotBlank()) {
                        doc = respText
                        if (Regex("""\('([0-9a-fA-F]+)',\s*(\d+)\)""").containsMatchIn(doc) ||
                            doc.contains("ha.vixolity.com/vs/", ignoreCase = true) ||
                            doc.contains("file:", ignoreCase = true)
                        ) {
                            break
                        }
                    }
                }

                val hexMatch = Regex("""\('([0-9a-fA-F]+)',\s*(\d+)\)""").find(doc)
                if (hexMatch != null) {
                    val hexStr = hexMatch.groupValues[1]
                    val shift = hexMatch.groupValues[2].toInt()
                    val decrypted = decrypt(hexStr, shift)

                    m3u8Url = Regex(""""kaynak"\s*:\s*"([^"]+)"""").find(decrypted)?.groupValues?.get(1)?.replace("\\/", "/")
                        ?: Regex("""(https?:\\?/\\?/ha\.vixolity\.com\\?/vs\\?/[^"'\s\\]+)""").find(decrypted)?.groupValues?.get(1)?.replace("\\/", "/")
                        ?: Regex("""file:\s*['"](.*?)['"]""").find(decrypted)?.groupValues?.get(1)?.let { decodeHexUrl(it) }
                }

                if (m3u8Url == null) {
                    m3u8Url = Regex("""(https?:\\?/\\?/ha\.vixolity\.com\\?/vs\\?/[^"'\s\\]+)""").find(doc)?.groupValues?.get(1)?.replace("\\/", "/")
                }
            }

            if (m3u8Url.isNullOrBlank()) return

            val linkHeaders = mapOf(
                "User-Agent" to userAgent,
                "Origin" to playerOrigin,
                "Referer" to playerReferer
            )

            // Emit primary ha.vixolity.com/vs/... master M3U8 directly
            callback.invoke(
                newExtractorLink(
                    source = labelSource,
                    name = labelSource,
                    url = m3u8Url,
                    type = ExtractorLinkType.M3U8
                ) {
                    this.referer = playerReferer
                    this.headers = linkHeaders
                }
            )

            // Best-effort parse for individual audio/quality variants
            runCatching {
                val masterResponse = app.get(m3u8Url, headers = linkHeaders).text
                val audioTracks = mutableMapOf<String, String>()
                val audioRegex = Regex("""#EXT-X-MEDIA:TYPE=AUDIO.*?NAME="([^"]+)".*?URI=".*?index-(a\d+)\.gif"""")
                audioRegex.findAll(masterResponse).forEach { m ->
                    audioTracks[m.groupValues[1]] = m.groupValues[2]
                }

                val lines = masterResponse.lines()
                val emittedUrls = HashSet<String>()
                for (i in lines.indices) {
                    val line = lines[i]
                    if (line.contains("#EXT-X-STREAM-INF")) {
                        val streamUrl = lines.getOrNull(i + 1)?.trim()
                        if (!streamUrl.isNullOrEmpty()) {
                            val resHeight = Regex("""RESOLUTION=(\d+x\d+)""").find(line)?.groupValues?.getOrNull(1)
                                ?.split("x")?.lastOrNull()?.toIntOrNull()
                            val (qualityInt, qualityLabel) = when {
                                resHeight == null -> Qualities.Unknown.value to "Unknown"
                                resHeight >= 1000 -> Qualities.P1080.value to "1080p"
                                resHeight >= 700 -> Qualities.P720.value to "720p"
                                resHeight >= 480 -> Qualities.P480.value to "480p"
                                else -> Qualities.P360.value to "360p"
                            }

                            if (audioTracks.isNotEmpty() && Regex("""-a\d+\.gif""").containsMatchIn(streamUrl)) {
                                audioTracks.forEach { (langName, audioCode) ->
                                    val variantUrl = streamUrl.replace(Regex("""-a\d+\.gif"""), "-$audioCode.gif")
                                    if (emittedUrls.add(variantUrl + qualityLabel + langName)) {
                                        callback.invoke(
                                            newExtractorLink(
                                                source = labelSource,
                                                name = "$labelPrefix$langName",
                                                url = variantUrl,
                                                type = ExtractorLinkType.M3U8
                                            ) {
                                                this.referer = playerReferer
                                                this.headers = linkHeaders
                                                this.quality = qualityInt
                                            }
                                        )
                                    }
                                }
                            } else {
                                if (emittedUrls.add(streamUrl + qualityLabel)) {
                                    callback.invoke(
                                        newExtractorLink(
                                            source = labelSource,
                                            name = "$labelPrefix$qualityLabel",
                                            url = streamUrl,
                                            type = ExtractorLinkType.M3U8
                                        ) {
                                            this.referer = playerReferer
                                            this.headers = linkHeaders
                                            this.quality = qualityInt
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.d("VidMody", "Error: ${e.message}")
        }
    }

    private fun decrypt(hex: String, shift: Int): String {
        val reversed = StringBuilder().apply {
            for (i in 0 until hex.length step 2) {
                append(hex.substring(i, i + 2).toInt(16).toChar())
            }
        }.reverse().toString()
        val decoded1 = String(Base64.decode(reversed, Base64.DEFAULT), Charsets.ISO_8859_1)
        val shifted = buildString {
            for (c in decoded1) {
                append((c.code - shift).toChar())
            }
        }
        if (shifted.contains("file:")) return shifted
        val decoded2 = String(Base64.decode(shifted, Base64.DEFAULT), Charsets.UTF_8)
        if (decoded2.contains("kaynak") || decoded2.contains("http") || decoded2.contains("function")) {
            return decoded2
        }
        return shifted
    }

    private fun decodeHexUrl(input: String): String? {
        return try {
            val cleanHex = input.replace(Regex("[^0-9a-fA-F]"), "")
            val sb = StringBuilder()
            for (i in 0 until cleanHex.length step 2) {
                sb.append(cleanHex.substring(i, i + 2).toInt(16).toChar())
            }
            val url = sb.toString()
            if (url.startsWith("http")) url else null
        } catch (_: Exception) {
            null
        }
    }
}
