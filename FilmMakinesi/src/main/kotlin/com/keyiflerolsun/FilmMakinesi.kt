package com.keyiflerolsun

import android.util.Log
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import com.lagradost.cloudstream3.Actor
import com.lagradost.cloudstream3.LoadResponse.Companion.addActors
import com.lagradost.cloudstream3.LoadResponse.Companion.addTrailer

import org.jsoup.nodes.Element

// * 2026-11-18: Cloudflare ekor korumasi eklendi.
// * Olcum (ayni oturum, DNS 1.1.1.1): /filmler-1/ ve /tur/... yollari
// *   - duz Python/headless istek  -> HTTP 403 "Just a moment..." (jschallenge, 5.6 KB)
// *   - Googlebot / Chrome / Firefox / Safari UA -> hepsi 403 "Just a moment..."
// *   - gercek tarayici (JS calisir) -> HTTP 200, baslik "FilmMakinesi | En iyi 1080p..."
// * Yani engel UA/Referer degil, JS challenge. CloudStream icinde okhttp JS calistirmaz;
// * bu yuzden WebView tabanli CloudflareKiller interceptoru sart (WebteIzle/DiziBox'ta ayni desen).
import com.lagradost.cloudstream3.network.CloudflareKiller
import okhttp3.Interceptor
import okhttp3.Response
import org.jsoup.Jsoup

