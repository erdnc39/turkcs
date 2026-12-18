package com.keyiflerolsun

import android.util.Log
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.LoadResponse.Companion.addActors
import com.lagradost.cloudstream3.network.CloudflareKiller
import com.lagradost.cloudstream3.utils.*
import okhttp3.Interceptor
import okhttp3.Response
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.security.MessageDigest

private val dizillaMapper = ObjectMapper()

/**
 * 2026-12-16: DIZILLA YENI ADRES + YENI TASARIM (dizilla.now -> dizilla.la)
 *
 * Kanit (2026-12-16, dokuzilla.la/nine-to-six-1-sezon-7-bolum):
 *   Next.js app-router (self.__next_f flight; __NEXT_DATA__ YOK)
 *   -> flight JSON'inda  "sources":[{"src":"https://four.pichive.online/iframe.php?v=...","quality":"1080P",...}]
 *   -> pichive NP_CONFIG: sources[0].master (nm.php?v=<token>) + gate{n,b} + NP_GATE sabiti
 *   -> NP_GATE: p=base36; sha256(p+"|"+SABIT+"|"+n) ilk 32-bit & 4095 == 0; master+"&p="+p
 *   -> master 200 #EXTM3U -> varyant 200 (EXTINF=347) -> ilk segment 524288 B,
 *      ilk 8 bayt 47 40 11 10 00 42 f0 25 = GERCEK MPEG-TS. (0x47)
 *
 * Eski tasarim (dizilla.now) __NEXT_DATA__ + AES secureData + div.poster... kullaniyordu;
 * yeni sitede hepsi 0 eslesme. JSON-LD (TVSeries / TVSeason / TVEpisode) episode listesini tasir.
 */
class Dizilla : MainAPI() {
    override var mainUrl              = "https://dizilla.la"
    override var name                 = "Dizilla"
    override val hasMainPage          = true
    override var lang                 = "tr"
    override val hasQuickSearch       = true
    override val supportedTypes       = setOf(TvType.TvSeries)

    override var sequentialMainPage            = true
    override var sequentialMainPageDelay       = 100L
    override var sequentialMainPageScrollDelay = 100L

    private val cloudflareKiller by lazy { CloudflareKiller() }
    private val interceptor      by lazy { CloudflareInterceptor(cloudflareKiller) }

    private val masaustuUa =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    private val headers = mapOf("User-Agent" to masaustuUa)

