// ! Bu araç @keyiflerolsun tarafından | @KekikAkademi için yazılmıştır.

package com.keyiflerolsun

import android.util.Log
import com.lagradost.cloudstream3.Episode
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.Score
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.fixUrl
import com.lagradost.cloudstream3.fixUrlNull
import com.lagradost.cloudstream3.mainPageOf
import com.lagradost.cloudstream3.network.CloudflareKiller
import com.lagradost.cloudstream3.newEpisode
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.newSubtitleFile
import com.lagradost.cloudstream3.newTvSeriesLoadResponse
import com.lagradost.cloudstream3.newTvSeriesSearchResponse
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.newExtractorLink
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Element

// * 2026-12-25: sitemap'ten derlenen bolum dizini (bellekte 6 saat onbellek).
private data class DzBolum(val sezon: Int, val sira: Int, val url: String)
@Volatile private var dzSitemapHarita: Map<String, List<DzBolum>>? = null
@Volatile private var dzSitemapZaman = 0L
private val dzSitemapKilit = Mutex()

class DiziPalOriginal : MainAPI() {
    // * 2026-10-17: site TAMAMEN yeni tasarima gecti (m3/Modern UI).
    // * Eski /yeni-eklenen-dizi-bolumler, /hd-film-izle, /kanal/* yollari 404.
    // * Yeni yollar: /yeni-eklenen-bolumler (a.ep-row), /diziler /filmler /anime (poster karti).
    // * data-rm-k sifreli video yapisi AYNI kaldi -> loadLinks degismedi.
    // * 2026-10-20: 1820 oldu -> 1821 (4 yol 200, baslik "Dizipal Orijinal | yabanci dizi ve film izle",
    // *             /yeni-eklenen-bolumler a.ep-row 104 + /diziler poster 130 secici dogrulandi)
    // * 2026-10-21: 1821 OLDU (TLS ConnectionReset). 1822: 4 yol 200,
    // *             /yeni-eklenen-bolumler a.ep-row 104 dogrulandi, baslik Turkce.
    // * 2026-10-30: 1822 -> 1823 (SAGLIK.py 302 yakaladi). TASARIM DEGISTI: eski a.ep-row /
    // *             .poster / a.ep-row siniflari KALDIRILDI. Yeni yapi:
    // *             arsiv kartlari a.tc (aria-label "Baslik, 2026, Tur, IMDb 7.7"),
    // *             bolum kartlari a.ecl / a.mwr (aria-label "Baslik, 4. Sezon 1. Bolum").
    // *             Olculen: /diziler a.tc 54, /filmler 16, /anime 60, /yeni-eklenen-bolumler a.ecl+mwr.
    // * 2026-11-03: 1823 -> 1824 (SAGLIK.py 302 yakaladi). 1824: 4 yol HTTP 200, baslik Turkce,
    // *             /diziler a.tc 54, /filmler 16, /anime 30, /yeni-eklenen-bolumler a.ecl 27 + a.mwr 5,
    // *             detay 118 KB + 4 JSON-LD TVSeason blogu (yapi AYNI).
    // *             ARAMA BULUNDU: /?s= arama yapmiyor (404 + popular listesi). Dogru uc:
    // *             /arama-yap?s=<kelime> -> "ceki" 2, "over" 4, "iron" 9 dogru a.tc karti.
    // * 2026-11-08: 1824 olu (WinError 10054). 1825: baslik "Dizipal Orijinal | yabanci dizi ve film izle",
    // *             5 yol HTTP 200, /yeni-eklenen-bolumler a.ecl 27 + a.mwr 5, /diziler a.tc 54,
    // *             /filmler 16, /anime 30, /arama-yap?s=over a.tc 7. Tasarim AYNI.
    // * 2026-11-13: 1825 artik 302 ile 1826'ya gidiyor (SAGLIK.py yakaladi). 1826 dogrudan da
    // *             HTTP 200, baslik "Dizipal Orijinal | yabanci dizi ve film izle",
    // *             /yeni-eklenen-bolumler a.ecl 27 + a.mwr 5, /diziler a.tc 54, /filmler a.tc 16,
    // *             /anime a.tc 30, /arama-yap?s=over a.tc 7. Yapi AYNI, sadece adres degisti.
    // * 2026-11-21 ADRES DEGISIKLIGI 1826 -> 1827: dizipal1826.com artik HTTP **301** ile
    // *             dizipal1827.com'a gidiyor (hem Chrome hem Googlebot UA olculdu).
    // *             1827 canli: baslik "Dizipal Orijinal | yabanci dizi ve film izle",
    // *             / 200/174707B, /diziler 200/211890B, /filmler 200/165801B.
    // *             (/bolumler bu sitede 404 — o yol yalnizca DiziPal'de var, burada kullanilmaz.)
    // *             TASARIM AYNI: Next.js RSC + "enc":{ciphertext,iv,salt} + "k".
    // *             decryptEnc mantigi 1827'de AYNEN calisiyor; olculdu ->
    // *             '//sn.dplayer82.site/iframe.php?v=0aacda6a1daf23622e29c0d47c5a67a9'
    // * ! OYNATMA HALA DOGRULANAMAZ: dplayer82.site (sn./four.) HTTP 403
    // *             "Attention Required! | Cloudflare" — cozulemez IP bani, JS challenge DEGIL.
    // *             Yani adres duzeltmesi gerekli ama tek basina yeterli degil; ban kalkinca acilir.
    // * 2026-11-25 ADRES DEGISIKLIGI 1827 -> 1828: dizipal1827.com artik OLU (TLS el sikismasinda
    // *             RST, WinError 10054). Yerine dizipal1828.com canli:
    // *             baslik "Dizipal | Güncel Giriş Adresi – Dizipal Orijinal", / 200/175840B.
    // *             TASARIM AYNI (Next.js RSC). Seciciler birebir olculdu:
    // *             /diziler a.tc 54, /filmler a.tc 16, /anime a.tc 30,
    // *             /yeni-eklenen-bolumler a.ecl 27, /arama-yap?s=over a.tc 7.
    // *             (/bolumler bu sitede 404 — o yol yalnizca DiziPal'de var, burada kullanilmaz.)
    // *             enc cozumu 1828'de CALISIYOR (decryptEnc degismedi):
    // *             PBKDF2WithHmacSHA512(pass,salt,999,256)+AES-256-CBC ->
    // *             //four.dplayer82.site/iframe.php?v=256d77e606a0301964be7b8360dea428
    // * ! AMA OYNATMA KANITI URETILEMEDI (2026-11-25): dplayer82.site IP bani SURUYOR.
    // *             four./sn./kok hepsi HTTP 403 "Attention Required / you have been blocked",
    // *             cf-ray var. 5 varyant denendi (Referer yok/self/dizipal1828, Chrome tam
    // *             header seti, Googlebot) HEPSI 403. TLS 1.3 el sikismasi sorunsuz
    // *             (Cloudflare'a SNI ile baglaniliyor) -> SNI/ag engeli DEGIL, hesap seviyesi IP bani.
    // *             Bu yuzden segment bayti GORULEMEDI; eklenti "calisiyor" SAYILMAZ.
    // *             Ban kalkinca bu adresle acilmasi beklenir ama DOGRULANMADI.
    // ! NOT: enc cozumunde TUZAK — sayfada IKI "k" alani var: 36 karakterlik sayfa yolu
    // !      ("dizi/<slug>/1-sezon/1-bolum") ve 200 karakterlik GERCEK parola. Regex'in
    // !      {40,} siniri tam da 36'lik olani elemek icin. Parola regex'ini gevsetme.
    // * 2026-11-27 ADRES 1828 -> 1829: kullanicinin Chrome'undan alinan canli HTML'de
    // *             canonical / og:url / JSON-LD hepsi dizipal1829.com; sayfadaki duyuru
    // *             "Sonraki adresimiz dizipal1830.com olacaktır" diyor.
    // *             (1828 hala 200 donebilir ama resmi adres 1829.)
    // * 2026-11-27 OYNATMA ZINCIRI YENIDEN OLCULDU (Chrome net-export, 194 segment):
    // *             iframe.php?v=<tok> 200 -> nm.php?v=<tok> 200 master ->
    // *             nl.php?v=<tok> x3 200 varyant -> nsub.php altyazi ->
    // *             lkm-<r>.<r>.com/f/.../CDawb750.jpg?v=1 segment (MPEG-TS).
    // *             Token'lar adres cubugunda 404 veriyor, YALNIZCA Referer=iframeUrl
    // *             ile calisiyor. openPlayer/source2.php yolu ARTIK YOK.
    // ! DOGRULANAMADI: bu makinenin IP'si dplayer82.site'de Cloudflare WAF ile KALICI
    // !     403 "you have been blocked" aliyor (UA/Referer/Sec-Fetch varyantlari cozmuyor,
    // !     cf-ray IST). Bu yuzden segment bayti BURADAN gorulemedi; kod net-export
    // !     yapisina gore yazildi, cihazda dogrulanmasi gerekiyor.
    // * 2026-12-14 ADRES DEGISIKLIGI (olculdu): 1832 artik 301 zinciriyle tasiyor.
    // *   KANIT (ham socket + SNI, 2026-12-14):
    // *     dizipal1832.com -> 301 -> dizipal1833.com -> 301 -> dizipal1834.com
    // *   Zincirin SONU 1834 ve orada Cloudflare "Just a moment..." 403 geliyor
    // *   (cf-mitigated: challenge, cf_chl_opt / _cf_chl var = COZULEBILIR JS challenge,
    // *   "you have been blocked" DEGIL). Eklentideki CloudflareKiller bunu cozer.
    // *   ESKI DAVRANIS: mainUrl 1832'de kaliyordu; her istek once 2 hop 301 atiyor ve
    // *   getHeaders(mainUrl) ESKI host'u Referer/Origin olarak gonderiyordu. Challenge
    // *   cozuldukten sonra da yanlis Referer kaldigi icin dogrulama dusuyordu.
    // * 1831/1830/1829 bu makineden TLS RST (SNI DPI), 1832/1833 sadece yonlendirme.
    // * 2026-12-24 KULLANICI + CANLI OLCUM: dizipal1834 TLS RST (olu). Guncel adres
    // *   dizipal1611.com. Kullanici Chrome'unda gercek video oynadi; ayni gun public
    // *   HTML/JS zincirinden sifre cozulup ilk segment MPEG-TS 0x47 dogrulandi.
    // * 2026-12-25 aksam: dizipal1611.com artik 301 -> dizipal1612.com. Eski base'e
    // * yapilan POST /api/mj 301 aliyor; varsayilan redirect takibi POST'u GET'e cevirdigi
    // * icin 405 bos govde donuyordu ("Calismiyor"). 1612'de public API + feed + sitemap
    // * aynen calisiyor (findSeries 1550, findMovies 5480, search 9, feed 100 entry).
    override var mainUrl              = "https://dizipal1612.com"
    // * Eski adresler: 1611 -> 1612'ye 301; 1606 eski gecmis yonlendirme. Yalniz not.
    private val yedekAdres            = "https://dizipal1611.com"
    override var name                 = "DiziPalOriginal"
    override val hasMainPage          = true
    override var lang                 = "tr"
    override val hasQuickSearch       = true
    override val supportedTypes       = setOf(TvType.TvSeries, TvType.Movie)

