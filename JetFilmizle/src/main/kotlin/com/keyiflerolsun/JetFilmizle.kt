// ! Bu araç @keyiflerolsun tarafından | @KekikAkademi için yazılmıştır.

package com.keyiflerolsun

import android.util.Log
import org.jsoup.nodes.Element
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.APIHolder.capitalize
import com.lagradost.cloudstream3.utils.*
import com.lagradost.cloudstream3.LoadResponse.Companion.addActors

class JetFilmizle : MainAPI() {
    // * 2026-10-23: .now -> .app kanonik adres (SAGLIK.py 302 yakaladi). .app: 6 yol HTTP 200,
    // *             div.film-card secici 48-107 kart, baslik "JetFilmizle - Film Izle..." dogrulandi.
    // * 2026-12-04 ADRES DEGISIKLIGI .app -> .eu: .app (ve www.app) artik
    // *             301 ile https://jetfilmizle.eu/ adresine yonlendiriyor. Ayni marka,
    // *             ayni <title>, ayni CDN (cdn.jetfilmizle.eu) -> gercek tasima, look-alike DEGIL.
    // *             TASARIM DA DEGISTI: kart basligi ".card-title a" -> "h3.fc-title" (0/48 -> 48/48).
    // *             TAM OYNATMA DOGRULANDI (2026-12-04): film_id=19780 -> POST /jetplayer
    // *             (dublaj/0) -> iframe playerx.info -> ... master m3u8 STREAM-INF=6 ->
    // *             varyant 411861 B EXTINF=915 -> SEGMENT 247220 B, video/MP2T,
    // *             ilk bayt 0x47, 188'in tam kati = GERCEK VIDEO.
    override var mainUrl              = "https://jetfilmizle.eu"
    override var name                 = "JetFilmizle"
    override val hasMainPage          = true
    override var lang                 = "tr"
    override val hasQuickSearch       = false
    override val supportedTypes       = setOf(TvType.Movie)

    override val mainPage = mainPageOf(
        mainUrl to "Son Filmler",
        "${mainUrl}/saglayici/netflix"        to "Netflix",
        "${mainUrl}/gunun-kesleri"            to "Editörün Seçimi",
        "${mainUrl}/yerli-filmler"            to "Türk Filmleri",
        "${mainUrl}/diziler"                  to "Diziler",
        "${mainUrl}/nette-ilkler"             to "Nette İlk Filmler"
    )

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val baseUrl = request.data
        val urlpage = if (page == 1) baseUrl else "$baseUrl/page/$page"
        val document = app.get(urlpage).document

        // HTML'de her bir içerik "div.film-card" sınıfına sahip bir kart içinde tutuluyor.
        val home = document.select("div.film-card").mapNotNull { it.toSearchResult() }

