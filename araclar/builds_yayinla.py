"""builds dalini gunceller: verilen eklentilerin cs3 + plugins.json alanlarini yazar.

Kullanim:
    python builds_yayinla.py "commit mesaji" DiziBox Ddizi SetFilmIzle

Adimlar:
 1) origin/builds agacindan .adb-tmp/builds_work'e dosyalari cikarir (read-tree, calisma agaci korunur)
 2) her eklenti icin <Eklenti>/build/<Eklenti>.cs3 kopyalar
 3) builds/plugins.json icinde SADECE version/fileSize/fileHash alanlarini regex ile yamalar
 4) yeni commit olusturur (commit-tree, parent=origin/builds)
 5) push ETMEZ; SHA basar.
"""
import hashlib
import io
import json
import os
import re
import shutil
import subprocess
import sys

_cikti = None


def _stdout_kur():
    """UTF-8 cikti sarmalayicisi. NOT: builds_plugins_yamala de ayni sarmalamayi yapiyor;
    o modul yuklenirken bizim sarmalayicimizi kapatmasin diye kurulum import'tan SONRA."""
    global _cikti
    try:
        _cikti = io.TextIOWrapper(sys.stdout.buffer, encoding="utf-8", errors="replace")
        sys.stdout = _cikti
    except Exception:
        pass

import importlib.util  # noqa: E402

KOK = r"C:\Users\erdinc\Desktop\cloudstream-depo"
IS = os.path.join(KOK, ".adb-tmp", "builds_work")

# * 2026-12-15: builds_plugins_yamala'yi IMPORT ETME. O modul import sirasinda
# * sys.stdout'u sarmaliyor ve paylasilan tamponu kapatip bizi "I/O operation on
# * closed file" ile dusuruyor (ayni hata 3 kez tekrarlandi). Yamalama mantigi
# * burada, kendi dosyamizda tutuluyor.
_IC_BLOK = r'\{[^{}]*"internalName":\s*"%s"[^{}]*\}'


def yamala(metin, ad, version, boyut, hash_, url=None):
    """plugins.json icinde TEK blogun version/fileSize/fileHash alanlarini yamalar.

    json.dumps ile toptan yazmak 1014 satirlik hayalet diff uretiyor (indent 2->4,
    Turkce kacis bozulmasi). Bu yuzden ham metin uzerinde regex ile calisilir.
    """
    desen = re.compile(_IC_BLOK % re.escape(ad))
    m = desen.search(metin)
    if not m:
        raise SystemExit("%s blogu bulunamadi" % ad)
    blok = m.group(0)
    yeni = re.sub(r'("version":\s*)\d+', r"\g<1>%d" % version, blok, count=1)
    yeni = re.sub(r'("fileSize":\s*)\d+', r"\g<1>%d" % boyut, yeni, count=1)
    yeni = re.sub(r'("fileHash":\s*")([^"]*)(")',
                  lambda mo: mo.group(1) + hash_ + mo.group(3), yeni, count=1)
    if url:
        yeni = re.sub(r'("url":\s*")([^"]*)(")',
                      lambda mo: mo.group(1) + url + mo.group(3), yeni, count=1)
    return metin[:m.start()] + yeni + metin[m.end():]


_stdout_kur()


def git(*a, girdi=None):
    r = subprocess.run(["git"] + list(a), cwd=KOK, input=girdi, capture_output=True)
    if r.returncode != 0:
        raise SystemExit("git %s -> %s" % (" ".join(a), r.stderr.decode("utf-8", "replace")))
    return r.stdout


def hazirla():
    os.makedirs(IS, exist_ok=True)
    subprocess.run(["git", "--git-dir", os.path.join(KOK, ".git"), "--work-tree", IS,
                    "checkout", "origin/builds", "--", "."], cwd=KOK, capture_output=True)


def calistir(mesaj, eklentiler):
    hazirla()
    yeni_pj = json.loads(open(os.path.join(KOK, "build", "plugins.json"), encoding="utf-8").read())
    pj_yolu = os.path.join(IS, "plugins.json")
    metin = open(pj_yolu, encoding="utf-8").read()

    for ad in eklentiler:
        kaynak = os.path.join(KOK, ad, "build", "%s.cs3" % ad)
        if not os.path.exists(kaynak):
            raise SystemExit("%s icin cs3 yok: %s" % (ad, kaynak))
        shutil.copy2(kaynak, os.path.join(IS, "%s.cs3" % ad))
        veri = open(kaynak, "rb").read()
        kayit = [p for p in yeni_pj if p["internalName"] == ad]
        if not kayit:
            raise SystemExit("%s build/plugins.json icinde yok" % ad)
        kayit = kayit[0]
        metin = yamala(metin, ad, int(kayit["version"]), len(veri),
                       "sha256-" + hashlib.sha256(veri).hexdigest())
        print("  %-14s v%-4s %6d B  sha256-%s" % (
            ad, kayit["version"], len(veri), hashlib.sha256(veri).hexdigest()[:16]))

    open(pj_yolu, "w", encoding="utf-8", newline="\n").write(metin)
    json.loads(metin)  # gecerlilik kontrolu

    # index: builds agacindan basla, sadece hedef dosyalari guncelle
    git("read-tree", "origin/builds")
    dosyalar = ["plugins.json"] + ["%s.cs3" % a for a in eklentiler]
    for yol in dosyalar:
        veri = open(os.path.join(IS, yol), "rb").read()
        blob = git("hash-object", "-w", "--stdin", girdi=veri).decode().strip()
        liste = git("ls-tree", "origin/builds", "--", yol).decode().strip()
        mod = liste.split()[0] if liste else "100644"
        git("update-index", "--add", "--cacheinfo", "%s,%s,%s" % (mod, blob, yol))
    agac = git("write-tree").decode().strip()
    sha = git("commit-tree", agac, "-p", "origin/builds", "-m", mesaj).decode().strip()
    return sha


if __name__ == "__main__":
    mesaj = sys.argv[1]
    eklentiler = sys.argv[2:]
    if not eklentiler:
        raise SystemExit("en az bir eklenti adi ver")
    sha = calistir(mesaj, eklentiler)
    print("\ncommit:", sha)
    print(git("diff", "--stat", "origin/builds", sha).decode().strip())
