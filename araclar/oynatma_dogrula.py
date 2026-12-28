"""oynatma_dogrula.py — Bir eklentinin GERCEKTEN video oynatip oynatmadigini olcer.

NEDEN VAR (2026-12-14):
    eklenti_dogrula.py yalnizca "kategori karti sayisi" ve "arama sonucu sayisi"
    sayiyordu. DiziMom orada "BASARILI mainpage=13 arama=52" gorunuyordu ama
    cihazda video ACILMIYORDU. Yani test, kullanicinin gordugu arizayi hic
    yakalamiyordu. HTTP 200 / kart sayisi video kaniti DEGILDIR.

NE YAPAR:
    Oynatma zincirinin SONUNA kadar gider ve GERCEK VIDEO BAYTI arar:
      detay -> bolum -> embed/player -> master m3u8|mp4
      -> varyant (#EXTINF) -> ILK SEGMENT (gerekirse AES-128 decrypt)
    Kabul edilen kanit:
      MPEG-TS : ilk bayt 0x47 (188'in kati ise tam paket)
      MP4     : 'ftyp' box
      fMP4    : 'moof' + 'mdat'
      MKV     : EBML imzasi

    Sifreli segment (EXT-X-KEY) varsa anahtar cekilip AES-128-CBC ile cozulur;
    IV etikette varsa ondan, yoksa sifir IV. PKCS7 padding dogru soyulur.
"""

import base64
import re
import time
from urllib.parse import urljoin, urlparse

import requests

requests.packages.urllib3.disable_warnings()

UA = ("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
      "(KHTML, like Gecko) Chrome/157.0.0.0 Safari/537.36")
BASLIKLAR = {
    "User-Agent": UA,
    "Accept": "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
    "Accept-Language": "tr-TR,tr;q=0.9,en;q=0.8",
}


def _s():
    s = requests.Session()
    s.verify = False
    s.headers.update(BASLIKLAR)
    return s


