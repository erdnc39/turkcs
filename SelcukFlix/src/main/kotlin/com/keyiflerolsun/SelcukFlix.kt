package com.keyiflerolsun

import android.util.Base64
import android.util.Log
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.network.CloudflareKiller
import com.lagradost.cloudstream3.utils.*
import okhttp3.Interceptor
import okhttp3.Response
import org.jsoup.Jsoup
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import java.security.MessageDigest

private const val PRIVATE_AES_KEY = "9bYMCNQiWsXIYFWYAu7EkdsSbmGBTyUI"
private val jacksonMapper = ObjectMapper()

class SelcukFlix : MainAPI() {
    // * 2026-10-11: selcukflix.com ag katmaninda SNI ile engellendi -> calisan adres selcukflix.app (kalip dogrulandi: __NEXT_DATA__ + /film/ /dizi/ linkleri)
    override var mainUrl              = "https://selcukflix.app"
    override var name                 = "SelcukFlix"
    override val hasMainPage          = true
    override var lang                 = "tr"
    override val hasQuickSearch       = false
    override val hasDownloadSupport   = true
    override val supportedTypes       = setOf(TvType.Movie, TvType.TvSeries)

    override var sequentialMainPage            = true
    override var sequentialMainPageDelay       = 50L
    override var sequentialMainPageScrollDelay = 50L

    private val cloudflareKiller by lazy { CloudflareKiller() }
    private val interceptor      by lazy { CloudflareInterceptor(cloudflareKiller) }