        return newHomePageResponse(request.name, home)
    }

    private fun Element.toSearchResult(): SearchResponse? {
        // 1. URL'yi al: İlk <a> etiketinin href'i direkt olarak içeriğe gidiyor.
        val href = fixUrlNull(this.selectFirst("a")?.attr("href")) ?: return null

        // 2. Başlığı al.
        // * 2026-12-04 KOK NEDEN: .app -> .eu tasarim degisikligi. Eski tasarimda baslik
        // * ".card-title a" icindeydi; yeni tasarimda bu sinif TAMAMEN KALKTI (olcum:
        // * 48 kartin 48'inde ".card-title" YOK). Yeni baslik: <h3 class="fc-title">.
        // * Olcum (jetfilmizle.eu /, 2026-12-04): h3->48/48, h3.fc-title->48/48,
        // * ".card-title a"->0/48. Bu yuzden eski secici SILINMEDI, yeni secici ONE eklendi.
        var title = this.selectFirst("h3.fc-title")?.text()?.trim()
            ?: this.selectFirst("h3")?.text()?.trim()
            ?: this.selectFirst(".card-title a")?.text()?.trim()
            ?: this.selectFirst("a[title]")?.attr("title")?.trim()
            ?: return null
        // İleride başlıklarda " izle" takısı gelirse diye güvenli bir şekilde temizleyelim.
        title = title.substringBeforeLast(" izle").trim()

        // 3. Afiş URL'sini al: ".film-poster img" içinde src olarak duruyor.
        // Ancak lazy-loading (sonradan yüklenme) durumlarına karşı önce data-src kontrolü yapmak best-practice'dir.
        val imgElement = this.selectFirst(".film-poster img")
        val posterUrl = fixUrlNull(
            imgElement?.attr("data-src")?.takeIf { it.isNotBlank() }
                ?: imgElement?.attr("src")
        )

        // 4. Senior Dokunuşu: İçerik film mi dizi mi? URL yapısından dinamik olarak tespit ediyoruz.
        // Örnek: https://jetfilmizle.net/dizi/ejderhalar-prensi
        val isTvSeries = href.contains("/dizi/", ignoreCase = true)
        val tvType = if (isTvSeries) TvType.TvSeries else TvType.Movie

        // Cloudstream'in yapısına uygun olarak sonucu dön.
        return newMovieSearchResponse(title, href, tvType) {
            this.posterUrl = posterUrl
        }
    }

    override suspend fun search(query: String): List<SearchResponse> {
        // * 2026-10-23: .app tasariminda arama POST DEGIL GET. Formu ölçüldü:
        // *   <form action="/arama" method="GET"><input name="q"></form>
        // * Eski POST /arama?q= + data=mapOf("s" to query) .app'de 404 donuyordu.
        // * GET /arama?q=<sorgu> -> HTTP 200, div.film-card 48 kart (dogrulandi).
        val q = java.net.URLEncoder.encode(query, "UTF-8")
        val document = app.get(
            "${mainUrl}/arama?q=$q",
            referer = "${mainUrl}/"
        ).document

        return document.select("div.film-card").mapNotNull { it.toSearchResult() }
    }

    override suspend fun quickSearch(query: String): List<SearchResponse> = search(query)

    override suspend fun load(url: String): LoadResponse? {
        val document = app.get(url).document

        // 1. Başlık: Artık h1.film-title içinde.
        // "ownText()" kullanarak içindeki orijinal adı tutan <span> etiketini dışarıda bırakıyoruz.
        val title = document.selectFirst("h1.film-title")?.ownText()?.trim()
            ?: document.selectFirst("h1.film-title")?.text()?.substringBefore("(")?.trim()
            ?: return null

        // 2. Afiş: Artık .film-poster sınıfına sahip.
        val imgElement = document.selectFirst("img.film-poster")
        val poster = fixUrlNull(
            imgElement?.attr("data-src")?.takeIf { it.isNotBlank() }
                ?: imgElement?.attr("src")
        )

        // 3. Yıl: Yeni HTML'de "Yapım: 2026" gibi net bir div yok.
        // Ancak Trakt.tv linkinin sonunda (örn: ...-2026) geçiyor. Oradan çekmek çok daha güvenli.
        // Eğer Trakt linki yoksa, fallback olarak metnin içinden ilk mantıklı yılı (Regex ile) arıyoruz.
        val traktUrl = document.selectFirst("a.trakt")?.attr("href")
        var year = traktUrl?.substringAfterLast("-")?.toIntOrNull()
        if (year == null) {
            val textMatch = Regex("""\b(19|20)\d{2}\b""").find(document.text())
            year = textMatch?.value?.toIntOrNull()
        }

        // 4. Açıklama: div.description-text içine taşınmış.
        val description = document.selectFirst("div.description-text")?.text()?.trim()

        // DİKKAT: Gönderdiğin HTML parçasında Etiketler, Oyuncular ve Benzer Filmler kısmı yok.
        // Bu yüzden buradaki seçicileri genelleyerek korudum. Eğer sayfada bu kısımlar da değiştiyse,
        // o bölümlerin HTML'ini gönderdiğinde burayı da nokta atışı güncelleyebiliriz.

        val tags = document.select("div.catss a, div.film-categories a").map { it.text().trim() }

        val actors = document.select("div.oyuncu, div.cast-item").mapNotNull {
            val name = it.selectFirst("div.name, span.actor-name")?.text()?.trim() ?: return@mapNotNull null
            val actorImg = it.selectFirst("img")
            val actorPoster = fixUrlNull(
                actorImg?.attr("data-src")?.takeIf { src -> src.isNotBlank() }
                    ?: actorImg?.attr("src")
            )
            Actor(name, actorPoster)
        }

        // Benzer filmler için bir önceki sorunda yazdığımız getMainPage yapısını buraya da entegre ettim.
        val recommendations = document.select("div#benzers article, div.film-card").mapNotNull {
            var recName = it.selectFirst(".card-title a")?.text()?.trim()
                ?: it.selectFirst("h2 a, h3 a")?.text()?.trim()
                ?: return@mapNotNull null

            recName = recName.substringBeforeLast(" izle").trim()

            val recHref = fixUrlNull(it.selectFirst("a")?.attr("href")) ?: return@mapNotNull null

            val recImg = it.selectFirst("img")
            val recPosterUrl = fixUrlNull(
                recImg?.attr("data-src")?.takeIf { src -> src.isNotBlank() }
                    ?: recImg?.attr("src")
            )

            newMovieSearchResponse(recName, recHref, TvType.Movie) {
                this.posterUrl = recPosterUrl
            }
        }

        return newMovieLoadResponse(title, url, TvType.Movie, url) {
            this.posterUrl       = poster
            this.year            = year
            this.plot            = description
            this.tags            = tags
            this.recommendations = recommendations
            addActors(actors)
        }
    }

    override suspend fun loadLinks(data: String, isCasting: Boolean, subtitleCallback: (SubtitleFile) -> Unit, callback: (ExtractorLink) -> Unit): Boolean {
        Log.d("JTF", "loadLinks » $data")

        val document = app.get(
            data,
            headers = mapOf(
                "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36",
                "Referer"    to "$mainUrl/"
            )
        ).document

        
        val filmId = document.selectFirst("input[name=film_id]")?.attr("value")
        Log.d("JTF", "film_id » $filmId")
        if (filmId.isNullOrBlank()) {
            Log.e("JTF", "film_id bulunamadı!")
            return false
        }

        
        val playerTypes = listOf("dublaj", "altyazili")
        val sourceButtons = document.select(".player-source-btn")
        val maxIndex = sourceButtons.mapNotNull { it.attr("data-source-index").toIntOrNull() }.maxOrNull() ?: 4

        for (playerType in playerTypes) {
            for (sourceIndex in 0..maxIndex) {
                try {
                    Log.d("JTF", "jetplayer POST » film_id=$filmId source=$sourceIndex type=$playerType")

                    
                    val responseText = app.post(
                        "$mainUrl/jetplayer",
                        headers = mapOf(
                            "User-Agent"       to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36",
                            "Referer"          to data,
                            "X-Requested-With" to "XMLHttpRequest",
                            "Content-Type"     to "application/x-www-form-urlencoded"
                        ),
                        data = mapOf(
                            "film_id"      to filmId,
                            "source_index" to sourceIndex.toString(),
                            "player_type"  to playerType
                        )
                    ).text

                    Log.d("JTF", "jetplayer response » ${responseText.take(300)}")

                    if (responseText.isBlank()) continue

                    
                    val responseDoc  = responseText.let { org.jsoup.Jsoup.parse(it) }
                    val iframeEl     = responseDoc.selectFirst("iframe") ?: continue
                    var iframeSrc    = iframeEl.attr("src").takeIf { it.isNotBlank() } ?: continue

                    
                    if (iframeSrc.startsWith("//")) iframeSrc = "https:$iframeSrc"

                    Log.d("JTF", "iframe bulundu » $iframeSrc")

                    val sourceName = when (playerType) {
                        "dublaj"    -> "Dublaj"
                        "altyazili" -> "Altyazılı"
                        else        -> playerType
                    }

                    // * 2026-12-15 CANLI OLCUM (videopark.top):
                    // *   jetplayer -> iframe https://videopark.top/vip/?id=<id>
                    // *   sayfada sabitler: WORKER_URL=dplayer.erikkalinina1994.workers.dev,
                    // *     PUB_ID (6b0c8a...), PUBLISHER_ID (67f406...), VIDEO_ID
                    // *   GET {WORKER}/api/stream?pubId=..&title=<id>&publisherId=..  (Referer+Origin videopark.top)
                    // *   -> JSON hlsSource.file -> master (STREAM-INF) -> varyant (EXTINF=1171)
                    // *   -> segment 350432 B, ilk bayt 0x47 = GERCEK MPEG-TS (kanitlandi).
                    // *   Erreferentziak zorunlu: Referer/Origin videopark.top; yoksa 403.
                    // * generic loadExtractor bu zinciri cozemedigi icin ozel yol.
                    if (iframeSrc.contains("videopark.top", ignoreCase = true)) {
                        videoparkLink(iframeSrc, data, subtitleCallback, callback)
                        continue
                    }

                    loadExtractor(iframeSrc, data, subtitleCallback, callback)

                } catch (e: Exception) {
                    Log.e("JTF", "Kaynak yükleme hatası [idx=$sourceIndex type=$playerType]: ${e.message}")
                }
            }
        }

        return true
    }

    /**
     * 2026-12-15: videopark.top embed'ini cozer.
     *   sayfa -> WORKER_URL/PUB_ID/PUBLISHER_ID -> worker /api/stream JSON -> hlsSource.file
     *   -> master m3u8 (Referer+Origin videopark.top zorunlu) -> varyant -> segment MPEG-TS.
     */
    private suspend fun videoparkLink(
        iframeUrl: String,
        pageReferer: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        return try {
            val page = app.get(
                iframeUrl,
                headers = mapOf("Referer" to pageReferer, "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36")
            ).text

            val workerUrl = Regex("""WORKER_URL\s*=\s*['"]([^'"]+)['"]""").find(page)?.groupValues?.get(1) ?: return false
            val pubId     = Regex("""PUB_ID\s*=\s*['"]([^'"]+)['"]""").find(page)?.groupValues?.get(1) ?: return false
            val pubId2    = Regex("""PUBLISHER_ID\s*=\s*['"]([^'"]+)['"]""").find(page)?.groupValues?.get(1)
            val videoId   = Regex("""VIDEO_ID\s*=\s*['"]([^'"]+)['"]""").find(page)?.groupValues?.get(1)
                ?: Regex("""[?&]id=(\d+)""").find(iframeUrl)?.groupValues?.get(1)
                ?: return false

            val apiUrl = "$workerUrl/api/stream?pubId=$pubId&title=$videoId" +
                (if (pubId2 != null) "&publisherId=$pubId2" else "")

            val json = app.get(
                apiUrl,
                headers = mapOf(
                    "Referer" to "https://videopark.top/",
                    "Origin"  to "https://videopark.top",
                    "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
                )
            ).text

            val hls = Regex(""""file"\s*:\s*"([^"]+)"""").find(json)?.groupValues?.get(1)
                ?: Regex(""""hlsSource"\s*:\s*\{[^}]*"file"\s*:\s*"([^"]+)"""").find(json)?.groupValues?.get(1)
            if (hls.isNullOrBlank()) return false

            callback.invoke(
                newExtractorLink(
                    source = this.name,
                    name   = "${this.name} [videopark]",
                    url    = hls,
                    type   = ExtractorLinkType.M3U8
                ) {
                    this.referer = "https://videopark.top/"
                    this.quality = Qualities.Unknown.value
                    this.headers = mapOf(
                        "Referer" to "https://videopark.top/",
                        "Origin"  to "https://videopark.top",
                        "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
                    )
                }
            )
            true
        } catch (e: Exception) {
            Log.e("JTF", "videopark zinciri hata: ${e.message}")
            false
        }
    }

	    private fun String.addMarks(str: String): String {
        return this.replace(Regex("\"?$str\"?"), "\"$str\"")
    }
}