def video_mu(b):
    """(tur, aciklama) dondurur; video degilse (None, neden)."""
    if not b or len(b) < 16:
        return None, "cok kisa (%d B)" % (len(b or b""))
    if b[4:8] == b"ftyp":
        return "MP4", "ftyp"
    if len(b) >= 188 and b[0] == 0x47 and len(b) % 188 == 0:
        return "MPEG-TS", "188x%d paket, 0x47" % (len(b) // 188)
    if b[0] == 0x47:
        return "MPEG-TS", "0x47 sync (kismi)"
    if b[:4] == b"\x1a\x45\xdf\xa3":
        return "MKV", "EBML"
    if b"moof" in b[:8192] and b"mdat" in b[:300000]:
        return "fMP4", "moof+mdat"
    if b"#EXTM3U" in b[:2000]:
        return None, "m3u8 (video degil, manifest)"
    return None, "video degil (ilk8=%s)" % b[:8].hex(" ")


def _aes_coz(veri, anahtar, iv):
    from cryptography.hazmat.primitives.ciphers import Cipher, algorithms, modes
    d = Cipher(algorithms.AES(anahtar), modes.CBC(iv)).decryptor()
    duz = d.update(veri[: len(veri) // 16 * 16]) + d.finalize()
    if duz:
        pad = duz[-1]
        if 0 < pad <= 16 and duz[-pad:] == bytes([pad]) * pad:
            duz = duz[:-pad]
    return duz


def manifestten_segment(s, url, referer, derinlik=0, ek_header=None):
    """m3u8 ise varyant->segment; mp4 ise kendisi. (bayt, kanit, segment_url, hata)"""
    if derinlik > 3:
        return None, None, url, "cok fazla varyant"
    # 2026-12-17: fastplay (SetFilmIzle) manifestleri x-sp header'i ister (tek kullanimlik).
    _fb = _fastplay_sp.get("url")
    _hdr = {"Referer": referer} if referer else {}
    if "hotlinger.com" in url:
        # * 2026-12-21 SelcukFlix: hotlinger master/sonrasi yalniz kendi origin Referer'i
        # * ile 200 (dizin sayfasini referer vermek 404 donduruyor).
        _hdr["Referer"] = "https://" + urlparse(url).netloc + "/"
    if ek_header:
        _hdr.update(ek_header)
    if "fastplay.mom" in url:
        _hdr["Accept"] = "*/*"
        if _fb:
            _hdr["x-sp"] = _xsp_uret(_fb[0], _fb[1])
    if "video.twimg.com" in url:
        # * 2026-12-17 (Ddizi): twitter master/varyant ddizi referer'iyle 403; twitter ile 200
        _hdr["Referer"] = "https://twitter.com/"
    if "superadjacentsoddenly" in url:
        # * 2026-12-23 DiziPal 2168 (formationfeed CDN): varyant/segment Referer + Origin ister.
        _hdr["Referer"] = "https://formationfeed.net/"
        _hdr["Origin"] = "https://formationfeed.net"
    if "imgstood.com" in url:
        # * 2026-12-24 DiziPal imgstood (FirePlayer YVM): Referer imgstood origin'i.
        _hdr["Referer"] = "https://imgstood.com/"
    try:
        r = s.get(url, headers=_hdr, timeout=30, stream=True)
    except Exception as e:
        return None, None, url, "istek: " + type(e).__name__
    if r.status_code >= 400:
        return None, None, url, "HTTP %d" % r.status_code

    buf = b""
    for parca in r.iter_content(65536):
        buf += parca
        if len(buf) >= 600000:
            break
    r.close()

    if b"#EXTM3U" not in buf[:5000]:
        tur, aciklama = video_mu(buf)
        if tur:
            return buf, "%s (%s)" % (tur, aciklama), url, None
        # sifreli olabilir mi? anahtar yok, bilemeyiz
        return None, None, url, "video degil: " + aciklama

    metin = buf.decode("utf-8", "ignore")

    # master -> varyant
    if "#EXT-X-STREAM-INF" in metin:
        satirlar = [l.strip() for l in metin.splitlines() if l.strip() and not l.startswith("#")]
        if not satirlar:
            return None, None, url, "varyant adresi yok"
        # 2026-12-15: videopark workers.dev varyanti da Referer videopark.top ister;
        # recursion'da 'url' (master adresi) referer olarak gidince 403 aliniyordu.
        # 2026-12-16: pichive (SelcukFlix + Dizilla) master/varyant da kendi referer'ini ister.
        if "pichive.online" in url:
            alt_ref = "https://four.pichive.online/"
        elif "hotlinger.com" in url:
            # * 2026-12-21 SelcukFlix: bazi filmlerin iframe'i sn.hotlinger.com (pichive degil).
            # * four.pichive.online referer'i burada 404; kendi origin'i 200.
            alt_ref = "https://" + urlparse(url).netloc + "/"
        elif "fastplay.mom" in url:
            alt_ref = "https://fastplay.mom/"
        elif "video.twimg.com" in url:
            # * 2026-12-17 (Ddizi): twitter video master/varyant ddizi referer'iyle 403, twitter ile 200
            alt_ref = "https://twitter.com/"
        else:
            alt_ref = "https://videopark.top/" if "erikkalinina1994.workers.dev" in url else url
        return manifestten_segment(s, urljoin(url, satirlar[0]), alt_ref, derinlik + 1)

    if "#EXTINF" not in metin:
        return None, None, url, "playlist #EXTINF icermiyor (HLS listesi degil)"

    segler = [l.strip() for l in metin.splitlines() if l.strip() and not l.startswith("#")]
    if not segler:
        return None, None, url, "segment yok"

    seg = urljoin(url, segler[0])
    anahtar_url = None
    km = re.search(r'#EXT-X-KEY:[^\n]*URI="([^"]+)"', metin)
    if km:
        anahtar_url = urljoin(url, km.group(1))

    try:
        # 2026-12-15: videopark workers.dev segmentleri de Referer videopark.top ister.
        if "pichive.online" in url:
            seg_ref = "https://four.pichive.online/"
        elif "hotlinger.com" in url:
            # * 2026-12-21: hotlinger master/varyant/segment hepsi kendi origin Referer'ini ister.
            seg_ref = "https://" + urlparse(url).netloc + "/"
        elif "erikkalinina1994.workers.dev" in url:
            seg_ref = "https://videopark.top/"
        elif "superadjacentsoddenly" in url:
            seg_ref = "https://formationfeed.net/"
        elif "video.twimg.com" in url:
            seg_ref = "https://twitter.com/"
        else:
            seg_ref = url
        rs = s.get(seg, headers={"Referer": seg_ref}, timeout=40, stream=True)
    except Exception as e:
        return None, None, seg, "segment istek: " + type(e).__name__
    if rs.status_code >= 400:
        return None, None, seg, "segment HTTP %d" % rs.status_code
    sb = b""
    for parca in rs.iter_content(65536):
        sb += parca
        if len(sb) >= 500000:
            break
    rs.close()

    if anahtar_url:
        try:
            kb = s.get(anahtar_url, headers={"Referer": url}, timeout=20).content
            ivm = re.search(r"IV=0x([0-9a-fA-F]+)", metin)
            iv = bytes.fromhex(ivm.group(1).rjust(32, "0")) if ivm else b"\x00" * 16
            sb = _aes_coz(sb, kb, iv)
        except Exception as e:
            return None, None, seg, "AES anahtar/cozum hatasi: " + type(e).__name__

    tur, aciklama = video_mu(sb)
    if tur:
        return sb, "%s (%s)%s" % (tur, aciklama, " [AES-128 cozuldu]" if anahtar_url else ""), seg, None
    return None, None, seg, "segment video degil: " + aciklama


def _ip_kilidi_var_mi(norm_metin):
    """Token/master icinde cihazin cikis IP'sine bagli alan var mi?

    2026-12-14 BULGUSU (DiziMom / pilavyerplay):
        token icinde "i":"<CIHAZ IP>" alan var. Token sunucuda uretildigi icin
        IP o anki baglantinin IP'sidir. Ev Wi-Fi'sinde test edersen gecer,
        MOBIL VERIDE (farkli IP) CDN reddeder -> link listesi gelir ama
        oynat'a basinca "hata" verir. Bu yuzden bu makineden alinan "OYNATIYOR"
        sonucu cihaz icin gecerli DEGILDIR.

    NOT: alan cogu zaman token'in base64 payload'i ICINDE olur (JWE),
    bu yuzden once acik metne, sonra cozulmus base64 parcalarina bakilir.
    """
    ip_re = re.compile(r'"i"\s*:\s*"(\d{1,3}(?:\.\d{1,3}){3})"')

    if ip_re.search(norm_metin):
        return ip_re.search(norm_metin).group(1)

    # token benzeri base64 parcalarini cozup icinde "i": "IP" arayalim
    for parca in re.findall(r'[A-Za-z0-9_\-]{40,}={0,2}', norm_metin):
        for kodlama in (base64.urlsafe_b64decode, base64.b64decode):
            try:
                ham = kodlama(parca + "=" * (-len(parca) % 4))
                metin = ham.decode("utf-8", "ignore")
            except Exception:
                continue
            m = ip_re.search(metin)
            if m:
                return m.group(1)
    return None


def _ozel_zincirler(html, taban, s):
    """Bazi siteler player'i JS ile kurar; genel desenler yetmez.
    Olculmus ozel zincirler burada cozulur.

    DiziMom (2026-12-14): <div data-pv="SLUG"> + .../pilavyer.../assets/js/core.js
      -> {sunucu}/assets/js/s.php?s=SLUG
      -> window.__PLAYER__.stream = master m3u8
    Hata -> bos liste.
    """
    out = []

    # --- Pilavyer (DiziMom) ---
    slug = re.search(r'data-pv="([^"]+)"', html)
    sunucu = re.search(r'https://([a-z0-9.\-]*pilavyer[^/"]*)/assets/js/core\.js', html)
    if slug and sunucu:
        kok = "https://" + sunucu.group(1)
        embed = kok + "/assets/js/s.php?s=" + slug.group(1)
        try:
            r = s.get(embed, headers={"Referer": kok + "/"}, timeout=25)
            if r.status_code < 400:
                metin = r.text.replace("\\u0026", "&").replace("\\/", "/")
                st = re.search(r'"stream"\s*:\s*"([^"]+)"', metin)
                if st:
                    out.append(urljoin(embed, st.group(1)))
        except Exception:
            pass

    # --- DiziPod: #episode-player-container[data-post-id] -> ajax -> embed -> packer -> m3u8 ---
    if "episode-player-container" in html:
        pid = re.search(r'id="episode-player-container"[^>]*data-post-id="(\d+)"', html)
        ajax_kok = re.search(r"var ajaxurl\s*=\s*'([^']+)'", html)
        if pid and ajax_kok:
            try:
                rr = s.get(ajax_kok.group(1),
                           params={"action": "get_episode_player", "post_id": pid.group(1)},
                           headers={"Referer": taban, "X-Requested-With": "XMLHttpRequest"},
                           timeout=25)
                ajax_govde = (rr.text.replace("\\\\/", "/").replace("\\/", "/")
                              .replace('\\"', '"'))
                ifr = re.search(r"""<iframe[^>]+src=["']([^"']+)["']""", ajax_govde)
                if ifr:
                    purl = urljoin(taban, ifr.group(1).strip())
                    ph = s.get(purl, headers={"Referer": taban}, timeout=25).text
                    pk = re.search(r"eval\(function\(p,a,c,k,e,[rd]\)\{.*?\}\('(.*?)',"
                                   r"(\d+),(\d+),'(.*?)'\.split\('\|'\)", ph, re.S)
                    if pk:
                        a = int(pk.group(2))
                        kl = pk.group(4).split("|")
                        harf = "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ"
                        sozluk = {}
                        for i, w in enumerate(kl):
                            anahtar, num = "", i
                            if num == 0:
                                anahtar = "0"
                            else:
                                while num > 0:
                                    anahtar = harf[num % a] + anahtar
                                    num //= a
                            sozluk[anahtar] = w if w else anahtar
                        coz = re.sub(r"\b(\w+)\b",
                                     lambda mo: sozluk.get(mo.group(1), mo.group(1)),
                                     pk.group(1))
                        for mu in re.findall(r'(https?://[^\s"\'<>]+?\.m3u8)',
                                             coz.replace("\\\\/", "/").replace("\\/", "/")):
                            out.append(mu)
            except Exception:
                pass

    # --- palv2 /embed/ base64 -> player -> videoSrc ---
    ifr = re.search(r'<iframe[^>]*(?:src|data-src)="(/embed/\?token=[^"]+)"', html)
    if ifr:
        try:
            r = s.get(urljoin(taban, ifr.group(1)), headers={"Referer": taban}, timeout=25)
            if r.status_code < 400:
                for arr in re.findall(r'var\s+_\s*=\s*\[(.*?)\]', r.text, re.S):
                    dec = "".join(
                        base64.b64decode(p + "=" * (-len(p) % 4)).decode("latin1")
                        for p in re.findall(r'"([^"]*)"', arr)
                    )
                    if dec.startswith("http"):
                        try:
                            pr = s.get(dec, headers={"Referer": taban}, timeout=25)
                            if pr.status_code < 400:
                                m = re.search(r'var\s+videoSrc\s*=\s*"([^"]+)"', pr.text)
                                if m:
                                    out.append(urljoin(dec, m.group(1)))
                                else:
                                    out.append(dec)
                        except Exception:
                            pass
        except Exception:
            pass


    # --- DiziBox (2026-12-15): bolum -> iframe /player/king/king.php?v=...
    #     -> dbx.molystream.org/embed/<id>  (CryptoJS.AES.decrypt("<b64>","<parola>"))
    #     -> cozulen html file: .../embed/sheila/<id>  (master m3u8)
    king = re.search(r'<iframe[^>]*src="(https://[^"]*/player/king/king\.php\?v=[^"]+)"', html)
    if king:
        try:
            rk = s.get(king.group(1), headers={"Referer": taban}, timeout=25)
            if rk.status_code < 400:
                moly = re.search(r'src="(https://[a-z0-9.\-]*molystream[^"]*/embed/[^"]+)"', rk.text)
                if moly:
                    moly_url = moly.group(1)
                    r2 = s.get(moly_url, headers={"Referer": "https://www.dizibox.live/"}, timeout=25)
                    if r2.status_code < 400:
                        mm = re.search(r'AES\.decrypt\("([^"]+)"\s*,\s*"([^"]+)"\)', r2.text)
                        if mm:
                            import base64 as _b64, hashlib as _hl
                            from cryptography.hazmat.primitives.ciphers import Cipher as _C, algorithms as _A, modes as _M
                            try:
                                ham = _b64.b64decode(mm.group(1))
                                if ham[:8] == b"Salted__":
                                    salt, govde = ham[8:16], ham[16:]
                                    parola = mm.group(2)
                                    md5 = _hl.md5
                                    malzeme, onceki = b"", b""
                                    while len(malzeme) < 48:
                                        onceki = md5(onceki + parola.encode() + salt).digest()
                                        malzeme += onceki
                                    dc = _C(_A.AES(malzeme[:32]), _M.CBC(malzeme[32:48])).decryptor()
                                    duz = dc.update(govde) + dc.finalize()
                                    duz = duz[:-duz[-1]]
                                    duz_t = duz.decode("utf-8", "ignore")
                                    sh = re.search(r"""file\s*:\s*['"]([^'"]+)['"]""", duz_t)
                                    if sh and sh.group(1) not in out:
                                        out.append(sh.group(1))
                            except Exception:
                                pass
        except Exception:
            pass

    # --- SinemaCX (2026-12-15): iframe#video_playeriframe[data-vsrc=<BASE64>]
    #     -> player.filmizle.in/video/<id> -> POST /player/index.php?data=<id>&do=getVideo
    #     -> JSON securedLink (master m3u8)
    for vsrc in re.findall(r'data-vsrc="([^"]+)"', html):
        try:
            import base64 as _b64
            import json as _json
            coz = _b64.b64decode(vsrc).decode("utf-8", "ignore")
            if "player.filmizle.in" in coz:
                pid = coz.rstrip("/").split("/")[-1].split("?")[0]
                rr = s.post(
                    f"https://player.filmizle.in/player/index.php?data={pid}&do=getVideo",
                    headers={"X-Requested-With": "XMLHttpRequest", "Referer": taban},
                    data={"hash": pid, "r": taban}, timeout=25)
                if rr.status_code < 400:
                    try:
                        j = _json.loads(rr.text)
                        if j.get("securedLink"):
                            out.append(j["securedLink"])
                    except Exception:
                        pass
        except Exception:
            pass

    # --- FullHDFilmizlesene (2026-12-15): detay sayfasinda scx JSON
    #     {"atom":{"sx":{"t":["<ROT13+B64>"]}}} -> rapidvid.org/x/V<id>
    #     -> rapidvid sayfasinda window._p8 -> atob(reverse) -> charcode fark -> atob -> JSON cm (master)
    scx = re.search(r"scx\s*=\s*(.*?);", html)
    if scx:
        try:
            import json as _j, base64 as _b64, codecs as _cd
            scx_j = _j.loads(scx.group(1))
            for k, v in scx_j.items():
                t_alan = v.get("sx", {}).get("t")
                for deger in (t_alan if isinstance(t_alan, list) else [t_alan]):
                    if not isinstance(deger, str):
                        continue
                    rot = _cd.decode(deger, "rot_13")
                    harr = _b64.b64decode(rot).decode("utf-8", "ignore")
                    if harr.startswith("https://rapidvid.org"):
                        rp = s.get(harr, headers={"Referer": taban}, timeout=25)
                        if rp.status_code < 400:
                            p8 = re.search(r"_p8\s*=\s*'([^']+)'", rp.text)
                            if p8:
                                p8s = p8.group(1)
                                a = _b64.b64decode(p8s[::-1] + "=" * (-len(p8s) % 4)).decode("latin1")
                                b = "".join(chr(ord(c) - (ord("K9L"[i % 3]) % 5 + 1)) for i, c in enumerate(a))
                                y = _b64.b64decode(b + "=" * (-len(b) % 4)).decode("utf-8", "ignore")
                                mr = re.search(r'"cm"\s*:\s*"([^"]+)"', y)
                                if mr and mr.group(1) not in out:
                                    out.append(mr.group(1))
        except Exception:
            pass

    # --- DiziPal (2026-12-23, dizipal2168.com eski tasarim): bolum sayfasinda
    #     #videoContainer[data-cfg] -> POST /ajax-player-config {cfg} (PHPSESSID + _ct cerezi
    #     -> {"success":true,"config":{"v":"https://formationfeed.net/i?v=..."}}
    #     -> embed sources.file master -> varyant (_,..._n/index-v1-a1.m3u8) -> segment MPEG-TS.
    #     Sonraki istekler Googlebot UA + formationfeed Referer/Origin ister.
    if "data-cfg" in html:
        try:
            import json as _jd
            _cfg = re.search(r'id="videoContainer"[^>]*data-cfg="([^"]+)"', html) \
                or re.search(r'data-cfg="([^"]+)"[^>]*id="videoContainer"', html)
            _kok = re.match(r"^(https?://[^/]+)", taban)
            if not _cfg and _kok and "dizipal" in taban:
                # * 2026-12-28 (dizipal2170.com): #videoContainer artik data-cfg degil
                # * data-k="pk_..." tasiyor. pcfg-init.js: POST /_pi k=<data-k> ->
                # * {"success":true,"s":<32 hex>} ve bu s ajax-player-config'e cfg olur.
                _k = re.search(r'id="videoContainer"[^>]*data-k="(pk_[^"]+)"', html, re.S)
                if _k:
                    _rpi = s.post(_kok.group(1) + "/_pi", data={"k": _k.group(1)},
                                  headers={"X-Requested-With": "XMLHttpRequest",
                                           "Accept": "application/json, text/javascript, */*; q=0.01",
                                           "Origin": _kok.group(1), "Referer": taban}, timeout=25)
                    try:
                        _pij = _rpi.json()
                        if _pij.get("success") and _pij.get("s"):
                            _cfg = type("_C", (), {"group": lambda self, n=1: _pij["s"]})()
                    except Exception:
                        pass
            if _cfg and _kok and "dizipal" in taban:
                _kok = _kok.group(1)
                _cj = "; ".join("%s=%s" % (c.name, c.value) for c in s.cookies)
                _rj = s.post(_kok + "/ajax-player-config", data={"cfg": _cfg.group(1)},
                             headers={"X-Requested-With": "XMLHttpRequest",
                                      "Referer": taban,
                                      "Accept": "application/json, text/javascript, */*; q=0.01",
                                      "Cookie": _cj}, timeout=25)
                _v = None
                try:
                    _cfgjson = _rj.json()
                    _v = (_cfgjson.get("config") or {}).get("v")
                except Exception:
                    pass
                if _v and "imgstood.com/video/" in _v:
                    # * 2026-12-24: bazi bolumlerde config.v = imgstood.com/video/<id> (FirePlayer YVM).
                    # * embed GET 404; gercek link POST /player/index.php?data=<id>&do=getVideo
                    # * (hash=<id>, r=<referer>) -> JSON securedLink = .../cdn/hls/<hash>/master.m3u8?<token>.
                    _vid = _v.split("/video/")[1].split("?")[0].split("/")[0]
                    try:
                        _rj2 = s.post("https://imgstood.com/player/index.php?data=%s&do=getVideo" % _vid,
                                      data={"hash": _vid, "r": taban},
                                      headers={"Referer": _v, "X-Requested-With": "XMLHttpRequest",
                                               "Accept": "*/*", "User-Agent": UA}, timeout=25)
                        _j2 = _rj2.json()
                        _sl = (_j2.get("securedLink") or "").replace("\\/", "/")
                        if _sl and _sl not in out:
                            out.append(_sl)
                    except Exception:
                        pass
                elif _v:
                    _re = s.get(_v, headers={"Referer": taban, "User-Agent": UA}, timeout=25)
                    _m = re.search(r'''sources\s*:\s*\[\s*\{\s*file\s*:\s*["']([^"']+\.m3u8.*?)["']''', _re.text) \
                        or re.search(r'''file\s*:\s*["']([^"']+\.m3u8.*?)["']''', _re.text)
                    if _m:
                        _ex = _m.group(1)
                        if "master.m3u8" in _ex:
                            _k = _ex.split("/master.m3u8")[0]
                            _yol, _, _dosya = _k.rpartition("/")
                            _ex = _yol + "/" + _dosya.split("_,")[0] + "_n/index-v1-a1.m3u8"
                        if _ex not in out:
                            out.append(_ex)
        except Exception:
            pass

    # --- JetFilmizle (2026-12-15): detay -> input[name=film_id] -> POST /jetplayer
    #     -> iframe videopark.top/vip/?id=.. -> WORKER_URL/api/stream -> JSON hlsSource.file
    if "film_id" in html:
        try:
            import json as _j
            fid = re.search(r'name="film_id"\s+value="(\d+)"', html)
            if fid:
                for tip in ("dublaj", "altyazili"):
                    rj = s.post(taban.rsplit("/film/", 1)[0] + "/jetplayer",
                                data={"film_id": fid.group(1), "source_index": "0", "player_type": tip},
                                # * 2026-12-22: /jetplayer Origin/Accept/UA eksik POST'ta
                                # * 403 "Erisim engellendi." -> 0 aday (eklenti degil, prover kusuru).
                                headers={"X-Requested-With": "XMLHttpRequest",
                                         "Content-Type": "application/x-www-form-urlencoded",
                                         "Referer": taban,
                                         "Origin": "https://jetfilmizle.uk",
                                         "Accept": "text/html, */*; q=0.01",
                                         "User-Agent": "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
                                                       "AppleWebKit/537.36 (KHTML, like Gecko) "
                                                       "Chrome/120.0.0.0 Safari/537.36"}, timeout=25)
                    if rj.status_code < 400:
                        vp = re.search(r"src='([^']*videopark\.top[^']+)'", rj.text)
                        if vp:
                            ru = s.get(vp.group(1), headers={"Referer": taban}, timeout=25)
                            if ru.status_code < 400:
                                wu = re.search(r"WORKER_URL\s*=\s*['\"]([^'\"]+)['\"]", ru.text)
                                pid = re.search(r"PUB_ID\s*=\s*['\"]([^'\"]+)['\"]", ru.text)
                                pub2 = re.search(r"PUBLISHER_ID\s*=\s*['\"]([^'\"]+)['\"]", ru.text)
                                vid = re.search(r"VIDEO_ID\s*=\s*['\"](\d+)['\"]", ru.text)
                                if wu and pid and vid:
                                    api = wu.group(1) + "/api/stream?pubId=" + pid.group(1) + "&title=" + vid.group(1)
                                    if pub2:
                                        api += "&publisherId=" + pub2.group(1)
                                    rw = s.get(api, headers={"Referer": "https://videopark.top/",
                                                             "Origin": "https://videopark.top"}, timeout=25)
                                    if rw.status_code < 400:
                                        try:
                                            j = _j.loads(rw.text)
                                            hs = j.get("hlsSource", {}).get("file")
                                            if hs and hs not in out:
                                                out.append(hs)
                                        except Exception:
                                            pass
                            break
        except Exception:
            pass

    # --- 2026-12-16: pichive zinciri (SelcukFlix + Dizilla) ---------------
    #   Sayfa Next.js flight -> (a) SelcukFlix: enc ciphertext/iv/salt + k
    #     PBKDF2-SHA512 999 -> AES-CBC-256 -> //four.pichive.online/iframe.php?v=
    #   (b) Dizilla: flight icinde "src":"https://four.pichive.online/iframe.php?v="
    #   iframe -> sources[0].master (nm.php?v=) + gate{n} + NP_GATE sabiti
    #     sabit = window.NP_GATE ... String.fromCharCode([..]) ; p=base36;
    #     sha256(p+"|"+sabit+"|"+n) ilk 32-bit & 4095 == 0 -> master+"&p="+p
    def _pichive_master_from_iframe(t_ife, s_):
        import hashlib as _h, re as _re
        mbase = _re.search(r'"master"\s*:\s*"([^"]+)"', t_ife)
        if not mbase:
            return None
        master = mbase.group(1)
        g = _re.search(r'"gate"\s*:\s*\{\s*"n"\s*:\s*"([^"]+)"', t_ife)
        if not g:
            return master
        n = g.group(1)
        # 2026-12-17: NP_GATE kurali degisken adlari dahil site tarafindan degistiriliyor.
        #   function(A,B){var S=String.fromCharCode(..); ... if((B(PARCA+'+'+PARCA+'.'+P)[7]&4095)===0)return P}
        # A=n, S=sabit, P=p; parcalar '+' ile ayrilir, tirnakli ayraclar sabittir.
        fn = _re.search(r'NP_GATE\s*=\s*function\((\w+),(\w+)\)\s*\{(.*?)\}\s*;', t_ife, _re.S)
        if not fn:
            return master
        nParam = fn.group(1)
        kod = fn.group(3)
        sabm = _re.search(r'fromCharCode\(([\d,\s]+)\)', kod)
        if not sabm:
            return master
        sabit = "".join(chr(int(x.strip())) for x in sabm.group(1).split(","))
        sabitVar_m = _re.search(r'(?:^|[;{])var\s+(\w+)\s*=\s*String\.fromCharCode', kod)
        sabitVar = sabitVar_m.group(1) if sabitVar_m else ""
        # * 2026-12-18: esik iki bicimde: [K]&4095 (eski) veya [K]>>>20 (yeni, ayni ust 12 bit sifir)
        tam = _re.search(r'\((\w+\([^()]*\))\[(\d+)\]\s*(?:&\s*4095|>>>\s*20)', kod)
        if not tam:
            return master
        cagri = tam.group(1)
        kelime = int(tam.group(2))
        ustBit = ">>>" in kod
        ifade = cagri[cagri.index("(") + 1:cagri.rindex(")")]
        taban = 36 if "toString(36)" in kod else 10
        dg = _re.search(r'for\(var\s+(\w+)\s*=\s*0;.*?\{var\s+(\w+)\s*=\s*\1\.toString', kod)
        pdeg = dg.group(2) if dg else "p"
        parcalar = [x.strip() for x in ifade.split("+")]
        def _b36(x):
            d = "0123456789abcdefghijklmnopqrstuvwxyz"
            o = ""
            while x:
                o = d[x % 36] + o; x //= 36
            return o or "0"
        pz = 0
        while pz < 100_000_000:
            ps = _b36(pz) if taban == 36 else str(pz)
            sb = ""
            for parca in parcalar:
                if parca == nParam:
                    sb += n
                elif parca == pdeg:
                    sb += ps
                elif sabitVar and parca == sabitVar:
                    sb += sabit
                elif parca.strip('"\'') in (":", "|", "."):
                    sb += parca.strip('"\'')
                else:
                    sb += sabit
            h = _h.sha256(sb.encode()).digest()
            off = kelime * 4
            if off + 4 <= len(h):
                w = int.from_bytes(h[off:off + 4], "big")
                if ((w >> 20) == 0 if ustBit else (w & 4095) == 0):
                    return master + "&p=" + ps
            pz += 1
        return master

    # (b) Dizilla: flight/ham HTML icinde pichive iframe src
    _pich = re.findall(r'(https?://[a-z0-9.\-]*pichive\.online/iframe\.php\?v=[a-f0-9]+)', html)
    for _u in list(dict.fromkeys(_pich))[:1]:
        try:
            _r = s.get(_u, headers={"Referer": "https://dizilla.la/"}, timeout=25)
            if _r.status_code < 400:
                _m = _pichive_master_from_iframe(_r.text, s)
                if _m and _m not in out:
                    out.append(_m)
        except Exception:
            pass

    # (a) SelcukFlix: PBKDF2-SHA512 999 -> AES-CBC-256 -> iframe
    #     NOT: sayfadaki veri self.__next_f flight chunk'larinda KACISLI gelir
    #     (\"ciphertext\"), once birlestirip unescape etmek gerekir.
    try:
        import base64 as _b, hashlib as _h2, json as _jn
        _fl = ""
        for _p in re.findall(r'self\.__next_f\.push\(\[1,"((?:[^"\\]|\\.)*)"\]\)', html):
            try:
                _fl += _jn.loads('"' + _p + '"')
            except Exception:
                _fl += _p
        _kaynak = _fl if '"ciphertext"' in _fl else html
        _ct = re.search(r'"ciphertext"\s*:\s*"([^"]+)"', _kaynak)
        _iv = re.search(r'"iv"\s*:\s*"([^"]+)"', _kaynak)
        _sl = re.search(r'"salt"\s*:\s*"([^"]+)"', _kaynak)
        # * "k" alani birden fazla yerde geciyor (orn. "k":"film/mouse/izle").
        # * Dogru anahtar enc blogundan HEMEN SONRA gelir (player.enc ... "k":"<32>").
        _enc_i = _kaynak.find('"enc"')
        _k = re.search(r'"k"\s*:\s*"([^"]{16,64})"', _kaynak[_enc_i:] if _enc_i >= 0 else _kaynak)
        if _ct and _iv and _sl and _k:
            from cryptography.hazmat.primitives.ciphers import Cipher as _Cc, algorithms as _Aa, modes as _Mm
            _dk = _h2.pbkdf2_hmac("sha512", _k.group(1).encode(), bytes.fromhex(_sl.group(1)), 999, 32)
            _dc = _Cc(_Aa.AES(_dk), _Mm.CBC(bytes.fromhex(_iv.group(1)))).decryptor()
            _pt = _dc.update(_b.b64decode(_ct.group(1))) + _dc.finalize()
            _pt = _pt[:-_pt[-1]].decode("utf-8", "ignore").strip()
            if _pt.startswith("//"):
                _pt = "https:" + _pt
            if "pichive" in _pt or "hotlinger" in _pt:
                # * 2026-12-21: enc bazen sn.hotlinger.com iframe'i veriyor (ayni NP_GATE).
                _r = s.get(_pt, headers={"Referer": "https://selcukflix.app/"}, timeout=25)
                if _r.status_code < 400:
                    _m = _pichive_master_from_iframe(_r.text, s)
                    if _m and _m not in out:
                        out.append(_m)
    except Exception:
        pass

    # --- 2026-12-18: DiziPalOriginal (dizipal1606.com) dplayer82.site ---
    #   Next.js RSC: "enc":{ciphertext,iv,salt} + "k" -> PBKDF2-HMAC-SHA512(k,salt,999) AES-CBC
    #   -> //sn.dplayer82.site/iframe.php?v=... -> NP_CONFIG.sources[0].master (nm.php?v=)
    #   + gate{n} + NP_GATE: p = pow; master/nl.php + "&p="+p (p yoksa 404!)
    #   Not: DiziPalOriginal.kt gibi p'yi QUERY'ye ekler (&p=), header'a degil.
    try:
        import base64 as _b3, hashlib as _h3, json as _j3
        _kay = html
        if '"ciphertext"' not in _kay:
            # RSC kacisli: \"ciphertext\" -> "
            _kay = html.replace('\\"', '"')
        _ct3 = re.search(r'"ciphertext"\s*:\s*"([^"]+)"', _kay)
        _iv3 = re.search(r'"iv"\s*:\s*"([0-9a-fA-F]{32})"', _kay)
        _sl3 = re.search(r'"salt"\s*:\s*"([0-9a-fA-F]{64,})"', _kay)
        _k3 = re.search(r'"k"\s*:\s*"([A-Za-z0-9+/=]{40,})"', _kay)
        if _ct3 and _iv3 and _sl3 and _k3 and "dizipal" in (taban or ""):
            from cryptography.hazmat.primitives.ciphers import Cipher as _C3, algorithms as _A3, modes as _M3
            _kk = _h3.pbkdf2_hmac("sha512", _k3.group(1).encode(), bytes.fromhex(_sl3.group(1)), 999, 32)
            _dc3 = _C3(_A3.AES(_kk), _M3.CBC(bytes.fromhex(_iv3.group(1)))).decryptor()
            _pt3 = _dc3.update(_b3.b64decode(_ct3.group(1))) + _dc3.finalize()
            _pt3 = _pt3[:-_pt3[-1]].decode("utf-8", "ignore").strip()
            if _pt3.startswith("//"):
                _pt3 = "https:" + _pt3
            if "dplayer82" in _pt3:
                _ifr = s.get(_pt3, headers={"Referer": taban}, timeout=25)
                if _ifr.status_code < 400:
                    _dh = _ifr.text
                    _hj = _dh.find("NP_CONFIG")
                    if _hj >= 0:
                        _obj, _ = _j3.JSONDecoder().raw_decode(_dh[_dh.find("{", _hj):])
                        _mst3 = _obj["sources"][0]["master"]
                        _p3 = _pichive_master_from_iframe(_dh, s)
                        if _p3 and _p3 not in out:
                            out.append(_p3)
                        # dogrudan master'i denemek icin (p ekli) _p3 master&p=.. doner
    except Exception:
        pass

    # --- 2026-12-17: SetFilmIzle -> admin-ajax get_video_url -> setplay.skin ---
    #   setplay HTML: SPG.cerceve("b2","<b64>","<b64>") XOR -> fastplay URL
    #   fastplay HTML: SPG_A{sp,spT} + STF_KOPRU.src -> master.txt
    #   master/varyant TEK KULLANIMLIK x-sp ister: (spT+sn).<rand36>.<fnv1a(sp|n|r)>
    try:
        import base64 as _b64, hashlib as _hs
        _nonce = re.search(r'nonces:\s*\{\s*video:\s*"([^"]+)"', html)
        _pid = re.search(r'id="stfPlayer"[^>]*data-post-id="(\d+)"', html) or re.search(r'data-post-id="(\d+)"', html)
        if _nonce and _pid and "setfilmizle" in (taban or ""):
            _r = s.post(taban.split("/film/")[0] + "/wp-admin/admin-ajax.php",
                        data={"action": "get_video_url", "nonce": _nonce.group(1),
                              "post_id": _pid.group(1), "player_name": "SetPlay", "part_key": ""},
                        headers={"Referer": taban, "X-Requested-With": "XMLHttpRequest"}, timeout=25)
            _setplay = (_r.json().get("data", {}).get("stream", {}) or {}).get("url")
            if _setplay:
                _r2 = s.get(_setplay, headers={"Referer": taban}, timeout=25)
                _mx = re.search(r'SPG\.cerceve\("b2"\s*,\s*"((?:[^"\\]|\\.)*)"\s*,\s*"((?:[^"\\]|\\.)*)"\)', _r2.text)
                if _mx:
                    _a = _b64.b64decode(_mx.group(1).replace("\\/", "/"))
                    _b = _b64.b64decode(_mx.group(2).replace("\\/", "/"))
                    _fast = "".join(chr(_a[i] ^ _b[i % len(_b)]) for i in range(len(_a))).split("|")[0]
                    _r3 = s.get(_fast, headers={"Referer": "https://setplay.skin/"}, timeout=25)
                    _sp = re.search(r'"sp"\s*:\s*"([^"]*)"', _r3.text)
                    _spT = re.search(r'"spT"\s*:\s*(\d+)', _r3.text)
                    _ms = re.search(r'STF_KOPRU\s*=\s*\{\s*src:\s*"([^"]+)"', _r3.text)
                    if _sp and _spT and _ms:
                        _spc, _spTc = _sp.group(1), int(_spT.group(1))
                        _fastplay_sp["url"] = (_spc, _spTc)
                        _mstr = _ms.group(1)
                        _mstr = _mstr if _mstr.startswith("http") else "https://fastplay.mom" + _mstr
                        _r4 = s.get(_mstr, headers={"Referer": "https://fastplay.mom/",
                                                    "Accept": "*/*",
                                                    "x-sp": _xsp_uret(_spc, _spTc)}, timeout=25)
                        if _r4.status_code == 200 and "#EXTM3U" in _r4.text:
                            _sat = [l.strip() for l in _r4.text.splitlines() if l.strip() and not l.startswith("#")]
                            if _sat:
                                out.append(_sat[0])
    except Exception:
        pass

    # --- 2026-12-17: Ddizi /diziler/<id>/<slug> -> ilk /izle/...htm -> /player/oynat/<hash> -> jwplayer file ---
    try:
        if "ddizi" in (taban or "") and "/izle/" not in (taban or ""):
            _il = re.search(r'href="(https?://www\.ddizi\.tel/izle/[^"]+)"', html)
            if _il:
                _iz = _il.group(1)
                _ih = s.get(_iz, headers={"Referer": taban}, timeout=25).text
                _pifr = re.search(r'<iframe[^>]*src="(/player/oynat/[^"]+)"', _ih)
                if _pifr:
                    _pu = urljoin(_iz, _pifr.group(1))
                    _pr = s.get(_pu, headers={"Referer": _iz}, timeout=25)
                    _pm = re.search(r'file\s*:\s*"([^"]+)"', _pr.text)
                    if _pm:
                        out.append(_pm.group(1).replace("\\/", "/"))
        elif "/izle/" in (taban or "") and "ddizi" in (taban or ""):
            pifr = re.search(r'<iframe[^>]*src="(/player/oynat/[^"]+)"', html)
            if pifr:
                pu = urljoin(taban, pifr.group(1))
                _pr = s.get(pu, headers={"Referer": taban}, timeout=25)
                _pm = re.search(r'file\s*:\s*"([^"]+)"', _pr.text)
                if _pm:
                    out.append(_pm.group(1).replace("\\/", "/"))
    except Exception:
        pass
    return out


_fastplay_sp = {}


def _xsp_uret(sp, spT):
    # * 2026-12-17: n = spT + (sayfa acilisindan beri gecen saniye) == SIMDIKI unix sn.
    #   spT sabit kullanilinca sayfa acilisindan birkac sn sonra master 404 oluyor.
    import random as _rnd, time as _tm
    n = int(_tm.time())
    x = int(2176782336 * _rnd.random())
    d = "0123456789abcdefghijklmnopqrstuvwxyz"; o = ""
    while x:
        o = d[x % 36] + o; x //= 36
    r = o or "0"
    h = 2166136261
    for ch in ("%s|%d|%s" % (sp, n, r)):
        h = ((h ^ ord(ch)) * 16777619) & 0xFFFFFFFF
    return "%d.%s.%x" % (n, r, h)


def _adaylar(html, taban, s=None):
    """Sayfadan embed/player/m3u8/mp4 adaylarini cikar."""
    desenler = [
        r'<iframe[^>]+(?:src|data-src)="([^"]+)"',
        r'data-iframe-url="([^"]+)"',
        r'(https?://[^\s"\'<>]+\.m3u8[^\s"\'<>]*)',
        r'(https?://[^\s"\'<>]+\.mp4[^\s"\'<>]*)',
        r'videoSrc\s*=\s*"([^"]+)"',
        r'"stream"\s*:\s*"([^"]+)"',
        r'sources\s*:\s*\[\s*\{\s*file\s*:\s*["\']([^"\']+)',
    ]
    out = []
    for d in desenler:
        for m in re.findall(d, html):
            if isinstance(m, tuple):
                m = m[0]
            m = m.replace("\\u0026", "&").replace("\\/", "/").strip()
            if not m or m.startswith("javascript"):
                continue
            if m.startswith("//"):
                m = "https:" + m
            out.append(urljoin(taban, m))
    # base64 parcali JS (palv2 /embed/) -> duz URL cikar
    for arr in re.findall(r'var\s+_\s*=\s*\[(.*?)\]', html, re.S):
        try:
            dec = "".join(
                base64.b64decode(p + "=" * (-len(p) % 4)).decode("latin1")
                for p in re.findall(r'"([^"]*)"', arr)
            )
            if dec.startswith("http"):
                out.append(dec)
        except Exception:
            pass
    tek = []
    for u in out:
        if u not in tek:
            tek.append(u)
    if s is not None:
        for u in _ozel_zincirler(html, taban, s):
            if u not in tek:
                tek.append(u)
        # --- DiziYou (2026-12-15): iframe /player/<id>.html sayfasi duz HTML;
        #     icinde videojs kaynagi olarak storage.diziyou.love/episodes/<id>/play.m3u8 var.
        #     Oynatma sayfasi HTML'inde iframe var -> burada icini acip m3u8'i al.
        for u in list(tek):
            # * 2026-12-25: iframe src artik "player/<id>.html?next=..." sorgu parametresi
            # * tasiyor; eski endswith(".html") bu yuzden hic eslesmiyordu ->
            # * DiziYou "video bayti yok (1 aday)" YANLIS NEGATIF. ".html" icermesi yeter.
            if "/player/" in u and ".html" in u:
                try:
                    rp = s.get(u, headers={"Referer": taban}, timeout=25)
                    if rp.status_code < 400:
                        for mu in re.findall(r'(https?://[^\s"\'<>]+\.m3u8[^\s"\'<>]*)', rp.text):
                            if mu not in tek:
                                tek.append(mu)
                except Exception:
                    pass
        # API tabanli eklentiler (2026-12-15): sayfada player yok, JSON API var
        try:
            from ozel_zincirler import rectv
            if "prectv" in taban:
                for u in rectv(s):
                    if u not in tek:
                        tek.append(u)
        except Exception:
            pass
    return tek[:14]


def _tarayici_html(url, beklenen_ms=45000):
    """Cloudflare JS challenge icin gercek Chrome ile sayfa HTML'i alir (sadece 403/challenge gorulurse).
    Playwright yoksa None doner (eski davranis korunur)."""
    try:
        from playwright.sync_api import sync_playwright
    except Exception:
        return None
    import os
    chrome = os.environ.get("CHROME_EXE") or r"C:\Program Files\Google\Chrome\Application\chrome.exe"
    profil = os.environ.get("PW_PROFILE") or os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))),
                                                            ".adb-tmp", "pw-profile")
    import tempfile
    os.environ.setdefault("TMP", os.path.join(os.path.dirname(profil), "tmp"))
    os.environ.setdefault("TEMP", os.environ["TMP"])
    try:
        with sync_playwright() as p:
            kw = dict(executable_path=chrome, headless=False, viewport={"width": 1366, "height": 900}, locale="tr-TR")
            if os.path.isdir(profil):
                ctx = p.chromium.launch_persistent_context(profil, **kw)
            else:
                ctx = p.chromium.launch(**kw)
            try:
                page = ctx.pages[0] if ctx.pages else ctx.new_page()
                page.goto(url, wait_until="domcontentloaded", timeout=beklenen_ms)
                for _ in range(18):
                    page.wait_for_timeout(2500)
                    t = (page.title() or "").lower()
                    if "just a moment" not in t and "bir dakika" not in t:
                        break
                return page.content()
            finally:
                ctx.close()
    except Exception:
        return None


