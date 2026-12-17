// ! Bu araç @keyiflerolsun tarafından | @KekikAkademi için yazılmıştır.

package com.keyiflerolsun

import android.util.Log
import org.jsoup.nodes.Element
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import com.lagradost.cloudstream3.LoadResponse.Companion.addActors
import com.fasterxml.jackson.annotation.JsonProperty

class SinemaCX : MainAPI() {
    override var mainUrl              = "https://sinemacc.com"
    override var name                 = "SinemaCX"
    override val hasMainPage          = true
    override var lang                 = "tr"
    override val hasQuickSearch       = false
    override val supportedTypes       = setOf(TvType.Movie)

    // ! CloudFlare bypass
	/*
    override var sequentialMainPage = true        // * https://recloudstream.github.io/dokka/-cloudstream/com.lagradost.cloudstream3/-main-a-p-i/index.html#-2049735995%2FProperties%2F101969414
    override var sequentialMainPageDelay       = 250L // ? 0.25 saniye
    override var sequentialMainPageScrollDelay = 250L // ? 0.25 saniye
	*/

    // ! 2026-12-15: site routes changed. Old "/izle/<tur>-filmleri/page/" all 404.
    //   Live:  /page/N  (no trailing slash),  /tur/<tur>/page/N/
    //   Cards: div.film_kutusu > a[href=/film/<slug>/] with span.text title.
    override val mainPage = mainPageOf(
        "${mainUrl}/page/"			                     to		"Son Eklenen Filmler",
        "${mainUrl}/tur/aile-filmleri/page/"			 to		"Aile Filmleri",
        "${mainUrl}/tur/aksiyon-filmleri/page/"		 to		"Aksiyon Filmleri",
        "${mainUrl}/tur/animasyon-filmleri/page/"		 to		"Animasyon Filmleri",
        "${mainUrl}/tur/bilim-kurgu-filmleri/page/"	 to		"Bilim Kurgu Filmler",
        "${mainUrl}/tur/biyografi/page/"				 to		"Biyografi Filmleri",
        "${mainUrl}/tur/fantastik-filmler/page/"		 to		"Fantastik Filmler",
        "${mainUrl}/tur/gizem-filmleri/page/"			 to		"Gizem Filmleri",
        "${mainUrl}/tur/komedi-filmleri/page/"			 to		"Komedi Filmleri",
        "${mainUrl}/tur/korku-filmleri/page/"			 to		"Korku Filmleri",
        "${mainUrl}/tur/macera-filmleri/page/"			 to		"Macera Filmleri",
        "${mainUrl}/tur/romantik-filmler/page/"		 to		"Romantik Filmler",
        "${mainUrl}/tur/erotik-filmler/page/"			 to		"Erotik Film izle",
    )

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val document = app.get("${request.data}${page}").document
        val home     = document.select("div.film_kutusu").mapNotNull { it.toSearchResult() }

        return newHomePageResponse(request.name, home)
    }

    private fun Element.toSearchResult(): SearchResponse? {
        val title     = this.selectFirst("span.title span.text")?.text() ?: return null
        val href      = fixUrlNull(this.selectFirst("a")?.attr("href")) ?: return null
        val posterUrl = fixUrlNull(this.selectFirst("img")?.attr("data-src")) ?: fixUrlNull(this.selectFirst("img")?.attr("src"))

        return newMovieSearchResponse(title, href, TvType.Movie) { this.posterUrl = posterUrl }
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val document = app.get("${mainUrl}/?s=${query}").document

        return document.select("div.film_kutusu").mapNotNull { it.toSearchResult() }
    }

    override suspend fun quickSearch(query: String): List<SearchResponse> = search(query)

    // * 2026-12-16: DETAY SAYFASI YENIDEN YAZILDI. Eski seciciler (div.f-bilgi h1,
    // * ackl, oync, link[rel=image_src]) canlida 0 eslesme -> load() null -> "errorloading".
    // * Cihazdan gelen sikayet: kategori dolu, icerik sayfasi gelmiyor, tarayicida URL dogru.
    // * CANLI OLCUM (sinemacc.com/film/sihirli-torba-...):
    // *   baslik: h1.baslik  -> "Sihirli Torba İzle" (orijinal ad: h2.baslik.orj)
    // *   ozet  : div.kategori_aciklama p
    // *   poster: meta[property=og:image] (img[data-src] da ayni)
    // *   sure  : ul.detay li -> "114 Dakika"
    // *   yil   : <title> "(2026)" veya meta description "(2026)"
    // *   turler: ol.breadcrumb li a[href*='/tur/'] text
    override suspend fun load(url: String): LoadResponse? {
        val document = app.get(url).document

        val title       = document.selectFirst("h1.baslik")?.text()?.trim()
            ?: document.selectFirst("meta[property='og:title']")?.attr("content")?.trim()
            ?: return null
        val cleanTitle  = title.replace(Regex("""\s*izle\s*$""", RegexOption.IGNORE_CASE), "").trim()
        val poster      = fixUrlNull(document.selectFirst("meta[property='og:image']")?.attr("content"))
            ?: fixUrlNull(document.selectFirst("div.image img")?.attr("data-src"))
        val description = document.selectFirst("div.kategori_aciklama p")?.text()?.trim()
            ?: document.selectFirst("meta[name='description']")?.attr("content")?.trim()
        val tags        = document.select("ol.breadcrumb a[href*='/tur/']").map { it.text().trim() }.filter { it.isNotEmpty() }
        val year        = Regex("""\((\d{4})\)""").find(document.title())?.groupValues?.get(1)?.toIntOrNull()
        val duration    = Regex("""(\d+)\s*Dakika""").find(document.selectFirst("ul.detay")?.text() ?: "")?.groupValues?.get(1)?.toIntOrNull()
        val actors      = document.select("div.oyuncu_ust a, li.oyuncu-k").mapNotNull { el ->
            val ad = el.selectFirst("span.isim")?.text()?.trim() ?: el.text().trim().takeIf { it.isNotEmpty() }
            ad?.let { Actor(it, fixUrlNull(el.selectFirst("img")?.attr("data-src") ?: el.selectFirst("img")?.attr("src"))) }
        }

        return newMovieLoadResponse(cleanTitle, url, TvType.Movie, url) {
            this.posterUrl = poster
            this.year      = year
            this.plot      = description
            this.tags      = tags
            this.duration  = duration
            addActors(actors)
        }
    }

