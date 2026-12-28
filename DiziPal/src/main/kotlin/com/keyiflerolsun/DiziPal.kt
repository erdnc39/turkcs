// ! Bu araç @keyiflerolsun tarafından | @KekikAkademi için yazılmıştır.

package com.keyiflerolsun

import android.util.Log
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.jsoup.nodes.Element
import org.json.JSONObject
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import android.util.Base64
import kotlinx.coroutines.delay

// * 2026-11-13: formationfeed.net CDN'i (s8.* alan adlari) YALNIZCA Googlebot UA'sina 200 donuyor.
// * Chrome/tarayici UA'si ile master ve segment istekleri HTTP 403 aliyor (ayni oturumda olculdu).
// * Player'a verilen ExtractorLink basliklarinda bu UA tasinmali, yoksa video acilmaz.
private const val CDN_UA = "Mozilla/5.0 (compatible; Googlebot/2.1; +http://www.google.com/bot.html)"

// * 2026-12-07: Player (palv2) slug yolu. Bolum sayfasinda data-iframe-url BOS oldugunda
// * token yerine bu yolla ayni player'a gidilir: {DOP}/{slug}-{N}-sezon-{N}-bolum?site={SITE}
// * Olculdu (12 dizi): 5'inde videoSrc dondu, 3'unde gercek MPEG-TS segment indirildi.
private const val PALV2_DOP  = "https://dop.palv2.cfd"
private const val PALV2_SITE = "dizipal2"

class DiziPal : MainAPI() {
    // ! Eski Dizipal sablonu (content-grid / episodes-list-grid / ajax-search) sadece bu adreste calisiyor
    // * 2026-10-15: 2139 SNI engelli -> site 2140'a tasti (5 yol 200, TR baslik dogrulandi)
    // * 2026-10-20: 2140 oldu -> 2141 (14 yol 200, baslik "Dizipal | yabanci dizi izle, film izle",
    // *             content-grid 1 + episode-list-item 24 secici dogrulandi)
    // * 2026-10-21: 2141 -> 2142 yonlendirmesi (SAGLIK.py 302 yakaladi). 2142: 5 yol 200,
    // *             /bolumler episode-list-item 24 + /diziler content-grid 1 dogrulandi.
    // * 2026-10-24: 2142 RST/olu -> 2143. 2143: TLS OK (2142 RST), 6 yol 200 (bolumler/diziler/
    // *             filmler/netflix/exxen), /bolumler episode-list-item 24, /dizi h1.series-title 1
    // *             + detail-episode-item-wrap 6 + info-row 4, ajax-search {"success":true}.
    // * 2026-10-30: 2143 -> 2145 (SAGLIK.py 302 yakaladi). 2145: 4 yol HTTP 200, /bolumler
    // *             episode-list-item 24, /diziler + /filmler content-grid 24, /platform/netflix 20.
    // * 2026-11-03: 2145 -> 2146 (SAGLIK.py 302 yakaladi). 2146: 5 yol HTTP 200 (bolumler/diziler/
    // *             filmler/platform/netflix/kategori), /bolumler episode-list-item 24,
    // *             /diziler content-card 24, detay h1.series-title + detail-episode-item-wrap 4,
    // *             videoContainer data-cfg + ajax-player-config {"success":true} dogrulandi.
    // * 2026-11-08: 2146 olu (WinError 10054). 2147: baslik "Dizipal | yabanci dizi izle, film izle",
    // *             5 yol HTTP 200 (bolumler/diziler/filmler/platform/netflix/kategori), /bolumler
    // *             episode-list-item 24, /diziler + /filmler ul.content-grid 1 + content-card 24,
    // *             /platform/netflix + /kategori content-card 20. Tasarim AYNI.
    // * 2026-11-13: 2148 OLU (TLS el sikismasinda RST, WinError 10054; google.com kontrolu 200
    // *             -> ag saglam, alan adi gercekten olmus). 2149: 4 yol HTTP 200, baslik
    // *             "Dizipal | yabanci dizi izle, film izle", /bolumler episodes-list-grid 1 +
    // *             a.episode-list-item 24 + .ep-title 24, /diziler ul.content-grid 1 + div.card-info 24,
    // *             /ajax-search {"success":true} (over -> Tokyo Override, iron -> Ironheart).
    // *             Tasarim AYNI, sadece adres degisti.
    // * 2026-11-22 KOK NEDEN: dizipal2150.com ORIGIN'de 502 (hem Chrome hem Googlebot UA,
    // * / /bolumler /diziler /filmler hepsi "error code: 502"; CF-RAY var). Site ayakta degil.
    // * Yeni canli adres dizipal2152.com (200) — ama TASARIM DA DEGISTI:
    // *   /bolumler  -> kartlar a.episode-row-home (div.episodes-grid-home), 24 adet
    // *   /diziler   -> article.grid-card > a.grid-card-link > h3.grid-card-title, 24 adet
    // *   bolum URL'si artik /dizi/<slug>-<id>/<N>-sezon/<N>-bolum (eski /bolum/ semasi yok)
    // *   sayfa icindeki linkler dizipal1.rest'e gidiyor (sibling domain yonlendirmesi).
    // *   bolumde #videoContainer/data-cfg YOK -> yeni zincir: data-iframe-url=/embed/?token=...
    // *   -> base64 JS -> dop.palv2.cfd player -> var videoSrc="/hls/<b64>" -> CDN m3u8
    // *   -> media playlist, segmentler gomplayer-N.jpeg (ICERIK MPEG-TS).
    // * TAM OYNATMA DOGRULANDI (2026-11-22): gomplayer-1.jpeg 2340600 B = 188x12450,
    // * ilk bayt 0x47, sync 20/20 = GERCEK VIDEO. Ikinci yol (mntplayer) fMP4 moof+mdat verdi.
    // * Eski seciciler/zincir SILINMEDI, hepsi fallback olarak korunuyor.
    // ! 2152 ESKIDEN reddedilmisti (302 -> baska site). 2026-11-22'de 2152 artik GERCEK site:
    // ! bolumler/diziler sayfalari dolu, tam oynatma kanitli. O eski not artik gecerli degil.
    // * 2026-11-28: dizipal2152.com kalici olarak https://dizipal1.rest'e 302 yonlendiriyor
    // * (SAGLIK.py "YONLENDIRMEYLE GUNCELLENEBILEN" dedi). OLCUM (28.11.2026):
    // *   dizipal2152.com -> 302 -> dizipal1.rest 200, baslik "dizipal - yabancı dizi, film ve anime izle"
    // *   Seciciler uyuyor: /diziler grid-card-link=25, /filmler 25, /animeler 25,
    // *   /platform/netflix 25, /kategori/bilim-kurgu 25, /bolumler episode-row-home=24.
    // *   TAM OYNATMA KANITLI (3 ayri bolum): embed -> vod.mntplayer.com:8443 master (STREAM-INF=1)
    // *   -> varyant (#EXTINF 205/671/378, #EXT-X-KEY=1) -> segment AES-128 -> 4162969 / 365922 /
    // *   1733968 B, govde "00000bb46d6f6f66..." = ftyp/moof = GERCEK fMP4 VIDEO.
    // * Yonlendirme her istekte 302 urettigi ve HTTP istemcileri https/http arasi yonlendirmede
    // * referer/cerez kaybettigi icin dogrudan son adres kullaniliyor.
    // ! CloudStream'in gomulu "dizipal" eklentisi hala dizipal.rest kullaniyor; o BASKA bir site
    // ! degil, ayni servisin farkli adi. Buradaki eklenti kendi adresini kullanmaya devam eder.
    // * 2026-12-23: guncel site dizipal2168.com (eski tasarim geri geldi). Eski deger
    // * "https://dizipal1.rest" idi; o adres hala ayakta ama farkli bir tasarim sunuyor,
    // * bu yuzden mainUrl guncel siteye alindi. Eski tasarim secicileri + yeni tasarim
    // * secicileri birlikte korunuyor (her ikisi de desteklenir).
    // * 2026-12-24 AKŞAM: dizipal2168.com TLS RST veriyor (ölçüldü, curl 000).
    // * Kullanıcının verdiği güncel adres dizipal2169.com: eski tasarım aynen sürüyor
    // * (/bolumler a.episode-list-item 24, /diziler /filmler ul.content-grid>li 24,
    // * /platform/netflix 20, /kategori/bilim-kurgu 20, /ajax-search?q=over JSON 7).
    // * v143'te adres 2168'de kalınca kategori başlıkları geliyor, içerik gelmiyordu.
    // * 2026-12-28: dizipal2169.com TLS RST (10054). Sitedeki duyuru "adresimiz
    // * Dizipal2170.com olacaktir"; 2170 CANLI (112978 B, ayni eski tasarim):
    // * /bolumler episode-list-item 24, /diziler + /filmler content-card 24,
    // * /ajax-search?q=over JSON success, /dizi/cirak detail-episode-item 20.
    // * 2171/2172/2173 henuz DNS yok.
    override var mainUrl              = "https://dizipal2170.com"
    override var name                 = "DiziPal"
    override val hasMainPage          = true
    override var lang                 = "tr"
    override val hasQuickSearch       = true
    override val supportedTypes       = setOf(TvType.TvSeries, TvType.Movie)

    // ! CloudFlare bypass
    override var sequentialMainPage = true        // * https://recloudstream.github.io/dokka/-cloudstream/com.lagradost.cloudstream3/-main-a-p-i/index.html#-2049735995%2FProperties%2F101969414
    // override var sequentialMainPageDelay       = 250L // ? 0.25 saniye
    // override var sequentialMainPageScrollDelay = 250L // ? 0.25 saniye

    // * ========================================================================================
    // * 2026-11-30 IKI TASARIM DESTEGI (kullanicinin "listeler bile gelmiyor" sikayeti uzerine)
    // * SORUN: dizipal1.rest YENI tasarim, dizipal2162.com ESKI tasarim. Iki tasarimin HTML'i
    // *   TAMAMEN farkli. v136 yalnizca YENI tasarimin secicilerini biliyordu; adres eski
    // *   tasarima donecek olursa eklenti 0 kart dondurur ve kullanici "liste bos" gorur.
    // *   Artik her iki tasarim da destekleniyor: hangi HTML geldiyse ona gore kart okunur.
    // * OLCUM (2026-11-30, ham TLS + gercek tarayici, Chrome UA):
    // *   dizipal1.rest  /bolumler 200/75623B  episode-row-home=24
    // *                  /diziler  200/92254B  grid-card-link=25
    // *   dizipal2162.com/bolumler 200/56384B  a.episode-list-item=24 (.ep-title + .ep-info)
    // *                  /diziler  200/79084B  ul.content-grid > li > a.card-link > h3.card-title
    // *                  detay     200/58836B  div.detail-episode-item-wrap > a.detail-episode-item
    // *                  /ajax-search?q=over 200 -> {"success":true,"results":[...]}
    // * ESKI seciciler SILINMEDI; yeni seciciler once denenir, bos ise eskisine dusulur.
    // * ========================================================================================
    // * 2026-11-30: ESKI TASARIM ADRESI (yedek). mainUrl her zaman YENI tasarim olarak kalir;
    // * yalnizca yeni adres HTML vermezse/patlarsa buraya dusulur, eklenti boylece olmez.
    // *
    // * 2026-12-02 ADRES DEGISIKLIGI: dizipal2162.com ARTIK OLU (TLS'te ConnectionResetError
    // * WinError 10054, ham socket + SNI ile de RST). Yerine dizipal2163.com olculdu:
    // *   /bolumler 200/56143B  a.episode-list-item=24
    // *   /diziler  200/78844B  ul.content-grid=1, h3.card-title=24
    // *   /filmler  200/79053B  h3.card-title=24
    // *   detay     200/58680B  detail-episode-item=14, h1.series-title=1
    // *   /bolum/.. 200/61708B  data-cfg=428 char (Googlebot UA + Accept + Accept-Language ile)
    // * Yani AYNI eski tasarim, seciciler birebir uyuyor. Yalnizca yedek adres guncellendi;
    // * 2162'ye geri donebilme sansi icin ESKI adres yorumda birakildi.
    // * NOT: 2163'un /ajax-player-config ucu 2026-12-02'de 503 veriyordu -> bu yedek yol LISTE
    // * getirir, oynatmayi kurtarir diye VARSAYILMAMALI. Ana yol (mainUrl) kanitli calisiyor.
    // * ESKI: "https://dizipal2162.com"
    private val eskiTasarimAdresi = "https://dizipal2163.com"

