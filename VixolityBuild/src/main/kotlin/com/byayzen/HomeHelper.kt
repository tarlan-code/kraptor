package com.byayzen

import com.lagradost.cloudstream3.ErrorLoadingException
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newMovieSearchResponse

object HomeHelper {
    @JvmStatic
    suspend fun getMainPage(
        api: MainAPI,
        mainUrl: String,
        page: Int,
        request: MainPageRequest
    ): HomePageResponse {
        val base = mainUrl.trimEnd('/')
        val reqData = request.data.trimEnd('/')
        val isHome = reqData == base

        if (isHome && page > 1) {
            return newHomePageResponse(request.name, emptyList(), false)
        }

        val targetUrl = if (page <= 1) reqData else "$reqData/sayfa/$page"
        val userAgent =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

        val response = try {
            app.get(targetUrl, headers = mapOf("User-Agent" to userAgent))
        } catch (_: Exception) {
            throw ErrorLoadingException("Siteye ulaşılamıyor! Tarayıcıdan test edin.")
        }

        if (!response.isSuccessful) {
            throw ErrorLoadingException("Siteye ulaşılamıyor! Tarayıcıdan test edin.")
        }

        val doc = response.document
        val cards = doc.select("a.poster[href^=/film/], a.poster[href^=/dizi/]")
            .ifEmpty { doc.select("a[href^=/film/], a[href^=/dizi/]") }

        val seen = linkedSetOf<String>()
        val items = mutableListOf<SearchResponse>()

        for (el in cards) {
            val href = el.attr("href").trim()
            if (href.isEmpty() || !seen.add(href)) continue

            val fullUrl = if (href.startsWith("http")) href else "$base$href"
            val title = el.selectFirst("h2")?.text()?.trim()?.takeIf { it.isNotEmpty() }
                ?: el.attr("title").replace(Regex("""\s+izle$""", RegexOption.IGNORE_CASE), "").trim()
            if (title.isEmpty()) continue

            val poster = el.selectFirst("img")?.let { img ->
                img.attr("src").ifBlank { img.attr("data-src") }
            }?.takeIf { it.isNotBlank() }

            val tvType = if (href.startsWith("/dizi/")) TvType.TvSeries else TvType.Movie
            items.add(
                api.newMovieSearchResponse(title, fullUrl, tvType) {
                    this.posterUrl = poster
                }
            )
        }

        val hasNext = if (isHome) {
            false
        } else {
            doc.selectFirst("a[href*=/sayfa/${page + 1}]") != null || items.size >= 20
        }

        return newHomePageResponse(request.name, items, hasNext)
    }
}