    class CloudflareInterceptor(private val cloudflareKiller: CloudflareKiller) : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val request  = chain.request()
            val response = chain.proceed(request)
            val doc      = Jsoup.parse(response.peekBody(10 * 1024).string())
            if (response.code == 503
                || doc.html().contains("Just a moment")
                || doc.html().contains("verifying")
                || doc.selectFirst("meta[name='cloudflare']") != null
            ) {
                return cloudflareKiller.intercept(chain)
            }
            return response
        }
    }

    override val mainPage = mainPageOf(
        "$mainUrl/film-izle"    to "Yeni Eklenen Filmler",
        //"$mainUrl/seri-filmler" to "Seri Filmler",
        "$mainUrl/dizi-izle"    to "Yeni Diziler",
    )

    private fun decryptAES(encryptedData: String): String? {
        if (encryptedData.isBlank()) return null
        return try {
            val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
            val bytes  = PRIVATE_AES_KEY.toByteArray(Charsets.UTF_8)
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(bytes, "AES"), IvParameterSpec(ByteArray(16)))
            String(cipher.doFinal(Base64.decode(encryptedData, 0)), Charsets.UTF_8)
        } catch (_: Exception) { null }
    }

    private fun decodeSecureData(secureData: String): String? {
        return if (secureData.startsWith("eyJ")) {
            try { String(Base64.decode(secureData, 0), Charsets.UTF_8) } catch (_: Exception) { null }
        } else {
            decryptAES(secureData)
        }
    }

    private fun extractSecureData(html: String): String? {
        return try {
            val doc    = Jsoup.parse(html)
            val script = doc.selectFirst("script#__NEXT_DATA__")?.data() ?: return null
            val root   = jacksonMapper.readTree(script)
            root?.get("props")?.get("pageProps")?.get("secureData")?.asText()
        } catch (_: Exception) { null }
    }

    // ---------------------------------------------------------------------------
    // 2026-12-16: SELCUKFLIX NEXT.JS (APP ROUTER) YENI ZINCIRI
    //   Site eski __NEXT_DATA__/secureData/RelatedResults yapisindan Next.js
    //   app-router'a gecmis. Eski loadLinks bu yuzden hep false donuyordu.
    //
    //   Sayfada self.__next_f.push([1,"..."]) flight chunk'lari var; birlestirilince
    //   JSON icinde  "player":{"enc":{"ciphertext","iv","salt"},"k":"<32 char>"}  bulunur.
    //   Decrypt: PBKDF2-HMAC-SHA512, 999 iterasyon, salt=hex -> 32B AES-256-CBC,
    //            iv=hex; sonuc:  //four.pichive.online/iframe.php?v=<hex>
    //   iframe:  window.NP_CONFIG icinde sources[0].master = .../nm.php?v=<token>
    //            ve gate={"n":"<12>","b":12}
    //   NP_GATE: window.NP_GATE=function(n, sha256fn){ var SALT=String.fromCharCode(...);
    //            for(p=0;;p++){ var a=p.toString(36); if((sha256(a+"|"+SALT+"|"+n)[0]&4095)==0) return a } }
    //            master URL'sine "&p="+a eklenir. -> master 200 (#EXTM3U)
    //   Kanit (2026-12-16): varyant EXTINF=696, segment 524288 B, ilk bayt 0x47 MPEG-TS.
    // ---------------------------------------------------------------------------
    private fun nextFlight(html: String): String {
        val sb = StringBuilder()
        val rx = Regex("""self\.__next_f\.push\(\[1,"((?:[^"\\]|\\.)*)"\]\)""")
        rx.findAll(html).forEach { m ->
            val ham = m.groupValues[1]
            try {
                val unescaped = jacksonMapper.readValue("\"$ham\"", String::class.java)
                sb.append(unescaped)
            } catch (_: Exception) {
                sb.append(ham)
            }
        }
        return sb.toString()
    }

    private fun pbkdf2Decrypt(ciphertext: String, ivHex: String, saltHex: String, k: String): String? {
        return try {
            val ct = Base64.decode(ciphertext, Base64.DEFAULT)
            val iv = hexToBytes(ivHex)
            val salt = hexToBytes(saltHex)
            val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA512")
            val spec = PBEKeySpec(k.toCharArray(), salt, 999, 256)
            val keyBytes = factory.generateSecret(spec).encoded
            val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(keyBytes, "AES"), IvParameterSpec(iv))
            String(cipher.doFinal(ct), Charsets.UTF_8)
        } catch (_: Exception) { null }
    }

    private fun hexToBytes(hex: String): ByteArray {
        val clean = hex.trim()
        val out = ByteArray(clean.length / 2)
        for (i in out.indices) {
            out[i] = clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
        return out
    }

    private fun sha256FirstWord(data: String): Int {
        val d = MessageDigest.getInstance("SHA-256").digest(data.toByteArray(Charsets.UTF_8))
        return ((d[0].toInt() and 0xFF) shl 24) or
                ((d[1].toInt() and 0xFF) shl 16) or
                ((d[2].toInt() and 0xFF) shl 8) or
                (d[3].toInt() and 0xFF)
    }

    private fun base36(n: Long): String {
        if (n == 0L) return "0"
        val digits = "0123456789abcdefghijklmnopqrstuvwxyz"
        val sb = StringBuilder()
        var x = n
        while (x > 0) { sb.append(digits[(x % 36).toInt()]); x /= 36 }
        return sb.reverse().toString()
    }

    /** NP_GATE: SALT iframe HTML'inde String.fromCharCode(...) olarak gelir. */
    private fun solveGate(n: String, sabit: String): String {
        var p = 0L
        while (true) {
            val a = base36(p)
            val u = sha256FirstWord("$a|$sabit|$n")
            if ((u and 4095) == 0) return a
            p++
            if (p > 50_000_000L) return ""
        }
    }

    private fun fixPosterUrl(raw: String?): String? {
        if (raw.isNullOrBlank() || raw == "null") return null
        var url = raw
            .replace("images-macellan-online.cdn.ampproject.org/i/s/", "")
        url = Regex("file\\.[\\w.]+/").replace(url, "file.macellan.online/")
        url = Regex("images\\.[\\w.]+/").replace(url, "images.macellan.online/")
        url = url.replace("/f/f/", "/630/910/")
        return fixUrlNull(url)
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val data  = request.data
        val items = mutableListOf<SearchResponse>()

        val url = if (page > 1) "$data?page=$page" else data
        val doc = app.get(url, interceptor = interceptor).document

        val isSeries = data.contains("/dizi-izle") || data.contains("/dizi/")
        val isMovie  = data.contains("/film-izle") || data.contains("/film/")
        val isSeri   = data.contains("/seri-filmler")

        val cardSelector = when {
            isSeries -> "a[href*=/dizi/]"
            isMovie  -> "a[href*=/film/]"
            isSeri   -> "a[href*=/film/], a[href*=/seri-filmler/]"
            else     -> "a[href*=/film/], a[href*=/dizi/]"
        }

        doc.select(cardSelector).forEach { el ->
            val href  = fixUrlNull(el.attr("href")) ?: return@forEach
            if (href == "$mainUrl/film-izle"
                || href == "$mainUrl/dizi-izle"
                || href == "$mainUrl/seri-filmler") return@forEach

            val img   = el.selectFirst("img")
            val title = el.selectFirst("h2,h3")?.text()
                ?: img?.attr("alt")?.replace(Regex("\\d+\\.\\s*(Sezon|Bölüm)|izle", RegexOption.IGNORE_CASE), "")?.trim()
                ?: return@forEach
            if (title.isBlank()) return@forEach

            val poster = fixPosterUrl(
                img?.attr("data-src")?.takeIf { it.isNotBlank() } ?: img?.attr("src")
            )

            if (href.contains("/dizi/")) {
                items.add(newTvSeriesSearchResponse(title, href.substringBefore("/sezon"), TvType.TvSeries) { posterUrl = poster })
            } else {
                items.add(newMovieSearchResponse(title, href, TvType.Movie) { posterUrl = poster })
            }
        }

        return newHomePageResponse(request.name, items.distinctBy { it.url }, hasNext = items.isNotEmpty())
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val results = mutableListOf<SearchResponse>()

        try {
            val searchUrl = "$mainUrl/api/bg/searchcontent?searchterm=$query"
            val response  = app.post(
                url         = searchUrl,
                headers     = mapOf(
                    "User-Agent"       to "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:137.0) Gecko/20100101 Firefox/137.0",
                    "Accept"           to "application/json, text/plain, */*",
                    "Accept-Language"  to "en-US,en;q=0.5",
                    "X-Requested-With" to "XMLHttpRequest",
                    "Sec-Fetch-Site"   to "same-origin",
                    "Sec-Fetch-Mode"   to "cors",
                    "Sec-Fetch-Dest"   to "empty",
                    "Referer"          to "$mainUrl/"
                ),
                referer     = "$mainUrl/",
                interceptor = interceptor
            ).text

            val encryptedData = jacksonMapper.readTree(response)?.get("response")?.asText()
            if (!encryptedData.isNullOrBlank()) {
                val decoded = decryptAES(encryptedData)
                if (decoded != null) {
                    val json: JsonNode = jacksonMapper.readTree(decoded)
                    json.get("result")?.forEach { item: JsonNode ->
                        val title  = item.get("object_name")?.asText() ?: return@forEach
                        val slug   = item.get("used_slug")?.asText() ?: return@forEach
                        val poster = fixPosterUrl(item.get("object_poster_url")?.asText())
                        val type   = item.get("type")?.asText() ?: ""
                        val href   = fixUrl(slug)
                        if (!href.contains("/seri-filmler/")) {
                            if (type == "Movies") {
                                results.add(newMovieSearchResponse(title, href, TvType.Movie) { posterUrl = poster })
                            } else {
                                results.add(newTvSeriesSearchResponse(title, href, TvType.TvSeries) { posterUrl = poster })
                            }
                        }
                    }
                }
            }
        } catch (_: Exception) {}

        if (results.isEmpty()) {
            try {
                val doc = app.get("$mainUrl/arama?q=$query", interceptor = interceptor).document
                doc.select("a[href^=/film/], a[href^=/dizi/]").forEach { el ->
                    val href  = fixUrlNull(el.attr("href")) ?: return@forEach
                    if (href == "$mainUrl/film-izle" || href == "$mainUrl/dizi-izle") return@forEach
                    val img   = el.selectFirst("img")
                    val title = el.selectFirst("h2,h3")?.text()
                        ?: img?.attr("alt")?.replace(" izle", "")?.trim()
                        ?: return@forEach
                    val poster = fixPosterUrl(img?.attr("data-src")?.takeIf { it.isNotBlank() } ?: img?.attr("src"))
                    if (href.contains("/dizi/")) {
                        results.add(newTvSeriesSearchResponse(title, href.substringBefore("/sezon"), TvType.TvSeries) { posterUrl = poster })
                    } else {
                        results.add(newMovieSearchResponse(title, href, TvType.Movie) { posterUrl = poster })
                    }
                }
            } catch (_: Exception) {}
        }

        return results.distinctBy { it.url }
    }

    override suspend fun load(url: String): LoadResponse {
        val html     = app.get(url, interceptor = interceptor).text
        val isSeries = url.contains("/dizi/")

        var title       = Jsoup.parse(html).selectFirst("h1")?.text() ?: ""
        var poster      : String? = null
        var bgPoster    : String? = null
        var description : String? = null
        var year        : Int?    = null
        var tags        : List<String>? = null
        val episodes    = mutableListOf<Episode>()

        val secureDataRaw = extractSecureData(html)
        if (secureDataRaw != null) {
            val jsonText = decodeSecureData(secureDataRaw)
            if (jsonText != null) {
                try {
                    val json: JsonNode = jacksonMapper.readTree(jsonText)

                    val item: JsonNode? = json.get("contentItem")
                    if (item != null) {
                        val origTitle = item.get("original_title")?.asText()
                        if (!origTitle.isNullOrBlank() && origTitle != "null" && title.isBlank()) title = origTitle

                        val pUrl = item.get("poster_url")?.asText()
                        if (!pUrl.isNullOrBlank() && pUrl != "null") poster = pUrl

                        val bUrl = item.get("back_url")?.asText()
                        if (!bUrl.isNullOrBlank() && bUrl != "null") bgPoster = bUrl

                        val desc = item.get("description")?.asText()
                        if (!desc.isNullOrBlank() && desc != "null") {
                            description = desc.replace("\\n", "\n").replace("\\r", "").replace("\\", "")
                        }

                        val yearNode = item.get("release_year")
                        if (yearNode != null && !yearNode.isNull) year = yearNode.asInt().takeIf { it > 0 }

                        val cats = item.get("categories")?.asText()
                        if (!cats.isNullOrBlank() && cats != "null") {
                            tags = cats.split(",").map { it.trim() }.filter { it.isNotBlank() }
                        }
                    }

                    if (isSeries) {
                        val seasons: JsonNode? = json.get("RelatedResults")
                            ?.get("getSerieSeasonAndEpisodes")
                            ?.get("result")
                        seasons?.forEach { season: JsonNode ->
                            val sNum = season.get("season_no")?.asInt() ?: return@forEach
                            season.get("episodes")?.forEach { ep: JsonNode ->
                                val eNum   = ep.get("episode_no")?.asInt() ?: return@forEach
                                val epText = ep.get("episode_text")?.asText()?.takeIf { it.isNotBlank() } ?: "Bölüm $eNum"
                                val epSlug = ep.get("used_slug")?.asText() ?: return@forEach
                                val epUrl  = fixUrl(epSlug)
                                episodes.add(newEpisode(epUrl) {
                                    this.name    = epText
                                    this.season  = sNum
                                    this.episode = eNum
                                })
                            }
                        }
                    }
                } catch (_: Exception) {}
            }
        }

        poster   = fixPosterUrl(poster)
        bgPoster = fixPosterUrl(bgPoster)

        if (isSeries && episodes.isEmpty()) {
            Jsoup.parse(html).select("a[href*=/sezon]").forEach { link ->
                val epUrl  = fixUrlNull(link.attr("href")) ?: return@forEach
                val epTxt  = link.text().takeIf { it.isNotEmpty() }
                    ?: link.selectFirst("h2,h3,span")?.text() ?: "Bölüm"
                val sMatch = Regex("/sezon-([0-9]+)").find(epUrl)
                val eMatch = Regex("/bolum-([0-9]+)").find(epUrl)
                val sNum   = sMatch?.groupValues?.get(1)?.toIntOrNull() ?: return@forEach
                val eNum   = eMatch?.groupValues?.get(1)?.toIntOrNull() ?: return@forEach
                episodes.add(newEpisode(epUrl) {
                    this.name    = epTxt
                    this.season  = sNum
                    this.episode = eNum
                })
            }
        }

        return if (isSeries) {
            newTvSeriesLoadResponse(title, url, TvType.TvSeries, episodes.distinctBy { it.data }) {
                posterUrl           = poster
                backgroundPosterUrl = bgPoster ?: poster
                plot                = description
                this.year           = year
                this.tags           = tags
            }
        } else {
            newMovieLoadResponse(title, url, TvType.Movie, url) {
                posterUrl           = poster
                backgroundPosterUrl = bgPoster ?: poster
                plot                = description
                this.year           = year
                this.tags           = tags
            }
        }
    }

    override suspend fun loadLinks(
        data             : String,
        isCasting        : Boolean,
        subtitleCallback : (SubtitleFile) -> Unit,
        callback         : (ExtractorLink) -> Unit
    ): Boolean {
        val html = app.get(data, interceptor = interceptor).text

        // * 2026-12-16: ONCE YENI NEXT.JS ZINCIRI (eski secureData yok, 0 eslesme).
        if (linklerNext(html, data, subtitleCallback, callback)) return true

        val secureDataRaw = extractSecureData(html) ?: return false
        val jsonText      = decodeSecureData(secureDataRaw) ?: return false
        val json: JsonNode = try { jacksonMapper.readTree(jsonText) } catch (_: Exception) { return false }
        val related: JsonNode = json.get("RelatedResults") ?: return false

        val sourceContent: String? = if (data.contains("/dizi/") || data.contains("/bolum-")) {
            related.get("getEpisodeSources")
                ?.get("result")
                ?.get(0)
                ?.get("source_content")
                ?.asText()
        } else {
            var content: String? = null

            val firstPartId = related.get("getMoviePartsById")
                ?.get("result")?.get(0)?.get("id")?.asInt()

            if (firstPartId != null) {
                content = related.get("getMoviePartSourcesById_$firstPartId")
                    ?.get("result")?.get(0)?.get("source_content")?.asText()
            }
            if (content.isNullOrBlank()) {
                content = related.get("getMoviePartSourcesById")
                    ?.get("result")?.get(0)?.get("source_content")?.asText()
            }
            content
        }

        if (sourceContent.isNullOrBlank()) return false

        val iframeEl  = Jsoup.parse(sourceContent).selectFirst("iframe")
        val iframeUrl = iframeEl?.attr("src") ?: return false
        var finalUrl  = fixUrlNull(iframeUrl) ?: return false

        finalUrl = finalUrl
            .replace("sn.dplayer74.site", "sn.hotlinger.com")
            .replace("sn.dplayer82.site", "sn.hotlinger.com")
            .replace("sn.dplayer.site",   "sn.hotlinger.com")

        loadExtractor(finalUrl, data, subtitleCallback, callback)
        return true
    }

    /** 2026-12-16: Next.js flight -> enc decrypt -> pichive iframe -> gate -> master. */
    private suspend fun linklerNext(
        html: String,
        sayfaUrl: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        return try {
            val ham = nextFlight(html)
            if (!ham.contains("\"enc\"")) return false

            val encCt = Regex(""""ciphertext"\s*:\s*"([^"]+)"""").find(ham)?.groupValues?.get(1) ?: return false
            val encIv = Regex(""""iv"\s*:\s*"([^"]+)"""").find(ham)?.groupValues?.get(1) ?: return false
            val encSalt = Regex(""""salt"\s*:\s*"([^"]+)"""").find(ham)?.groupValues?.get(1) ?: return false
            val k = Regex(""""k"\s*:\s*"([^"]+)"""").find(ham)?.groupValues?.get(1) ?: return false

            val duz = pbkdf2Decrypt(encCt, encIv, encSalt, k) ?: return false
            var iframe = duz.trim()
            if (iframe.startsWith("//")) iframe = "https:$iframe"
            if (!iframe.startsWith("http")) iframe = fixUrl(iframe)

            val iframeHtml = app.get(iframe, headers = mapOf("Referer" to mainUrl + "/")).text
            val masterBase = Regex(""""master"\s*:\s*"([^"]+)"""").find(iframeHtml)?.groupValues?.get(1) ?: return false
            val gateN = Regex(""""gate"\s*:\s*\{\s*"n"\s*:\s*"([^"]+)"""").find(iframeHtml)?.groupValues?.get(1) ?: return false

            // NP_GATE sabiti: window.NP_GATE=function(...){var X=String.fromCharCode(52,81,...);
            // * 2026-12-17: kural degisti (base10, word[7], n:sabit:p). Sabit cozucu yerine
            // * kural iframe HTML'indeki NP_GATE kodundan parse edilir.
            val p = npGateCoz(iframeHtml, gateN)
            val master = if (p.isNotEmpty()) "$masterBase&p=$p" else masterBase

            // * 2026-12-21: enc bazen pichive yerine sn.hotlinger.com iframe'i veriyor
            // * (29 filmden 2'si: parayi-bulduk, kara-murat-olum-emri). NP_GATE ayni,
            // * ama master/varyant/segment yalniz KENDI origin'inin Referer'i ile 200
            // * (four.pichive.online referer'i hotlinger'da 404). Origin iframe URL'sinden
            // * alinir; pichive icin deger eskisiyle ayni kalir.
            val iframeOrigin = Regex("""^https?://[^/]+""").find(iframe)?.value ?: "https://four.pichive.online"

            callback.invoke(
                newExtractorLink(
                    source = this.name,
                    name   = "${this.name} (pichive)",
                    url    = master,
                    type   = ExtractorLinkType.M3U8
                ) {
                    this.referer = "$iframeOrigin/"
                    this.headers = mapOf(
                        "Referer" to "$iframeOrigin/",
                        "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
                    )
                    quality = Qualities.Unknown.value
                }
            )
            Log.d("SLX", "pichive master: $master (p=$p)")
            true
        } catch (e: Exception) {
            Log.e("SLX", "next zinciri hata: ${e.message}")
            false
        }
    }

    // ---------------------------------------------------------------------------
    // 2026-12-17: NP_GATE KURALI SITENIN KENDI KODUNDAN OKUNUR (sabit yazilmaz!).
    //   pichive iframe HTML'inde:  window.NP_GATE=function(_gq,_npu){var _cgwb=
    //     String.fromCharCode(55,66,...); for(...){ var _eah=_wc.toString(10);
    //     if((_npu(_gq+':'+_cgwb+':'+_eah)[7]&4095)===0) return _eah; } }
    //   Kural degisebiliyor (12-16: base36, ilk kelime, p|sabit|n; 12-17: base10,
    //   8. kelime, n:sabit:p). Bu yuzden: ifade sirasi, kelime indeksi, taban,
    //   sabit ve dongu degiskeni HTML'den parse edilir.
    // ---------------------------------------------------------------------------
    private fun npGateKural(iframeHtml: String): Map<String, Any>? {
        val tamFn = Regex("""NP_GATE\s*=\s*function\((\w+),(\w+)\)\s*\{(.*?)\}\s*;""")
            .find(iframeHtml) ?: return null
        val nParam = tamFn.groupValues[1]      // orn. _gq / _an
        val kod = tamFn.groupValues[3]
        // sabit degisken adi: var _cgwb=String.fromCharCode(...)
        val sabitVar = Regex("""(?:^|[;{])var\s+(\w+)\s*=\s*String\.fromCharCode""").find(kod)?.groupValues?.get(1) ?: ""
        val n = Regex(""""gate"\s*:\s*\{\s*"n"\s*:\s*"([^"]+)"""").find(iframeHtml)?.groupValues?.get(1)
            ?: return null
        val sabit = Regex("""fromCharCode\(([\d,\s]+)\)""").find(kod)?.groupValues?.get(1)
            ?.split(",")?.map { it.trim().toInt().toChar() }?.joinToString("") ?: ""
        if (sabit.isEmpty()) return null
        // vector: (_npu(IFADE)[KELIME]&4095)  — IFADE icinde tirnakli ':' var.
        // Regex: once tam cagri (_npu(...))[n] yakalanir, sonra ic arguman cikarilir.
        // * 2026-12-17 gece: kural yine degisti — esik iki bicimde gelebiliyor:
        // *   [K] & 4095  (eski)   veya   [K] >>> 20   (yeni, ayni "ust 12 bit sifir")
        // *   orn: if((_rwl(_ul+':'+_banz+':'+_njs)[2]>>>20)===0)return _njs;
        val tam = Regex("""\((\w+\([^()]*\))\[(\d+)\]\s*(?:&\s*4095|>>>\s*20)""").find(kod) ?: return null
        val cagri = tam.groupValues[1]
        val kelime = tam.groupValues[2].toIntOrNull() ?: return null
        val ustBit = kod.contains(">>>")
        val ifade = cagri.substring(cagri.indexOf('(') + 1, cagri.lastIndexOf(')'))
        val taban = if (kod.contains("toString(36)")) 36 else 10
        // dongu degiskeni: for(var _wc=0; _wc<1e8; _wc++){ var _eah=_wc.toString(..
        val dongu = Regex("""for\(var\s+(\w+)\s*=\s*0;.*?\{var\s+(\w+)\s*=\s*\1\.toString""")
            .find(kod)
        val pDegisken = dongu?.groupValues?.get(2) ?: "p"
        // parca sirasi: dongu degiskeni ile n/sabit sirasini belirle
        val parcalar = ifade.split("+").map { it.trim() }
        return mapOf(
            "sabit" to sabit, "kelime" to kelime, "taban" to taban,
            "parcalar" to parcalar, "pDegisken" to pDegisken,
            "nParam" to nParam, "sabitVar" to sabitVar, "ustBit" to ustBit
        )
    }

    private fun npGateCoz(iframeHtml: String, gateN: String): String {
        val kural = npGateKural(iframeHtml) ?: return ""
        val n = gateN
        val sabit = kural["sabit"] as String
        val kelime = kural["kelime"] as Int
        val taban = kural["taban"] as Int
        val parcalar = kural["parcalar"] as List<*>
        val pDegisken = kural["pDegisken"] as String
        val nParam = kural["nParam"] as String
        val sabitVar = kural["sabitVar"] as String
        val ustBit = kural["ustBit"] as Boolean
        var p = 0L
        while (p < 100_000_000L) {
            val ps = if (taban == 36) base36(p) else p.toString()
            val sb = StringBuilder()
            for (parca in parcalar) {
                val s = parca.toString()
                when {
                    s == nParam -> sb.append(n)
                    s == sabitVar -> sb.append(sabit)
                    s == pDegisken -> sb.append(ps)
                    s.contains("\"") || s.contains("'") || s.contains(":") || s.contains("|") -> sb.append(s.trim('"', '\''))
                    else -> sb.append(sabit)
                }
            }
            val d = MessageDigest.getInstance("SHA-256").digest(sb.toString().toByteArray(Charsets.UTF_8))
            val off = kelime * 4
            if (off + 4 <= d.size) {
                val w = ((d[off].toInt() and 0xFF) shl 24) or ((d[off + 1].toInt() and 0xFF) shl 16) or
                        ((d[off + 2].toInt() and 0xFF) shl 8) or (d[off + 3].toInt() and 0xFF)
                val sifir = if (ustBit) (w ushr 20) == 0 else (w and 4095) == 0
                if (sifir) return ps
            }
            p++
        }
        return ""
    }
}