class FilmMakinesi : MainAPI() {
    override var mainUrl = "https://filmmakinesi.to"
    override var name = "FilmMakinesi"
    override val hasMainPage = true
    override var lang = "tr"
    override val hasQuickSearch = false
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)

    // * 2026-11-18: Cloudflare JS challenge cozumu (bkz. dosya basi notu)
    private val cloudflareKiller by lazy { CloudflareKiller() }
    private val interceptor      by lazy { CloudflareInterceptor(cloudflareKiller) }

    // * 2026-12-06 DUZELTME: interceptor tanimliydi ama HICBIR istege baglanmamisti
    // * (app.get/app.post cagrilarinda "interceptor = interceptor" yoktu) => CloudflareKiller
    // * olu koddu, challenge asla cozulmuyordu. Artik her istekte veriliyor.
    private suspend fun istek(url: String, referer: String? = null) =
        app.get(url, referer = referer, interceptor = interceptor)

    class CloudflareInterceptor(private val cloudflareKiller: CloudflareKiller): Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val request  = chain.request()
            val response = chain.proceed(request)

            // * peekBody: govdeyi tuketmeden okuyabilmek icin
            val text = response.peekBody(1024 * 1024).string()
            val doc  = Jsoup.parse(text)

            // * Iki farkli challenge metni goruldu: "Just a moment..." (EN) ve
            // * "Bir dakika lutfen..." / "Guvenlik dogrulamasi yapiliyor" (TR).
            val challenge = doc.text().contains("Just a moment") ||
                            doc.text().contains("Bir dakika lütfen") ||
                            doc.text().contains("Güvenlik doğrulaması yapılıyor") ||
                            doc.text().contains("Güvenlik doğrulaması")

            if (challenge) {
                Log.d("FilmMakinesi", "Cloudflare challenge algilandi, CloudflareKiller devrede")
                return cloudflareKiller.intercept(chain)
            }

            return response
        }
    }

    override val mainPage = mainPageOf(
        "${mainUrl}/filmler-1/" to "Son Filmler",
        "${mainUrl}/yabanci-dizi-izle-1/" to "Son Diziler",
        "${mainUrl}/tur/aksiyon-fm1/film/" to "Aksiyon",
        "${mainUrl}/tur/korku-fm2/film/" to "Korku",
        "${mainUrl}/tur/bilim-kurgu-fm3/film/" to "Bilim Kurgu",
        "${mainUrl}/tur/komedi-fm1/film/" to "Komedi",
        "${mainUrl}/tur/gerilim-fm1/film/" to "Gerilim",
        "${mainUrl}/tur/macera-fm1/film/" to "Macera",
        "${mainUrl}/tur/fantastik-fm1/film/" to "Fantastik"
    )
    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val url = if (page == 1) request.data else "${request.data.removeSuffix("/")}/sayfa/$page/"
        val document = istek(url).document
        val items = document.select("a.item")
        val list = items.mapNotNull { it.toSearchResult() }
        val hasNext = document.select("ul.pagination li a[href]").isNotEmpty()
        return newHomePageResponse(request.name, list, hasNext = hasNext)
    }
    override suspend fun search(query: String): List<SearchResponse> {
        val document = istek("${mainUrl}/arama/?s=${query}").document
        return document.select("a.item").mapNotNull { it.toSearchResult() }
    }
    private fun Element.toSearchResult(): SearchResponse? {
        val href = fixUrlNull(this.attr("href")) ?: return null
        val title = this.attr("data-title")
            .ifBlank { this.selectFirst(".item-footer .title")?.text()?.trim() }
            ?: return null
        val poster = fixUrlNull(this.selectFirst(".thumbnail-outer img")?.attr("src"))
        val year = this.selectFirst(".item-footer .info span")?.text()?.toIntOrNull()
        val score = this.attr("data-score").toFloatOrNull()
        val type = if (href.contains("/dizi/")) TvType.TvSeries else TvType.Movie

        return if (type == TvType.TvSeries) {
            newTvSeriesSearchResponse(title, href, TvType.TvSeries) {
                this.posterUrl = poster
                this.year = year
                this.score = score?.let { Score.from10(it) }
            }
        } else {
            newMovieSearchResponse(title, href, TvType.Movie) {
                this.posterUrl = poster
                this.year = year
                this.score = score?.let { Score.from10(it) }
            }
        }
    }
    override suspend fun load(url: String): LoadResponse? {
        val document = istek(url).document
        val title = document.selectFirst("h1.title")?.ownText()?.trim()
            ?.removeSuffix(" izle")
            ?: return null
        val poster = fixUrlNull(document.selectFirst("#info--box .cover img")?.attr("src"))
        val year = document.selectFirst("h1.title .date a")?.text()?.toIntOrNull()
        val imdbText = document.selectFirst(".imdb b")?.text()
        val rating = imdbText?.toFloatOrNull()
        val durationText = document.selectFirst(".time")?.text()
        val duration = durationText?.replace(Regex("[^0-9]"), "")?.toIntOrNull()
        val tags = document.select("#info--box .content .type a").map { it.text().trim() }
        val description = document.selectFirst(".info-description")?.text()?.trim()
        val director = document.selectFirst(".director a")?.text()?.trim()
        val actors = document.select("#cast .cast").mapNotNull { cast ->
            val actorName = cast.selectFirst(".cast-name")?.text()?.trim()
            val actorImg = fixUrlNull(cast.selectFirst("img")?.attr("src"))
            actorName?.let { Actor(it, actorImg) }
        }
        val trailer = document.selectFirst(".trailer-button")?.attr("data-video_url") ?: ""
        val recommendations = document.select(".related a.item").mapNotNull { it.toSearchResult() }

        val isSeries = url.contains("/dizi/")

        return if (isSeries) {
            val episodes = mutableListOf<Episode>()
            document.select("a.item-ep").forEach { ep ->
                val epHref = fixUrlNull(ep.attr("href")) ?: return@forEach
                val epName = ep.selectFirst(".ep-details")?.text()?.trim() ?: ""
                val epTitleText = ep.selectFirst(".ep-title")?.text()?.trim() ?: ""
                val seasonMatch = Regex("""(\d+)\.\s*Sezon""").find(epTitleText)
                val epMatch = Regex("""(\d+)\.\s*Bölüm""").find(epTitleText)
                val seasonNum = seasonMatch?.groupValues?.get(1)?.toIntOrNull()
                    ?: Regex("""/sezon-(\d+)/""").find(epHref)?.groupValues?.get(1)?.toIntOrNull()
                    ?: 1

                val epNum = epMatch?.groupValues?.get(1)?.toIntOrNull()
                    ?: Regex("""/bolum-(\d+)/""").find(epHref)?.groupValues?.get(1)?.toIntOrNull()
                    ?: return@forEach

                episodes.add(newEpisode(epHref) {
                    this.name = epName.ifBlank { "$seasonNum. Sezon $epNum. Bölüm" }
                    this.season = seasonNum
                    this.episode = epNum
                    this.description = epTitleText
                    this.posterUrl = poster  
                })
            }

            newTvSeriesLoadResponse(title, url, TvType.TvSeries, episodes) {
                this.posterUrl = poster
                this.year = year
                this.plot = description
                this.tags = tags
                this.score = rating?.let { Score.from10(it) }
                this.duration = duration
                this.recommendations = recommendations
                addActors(actors)
                if (trailer.isNotBlank()) addTrailer(trailer)
            }
        } else {
            newMovieLoadResponse(title, url, TvType.Movie, url) {
                this.posterUrl = poster
                this.year = year
                this.plot = description
                this.tags = tags
                this.score = rating?.let { Score.from10(it) }
                this.duration = duration
                this.recommendations = recommendations
                addActors(actors)
                if (trailer.isNotBlank()) addTrailer(trailer)
            }
        }
    }
    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        Log.d(name, "loadLinks çağrıldı, data: $data")

        val document = istek(data, referer = mainUrl).document
        Log.d(name, "Sayfa yüklendi")

        val videoParts = document.select(".video-parts a[data-video_url]")
        Log.d(name, "Video part sayısı: ${videoParts.size}")

        if (videoParts.isNotEmpty()) {
            videoParts.forEachIndexed { index, part ->
                val embedUrl = part.attr("data-video_url")
                val label = part.text().trim()
                Log.d(name, "Part #$index - label: '$label', url: '$embedUrl'")
                if (embedUrl.isNotBlank()) {
                    loadExtractor(embedUrl, data, subtitleCallback, callback)
                }
            }
        } else {
            val iframeSrc = document.selectFirst(".after-player iframe")?.attr("data-src")
            Log.d(name, "Fallback iframe: $iframeSrc")
            if (iframeSrc != null) {
                loadExtractor(iframeSrc, data, subtitleCallback, callback)
            }
        }

        Log.d(name, "loadLinks tamamlandı")
        return true
    }
}