    // ! CloudFlare bypass
// ! CloudFlare bypass
    override var sequentialMainPage = true        // * https://recloudstream.github.io/dokka/-cloudstream/com.lagradost.cloudstream3/-main-a-p-i/index.html#-2049735995%2FProperties%2F101969414
    override var sequentialMainPageDelay       = 150L  // ? 0.15 saniye
    override var sequentialMainPageScrollDelay = 150L  // ? 0.15 saniye

    // ! CloudFlare v2
    private val cloudflareKiller by lazy { CloudflareKiller() }
    private val interceptor      by lazy { CloudflareInterceptor(cloudflareKiller) }

    class CloudflareInterceptor(private val cloudflareKiller: CloudflareKiller): Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val request  = chain.request()
            val response = chain.proceed(request)

            // * 2026-11-27 KRITIK DUZELTME (cihazda 120 sn timeout'un kok nedeni):
            // * ESKI KOD: peekBody ile bakip response'u KAPATMADAN cloudflareKiller.intercept(chain)
            // *   cagiriyordu. Ayni chain uzerinde ikinci proceed() yapilinca baglanti tuketilmis
            // *   oluyor ve istek kilitleniyordu -> ana sayfa 120 sn'de gelmiyordu.
            // * YENI: yalnizca GERCEKTEN challenge varsa body okunur, response kapatilir,
            // *   sonra killer cagrilir. Challenge yoksa hicbir ek is yapilmaz.
            var challengeVar = false
            try {
                val metin = response.peekBody(512 * 1024).string()
                val low = metin.lowercase()
                challengeVar = low.contains("just a moment") ||
                    low.contains("bir dakika") ||
                    low.contains("cf_chl") ||
                    low.contains("challenge-platform") ||
                    low.contains("checking your browser")
            } catch (e: Exception) {
                Log.w("DiziPalOriginal", "--> peekBody hatasi: ${e.message}")
            }

            if (!challengeVar) return response

