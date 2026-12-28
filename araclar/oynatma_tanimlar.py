"""24 eklenti icin oynatma tanimlari (CANLI olculdu 2026-12-15, bu oturumda guncellendi).

KURAL: main_url eklentinin .kt dosyasindaki `override var mainUrl` ile AYNI olmali,
kategori yolu da eklentinin mainPage() listesindeki GERCEK bir URL olmali.
Olcum yontemi: her kategori sayfasinda detay linki deseni aranir; 0 eslesen tanim
"olculemedi" demektir, "eklenti bozuk" demek DEGILDIR.

2026-12-15 GUNCELLEMELER (bu oturum):
  - DiziYou  eklendi: mainUrl www.diziyou.love, bolum URL'si <slug>-<S>-sezon-<B>-bolum/
  - SinemaCX eklendi: mainUrl sinemacc.com, /tur/... rotalari, kart div.film_kutusu
  - FullHDFilmizlesene eklendi: mainUrl www.fullhdfilmizlesene.now, /filmizle/... slug'lari
  - FilmModu duzeltildi: filmmodu.one -> filmmodu.cafe (/filmler, div[data-pv] pilavyerplay)
  - DiziBox duzeltildi: detay /diziler/<slug>/ -> sezon -> bolum /<slug>-<S>-sezon-<B>-bolum-izle/
    (ESKI tanim /diziler/... bictimini bolum sanip 0 aday veriyordu -> YANLIS NEGATIF)
  - CanliTV bilinçli olarak DISARIDA birakildi: mainUrl duz M3U listesi, scrape yok
    (TRT 1 segment 327680 B 0x47 kanitlandi; prover kategori/iframe aramaz).
"""

TANIMLAR = {
    'DiziMom': dict(main='https://ddizimom.biz', yol='/diziler',
                    detay=r'(https://ddizimom\.biz/dizi/[a-z0-9\-]+)',
                    bolum=r'href="([^"]*sezon-\d+/bolum-\d+[^"]*)"'),
    # * 2026-12-23: guncel site dizipal2168.com (eski tasarim). /bolumler kartlari
    # * /bolum/<slug>-<S>-sezon-<B>-bolum; oynatma Bootcap data-cfg + ajax-player-config.
    # * 2026-12-25: plugin v144 mainUrl dizipal2169.com (2168 TLS RST; 2169 eski tasarim).
    # * 2026-12-28: 2169 TLS RST; duyurudaki 2170 canli ve ayni eski tasarim.
    'DiziPal': dict(main='https://dizipal2170.com', yol='/bolumler',
                    detay=r'href="(https://dizipal2170\.com/bolum/[^"]+)"',
                    bolum=None),
    'Ddizi': dict(main='https://www.ddizi.tel', yol='/yeni-eklenenler8',
                  detay=r'(https://www\.ddizi\.tel/diziler/\d+/[a-z0-9\-]+)',
                  bolum=None),
    # * duzeltme: /diziler/<slug>/ bir DIZI sayfasi (bolum degil); bolumler
    # * sezon sayfasindan article.grid-box > a.season-episode ile gelir ve
    # * kok seviyeli "<slug>-<S>-sezon-<B>-bolum-izle/" URL'sine gider.
    'DiziBox': dict(main='https://www.dizibox.live', yol='/diziler',
                    detay=r'(https://www\.dizibox\.live/diziler/(?!page)[a-z0-9\-]+/)',
                    bolum=r'href="(https://www\.dizibox\.live/[a-z0-9\-]+-sezon-\d+-bolum-izle/)"'),
    'SetFilmIzle': dict(main='https://www.setfilmizle.ltd', yol='/tur/aksiyon/',
                        detay=r'(https://www\.setfilmizle\.ltd/film/[a-z0-9\-]+)',
                        bolum=None),
    # * 2026-12-16: ilk kart telifli olabilir (enc/sources yok). Somut bir film sabitle.
    # * 2026-12-21: eski sabit /film/mouse/izle katalogdan dusmus (0 eslesme -> YANLIS NEGATIF).
    # * Kategori /film/<slug>/izle kartlari verir; ilk kart dizi bolumu olabilir, film karti sec.
    'SelcukFlix': dict(main='https://selcukflix.app', yol='/film-izle',
                       detay=r'href="(/film/(?![^"/]*bolum)[a-z0-9\-]+/izle)"', bolum=None),
    # 2026-12-16: dizilla.now -> dizilla.la (yeni Next.js app-router tasarim)
    'Dizilla': dict(main='https://dizilla.la', yol='/tum-bolumler',
                    detay=r'href="(/[a-z0-9\-]+-\d+-sezon-\d+-bolum[^"]*)"',
                    bolum=None),
    'DiziPod': dict(main='https://dizipod.com', yol='/diziler/',
                    detay=r'(https://dizipod\.com/diziler/(?!page/|feed/)[a-z0-9\-]+/)',
                    bolum=r'href="(https://dizipod\.com/[a-z0-9\-]+-\d+-sezon-\d+-bolum/)"'),
    'Sinewix': dict(main='https://ydfvfdizipanel.ru', yol='/',
                    detay=None, bolum=None),  # API tabanli, imzali istek gerekli
    'RecTV': dict(main='https://m.prectv72.lol', yol='/api/attest/nonce',
                  detay=None, bolum=None),  # API tabanli: ozel_zincirler.rectv
    'SezonlukDizi': dict(main='https://sezonlukdizi.cc',
                         yol='/diziler.asp?siralama_tipi=id&s=',
                         detay=r'href="(/diziler/[a-z0-9\-]+\.html)"',
                         bolum=None),
    # --- 2026-12-15: mainPage olcumu ile duzeltilenler -----------------------
    # * 2026-12-21: filmmodu.cafe sayfalari kart/linkleri MUTLAK https://filmmodu2.live/film/<slug>
    # * olarak basiyor (filmmodu.cafe/film/... sitede 0 eslesiyor -> YANLIS NEGATIF).
    # * Eklenti href.contains("/film/") ile ayni karti alir; filmmodu2.live detayinda data-pv var.
    'FilmModu': dict(main='https://filmmodu.cafe',
                     yol='/filmler',
                     detay=r'href="(https://filmmodu2\.live/film/[a-z0-9\-]+)"',
                     bolum=None),
    'JetFilmizle': dict(main='https://jetfilmizle.eu', yol='/saglayici/netflix',
                        detay=r'(https?://[^"\'\s<>]*?/film/[a-z0-9\-]+)',
                        bolum=None),
    # --- 2026-12-15: bu oturumda eklenen ---
    'DiziYou': dict(main='https://www.diziyou.love', yol='/',
                    detay=r'href="(https://www\.diziyou\.love/[a-z0-9\-]+-\d+-sezon-\d+-bolum/)"',
                    bolum=None),
    'SinemaCX': dict(main='https://sinemacc.com', yol='/page/1',
                     detay=r'href="(https://sinemacc\.com/film/[a-z0-9\-]+/)"',
                     bolum=None),
    'FullHDFilmizlesene': dict(main='https://www.fullhdfilmizlesene.now',
                               yol='/filmizle/aksiyon-filmleri/1',
                               detay=r'href="(https://www\.fullhdfilmizlesene\.now/film/[a-z0-9\-]+/)"',
                               bolum=None),
}
