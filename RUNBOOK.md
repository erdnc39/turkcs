# CloudStream-depo günlük otomasyon RUNBOOK

Bu dosya, günlük eklenti onarım otomasyonunun **kalıcı çalışma kılavuzudur**.
Her çalışmanın başında hafıza ile birlikte okunur; her turda sıfırdan keşif yapmayı önler.
Sonuçlar buraya yazılmaz — buraya yalnız **nasıl yapılır** bilgisi yazılır.

## 1. Çalışma başlangıcı (sırayla)

1. Hafıza (zamanlanmış oturumlarda kapı zorunlu kılar):
   - `mem_recent(path_prefix="C:\\Users\\erdinc\\Desktop\\cloudstream-depo", exclude_tags=["auto-capture"], limit=3)`
   - `mem_search(query="cloudstream-depo son durum raporu", sort="recent", top_k=5, tags=["cloudstream-depo"])`
   - Sonuçlarda `truncated: true` varsa kayıt 6000 karakterde kesilmiştir; özet yeterlidir.
2. Bu dosyayı oku.
3. `git status --short`, `git log --oneline -5`, `git fetch origin master builds`, `git log --oneline -1 origin/master`, `git log --oneline -1 origin/builds`.
4. Önceki raporun **"sonraki odak"** maddesini ve `araclar/tam_tablo.json` son durumunu gör.

## 2. Canlı bütünlük (her gün, hızlı)

```powershell
$env:PYTHONIOENCODING='utf-8'
python araclar/yayin_dogrula.py
```

- Canlı `https://raw.githubusercontent.com/erdnc39/turkcs/builds/plugins.json` içindeki **tüm** kayıtları indirir, byte + SHA-256 karşılaştırır; son satır `SONUC: N/N gecerli` olmalı.
- Kayıt sayısı sabit varsayılmaz (21 civarı); araç kendisi sayar.
- `master` kaynak sürümleri (`*/build.gradle.kts`) ile canlı `plugins.json` sürümlerini karşılaştır.
- CI akışı: `master` checkout → `builds` dalı → tüm `.cs3` silinip `gradlew make makePluginsJson` ile yeniden üretilir → `builds` commit'i amend edilir. Bu yüzden `origin/builds` sha'sı `origin/master` sha'sından farklıdır; normaldir.
- CI çalışmaları: `https://api.github.com/repos/erdnc39/turkcs/actions/runs?head_sha=<master_sha>` → son `completed/success` görülmeli.

## 3. Oynatma kanıtı — seçici çalış

`araclar/tam_tablo.json`: 24 kaydın son ölçümü (`eklenti, durum, kanit, detay, api, aday_sayisi, hata, sure`). Eski sonuçları da taşır.

**Her gün tüm 24'ünü koşma.** Tam tarama ~30–50 dk sürer. Yalnız şunları koştur:

```powershell
$env:PYTHONIOENCODING='utf-8'
python araclar/tam_tablo.py EklentiA EklentiB      # yalnız seçilenler; JSON'u günceller
```

Seçim kuralı:
- (a) Dünkü çalışmadan sonra `master`'da değişen eklenti veya prover düzeltmesi varsa ilgili eklentiler;
- (b) önceki raporda "doğrulanamadı" veya "gerçek aday" kalan eklentiler (ör. Sinewix, SezonlukDizi, InatBox);
- (c) tazelik için en az iki çalışır eklenti (ör. DiziPod + DiziMom).
- Tam tarama yalnız: geniş ortak kod değişimi, yeni eklenti eklenmesi ya da regresyon şüphesi varsa.