            Log.w("DiziPalOriginal", "--> Cloudflare challenge algilandi, cozuluyor")
            try { response.close() } catch (_: Exception) {}
            return cloudflareKiller.intercept(chain)
        }
    }

    override val mainPage = mainPageOf(
        // * 2026-12-18: site navigasyonu: Diziler -> /yabanci-dizi-izle, Filmler -> /film-izle,
        // *   Bölümler -> /yeni-eklenen-dizi-bolumler; /diziler ve /filmler eski yollar
        // *   geriye donuk calisir (dene: /film-izle 20 a.tc, /diziler 54 a.tc, /filmler 20, /anime 35).
        "${mainUrl}/yeni-eklenen-dizi-bolumler"    to "Son Bölümler",
        "${mainUrl}/yabanci-dizi-izle"             to "Tüm Diziler",
        "${mainUrl}/film-izle"                     to "Tüm Filmler",
        "${mainUrl}/anime"                         to "Anime",
    )

    // * 2026-12-24 AKŞAM OLCUMU (dizipal1611.com): sayfa HTML'lerinin TAMAMI Cloudflare managed
    // * challenge donduruyor (403 cf-mitigated: challenge; Chrome 131/157, curl, python,
    // * Googlebot hepsi 403). Gercek Chrome JS'i cozup 200 aliyor; eklentinin WebView yolu
    // * cihazda uzun surebilir. AMA site kendi genel Atom beslemelerini challenge'siz sunuyor:
    // *   /feed/episodes -> 200, 100 bolum; /feed/series -> 100 dizi; /feed/movies -> 100 film.
    // * Asagidaki liste once bu acik beslemeden doldurulur; boylece kategori basliklari
    // * altinda icerik hemen gelir. Besleme calismazsa eski HTML yolu aynen denenir.
    private fun feedKartlari(xml: String, feedYolu: String): List<SearchResponse> {
        val sonuc = mutableListOf<SearchResponse>()
        val bloklar = Regex("""<entry>(.*?)</entry>""", RegexOption.DOT_MATCHES_ALL).findAll(xml)
        for (b in bloklar) {
            val e = b.groupValues[1]
            val link = Regex("""<link\s+href="([^"]+)"""", RegexOption.DOT_MATCHES_ALL).find(e)
                ?.groupValues?.get(1)?.trim() ?: continue
            if (!link.startsWith(mainUrl)) continue
            val ham = Regex("""<title>(?:<!\[CDATA\[)?(.*?)(?:\]\]>)?</title>""", RegexOption.DOT_MATCHES_ALL)
                .find(e)?.groupValues?.get(1)?.trim().orEmpty()
            if (ham.isEmpty()) continue
            var baslik = ham.removePrefix("Dizipal ").trim()
            baslik = when {
                baslik.contains(" 1080P ") -> baslik.substringBefore(" 1080P ").trim()
                baslik.contains(" 720P ") -> baslik.substringBefore(" 720P ").trim()
                baslik.contains(" izle") -> baslik.substringBefore(" izle").trim()
                else -> baslik
            }
            if (baslik.isEmpty()) continue
            val poster = Regex("""<link\s+rel="enclosure"[^>]+href="([^"]+)"""")
                .find(e)?.groupValues?.get(1)?.trim()
            val bolumMu = link.contains("/bolum/") || feedYolu.contains("episodes")
            if (bolumMu) {
                sonuc.add(newMovieSearchResponse(baslik, link, TvType.Movie) { this.posterUrl = poster })
            } else if (link.contains("/movies/")) {
                sonuc.add(newMovieSearchResponse(baslik, link, TvType.Movie) { this.posterUrl = poster })
            } else {
                sonuc.add(newTvSeriesSearchResponse(baslik, link, TvType.TvSeries) { this.posterUrl = poster })
            }
        }
        return sonuc
    }

    // * 2026-12-25: 1611'in HERKESE ACIK JSON API'si (tarayicida /api/mj action/params).
    // * HTML gibi Cloudflare challenge YOK; aylardır çalışan tam katalog + arama:
    // *   findSeries [ulke,kategori,?,yil?,arama,?,sira,-1,sayfa,boyut,""] → 1549 dizi
    // *   findMovies ayni bicim → 5479 film
    // *   searchContent [q] → object_name/used_slug/used_type/object_poster_url (min 2 char).
    // * Kimlik dogrulama gerekmez; sadece public ARAMA/liste action'lari kullanilir.
    private suspend fun jsonApi(action: String, params: JSONArray, referer: String = mainUrl): JSONObject? {
        return try {
            val govde = JSONObject().put("action", action).put("params", params)
            val cevap = app.post(
                url = "$mainUrl/api/mj",
                requestBody = govde.toString().toByteArray(Charsets.UTF_8).toRequestBody("application/json; charset=utf-8".toMediaType()),
                headers = mapOf(
                    "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36",
                    "Accept" to "application/json, text/plain, */*",
                    "Accept-Language" to "tr-TR,tr;q=0.9",
                    "Origin" to mainUrl,
                    "Referer" to referer
                ),
                timeout = 20
            )
            val j = JSONObject(cevap.text)
            if (j.optBoolean("ok")) j else { Log.w("DiziPalOriginal", "jsonApi $action: ${cevap.text.take(120)}"); null }
        } catch (e: Exception) {
            Log.w("DiziPalOriginal", "jsonApi $action hata: ${e.message}")
            null
        }
    }

    private fun apiKart(o: JSONObject): SearchResponse? {
        val slug = o.optString("used_slug").trim().trim('/').ifBlank { return null }
        val ad = o.optString("object_name").ifBlank { o.optString("original_title") }.ifBlank { o.optString("culture_title") }.trim().ifBlank { return null }
        val link = "$mainUrl/$slug"
        val poster = o.optString("object_poster_url").ifBlank { o.optString("poster_url") }.ifBlank { o.optString("face_url") }.trim()
            .replace("https://images-cdnhipter-xyz.cdn.ampproject.org/i/s/", "https://").ifBlank { null }
        val tip = o.optString("used_type")
        return if (slug.startsWith("movies/") || tip.equals("Movies", ignoreCase = true) || tip.equals("Movie", ignoreCase = true)) {
            newMovieSearchResponse(ad, link, TvType.Movie) { this.posterUrl = poster }
        } else {
            newTvSeriesSearchResponse(ad, link, TvType.TvSeries) { this.posterUrl = poster }
        }
    }

    private suspend fun apiListele(tur: String, sayfa: Int, boyut: Int): List<SearchResponse> {
        val action = if (tur == "film") "findMovies" else "findSeries"
        val p = JSONArray()
        repeat(4) { p.put(-1) }
        p.put(""); p.put(""); p.put("latest"); p.put(-1); p.put(sayfa); p.put(boyut); p.put("")
        val j = jsonApi(action, p, "$mainUrl/" + if (tur == "film") "film-izle" else "yabanci-dizi-izle") ?: return emptyList()
        val dizi = j.optJSONArray("result") ?: return emptyList()
        val sonuc = mutableListOf<SearchResponse>()
        for (i in 0 until dizi.length()) dizi.optJSONObject(i)?.let { o -> apiKart(o)?.let { sonuc.add(it) } }
        return sonuc
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        // * 2026-12-25: HTML yolu Cloudflare WebView'inde dakikalarca bekleyip timeout
        // * veriyordu. Ana sayfa ARTIK challenge'siz kaynaklardan doldurulur, HTML'e
        // * hic gidilmez:
        // *   Tüm Diziler -> findSeries API (1549 dizi, sayfalama)
        // *   Tüm Filmler -> findMovies API (5479 film, sayfalama)
        // *   Son Bölümler -> /feed/episodes (100 bölüm)
        // *   Anime -> searchContent("anime") (API'de ayri anime listesi yok)
        val entity = request.data
        val isSave = entity.contains("/yeni-eklenen-dizi-bolumler") || entity.contains("/yeni-eklenen-bolumler")
        val isFilm = entity.contains("/film-izle") || entity.endsWith("/filmler")
        val isAnime = entity.endsWith("/anime")
        val isDizi = entity.contains("/yabanci-dizi-izle") || entity.endsWith("/diziler") || isAnime
        if (isDizi || isFilm) {
            if (!isAnime) {
                val apiKartlar = try { apiListele(if (isFilm) "film" else "dizi", page, 30) } catch (_: Exception) { emptyList() }
                if (apiKartlar.isNotEmpty()) {
                    Log.d("DiziPalOriginal", "getMainPage API: $entity sayfa=$page -> ${apiKartlar.size} kart")
                    return newHomePageResponse(request.name, apiKartlar, hasNext = true)
                }
            } else if (page <= 1) {
                // * API'de ayri "anime" listesi yok; public aramada 1. sayfa kartlari.
                val j = jsonApi("searchContent", JSONArray().put("anime"), "$mainUrl/anime")
                val dizi = j?.optJSONArray("result")
                val kartlar = mutableListOf<SearchResponse>()
                if (dizi != null) for (i in 0 until dizi.length()) {
                    dizi.optJSONObject(i)?.let { o -> apiKart(o)?.let { kartlar.add(it) } }
                }
                if (kartlar.isNotEmpty()) return newHomePageResponse(request.name, kartlar.distinctBy { it.url }, hasNext = false)
            }
            // * API beklenmedik sekilde bos donerse 24 saatlik hizli onbellekten oku.
            // * Cache yoksa/expired ise bos doner; ASLA challenge'li HTML'e gidilmez.
            return newHomePageResponse(request.name, emptyList(), hasNext = false)
        }
        if (isSave) {
            val feedYolu = "/feed/episodes"
            try {
                val xml = app.get("$mainUrl$feedYolu", timeout = 15000, headers = getHeaders(mainUrl)).text
                val kartlar = feedKartlari(xml, feedYolu)
                if (kartlar.isNotEmpty()) {
                    Log.d("DiziPalOriginal", "getMainPage feed: $feedYolu -> ${kartlar.size} kart")
                    return newHomePageResponse(request.name, kartlar, hasNext = false)
                }
            } catch (e: Exception) {
                Log.w("DiziPalOriginal", "acik besleme alinamadi ($feedYolu): ${e.message}")
            }
            return newHomePageResponse(request.name, emptyList(), hasNext = false)
        }
        // * Taninmayan kategori: hizli bos don (eski challenge'li HTML yolu kapali).
        return newHomePageResponse(request.name, emptyList(), hasNext = false)
    }

    // * 2026-11-04: /dizi/<slug> -> 404. Seri sayfasi /dizi/<slug>-dizi-izle.
    private fun seriIzi(slug: String): String {
        val s = slug.trim().trim('/')
        return when {
            s.endsWith("-dizi-izle") || s.endsWith("-film-izle") -> s
            else -> "$s-dizi-izle"
        }
    }

    // * 2026-10-30 yeni tasarim bolum karti:
    // * <a href="/dizi/slug/4-sezon/8-bolum" class="ecl|mwr" aria-label="BASLIK, 4. Sezon 8. Bölüm ...">
    private fun Element.epRowKarti(kapakHaritasi: Map<String, String> = emptyMap()): SearchResponse? {
        val href = fixUrlNull(this.attr("href")) ?: return null
        // * 2026-12-18: bolum kartlari artik /bolum/<slug>-<S>x<E> (orn. /bolum/from-4x1,
        // *   /bolum/esref-tek-1x1) veya eski /dizi/... yolu. Ikisini de kabul et.
        if (!href.contains("/dizi/") && !href.contains("/bolum/")) return null

        val img = this.selectFirst("img")
        val aria = this.attr("aria-label").trim()
        val baslik = aria.substringBefore(", ").trim()
            .ifBlank { this.attr("title").removeSuffix(" izle").trim() }
            .ifBlank { img?.attr("alt")?.trim() ?: "" }
            .ifBlank { return null }

        // * 2026-11-08 KAPAK DUZELTMESI (kullanici: "son bolumlerde kapak resimleri yok"):
        // * /yeni-eklenen-bolumler sayfasinda 32 kartin sadece 5'inde <img> var ve o 5'i
        // * da ayni "brand" bandi (images.cdnhipter.xyz/images/tv/brand/...) -> dizi kapagi DEGIL.
        // * Gercek kapak SADECE arsiv kartlarinda (a.tc, /diziler sayfasi: 54/54 dolu).
        // * O yuzden bolum kartinda img yoksa asagida a.tc haritasindan kapak tamamlanir.
        val hamPoster = fixUrlNull(
            img?.attr("data-src")?.takeIf { it.isNotBlank() }
                ?: img?.attr("src")?.takeIf { !it.startsWith("data:") }
        )
        // * "brand" bantlari dizi kapagi degil -> yok say
        val poster = hamPoster?.takeIf { !it.contains("/images/tv/brand/") }

        // * Bolum linkinden seri kok adresi: /dizi/slug/sezon/bolum -> /dizi/slug
        // * 2026-11-04 KRITIK: /dizi/<slug> 404 VERIYOR (Next.js). Gecerli seri sayfasi
        // * /dizi/<slug>-dizi-izle; JSON-LD (TVSeries + containsSeason[].episode[]) SADECE
        // * orada var. Bolum sayfasinda yalnizca TVEpisode blogu + 6 link bulunuyor, bu
        // * yuzden "JSON-LD: 0 sezon, 0 bolum" -> "Konu Bulunamadı / Çok yakında".
        val seriSlug = href.split("/dizi/").lastOrNull()?.split("/")?.take(1)?.firstOrNull()
        val seriUrl = seriSlug?.let { "${mainUrl}/dizi/${seriIzi(it)}" } ?: href
        // * 2026-12-18: yeni bolum linkleri /bolum/<slug>-<S>x<E> (veya -cN suffixli).
        // *   Slug icindeki ayirici "-<S>x<E>" son bulunur: "esref-tek-1x1" -> "esref-tek";
        // *   "from-1x1-c20" -> "from". Bu, /diziler'deki a.tc link kismiyla AYNI slug'dir
        // *   (kapak haritasi anahtari), ve seri sayfasi "$mainUrl/series/<slug>" olur.
        val bolumSlug = Regex("""^(.+?)-(\d+)x(\d+)(?:-[a-z0-9]+)?/?$""").find(href)?.groupValues?.get(1)
            ?.substringAfter("/bolum/")?.trim('/')
        val seriYeni = if (href.contains("/bolum/") && bolumSlug != null) "${mainUrl}/series/$bolumSlug" else seriUrl

        // * 2026-11-08: bolum kartinda kapak yok -> arsiv (a.tc) haritasindan tamamla
        val nihaiPoster = poster ?: (if (href.contains("/bolum/")) kapakHaritasi[bolumSlug] else seriSlug?.let { kapakHaritasi[it] })

        // * Sezon/Bolum bilgisi aria-label veya basliktaki "3. Sezon 4. Bölüm" kismindan
        val kaynak = if (aria.isNotBlank()) aria else baslik
        val sezon = Regex("""(\d+)\.\s*Sezon""").find(kaynak)?.groupValues?.get(1)
            ?: Regex("""-(\d+)x(\d+)(?:-[a-z0-9]+)?/?$""").find(href)?.groupValues?.get(1)
        val bolum = Regex("""(\d+)\.\s*Bölüm""").find(kaynak)?.groupValues?.get(1)
            ?: Regex("""(\d+)-bolum""").find(href)?.groupValues?.get(1)
            ?: Regex("""-(\d+)x(\d+)(?:-[a-z0-9]+)?/?$""").find(href)?.groupValues?.get(2)
        val etiket = if (sezon != null && bolum != null) " (${sezon}x${bolum})" else ""

        return newTvSeriesSearchResponse(baslik + etiket, seriYeni, TvType.TvSeries) {
            this.posterUrl = nihaiPoster
        }
    }

    // * 2026-10-30 yeni tasarim arsiv karti:
    // * <a class="tc" href="/dizi/slug" aria-label="BASLIK, 2026, Dram, IMDb 7.7">
    private fun Element.posterKarti(): SearchResponse? {
        val a = if (this.tagName() == "a") this else this.selectFirst("a") ?: this.closest("a")
        val href = fixUrlNull(a?.attr("href")) ?: return null
        // * 2026-12-18: site /dizi/<slug> -> /series/<slug>, /film/<slug> -> /movies/<slug>
        // *   oldu. Dört yolu da kabul et; aksi halde /diziler'deki 54 ve /filmler'deki 20
        // *   kartin tamami null donuyordu ("kategori basliklari var, icerik yok").
        if (!href.contains("/dizi/") && !href.contains("/film/") &&
            !href.contains("/series/") && !href.contains("/movies/")) return null

        val img = this.selectFirst("img") ?: a?.selectFirst("img")
        // * Baslik: aria-label ilk virgul oncesi; yoksa img alt / title / slug
        val aria = (a?.attr("aria-label") ?: this.attr("aria-label")).trim()
        val baslik = aria.substringBefore(", ").trim().ifBlank { null }
            ?: img?.attr("alt")?.trim()?.ifBlank { null }
            ?: a?.attr("title")?.removeSuffix(" izle")?.trim()?.ifBlank { null }
            ?: href.trimEnd('/').split("/").lastOrNull()?.let {
                it.removeSuffix("-dizi-izle").removeSuffix("-film-izle")
                    .split("-").joinToString(" ") { w -> w.replaceFirstChar { c -> c.uppercase() } }
            }?.ifBlank { null }
            ?: return null

        val poster = fixUrlNull(
            img?.attr("data-src")?.takeIf { it.isNotBlank() }
                ?: img?.attr("src")?.takeIf { !it.startsWith("data:") }
        )
        val tip = if (href.contains("/film/") || href.contains("/movies/")) TvType.Movie else TvType.TvSeries

        return if (tip == TvType.Movie) {
            newMovieSearchResponse(baslik, href, TvType.Movie) { this.posterUrl = poster }
        } else {
            newTvSeriesSearchResponse(baslik, href, TvType.TvSeries) { this.posterUrl = poster }
        }
    }

    override suspend fun search(query: String): List<SearchResponse> {
        // * 2026-12-25: HTML arama ucu Cloudflare challenge (403) + WebView timeout.
        // * Artik herkese acik searchContent API'si kullanilir; HTML'e gidilmez.
        // * API en az 2 karakter ister; 1 karakterde yerel besleme filtresi calisir.
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        if (q.length >= 2) {
            val j = jsonApi("searchContent", JSONArray().put(q), "$mainUrl/arama?q=${java.net.URLEncoder.encode(q, "UTF-8")}")
            if (j != null) {
                val dizi = j.optJSONArray("result")
                val sonuc = mutableListOf<SearchResponse>()
                if (dizi != null) for (i in 0 until dizi.length()) {
                    dizi.optJSONObject(i)?.let { o -> apiKart(o)?.let { sonuc.add(it) } }
                }
                if (sonuc.isNotEmpty()) return sonuc.distinctBy { it.url }
            }
        }
        val kucuk = q.lowercase(java.util.Locale("tr", "TR"))
        val beslemeSonuc = mutableListOf<SearchResponse>()
        for (fy in listOf("/feed/series", "/feed/movies", "/feed/episodes")) {
            try {
                val xml = app.get("$mainUrl$fy", timeout = 10000, headers = getHeaders(mainUrl)).text
                beslemeSonuc.addAll(feedKartlari(xml, fy).filter { it.name.lowercase(java.util.Locale("tr", "TR")).contains(kucuk) })
            } catch (_: Exception) {}
        }
        return beslemeSonuc.distinctBy { it.url }
    }

    override suspend fun quickSearch(query: String): List<SearchResponse> = search(query)

    // * 2026-12-25: Challenge'siz bolum dizini. Site kendi /sitemap-index.xml'ini ve
    // * 75 parca /sitemapN.xml dosyasini ACKICA veriyor (Cloudflare yok). Her bolum
    // * URL'si /bolum/<taban>-<S>x<B>[-cNN] biciminde. Toplu cekilip taban slug'a
    // * gore gruplanir (cirak -> 20 bolum, game-of-thrones -> 73 bolum ...).
    // * Boylece dizi detayi HTML/WebView beklemeden ANINDA acilir.
    private suspend fun sitemapHarita(): Map<String, List<DzBolum>> {
        val simdi = System.currentTimeMillis()
        val mevcut = dzSitemapHarita
        if (mevcut != null && simdi - dzSitemapZaman < 6 * 3600_000L) return mevcut
        return dzSitemapKilit.withLock {
            val tekrar = dzSitemapHarita
            if (tekrar != null && System.currentTimeMillis() - dzSitemapZaman < 6 * 3600_000L) return@withLock tekrar
            val tablo = mutableMapOf<String, MutableMap<Pair<Int, Int>, DzBolum>>()
            try {
                val basliklar = mapOf(
                    "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36",
                    "Accept" to "*/*", "Accept-Language" to "tr-TR,tr;q=0.9"
                )
                val indeks = app.get("$mainUrl/sitemap-index.xml", timeout = 15, headers = basliklar).text
                val parcalar = Regex("""<loc>\s*(https?://[^<]+/sitemap\d+\.xml)\s*</loc>""")
                    .findAll(indeks).map { it.groupValues[1] }.toList()
                val desen = Regex("""^(.+?)-(\d+)x(\d+)(?:-[a-z0-9]+)?$""")
                for (grup in parcalar.chunked(10)) {
                    val metinler = coroutineScope {
                        grup.map { u ->
                            async {
                                runCatching {
                                    withTimeoutOrNull(15000L) { app.get(u, timeout = 15, headers = basliklar).text }
                                }.getOrNull().orEmpty()
                            }
                        }.awaitAll()
                    }
                    for (metin in metinler) {
                        if (metin.isEmpty()) continue
                        for (m in Regex("""<loc>\s*(https?://[^<]+/bolum/[^<]+)\s*</loc>""").findAll(metin)) {
                            val tam = m.groupValues[1]
                            val slug = tam.substringAfterLast("/").trim()
                            val p = desen.find(slug) ?: continue
                            val taban = p.groupValues[1]
                            val s = p.groupValues[2].toIntOrNull() ?: continue
                            val b = p.groupValues[3].toIntOrNull() ?: continue
                            tablo.getOrPut(taban) { mutableMapOf() }.putIfAbsent(s to b, DzBolum(s, b, tam))
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w("DiziPalOriginal", "sitemap okunamadi: ${e.message}")
            }
            val sonuc = tablo.mapValues { (_, v) -> v.values.sortedWith(compareBy({ it.sezon }, { it.sira })) }
            if (sonuc.isNotEmpty()) {
                dzSitemapHarita = sonuc
                dzSitemapZaman = System.currentTimeMillis()
            }
            sonuc
        }
    }

    private suspend fun apiBaslik(url: String, yedek: String): String {
        val gövde = url.substringAfterLast("/").trim()
        val taban = gövde.replace(Regex("""-c\d+$"""), "").replace('-', ' ').trim()
        if (taban.length >= 2) {
            val j = jsonApi("searchContent", JSONArray().put(taban), url)
            val dizi = j?.optJSONArray("result")
            if (dizi != null) {
                for (i in 0 until dizi.length()) {
                    val o = dizi.optJSONObject(i) ?: continue
                    if (o.optString("used_slug").trim('/') == url.substringAfter(mainUrl + "/").trim('/')) {
                        val ad = o.optString("object_name").trim()
                        if (ad.isNotEmpty()) return ad
                    }
                }
            }
        }
        return yedek
    }

    private fun guzelSlug(s: String): String = s.replace('-', ' ').trim()
        .split(" ").filter { it.isNotEmpty() }
        .joinToString(" ") { w -> w.replaceFirstChar { c -> c.uppercase() } }

    override suspend fun load(url: String): LoadResponse? {
        // * 2026-12-25: bolum URL'si dogrudan loadLinks'e verilir; bazi akislarda load
        // * cagrilirsa HTML/Cloudflare'a girmeden hizli bir oynatma kaydi don.
        if (url.contains("/bolum/")) {
            val slug = url.substringAfterLast("/").trim()
            val baslik = apiBaslik(url, guzelSlug(slug.replace(Regex("""-\d+x\d+.*$"""), "")))
            val se = Regex("""-(\d+)x(\d+)""").find(slug)
            val ad = if (se != null) "$baslik ${se.groupValues[1]}. Sezon ${se.groupValues[2]}. Bölüm" else baslik
            return newMovieLoadResponse(ad, url, TvType.Movie, url)
        }
        // * 2026-12-25 HIZLI YOL: API/sitemap'ten donen /series/<slug> ve /movies/<slug>
        // * adresleri HTML'e (Cloudflare challenge + WebView) HIC gitmeden cozulur.
        // * Boylece detay sayfasi da aninda acilir.
        if ((url.contains("/series/") || url.contains("/movies/")) && !url.contains("?")) {
            val slug = url.substringAfterLast("/").trim()
            val base = slug.replace(Regex("""-c\d+$"""), "")
            val baslik = apiBaslik(url, guzelSlug(base))
            if (url.contains("/series/")) {
                val harita = sitemapHarita()
                // * Bazi seri slug'lari "ahsoka-01-c01", "alikara-2026-36" gibi ayni
                // * bolum tabani + kopya son eki tasiyor. Once tam taban, sonra kopya
                // * ekleri atilmis taban aranir.
                val alternatif = slug.replace(Regex("""-c\d+$"""), "").replace(Regex("""-\d+$"""), "")
                val bolumKaynagi = harita[base] ?: harita[alternatif] ?: emptyList()
                val bolumler = bolumKaynagi.map { k ->
                    newEpisode(k.url) {
                        this.name = "${k.sira}. Bölüm"
                        this.season = k.sezon
                        this.episode = k.sira
                    }
                }
                if (bolumler.isNotEmpty()) {
                    Log.d("DiziPalOriginal", "load hizli: $baslik -> ${bolumler.size} bolum (sitemap)")
                    return newTvSeriesLoadResponse(baslik, "$mainUrl/series/$slug", TvType.TvSeries, bolumler)
                }
                // * Sitemap'te bolum bulunamazsa eski HTML yoluna dusulur (nadir).
            } else {
                Log.d("DiziPalOriginal", "load hizli film: $baslik")
                return newMovieLoadResponse(baslik, "$mainUrl/movies/$slug", TvType.Movie, url)
            }
        }
        // * 2026-11-04 KRITIK TASARIM DEGISIKLIGI (olculdu, t107 "Konu BulunamadÄ±"):
        // * 2026-11-04 KRITIK TASARIM DEGISIKLIGI (olculdu, t107 "Konu Bulunamadı"):
        // *   /dizi/<slug>                  -> 404
        // *   /dizi/<slug>/1-sezon/1-bolum -> 200 ama ICINDE YALNIZCA TVEpisode JSON-LD var
        // *        (+ "Son Bolumler" listesinde 6 link). TVSeason/TVSeries YOK.
        // *        -> "JSON-LD: 0 sezon, 0 bolum" -> RVM episodes bos -> "Çok yakında".
        // *   /dizi/<slug>-dizi-izle        -> 200, TVSeries + containsSeason[].episode[] TAM liste.
        // * 2026-12-18: site Next.js'te /series/<slug> ve /movies/<slug> yollarina gecti.
        // *   /series/from-c04 200: TVSeries -> containsSeason 4 sezon x 10 bolum = 40 bolum
        // *   (bolum URL'leri /bolum/from-4x1, /bolum/from-1x1-c20 vb.) — JSON-LD hala ayni
        // *   sema; sadece URL'ler yeni. /dizi/ ve /film/ eski adlar icin korunur.
        val bolumSayfasi = url.contains("/dizi/") && Regex("""/\d+-sezon/\d+-bolum""").containsMatchIn(url)
        val seriSlug = url.split("/dizi/").lastOrNull()?.split("/")?.take(1)?.firstOrNull()
        val seriUrl = if (url.contains("/series/")) {
            // * 2026-12-18: yeni seri yollari /series/<slug>; slug'a "-dizi-izle" EKLEME.
            url
        } else {
            seriSlug?.let { "${mainUrl}/dizi/${seriIzi(it)}" } ?: url
        }

        val document = app.get(
            if (bolumSayfasi) seriUrl else url,
            interceptor = interceptor, headers = getHeaders(mainUrl), timeout = 20000L
        ).document

        // * Yeni tasarimda baslik: <h1>4. Bölüm — 10 Bin Adım (10 Bin Adim) 3. Sezon 4. Bölüm İzle</h1>
        val h1 = document.selectFirst("h1")?.text()?.trim() ?: ""
        val poster = document.selectFirst("img[class*=poster]")?.attr("src")
            ?: document.selectFirst("meta[property=og:image]")?.attr("content")?.trim()?.ifBlank { null }
        val description = document.selectFirst("meta[name=description]")?.attr("content")?.trim()?.ifBlank { null }
            ?: document.selectFirst("meta[property=og:description]")?.attr("content")?.trim()
        val score = document.selectXpath("//*[contains(text(),'IMDB')]/following-sibling::*[1]")
            .text().trim().ifBlank { null }?.let { Score.from10(it) }

        if (url.contains("/dizi/") || url.contains("/series/")) {
            // * Seri adini h1'den turet: "4. Bölüm — 10 Bin Adım (10 Bin Adim) 3. Sezon 4. Bölüm İzle"
            val temiz = h1.substringAfter("— ").substringBefore(" (")
                .ifBlank { h1.substringBefore(" izle") }
                .ifBlank { "Bölüm" }
                .trim()
            val seriKok = seriUrl

            // * 2026-11-01 KRITIK: sayfada yalnizca ~5 "son bolum" linki var; TUM sezon/bolum
            // * listesi JSON-LD (schema.org TVSeason) icinde gomulu. Ornek: The Mentalist
            // * -> 7 sezon, her biri numberOfEpisodes + episode[].url. Bu blok olmadan
            // * kullanici sadece ilk 5 bolumu goruyordu (liste bos geliyordu).
            val bolumler = mutableListOf<Episode>()

            // 1) JSON-LD: TVSeason -> episode[]
            // * Sayfada BIRDEN FAZLA ld+json blogu var; birlestirip parse etmek GECERSIZ JSON
            // * olur. Her blok ayri ayri cozulur.
            run {
                val bloklar = document.select("script[type=application/ld+json]")
                    .map { it.data().trim() }
                    .filter { it.isNotBlank() }
                var toplamSezon = 0
                var eklenen = 0

                fun sezonlariTopla(o: Any?, hedef: MutableList<JSONObject>) {
                    when (o) {
                        is JSONObject -> {
                            when (o.optString("@type")) {
                                "TVSeason" -> hedef.add(o)
                                "TVSeries" -> {
                                    // * 2026-11-01: containsSeason TEK nesne ya da DIZI olabilir.
                                    // * Sadece optJSONArray kullanmak tek sezonlu dizilerde 0
                                    // * sonuc veriyordu (nocturne, balaraw). Ikisini de destekle.
                                    val cs = o.opt("containsSeason")
                                    when (cs) {
                                        is org.json.JSONArray -> for (i in 0 until cs.length()) {
                                            cs.optJSONObject(i)?.let { hedef.add(it) }
                                        }
                                        is JSONObject -> hedef.add(cs)
                                    }
                                }
                            }
                            o.optJSONArray("@graph")?.let { arr ->
                                for (i in 0 until arr.length()) sezonlariTopla(arr.opt(i), hedef)
                            }
                        }
                        is org.json.JSONArray -> {
                            for (i in 0 until o.length()) sezonlariTopla(o.opt(i), hedef)
                        }
                    }
                }

                for (blok in bloklar) {
                    val sezonlar = mutableListOf<JSONObject>()
                    try {
                        val kok: Any = if (blok.startsWith("[")) org.json.JSONArray(blok) else JSONObject(blok)
                        sezonlariTopla(kok, sezonlar)
                    } catch (e: Exception) {
                        Log.e("DiziPalOriginal", "JSON-LD blok cozulemedi: ${e.message}")
                        continue
                    }
                    toplamSezon += sezonlar.size
                    for (sz in sezonlar) {
                        val szNo = sz.optInt("seasonNumber", 0).takeIf { it > 0 }
                        val eps = sz.optJSONArray("episode") ?: continue
                        for (i in 0 until eps.length()) {
                            val ep = eps.optJSONObject(i) ?: continue
                            val epUrl = fixUrlNull(ep.optString("url").trim()) ?: continue
                            // * 2026-12-18: yeni URL'ler /bolum/from-4x1, /bolum/from-1x1-c20
                            // *   biciminde; eski /dizi/<slug>/4-sezon/1-bolum de desteklenir.
                            // *   episodeNumber alani varsa veya slug'da -SxE varsa ayikla.
                            val sx = Regex("""-(\d+)x(\d+)(?:-[a-z0-9]+)?/?$""").find(epUrl)
                            if (!epUrl.contains("-sezon") && sx == null) continue
                            val s = szNo
                                ?: Regex("""/(\d+)-sezon/""").find(epUrl)?.groupValues?.get(1)?.toIntOrNull()
                                ?: sx?.groupValues?.get(1)?.toIntOrNull()
                            val b = ep.optInt("episodeNumber", 0).takeIf { it > 0 }
                                ?: Regex("""/(\d+)-bolum""").find(epUrl)?.groupValues?.get(1)?.toIntOrNull()
                                ?: sx?.groupValues?.get(2)?.toIntOrNull()
                            if (s == null || b == null) continue
                            val ad = ep.optString("name").trim().ifBlank { "$b. Bölüm" }
                            bolumler.add(newEpisode(epUrl) {
                                this.name    = ad
                                this.season  = s
                                this.episode = b
                            })
                            eklenen++
                        }
                    }
                }
                Log.d("DiziPalOriginal", "JSON-LD: $toplamSezon sezon, $eklenen bolum")
            }

            // 2) Yedek: sayfadaki bolum linkleri (JSON-LD yoksa)
            if (bolumler.isEmpty()) {
                // * 2026-12-18: yeni bolum linkleri /bolum/<slug>-<S>x<E> biciminde:
                // *   /bolum/from-4x1, /bolum/esref-tek-1x1, /bolum/from-1x1-c20 (ek suffix).
                // *   Eski /dizi/slug/4-sezon/1-bolum yapisi da korunur.
                bolumler.addAll(document.select("a[href*=/bolum/]").mapNotNull { el ->
                    val href = fixUrlNull(el.attr("href")) ?: return@mapNotNull null
                    val m = Regex("""-(\d+)x(\d+)(?:-[a-z0-9]+)?/?$""").find(href) ?: return@mapNotNull null
                    val sezon = m.groupValues[1].toIntOrNull() ?: return@mapNotNull null
                    val bolum = m.groupValues[2].toIntOrNull() ?: return@mapNotNull null
                    val ep = newEpisode(href) {
                        val aria = el.attr("aria-label").trim()
                        this.name    = aria.ifBlank { el.attr("title").removeSuffix(" izle").trim() }
                            .ifBlank { "Bölüm $bolum" }
                        this.season  = sezon
                        this.episode = bolum
                    }
                    ep
                })
            }
            if (bolumler.isEmpty()) {
                bolumler.addAll(document.select("a[href*=/dizi/]").mapNotNull { el ->
                    val href = fixUrlNull(el.attr("href")) ?: return@mapNotNull null
                    val sezon = Regex("""/(\d+)-sezon/""").find(href)?.groupValues?.get(1)?.toIntOrNull()
                    val bolum = Regex("""/(\d+)-bolum/?""").find(href)?.groupValues?.get(1)?.toIntOrNull()
                    if (sezon == null || bolum == null) return@mapNotNull null
                    newEpisode(href) {
                        val aria = el.attr("aria-label").trim()
                        this.name    = aria.ifBlank { el.attr("title").removeSuffix(" izle").trim() }
                            .ifBlank { "Bölüm $bolum" }
                        this.season  = sezon
                        this.episode = bolum
                    }
                })
            }

            val sirali = bolumler.distinctBy { it.data }
                .sortedWith(compareBy({ it.season ?: 0 }, { it.episode ?: 0 }))

            return newTvSeriesLoadResponse(temiz, seriKok, TvType.TvSeries, sirali) {
                this.posterUrl = poster
                this.plot      = description
                this.score     = score
            }
        }

        // * Film detay sayfasi
        val filmBaslik = h1.substringBefore(" izle").ifBlank { document.title() }
        return newMovieLoadResponse(filmBaslik, url, TvType.Movie, url) {
            this.posterUrl = poster
            this.plot      = description
            this.score     = score
        }
    }

    // 2. LOAD LINKS: 2026-11-03 TAMAMEN YENI AKIS (olculdu, tarayici + urllib dogrulandi)
    //
    //  ESKI (artik YOK): div[data-rm-k=true] -> AES/PBKDF2 -> iframe
    //  YENI (Next.js RSC):
    //    1) Bolum sayfasinda "enc":{ciphertext,iv,salt} + "k":"<passphrase>" alanlari var
    //       (JSON icinde tek seviye kacisli: \"ciphertext\" -> once \\" -> " normalizasyonu)
    //    2) PBKDF2WithHmacSHA512(passphrase, salt, 999 iter, 256 bit) -> AES-256-CBC(iv)
    //       sifreli metin Base64. Sonuc iframe URL'i (//four.dplayer82.site/iframe.php?v=...)
    //    3) o iframe -> window.NP_CONFIG.sources[0].master (nm.php?v=...)
    //    4) master -> #EXT-X-STREAM-INF varyantlari (720p / 1080p) nl.php?v=...
    //  olculen: master 2197 B, varyant manifest 33824 B, segmentler lkm-*.com/f/...
    //
    //  NOT: Playwright GEREKMEZ; saf HTTP ile calisir (Android CloudStream icinde de).
    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        Log.d("DiziPalOriginal", "--> loadLinks: $data")

        // * 2026-12-25: episode sayfasi Cloudflare managed challenge donduruyor. Cozum
        // * CloudStream WebView tabanli CloudflareKiller; ilk cozum 20 sn'yi asabiliyordu
        // * (kullanici: "yine ayni uzun sure yukleniyorda kalip timeout veriyor").
        // * Bu yuzden HTML isteklerine 60 sn sure veriliyor. Ana liste/arama/detay artik
        // * HTML'e hic gitmiyor (JSON API + feed + sitemap), bu yol yalniz oynatma icin.
        val sayfa = app.get(data, interceptor = interceptor, headers = getHeaders(mainUrl), timeout = 60000L).text
        // * RSC payload'i JSON icinde kacisli; tek seviye normalizasyon yeterli
        val norm = sayfa.replace("\\\"", "\"")

        val ciphertext = Regex(""""ciphertext"\s*:\s*"([^"]+)"""").find(norm)?.groupValues?.get(1)
        val ivHex      = Regex(""""iv"\s*:\s*"([0-9a-fA-F]{32})"""").find(norm)?.groupValues?.get(1)
        val saltHex    = Regex(""""salt"\s*:\s*"([0-9a-fA-F]{64,})"""").find(norm)?.groupValues?.get(1)
        val passphrase = Regex(""""k"\s*:\s*"([A-Za-z0-9+/=]{40,})"""").find(norm)?.groupValues?.get(1)

        if (ciphertext == null || ivHex == null || saltHex == null || passphrase == null) {
            Log.e("DiziPalOriginal", "--> enc/k alanlari bulunamadi (tasarim degismis olabilir)")

            // * Yedek: eski sifreli div hala varsa onu dene
            val eskiMetin = Jsoup.parse(sayfa).selectFirst("div[data-rm-k=true]")?.text() ?: ""
            if (eskiMetin.isNotEmpty()) {
                val eskiUrl = decryptEski(eskiMetin)
                if (eskiUrl.isNotEmpty()) return oynat(eskiUrl, data, subtitleCallback, callback)
            }
            return false
        }

        val iframeUrl = try {
            val salt = saltHex.decodeHex()
            val iv = ivHex.decodeHex()
            val sifre = android.util.Base64.decode(ciphertext, android.util.Base64.DEFAULT)

            val factory = javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA512")
            val spec = javax.crypto.spec.PBEKeySpec(passphrase.toCharArray(), salt, 999, 256)
            val secret = javax.crypto.spec.SecretKeySpec(factory.generateSecret(spec).encoded, "AES")

            val cipher = javax.crypto.Cipher.getInstance("AES/CBC/PKCS5Padding")
            cipher.init(javax.crypto.Cipher.DECRYPT_MODE, secret, javax.crypto.spec.IvParameterSpec(iv))

            var url = String(cipher.doFinal(sifre), Charsets.UTF_8).replace("\\/", "/").trim()
            url = when {
                url.startsWith("//") -> "https:$url"
                url.startsWith("://") -> "https$url"
                !url.startsWith("http") -> "https://$url"
                else -> url
            }
            Log.d("DiziPalOriginal", "--> sifre cozuldu: $url")
            url
        } catch (e: Exception) {
            Log.e("DiziPalOriginal", "--> sifre cozme hatasi: ${e.message}")
            ""
        }

        if (iframeUrl.isEmpty()) return false
        return oynat(iframeUrl, data, subtitleCallback, callback)
    }

    // * dplayer iframe -> NP_CONFIG.sources[].master -> master m3u8 varyantlari
    private suspend fun oynat(
        iframeUrl: String,
        referer: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val iframeHtml = try {
            app.get(iframeUrl, headers = getHeaders(referer), timeout = 20000L).text
        } catch (e: Exception) {
            Log.e("DiziPalOriginal", "--> iframe alinamadi: ${e.message}")
            return false
        }

        // * 2026-12-18 OLCUM (canli): sn.dplayer82.site NM_CONFIG'i aldi,
        // *   gate PoW cozuldu ama nm.php 404 dondu. KOK NEDEN: nm.php/nl.php, gate "p"
        // *   dogru olsa bile Referer MUTLAKA iframe.php URL'i olmak istiyor.
        // *   taban sayfa (dizipal bolum) Referer'i -> HTTP 404 / 0 bayt;
        // *   iframe.php Referer'i -> HTTP 200 master 2403 B + varyant 210781 B + TS 0x47.
        // *   Bu yuzden dplayer82 isteklerinde referer'i iframe URL'i yapiyoruz;
        // *   diger durumlarda davranis ayni kalir. (Referer'in v= token'i onemsiz:
        // *   https://sn.dplayer82.site/ ve https://sn.dplayer82.site/iframe.php da 200.)
        val dplayerReferer = if (iframeUrl.contains("dplayer82.site")) iframeUrl else referer
        if (dplayerReferer != referer) Log.d("DiziPalOriginal", "--> dplayer referer iframe URL'e cevrildi")

        // * 2026-11-03 OLCUM: dplayer82.site/multiplayer.php artik NP_CONFIG uretmiyor.
        // * Yeni yuk (361 KB) dogrudan player scripti + "apiUrl" / "sources:[{file:...}]":
        // *   apiUrl: https://dplayer82.site/source2.php?v=UzFsMDZ...
        // *   sources:[{file:"https://dplayer82.site/master.m3u8?v=cHVQSnhE..."}]
        // * Eski NP_CONFIG hala cikarsa onu kullaniyoruz (geriye donuk uyum).

        val cfgMetni = Regex("""window\.NP_CONFIG\s*=\s*(\{.*?\})\s*;?\s*\n""", RegexOption.DOT_MATCHES_ALL)
            .find(iframeHtml)?.groupValues?.get(1)
            ?: Regex("""window\.NP_CONFIG\s*=\s*(\{.*?\})\s*</script>""", RegexOption.DOT_MATCHES_ALL)
                .find(iframeHtml)?.groupValues?.get(1)

        if (cfgMetni != null) {
            val npSonuc = npConfigCoz(cfgMetni, iframeUrl, subtitleCallback, callback, iframeHtml)
            if (npSonuc) return true
            Log.w("DiziPalOriginal", "--> NP_CONFIG ise yaramadi, yeni akis denenecek")
        } else {
            Log.d("DiziPalOriginal", "--> NP_CONFIG yok (yeni player yuku, ${iframeHtml.length} bayt)")
        }

        // * YENI AKIS: player yukunden dogrudan kaynak adresi cikar
        if (yeniAkisCoz(iframeHtml, iframeUrl, subtitleCallback, callback)) return true

        // * Son sans: iframe'i extractora ver
        Log.w("DiziPalOriginal", "--> kaynak cikarilamadi, extractora devrediliyor")
        DizipalPlayer().getUrl(iframeUrl, dplayerReferer, subtitleCallback, callback)
        return true
    }

    // * ESKI akis: window.NP_CONFIG = {"sources":[{"master":"...","quality":"..."}]}
    private suspend fun npConfigCoz(
        cfgMetni: String,
        iframeUrl: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
        iframeHtml: String? = null
    ): Boolean {
        var bulundu = false
        try {
            val cfg = JSONObject(cfgMetni)
            val kaynaklar = cfg.optJSONArray("sources") ?: return false

            // * 2026-11-09 OLCUM: dplayer82.site player'i artik "gate" proof-of-work istiyor.
            // *   NP_CONFIG icinde:  "gate":{"n":"MQ9cFiWmde9t","b":12}
            // *   gate YOKSA veya p eklenmezse  nm.php  HTTP 404, govde 0 bayt donuyor.
            // *   p eklendiginde: nm.php -> 200, 2383 B master m3u8.
            // * Cozum np.js icindeki window.NP_GATE ile BIREBIR ayni:
            // *   _pncn = "3ehfXg-c2f"  (String.fromCharCode(51,101,104,102,88,103,45,99,50,102))
            // *   i=0..1e8: _awf = i.toString(36)      // 36 TABAN, ondalik degil
            // *              SHA-256(n + _pncn + _awf + _pncn)
            // *              (hash_kelime[5] & 4095) == 0  ise _awf doner
            // *   hash_kelime[5] = ozet[20..24] big-endian uint32 (JS'te isaretli int; & 4095
            // *   dusuk 12 biti aldigi icin isaret farki sonucu degistirmiyor).
            // * Olculen: n="NIthc6IApA2d" -> p="1yz" (i=2555). Bazi n'lerde sifir aday cikabiliyor;
            // * o durumda ham master yine deneniyor (asagida).
            val gateProof = gateCoz(cfg.optJSONObject("gate"), iframeHtml)

            for (i in 0 until kaynaklar.length()) {
                val kaynak = kaynaklar.optJSONObject(i) ?: continue
                var master = kaynak.optString("master").trim()
                if (master.isEmpty()) continue

                if (gateProof != null && !master.contains("&p=")) {
                    master = "$master&p=$gateProof"
                    Log.d("DiziPalOriginal", "--> gate cozuldu (p=$gateProof), master: ${master.take(90)}…")
                }

                val varyantlar = masterVaryantlari(master, iframeUrl)
                if (varyantlar.isEmpty()) continue

                val kalite = kaynak.optString("quality").ifBlank { "Orijinal" }
                for ((sira, v) in varyantlar.withIndex()) {
                    // * 2026-11-10 KRITIK: varyant adresi de (nl.php) gate "p" istiyor.
                    // * Eksik verilirse player "bad io http error 2004" / 404 aliyor.
                    // * masterVaryantlari zaten p'yi ekliyor; yine de garanti altina aliyoruz.
                    var varyantUrl = v
                    if (gateProof != null && !varyantUrl.contains("&p=") && !varyantUrl.contains("?p=")) {
                        varyantUrl = "$varyantUrl&p=$gateProof"
                    }
                    callback(
                        newExtractorLink(
                            source = this.name,
                            name = if (varyantlar.size > 1) "${this.name} · $kalite #$sira" else "${this.name} · $kalite",
                            url = varyantUrl,
                            type = ExtractorLinkType.M3U8
                        ) {
                            this.referer = iframeUrl
                            this.quality = if (varyantUrl.contains("1080")) 1080 else if (varyantUrl.contains("720")) 720 else 0
                        }
                    )
                }
                bulundu = true
            }
        } catch (e: Exception) {
            Log.e("DiziPalOriginal", "--> NP_CONFIG parse hatasi: ${e.message}")
        }
        return bulundu
    }

    // * YENI akis: player yukunden "sources:[{file:..}]" / "apiUrl" / "master.m3u8" cikar
    private suspend fun yeniAkisCoz(
        iframeHtml: String,
        iframeUrl: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        // * 2026-11-04: CloudStream'in KENDI calisan extractoru "DPlayer (Auto)" = ContentX.
        // * ContentXExtractor.kt'yi baksmali ile soktum; gercek zinciri su:
        // *   1) iframe HTML icinde  window.openPlayer('<VID>')  -> VID
        // *   2) GET  https://dplayer82.site/source2.php?v=<VID>   (mainUrl + "/source2.php?v=" + VID)
        // *   3) cevap KACISLI JSON:  \"file\":\"<m3u8>\",\"label\":\"<etiket>\"
        // *   4) her eslesme icin ExtractorLink(referer = iframeUrl, quality = Unknown)
        // *   5) ek olarak  ,\"<vtt>\",\"Türkçe...\"  -> altyazi
        // * Onceki halimiz normallesmis metinde "sources:[{file:..}]" ariyordu; yeni yukte
        // * boyle bir sey YOK, o yuzden hep "kaynak bulunamadi" diyordu.
        val norm = iframeHtml.replace("\\/", "/")

        val kaynaklar = mutableListOf<String>()
        val gorulen = mutableSetOf<String>()

        /** source2.php cevabini (veya herhangi bir player yukunu) ayristirir. */
        fun ayristir(metin: String, etiketOnek: String) {
            // * 2026-11-04 GERCEK GOVDE (source2.php, 2769 B):
            // *   {"state":true,"expired":false,"playlist":[{"sources":[
            // *     {"default":false,"type":"hls","title":"Türkçe Altyazı",
            // *      "mimeType":"application/vnd.apple.mpegurl",
            // *      "file":"https:\/\/dplayer82.site\/m.php?v=cHVQ..."}]}]}
            // * Yani: normal JSON, sadece "\\/" kacisli. Dosya adi m.php / master.m3u8
            // * olabiliyor -> ".m3u8" sartı KOYMAYACAGIZ.
            val desen = Regex(""""file"\s*:\s*"([^"]+)"""")
            desen.findAll(metin).forEach { eslesme ->
                var adres = eslesme.groupValues[1]
                    .replace("\\/", "/")
                    .replace("\\u0026", "&")
                    .replace("\\", "")
                    .trim()
                if (adres.isBlank()) return@forEach
                adres = when {
                    adres.startsWith("//") -> "https:$adres"
                    !adres.startsWith("http") -> "https://$adres"
                    else -> adres
                }
                if (gorulen.add(adres)) {
                    Log.d("DiziPalOriginal", "--> kaynak bulundu ($etiketOnek): $adres")
                    kaynaklar.add(adres)
                }
            }
        }

        // * ADIM 1: window.openPlayer('<VID>')
        val videoId = Regex("""window\.openPlayer\(\s*['"]([^'"]+)['"]""")
            .find(norm)?.groupValues?.get(1)
        Log.d("DiziPalOriginal", "--> openPlayer id: $videoId")

        // * ADIM 2: <mainUrl>/source2.php?v=<VID>
        if (!videoId.isNullOrBlank()) {
            // * dikkat: substringBefore("/") "https:" birakir -> sema + host'u elle ayir
            val taban = run {
                val semaSon = iframeUrl.indexOf("://")
                if (semaSon <= 0) return@run mainUrl
                val kalan = iframeUrl.substring(semaSon + 3)
                val host = kalan.substringBefore("/")
                if (host.isBlank()) mainUrl else "${iframeUrl.substring(0, semaSon)}://$host"
            }
            val tunel = "$taban/source2.php?v=$videoId"
            Log.d("DiziPalOriginal", "--> source2: $tunel")
            try {
                val cevap = app.get(tunel, headers = getHeaders(iframeUrl), timeout = 20000L).text
                Log.d("DiziPalOriginal", "--> source2 cevabi ${cevap.length} bayt")
                ayristir(cevap, "source2")
            } catch (e: Exception) {
                Log.e("DiziPalOriginal", "--> source2 alinamadi: ${e.message}")
            }
        }

        // * 2026-11-27 YENI YOL (dizipal1829 + dplayer82 np.js):
        // * Chrome net-export kaydindan OLCULEN gercek zincir:
        // *   iframe.php?v=<tok>            -> 200 (HTML, np.js yukler)
        // *   nm.php?v=<tok>                -> 200 master manifest
        // *   nl.php?v=<tok>   (x3)         -> 200 varyant manifestleri
        // *   nsub.php?v=<tok>              -> altyazi
        // *   lkm-<rastgele>.<rastgele>.com/f/.../CDawb750.jpg?v=1 -> segment (MPEG-TS)
        // * ONEMLI: bu token'lar adres cubuguna yapistirilinca 404 donuyor; yalnizca
        // *   Referer = iframe URL iken calisiyorlar. Bu yuzden AYNI iframe HTML'i icinden
        // *   cikarilip, referer = iframeUrl ile cagriliyor.
        // * Eski openPlayer/source2.php yolu ARTIK YOK, ama fallback olarak birakildi.
        fun phpTokenlariCikar(metin: String, ad: String): MutableList<String> {
            val bulunan = mutableListOf<String>()
            // * hem "nm.php?v=..." hem "nm.php\/v?..." hem kacisli bicimler
            val desen = Regex(
                """(?:^|[/"'\s])""" + ad + """(?:\.php)?\??[^"'\s]*?v=([A-Za-z0-9_\-]{20,})"""
            )
            desen.findAll(metin).forEach { m ->
                val tok = m.groupValues[1]
                if (!bulunan.contains(tok)) bulunan.add(tok)
            }
            return bulunan
        }

        val nmTokenlar = phpTokenlariCikar(norm, "nm")
        val nlTokenlar = phpTokenlariCikar(norm, "nl")
        Log.d("DiziPalOriginal", "--> nm token: ${nmTokenlar.size}, nl token: ${nlTokenlar.size}")

        val dplayerTaban = run {
            val semaSon = iframeUrl.indexOf("://")
            if (semaSon <= 0) return@run "https://four.dplayer82.site"
            val kalan = iframeUrl.substring(semaSon + 3)
            val host = kalan.substringBefore("/")
            if (host.isBlank()) "https://four.dplayer82.site"
            else "${iframeUrl.substring(0, semaSon)}://$host"
        }

        if (nmTokenlar.isNotEmpty() || nlTokenlar.isNotEmpty()) {
            for (tok in nmTokenlar) {
                val masterUrl = "$dplayerTaban/nm.php?v=$tok"
                Log.d("DiziPalOriginal", "--> NM deneniyor: ${masterUrl.take(80)}…")
                try {
                    val govde = app.get(masterUrl, headers = getHeaders(iframeUrl), timeout = 20000L).text
                    if (govde.contains("#EXT", ignoreCase = true) || govde.contains(".m3u8")) {
                        Log.d("DiziPalOriginal", "--> NM manifest ${govde.length} bayt")
                        // * master -> varyantlari cikar (nl.php adresleri master icinde)
                        for (v in masterVaryantlari(masterUrl, iframeUrl)) {
                            if (gorulen.add(v)) kaynaklar.add(v)
                        }
                        if (kaynaklar.isEmpty()) {
                            for (v in phpTokenlariCikar(govde, "nl")) {
                                val vu = "$dplayerTaban/nl.php?v=$v"
                                if (gorulen.add(vu)) kaynaklar.add(vu)
                            }
                        }
                        // * master'in kendisi de calisiyorsa ekle (CloudStream master'i cozer)
                        if (kaynaklar.isEmpty() && gorulen.add(masterUrl)) kaynaklar.add(masterUrl)
                    } else {
                        Log.w("DiziPalOriginal", "--> NM manifest degil (${govde.length} bayt)")
                    }
                } catch (e: Exception) {
                    Log.e("DiziPalOriginal", "--> NM alinamadi: ${e.message}")
                }
            }

            // * nm calismadiysa dogrudan nl token'lari (zaten varyant manifest)
            for (tok in nlTokenlar) {
                val varyantUrl = "$dplayerTaban/nl.php?v=$tok"
                if (gorulen.add(varyantUrl)) kaynaklar.add(varyantUrl)
            }

            // * ALTYAZI: nsub.php
            for (tok in phpTokenlariCikar(norm, "nsub")) {
                try {
                    subtitleCallback.invoke(
                        newSubtitleFile(
                            lang = "Türkçe",
                            url = "$dplayerTaban/nsub.php?v=$tok"
                        ) {
                            headers = mapOf("Referer" to iframeUrl)
                        }
                    )
                } catch (e: Exception) {
                    Log.w("DiziPalOriginal", "--> altyazi eklenemedi: ${e.message}")
                }
            }
        }

        // * ADIM 3: yukun kendisinde zaten m3u8 varsa onlari da al
        ayristir(norm, "")
        ayristir(norm, "gömülü")

        if (kaynaklar.isEmpty()) {
            Log.e("DiziPalOriginal", "--> yeni akista kaynak bulunamadi")
            return false
        }

        // * m.php?v=... bir MASTER manifest. Iceriginden varyantlari cikar.
        val nihaiListe = mutableListOf<Pair<String, ExtractorLinkType>>()
        for (aday in kaynaklar) {
            val tur = if (aday.contains(".m3u8")) ExtractorLinkType.M3U8
            else if (aday.contains(".mp4")) ExtractorLinkType.VIDEO
            else ExtractorLinkType.M3U8

            if (aday.contains("master.m3u8") || Regex("""/m\.php\?""").containsMatchIn(aday)) {
                val varyantlar = masterVaryantlari(aday, iframeUrl)
                Log.d("DiziPalOriginal", "--> master varyant sayisi: ${varyantlar.size}")
                for (v in varyantlar) nihaiListe.add(v to tur)
            } else {
                nihaiListe.add(aday to tur)
            }
        }

        for ((sira, cift) in nihaiListe.withIndex()) {
            val (url, tur) = cift
            callback(
                newExtractorLink(
                    source = this.name,
                    name = if (nihaiListe.size > 1) "${this.name} · Sunucu #${sira + 1}" else "${this.name} · Ana Sunucu",
                    url = url,
                    type = tur
                ) {
                    this.referer = iframeUrl
                    this.quality = Qualities.Unknown.value
                }
            )
        }

        // * Altyazilar:  ,\"<adres>\"  ,\"Türkçe...\"  (ContentX ile ayni desen)
        Regex(""",\\"([^\']+)\\",\\"Türkçe""").findAll(norm).forEach { eslesme ->
            val adres = fixUrl(eslesme.groupValues[1].replace("\\", ""))
            subtitleCallback(SubtitleFile(lang = "Türkçe", url = adres))
        }

        return true
    }

    // * ".../ujgwfx4lhhpt_,n,h,.urlset/master.m3u8?v=..." -> ".../ujgwfx4lhhpt_n/index-v1-a1.m3u8"
    private fun masterVaryantTuret(master: String): String? {
        return try {
            val kok = master.substringBefore("/master.m3u8")
            if (!kok.contains("/")) return null
            val yol = kok.substringBeforeLast("/")
            val dosya = kok.substringAfterLast("/")
            val anahtar = dosya.substringBefore("_,")
            if (anahtar.isEmpty() || anahtar == dosya) return null
            "$yol/${anahtar}_n/index-v1-a1.m3u8"
        } catch (e: Exception) {
            null
        }
    }

    // * dplayer82.site "gate" proof-of-work cozucusu.
    // *
    // * 2026-11-10 OLCUM (CANLI): Algoritma DEGISTI. Eski surum artik 404 uretiyor.
    // *   ESKI (v118 ve oncesi): SHA-256(n + "3ehfXg-c2f" + i.toString(36) + "3ehfXg-c2f")
    // *                           -> kelime5 (= ozet[20..24]) & 4095 == 0
    // *   YENI (v119+): HTML'in ICINE gomulu window.NP_GATE override'i gecerli (np.js'teki
    // *                 fallback DEGIL). Sayfadaki gercek kod:
    // *     window.NP_GATE=function(_vy,_ego){
    // *       var _bmuq=String.fromCharCode(116,77,122,122,101,100,79,90,117,105); // "tMzzedOZui"
    // *       for(var _rt=0;_rt<1e8;_rt++){
    // *         var _ihd=_rt.toString(10);                                    // ONDALIK
    // *         if((_ego(_ihd+'|'+_bmuq+'|'+_vy)[7]>>>20)===0) return _ihd;   // 8. kelime
    // *       } return ""; };
    // *   Yani: SHA-256(i + "|" + SALT + "|" + n),  word[7] >>> 20 == 0  (ust 20 bit sifir)
    // *   SALT (_bmuq) her sayfada ayni: "tMzzedOZui". Yine de HTML'den OKUMAK daha guvenli;
    // *   bulunamazsa bu sabit kullanilir.
    // *   Olculen: n="fSv1rgp2NHfZ" -> p="7183" -> nm.php 200, 2383 B master.
    // * Donus: eklenmesi gereken "p" degeri; gate yoksa/cozulemezse null.
    private fun gateCoz(gate: JSONObject?, html: String? = null): String? {
        val n = gate?.optString("n")?.trim().orEmpty()
        if (n.isEmpty()) return null

        // * 2026-12-24 OLCUM (dizipal1611.com -> sn.dplayer82.site): NP_GATE yine degisti.
        // *   Artik sabit bicim yok; iframe'e gomulu gercek JS okunup uygulanir:
        // *     function(A,B){var S=String.fromCharCode(...);
        // *       for(var i=0;i<1e8;i++){var p=i.toString(10);
        // *         if((B(A+':'+S+':'+p)[7]>>>20)===0)return p;}}
        // *   Ornek: A="O_n5kULu_sCC", S="QYKrLJkaNu" -> p=11759 (SHA-256(n+':'+salt+':'+p),
        // *   ozet[7]>>>20 == 0, ondalik p). p'siz master 404 0 bayt; p ile master 2404 B.
        // *   Once bu dinamik cozucu denenir; eski sabit kurallar yedek olarak kalir.
        try {
            if (html != null) {
                dinamikGateCoz(n, html)?.let { return it }
            }
        } catch (e: Exception) {
            Log.w("DiziPalOriginal", "--> dinamik gate cozulemedi: ${e.message}")
        }

        // * 2026-12-18 OLCUM (canli, sn.dplayer82.site): NP_GATE kurali DEGISTI.
        // *   iframe'in icine gomulu gercek kod:
        // *     function(_cd,_yyq){var _wvzh=String.fromCharCode(50,115,54,75,52,104,103,74,75,89);
        // *       for(var _th=0;_th<1e8;_th++){var _qws=_th.toString(10);
        // *         if((_yyq(_wvzh+_cd+'.'+_qws)[7]>>>20)===0)return _qws;}return "";}
        // *   Yani: SHA-256( SALT + n + "." + p ), word[7] >>> 20 == 0.
        // *   (ESKI v127: SHA-256(p + "|" + SALT + "|" + n), ayni esik -> 404!)
        // *   SALT (String.fromCharCode) her sayfada degisebilir: HTML'den okunur.
        // *   n=gate.n, p ONDALIK (toString(10)).
        // *   Olculen: p=3415 -> master 200 2403 B, varyant 200, TS segment 0x47.
        var salt = "2s6K4hgJKY"
        try {
            if (html != null) {
                val m = Regex("""var\s+\w+\s*=\s*String\.fromCharCode\(([\d,\s]+)\)""").find(html)
                    ?: Regex("""String\.fromCharCode\(([\d,\s]+)\)""").find(html)
                val kodlar = m?.groupValues?.get(1)
                    ?.split(",")?.mapNotNull { it.trim().toIntOrNull() }
                if (!kodlar.isNullOrEmpty()) {
                    salt = kodlar.joinToString("") { it.toChar().toString() }
                }
            }
        } catch (e: Exception) {
            Log.w("DiziPalOriginal", "--> gate SALT okunamadi, sabit kullanilacak: ${e.message}")
        }

        val ozet = java.security.MessageDigest.getInstance("SHA-256")
        for (i in 0 until 30_000_000) {
            val aday = i.toString()
            // * YENI bicim: SALT + n + "." + p
            val h = ozet.digest("$salt$n.$aday".toByteArray(Charsets.UTF_8))
            val kelime7 = ((h[28].toInt() and 0xFF) shl 24) or
                          ((h[29].toInt() and 0xFF) shl 16) or
                          ((h[30].toInt() and 0xFF) shl 8)  or
                           (h[31].toInt() and 0xFF)
            if ((kelime7 ushr 20) == 0) {
                Log.d("DiziPalOriginal", "--> gate: n=$n p=$aday (i=$i, salt=$salt)")
                return aday
            }
        }
        // * ESKI bicim (geriye uyum): SHA-256(p + "|" + SALT + "|" + n)
        for (i in 0 until 5_000_000) {
            val aday = i.toString()
            val h = ozet.digest("$aday|$salt|$n".toByteArray(Charsets.UTF_8))
            val kelime7 = ((h[28].toInt() and 0xFF) shl 24) or
                          ((h[29].toInt() and 0xFF) shl 16) or
                          ((h[30].toInt() and 0xFF) shl 8)  or
                           (h[31].toInt() and 0xFF)
            if ((kelime7 ushr 20) == 0) {
                Log.d("DiziPalOriginal", "--> gate (eski bicim): n=$n p=$aday")
                return aday
            }
        }
        Log.w("DiziPalOriginal", "--> gate cozulemedi (n=$n), ham master denenecek")
        return null
    }

    // * 2026-12-24: iframe'deki window.NP_GATE fonksiyonunun gercek ifadesini uygular.
    // *   Desteklenen bicim: B(A + ':' + S + ':' + p) veya baska '+' birlesimi;
    // *   ayraclar tirnakli sabit, S=String.fromCharCode(...), p=i.toString(taban);
    // *   esik [kelime]>>>20 == 0 ya da [kelime]&4095 == 0. Donus: ondalik/tabanli p.
    private fun dinamikGateCoz(n: String, html: String): String? {
        val fn = Regex(
            """window\.NP_GATE\s*=\s*function\s*\(\s*(\w+)\s*,\s*(\w+)\s*\)\s*\{(.*?)\}\s*;""",
            RegexOption.DOT_MATCHES_ALL
        ).find(html) ?: return null
        val nParam = fn.groupValues[1]
        val cagriAdi = fn.groupValues[2]
        val kod = fn.groupValues[3]
        val saltVar = Regex("""var\s+(\w+)\s*=\s*String\.fromCharCode\(\s*([\d,\s]+)\)""").find(kod)
            ?: return null
        val salt = saltVar.groupValues[2].split(",").mapNotNull { it.trim().toIntOrNull() }
            .joinToString("") { it.toChar().toString() }
        val pVar = Regex("""var\s+(\w+)\s*=\s*(\w+)\.toString\(\s*(\d+)\s*\)""").find(kod)
            ?: return null
        val pAdi = pVar.groupValues[1]
        val taban = pVar.groupValues[3].toIntOrNull()?.takeIf { it == 10 || it == 36 } ?: return null
        val cagri = Regex(
            """\b""" + cagriAdi + """\s*\(\s*([^()]+?)\s*\)\s*\[\s*(\d+)\s*\]\s*(?:>>>\s*(\d+)|&\s*(\d+))"""
        ).find(kod) ?: return null
        val ifade = cagri.groupValues[1]
        val kelime = cagri.groupValues[2].toIntOrNull() ?: return null
        val kaydir = cagri.groupValues[3].toIntOrNull()
        val maske = cagri.groupValues[4].toIntOrNull()
        if (kelime < 0 || kelime > 7) return null
        val parcalar = ifade.split("+").map { it.trim() }.map { parca ->
            when {
                parca == nParam -> "N"
                parca == saltVar.groupValues[1] -> "S"
                parca == pAdi -> "P"
                parca.length >= 2 && (
                    (parca.startsWith("\"") && parca.endsWith("\"")) ||
                    (parca.startsWith("'") && parca.endsWith("'"))
                ) -> "L:" + parca.substring(1, parca.length - 1)
                else -> return null
            }
        }
        val ozet = java.security.MessageDigest.getInstance("SHA-256")
        for (i in 0 until 30_000_000) {
            val p = i.toString(taban)
            val sb = StringBuilder()
            for (parca in parcalar) {
                when {
                    parca == "N" -> sb.append(n)
                    parca == "S" -> sb.append(salt)
                    parca == "P" -> sb.append(p)
                    else -> sb.append(parca.removePrefix("L:"))
                }
            }
            val h = ozet.digest(sb.toString().toByteArray(Charsets.UTF_8))
            val ofs = kelime * 4
            val w = ((h[ofs].toInt() and 0xFF) shl 24) or
                    ((h[ofs + 1].toInt() and 0xFF) shl 16) or
                    ((h[ofs + 2].toInt() and 0xFF) shl 8) or
                    (h[ofs + 3].toInt() and 0xFF)
            val gecerli = when {
                kaydir != null -> (w ushr kaydir) == 0
                maske != null -> (w and maske) == 0
                else -> false
            }
            if (gecerli) {
                Log.d("DiziPalOriginal", "--> dinamik gate: n=$n p=$p (i=$i, taban=$taban, kelime=$kelime)")
                return p
            }
        }
        return null
    }

    // * master manifest -> #EXT-X-STREAM-INF varyantlari (yoksa master'in kendisi)
    // * 2026-11-09 OLCUM (canli, dizipal1825 -> sn.dplayer82.site):
    // *   nm.php?v=<tok>&p=<proof>  -> 200, 2383 B
    // *     #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="audio0",...,URI="https://sn.dplayer82.site/nl.php?v=..."
    // *     #EXT-X-STREAM-INF ...  -> nl.php?v=<VIDEO>  (ses grubu ayri nl.php)
    // *   varyant nl.php -> 200, 28694 B, 248 segment
    // *     segmentler: https://lkm-<rastgele>.t15jsn091o.com/f/.../6f315.jpg?v=1
    // *   seg -> 200, ilk8 = 47 40 11 10 00 42 f0 25  => MPEG-TS sync 0x47 DOGRULANDI
    // * Dikkat: EXT-X-MEDIA URI'leri de "nl.php" ve master gibi p istiyor olabilir; bu yuzden
    // * varyant listesine sadece STREAM-INF satirlarini aliyoruz (ses grubu CloudStream
    // * tarafindan master uzerinden zaten cozulur).
    private suspend fun masterVaryantlari(master: String, iframeUrl: String): List<String> {
        val varyantlar = mutableListOf<String>()
        // * 2026-12-18: dplayer82.site (sn.dplayer82.site) nm.php/nl.php, gate p dogru olsa bile
        // *   Referer MUTLAKA iframe.php URL'i olmak ister; taban sayfa referer'i -> 404.
        // *   sn.dplayer82.site kok URL'i da 200 kabul ediyor; iframe URL'i en guvenlisi.
        // * 2026-11-10: gate proof ("&p=") master'da var; varyant URL'lerine de TASINMALI.
        // * Master: ".../nm.php?v=XXX&p=7183" -> varyant: ".../nl.php?v=YYY" + "&p=7183"
        val gateP = Regex("""[&?]p=([^&]+)""").find(master)?.groupValues?.get(1)
        fun pEkle(u: String): String {
            if (gateP == null) return u
            if (u.contains("&p=") || u.contains("?p=")) return u
            return "$u&p=$gateP"
        }
        try {
            val man = app.get(master, headers = getHeaders(iframeUrl), timeout = 20000L).text
            if (man.contains("#EXT-X-STREAM-INF")) {
                val satirlar = man.lines()
                for (j in satirlar.indices) {
                    if (satirlar[j].startsWith("#EXT-X-STREAM-INF")) {
                        val sonraki = satirlar.getOrNull(j + 1)?.trim().orEmpty()
                        if (sonraki.isNotEmpty() && !sonraki.startsWith("#")) {
                            val ham = if (sonraki.startsWith("http")) sonraki else fixUrl(sonraki)
                            varyantlar.add(pEkle(ham))
                        }
                    }
                }
            } else if (man.contains("#EXTINF")) {
                // * Master zaten medya manifesti -> dogrudan kullan
                varyantlar.add(pEkle(master))
            }
        } catch (e: Exception) {
            Log.e("DiziPalOriginal", "--> master alinamadi: ${e.message}")
        }
        if (varyantlar.isEmpty()) {
            masterVaryantTuret(master)?.let { varyantlar.add(pEkle(it)) } ?: varyantlar.add(master)
        }
        Log.d("DiziPalOriginal", "--> masterVaryantlari: ${varyantlar.size} varyant, gateP=$gateP")
        return varyantlar
    }

    // 3. ESKI SIFRE COZME (geriye donuk yedek): div[data-rm-k=true]
    private fun String.decodeHex(): ByteArray {
        check(length % 2 == 0) { "Hex string çift uzunlukta olmalıdır" }
        return chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    }

    private fun decryptEski(rawJsonText: String): String {
        return try {
            val passphrase = "3hPn4uCjTVtfYWcjIcoJQ4cL1WWk1qxXI39egLYOmNv6IblA7eKJz68uU3eLzux1biZLCms0quEjTYniGv5z1JcKbNIsDQFSeIZOBZJz4is6pD7UyWDggWWzTLBQbHcQFpBQdClnuQaMNUHtLHTpzCvZy33p6I7wFBvL4fnXBYH84aUIyWGTRvM2G5cfoNf4705tO2kv"

            val ctMatch = """"ciphertext"\s*:\s*"([^"]+)"""".toRegex().find(rawJsonText)?.groupValues?.get(1)
                ?: return ""
            val ivMatch = """"iv"\s*:\s*"([^"]+)"""".toRegex().find(rawJsonText)?.groupValues?.get(1)
                ?: return ""
            val saltMatch = """"salt"\s*:\s*"([^"]+)"""".toRegex().find(rawJsonText)?.groupValues?.get(1)
                ?: return ""

            val salt = saltMatch.decodeHex()
            val iv = ivMatch.decodeHex()
            val ciphertext = android.util.Base64.decode(ctMatch, android.util.Base64.DEFAULT)

            val factory = javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA512")
            val spec = javax.crypto.spec.PBEKeySpec(passphrase.toCharArray(), salt, 999, 256)
            val secret = javax.crypto.spec.SecretKeySpec(factory.generateSecret(spec).encoded, "AES")

            val cipher = javax.crypto.Cipher.getInstance("AES/CBC/PKCS5Padding")
            cipher.init(javax.crypto.Cipher.DECRYPT_MODE, secret, javax.crypto.spec.IvParameterSpec(iv))

            var finalUrl = String(cipher.doFinal(ciphertext), Charsets.UTF_8).replace("\\/", "/")
            finalUrl = when {
                finalUrl.startsWith("://") -> "https$finalUrl"
                finalUrl.startsWith("//") -> "https:$finalUrl"
                !finalUrl.startsWith("http") -> "https://$finalUrl"
                else -> finalUrl
            }
            finalUrl
        } catch (e: Exception) {
            Log.e("DiziPalOriginal", "--> eski decrypt hatasi: ${e.message}")
            ""
        }
    }

    private fun getHeaders(baseUrl: String): Map<String, String> {
        // * 2026-11-27: UA Chrome/120 -> 157. Net-export kaydinda calisan tarayici
        // * Chrome/157.0.0.0 idi. DiziMom'da bu sitede UA surumune gore 403/200
        // * degistigi OLCULMUSTU (2026-11-23), ayni risk burada da var.
        // * Sec-Fetch basliklari da eklendi: iframe.php WAF'i navigasyon istemi bekliyor.
        return mapOf(
            "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/157.0.0.0 Safari/537.36",
            "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8",
            "Accept-Language" to "tr-TR,tr;q=0.9,en;q=0.8",
            "Referer" to baseUrl
        )
    }
}