    // * OLCULEN yollar (her iki tasarim):
    // *   YENI (dizipal1.rest)      : /bolumler /diziler /filmler /platform/<ad> /kategori/<ad>
    // *   ESKI (dizipal2162.com)    : /bolumler /diziler /filmler /platform/<ad>   (/kategori YOK)
    // * ESKI tasarimda /kategori/<ad> yok; orada 404 yerine bos liste doner, bu yuzden
    // * /kategori yollari KORUNUYOR (yeni tasarim icin gerekli) ve bos gelirse
    // * getMainPage icinde /diziler'e dusuluyor.
    override val mainPage = mainPageOf(
        "${mainUrl}/bolumler"                                      to "Son Bölümler",
        "${mainUrl}/diziler"                                       to "Yeni Diziler",
        "${mainUrl}/filmler"                                       to "Yeni Filmler",
        "${mainUrl}/platform/netflix"                              to "Netflix",
        "${mainUrl}/platform/exxen"                                to "Exxen",
        "${mainUrl}/platform/blutv"                                to "BluTV",
        "${mainUrl}/platform/disney-plus"                          to "Disney+",
        "${mainUrl}/platform/prime-video"                          to "Amazon Prime",
        "${mainUrl}/platform/tabii"                                to "Tabii",
        "${mainUrl}/platform/gain"                                 to "Gain",
        "${mainUrl}/platform/max"                                  to "Max",
        //"${mainUrl}/diziler?kelime=&durum=&tur=26&type=&siralama=" to "Anime",
        //"${mainUrl}/diziler?kelime=&durum=&tur=5&type=&siralama="  to "Bilimkurgu Dizileri",
        "${mainUrl}/kategori/bilim-kurgu"                                to "Bilimkurgu Filmleri",
        //"${mainUrl}/diziler?kelime=&durum=&tur=11&type=&siralama=" to "Komedi Dizileri",
        "${mainUrl}/kategori/komedi"                                    to "Komedi Filmleri",
        //"${mainUrl}/diziler?kelime=&durum=&tur=4&type=&siralama="  to "Belgesel Dizileri",
        "${mainUrl}/kategori/belgesel"                                  to "Belgesel Filmleri",
        //"${mainUrl}/diziler?kelime=&durum=&tur=25&type=&siralama=" to "Erotik Diziler",
        //"${mainUrl}/kategori/erotik"                                    to "Erotik Filmler",
        // "${mainUrl}/diziler?kelime=&durum=&tur=1&type=&siralama="  to "Aile",            // ! Fazla kategori olduğu için geç yükleniyor..
        // "${mainUrl}/diziler?kelime=&durum=&tur=2&type=&siralama="  to "Aksiyon",
        // "${mainUrl}/diziler?kelime=&durum=&tur=3&type=&siralama="  to "Animasyon",
        // "${mainUrl}/diziler?kelime=&durum=&tur=4&type=&siralama="  to "Belgesel",
        // "${mainUrl}/diziler?kelime=&durum=&tur=6&type=&siralama="  to "Biyografi",
        // "${mainUrl}/diziler?kelime=&durum=&tur=7&type=&siralama="  to "Dram",
        // "${mainUrl}/diziler?kelime=&durum=&tur=8&type=&siralama="  to "Fantastik",
        // "${mainUrl}/diziler?kelime=&durum=&tur=9&type=&siralama="  to "Gerilim",
        // "${mainUrl}/diziler?kelime=&durum=&tur=10&type=&siralama=" to "Gizem",
        // "${mainUrl}/diziler?kelime=&durum=&tur=12&type=&siralama=" to "Korku",
        // "${mainUrl}/diziler?kelime=&durum=&tur=13&type=&siralama=" to "Macera",
        // "${mainUrl}/diziler?kelime=&durum=&tur=14&type=&siralama=" to "Müzik",
        // "${mainUrl}/diziler?kelime=&durum=&tur=16&type=&siralama=" to "Romantik",
        // "${mainUrl}/diziler?kelime=&durum=&tur=17&type=&siralama=" to "Savaş",
        // "${mainUrl}/diziler?kelime=&durum=&tur=24&type=&siralama=" to "Yerli",
        // "${mainUrl}/diziler?kelime=&durum=&tur=18&type=&siralama=" to "Spor",
        // "${mainUrl}/diziler?kelime=&durum=&tur=19&type=&siralama=" to "Suç",
        // "${mainUrl}/diziler?kelime=&durum=&tur=20&type=&siralama=" to "Tarih",
        // "${mainUrl}/diziler?kelime=&durum=&tur=21&type=&siralama=" to "Western",
    )

    // * 2026-11-30 YENIDEN YAZILDI — IKI TASARIM + ADRES DUSME + HATA YUTMA
    // * Eski halinde app.get() hatasi dogrudan firlatiliyordu: tek bir kategori patlayinca
    // * ana sayfa komple bos/hatali gorunuyordu (kullanici: "listeler bile gelmiyor").
    // * Artik: hata olursa bos liste donuyoruz (cokme yok) ve kategori bossa once AYNI tasarimin
    // * genel listesine, sonra ESKI TASARIM adresine dusuluyor.
    // * Ayrica cift tasarim secicileri: /bolumler icin a.episode-row-home (yeni) veya
    // * a.episode-list-item (eski); listeler icin grid-card-link (yeni) veya
    // * ul.content-grid > li (eski, icinde a.card-link + h3.card-title).
    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val yol = request.data.removePrefix(mainUrl).removePrefix(eskiTasarimAdresi)

        fun kartlariCoz(document: org.jsoup.nodes.Document): List<SearchResponse> {
            if (yol.contains("/bolumler")) {
                // * YENI: div.episodes-grid-home > a.episode-row-home  |  ESKI: a.episode-list-item
                val yeni = document.select("div.episodes-grid-home > a.episode-row-home")
                if (yeni.isNotEmpty()) return yeni.mapNotNull { it.sonBolumlerYeni() }
                val duz = document.select("a.episode-row-home")
                if (duz.isNotEmpty()) return duz.mapNotNull { it.sonBolumlerYeni() }
                return document.select("a.episode-list-item").mapNotNull { it.sonBolumler() }
            }

            // * YENI: a.homepage-card / a.trend-card / article.grid-card > a.grid-card-link
            val anaSayfaKartlari = document.select("a.homepage-card, a.trend-card")
            if (anaSayfaKartlari.isNotEmpty()) return anaSayfaKartlari.mapNotNull { it.anaSayfaKarti() }
            val yeniKartlar = document.select("article.grid-card > a.grid-card-link")
            if (yeniKartlar.isNotEmpty()) return yeniKartlar.mapNotNull { it.dizilerYeni() }
            // * ESKI: ul.content-grid > li > a.card-link > h3.card-title
            return document.select("ul.content-grid > li").mapNotNull { it.diziler() }
        }

        // 1) Normal adres (mainUrl + yol)
        val birinciUrl = if (page > 1) {
            val ayrac = if (yol.contains("?")) "&" else "?"
            "$mainUrl$yol${ayrac}sayfa=$page"
        } else "$mainUrl$yol"

        try {
            val document = app.get(birinciUrl).document
            val kartlar  = kartlariCoz(document)
            if (kartlar.isNotEmpty()) return newHomePageResponse(request.name, kartlar, hasNext = false)
            Log.w("DZP", "getMainPage: $birinciUrl -> 0 kart (yeni tasarim), yedek yollar deneniyor")
        } catch (e: Exception) {
            Log.e("DZP", "getMainPage: $birinciUrl alinamadi -> ${e.message}")
        }

        // 2) /kategori/<ad> gibi yalnizca YENI tasarimda olan yollarda genel listeye dus
        if (yol.contains("/kategori/") || yol.contains("/platform/")) {
            val genelYol = if (yol.contains("/filmler")) "/filmler" else "/diziler"
            try {
                val document = app.get("$mainUrl$genelYol").document
                val kartlar  = kartlariCoz(document)
                if (kartlar.isNotEmpty()) return newHomePageResponse(request.name, kartlar, hasNext = false)
            } catch (e: Exception) {
                Log.e("DZP", "getMainPage: $mainUrl$genelYol alinamadi -> ${e.message}")
            }
        }

        // 3) ESKI TASARIM adresi
        if (eskiTasarimAdresi.isNotBlank() && eskiTasarimAdresi != mainUrl) {
            try {
                val document = app.get("$eskiTasarimAdresi$yol").document
                val kartlar  = kartlariCoz(document)
                if (kartlar.isNotEmpty()) {
                    Log.d("DZP", "getMainPage: eski tasarim adresinden ${kartlar.size} kart alindi")
                    return newHomePageResponse(request.name, kartlar, hasNext = false)
                }
            } catch (e: Exception) {
                Log.e("DZP", "getMainPage: $eskiTasarimAdresi$yol alinamadi -> ${e.message}")
            }
        }

