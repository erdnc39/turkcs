// ! Bu araç @keyiflerolsun tarafından | @KekikAkademi için yazılmıştır.

package com.keyiflerolsun

import android.util.Log
import org.jsoup.nodes.Element
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import com.lagradost.cloudstream3.LoadResponse.Companion.addActors
import com.lagradost.cloudstream3.LoadResponse.Companion.addTrailer
import org.json.JSONObject
import org.jsoup.Jsoup
import okhttp3.*

class SetFilmIzle : MainAPI() {
    override var mainUrl              = "https://www.setfilmizle.ltd"
    override var name                 = "SetFilmIzle"
    override val hasMainPage          = true
    override var lang                 = "tr"
    override val hasQuickSearch       = false
    override val supportedTypes       = setOf(TvType.Movie, TvType.TvSeries)

    override val mainPage = mainPageOf(
        "${mainUrl}/tur/aile/"        to "Aile",
        "${mainUrl}/tur/aksiyon/"     to "Aksiyon",
        "${mainUrl}/tur/animasyon/"   to "Animasyon",
        "${mainUrl}/tur/belgesel/"    to "Belgesel",
        "${mainUrl}/tur/bilim-kurgu/" to "Bilim-Kurgu",
        "${mainUrl}/tur/biyografi/"   to "Biyografi",
        "${mainUrl}/tur/dini/"        to "Dini",
        "${mainUrl}/tur/dram/"        to "Dram",
        "${mainUrl}/tur/fantastik/"   to "Fantastik",
        "${mainUrl}/tur/genclik/"     to "Gençlik",
        "${mainUrl}/tur/gerilim/"     to "Gerilim",
        "${mainUrl}/tur/gizem/"       to "Gizem",
        "${mainUrl}/tur/komedi/"      to "Komedi",
        "${mainUrl}/tur/korku/"       to "Korku",
        "${mainUrl}/tur/macera/"      to "Macera",
        "${mainUrl}/tur/mini-dizi/"   to "Mini Dizi",
        "${mainUrl}/tur/muzik/"       to "Müzik",
        "${mainUrl}/tur/program/"     to "Program",
        "${mainUrl}/tur/romantik/"    to "Romantik",
        "${mainUrl}/tur/savas/"       to "Savaş",
        "${mainUrl}/tur/spor/"        to "Spor",
        "${mainUrl}/tur/suc/"         to "Suç",
        "${mainUrl}/tur/tarih/"       to "Tarih",
        "${mainUrl}/tur/western/"     to "Western"
    )

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val url = if (page <= 1) {
            request.data
        } else {
            request.data.trimEnd('/') + "/page/$page/"
        }

        val document = app.get(url).document
        // * 2026-12-16: cihaz sikayeti "liste basliklari var icerik yok". Canli sayfa:
        // *   <div class="fgrid" id="stfGrid"> <a class="card-link" href=...> <article class="card"> ...
        // * Eski secici "div.items article" canlida 0 eslesme (art direk div.fgrid altinda).
        // * Yeni secici: div.fgrid article.card ; yoksa article.card ; yoksa eski div.items article.
        val cards = document.select("div.fgrid article.card")
            .ifEmpty { document.select("article.card") }
            .ifEmpty { document.select("div.items article") }
        val home = cards.mapNotNull { it.toMainPageResult() }

        val maxPage = document.select("div.pagination a, nav.pagination a, .page-numbers")
            .mapNotNull { it.text().trim().toIntOrNull() }
            .maxOrNull() ?: page