`tam_tablo.py` çıktısındaki `OYNATIYOR` yalnız segmente kadar gidip gerçek video başlığı görüldüyse verilir:
MPEG-TS ilk bayt `0x47` (188'in katı), düz MP4 `ftyp`, fMP4 `moof+mdat`, MKV EBML; AES-128 ise çözüldükten sonra. HTTP 200 veya m3u8 metni kanıt değildir.

## 4. Bilinen yanlış negatifler / gerçek olmayan adaylar

| Kayıt | Durum | Yorum |
|---|---|---|
| DiziPal | (düzeltildi v142) | **Üyelik kapısı DEĞİL** (eski yanlış teşhis, 2026-12-23 düzeltildi). Güncel adres kullanıcının verdiği `https://dizipal2168.com` (eski tasarım); `dizipal1.rest` bayat/farklı tasarım. Bölüm sayfası Googlebot UA / Chrome+Sec-Fetch ister; `#videoContainer[data-cfg]` → `/ajax-player-config` → `formationfeed.net/i?v=...` → master → `_n/index-v1-a1.m3u8` → MPEG-TS. `imgstood.com/video/<id>` veren bölümler henüz çözülmedi |
| Sinewix | 0 aday (API) | Site imzalı istek istiyor (`signed_request_rejected`) |
| SezonlukDizi | 0 aday | Oynatıcı JS ile kuruluyor |
| InatBox | protokol hatası | Kapsam dışı bırakılmıştı, dokunma |
| CanliTV | düz M3U | Kanal arayüzü farklı; video prover kapsamı dışı |
| DiziPalOriginal, FilmMakinesi, HDFilmCehennemi, WebteIzle | HTTP 403 | Site/Cloudflare bot engeli — eklentiyle düzelmez, ağ engeli olarak raporla |
| FullHDFilm, HDFilmDelisi, FullHDFilmizlesene | canlıda yok | Kullanıcı isteğiyle kaldırıldı; eski JSON kayıtları güncellenmeden kalabilir |

**Prover yanlış negatif üretebilir**; "OYNATIYOR" → "BASARISIZ" dönüşünde önce eklentiyi değil **ölçüm aracını** doğrula:

- `araclar/oynatma_dogrula.py` özel zincirleri: SelcukFlix (pichive/hotlinger), JetFilmizle (videopark) vb.
- 2026-12-21: SelcukFlix eski sabit `/film/mouse/izle` deseni + FilmModu mutlak URL → `araclar/oynatma_tanimlar.py` desenleri düzeltildi; eklenti zaten doğruydu (v8 değil).
- 2026-12-21 akşam: SelcukFlix `hotlinger` iframe'i **kendi origin'ini** Referer ister; eklenti v8 (412c8ad4) bunu iframe URL'sinden türetir. pichive yolu değişmedi.
- 2026-12-22: JetFilmizle `/jetplayer` POST'u prover'da `Origin/Accept/User-Agent` başlıkları olmadan atıldığı için 403 → "video bayti yok (1 aday)" sanıldı; prover başlıkları düzeltildi (da534c09). Eklenti v50 doğruydu.
- Prover düzeltmesi de kod değişikliğidir: master'a commit edilir, açıklaması commit mesajına yazılır.

## 5. Kök neden ve düzeltme kuralları

- Küçük, ölçülmüş yanıt özeti al: durum, boyut, başlık tipleri, seçici sayıları, şema alan adları. Büyük HTML/JS gövdesini modele yükleme.
- DiziPal'de sandbox'ta görülen `fakeplayer/poster` ve boş `episodesData`, `videoSrc`/proxy alanının bozuk olduğu anlamına gelmez.
- Doğrulanabilir davranış uyumsuzluğu + hedef test yoksa sürüm/kod değiştirme. Sürümü yalnız gerçek değişiklikte artır.
- `.kt`, `*.gradle.kts` ve gerekli prover düzeltmesini en aza indir; eski çalışan yolu silme, geriye uyumlu ekle.
- Gradle ortamı:
  `JAVA_HOME=.adb-tmp\jdk\jdk-21.0.13+9`, `ANDROID_HOME=.adb-tmp\sdk`, `GRADLE_USER_HOME=.adb-tmp\gradlehome`, `TMP/TEMP=.adb-tmp\tmp`.
- Yayın: yalnız doğrulanmış düzeltme varsa ilgili dosyaları `master`'a commit + `origin/master`'e push; CI başarısını bekle; `origin/builds`'i elle yeniden yazma (CI yapar). `git checkout builds` / `reset --hard` yasak; `builds` gerekiyorsa commit-tree/read-tree veya ayrı worktree.
- Kullanıcıya ait tracked değişiklikleri, önbellekleri, geçici testleri commit etme. Kapsam dışı: InatBox, KONTROL.py vb.

## 6. Cihaz / masaüstü

- `adb devices -l` ile **güncel** cihazı seç; başka cihaza dokunma. Bu makinede `.adb-tmp/sdk` içinde `platform-tools/adb.exe` genellikle yoktur → "cihaz/UI testi yapılmadı" yaz.
- CUA ile gerçek ekran görüntüsü alınamıyorsa pencereyi zorlama; "masaüstü doğrulaması yapılmadı" yaz. Video/poster kanıtından "cihazda açılıyor" çıkarma.

## 7. Raporlama ve temizlik

- Kendi geçici betik/loglarını (`%TEMP%\cs_*.py`, `*.log`) sil; başkalarının ve kalıcı araçların dosyalarına dokunma.
- Rapor Türkçe ve kanıtlı: çalışma zamanı, incelenen sürümler, kısa durum tablosu, segment kanıtı + link tipi, varsa commit/builds sha, `N/N` hash sonucu, yapılamayanlar, sonraki odak.
- **Rapor dosyası repo köküne ekleme** (eski `OTURUM-NOTU-*.txt` birikimi); kalıcı özet yalnız hafızaya:
  `mem_save(kind="note|fix|decision|research", path="C:\\Users\\erdinc\\Desktop\\cloudstream-depo", tags=["cloudstream-depo","otomasyon","YYYY-MM-DD", "<eklenti>"], content=<≤2400 karakter özet>)`.
  İçerik 2400 karakteri aşarsa hafıza aramasında kesilir; ayrıntıyı rapora/koda bırak.
- Aynı bilgiyi çoğaltma; yeni kalıcı yayın yoksa otomasyonun kendisini (prompt/schedule) değiştirme.
- Yalnız `diziboxen.help` için istekler arası ≥30 sn; `_istek_bekle` / `GECIKMELI_HOSTLAR` korumasını kaldırma; gizli adres/hesap/üyelik aşma yok.