override suspend fun loadLinks(
    data: String,
    isCasting: Boolean,
    subtitleCallback: (SubtitleFile) -> Unit,
    callback: (ExtractorLink) -> Unit
): Boolean {
    Log.d("SCX", "data » $data")

    // Sayfa ve ilk iframe'i al
    val document = app.get(data).document
    val iframeRaw = document.select("iframe").map { it.attr("data-vsrc") }

    val hasOnlyTrailer = iframeRaw.all {
        it.contains("youtube", ignoreCase = true) ||
        it.contains("fragman", ignoreCase = true) ||
        it.contains("trailer", ignoreCase = true)
    }

    // Eğer sayfa sadece fragmansa, /2/ sayfasından iframe'leri al
    val iframeList = if (hasOnlyTrailer) {
        val altUrl = if (data.endsWith("/")) data + "2/" else "$data/2/"
        val altDoc = app.get(altUrl).document
        altDoc.select("iframe").map { it.attr("data-vsrc") }
    } else {
        iframeRaw
    }

    // Eğer iframe bulunamadıysa işlemi sonlandır
    val iframe = fixUrlNull(iframeList.firstOrNull())?.substringBefore("?img=") ?: return false
    Log.d("SCX", "iframe » $iframe")

    // Altyazı kontrolü
    val iframeSource = app.get(iframe, referer = "${mainUrl}/").text
    val subtitleSectionRegex = Regex("""playerjsSubtitle\s*=\s*"(.+?)"""")
    val subtitleSectionMatch = subtitleSectionRegex.find(iframeSource)
    if (subtitleSectionMatch != null) {
        val subtitleSection = subtitleSectionMatch.groupValues[1]
        val subtitleRegex = Regex("""\[(.*?)](https?://[^\s",]+)""")
        val subtitleMatches = subtitleRegex.findAll(subtitleSection)

        for (subtitleMatch in subtitleMatches) {
            val subtitleGroups = subtitleMatch.groupValues
            val subtitleLanguage = subtitleGroups[1]
            val subtitleUrl = subtitleGroups[2]

            subtitleCallback.invoke(
                SubtitleFile(
                    lang = subtitleLanguage,
                    url = fixUrl(subtitleUrl)
                )
            )
        }
    }

    // iframe kaynak kontrolü ve link çekme
    if (iframe.lowercase().contains("player.filmizle.in")) {
        val baseUrl = Regex("""https?://([^/]+)""").find(iframe)?.groupValues?.get(1)
            ?: return false

        val vidUrl = app.post(
            "https://$baseUrl/player/index.php?data=" + iframe.split("/").last() + "&do=getVideo",
            headers = mapOf("X-Requested-With" to "XMLHttpRequest"),
            referer = "${mainUrl}/"
        ).parsedSafe<Panel>()?.securedLink ?: return false

        callback.invoke(
            newExtractorLink(
                source = this.name,
                name = this.name,
                url = vidUrl,
                type = ExtractorLinkType.M3U8
            ) {
                quality = Qualities.Unknown.value
                headers = mapOf("Referer" to iframe)
            }
        )
    } else {
        loadExtractor(iframe, "${mainUrl}/", subtitleCallback, callback)
    }

    return true
}


    data class Panel(
        @JsonProperty("hls")         val hls: Boolean?        = null,
        @JsonProperty("securedLink") val securedLink: String? = null
    )
}
