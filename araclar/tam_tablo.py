"""24 eklentinin tamami icin nihai oynatma tablosu uretir (tek komut).

Kullanim:
    python tam_tablo.py            # hepsi
    python tam_tablo.py DiziMom    # sadece secilenler

Cikti: konsol tablosu + araclar/tam_tablo.json
"""
import io
import json
import sys
import time
from pathlib import Path

sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding="utf-8", errors="replace")
sys.path.insert(0, r"C:\Users\erdinc\Desktop\cloudstream-depo\araclar")

from oynatma_dogrula import oynat_olc  # noqa: E402
from oynatma_tanimlar import TANIMLAR  # noqa: E402

CIKTI = Path(r"C:\Users\erdinc\Desktop\cloudstream-depo\araclar\tam_tablo.json")
SADECE = sys.argv[1:]

satirlar = []
bas = time.time()
for ad, t in TANIMLAR.items():
    if SADECE and ad not in SADECE:
        continue
    print("... %s" % ad, flush=True)
    try:
        r = oynat_olc(ad, t["main"], t.get("yol"), t.get("detay"), t.get("bolum"))
    except Exception as e:
        r = {"eklenti": ad, "durum": "HATA", "hata": "%s: %s" % (type(e).__name__, e)}
    satirlar.append(r)
    print("    -> %s / %s" % (r.get("durum"), r.get("kanit") or r.get("hata")), flush=True)

print("\n%-22s %-11s %-34s %s" % ("EKLENTI", "DURUM", "KANIT", "NOT"))
print("-" * 112)
ozet = {}
for r in satirlar:
    d = r.get("durum", "?")
    ozet[d] = ozet.get(d, 0) + 1
    print("%-22s %-11s %-34s %s" % (
        r["eklenti"][:22], d, (r.get("kanit") or "-")[:34],
        (r.get("uyari") or r.get("hata") or "")[:40]))
print("-" * 112)
print("ozet:", ozet)

eski = []
if CIKTI.exists():
    eski = json.loads(CIKTI.read_text(encoding="utf-8"))
birlesik = {x["eklenti"]: x for x in eski}
for r in satirlar:
    birlesik[r["eklenti"]] = r
CIKTI.write_text(json.dumps(list(birlesik.values()), ensure_ascii=False, indent=1),
                 encoding="utf-8")
print("yazildi:", CIKTI, "(%.0f sn)" % (time.time() - bas))
