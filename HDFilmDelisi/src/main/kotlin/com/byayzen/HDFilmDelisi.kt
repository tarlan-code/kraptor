package com.byayzen

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.LoadResponse.Companion.addActors
import com.lagradost.cloudstream3.LoadResponse.Companion.addTrailer
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.Score
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.fixUrlNull
import com.lagradost.cloudstream3.mainPageOf
import com.lagradost.cloudstream3.newEpisode
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.newTvSeriesLoadResponse
import com.lagradost.cloudstream3.newTvSeriesSearchResponse
import com.lagradost.cloudstream3.utils.ExtractorLink
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URLEncoder

/**
 * hdfilmdelisi1.com için ana sayfa, kategori, film ve dizi detayı.
 *
 * Site eski JSON API'sini (/api/films, /api/films/category) kaldırdı; listeler artık
 * sunucu tarafında üretilen HTML'de geliyor. Bu sürüm listeleri ve detayları HTML'den
 * ve sayfadaki JSON-LD verisinden okur.
 *
 * Arama ve video bağlantıları bu sürümde yok: site aramayı jetonla korunan bir API'den,
 * videoyu da alan kilitli bir oynatıcıdan veriyor.
 */
class HDFilmDelisi : MainAPI() {
    override var mainUrl = "https://hdfilmdelisi1.com"
    override var name = "HDFilmDelisi"
    override val hasMainPage = true
    override var lang = "tr"
    override val hasQuickSearch = false
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)

    private val userAgent =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    @Volatile
    private var cachedSearchJ: String? = null

    @Volatile
    private var cachedSearchS: Long = 0L

    @Volatile
    private var cachedSearchExpiryMs: Long = 0L

    @Volatile
    private var lastLoadedPage: Pair<String, String>? = null

    private val requestHeaders: Map<String, String>
        get() = mapOf(
            "User-Agent" to userAgent,
            "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8",
            "Accept-Language" to "tr-TR,tr;q=0.9,en-US;q=0.8,en;q=0.7",
            "Referer" to "$mainUrl/",
            "Sec-Fetch-Dest" to "document",
            "Sec-Fetch-Mode" to "navigate",
            "Sec-Fetch-Site" to "same-origin",
            "Upgrade-Insecure-Requests" to "1"
        )

    private val apiHeaders: Map<String, String>
        get() = mapOf(
            "User-Agent" to userAgent,
            "Accept" to "application/json, */*",
            "Accept-Language" to "tr-TR,tr;q=0.9,en-US;q=0.8,en;q=0.7",
            "Referer" to "$mainUrl/",
            "Sec-Fetch-Dest" to "empty",
            "Sec-Fetch-Mode" to "cors",
            "Sec-Fetch-Site" to "same-origin"
        )

    private suspend fun fetchPageText(url: String): String {
        var lastError: Throwable? = null
        repeat(2) {
            try {
                return app.get(url, headers = requestHeaders, timeout = 30L).text
            } catch (e: Throwable) {
                lastError = e
            }
        }
        throw lastError ?: RuntimeException("Failed to fetch $url")
    }

    private val mapper = ObjectMapper()

    override val mainPage = mainPageOf(
        "populer" to "Popüler Filmler",
        "diziler" to "Diziler",
        "tur/aksiyon" to "Aksiyon",
        "tur/komedi" to "Komedi",
        "tur/dram" to "Dram",
        "tur/gerilim" to "Gerilim",
        "tur/korku" to "Korku",
        "tur/bilim-kurgu" to "Bilim Kurgu",
        "tur/fantastik" to "Fantastik",
        "tur/macera" to "Macera",
        "tur/suc" to "Suç",
        "tur/gizem" to "Gizem",
        "tur/romantik" to "Romantik",
        "tur/animasyon" to "Animasyon",
        "tur/aile" to "Aile",
        "tur/savas" to "Savaş",
        "tur/tarih" to "Tarih",
        "tur/western" to "Western",
        "tur/belgeseller" to "Belgesel",
        "tur/yerli" to "Yerli",
    )

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val path = request.data
        // /diziler sayfalanmıyor; diğer listeler /sayfa/N ile sayfalanıyor.
        val paged = path != "diziler"
        if (!paged && page > 1) return newHomePageResponse(request.name, emptyList(), false)

        val url = if (page > 1) "$mainUrl/$path/sayfa/$page" else "$mainUrl/$path"
        val document = Jsoup.parse(fetchPageText(url), url)

        val items = document.select("a.poster[href]")
            .mapNotNull { it.toSearchResult() }
            .distinctBy { it.url }

        val hasNext = paged && document.selectFirst("a[href$=/$path/sayfa/${page + 1}]") != null
        return newHomePageResponse(request.name, items, hasNext)
    }

    private fun Element.toSearchResult(): SearchResponse? {
        val href = fixUrlNull(attr("href")) ?: return null
        val image = selectFirst("img")
        val title = attr("title").ifBlank { image?.attr("alt").orEmpty() }
            .removeSuffix(" izle")
            .trim()
        if (title.isBlank()) return null
        val poster = fixUrlNull(image?.attr("src"))

        return when {
            href.contains("/dizi/") -> newTvSeriesSearchResponse(
                title,
                href.substringBefore("/sezon-"),
                TvType.TvSeries
            ) { this.posterUrl = poster }

            href.contains("/film/") -> newMovieSearchResponse(title, href, TvType.Movie) {
                this.posterUrl = poster
            }

            else -> null
        }
    }

    private fun normalizePosterUrl(afis: String?): String? {
        val raw = afis?.trim().orEmpty()
        if (raw.isBlank() || raw.equals("null", ignoreCase = true)) return null
        return when {
            raw.startsWith("http://") || raw.startsWith("https://") -> raw
            raw.startsWith("//") -> "https:$raw"
            raw.startsWith("/") -> "https://img.hdfilmdelisi1.com$raw"
            else -> "https://img.hdfilmdelisi1.com/$raw"
        }
    }

    private suspend fun getSearchToken(forceRefresh: Boolean): Pair<String, Long>? {
        val now = System.currentTimeMillis()
        val j = cachedSearchJ
        if (!forceRefresh && !j.isNullOrBlank() && now < cachedSearchExpiryMs) {
            return j to cachedSearchS
        }
        return runCatching {
            val resp = app.get(
                "$mainUrl/api/arama/jeton",
                headers = apiHeaders,
                timeout = 20L
            )
            if (!resp.isSuccessful) return null
            val node = mapper.readTree(resp.text)
            val newJ = node.path("j").asText("").trim()
            val newS = node.path("s").asLong(0L)
            val sure = node.path("sure").asLong(1800L)
            if (newJ.isBlank() || newS <= 0L) return null
            cachedSearchJ = newJ
            cachedSearchS = newS
            cachedSearchExpiryMs = now + maxOf(60L, sure - 60L) * 1000L
            newJ to newS
        }.getOrNull()
    }

    private suspend fun fetchSearch(encodedQuery: String, token: Pair<String, Long>) =
        app.get(
            "$mainUrl/api/search?q=$encodedQuery",
            headers = apiHeaders + mapOf(
                "X-Hdfd-J" to token.first,
                "X-Hdfd-S" to token.second.toString()
            ),
            timeout = 20L
        )

    private fun parseSearchArray(arr: JsonNode?, isSeries: Boolean): List<Pair<String, SearchResponse>> {
        if (arr == null || !arr.isArray) return emptyList()
        val out = ArrayList<Pair<String, SearchResponse>>(arr.size())
        for (node in arr) {
            val slug = node.path("slug").asText("").trim()
            if (slug.isBlank()) continue
            val title = node.path("baslik").asText("").trim()
                .ifBlank { node.path("orijinalBaslik").asText("").trim() }
            if (title.isBlank()) continue
            val origTitle = node.path("orijinalBaslik").asText("").trim()
            val poster = normalizePosterUrl(node.path("afis").asText(null))
            val year = node.path("yayinYili").asInt(0).takeIf { it > 0 }
            val imdb = node.path("imdbPuani").asDouble(0.0).takeIf { it > 0.0 && it <= 10.0 }
            val itemUrl = if (isSeries) "$mainUrl/dizi/$slug" else "$mainUrl/film/$slug"
            val item: SearchResponse = if (isSeries) {
                newTvSeriesSearchResponse(title, itemUrl, TvType.TvSeries) {
                    this.posterUrl = poster
                    this.year = year
                    if (imdb != null) this.score = Score.from10(imdb)
                }
            } else {
                newMovieSearchResponse(title, itemUrl, TvType.Movie) {
                    this.posterUrl = poster
                    this.year = year
                    if (imdb != null) this.score = Score.from10(imdb)
                }
            }
            out.add("$title|$origTitle" to item)
        }
        return out
    }

    override suspend fun quickSearch(query: String): List<SearchResponse> = search(query)

    override suspend fun search(query: String): List<SearchResponse> {
        val q = query.trim()
        if (q.isBlank()) return emptyList()
        val encoded = URLEncoder.encode(q, "UTF-8")

        var token = getSearchToken(forceRefresh = false) ?: return emptyList()
        var resp = fetchSearch(encoded, token)
        if (resp.code == 403) {
            token = getSearchToken(forceRefresh = true) ?: return emptyList()
            resp = fetchSearch(encoded, token)
        }
        if (!resp.isSuccessful) return emptyList()

        val root = runCatching { mapper.readTree(resp.text) }.getOrNull() ?: return emptyList()
        val combined = ArrayList<Pair<String, SearchResponse>>()
        combined.addAll(parseSearchArray(root.path("results"), isSeries = false))
        combined.addAll(parseSearchArray(root.path("series"), isSeries = true))

        val qLower = q.lowercase()
        val exact = combined.filter { (keys, _) ->
            keys.lowercase().split("|").any { it == qLower || it.startsWith(qLower) }
        }
        val exactUrls = exact.map { it.second.url }.toHashSet()
        val rest = combined.filterNot { it.second.url in exactUrls }
        return (exact + rest).map { it.second }
    }

    override suspend fun load(url: String): LoadResponse? {
        val isSeries = url.contains("/dizi/")
        val pageUrl = if (isSeries) url.substringBefore("/sezon-") else url
        val pageHtml = fetchPageText(pageUrl)
        lastLoadedPage = pageUrl to pageHtml
        val document = Jsoup.parse(pageHtml, pageUrl)

        val nodes = jsonLdNodes(document)
        val main = nodes.firstOrNull {
            val type = it.path("@type").asText()
            type == "Movie" || type == "TVSeries"
        }

        val title = main?.path("name")?.asText()?.takeIf { it.isNotBlank() }
            ?: document.selectFirst("h1")?.text()?.trim()
            ?: return null
        val poster = main?.path("image")?.firstText()
            ?: document.selectFirst("meta[property=og:image]")?.attr("content")
        val plot = main?.path("description")?.asText()
            ?.takeIf { it.isNotBlank() }
            ?.let { Jsoup.parse(it).text() }
        val year = main?.path("datePublished")?.asText()?.take(4)?.toIntOrNull()
        val tags = main?.path("genre")?.textList().orEmpty()
        val actors = main?.path("actor")?.let { actorNode ->
            if (actorNode.isArray) actorNode.mapNotNull { it.path("name").asText().takeIf { n -> n.isNotBlank() } }
            else emptyList()
        }.orEmpty()
        val duration = main?.path("duration")?.asText()?.let { parseMinutes(it) }
        val trailerId = Regex("\"trailerYoutubeId\":\"([A-Za-z0-9_-]{6,})\"")
            .find(document.html().replace("\\\"", "\""))
            ?.groupValues?.get(1)
        val trailer = trailerId?.let { "https://www.youtube.com/watch?v=$it" }
        val imdbScore = parseImdbScore(document)

        if (isSeries) {
            val episodeRegex = Regex("/sezon-(\\d+)/bolum-(\\d+)")
            val episodes = document.select("a[href*=/sezon-][href*=/bolum-]")
                .mapNotNull { a ->
                    val href = fixUrlNull(a.attr("href")) ?: return@mapNotNull null
                    val match = episodeRegex.find(href) ?: return@mapNotNull null
                    Triple(href, match.groupValues[1].toInt(), match.groupValues[2].toInt())
                }
                .distinctBy { it.first }
                .sortedWith(compareBy({ it.second }, { it.third }))
                .map { (href, season, episode) ->
                    newEpisode(href) {
                        this.name = "$episode. Bölüm"
                        this.season = season
                        this.episode = episode
                    }
                }

            return newTvSeriesLoadResponse(title, pageUrl, TvType.TvSeries, episodes) {
                this.posterUrl = poster
                this.plot = plot
                this.year = year
                this.tags = tags
                this.score = Score.from10(imdbScore)
                addActors(actors)
                addTrailer(trailer)
            }
        }

        return newMovieLoadResponse(title, pageUrl, TvType.Movie, pageUrl) {
            this.posterUrl = poster
            this.plot = plot
            this.year = year
            this.tags = tags
            this.duration = duration
            this.score = Score.from10(imdbScore)
            addActors(actors)
            addTrailer(trailer)
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val targetUrl = runCatching {
            val node = mapper.readTree(data)
            node.path("url").asText().takeIf { it.isNotBlank() }
        }.getOrNull() ?: data

        val cached = lastLoadedPage
        val responseText = if (cached != null && cached.first == targetUrl) {
            cached.second
        } else {
            runCatching { fetchPageText(targetUrl) }.getOrNull() ?: return false
        }

        val r1 = Regex("""\\?"(?:videoUrl|embedUrl|url)\\?":\s*\\?"(https?:\\?/\\?/(?:player\.vidmody\.com|pl\.vixolity\.com)\\?/.*?[^"\\]+)\\?"""")
        val r2 = Regex("""(https?:\\?/\\?/(?:player\.vidmody\.com|pl\.vixolity\.com)\\?/[a-zA-Z0-9=_-]+)""")
        val match = r1.find(responseText) ?: r2.find(responseText) ?: return false
        val videoUrl = match.groupValues[1].replace("\\/", "/")

        VidMody().getUrl(videoUrl, targetUrl, subtitleCallback, callback)
        return true
    }

    private fun jsonLdNodes(document: Document): List<JsonNode> =
        document.select("script[type=application/ld+json]").flatMap { script ->
            val node = runCatching { mapper.readTree(script.data()) }.getOrNull()
                ?: return@flatMap emptyList<JsonNode>()
            when {
                node.isArray -> node.toList()
                node.has("@graph") -> node.path("@graph").toList()
                else -> listOf(node)
            }
        }

    private fun JsonNode.firstText(): String? = when {
        isTextual -> asText().takeIf { it.isNotBlank() }
        isArray -> firstOrNull()?.firstText()
        isObject -> path("url").asText().takeIf { it.isNotBlank() }
        else -> null
    }

    private fun JsonNode.textList(): List<String> = when {
        isArray -> mapNotNull { it.asText().takeIf { s -> s.isNotBlank() } }
        isTextual -> asText().split(",").map { it.trim() }.filter { it.isNotBlank() }
        else -> emptyList()
    }

    // Sayfadaki "★ 6.5 IMDb" rozetinden IMDb puanı (0-10 arası ilk değer).
    private fun parseImdbScore(document: Document): Double? =
        Regex("(\\d{1,2}(?:[.,]\\d{1,2})?)\\s*IMDb")
            .findAll(document.body().text())
            .mapNotNull { it.groupValues[1].replace(',', '.').toDoubleOrNull() }
            .firstOrNull { it > 0.0 && it <= 10.0 }

    // "PT122M" / "PT1H2M" -> dakika
    private fun parseMinutes(iso: String): Int? {
        val match = Regex("PT(?:(\\d+)H)?(?:(\\d+)M)?").find(iso) ?: return null
        val hours = match.groupValues[1].toIntOrNull() ?: 0
        val minutes = match.groupValues[2].toIntOrNull() ?: 0
        return (hours * 60 + minutes).takeIf { it > 0 }
    }
}
