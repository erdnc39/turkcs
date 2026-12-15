"""builds dalina YALNIZCA hedef dosyalari ekleyen commit olusturur (plumbing).

Kullanim:
    python builds_commit.py "<mesaj>" <builds koku icindeki dosya> [dosya...]

Ornek:
    python builds_commit.py "builds: DiziPod v4" DiziPod.cs3 plugins.json

NEDEN PLUMBING: `git checkout builds` calisma agacindaki master dosyalarini siler
(2026-12-15'te bir kez yasandi ve geri alindi). Burada index builds agacindan
doldurulur, yalnizca verilen dosyalar degistirilir; calisma agaci HIC dokunulmaz.
"""
import io
import os
import subprocess
import sys

sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding="utf-8", errors="replace")

KOK = r"C:\Users\erdinc\Desktop\cloudstream-depo"
CIKTI = KOK + r"\.adb-tmp\builds_work"


def git(*a, girdi=None):
    r = subprocess.run(["git"] + list(a), cwd=KOK, input=girdi, capture_output=True)
    if r.returncode != 0:
        raise SystemExit("git %s -> %s" % (" ".join(a), r.stderr.decode("utf-8", "replace")))
    return r.stdout.decode("utf-8", "replace")


def olustur(mesaj, dosyalar):
    git("read-tree", "origin/builds")
    for yol in dosyalar:
        tam = os.path.join(CIKTI, yol)
        veri = open(tam, "rb").read()
        blob = git("hash-object", "-w", "--stdin", girdi=veri).strip()
        liste = git("ls-tree", "origin/builds", "--", yol).strip()
        mod = liste.split()[0] if liste else "100644"
        git("update-index", "--add", "--cacheinfo", "%s,%s,%s" % (mod, blob, yol))
    agac = git("write-tree").strip()
    return git("commit-tree", agac, "-p", "origin/builds", "-m", mesaj).strip()


if __name__ == "__main__":
    mesaj = sys.argv[1]
    dosyalar = sys.argv[2:]
    if not dosyalar:
        raise SystemExit("en az bir dosya ver")
    sha = olustur(mesaj, dosyalar)
    print("commit:", sha)
    print("--- degisiklik ---")
    print(git("diff", "--stat", "origin/builds", sha).strip())
