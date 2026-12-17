"""builds dalindaki plugins.json icinden TEK bir eklentinin alanlarini regex ile yamalar.

NEDEN: json.dumps ile yeniden yazmak 1014 satirlik hayalet diff uretiyor
(indent 2 -> 4, Turkce karakter kacislari). Bu yuzden sadece hedef bloktaki
version / fileSize / fileHash alanlari ham metin uzerinde degistirilir.

Kullanim:
    python builds_plugins_yamala.py <kaynak_plugins.json> <hedef_plugins.json> \
        <internalName> <yeni_version> <yeni_fileSize> <yeni_fileHash>
"""

import io
import json
import re
import sys

sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding="utf-8", errors="replace")


def yamala(metin, ad, version, boyut, hash_, url=None):
    # iceren blok: "internalName": "AD" gecen {...} parcasi
    desen = re.compile(
        r'\{[^{}]*"internalName":\s*"%s"[^{}]*\}' % re.escape(ad), re.S)
    m = desen.search(metin)
    if not m:
        raise SystemExit("%s blogu bulunamadi" % ad)
    blok = m.group(0)
    yeni = blok
    yeni = re.sub(r'("version":\s*)\d+', r"\g<1>%d" % version, yeni, count=1)
    yeni = re.sub(r'("fileSize":\s*)\d+', r"\g<1>%d" % boyut, yeni, count=1)
    yeni = re.sub(r'("fileHash":\s*")([^"]*)(")',
                  lambda mo: mo.group(1) + hash_ + mo.group(3), yeni, count=1)
    if url:
        yeni = re.sub(r'("url":\s*")([^"]*)(")',
                      lambda mo: mo.group(1) + url + mo.group(3), yeni, count=1)
    return metin[:m.start()] + yeni + metin[m.end():]


if __name__ == "__main__":
    kaynak, hedef, ad, ver, boy, hs = sys.argv[1:7]
    with open(kaynak, encoding="utf-8") as f:
        metin = f.read()
    yeni = yamala(metin, ad, int(ver), int(boy), hs)
    with open(hedef, "w", encoding="utf-8", newline="\n") as f:
        f.write(yeni)

    # dogrulama: JSON hala gecerli mi ve alanlar dogru mu
    d = json.loads(yeni)
    kayit = [p for p in d if p["internalName"] == ad][0]
    print("yamalandi:", ad, "->", json.dumps(
        {k: kayit[k] for k in ("version", "fileSize", "fileHash")}, ensure_ascii=False))
    print("satir sayisi:", yeni.count("\n") + 1, "(kaynak:", metin.count("\n") + 1, ")")
    print("kayit sayisi:", len(d))
