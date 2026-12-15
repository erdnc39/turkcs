"""API/JSON tabanli eklentiler icin ozel oynatma zincirleri (2026-12-15).

oynatma_dogrula._ozel_zincirler bu modulu kullanmaz; oynatma_dogrula'ya dogrudan
eklenmis ozel zincirlerin YANINDA, API tabanli olanlar burada tutulur ve
oynatma_dogrula._adaylar() icinden cagrilir.
"""
import hashlib
import hmac
import json
import time
import uuid

SW = "4F5A9C3D9A86FA54EACEDDD635185/c3c5bd17-e37b-4b94-a944-8a3688a30452"


def rectv(s, kok="https://m.prectv72.lol", limit=3):
    """RecTV: attest nonce + HMAC imzali film listesi -> sources[].url (m3u8)."""
    out = []
    try:
        nonce = json.loads(s.get(kok + "/api/attest/nonce",
                                 headers={"User-Agent": "googleusercontent"},
                                 timeout=25).text)["nonce"]
    except Exception:
        return out
    yol = "/api/movie/by/filtres/0/created/1/%s/" % SW
    ts = str(int(time.time()))
    n = str(uuid.uuid4())
    msg = "GET\n%s\n%s\n%s\n%s" % (yol, ts, n, hashlib.sha256(b"").hexdigest())
    hmac_key = ("3508611138826751fdf77beaa6f93eb93fd27e6a5acb910e7aad22665513dd6e")
    try:
        r = s.get(kok + yol, headers={
            "User-Agent": "googleusercontent", "Referer": "https://twitter.com/",
            "X-Timestamp": ts, "X-Nonce": n,
            "X-Signature": hmac.new(hmac_key.encode(), msg.encode(),
                                    hashlib.sha256).hexdigest(),
            "X-App-Version": "141", "X-Client-Id": "rectv-android",
            "Authorization": "Bearer " + nonce}, timeout=30)
        veri = json.loads(r.text)
    except Exception:
        return out
    for film in veri[:limit]:
        for kaynak in (film.get("sources") or [])[:2]:
            u = kaynak.get("url")
            if u and u.startswith("http"):
                out.append(u)
    return out