        // * Hicbiri olmadi: cokme yerine bos liste (diger kategoriler calismaya devam etsin)
        return newHomePageResponse(request.name, emptyList(), hasNext = false)
    }

    // * 2026-11-22 YENI TASARIM (dizipal1.rest): <a class="episode-row-home" href=".../dizi/<slug>/<N>-sezon/<N>-bolum">
    // *   <div class="episode-row-info"><span class="episode-row-title">Dexter: Resurrection</span>
    // *   <span class="episode-row-detail">2. Sezon 3. Bölüm</span></div></a>
    // * 2026-11-28 YENI TASARIM (dizipal1.rest ANA SAYFA "/"): icerik artik
    // * <a class="homepage-card"> ve <a class="trend-card"> kartlariyla geliyor; "article.grid-card"
    // * YOK (olculdu: "/" -> grid-card-link=0, homepage-card=30, trend-card=16, episode-row-home=20).
    // * Bu yol ESKI secicileri SILMEZ; once yeni kartlara bakar, bos ise eskisine duser.
    private fun Element.anaSayfaKarti(): SearchResponse? {
        val title = this.selectFirst("h3.homepage-card-title, h3.trend-card-title, h3.grid-card-title")?.text()?.trim()
            ?: this.selectFirst("img")?.attr("alt")?.trim()?.takeIf { it.isNotBlank() }
            ?: return null
        val href  = fixUrlNull(this.attr("href")) ?: return null
        val img   = this.selectFirst("img")
        val posterUrl = fixUrlNull(
            img?.attr("data-src")?.takeIf { it.isNotBlank() && !it.startsWith("data:") } ?: img?.attr("src")
        )
        val puan = this.selectFirst("span.meta-rating, span.grid-card-rating")?.text()
            ?.let { Regex("([0-9]+(?:[.,][0-9]+)?)").find(it)?.value?.replace(',', '.')?.toDoubleOrNull() }
        val yil  = this.selectFirst("time.meta-year, time.grid-card-year")?.attr("datetime")?.toIntOrNull()
            ?: this.selectFirst("time.meta-year, time.grid-card-year")?.text()?.trim()?.toIntOrNull()

        return newTvSeriesSearchResponse(title, href, TvType.TvSeries) {
            this.posterUrl = posterUrl
            this.year      = yil
            if (puan != null && puan > 0.0) this.score = Score.from10(puan)
        }
    }

    // * 2026-11-28 YENI TASARIM (dizipal1.rest FILM DETAY /film/<slug>):
    // *   <h1 class="detail-title">...</h1>  (eski h1.series-title FILM sayfasinda YOK)
    // *   <div class="series-meta-mobile"><span class="meta-imdb">★ 7.3</span><span>1987</span><span>Film</span></div>
    // *   <div class="detail-tags"><a class="detail-tag">Aksiyon</a>...</div>
    // *   <p class="detail-summary">...</p>   (eski p.series-summary FILM sayfasinda YOK)
    // * ESKI seciciler korunuyor.
    private fun Element.filmTitle(): String? =
        this.selectFirst("h1.detail-title")?.text()?.trim()?.takeIf { it.isNotBlank() }
            ?: this.selectFirst("h1.series-title, h1.movie-title")?.text()?.trim()
            // * 2026-12-23 (dizipal2168.com): film sayfasinda <h1 class="film-title">
            ?: this.selectFirst("h1.film-title")?.text()?.trim()?.takeIf { it.isNotBlank() }

    private fun Element.filmYil(): Int? =
        this.selectFirst("div.series-meta-mobile")?.text()?.let { Regex("(19|20)\\d{2}").find(it)?.value?.toIntOrNull() }
            ?: this.selectFirst("meta[property=og:image:alt]")?.attr("content")
                ?.let { Regex("\\((\\d{4})\\)").find(it)?.groupValues?.get(1)?.toIntOrNull() }
            ?: this.selectFirst("meta[property=og:title]")?.attr("content")
                ?.let { Regex("\\((\\d{4})\\)").find(it)?.groupValues?.get(1)?.toIntOrNull() }

    private fun Element.filmOzet(): String? =
        this.selectFirst("p.detail-summary")?.text()?.trim()?.takeIf { it.isNotBlank() }
            ?: this.selectFirst("p.series-summary")?.text()?.trim()?.takeIf { it.isNotBlank() }

    private fun Element.filmEtiketler(): List<String> =
        this.select("div.detail-tags a.detail-tag").map { it.text().trim() }.filter { it.isNotEmpty() }

    private fun Element.filmPuan(): Score? =
        this.selectFirst("span.meta-imdb")?.text()
            ?.let { Score.from10(Regex("([0-9]+(?:[.,][0-9]+)?)").find(it)?.value?.replace(',', '.')) }

    private fun Element.sonBolumlerYeni(): SearchResponse? {
        val name    = this.selectFirst(".episode-row-title")?.text()?.trim() ?: return null
        val detay   = this.selectFirst(".episode-row-detail")?.text()?.trim().orEmpty()
        val episode = detay.replace(". Sezon ", "x").replace(". Bölüm", "").takeIf { it.isNotBlank() }
        val title   = if (episode != null) "$name $episode" else name

        val href      = fixUrlNull(this.attr("href")) ?: return null
        val imgElement = this.selectFirst("img")
        val posterUrl = fixUrlNull(imgElement?.attr("data-src")?.ifEmpty { imgElement.attr("src") })

        // * Yeni sema: /dizi/<slug>-<id>/<N>-sezon/<N>-bolum  ->  seri kokune in
        // * Eski sema : /bolum/<slug>-<N>-sezon-<N>-bolum     ->  /dizi/ + sezon-bolum eki atilir
        val seriesUrl = if (href.contains("/-sezon/")) {
            href.replace(Regex("/\\d+-sezon/.*$"), "")
        } else {
            href.replace(Regex("-\\d+-sezon-\\d+-bolum.*$"), "")
                .replace("/bolum/", "/dizi/")
        }

        return newTvSeriesSearchResponse(title, seriesUrl, TvType.TvSeries) {
            this.posterUrl = posterUrl
        }
    }

    // * 2026-11-22 YENI TASARIM: dizi kartlari <article class="grid-card"><a class="grid-card-link" href=".../dizi/<slug>">
    // *   <img alt="..."><h3 class="grid-card-title">The Blue Road</h3></a></article>
    private fun Element.dizilerYeni(): SearchResponse? {
        val title = this.selectFirst(".grid-card-title")?.text()?.trim()
            ?: this.selectFirst("h3")?.text()?.trim()
            ?: this.selectFirst("img")?.attr("alt")?.trim()?.takeIf { it.isNotBlank() }
            ?: return null
        val href  = fixUrlNull(this.attr("href")) ?: return null
        val imgElement = this.selectFirst("img")
        val posterUrl = fixUrlNull(imgElement?.attr("data-src")?.ifEmpty { imgElement.attr("src") })

        return newTvSeriesSearchResponse(title, href, TvType.TvSeries) { this.posterUrl = posterUrl }
    }

    private fun Element.sonBolumler(): SearchResponse? {
        val name      = this.selectFirst(".ep-title")?.text() ?: return null
        val episode   = this.selectFirst(".ep-info")?.text()?.trim()?.replace(". Sezon ", "x")?.replace(". Bölüm", "") ?: return null
        val title     = "$name $episode"

        val href      = fixUrlNull(this.attr("href")) ?: return null
        val imgElement = this.selectFirst("img")
        val posterUrl = fixUrlNull(imgElement?.attr("data-src")?.ifEmpty { imgElement.attr("src") })

        val seriesUrl = href
            .replace(Regex("-\\d+-sezon-\\d+-bolum.*$"), "") // Sonundaki sezon-bölüm tagini at
            .replace("/bolum/", "/dizi/")

        return newTvSeriesSearchResponse(title, seriesUrl, TvType.TvSeries) {
            this.posterUrl = posterUrl
        }
    }

    // * 2026-11-30 ESKI TASARIM (dizipal2162.com) — olculen DOM:
    // *   <li class="content-card">
    // *     <a href="/dizi/<slug>" class="card-link">
    // *       <div class="card-poster"><img data-src="..." alt="... izle"></div>
    // *       <div class="card-info"><h3 class="card-title">Baslik</h3>
    // *         <div class="card-meta"><span class="card-rating">8.5</span>...</div>
    // *       </div></a></li>
    // * ESKI kod "div.card-info h3" ve ic ice <a> ariyordu; bu yuzden 24 kart varken 0 donuyordu.
    // * Yeni: h3.card-title / h3 / img alt sirasiyla denenir, href once <li> sonra ic <a>'dan alinir.
    private fun Element.diziler(): SearchResponse? {
        val title = this.selectFirst("h3.card-title")?.text()?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: this.selectFirst("div.card-info h3")?.text()?.trim()?.takeIf { it.isNotBlank() }
            ?: this.selectFirst("h3")?.text()?.trim()?.takeIf { it.isNotBlank() }
            ?: this.selectFirst("img")?.attr("alt")?.trim()
                ?.substringBefore(" izle")?.takeIf { it.isNotBlank() }
            ?: return null

        val href = fixUrlNull(
            this.selectFirst("a.card-link")?.attr("href")
                ?: this.selectFirst("a")?.attr("href")
                ?: this.attr("href")
        ) ?: return null

        val img = this.selectFirst("img")
        val posterUrl = fixUrlNull(
            img?.attr("data-src")?.takeIf { it.isNotBlank() && !it.startsWith("data:") }
                ?: img?.attr("src")?.takeIf { it.isNotBlank() && !it.startsWith("data:") }
        )

        val puan = this.selectFirst("span.card-rating")?.text()
            ?.let { Regex("([0-9]+(?:[.,][0-9]+)?)").find(it)?.value?.replace(',', '.')?.toDoubleOrNull() }

        return newTvSeriesSearchResponse(title, href, TvType.TvSeries) {
            this.posterUrl = posterUrl
            if (puan != null && puan > 0.0) this.score = Score.from10(puan)
        }
    }

    private fun DizipalSearchResult.toPostSearchResult(): SearchResponse? {
        // Zorunlu alanların kontrolü (Early return)
        val title = this.title ?: return null
        val href  = this.url ?: return null
        // * 2026-11-23: reyting artik "imdb" alaninda ve SAYI olarak geliyor; eski String "rating"
        // * alani da okunmaya devam ediyor (site eski bicime donerse diye).
        val puan  = this.imdb
            ?: this.rating?.replace(",", ".")?.toDoubleOrNull()

        // * 2026-11-23: "type" artik kucuk harf ("dizi"/"film"). Eski "Dizi" de kabul ediliyor.
        val diziMi = this.type?.trim()?.lowercase() == "dizi"

        return if (diziMi) {
            newTvSeriesSearchResponse(title, href, TvType.TvSeries) {
                this.posterUrl = this@toPostSearchResult.poster
                this.year      = this@toPostSearchResult.year
                if (puan != null && puan > 0.0) this.score = Score.from10(puan)
            }
        } else {
            newMovieSearchResponse(title, href, TvType.Movie) {
                this.posterUrl = this@toPostSearchResult.poster
                this.year      = this@toPostSearchResult.year
                if (puan != null && puan > 0.0) this.score = Score.from10(puan)
            }
        }
    }

    override suspend fun search(query: String): List<SearchResponse> {
        // * 2026-11-23 KOK NEDEN: arama ucu DEGISTI. Eski "$mainUrl/ajax-search?q=.." artik
        // * HTTP 404 donuyor (olculdu: over/iron/guy hepsi 404, HTML hata sayfasi) -> eklentinin
        // * aramasi tamamen olu idi. Yeni canli uc: "$mainUrl/search?q=.." -> HTTP 200
        // * application/json, {"results":[{title,slug,year,poster,imdb,type:"dizi"|"film",url}]}.
        // * ESKI UC SILINMEDI: yeni uc bos/hatali donerse eski uca dusuluyor (geriye uyumlu).
        val basliklar = mapOf(
            "Accept"           to "application/json, text/javascript, */*; q=0.01",
            "X-Requested-With" to "XMLHttpRequest"
        )

        val yeniUc = app.get("$mainUrl/search?q=$query", headers = basliklar, referer = "$mainUrl/")
        var jsonResponse: DizipalSearchData? = yeniUc.text
            .takeIf { it.trimStart().startsWith("{") }
            ?.let {
                runCatching { AppUtils.parseJson<DizipalSearchData>(it) }.getOrNull()
            }

        if (jsonResponse?.results.isNullOrEmpty()) {
            Log.w("DZP", "Yeni arama ucu ($mainUrl/search) sonuc vermedi (HTTP ${yeniUc.code}), eski ajax-search deneniyor")
            val eskiUc = app.get("$mainUrl/ajax-search?q=$query", headers = basliklar, referer = "$mainUrl/")
            jsonResponse = jsonResponse
                ?: eskiUc.text.takeIf { it.trimStart().startsWith("{") }
                    ?.let { runCatching { AppUtils.parseJson<DizipalSearchData>(it) }.getOrNull() }
                ?.takeIf { !it.results.isNullOrEmpty() }
                ?: jsonResponse
        }

        val searchResponses = mutableListOf<SearchResponse>()
        jsonResponse?.results?.forEach { item ->
            item.toPostSearchResult()?.let { searchResponses.add(it) }
        }

        Log.d("DZP", "Arama \"$query\" -> ${searchResponses.size} sonuc")
        return searchResponses
    }

    override suspend fun quickSearch(query: String): List<SearchResponse> = search(query)

    override suspend fun load(url: String): LoadResponse? {
    // 1. BÖLÜM LİNKİ YÖNLENDİRMESİ
    if (url.contains("/bolum/")) {
        val seriesUrl = url.replace("/bolum/", "/dizi/")
            .replace(Regex("-\\d+-sezon.*"), "")
        return load(seriesUrl)
    }
    // * 2026-11-22 YENI SEMA: /dizi/<slug>-<id>/<N>-sezon/<N>-bolum -> seri kokune in
    if (Regex("/\\d+-sezon/").containsMatchIn(url)) {
        return load(url.replace(Regex("/\\d+-sezon/.*$"), ""))
    }

    val document = app.get(url).document

    // Genel Meta Bilgileri
    val poster = fixUrlNull(document.selectFirst("meta[property=og:image]")?.attr("content"))

    // * 2026-11-22 YENI TASARIM (dizipal1.rest): aside.series-data-panel > div.series-data-item
    // *   <span class="label">IMDB Puanı</span><span class="value">★ 8.5</span>
    // *   <span class="label">Yapım Yılı</span><time class="value" datetime="2025">2025</time>
    // * Eski div.info-row secicileri KORUNUYOR (eski adresler icin geriye uyumlu).
    // * 2026-11-28 OLCUM (dizipal1.rest): bu adreste "Yapım Yılı" series-data-item'i VAR ve degeri
    // * <time class="value" datetime="1981">1981</time>. Yani 23.11'deki "Yapım Yılı YOK" notu ARTIK
    // * GECERSIZ. Asil hata baska yerdeydi: asagidaki IMDB/puan okumasi artik calismiyordu, cunku
    // * degerin ilk metni sadece yildiz karakteri ("★ 7.0" -> once "★") oldugu icin Score.from10 null
    // * donuyordu. Puan artik .value'nun TAM metninden okunuyor, eski yollar korunuyor.
    fun veriSatiri(etiket: String): String? =
        document.select("div.series-data-item").firstOrNull {
            it.selectFirst("span.label")?.text()?.contains(etiket, ignoreCase = true) == true
        }?.selectFirst("span.value, time.value")?.text()?.trim()

    // * 2026-11-23 OLCUM (dizipal1.rest): "Yapım Yılı" diye bir series-data-item YOK.
    // * Gercek label'lar: IMDB Puanı / İzlenme Sayısı / Tür / Durum / Platform / Eklenme Tarihi.
    // * Yil bilgisi yalnizca <meta property="og:image:alt" content="Jack Hunter izle (2008) | dizipal">
    // * alaninda duruyor; oradan cikariyoruz. Eski yollar KORUNUYOR.
    // * ! 2026-11-28 DUZELTME: yukaridaki 23.11 notu YANLISTI. "Yapım Yılı" item'i VAR
    // * ! (<time class="value" datetime="1981">1981</time>) ve ilk satir onu zaten okuyor.
    val year = veriSatiri("Yapım Yılı")?.let { Regex("(\\d{4})").find(it)?.value?.toIntOrNull() }
        ?: document.filmYil()
        ?: document.selectFirst("div.info-row:contains(Yıl) span.info-value")?.text()?.trim()?.toIntOrNull()
    // * 2026-11-23: aciklama artik "p.series-summary" icinde (series-description/series-plot YOK).
    // * 2026-11-28: FILM sayfasinda summary "p.detail-summary" icinde (olculdu, ikisi de denenir).
    val description = document.filmOzet()
        ?: document.selectFirst("p.series-description")?.text()?.trim()
        ?: document.selectFirst("p.series-plot, div.series-plot, section.series-plot")?.text()?.trim()
    // * IMDB puani: <div class="info-row"><span class="info-label">IMDB</span><span class="info-value">8.7</span>
    // * 2026-11-28 DUZELTME: series-data-item degeri "<span class="star">★</span> 7.0" seklinde;
    // * once span.value'nun TAM metni denenir (eski hali sadece "★" ile Score.from10 -> null idi).
    val score = document.select("div.series-data-item").firstOrNull {
        it.selectFirst("span.label")?.text()?.contains("IMDB", ignoreCase = true) == true
    }?.selectFirst("span.value")?.text()?.trim()?.let { Score.from10(Regex("([0-9]+(?:[.,][0-9]+)?)").find(it)?.value?.replace(',', '.')) }
        ?: document.filmPuan()
        ?: (veriSatiri("IMDB") ?: document.selectFirst("div.info-row:contains(IMDB) span.info-value")?.text()?.trim())
            ?.let { Score.from10(Regex("([0-9]+(?:[.,][0-9]+)?)").find(it)?.value?.replace(',', '.')) }
    
    // "Kategoriler" altındaki tüm <a> tag'lerini çekip listeye çeviriyoruz
    // * 2026-11-28: FILM sayfasinda etiketler "div.detail-tags a.detail-tag" icinde.
    val tags = document.select("div.info-row:contains(Kategoriler) span.info-value.categories a").map { it.text().trim() }
        .ifEmpty { document.filmEtiketler() }
        .ifEmpty {
            veriSatiri("Tür")?.split(",", "/")?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()
        }
    
    // HTML'de süre bilgisi mevcut değil, gelirse diye hazırlıklı bırakıyorum:
    // val durationText = document.selectFirst("div.info-row:contains(Süre) span.info-value")?.text()
    // val duration = Regex("(\\d+)").find(durationText ?: "")?.value?.toIntOrNull()
    val duration: Int? = null 

    if (url.contains("/dizi/")) {
        // * 2026-11-30 CIFT TASARIM: YENI tasarimda baslik h1.series-title, ESKI tasarimda
        // * (dizipal2162.com) h1.detail-title. Ikisi de denenir; aksi halde eski tasarimda
        // * load() null donup kullaniciya "dizi acilmadi" olarak yansiyordu.
        val title = document.selectFirst("h1.series-title")?.text()?.trim()?.takeIf { it.isNotBlank() }
            ?: document.selectFirst("h1.detail-title")?.text()?.trim()?.takeIf { it.isNotBlank() }
            ?: document.selectFirst("meta[property=og:title]")?.attr("content")
                ?.substringBefore(" izle")?.trim()?.takeIf { it.isNotBlank() }
            ?: return null

        // * 2026-11-22 YENI TASARIM (dizipal1.rest):
        // *   div.episodes-grid#episodes-carousel > div.episode-card > a.episode-card-link
        // *   <a href=".../1-sezon/2-bolum" class="episode-card-link" data-iframe-url="/embed/?token=..."
        // *      data-title="Camera Shy" data-season="1" data-episode="2">
        // *        <div class="episode-title">Camera Shy</div>
        // *        <div class="episode-season-info">1. Sezon 2. Bölüm</div></a>
        // * Eski div.detail-episode-item-wrap yapisi KORUNUYOR (geriye uyumlu).
        val yeniBolumler = document.select("div.episode-card > a.episode-card-link")
        val episodes = if (yeniBolumler.isNotEmpty()) {
            yeniBolumler.mapNotNull { anchor ->
                val epHref = fixUrlNull(anchor.attr("href")) ?: return@mapNotNull null
                val epName = anchor.selectFirst("div.episode-title")?.text()?.trim()
                    ?: anchor.attr("data-title")?.trim()?.takeIf { it.isNotEmpty() }
                    ?: return@mapNotNull null

                // Once data-* alanlari, yoksa "1. Sezon 2. Bölüm" metnini parse et
                val subtitle = anchor.selectFirst("div.episode-season-info")?.text()?.trim() ?: ""
                val match    = Regex("""(\d+)\.\s*[Ss]ezon\s*(\d+)\.\s*[Bb]ölüm""").find(subtitle)

                val epSeason  = anchor.attr("data-season").toIntOrNull()
                    ?: match?.groupValues?.getOrNull(1)?.toIntOrNull()
                val epEpisode = anchor.attr("data-episode").toIntOrNull()
                    ?: match?.groupValues?.getOrNull(2)?.toIntOrNull()

                newEpisode(epHref) {
                    this.name    = epName
                    this.episode = epEpisode
                    this.season  = epSeason
                }
            }
        } else {
            document.select("div.detail-episode-item-wrap").mapNotNull { wrap ->
                val anchor = wrap.selectFirst("a.detail-episode-item") ?: return@mapNotNull null
                val epHref = fixUrlNull(anchor.attr("href")) ?: return@mapNotNull null
                val epName = anchor.selectFirst("div.detail-episode-title")?.text()?.trim() ?: return@mapNotNull null

                // Format: "1. Sezon 1. Bölüm" -> Regex ile güvenli parse işlemi
                // * 2026-12-23 (dizipal2168.com): subtitle ARTIK yalniz "1. Bölüm"; sezon bilgisi
                // * baslikta ("Stranger Things 1. Sezon 1. Bölüm"). Eski kod yalniz subtitle'a
                // * baktigi icin season/episode null geliyordu -> sezonlar karisik goruluyordu.
                // * Once baslik+subtitle birlikte, olmazsa yalniz baslik denenir (eski yol korunur).
                val subtitle = anchor.selectFirst("div.detail-episode-subtitle")?.text()?.trim() ?: ""
                val match = Regex("""(\d+)\.\s*[Ss]ezon\s*(\d+)\.\s*[Bb]ölüm""").find("$epName $subtitle")

                val epSeason = match?.groupValues?.getOrNull(1)?.toIntOrNull()
                val epEpisode = match?.groupValues?.getOrNull(2)?.toIntOrNull()

                newEpisode(epHref) {
                    this.name    = epName
                    this.episode = epEpisode
                    this.season  = epSeason
                }
            }
        }

        return newTvSeriesLoadResponse(title, url, TvType.TvSeries, episodes) {
            this.posterUrl = poster
            this.year      = year
            this.plot      = description
            this.tags      = tags
            this.duration  = duration
            this.score     = score   // * afisteki IMDB puani
        }
    } else {
        // Film detay sayfası HTML'i elimizde olmadığı için en olası selector'ları fallback ile yazdım.
        // Gerekirse og:title meta tag'inden de çekebilirsin.
        // * 2026-11-28 OLCUM (dizipal1.rest /film/akbaba-operasyonu): baslik <h1 class="detail-title">
        // * ("Akbaba Operasyonu izle"). Eski h1.series-title FILM sayfasinda YOK (0 adet).
        val title = document.filmTitle()?.takeIf { it.isNotEmpty() }
            ?: document.selectFirst("meta[property=og:title]")?.attr("content")?.substringBefore(" izle")?.trim() 
            ?: ""

        if (title.isEmpty()) return null

        return newMovieLoadResponse(title, url, TvType.Movie, url) {
            this.posterUrl = poster
            this.year      = year
            this.plot      = description
            this.tags      = tags
            this.duration  = duration
            this.score     = score   // * afisteki IMDB puani
        }
    }
}

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        Log.d("DZP", "Oynatılacak Bölüm Linki » $data")

        // 1. AŞAMA: GET isteği atıp hem Token'ı hem de ÇEREZLERİ alıyoruz
        // * 2026-11-01 KRITIK: site Bootcap bot korumasi ekledi (_bcs challenge).
        // * Tarayici disi istekler 3 KB'lik "Dogrulama" sayfasi aliyor, videoContainer gelmiyor.
        // * Olcum: bu 4 baslik olmadan 3078 bayt (challenge); bunlarla 61555 bayt (gercek).
        // * Zorunlu olanlar: User-Agent + Accept + Accept-Language + Sec-Fetch-Dest + Sec-Fetch-Mode.
        // * Ayrica ayni oturum (PHPSESSID + _ct cerezleri) korunmali -> ajax-player-config
        // * yalnizca o oturumda success:true donuyor.
        //
        // * 2026-11-08 OLCUM (dizipal2147.com): Bootcap zorlasti. Yukaridaki basliklar artik
        // * YETMIYOR; 3096 baytlik "Erisim dogrulaniyor" sayfasi donuyor (_bk=3 proof-of-work).
        // * Olculen (ayni oturum, ayni cerez):
        // *   Chrome UA + Sec-Fetch seti -> 3096 B, data-cfg YOK
        // *   Googlebot UA                -> 59305 B, videoContainer VAR, ajax success:true
        // * Bu yuzden once Googlebot UA ile denenir; olmazsa eski tarayici setiyle tekrar denenir.
        val chromeUa = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/122.0.0.0 Safari/537.36"
        val botUa    = "Mozilla/5.0 (compatible; Googlebot/2.1; +http://www.google.com/bot.html)"
        val tarayiciBasliklari = mapOf(
            "User-Agent"      to chromeUa,
            "Accept"          to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
            "Accept-Language" to "tr-TR,tr;q=0.9,en;q=0.8",
            "Sec-Fetch-Dest"  to "document",
            "Sec-Fetch-Mode"  to "navigate",
            "Cache-Control"   to "no-cache",
            "Pragma"          to "no-cache"
        )
        val botBasliklari = mapOf(
            "User-Agent"      to botUa,
            "Accept"          to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
            "Accept-Language" to "tr-TR,tr;q=0.9,en;q=0.8"
        )

        var getResponse = app.get(url = data, headers = botBasliklari)

        // * 2026-11-22 YENI TASARIM ONCE DENENIR (dizipal1.rest / dizipal2152.com):
        // *   Bolum sayfasinda #videoContainer / data-cfg YOK. Zincir tamamen farkli:
        // *   1) Bolum sayfasi / dizi sayfasi -> a.episode-card-link[data-iframe-url="/embed/?token=..."]
        // *   2) GET {kök}/embed/?token=...  -> SADECE base64 parcali JS. Parcalari birlestirince
        // *      player URL'si cikar (or. https://dop.palv2.cfd/<slug>-1-sezon-2-bolum?site=dizipal2)
        // *   3) Player sayfasinda: var videoSrc = "/hls/<base64>"  (bazi bolumlerde isDirectFile=true -> duz mp4)
        // *   4) base64 coz -> https://<cdn>/storage/media/<id>-720.mp4/gomindex.m3u8
        // *      NOT: bu bir MEDIA playlist olabilir (STREAM-INF yok) ya da master (STREAM-INF var).
        // *      Segmentler "gomplayer-1.jpeg" gibi gorunur ama ICERIK MPEG-TS'tir (188+0x47).
        // * 2026-11-22 OLCUM (kanitli): 2340600 B = 188x12450, ilk bayt 0x47, sync 20/20.
        // * Basarili olursa dogrudan doneriz; olmazsa ESKI Bootcap yolu aynen calismaya devam eder.
        if (yeniTasarimLinkler(data, subtitleCallback, callback)) {
            Log.d("DZP", "Yeni tasarim zinciri basarili")
            return true
        }
        Log.w("DZP", "Yeni tasarim zinciri sonuc vermedi, eski (Bootcap/data-cfg) yol deneniyor")

        var configToken = getResponse.document.selectFirst("#videoContainer")?.attr("data-cfg")?.trim()

        val cookies = getResponse.headers.values("Set-Cookie")
            .mapNotNull { it.split(";").firstOrNull()?.trim()?.takeIf { p -> p.contains("=") } }
            .distinct()
            .joinToString("; ")
            .ifEmpty {
                getResponse.cookies.entries.joinToString("; ") { "${it.key}=${it.value}" }
            }


        // * 2026-12-28 (dizipal2170.com): sayfada #videoContainer artik data-cfg DEGIL
        // * data-k="pk_..." tasiyor. Site kendi pcfg-init.js'i: POST {kok}/_pi k=<data-k>
        // * (ayni oturum cerezleri) -> {"success":true,"s":<32 hex>} -> bu s data-cfg yerine
        // * kullanilir -> /ajax-player-config. Eski data-cfg yolu aynen korunur.
        var kToken = getResponse.document.selectFirst("#videoContainer")?.attr("data-k")?.trim()
        if (configToken.isNullOrEmpty() && !kToken.isNullOrEmpty() && kToken.startsWith("pk_")) {
            try {
                val piResp = app.post(
                    url = "$mainUrl/_pi",
                    data = mapOf("k" to kToken),
                    referer = data,
                    headers = mapOf(
                        "User-Agent"       to botUa,
                        "X-Requested-With" to "XMLHttpRequest",
                        "Accept"           to "application/json, text/javascript, */*; q=0.01",
                        "Origin"           to mainUrl,
                        "Cookie"           to cookies
                    )
                )
                val piJson = JSONObject(piResp.text)
                if (piJson.optBoolean("success")) {
                    configToken = piJson.optString("s").takeIf { it.isNotBlank() }
                    Log.d("DZP", "_pi data-k -> cfg basarili: ${configToken != null}")
                }
            } catch (e: Exception) {
                Log.w("DZP", "_pi data-k cozulemedi: ${e.message}")
            }
        }

        if (configToken.isNullOrEmpty()) {
            Log.w("DZP", "Googlebot UA ile data-cfg yok (${getResponse.text.length} B), tarayici setiyle deneniyor")
            getResponse  = app.get(url = data, headers = tarayiciBasliklari)
            configToken  = getResponse.document.selectFirst("#videoContainer")?.attr("data-cfg")?.trim()
        }

        val userAgent = if (configToken != null) botUa else chromeUa

        if (configToken.isNullOrEmpty()) {
            Log.e("DZP", "Sayfadan video config token'ı (data-cfg) alınamadı! (Bootcap challenge asilamadi)")
            return false
        }

        Log.d("DZP", "Bulunan Token » $configToken")
        Log.d("DZP", "Yakalanan Çerezler » $cookies")

        // 2. AŞAMA: data-cfg'yi çöz
        val configJson: JSONObject = if (configToken.trimStart().startsWith("{")) {
            // Nadir durum: direkt JSON gömülü
            try {
                JSONObject(configToken)
            } catch (e: Exception) {
                Log.e("DZP", "data-cfg JSON parse edilemedi: ${e.message}")
                return false
            }
        } else {
            // Normal durum: POST /ajax-player-config { cfg: token }
            val cfgResponse = app.post(
                url = "$mainUrl/ajax-player-config",
                data = mapOf("cfg" to configToken),
                referer = data,
                headers = mapOf(
                    "User-Agent"       to userAgent,
                    "X-Requested-With" to "XMLHttpRequest",
                    "Accept"           to "application/json, text/javascript, */*; q=0.01",
                    "Cookie"           to cookies
                )
            )
            Log.d("DZP", "ajax-player-config yanıtı » ${cfgResponse.text}")
            try {
                JSONObject(cfgResponse.text)
            } catch (e: Exception) {
                Log.e("DZP", "ajax-player-config yanıtı JSON değil: ${e.message}")
                return false
            }
        }

        // * 2026-11-10 OLCUM: site artik iki farkli config bicimi donduruyor:
        // *   A) eski sifreli  : {"success":true,"enc":{k1,k2,iv,c}} -> decryptEnc
        // *   B) yeni duz      : {"success":true,"config":{"v":"<embed-url>","t":"embed"}}
        // * Eski kod yalnizca "enc" aradigi icin B biciminde "enc nesnesi bulunamadı"
        // * deyip TUM bolumleri sessizce atiyordu (logcat 10.11.2026).
        // * Ayrica bazi yanitlarda kok dogrudan {"v":..,"t":..} olabiliyor.
        val cfgGovde = configJson.optJSONObject("config") ?: configJson

        val encObj = configJson.optJSONObject("enc") ?: cfgGovde.optJSONObject("enc")
        val duzVideo = cfgGovde.optString("v").takeIf { it.isNotBlank() }

        val embedUrlRaw = when {
            encObj != null -> decryptEnc(encObj)
            duzVideo != null -> duzVideo
            else -> null
        }
        if (encObj == null && duzVideo == null) {
            Log.e("DZP", "config içinde ne 'enc' ne de düz 'v' var! config: $configJson")
        }
        if (embedUrlRaw.isNullOrEmpty()) {
            Log.e("DZP", "Embed URL çözülemedi (enc null veya decrypt başarısız)! config: $configJson")
            return false
        }

        val embedUrl = fixUrl(embedUrlRaw)
        Log.d("DZP", "Çözülen Embed URL » $embedUrl")

        // * 2026-11-03: Bazi bolumlerde sunucu config.v = "" ve t = "none" donuyor
        // * (o bolumde kaynak yok / kaldirilmis). Bu durumda cokmek yerine
        // * temiz bir "kaynak yok" donusu yap; aksi halde Request.Builder("")
        // * IllegalArgumentException firlatip TUM eklentiyi hatali gosteriyor.
        if (embedUrl.isBlank() || embedUrl == "https://" || embedUrl == "http://") {
            Log.w("DZP", "Bu bölüm için kaynak yok (config.v boş, t=none)")
            return false
        }


        if (embedUrl.contains("imagestoo")) {
            // * 2026-11-08 OLCUM: site artik "https://imagestoo.com/i?v=<TOKEN>" veriyor.
            // * Eski kod trimEnd('/').substringAfterLast("/") yapiyordu -> bu TUM yolu
            // * ("i?v=<TOKEN>") video ID saniyor ve API bos govde donuyordu.
            // * Dogru ID: "?v=" sonrasi. Ayrica base "/i" ve "/player/index.php" uclari
            // * 404; calisan uc "/player/index.php?data=<ID>&do=getVideo" (POST) idi.
            val videoId = embedUrl
                .substringAfterLast("?v=", embedUrl.trimEnd('/').substringAfterLast("/"))
                .substringBefore("&")
                .trim()
            Log.d("DZP", "Imagestoo videoId » $videoId")

            
            val imagestooApiUrl = "https://imagestoo.com/player/index.php?data=$videoId&do=getVideo"
            Log.d("DZP", "Imagestoo API URL » $imagestooApiUrl")

            
            val apiResponse = app.post(
                url = imagestooApiUrl,
                referer = embedUrl,
                headers = mapOf(
                    "User-Agent" to userAgent,
                    "X-Requested-With" to "XMLHttpRequest",
                    "Accept" to "*/*"
                )
            )

            var sessionCookie = ""


            val playerToken = apiResponse.cookies["fireplayer_player"]

            if (!playerToken.isNullOrEmpty()) {
                sessionCookie = "fireplayer_player=$playerToken"
            } else {
                // 2. Eğer orada yoksa, Headers içinden manuel okuyalım.
                // Büyük/küçük harf duyarlılığından kaçınmak için ikisini de kontrol ediyoruz.
                val rawSetCookie = apiResponse.headers["Set-Cookie"] ?: apiResponse.headers["set-cookie"]

                // rawSetCookie bir String olarak döndü, artık String metodlarını güvenle kullanabiliriz
                if (rawSetCookie != null && rawSetCookie.contains("fireplayer_player")) {
                    // substringBefore yerine split kullanmak tip çıkarımı açısından her zaman daha garantilidir
                    val cleanCookie = rawSetCookie.split(";").firstOrNull()
                    if (cleanCookie != null) {
                        sessionCookie = "$cleanCookie;"
                    }
                }
            }

            Log.d("DZP", "Yakalanan Cookie » $sessionCookie")

            val responseText = apiResponse.text

            
            val videoSourceRaw = Regex(""""securedLink"\s*:\s*"([^"]+)"""").find(responseText)?.groupValues?.getOrNull(1)

            if (videoSourceRaw != null) {
                
                val cleanUrl = videoSourceRaw.replace("\\/", "/")
                val finalM3u8Url = fixUrl(cleanUrl)

                Log.d("DZP", "Imagestoo Çözülen Video Kaynağı » $finalM3u8Url")

                callback.invoke(
                    newExtractorLink(
                        source = this.name,
                        name = "Dizipal (Imagestoo)",
                        url = finalM3u8Url,
                        type = ExtractorLinkType.M3U8
                    ) {
                        referer = mapOf("Referer" to embedUrl).toString()
                        headers= mapOf("Cookie" to sessionCookie)
                        quality = Qualities.Unknown.value
                    }
                )


                return true

            } else {
                Log.e("DZP", "Imagestoo API yanıtından videoSource çıkarılamadı! Yanıt: $apiResponse")
                return false
            }
        }

        // * 2026-12-24: bazi bolumlerde config.v = https://imgstood.com/video/<id> (FirePlayer YVM).
        // * Olculen zincir: POST /player/index.php?data=<id>&do=getVideo (hash=<id>, r=<referer>)
        // * -> JSON securedLink = https://imgstood.com/cdn/hls/<hash>/master.m3u8?<token>
        // * -> varyant (858 #EXTINF) -> ilk segment 3797224 B, ilk bayt 0x47, 188x20198 -> MPEG-TS.
        // * (dizipal2168.com 5. sezon 1. bolum ornegi; embed sayfa GET'i 404/YVM donduruyor.)
        if (embedUrl.contains("imgstood.com")) {
            val videoId = embedUrl.substringAfterLast("/video/").substringBefore("?").substringBefore("/").trim()
            if (videoId.isEmpty()) return false
            val imgApi = app.post(
                url = "https://imgstood.com/player/index.php?data=$videoId&do=getVideo",
                referer = embedUrl,
                headers = mapOf(
                    "User-Agent" to userAgent,
                    "X-Requested-With" to "XMLHttpRequest",
                    "Accept" to "*/*"
                ),
                data = mapOf("hash" to videoId, "r" to data)
            )
            val securedLink = Regex(""""securedLink"\s*:\s*"([^"]+)"""")
                .find(imgApi.text)?.groupValues?.getOrNull(1)?.replace("\\/", "/")
            if (securedLink.isNullOrBlank()) {
                Log.e("DZP", "imgstood API yanitindan securedLink cikarilamadi (HTTP ${imgApi.code})")
                return false
            }
            val finalM3u8Url = fixUrl(securedLink)
            Log.d("DZP", "imgstood M3U8 » $finalM3u8Url")
            callback.invoke(
                newExtractorLink(
                    source = this.name,
                    name = "Dizipal (imgstood)",
                    url = finalM3u8Url,
                    type = ExtractorLinkType.M3U8
                ) {
                    referer = embedUrl
                    headers = mapOf(
                        "Referer" to "https://imgstood.com/",
                        "User-Agent" to userAgent
                    )
                    quality = Qualities.Unknown.value
                }
            )
            return true
        }

        val embedSource = app.get(
            url = embedUrl,
            referer = data,
            headers = mapOf("User-Agent" to userAgent)
        ).text


        val m3u8Match = Regex("""sources\s*:\s*\[\s*\{\s*file\s*:\s*["']([^"']+\.m3u8.*?)["']""").find(embedSource)
            ?: Regex("""v\s*:\s*["']([^"']+\.html.*?)["']""").find(embedSource)

        val extractedUrl = m3u8Match?.groupValues?.getOrNull(1)

        if (extractedUrl == null) {
            Log.e("DZP", "Embed kaynağında geçerli bir link bulunamadı!")
            return false
        }


        // * 2026-11-03 OLCUM: embed'in verdigi "master.m3u8" adresi CDN'de HTTP 403
        // * donuyor (v parametresi master'da kabul edilmiyor). AYNI dizindeki varyant
        // * manifest oynatilabilir:
        // *   embed : .../ujgwfx4lhhpt_,n,h,.urlset/master.m3u8?v=...
        // *   calisan: .../ujgwfx4lhhpt_n/index-v1-a1.m3u8      -> HTTP 200, 32 KB
        // *   calisan: .../ujgwfx4lhhpt_n/index-a1.m3u8         -> ses grubu
        // * Bu yuzden master yerine varyant manifesti turetiyoruz.
        //
        // * 2026-11-09 OLCUM (dizipal2148.com / formationfeed.net):
        // *   embed canli -> sources.file = "https://s4.superadjacentsoddenly.xyz/hls2/01/00007/smir00c6bag9_,n,h,.urlset/master.m3u8?v=..."
        // *   master (v ile veya v'siz, her referer'da) -> 403
        // *   .../smir00c6bag9_n/index-v1-a1.m3u8 -> 200, 8246 B, 92 segment
        // *   seg-1-v1-a1.jpg -> 200, 2415800 B, ilk 4 bayt 47 40 00 10 (MPEG-TS sync 0x47, PID 0x100)
        // *   Segmentler .jpg uzantili ama gercek icerik MPEG-TS; farkli .pics alan adlarindan
        // *   geliyorlar (s4.whimpered.pics, s4.marmorated.pics, ...) ama oynatma calisiyor.
        //
        // * KRITIK: "kok" = master URL'in TAM yol kismi ("/hls2/01/00007/smir00c6bag9_,n,h,.urlset").
        // * Eski kod substringBefore("/") kullaniyordu; bu TUM yolu ilk "/" karakterinde kesip
        // * sonucu "" yapiyordu -> uretilen adres "/smir00c6bag9_n/index-v1-a1.m3u8" gibi
        // * semasiz/host'suz cikiyordu. substringBeforeLast("/") ile host korunuyor.
        val finalM3u8Url = if (extractedUrl.contains("master.m3u8")) {
            val kok = extractedUrl.substringBefore("/master.m3u8")
            val yol = kok.substringBeforeLast("/")
            val dosya = kok.substringAfterLast("/")          // ujgwfx4lhhpt_,n,h,.urlset
            val anahtar = dosya.substringBefore("_,")        // ujgwfx4lhhpt
            "$yol/${anahtar}_n/index-v1-a1.m3u8"
        } else if (extractedUrl.contains(".html")) {
            // URL'den sadece ID'yi (x6sctfgmyfws) güvenli bir şekilde ayıklıyoruz
            // Örn: .../embed-x6sctfgmyfws.html -> x6sctfgmyfws
            val idRegex = Regex("""embed-([^.]+)\.html""")
            val idMatch = idRegex.find(extractedUrl)?.groupValues?.getOrNull(1)

            if (idMatch != null) {
                // İstenen formata göre string interpolation ile yeni URL'yi inşa ediyoruz
                "https://s2.superadjacentsoddenly.xyz/hls2/01/00007/${idMatch}_,n,h,.urlset/master.m3u8"
            } else {
                Log.e("DZP", "HTML linkinden ID ayıklanamadı: $extractedUrl")
                null
            }
        } else {
            // Eğer ilk regex'ten doğrudan m3u8 geldiyse olduğu gibi kullanıyoruz
            extractedUrl
        }

// 3. Son kontrol ve validation
        if (finalM3u8Url == null) {
            return false
        }

// Artık elimizde işlenmiş nihai m3u8 URL'si var
        Log.d("DZP", "Başarıyla üretilen M3U8 URL: $finalM3u8Url")

// Bundan sonraki stream ekleme veya return işlemlerini finalM3u8Url ile yapabilirsin.

        Log.d("DZP", "Bulunan M3U8 » $finalM3u8Url")

        callback.invoke(
            newExtractorLink(
                source = this.name,
                name = "Dizipal (Ana Sunucu)",
                url = finalM3u8Url,
                type = ExtractorLinkType.M3U8
            ) {
                // * 2026-11-03 OLCUM: CDN yalnizca formationfeed.net referer'ini kabul
                // * ediyor. dizipal2146.com referer'i ve referersiz istekler HTTP 403.
                // * (olculen: referer=formationfeed.net/ -> 200, 32430 B)
                // * 2026-11-11 OLCUM (dizipal2148.com, s8.antiantibody.pics):
                // *   SADECE referer YETMIYOR. Segment (.jpg/.ts) istekleri referer
                // *   verilse bile HTTP 403 donuyor; "Origin: https://formationfeed.net"
                // *   eklendiginde HTTP 200 + 499704 B, ilk bayt 0x47, 188'in kati.
                // *   Olculen varyant: dizipal2148.com / kusatma-altinda -> seg-1-v1-a1.jpg
                // *   Origin YOK: 403 (0 B) | Origin VAR: 200 (499704 B, 0x47).
                // *   Bu yuzden medya isteklerine Origin basligi da ekleniyor.
                // * 2026-11-13 OLCUM (dizipal2149.com, s8.superadjacentsoddenly.xyz + s8.antiantibody.pics):
                // *   ASIL KOK NEDEN USER-AGENT. Ayni oturumda, ayni saniyede olculdu:
                // *     Chrome UA + cerez + Referer + Origin -> HTTP 403
                // *     Chrome UA + sadece Referer            -> HTTP 403
                // *     Googlebot UA + sadece Referer         -> HTTP 200, 761 B, #EXTM3U
                // *   Yani v130'da eklenen Origin basligi 403'u COZMEDI (hala 403). Referer/Origin
                // *   sart degil ama zarari yok; bu yuzden geriye uyumlu olarak KORUNUYOR ve
                // *   uzerine Googlebot User-Agent EKLENIYOR. Player UA'yi tasimazsa master ve
                // *   segment istekleri 403 alir, oynatma baslamaz.
                referer = "https://formationfeed.net/"
                headers = mapOf(
                    "Origin"     to "https://formationfeed.net",
                    "User-Agent" to CDN_UA
                )
                quality = Qualities.Unknown.value
            }
        )

        // 4. AŞAMA: Altyazıları (Tracks) Yakala
        val tracksBlockMatch = Regex("""tracks\s*:\s*\[(.*?)\]""", RegexOption.DOT_MATCHES_ALL).find(embedSource)

        tracksBlockMatch?.groupValues?.getOrNull(1)?.let { tracksBlock ->
            val trackItemRegex = Regex("""\{(.*?)\}""", RegexOption.DOT_MATCHES_ALL)

            trackItemRegex.findAll(tracksBlock).forEach { itemMatch ->
                val itemStr = itemMatch.groupValues[1]

                val fileMatch = Regex("""file\s*:\s*["']([^"']+)["']""").find(itemStr)
                val labelMatch = Regex("""label\s*:\s*["']([^"']+)["']""").find(itemStr)

                val fileUrl = fileMatch?.groupValues?.getOrNull(1)
                val label = labelMatch?.groupValues?.getOrNull(1) ?: "Unknown"

                if (fileUrl != null && (fileUrl.endsWith(".vtt") || fileUrl.endsWith(".srt"))) {
                    subtitleCallback.invoke(
                        SubtitleFile(
                            lang = label,
                            url = fixUrl(fileUrl)
                        )
                    )
                }
            }
        }

        return true
    }

    // ============================================================================================
    // * 2026-11-23 mntplayer ZINCIRI (dizipal2152.com + dizipal1.rest) — TAM OYNATMA DOGRULANDI
    // *   bolum sayfasi -> <iframe id="montana-frame" src="https://vod.mntplayer.com:8443/series/<seri>/<ep>">
    // *   -> iframe HTML: <div id="player" data-src="/p/<token>/master.m3u8">
    // *   -> GET master.m3u8 (501 B): #EXT-X-MEDIA ile AYRI audio (audio-0.m3u8) ve altyazi
    // *      (subs-0.m3u8) gruplari; tek #EXT-X-STREAM-INF satiri = "video.m3u8"
    // *   -> GET video.m3u8 (31587 B): #EXTINF=984, #EXT-X-KEY:METHOD=AES-128,URI="key" (IV ETIKETTE YOK)
    // *   -> ilk segment 1318240 B -> AES-128-CBC(sifir IV) decrypt -> 1318238 B
    // *      ilk baytlar 00 00 09 54 "moof" => fMP4/CMAF (moof+mdat). 188'e BOLUNMEZ, 0x47 YOKTUR
    // *      ama GERCEK VIDEODUR. "0x47 yok" diye basarisiz saymak YANLIS olur.
    // * NOT: mntplayer'da segment ve varyant icin Referer/UA SART DEGIL (referersiz de 200 olculdu),
    // *      yine de player'a referer veriyoruz.
    private suspend fun mntPlayerLinkler(
        iframeUrl: String,
        bolumUrl: String,
        chromeUa: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        try {
            val yanit = run {
                // * 2026-11-23 OLCUM: mntplayer zaman zaman HTTP 503 + "Şu anda yoğunluk var,
                // * lütfen birazdan tekrar deneyin." donduruyor (gecici). Tek denemede pes etmek
                // * bolumu hatali gostermeye yol acar; kisa bekleyip tekrar deniyoruz.
                var son = app.get(
                    url     = iframeUrl,
                    headers = mapOf("User-Agent" to chromeUa, "Accept" to "text/html,application/xhtml+xml,*/*;q=0.8"),
                    referer = bolumUrl
                )
                var deneme = 0
                while (deneme < 2 && son.code != 200) {
                    Log.w("DZP-YENI", "mntplayer iframe HTTP ${son.code}, 3 sn sonra tekrar (deneme ${deneme + 1})")
                    delay(3000L)
                    son = app.get(
                        url     = iframeUrl,
                        headers = mapOf("User-Agent" to chromeUa, "Accept" to "text/html,application/xhtml+xml,*/*;q=0.8"),
                        referer = bolumUrl
                    )
                    deneme++
                }
                son
            }
            // * data-src goreli olabilir ("/p/<token>/master.m3u8"); iframe URL'sine gore mutlaklastir.
            val dataSrc = Regex("""data-src\s*=\s*"([^"]+)"""").find(yanit.text)?.groupValues?.get(1)
                ?: Regex("""(?:"|')?(/[^"'\s]*master\.m3u8[^"'\s]*)""").find(yanit.text)?.groupValues?.get(1)
            if (dataSrc == null) {
                Log.w("DZP-YENI", "mntplayer: data-src (master.m3u8) bulunamadi (${yanit.text.length} B)")
                return false
            }
            val masterUrl = mutlakUrl(dataSrc, iframeUrl)
            Log.d("DZP-YENI", "mntplayer master » $masterUrl")

            val master = app.get(
                url     = masterUrl,
                headers = mapOf("User-Agent" to chromeUa, "Accept" to "*/*"),
                referer = iframeUrl
            )
            if (!master.text.contains("#EXTM3U")) {
                Log.w("DZP-YENI", "mntplayer: master HLS degil (${master.text.length} B)")
                return false
            }

            // * KRITIK: master'da #EXT-X-MEDIA satirlari da "URI=...m3u8" icerir; duz
            // * "ilk # ile baslamayan satir" almak audio-0.m3u8'i kapabilir. Bu yuzden
            // * SADECE #EXT-X-STREAM-INF'ten SONRAKI ilk anahtar satirini aliyoruz.
            var mediaUrl = masterUrl
            if (master.text.contains("#EXT-X-STREAM-INF")) {
                val satirlar = master.text.lines().map { it.trim() }
                val idx      = satirlar.indexOfFirst { it.startsWith("#EXT-X-STREAM-INF") }
                val varyant  = if (idx >= 0) {
                    satirlar.drop(idx + 1).firstOrNull { it.isNotEmpty() && !it.startsWith("#") }
                } else null
                if (varyant == null) {
                    Log.w("DZP-YENI", "mntplayer: master'da varyant satiri yok")
                    return false
                }
                mediaUrl = mutlakUrl(varyant, masterUrl)
                val v = app.get(
                    url     = mediaUrl,
                    headers = mapOf("User-Agent" to chromeUa, "Accept" to "*/*"),
                    referer = masterUrl
                )
                if (!v.text.contains("#EXTINF")) {
                    Log.w("DZP-YENI", "mntplayer: varyant #EXTINF icermiyor (${v.text.length} B)")
                    return false
                }
                Log.d("DZP-YENI", "mntplayer varyant » $mediaUrl (${v.text.length} B, EXTINF=${Regex("#EXTINF").findAll(v.text).count()}, KEY=${v.text.contains("#EXT-X-KEY")})")
            } else if (!master.text.contains("#EXTINF")) {
                Log.w("DZP-YENI", "mntplayer: ne STREAM-INF ne EXTINF var")
                return false
            }

            // * 2026-11-29 KOK NEDEN (cihazda oynatma basarisiz oluyordu):
            // * Bu sunucuda video.m3u8 SADECE VIDEO icerir — ses AYRI bir gruptadir.
            // * Olcum: video varyantinin moof'unda traf(track)=1, ses yok.
            // *   Master'da #EXT-X-MEDIA ile audio-0.m3u8 (TR) + audio-1.m3u8 (EN) ayri listeler.
            // * v135 bu VARYANTI player'a veriyordu -> SESSIZ video (ya da hic acilmiyor).
            // * Ayni sekilde subs-0.m3u8 altyazi listesi de kayboluyordu.
            // * DOGRUSU: MASTER'i vermek. Master, STREAM-INF + AUDIO="aud" + SUBTITLES="subs"
            // * grup referanslarini tasir; ExoPlayer sesi ve altyaziyi kendisi baglar.
            // * (Olculdu: master 630 B, application/vnd.apple.mpegurl, 1 STREAM-INF + 2 ses + 1 altyazi.)
            val mediaKok = "https://" + masterUrl.substringAfter("//").substringBefore("/")
            callback.invoke(
                newExtractorLink(
                    source  = this.name,
                    name    = "${this.name} [mntplayer]",
                    url     = masterUrl,
                    type    = ExtractorLinkType.M3U8
                ) {
                    this.referer = mediaKok + "/"
                    this.quality = 1080
                    this.headers = mapOf("User-Agent" to chromeUa, "Referer" to mediaKok + "/")
                }
            )

            // * Altyazi listesi (subs-N.m3u8) master'da #EXT-X-MEDIA TYPE=SUBTITLES olarak
            // * duruyor; icindeki tek segment subs-N.vtt. Bu VTT dosyalarini ayrica kaydediyoruz
            // * ki oynaticida altyazi secilebilsin.
            runCatching {
                val altyaziGruplari = Regex("""#EXT-X-MEDIA:TYPE=SUBTITLES,[^\n]*LANGUAGE="([^"]+)"[^\n]*URI="([^"]+)"""")
                    .findAll(master.text)
                altyaziGruplari.forEach { m ->
                    val dil    = m.groupValues[1]
                    val liste  = mutlakUrl(m.groupValues[2], masterUrl)
                    val lYanit = app.get(
                        url     = liste,
                        headers = mapOf("User-Agent" to chromeUa, "Accept" to "*/*"),
                        referer = masterUrl
                    )
                    val vtt = lYanit.text.lines()
                        .map { it.trim() }
                        .firstOrNull { it.isNotEmpty() && !it.startsWith("#") }
                    if (vtt != null) {
                        subtitleCallback.invoke(SubtitleFile(dil, mutlakUrl(vtt, liste)))
                    }
                }
            }.onFailure { Log.w("DZP-YENI", "mntplayer altyazi listesi alinamadi: ${it.message}") }

            return true
        } catch (e: Exception) {
            Log.e("DZP-YENI", "mntplayer zinciri hata: ${e.message}")
            return false
        }
    }

    // * 2026-11-22 YENI TASARIM ZINCIRI (dizipal1.rest / dizipal2152.com)
    // * Kanitlanmis akis (segment baytlari dahil olculdu):
    // *   bolum/dizi sayfasi -> a.episode-card-link[data-iframe-url=/embed/?token=..]
    // *   -> /embed/?token=..  (base64 parcali JS)  -> https://<player>/<slug>-<N>-sezon-<N>-bolum?site=dizipal2
    // *   -> player JS: var videoSrc = "/hls/<base64>"  -> https://<cdn>/storage/media/<id>-720.mp4/gomindex.m3u8
    // *   -> media/masker m3u8; segmentler gomplayer-N.jpeg (ICERIK MPEG-TS) VEYA video-N.m4s (fMP4)
    // ============================================================================================
    private suspend fun yeniTasarimLinkler(
        data: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        try {
            val chromeUa = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/122.0.0.0 Safari/537.36"
            val iframeBasliklari = mapOf(
                "User-Agent"      to chromeUa,
                "Accept"          to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
                "Accept-Language" to "tr-TR,tr;q=0.9,en;q=0.8",
                "Sec-Fetch-Dest"  to "iframe",
                "Sec-Fetch-Mode"  to "navigate",
                "Sec-Fetch-Site"  to "same-origin"
            )

            // 1) Bolum sayfasi (yoksa dizi kokune in) ve embed token'i bul
            var sayfa = app.get(url = data, headers = iframeBasliklari)

            // * 2026-11-23 OLCUM (KRITIK KOK NEDEN): site iframe yolunu YINE degistirdi.
            // * Bolum sayfasinda artik "a.episode-card-link[data-iframe-url]" HIC YOK (0 adet,
            // * 4 farkli bolumde olculdu). Yerine dogrudan player iframe'i gomuluyor:
            // *   <iframe id="montana-frame" src="https://vod.mntplayer.com:8443/series/<seriId>/<epId>"
            // *           data-base="..."><iframe id="trailer-iframe">
            // * Bu yuzden v133'teki episode-card-link yolu bulamiyor, eski data-cfg yoluna dusuyor
            // * (o da artik yok) -> TUM bolumlerde oynatma basarisiz. Asagidaki yol bunu cozer.
            // * ESKI episode-card-link yolu SILINMEDI, site eski tasarima donerse diye korunuyor.
            val montanaIframe = sayfa.document
                .selectFirst("iframe#montana-frame[src]")?.attr("src")?.trim()
                ?.takeIf { it.startsWith("http") }
                ?: sayfa.document.select("iframe[src]")
                    .map { it.attr("src").trim() }
                    .firstOrNull { it.startsWith("http") && !it.contains("trailer") && !it.contains("youtube") }

            if (montanaIframe != null) {
                Log.d("DZP-YENI", "montana-frame iframe » $montanaIframe")
                if (mntPlayerLinkler(montanaIframe, data, chromeUa, subtitleCallback, callback)) return true
                Log.w("DZP-YENI", "mntplayer zinciri sonuc vermedi, episode-card-link yolu deneniyor")
            }

            var embedYolu = sayfa.document.selectFirst("a.episode-card-link[data-iframe-url]")?.attr("data-iframe-url")?.trim()
                ?.takeIf { it.isNotEmpty() }

            // Bolum URL'sinde kart yoksa dizi sayfasina in ve dogru bolumun kartini bul
            if (embedYolu == null) {
                val diziUrl = if (Regex("/\\d+-sezon/").containsMatchIn(data)) {
                    data.replace(Regex("/\\d+-sezon/.*$"), "")
                } else {
                    data
                }
                if (diziUrl != data) {
                    sayfa = app.get(url = diziUrl, headers = iframeBasliklari)
                }
                val kartlar = sayfa.document.select("a.episode-card-link[data-iframe-url]")
                val anahtar = Regex("/(\\d+)-sezon/(\\d+)-bolum").find(data)
                val hedef = if (anahtar != null) {
                    val s = anahtar.groupValues[1]
                    val b = anahtar.groupValues[2]
                    kartlar.firstOrNull {
                        it.attr("data-season") == s && it.attr("data-episode") == b
                    } ?: kartlar.firstOrNull()
                } else {
                    kartlar.firstOrNull()
                }
                embedYolu = hedef?.attr("data-iframe-url")?.trim()?.takeIf { it.isNotEmpty() }
            }

            // * 2026-12-07 KOK NEDEN (olculdu, 6 bolum): site "data-iframe-url" alanini cogu bolumde
            // * BOS birakiyor (slot var, deger ""). Olcum: yabik 12/12 bos, pride 6/6 bos,
            // * world-war 4/4 bos, kutsal 1/1 bos, susuz 1/1 bos; sadece bleach 13/13 DOLU.
            // * Eski kod burada "return false" diyordu => bolumlerin ~%60'i HIC denenmeden olu.
            // * COZUM: token bossa AYNI player'a SLUG yolu ile git. Slug = bolum URL'sinin
            // * "/dizi/" sonrasi, "/" -> "-" (or. pride-and-prejudice-1-sezon-1-bolum).
            // * Olculdu: 12 dizinin 5'inde slug yolu videoSrc dondurdu, 3'unde segment 0x47 ile
            // * baslayan GERCEK MPEG-TS indirildi. Site slug yolunu token'siz da servis ediyor.
            // * ESKI YOL SILINMEDI: token varsa once o denenir.
            var playerUrl: String? = null

            if (embedYolu != null) {
                Log.d("DZP-YENI", "embed yolu » $embedYolu")
                val kok = mainUrl.trimEnd('/')
                val embedUrl = if (embedYolu.startsWith("http")) embedYolu else "$kok/$embedYolu".replace("//embed/", "/embed/")

                // 2) /embed/ sayfasindaki base64 parcalarini birlestir -> player URL
                val embedYanit = app.get(url = embedUrl, headers = iframeBasliklari, referer = data)
                playerUrl = embedYanit.text
                    .let { Regex("\"([A-Za-z0-9+/=]{4,})\"").findAll(it).map { m -> m.groupValues[1] }.toList() }
                    .mapNotNull { parca -> b64Metin(parca) }
                    .joinToString("")
                    .takeIf { it.startsWith("http") }
                if (playerUrl == null) {
                    Log.w("DZP-YENI", "embed sayfasindan player URL cikarilamadi (${embedYanit.text.length} B)")
                } else {
                    Log.d("DZP-YENI", "player URL » $playerUrl")
                }
            } else {
                Log.w("DZP-YENI", "embed yolu (data-iframe-url) bos/yok — slug yolu denenecek")
            }

            // * YENI (2026-12-07): slug yolu — token yoksa VEYA token yolu sonuc vermezse
            if (playerUrl == null) {
                val slug = data.substringAfter("/dizi/", "")
                    .substringBefore("?")
                    .trimEnd('/')
                    .replace("/", "-")
                if (slug.isNotEmpty()) {
                    playerUrl = "$PALV2_DOP/$slug?site=$PALV2_SITE"
                    Log.d("DZP-YENI", "slug yolu » $playerUrl")
                }
            }

            if (playerUrl == null) {
                Log.w("DZP-YENI", "player URL bulunamadi (token ve slug yollari)")
                return false
            }

            // 3) Player sayfasindan videoSrc -> manifest
            val playerYanit = app.get(
                url     = playerUrl,
                headers = mapOf("User-Agent" to chromeUa, "Accept" to "*/*"),
                referer = data
            )
            val videoSrc = Regex("""var\s+videoSrc\s*=\s*"([^"]+)"""").find(playerYanit.text)?.groupValues?.get(1)
            if (videoSrc == null) {
                Log.w("DZP-YENI", "player sayfasinda videoSrc yok (${playerYanit.text.length} B)")
                return false
            }
            val isDirectFile = Regex("""var\s+isDirectFile\s*=\s*true""").containsMatchIn(playerYanit.text)

            // * 2026-12-14 KOK NEDEN (olculdu, dizipal1.rest): site artik videoSrc'yi
            // *   B64 OLARAK DEGIL, DUZ URL olarak veriyor:
            // *     var videoSrc = "https://vd.palv2.cfd/stream/258711?exp=...&sig=..."
            // *   Eski kod her degeri b64Metin() ile cozmeye calisiyordu; duz URL base64
            // *   sanilip "'ivgw-n|]^{_y('" gibi cope donusuyor, startsWith("http") false
            // *   olunca link HIC donmuyordu (sessiz basarisizlik).
            // * GERIYE UYUMLU: once duz URL mi bak, degilse ESKI /hls/<b64> yolunu dene.
            val duzUrl  = videoSrc.takeIf { it.startsWith("http://") || it.startsWith("https://") }
            val cozulen = duzUrl ?: b64Metin(videoSrc.removePrefix("/hls/"))
            if (cozulen == null || !cozulen.startsWith("http")) {
                Log.w("DZP-YENI", "videoSrc cozulemedi: $videoSrc")
                return false
            }
            Log.d("DZP-YENI", "videoSrc » $cozulen (isDirectFile=$isDirectFile)")

            // * 2026-12-07 (olculdu): manifest CDN'de dogrudan ACILMIYOR.
            // * https://jan.d1iz-b0ok.xyz/storage/media/<id>-720.mp4/index.m3u8 -> HTTP 404
            // * https://dop.palv2.cfd/hls/<ayni b64> -> HTTP 200 application/vnd.apple.mpegurl
            // * Yani player bir PROXY: cozulen adres ancak /hls/ altinda servis ediliyor.
            // * Segmentler de bu proxy uzerinden geliyor (gomplayer-N.jpeg, ICERIK video/mp2t).
            // * Once dogrudan adresi dene (eski davranis), olmazsa proxy'ye gec.
            val playerKok = "https://" + playerUrl.substringAfter("//").substringBefore("/")
            val hlsProxy  = playerKok + videoSrc
            if (isDirectFile) {
                // * 2026-12-14: Bu oynatici altyazilari AYRI bir JSON dizisinde veriyor:
                // *   var subtitlesData = [{"url":"https://vd.palv2.cfd/stream/<id>/sub?exp=..&sig=..","label":"Türkçe"}];
                // * v139 bunu hic okumuyordu -> MP4 oynasa bile altyazi kayboluyordu.
                runCatching {
                    val subJson = Regex("""var\s+subtitlesData\s*=\s*(\[[\s\S]*?\]);""")
                        .find(playerYanit.text)?.groupValues?.get(1)
                    if (subJson != null) {
                        val dizi = org.json.JSONArray(subJson)
                        for (i in 0 until dizi.length()) {
                            val o   = dizi.optJSONObject(i) ?: continue
                            val url = o.optString("url").takeIf { it.startsWith("http") } ?: continue
                            val lbl = o.optString("label").ifBlank { "Türkçe" }
                            subtitleCallback.invoke(SubtitleFile(lbl, url))
                            Log.d("DZP-YENI", "altyazi eklendi: $lbl")
                        }
                    }
                }.onFailure { Log.w("DZP-YENI", "altyazi okunamadi: ${it.message}") }

                callback.invoke(
                    newExtractorLink(
                        source  = this.name,
                        name    = "${this.name} [mp4]",
                        url     = cozulen,
                        type    = ExtractorLinkType.VIDEO
                    ) {
                        this.referer = playerKok + "/"
                        this.quality = 720
                        this.headers = mapOf("User-Agent" to chromeUa, "Referer" to playerKok + "/")
                    }
                )
                return true
            }

            // * manifest GUVENLIK KONTROLU: gercekten HLS mi?
            // * Once dogrudan adres, olmazsa /hls/ proxy'si denenir.
            var mfMetin = app.get(url = cozulen, headers = mapOf("User-Agent" to chromeUa, "Accept" to "*/*"), referer = playerKok + "/")
                .text
                .takeIf { it.contains("#EXTM3U") }
            var manifestUrl = cozulen
            if (mfMetin == null) {
                Log.d("DZP-YENI", "dogrudan manifest HLS degil, /hls/ proxy deneniyor")
                mfMetin = app.get(url = hlsProxy, headers = mapOf("User-Agent" to chromeUa, "Accept" to "*/*"), referer = playerUrl)
                    .text
                    .takeIf { it.contains("#EXTM3U") }
                manifestUrl = hlsProxy
            }
            if (mfMetin == null) {
                Log.w("DZP-YENI", "manifest HLS degil (ne dogrudan ne proxy)")
                return false
            }

            // * Master ise gercek medya playlist'ini cek; degilse kendisi zaten media playlist
            var mediaUrl  = manifestUrl
            var mediaRef  = playerKok + "/"
            if (mfMetin.contains("#EXT-X-STREAM-INF")) {
                val varyant = mfMetin.lineSequence()
                    .map { it.trim() }
                    .firstOrNull { it.isNotEmpty() && !it.startsWith("#") }
                if (varyant != null) {
                    mediaUrl = mutlakUrl(varyant, manifestUrl)
                    val v    = app.get(url = mediaUrl, headers = mapOf("User-Agent" to chromeUa, "Accept" to "*/*"), referer = manifestUrl)
                    if (!v.text.contains("#EXTINF")) {
                        Log.w("DZP-YENI", "varyant #EXTINF icermiyor")
                        return false
                    }
                    Log.d("DZP-YENI", "varyant » $mediaUrl (${v.text.length} B, EXTINF=${"#EXTINF".toRegex().findAll(v.text).count()})")
                }
            } else if (!mfMetin.contains("#EXTINF")) {
                Log.w("DZP-YENI", "playlist #EXTINF icermiyor")
                return false
            }

            callback.invoke(
                newExtractorLink(
                    source  = this.name,
                    name    = "${this.name} [HLS]",
                    url     = mediaUrl,
                    type    = ExtractorLinkType.M3U8
                ) {
                    this.referer = mediaRef
                    this.quality = 720
                    this.headers = mapOf("User-Agent" to chromeUa, "Referer" to mediaRef)
                }
            )
            return true
        } catch (e: Exception) {
            Log.e("DZP-YENI", "yeni tasarim zinciri hata: ${e.message}")
            return false
        }
    }
}

private fun b64ToBytes(s: String): ByteArray? = try {
    val normalized = s.replace('-', '+').replace('_', '/')
        .padEnd((s.length + 3) / 4 * 4, '=')
    Base64.decode(normalized, Base64.DEFAULT)
} catch (e: Exception) { null }

// * 2026-11-22: Yeni tasarimda URL'ler base64 parcalari halinde veriliyor.
// * Bosluk/kaçış karakteri iceren parcalar decode edilemezse sessizce atlanir.
private fun b64Metin(s: String): String? = try {
    val temiz = s.trim().replace('\n', ' ').replace("\\/", "/")
    if (temiz.isEmpty()) null
    else String(
        Base64.decode(temiz.replace('-', '+').replace('_', '/').padEnd((temiz.length + 3) / 4 * 4, '='), Base64.DEFAULT),
        Charsets.UTF_8
    ).filter { it.code in 32..126 }
} catch (e: Exception) { null }

// * goreli bir m3u8 yolunu, referans URL'sinin kokune gore mutlak hale getirir.
private fun mutlakUrl(yol: String, referans: String): String = when {
    yol.startsWith("http") -> yol
    yol.startsWith("//")   -> "https:$yol"
    else -> {
        val kok = referans.substringBefore("?").substringBeforeLast("/")
        if (yol.startsWith("/")) {
            "https://" + referans.substringAfter("//").substringBefore("/") + yol
        } else {
            "$kok/$yol"
        }
    }
}

private fun xorBytes(a: ByteArray, b: ByteArray): ByteArray {
    val len = minOf(a.size, b.size)
    return ByteArray(len) { (a[it].toInt() xor b[it].toInt()).toByte() }
}

private fun decryptEnc(enc: JSONObject): String? {
    return try {
        val k1 = b64ToBytes(enc.getString("k1")) ?: return null
        val k2 = b64ToBytes(enc.getString("k2")) ?: return null
        val iv = b64ToBytes(enc.getString("iv")) ?: return null
        val ct = b64ToBytes(enc.getString("c"))  ?: return null

        val key = xorBytes(k1, k2)

        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(
            Cipher.DECRYPT_MODE,
            SecretKeySpec(key, "AES"),
            IvParameterSpec(iv)
        )
        String(cipher.doFinal(ct), Charsets.UTF_8).takeIf { it.isNotBlank() }
    } catch (e: Exception) {
        Log.e("DZP", "decryptEnc hata: ${e.message}")
        null
    }
}