        return newHomePageResponse(request.name, home, hasNext = maxPage > page)
    }

    private fun Element.toMainPageResult(): SearchResponse? {
        val title     = this.selectFirst("h2")?.text()?.trim()
            ?: this.selectFirst("img")?.attr("alt")?.trim()
            ?: return null
        // * 2026-12-16: kartin <a href> DISINDA: <a class="card-link" href=...><article class="card">.
        // * Eski selectFirst("a") kart icinde a yoktu -> null. closest("a") ile dis kabuk bulunur.
        val href      = fixUrlNull(
            this.selectFirst("a")?.attr("href")
                ?: this.closest("a")?.attr("href")
                ?: this.parent()?.selectFirst("a")?.attr("href")
        ) ?: return null
        // * 2026-12-16: poster img.SRC'de (data-src yok); ikisi de denenir.
        val imgEl     = this.selectFirst("div.poster img") ?: this.selectFirst("img")
        val posterUrl = fixUrlNull(
            imgEl?.attr("data-src")?.takeIf { it.isNotBlank() && !it.startsWith("data:") }
                ?: imgEl?.attr("src")?.takeIf { it.isNotBlank() && !it.startsWith("data:") }
        )

        return if (href.contains("/dizi/")) {
            newTvSeriesSearchResponse(title, href, TvType.TvSeries) { this.posterUrl = posterUrl }
        } else {
            newMovieSearchResponse(title, href, TvType.Movie) { this.posterUrl = posterUrl }
        }
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val mainPage = app.get(mainUrl).document
        val nonce    = Regex("""nonce: '(.*)'""").find(mainPage.html())?.groupValues?.get(1) ?: ""
        val search   = app.post(
            url     = "${mainUrl}/wp-admin/admin-ajax.php",
            headers = mapOf("X-Requested-With" to "XMLHttpRequest"),
            data    = mapOf(
                "action" to "ajax_search",
                "nonce"  to nonce,
                "search" to query
            )
        )
        val document = Jsoup.parse(JSONObject(search.text).getString("html"))

        return document.select("div.items article").mapNotNull { it.toSearchResult() }
    }

    private fun Element.toSearchResult(): SearchResponse? {
        val title     = this.selectFirst("h2")?.text() ?: return null
        val href      = fixUrlNull(this.selectFirst("a")?.attr("href")) ?: return null
        val posterUrl = fixUrlNull(this.selectFirst("img")?.attr("data-src"))

        return if (href.contains("/dizi/")) {
            newTvSeriesSearchResponse(title, href, TvType.TvSeries) { this.posterUrl = posterUrl }
        } else {
            newMovieSearchResponse(title, href, TvType.Movie) { this.posterUrl = posterUrl }
        }
    }

    override suspend fun quickSearch(query: String): List<SearchResponse> = search(query)

    override suspend fun load(url: String): LoadResponse? {
        val document = app.get(url).document

        val title           = document.selectFirst("h1")?.text()?.substringBefore(" izle")?.trim() ?: return null
        val poster          = fixUrlNull(document.selectFirst("div.poster img")?.attr("src"))
        val description     = document.selectFirst("div.wp-content p")?.text()?.trim()
        var year            = document.selectFirst("div.extra span.C a")?.text()?.trim()?.toIntOrNull()
        val tags            = document.select("div.sgeneros a").map { it.text() }
        var duration        = document.selectFirst("span.runtime")?.text()?.split(" ")?.first()?.trim()?.toIntOrNull()
        val recommendations = document.select("div.srelacionados article").mapNotNull { it.toRecommendationResult() }
        val actors          = document.select("span.valor a").map { Actor(it.text()) }
        val trailer         = Regex("""embed/(.*)\?rel""").find(document.html())?.groupValues?.get(1)?.let { "https://www.youtube.com/embed/$it" }

        if (url.contains("/dizi/")) {
            year     = document.selectFirst("a[href*='/yil/']")?.text()?.trim()?.toIntOrNull()
            duration = document.selectFirst("div#info span:containsOwn(Dakika)")?.text()?.split(" ")?.first()?.trim()?.toIntOrNull()

            val episodes = document.select("div#episodes ul.episodios li").mapNotNull {
                val epHref    = fixUrlNull(it.selectFirst("h4.episodiotitle a")?.attr("href")) ?: return@mapNotNull null
                val epName    = it.selectFirst("h4.episodiotitle a")?.ownText()?.trim() ?: return@mapNotNull null
                val epDetail  = it.selectFirst("h4.episodiotitle a")?.ownText()?.trim() ?: return@mapNotNull null
                val epSeason  = epDetail.substringBefore(". Sezon").toIntOrNull()
                val epEpisode = epDetail.split("Sezon ").last().substringBefore(". Bölüm").toIntOrNull()

                newEpisode(epHref) {
                    this.name    = epName
                    this.season  = epSeason
                    this.episode = epEpisode
                }
            }

            return newTvSeriesLoadResponse(title, url, TvType.TvSeries, episodes) {
                this.posterUrl       = poster
                this.plot            = description
                this.year            = year
                this.tags            = tags
                this.duration        = duration
                this.recommendations = recommendations
                addActors(actors)
                addTrailer(trailer)
            }
        }

        return newMovieLoadResponse(title, url, TvType.Movie, url) {
            this.posterUrl       = poster
            this.plot            = description
            this.year            = year
            this.tags            = tags
            this.duration        = duration
            this.recommendations = recommendations
            addActors(actors)
            addTrailer(trailer)
        }
    }

    private fun Element.toRecommendationResult(): SearchResponse? {
        val title     = this.selectFirst("a img")?.attr("alt") ?: return null
        val href      = fixUrlNull(this.selectFirst("a")?.attr("href")) ?: return null
        val posterUrl = fixUrlNull(this.selectFirst("a img")?.attr("data-src"))

        return if (href.contains("/dizi/")) {
            newTvSeriesSearchResponse(title, href, TvType.TvSeries) { this.posterUrl = posterUrl }
        } else {
            newMovieSearchResponse(title, href, TvType.Movie) { this.posterUrl = posterUrl }
        }
    }

    private fun sendMultipartRequest(nonce: String, postId: String, playerName: String, partKey: String, referer: String): Response {
        val formData = mapOf(
            "action"      to "get_video_url",
            "nonce"       to nonce,
            "post_id"     to postId,
            "player_name" to playerName,
            "part_key"    to partKey
        )

        // * 2026-12-15: normal form-encoded govde KANITLANDI (curl'de success:true donuyor).
        // * multipart da denenir; ikisi de gonderilir cunku site tarafi degisebiliyor.
        val requestBody = FormBody.Builder().apply {
            formData.forEach { (key, value) -> add(key, value) }
        }.build()

        val headers = mapOf(
            "Referer"          to referer,
            "X-Requested-With" to "XMLHttpRequest"
        )

        val request = Request.Builder().url("${mainUrl}/wp-admin/admin-ajax.php").post(requestBody).apply {
            headers.forEach { (key, value) -> addHeader(key, value) }
        }.build()

        val client = OkHttpClient()

        return client.newCall(request).execute()
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        Log.d("STF", "data » $data")
        val document = app.get(data).document
        val html     = document.html()

        // * 2026-12-15 CANLI OLCUM (setfilmizle.ltd, in-the-grey-2026-izle):
        // *   nav.player a          -> 0 eslesme   (ESKI YOL, artik sitede YOK)
        // *   div#playex            -> 0 eslesme   (ESKI YOL, artik sitede YOK)
        // *   div#stfPlayer[data-post-id] -> VAR
        // *   button.fsrc[data-player-name][data-part-key] -> VAR
        // *   window.STF_AJAX.nonces.video -> VAR  (data-nonce BASKA bir aksiyona ait)
        // * Eski yollar SILINMEDI; once yeni yol denenir, bulunamazsa eskiye duser.

        val stfPostId = document.selectFirst("div#stfPlayer")?.attr("data-post-id")
            ?.takeIf { it.isNotBlank() }
            ?: document.selectFirst("[data-post-id]")?.attr("data-post-id")
                ?.takeIf { it.isNotBlank() && !it.contains("event") }

        val stfNonce = Regex("""nonces:\s*\{video:\s*"([^"]+)"""")
            .find(html)?.groupValues?.get(1)
            ?: document.selectFirst("div#playex")?.attr("data-nonce")

        val stfKaynaklar = document.select("button.fsrc[data-player-name]").map { el ->
            Triple(
                el.attr("data-player-name"),
                stfPostId ?: el.attr("data-post-id"),
                el.attr("data-part-key")
            )
        }.filter { it.second.isNotBlank() }

        val eskiKaynaklar = document.select("nav.player a").map { element ->
            Triple(
                element.attr("data-player-name"),
                element.attr("data-post-id"),
                element.attr("data-part-key").takeIf { it.isNotEmpty() } ?: ""
            )
        }.filter { it.second.isNotBlank() && !it.second.contains("event") }

        val kaynaklar = if (stfKaynaklar.isNotEmpty()) stfKaynaklar else eskiKaynaklar

        kaynaklar.forEach { (name, sourceId, partKey) ->
            if (sourceId.contains("event")) return@forEach
            if (sourceId == "") return@forEach

            val nonce = stfNonce ?: ""
            val multiPart = sendMultipartRequest(nonce, sourceId, name, partKey ?: "", data)
            val sourceBody = multiPart.body.string()
            val json = runCatching { JSONObject(sourceBody) }.getOrNull() ?: return@forEach

            // * 2026-12-15: gercek yanit  data.stream.url  (ESKI yol data.url -> hep null)
            val sourceIframe = json.optJSONObject("data")?.optJSONObject("stream")
                ?.optString("url")?.takeIf { it.isNotBlank() }
                ?: json.optJSONObject("data")?.optString("url")?.takeIf { it.isNotBlank() }
                ?: return@forEach

            Log.d("STF", "iframe » $sourceIframe")

            // * Altyazilar da ayni yanitta: data.stream.subtitles[]
            runCatching {
                json.optJSONObject("data")?.optJSONObject("stream")
                    ?.optJSONArray("subtitles")?.let { dizi ->
                        for (i in 0 until dizi.length()) {
                            val altyazi = dizi.optJSONObject(i) ?: continue
                            val dosya = altyazi.optString("file")
                            if (dosya.isBlank()) continue
                            subtitleCallback.invoke(
                                SubtitleFile(altyazi.optString("label") ?: altyazi.optString("lang"), dosya)
                            )
                        }
                    }
            }

            val finalUrl = if (sourceIframe.contains("setplay")) {
                sourceIframe
            } else {
                if (!partKey.isNullOrEmpty()) "$sourceIframe?partKey=$partKey" else sourceIframe
            }

            loadExtractor(finalUrl, "$mainUrl/", subtitleCallback, callback)
        }

        return true
    }
}