    class CloudflareInterceptor(private val cloudflareKiller: CloudflareKiller) : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val request  = chain.request()
            val response = chain.proceed(request)
            val doc      = Jsoup.parse(response.peekBody(1024 * 1024).string())
            if (doc.html().contains("verifying") || doc.html().contains("Just a moment")) {
                return cloudflareKiller.intercept(chain)
            }
            return response
        }
    }

    override val mainPage = mainPageOf(
        "$mainUrl/tum-bolumler" to "Yeni Eklenen Bölümler",
        "$mainUrl/arsiv"        to "Yeni Eklenen Diziler",
        "$mainUrl/"             to "Anasayfa"
    )

    /** 2026-12-16: flight chunk'larini birlestir (Next.js app router). */
    private fun flight(html: String): String {
        val sb = StringBuilder()
        Regex("""self\.__next_f\.push\(\[1,"((?:[^"\\]|\\.)*)"\]\)""").findAll(html).forEach { m ->
            val ham = m.groupValues[1]
            try {
                sb.append(dizillaMapper.readValue("\"$ham\"", String::class.java))
            } catch (_: Exception) {
                sb.append(ham)
            }
        }
        return sb.toString()
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val url = if (page > 1) {
            val ayir = if (request.data.contains("?")) "&" else "?"
            "${request.data}${ayir}page=$page"
        } else request.data
        val doc = app.get(url, headers = headers, interceptor = interceptor).document
        val items = mutableListOf<SearchResponse>()

        if (request.data.contains("tum-bolumler")) {
            // * <a class="gb" href="/nine-to-six-1-sezon-7-bolum"> + img[src] + baslik metni
            doc.select("a.gb[href*='-sezon-'][href*='-bolum']").forEach { el ->
                val href = fixUrlNull(el.attr("href")) ?: return@forEach
                val img = el.selectFirst("img")
                val title = el.selectFirst("h2,h3")?.text()?.trim()
                    ?.takeIf { it.isNotBlank() }
                    ?: img?.attr("alt")?.trim()?.takeIf { it.isNotBlank() }
                    ?: el.text().replace(Regex("\\s*\\d+:\\d+.*$"), "").trim()
                if (title.isBlank()) return@forEach
                val poster = fixPosterUrl(fixUrlNull(img?.attr("data-src") ?: img?.attr("src")))
                // bölüm sayfası doğrudan oynatılabilir; dizi kipi
                items.add(newTvSeriesSearchResponse(title, href, TvType.TvSeries) { posterUrl = poster })
            }
        } else {
            // * arsiv/anasayfa: <a class="pcard" href="/dizi/<slug>"> + img + span.mvk-t
            val secici = if (request.data.contains("arsiv")) "a.pcard[href*='/dizi/']"
            else "a.pcard[href*='/dizi/'], a[href*='/dizi/']"
            doc.select(secici).forEach { el ->
                val href = fixUrlNull(el.attr("href")) ?: return@forEach
                if (href == "$mainUrl/arsiv" || href.contains("tum-bolumler")) return@forEach
                val img = el.selectFirst("img")
                val title = el.selectFirst("span.mvk-t")?.text()?.trim()?.takeIf { it.isNotBlank() }
                    ?: el.selectFirst("h2,h3")?.text()?.trim()?.takeIf { it.isNotBlank() }
                    ?: img?.attr("alt")?.trim()?.takeIf { it.isNotBlank() }
                    ?: el.attr("aria-label").trim().takeIf { it.isNotBlank() }
                    ?: return@forEach
                val poster = fixPosterUrl(fixUrlNull(img?.attr("data-src") ?: img?.attr("src")))
                items.add(newTvSeriesSearchResponse(title, href, TvType.TvSeries) { posterUrl = poster })
            }
        }

        return newHomePageResponse(request.name, items.distinctBy { it.url }, hasNext = items.isNotEmpty())
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val doc = app.get("$mainUrl/arama?q=$query", headers = headers, interceptor = interceptor).document
        val out = mutableListOf<SearchResponse>()
        doc.select("a.pcard[href*='/dizi/'], a[href*='/dizi/']").forEach { el ->
            val href = fixUrlNull(el.attr("href")) ?: return@forEach
            val img = el.selectFirst("img")
            val title = el.selectFirst("span.mvk-t")?.text()?.trim()?.takeIf { it.isNotBlank() }
                ?: el.selectFirst("h2,h3")?.text()?.trim()?.takeIf { it.isNotBlank() }
                ?: img?.attr("alt")?.trim()?.takeIf { it.isNotBlank() }
                ?: el.attr("aria-label").trim().takeIf { it.isNotBlank() }
                ?: return@forEach
            val poster = fixPosterUrl(fixUrlNull(img?.attr("data-src") ?: img?.attr("src")))
            out.add(newTvSeriesSearchResponse(title, href, TvType.TvSeries) { posterUrl = poster })
        }
        return out.distinctBy { it.url }
    }

    override suspend fun quickSearch(query: String): List<SearchResponse> = search(query)

    override suspend fun load(url: String): LoadResponse? {
        val html = app.get(url, headers = headers, interceptor = interceptor).text
        val doc = Jsoup.parse(html)
        val flight = flight(html)

        // ---- bölüm sayfası: /<slug>-<S>-sezon-<B>-bolum -------------------
        if (url.contains("-sezon-") && url.contains("-bolum")) {
            val title = doc.selectFirst("h1")?.text()?.trim()
                ?: flightTitle(flight)
                ?: return null
            val poster = fixPosterUrl(fixUrlNull(doc.selectFirst("meta[property='og:image']")?.attr("content")))
            // * CloudStream 4.8.0-PRE'de newEpisodeLoadResponse YOK; tek bolum URL'si
            // * film/bolum kaydi olarak doner, loadLinks(data=url) pichive zincirini cozer.
            return newMovieLoadResponse(title, url, TvType.TvSeries, url) {
                this.posterUrl = poster
            }
        }

        // ---- dizi sayfası: /dizi/<slug> ----------------------------------
        val ld = jsonLd(doc, "TVSeries")
        var title = ld?.get("name")?.asText()?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("h1")?.text()?.trim()
            ?: flightTitle(flight)
            ?: return null
        val poster = fixPosterUrl(fixUrlNull(
            ld?.get("image")?.asText()
                ?: doc.selectFirst("meta[property='og:image']")?.attr("content")
        ))
        val plot = ld?.get("description")?.asText()?.takeIf { it.isNotBlank() }
        val year = Regex("""(\d{4})""").find(ld?.get("datePublished")?.asText() ?: "")?.groupValues?.get(1)?.toIntOrNull()
        val actors = ld?.get("actor")?.mapNotNull { a ->
            a.get("name")?.asText()?.takeIf { it.isNotBlank() }?.let { Actor(it) }
        } ?: emptyList()
        val tags = ld?.get("genre")?.toString()?.takeIf { it != "null" }
            ?.replace(Regex("""[\[\]"]"""), "")?.split(",")?.map { it.trim() }?.filter { it.isNotBlank() }

        val episodes = mutableListOf<Episode>()
        // * containsSeason: tek obje ya da dizi (birden fazla sezon)
        val sezonlar = ld?.get("containsSeason")
        val sezonListesi = when {
            sezonlar == null -> emptyList()
            sezonlar.isArray -> sezonlar.toList()
            sezonlar.isObject -> listOf(sezonlar)
            else -> emptyList()
        }
        sezonListesi.forEachIndexed { idx, sezon ->
            val sezonUrl = sezon.get("url")?.asText()
            val sNum = Regex("""(\d+)-sezon""").find(sezonUrl ?: "")?.groupValues?.get(1)?.toIntOrNull() ?: (idx + 1)
            val sezonAd = sezon.get("name")?.asText()?.trim()
            val epJane = sezon.get("episode")
            val epList = when {
                epJane == null -> emptyList()
                epJane.isArray -> epJane.toList()
                epJane.isObject -> listOf(epJane)
                else -> emptyList()
            }
            epList.forEachIndexed { eIdx, ep ->
                val epUrl = ep.get("url")?.asText()?.takeIf { it.isNotBlank() } ?: return@forEachIndexed
                val eNum = ep.get("episodeNumber")?.asInt() ?: (eIdx + 1)
                val epName = ep.get("name")?.asText()?.takeIf { it.isNotBlank() } ?: "Bölüm $eNum"
                episodes.add(newEpisode(fixUrl(epUrl)) {
                    this.name = epName
                    this.season = sNum
                    this.episode = eNum
                })
            }
        }

        // * JSON-LD'de sezon yoksa /arsiv gibi bir sayfadan bölüm linki dene (yedek)
        if (episodes.isEmpty()) {
            doc.select("a[href*='-sezon-'][href*='-bolum']").forEach { a ->
                val epUrl = fixUrlNull(a.attr("href")) ?: return@forEach
                val sNum = Regex("""(\d+)-sezon-""").find(epUrl)?.groupValues?.get(1)?.toIntOrNull() ?: return@forEach
                val eNum = Regex("""-bolum-?(\d+)""").find(epUrl)?.groupValues?.get(1)?.toIntOrNull()
                    ?: Regex("""(\d+)-bolum""").find(epUrl)?.groupValues?.get(1)?.toIntOrNull() ?: return@forEach
                episodes.add(newEpisode(epUrl) {
                    this.name = a.text().trim().ifBlank { "Bölüm $eNum" }
                    this.season = sNum
                    this.episode = eNum
                })
            }
        }

        return newTvSeriesLoadResponse(title, url, TvType.TvSeries, episodes.distinctBy { it.data }) {
            this.posterUrl = poster
            this.plot = plot
            this.year = year
            this.tags = tags
            addActors(actors)
        }
    }

    private fun flightTitle(flight: String): String? =
        Regex(""""name"\s*:\s*"([^"]{2,120})"""").find(flight)?.groupValues?.get(1)

    /** JSON-LD script icindeki ilk belirli @type objesini dondurur (TVSeries vb.). */
    private fun jsonLd(doc: org.jsoup.nodes.Document, tip: String): JsonNode? {
        for (sc in doc.select("script[type='application/ld+json']")) {
            try {
                val root = dizillaMapper.readTree(sc.data())
                val bulunan = jsonLdAra(root, tip)
                if (bulunan != null) return bulunan
            } catch (_: Exception) {}
        }
        // * Next.js flight icinde de olabilir
        return null
    }

    private fun jsonLdAra(node: JsonNode?, tip: String): JsonNode? {
        if (node == null) return null
        if (node.isObject) {
            if (node.get("@type")?.asText() == tip) return node
            node.fields().forEach { (_, v) ->
                jsonLdAra(v, tip)?.let { return it }
            }
        } else if (node.isArray) {
            node.forEach { v ->
                jsonLdAra(v, tip)?.let { return it }
            }
        }
        return null
    }

    private fun fixPosterUrl(url: String?): String? {
        if (url.isNullOrEmpty()) return url
        return if (url.contains("cdn.ampproject.org")) {
            val match = Regex("""cdn\.ampproject\.org/[^/]+/s/(.+)$""").find(url)
            if (match != null) "https://${match.groupValues[1]}" else url
        } else url
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        return try {
            val html = app.get(data, headers = headers, interceptor = interceptor).text
            val flight = flight(html)

            // * 2026-12-16: bolum sayfasinin flight JSON'unda "sources":[{"src":"https://four.pichive.online/iframe.php?v=..."}]
            val kaynaklar = Regex(""""src"\s*:\s*"(https?://[^"]*pichive\.online/iframe\.php\?v=[a-f0-9]+)"""").findAll(flight)
                .map { it.groupValues[1] }.distinct().toList()
            if (kaynaklar.isEmpty()) return false

            var bulundu = false
            for (iframeUrl in kaynaklar) {
                val iframeHtml = app.get(
                    iframeUrl,
                    headers = headers + mapOf("Referer" to "$mainUrl/"),
                    interceptor = interceptor
                ).text
                val masterBase = Regex(""""master"\s*:\s*"([^"]+)"""").find(iframeHtml)?.groupValues?.get(1)
                if (masterBase == null) continue
                val gateN = Regex(""""gate"\s*:\s*\{\s*"n"\s*:\s*"([^"]+)"""").find(iframeHtml)?.groupValues?.get(1)
                // * 2026-12-17: NP_GATE kurali site tarafinda degisti (base10, word[7],
                // * n:sabit:p). Kural iframe HTML'indeki NP_GATE kodundan parse edilir.
                val p = if (gateN != null) npGateCoz(iframeHtml, gateN) else ""
                val master = if (p.isNotEmpty()) "$masterBase&p=$p" else masterBase

                callback.invoke(
                    newExtractorLink(
                        source = this.name,
                        name   = "${this.name} (pichive)",
                        url    = master,
                        type   = ExtractorLinkType.M3U8
                    ) {
                        this.referer = "https://four.pichive.online/"
                        this.headers = mapOf(
                            "Referer" to "https://four.pichive.online/",
                            "User-Agent" to masaustuUa
                        )
                        quality = Qualities.Unknown.value
                    }
                )
                Log.d("DZLA", "pichive master: ${master.take(120)} (p=$p)")
                bulundu = true
                break
            }
            bulundu
        } catch (e: Exception) {
            Log.e("DZLA", "loadLinks hata: ${e.message}")
            false
        }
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

    private fun solveGate(n: String, sabit: String): String {
        var p = 0L
        while (true) {
            val a = base36(p)
            if ((sha256FirstWord("$a|$sabit|$n") and 4095) == 0) return a
            p++
            if (p > 50_000_000L) return ""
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
        // * 2026-12-17 gece: esik iki bicimde gelebiliyor:
        // *   [K] & 4095  (eski)   veya   [K] >>> 20   (yeni, ayni "ust 12 bit sifir")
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
