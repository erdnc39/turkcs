"""Yayin dogrulamasi: canli plugins.json'daki 24 kaydin cs3 boyut+sha256 kontrolu."""
import hashlib
import io
import json
import sys
import urllib.request

sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding="utf-8", errors="replace")

PJ = "https://raw.githubusercontent.com/erdnc39/turkcs/builds/plugins.json"
d = json.load(urllib.request.urlopen(PJ, timeout=60))
print("kayit:", len(d))
hata = 0
for p in d:
    try:
        b = urllib.request.urlopen(p["url"], timeout=60).read()
        hs = "sha256-" + hashlib.sha256(b).hexdigest()
        if len(b) != p["fileSize"] or hs != p["fileHash"]:
            hata += 1
            print("  UYUMSUZ %-22s v%-4s boyut %d/%d  hash %s/%s" % (
                p["internalName"], p["version"], len(b), p["fileSize"],
                hs[:20], p["fileHash"][:20]))
    except Exception as e:
        hata += 1
        print("  ERISIM %-22s %s" % (p["internalName"], type(e).__name__))
print("SONUC: %d/%d gecerli" % (len(d) - hata, len(d)))
for p in d:
    if p["internalName"] in ("DiziBox", "Ddizi", "SetFilmIzle", "DiziPod", "RecTV"):
        print("  %-14s v%-4s %6d B %s" % (p["internalName"], p["version"],
                                          p["fileSize"], p["fileHash"][:26]))
