// ! Bu araç @keyiflerolsun tarafından | @KekikAkademi için yazılmıştır.

package com.keyiflerolsun

import android.util.Log
import org.jsoup.nodes.Element
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import com.lagradost.cloudstream3.LoadResponse.Companion.addActors
import com.lagradost.cloudstream3.LoadResponse.Companion.addTrailer

class FilmModu : MainAPI() {
    override var mainUrl              = "https://filmmodu.cafe"
    override var name                 = "FilmModu"
    override val hasMainPage          = true
    override var lang                 = "tr"
    override val hasQuickSearch       = false
    override val supportedTypes       = setOf(TvType.Movie)

    // ! 2026-12-15: site tamamen yenilendi (Laravel + Tailwind).
    //   Eski filmmodu.one artık başka; canlı adres filmmodu.cafe.
    //   Kategoriler /filmler?genre=... / /filmler; kartlar JSON-LD ItemList'te
    //   (url: /film/<slug>). Aşağıdaki yollar canlıda 200 doğrulandı.
    override val mainPage = mainPageOf(
        "${mainUrl}/filmler"              to "Tüm Filmler",
        "${mainUrl}/filmler?tur=aksiyon"  to "Aksiyon",
        "${mainUrl}/filmler?tur=komedi"   to "Komedi",
        "${mainUrl}/filmler?tur=dram"     to "Dram",
        "${mainUrl}/filmler?tur=korku"    to "Korku",
        "${mainUrl}/filmler?tur=bilim-kurgu" to "Bilim-Kurgu",
        "${mainUrl}/diziler"              to "Diziler",
        "${mainUrl}/kesfet"               to "Keşfet",
    )

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val document = app.get(request.data).document
        val home     = document.select("a[href^='/film/'], a[href*='/film/']")
            .mapNotNull { it.toSearchResult() }
            .distinctBy { it.url }