def oynat_olc(eklenti, main_url, detay_yolu=None, detay_deseni=None, bolum_deseni=None):
    """Uctan uca oynatma olcumu. Sonuc sozlugu dondurur."""
    s = _s()
    kok = main_url.rstrip("/")
    bas = time.time()
    sonuc = {"eklenti": eklenti, "durum": "BASARISIZ", "kanit": None, "detay": None}

    # 1) detay linki bul
    aday_yollar = [detay_yolu] if detay_yolu else ["/"]
    detay = None
    for yol in aday_yollar:
        if not yol:
            continue
        if not detay_deseni:
            # API tabanli eklenti: kategori adimi yok, sayfa taban URL'si olur
            detay = kok + yol
            sonuc["api"] = True
            break
        u = yol if yol.startswith("http") else kok + yol
        try:
            r = s.get(u, timeout=25)
        except Exception as e:
            sonuc["hata"] = "kategori: " + type(e).__name__
            continue
        if r.status_code >= 400:
            sonuc["hata"] = "kategori HTTP %d" % r.status_code
            continue
        if detay_deseni:
            m = re.findall(detay_deseni, r.text)
            if m:
                ilk = m[0] if not isinstance(m[0], tuple) else m[0][0]
                detay = urljoin(u, ilk)
                break
    if not detay:
        sonuc["hata"] = sonuc.get("hata") or "detay linki bulunamadi"
        sonuc["sure"] = round(time.time() - bas, 1)
        return sonuc

    sonuc["detay"] = detay

    # 2) detay -> bolum (varsa)
    try:
        _dr = s.get(detay, headers={"Referer": kok + "/"}, timeout=25)
        dh = _dr.text
        # * 2026-12-18: Cloudflare JS challenge (dizipal1606.com vb.) sadece gercek tarayicide
        # *   cozuluyor; urllib 403 "Just a moment" alir. Bu durumda sayfayi Chrome'dan al.
        # *   (Tarayici sadece challenge gorulurse acilir; normal sayfalarda ek maliyet yok.)
        if _dr.status_code >= 400 or ("Just a moment" in dh[:6000] and "cloudflare" in dh.lower()):
            _b = _tarayici_html(detay)
            if _b:
                dh = _b
                sonuc["tarayici"] = True
    except Exception as e:
        sonuc["hata"] = "detay acilmadi: " + type(e).__name__
        sonuc["sure"] = round(time.time() - bas, 1)
        return sonuc

    # * 2026-12-23: DiziPal (dizipal2168.com) bolum sayfasi tarayici disi istege 3 KB'lik
    # * "Erisim dogrulanıyor" sayfasi doner; gercek sayfa (data-cfg) Googlebot UA veya
    # * Chrome+Sec-Fetch-Dest ile gelir. Prover varsayilan Chrome'u 3 KB aliyordu -> 0 aday.
    if "dizipal" in (detay or "") and ("Erişim doğrulanıyor" in dh or "data-cfg" not in dh):
        # * 2026-12-23: Bu sayfa OTURUMA bagli: Chrome'un dogrulama oturumunda gelen PHPSESSID
        # * ile sonradan Googlebot istegi atinca ajax {"success":false} donuyor. Bu yuzden
        # * TEMIZ bir oturumla (Googlebot UA / Chrome+Sec-Fetch) basilanir.
        for _hd in ({"User-Agent": "Mozilla/5.0 (compatible; Googlebot/2.1; +http://www.google.com/bot.html)"},
                    {"User-Agent": "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/122.0.0.0 Safari/537.36",
                     "Sec-Fetch-Dest": "document", "Sec-Fetch-Mode": "navigate"}):
            try:
                _st = _s()
                _st.headers.update(_hd)
                _al = _st.get(detay, timeout=25)
                if "data-cfg" in _al.text:
                    dh = _al.text
                    s = _st
                    break
            except Exception:
                pass

    hedef_html, hedef_url = dh, detay
    if bolum_deseni:
        be = re.findall(bolum_deseni, dh)
        if be:
            b0 = be[0] if not isinstance(be[0], tuple) else be[0][0]
            bu = urljoin(detay, b0)
            try:
                _br = s.get(bu, headers={"Referer": detay}, timeout=25)
                bh = _br.text
                hedef_html, hedef_url = bh, bu
                sonuc["bolum"] = bu
                if _br.status_code >= 400 or ("Just a moment" in bh[:6000] and "cloudflare" in bh.lower()):
                    _b = _tarayici_html(bu)
                    if _b:
                        hedef_html, sonuc["tarayici"] = _b, True
            except Exception:
                pass

    # 3) manifest -> segment
    adaylar = _adaylar(hedef_html, hedef_url, s)
    sonuc["aday_sayisi"] = len(adaylar)
    for a in adaylar:
        # 2026-12-15: videopark workers.dev manifest/segment Referer+Origin videopark.top
        # ister; jetfilmizle sayfasini referer vermek 403 donduruyor.
        if "pichive.online" in a:
            ref = "https://four.pichive.online/"
        elif "dplayer82.site" in a:
            # * 2026-12-18: dplayer82 nm.php/nl.php + p: Referer MUTLAKA iframe.php URL'i olmali
            # * (taban sayfa referer'i -> 404; iframe referer'i -> 200).
            ref = "https://sn.dplayer82.site/"
        elif "erikkalinina1994.workers.dev" in a:
            ref = "https://videopark.top/"
        elif "imgstood.com/cdn/" in a:
            # * 2026-12-24 DiziPal imgstood (FirePlayer YVM): master/varyant/segment Referer'i.
            ref = "https://imgstood.com/"
        else:
            ref = hedef_url
        bayt, kanit, seg, hata = manifestten_segment(s, a, ref)
        if bayt and kanit:
            sonuc.update({"durum": "OYNATIYOR", "kanit": kanit, "segment": seg,
                          "bayt": len(bayt)})
            # IP kilidi uyarisi: bu makineden gecer, cihazdan gecmeyebilir
            try:
                ham = s.get(a, headers={"Referer": hedef_url}, timeout=20).text
                ham = ham.replace("\\u0026", "&").replace("\\/", "/")
                kilit_ip = _ip_kilidi_var_mi(ham)
                if kilit_ip:
                    sonuc["ip_kilidi"] = kilit_ip
                    sonuc["uyari"] = ("token IP'ye bagli (%s): bu makineden calisiyor, "
                                      "FARKLI IP (mobil veri) olan cihazda ACILMAZ" % kilit_ip)
            except Exception:
                pass
            sonuc["sure"] = round(time.time() - bas, 1)
            return sonuc
    sonuc["hata"] = "video bayti yok (%d aday denendi)" % len(adaylar)
    sonuc["sure"] = round(time.time() - bas, 1)
    return sonuc
