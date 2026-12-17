// ! Bu araç @keyiflerolsun tarafından | @KekikAkademi için yazılmıştır.

package com.keyiflerolsun

import android.util.Log
import android.util.Base64
import org.jsoup.nodes.Element
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import com.lagradost.cloudstream3.newAudioFile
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

        val stfNonce = Regex("""nonces:\s*\{\s*video:\s*"([^"]+)"""")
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

            // * 2026-12-17: setplay.skin -> fastplay.mom zinciri KANITLANDI:
            // *   setplay HTML: SPG.cerceve("b2","<b64>","<b64>") XOR -> fastplay URL
            // *   fastplay HTML: SPG_A{sp,spT} + STF_KOPRU.src = /manifests/<id>/master.txt?verify=..
            // *   master/varyant istekleri x-sp header'i ister:
            // *     (spT+gecenSn).<rand36>.<fnv1a(sp+"|"+n+"|"+rand)>
            // *   (x-sp yoksa master/varyant 404 donuyor.)
            // *   segment: srv.*.cfd/.../seg_000.png -> 0x47 MPEG-TS (327680 B kanit).
            // * Eski loadExtractor yolu SILINMEDI; yeni yol basarisiz olursa eskiye duser.
            val yeniBasarili = setplayFastplayCoz(
                setplayUrl = finalUrl,
                referer    = data,
                subtitles  = subtitleCallback,
                callback   = callback
            )
            if (!yeniBasarili) {
                loadExtractor(finalUrl, "$mainUrl/", subtitleCallback, callback)
            }
        }

        return true
    }

    // ---------------------------------------------------------------------------
    // 2026-12-17: SETPLAY -> FASTPLAY ZINCIRI
    // ---------------------------------------------------------------------------
    private fun b64(urlSafe: String): ByteArray {
        val temiz = urlSafe.replace("\\/", "/")
            .replace('-', '+').replace('_', '/')
        val pad = (4 - temiz.length % 4) % 4
        return Base64.decode(temiz + "=".repeat(pad), Base64.DEFAULT)
    }

    /** SPG.cerceve("b2","<b64>","<b64>") -> XOR -> ilk parca (fastplay URL). */
    private fun setplayXor(html: String): String? {
        val m = Regex("""SPG\.cerceve\("b2"\s*,\s*"((?:[^"\\]|\\.)*)"\s*,\s*"((?:[^"\\]|\\.)*)"\)""").find(html)
            ?: return null
        return try {
            val a = b64(m.groupValues[1])
            val b = b64(m.groupValues[2])
            if (b.isEmpty()) return null
            val sb = StringBuilder()
            for (i in a.indices) sb.append(((a[i].toInt() and 0xFF) xor (b[i % b.size].toInt() and 0xFF)).toChar())
            sb.toString().split("|").firstOrNull()
        } catch (_: Exception) { null }
    }

    private fun fnv1aHex(s: String): String {
        var h = 2166136261L
        for (ch in s) {
            h = h xor ch.code.toLong()
            h = (h * 16777619L) and 0xFFFFFFFFL
        }
        return java.lang.Long.toHexString(h)
    }

    private fun rand36(): String {
        val x = (2176782336L * Math.random()).toLong()
        if (x == 0L) return "0"
        val d = "0123456789abcdefghijklmnopqrstuvwxyz"
        val sb = StringBuilder()
        var v = x
        while (v > 0) { sb.append(d[(v % 36).toInt()]); v /= 36 }
        return sb.reverse().toString()
    }

    private fun xSp(sp: String, spT: Long): String {
        // * 2026-12-17: n = spT + (sayfa acilisindan beri gecen sn) == simdiki unix sn.
        val n = System.currentTimeMillis() / 1000L
        val r = rand36()
        return "$n.$r.${fnv1aHex("$sp|$n|$r")}"
    }

    private suspend fun setplayFastplayCoz(
        setplayUrl: String,
        referer: String,
        subtitles: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        return try {
            val istemci = OkHttpClient()
            fun get(url: String, ref: String, xsp: String? = null): Pair<Int, String> {
                val b = Request.Builder().url(url).get().apply {
                    addHeader("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/158.0.0.0 Safari/537.36")
                    addHeader("Accept-Language", "tr-TR")
                    addHeader("Accept", "*/*")
                    addHeader("Referer", ref)
                    if (xsp != null) addHeader("x-sp", xsp)
                }.build()
                istemci.newCall(b).execute().use { return it.code to it.body?.string().orEmpty() }
            }

            val (setplayKod, setplayHtml) = get(setplayUrl, referer)
            if (setplayKod >= 400) return false
            val fastUrl = setplayXor(setplayHtml) ?: return false
            val (fastKod, fastHtml) = get(fastUrl, "https://setplay.skin/")
            if (fastKod >= 400) return false

            val sp = Regex(""""sp"\s*:\s*"([^"]*)"""").find(fastHtml)?.groupValues?.get(1) ?: ""
            val spT = Regex(""""spT"\s*:\s*(\d+)""").find(fastHtml)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
            val masterSrc = Regex("""STF_KOPRU\s*=\s*\{\s*src:\s*"([^"]+)"""").find(fastHtml)?.groupValues?.get(1)
                ?: return false
            val master = if (masterSrc.startsWith("http")) masterSrc else "https://fastplay.mom${masterSrc}"
            val (masterKod, masterText) = get(master, "https://fastplay.mom/", xSp(sp, spT))
            if (masterKod >= 400 || !masterText.contains("#EXTM3U")) return false

            // * x-sp TEK KULLANIMLIK: master ve varyant ayni x-sp ile 404 veriyor.
            // * Bu yuzden MASTER'i burada cozup VARYANT URL'sini linke veriyoruz:
            // *   oyuncu varyanti BIR kez ceker (headers'ta taze x-sp) -> segment listesi
            // *   srv.*.cfd/.../seg_NNN.png (yalnizca Referer ister, x-sp YOK).
            val satirlar = masterText.lines().map { it.trim() }.filter { it.isNotEmpty() }
            val videoVariant = satirlar.firstOrNull { !it.startsWith("#") } ?: return false
            val audioUri = Regex("""#EXT-X-MEDIA:TYPE=AUDIO[^\n]*?LANGUAGE="tur"[^\n]*?URI="([^"]+)"""").find(masterText)?.groupValues?.get(1)
                ?: Regex("""#EXT-X-MEDIA:TYPE=AUDIO[^\n]*?URI="([^"]+)"""").find(masterText)?.groupValues?.get(1)
            val audioHeaders = mapOf(
                "Referer" to "https://fastplay.mom/",
                "Accept" to "*/*",
                "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/158.0.0.0 Safari/537.36"
            )
            val audioTracks = if (audioUri != null) {
                listOf(newAudioFile(audioUri) {
                    headers = audioHeaders + mapOf("x-sp" to xSp(sp, spT))
                })
            } else emptyList()

            val videoHeaders = mapOf(
                "Referer" to "https://fastplay.mom/",
                "Accept" to "*/*",
                "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/158.0.0.0 Safari/537.36",
                "x-sp" to xSp(sp, spT)
            )
            callback.invoke(
                newExtractorLink(
                    source = this.name,
                    name   = "${this.name} (fastplay)",
                    url    = videoVariant,
                    type   = ExtractorLinkType.M3U8
                ) {
                    this.referer = "https://fastplay.mom/"
                    this.headers = videoHeaders
                    this.audioTracks = audioTracks
                    quality = Qualities.Unknown.value
                }
            )
            Log.d("STF", "fastplay varyant » ${videoVariant.take(140)} | audio: ${audioUri?.take(60)}")
            true
        } catch (e: Exception) {
            Log.e("STF", "setplay/fastplay hata: ${e.message}")
            false
        }
    }
}