        return newHomePageResponse(request.name, home)
    }

    private fun Element.toSearchResult(): SearchResponse? {
        val href = fixUrlNull(this.attr("href")) ?: return null
        if (!href.contains("/film/")) return null
        val title = this.text().trim().ifEmpty { this.selectFirst("img")?.attr("alt") ?: return null }
        val posterUrl = fixUrlNull(this.selectFirst("img")?.attr("src"))
            ?: fixUrlNull(this.selectFirst("img")?.attr("data-src"))

        return newMovieSearchResponse(title.take(120), href, TvType.Movie) { this.posterUrl = posterUrl }
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val document = app.get("${mainUrl}/ara?q=${query}").document

        return document.select("a[href*='/film/']").mapNotNull { it.toSearchResult() }.distinctBy { it.url }
    }

    override suspend fun quickSearch(query: String): List<SearchResponse> = search(query)

    override suspend fun load(url: String): LoadResponse? {
        val document = app.get(url).document

        val title       = document.selectFirst("h1")?.text()?.trim()
            ?: document.selectFirst("meta[property='og:title']")?.attr("content")?.trim()
            ?: return null
        val poster      = fixUrlNull(document.selectFirst("meta[property='og:image']")?.attr("content"))
        val description = document.selectFirst("meta[name='description']")?.attr("content")?.trim()
        val year        = Regex("""\((\d{4})\)""").find(title)?.groupValues?.get(1)?.toIntOrNull()
        val cleanTitle  = Regex("""\s*\(\d{4}\)""").replace(title, "").replace(" izle", "").trim()
        val trailer     = document.selectFirst("iframe[src*='youtube']")?.attr("src")
            ?: document.selectFirst("iframe")?.attr("src")

        return newMovieLoadResponse(cleanTitle, url, TvType.Movie, url) {
            this.posterUrl = poster
            this.plot      = description
            this.year      = year
            addTrailer(trailer)
        }
    }

    override suspend fun loadLinks(data: String, isCasting: Boolean, subtitleCallback: (SubtitleFile) -> Unit, callback: (ExtractorLink) -> Unit): Boolean {
        Log.d("FLMMD", "data » $data")
        val document = app.get(data).document

        // 2026-12-15: filmmodu.cafe oynatıcıyı pilavyerplay ile kuruyor.
        //   <div data-pv="SLUG"> + play2.pilavyerplay.top/assets/js/core.js
        //   -> {kok}/assets/js/s.php?s=SLUG
        //   -> window.__PLAYER__.stream = https://play2.pilavyerplay.top/api/stream.php?v=...&token=...
        //   -> master m3u8 (AES-128), ilk segment MPEG-TS 0x47 (524287 B) canlı doğrulandı.
        //   NOT: token içinde "i": "<ADRES IP>" var — IP kilidi; cihaz farklı IP'de
        //   (mobil veri) açmaz. Referer + User-Agent zorunlu.
        val slug = document.selectFirst("div[data-pv]")?.attr("data-pv")
        if (!slug.isNullOrBlank()) {
            val coreSrc = Regex("""https://([a-z0-9.\-]*pilavyer[^/"']*)/assets/js/core\.js""")
                .find(document.html())?.value
            val kok = coreSrc?.let { "https://" + it.substringAfter("https://").substringBefore("/") }
                ?: "https://play2.pilavyerplay.top"

            try {
                val embed = "$kok/assets/js/s.php?s=$slug"
                val metin = app.get(embed, headers = mapOf("Referer" to "$kok/")).text
                    .replace("\\u0026", "&").replace("\\/", "/")
                val stream = Regex(""""stream"\s*:\s*"([^"]+)"""").find(metin)?.groupValues?.get(1)
                if (!stream.isNullOrBlank()) {
                    callback.invoke(
                        newExtractorLink(
                            source = this.name,
                            name   = this.name,
                            url    = stream,
                            type   = ExtractorLinkType.M3U8
                        ) {
                            this.referer = "$kok/"
                            headers = mapOf("Referer" to "$kok/")
                            quality = Qualities.Unknown.value
                        }
                    )
                    return true
                }
            } catch (e: Exception) {
                Log.e("FLMMD", "pilavyerplay zinciri hatası: ${e.message}")
            }
        }

        // Yedek: eski filmmodu.one akışı (get-source) hâlâ kayıtlıysa denensin.
        document.select("div.alternates a").forEach {
            val altLink = fixUrlNull(it.attr("href")) ?: return@forEach
            val altName = it.text()
            if (altName == "Fragman") return@forEach

            val altReq  = app.get(altLink)
            val vidId   = Regex("""var videoId = '(.*)'""").find(altReq.text)?.groupValues?.get(1) ?: return@forEach
            val vidType = Regex("""var videoType = '(.*)'""").find(altReq.text)?.groupValues?.get(1) ?: return@forEach

            val vidReq = app.get("${mainUrl}/get-source?movie_id=${vidId}&type=${vidType}").parsedSafe<GetSource>() ?: return@forEach

            if (vidReq.subtitle != null) {
                subtitleCallback.invoke(
                    SubtitleFile(
                        lang = "Türkçe",
                        url  = fixUrl(vidReq.subtitle)
                    )
                )
            }

            vidReq.sources?.forEach { source ->
                val sourceUrl = source.src ?: return@forEach
                callback.invoke(
                    newExtractorLink(
                        source  = "${this.name} - $altName",
                        name    = "${this.name} - $altName",
                        url     = fixUrl(sourceUrl),
                        type    = ExtractorLinkType.M3U8
                    ) {
                        headers = mapOf("Referer" to "${mainUrl}/")
                        quality = getQualityFromName(source.label)
                    }
                )
            }
        }

        return true
    }

    data class GetSource(
        val sources: List<Source>? = null,
        val subtitle: String?      = null
    )

    data class Source(
        val src: String?   = null,
        val label: String? = null
    )
}
