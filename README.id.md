# Muse Bridge (Android)

[English](README.md)

Muse Bridge adalah aplikasi pendamping Android native yang menjembatani agen AI ("Muse") yang
berjalan di mesin lain dengan ponsel Anda. Sesi kendali ponsel jadi lebih cepat dan hemat token
karena ponsel mengirim data terstruktur yang ringkas, bukan tangkapan layar, dan Anda bisa
menyetujui aksi dengan satu ketukan.

> **Status: MVP.** Kode sudah bisa dikompilasi dan tes engine + daemon lulus, tetapi **belum
> diverifikasi di perangkat nyata**. Masih ada bagian yang kasar. Lihat "Belum ada" di bawah.

*Tangkapan layar: placeholder. Akan ditambahkan setelah aplikasi dijalankan di perangkat.*

## Kanal

| Kanal | Fungsi |
|---|---|
| **Layout native** | AccessibilityService mengubah pohon tampilan di layar menjadi JSON ringkas (teks, content description, batas ternormalisasi, clickable/editable/scrollable, nama kelas). Isi kolom kata sandi **tidak pernah** dibaca. |
| **Visi storyboard** | Untuk layar kanvas, game, cloud-stream, atau video yang pohon layout-nya kosong. Anda menandai keyframe dengan poligon bebas (disimpan sebagai crop + mask + koordinat ternormalisasi, ditambah instruksi dan ambang keyakinan), lalu keyframe itu dicocokkan dengan frame langsung. |
| **Cadangan ADB** | Panduan Wireless debugging. Daemon ADB eksternal di mesin agen tetap menjadi jalur pemulihan. Aplikasi ini sendiri tidak pernah menjalankan ADB. |

## Fitur (masing-masing punya tombol berlabel di dasbor)

- **Layout viewer**: tangkap pohon layout aplikasi mana pun (lewat tombol melayang) dan lihat persis apa yang akan diterima daemon. Anda bisa menyalinnya, atau mengirimnya ke daemon secara manual.
- **Storyboards**: tangkap layar (Android 11+) atau impor gambar tangkapan layar, gambar poligon bebas, lalu pilih instruksi (*ketuk tengah / tunggu muncul / tunggu hilang / jangan pernah diketuk / tekan Back / tanya pengguna*), tingkat risiko, ambang, dan teks yang diharapkan. Storyboard bisa dilihat daftarnya dan dihapus.
- **Teach mode**: lapisan transparan merekam ketukan, geseran, atau tahanan Anda beserta konteksnya (crop di sekitar jari, teks aksesibilitas terdekat, layar sebelum dan sesudah, serta teks aksesibilitas sebelum dan sesudah — paling banyak 40 teks × 80 karakter, tidak pernah isi kolom kata sandi), lalu meneruskan gestur yang sama ke aplikasi di bawahnya. Hanya aplikasi di allowlist yang direkam; di aplikasi lain sentuhan diteruskan tanpa merekam apa pun. Langkah-langkah dirangkai menjadi graf storyboard dengan pra/pasca-kondisi, dan waktu yang dibutuhkan tiap layar untuk stabil dicatat agar batas tunggu bisa dipelajari.
- **Preview sandbox**:
  - daftar langkah yang menampilkan keyframe dan wilayah, data tangkapan, aksi yang direncanakan, kondisi, dan skor tiap langkah
  - **replay** di atas rekaman: skor keyframe pada frame rekaman, ditambah kondisi teks dan aturan teks langkah berisiko yang diperiksa terhadap teks rekaman (PASS / FAIL per langkah; rekaman lama ditandai NOT CHECKED)
  - **shadow mode**: menandai titik yang akan diketuk tanpa mengetuk apa pun; langkah warna (ColorMatch) menampilkan area pencarian, cocok / tidak cocok, dan fraksi pikselnya
  - mode **langkah demi langkah**: Check, lalu Approve, untuk tiap langkah
  - edit manual: nama, instruksi, risiko, ambang, teks, urutan, hapus, tandai ulang wilayah
  - **koreksi lewat chat** dengan agen, diterapkan sebagai patch graf dengan **riwayat versi dan undo**
  - **Run mode (auto)**: menjalankan satu mode penuh tanpa diawasi, ala MaaFramework (kenali → aksi → `next` / `interrupt` / `on_error`). Perlu konfirmasi dulu dan bisa dihentikan dari panel melayang AUTO RUN
  - langkah impor yang ditandai **UNSUPPORTED** dengan warna merah, edge tiap langkah, dan tombol *Import report*
- **Affirmation test**: coba overlay afirmasi cepat secara lokal dengan opsi sintetis.
- **Chat with agent**: chat biasa lewat kanal daemon.
- **ADB fallback setup**: langkah Wireless debugging, perintah pemulihan, dan catatan status manual.
- **Allowlist & pause**: pilih aplikasi mana yang boleh dibaca atau diotomatisasi, plus jeda global.
- **Backup / Restore**: ekspor semua data aplikasi ke satu zip ber-checksum lewat pemilih file sistem. Isinya: pengaturan, allowlist, storyboard beserta template dan frame, graf teach mode, riwayat versi, dan daftar paket terpasang.
  - Restore memvalidasi format dan setiap checksum, menampilkan pratinjau, lalu baru menanyakan **Merge** atau **Replace**. Restore tidak pernah mematikan jeda global, dan pratinjau memberi peringatan bila Replace akan menyalakan "allow all apps".
  - Token pairing tidak ikut kecuali Anda mencentang *Include pairing token*. Dalam hal itu token dienkripsi dengan passphrase Anda (PBKDF2 + AES-256-GCM).
- **Share / Import**: ekspor satu storyboard sebagai paket `.musebridge` (manifest berisi nama/penulis/versi/lisensi/checksum, graf, dan templatenya). Bagikan lewat share sheet Android atau simpan ke file.
  - Pratinjau ekspor menampilkan setiap teks dan gambar; *Strip captured texts* menghapus teks layar.
  - Paket share tidak pernah berisi token, pengaturan host, atau frame layar penuh.
  - Impor dari file atau URL menampilkan pratinjau dan butuh persetujuan Anda.
- **Packages (Maa)**: pasang paket deklaratif, termasuk **pipeline gaya MaaFramework** (JSON pipeline + gambar template). Sumbernya bisa URL repositori atau zip rilis (dengan SHA-256 yang diharapkan, opsional), zip lokal, atau folder.
  - Pratinjau pemasangan menampilkan status checksum, kapabilitas yang diminta, aplikasi target (tidak masuk allowlist kecuali Anda memilihnya), mode, dan laporan impor.
  - Paket terpasang bisa dibuka di sandbox atau dicopot.
  - Paket hanya berisi data: tidak ada isi paket yang pernah dieksekusi. Format dan kompatibilitas: [docs/PACKAGES.md](docs/PACKAGES.md) (bahasa Inggris).
- **Emergency stop** (di dasbor dan notifikasi): menjeda, membatalkan semua aksi yang tertunda, menghapus overlay, menghentikan bridge, dan mematikan layanan aksesibilitas.
- **Allow daemon screenshots** (dasbor, panel Safety, **mati secara bawaan**): mengizinkan agen meminta satu tangkapan layar yang diperkecil setiap kali lewat kanal daemon. Detail dan batasannya ada di *Tangkapan layar daemon* di bawah.
- **Language / Bahasa** (paling atas di dasbor): **English** (bawaan) atau **Bahasa Indonesia**. Pilihan disimpan di ponsel (tidak ikut backup) dan langsung berlaku. Dasbor dibangun ulang, layar lain yang masih terbuka dibangun ulang saat Anda kembali ke sana, dan overlay, notifikasi bridge, serta prompt persetujuan dari daemon memakainya sejak saat itu. Tidak perlu memulai ulang aplikasi. Semua teks UI ada di satu tabel (`engine/I18nStrings.kt`, sekitar 620 kunci per bahasa), dan unit test memastikan kedua bahasa punya kunci dan placeholder yang sama.
  - Nama tombol di README ini memakai label UI bahasa Inggris. Dalam mode Bahasa Indonesia, label itu tampil dalam terjemahannya, misalnya *Emergency stop* menjadi *Henti darurat* dan *Allowlist & pause* menjadi *Allowlist & jeda*.

### Tangkapan layar daemon dan wait keyframe

- **Tangkapan layar sesuai permintaan** (`screenshot` → `screenshot_result`): satu JPEG, lebar maksimal 720 px (bawaan 540), paling banyak satu per detik. Permintaan ditolak kecuali Anda menyalakan *Allow daemon screenshots*, emergency stop belum dipakai sejak terakhir Anda melanjutkan otomatisasi, otomatisasi tidak dijeda, layanan aksesibilitas berjalan, ponsel memakai Android 11+, aplikasi di depan ada di allowlist, dan **tidak ada kolom kata sandi di pohon layout**. Semua syarat diperiksa lagi setelah pengambilan; frame yang diambil saat layar berubah dibuang. Setiap permintaan tercatat di log. Frame tidak pernah di-stream.
- **Wait keyframe dalam rencana daemon:** `wait` dari daemon bisa memakai `keyframe_visible` / `keyframe_gone` dengan menyebut storyboard (`graph`) dan langkahnya. Ponsel mencocokkan keyframe tersimpan milik langkah itu pada frame langsung, sama seperti run otomatis, dengan mematuhi `min_score` / `max_score`, timeout, dan masa berlaku rencana. Storyboard atau langkah yang tidak dikenal, atau langkah tanpa gambar keyframe, menjadi error, tidak pernah lolos diam-diam. Frame hanya diambil saat aplikasi di allowlist ada di depan.

### Afirmasi cepat

Daemon mengirim pertanyaan beserta opsi. Setiap opsi membawa **rencana aksi yang sudah dihitung
sebelumnya**. Saat Anda mengetuk sebuah opsi, ponsel langsung menjalankan rencana itu secara
lokal, tanpa menunggu agen berpikir lagi, lalu melaporkan hasilnya. Bila diabaikan atau waktunya
habis, tidak ada aksi apa pun.

### Waktu berbasis kondisi

Tidak ada replay berdasarkan jam. Setiap langkah menunggu sesuatu yang bisa diamati: keyframe,
teks, indikator loading yang hilang, atau frame yang stabil. Batas tunggu dipelajari dari durasi
transisi yang teramati (p90 × 1,5 + 300 ms, dibatasi 0,8–30 dtk). Aksi punya masa kedaluwarsa, dan
watchdog berhenti lalu mengeskalasi bila keadaan layar tidak dikenal. **Lag tidak pernah
menyebabkan ketukan terlalu awal**; lag hanya membuat ponsel menunggu lebih lama.

### Mesin kemiripan

Setiap pencocokan dinilai dengan bobot: templat visual bermask 0,55, teks 0,20, warna 0,15,
posisi 0,10. Apa pun yang skornya minimal **0,40** tetap menjadi kandidat, sehingga perubahan
visual kecil tidak membuat pencocokan dibuang. Boleh tidaknya aksi dijalankan bergantung pada
tingkat risiko: navigasi butuh 0,65, normal 0,75, dan berisiko butuh **0,90 plus teks yang
cocok**. Mesin ini murni Kotlin, tanpa impor Android, dan diuji dengan unit test di JVM.

## Build

Kebutuhan: **JDK 17** dan **Android SDK** dengan platform 36 (atur `ANDROID_HOME` atau
`local.properties` → `sdk.dir`).

```sh
./gradlew :app:assembleDebug          # APK di app/build/outputs/apk/debug/
./gradlew :app:testDebugUnitTest      # unit test JVM untuk engine
python3 -m unittest -v server/test_bridge_daemon.py
```

Spesifikasi: Kotlin, minSdk 26, compile/target SDK 36, paket `io.github.atuynee.musebridge`.
Dependensinya hanya AndroidX core-ktx (aplikasi) dan JUnit (tes). Tidak ada Compose, OkHttp, Room,
atau OpenCV; UI dibangun dari View terprogram dengan satu gaya datar "Web 1.0 anime" yang sama.

## Daemon

`server/bridge_daemon.py` hanya butuh pustaka standar Python 3.

```sh
python3 server/bridge_daemon.py gen-token                     # mencetak token acak
python3 server/bridge_daemon.py serve --host 127.0.0.1 --port 8765 --token change-me
```

Di ponsel, isi host, port, dan token di dasbor, lalu tekan **Start bridge**. Cara menjangkau
daemon:

- **USB / Wireless debugging:** jalankan `adb reverse tcp:8765 tcp:8765` dan gunakan host `127.0.0.1` di ponsel.
- **LAN tepercaya:** `--host 0.0.0.0` dan alamat LAN PC, misalnya `192.0.2.10` (alamat contoh).
- **Dari tempat lain:** tunnel SSH atau VPN. Kanal ini terautentikasi tetapi **tidak terenkripsi**.

Perintah konsol (`help` menampilkan semuanya):

```
state                                   # minta dan cetak pohon layout
tap 0.5 0.5 | swipe 0.5 0.8 0.5 0.2 | hold 0.5 0.5 900 | back | home
text halo | taptext Settings
plan "taptext:Settings;wait:stable;back"
affirm "Buka pengaturan?" "Buka=taptext:Settings" "Lewati=none" --timeout 15000
chat Halo dari agen
patch sb123 '[{"op":"set_threshold","step":"s1","value":0.8}]'
install examples/packages/synthetic-maa-demo.musebridge   # atau URL [SHA256]; pengguna menyetujui lewat overlay
modes | run pkgm4x1z_0 --max 100 | stopmode                 # run juga butuh persetujuan di ponsel
screenshot shot.jpg --width 540                            # butuh "Allow daemon screenshots" di ponsel
waitkf pkgm4x1z_0 s1 --score 0.8 --timeout 8000            # atau plan "wait:keyframe:pkgm4x1z_0/s1@0.8,8000;taptext:OK"
pause | resume | stop
```

Agen bisa memasang paket (`install_package`) dan menjalankan mode terpasang (`run_mode`). Keduanya
tidak terjadi sebelum pengguna mengetuk **Install** / **Run** di overlay afirmasi di ponsel.
Pemasangan dari daemon tidak pernah menambahkan aplikasi ke allowlist.

Anda juga bisa memakai kelas `BridgeDaemon` dari Python: `start()`, `send()`, `request_state()`,
`run_plan()`, `affirm()`, `install_package()`, `list_modes()`, `run_mode()`, `screenshot()` (+ `save_screenshot()`),
`wait_keyframe()`, `wait_for()`. Setiap pesan didokumentasikan di
[docs/PROTOCOL.md](docs/PROTOCOL.md) (bahasa Inggris).

## Izin dan alasannya

| Izin | Alasan |
|---|---|
| Layanan aksesibilitas (diaktifkan pengguna) | Membaca layout aplikasi di allowlist, melakukan gestur, mengambil tangkapan layar (Android 11+), menggambar overlay tanpa izin tambahan |
| `INTERNET` | Koneksi TCP ke daemon Anda |
| `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_DATA_SYNC` | Menjaga koneksi bridge tetap hidup saat Anda memakai aplikasi lain |
| `POST_NOTIFICATIONS` | Notifikasi "bridge berjalan" dengan tombol STOP |
| `SYSTEM_ALERT_WINDOW` | Cadangan overlay afirmasi ketika layanan aksesibilitas mati |
| `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | Dialog sistem opsional agar bridge tidak dimatikan di latar belakang |
| `VIBRATE` | Getaran singkat saat afirmasi muncul (opsional) |

Aplikasi tidak meminta izin SMS, kontak, lokasi, kamera, atau mikrofon.

## Model privasi dan keamanan

- **Allowlist:** hanya aplikasi yang Anda izinkan yang diserialisasi untuk daemon atau diotomatisasi. Daftar kosong berarti tidak ada yang diizinkan. Muse Bridge tidak pernah mengotomatisasi dirinya sendiri.
- **Jeda:** sakelar global. Selama dijeda, tidak ada aksi yang berjalan dan tidak ada layout yang dikirim.
- **Kill switch:** emergency stop (di dasbor atau notifikasi) menghentikan semuanya dan mematikan layanan aksesibilitas. Anda mengaktifkannya lagi secara manual.
- **Kolom kata sandi tidak pernah dibaca:** untuk node `isPassword` hanya penanda `p:1` yang dikirim, dan `set_text` tidak pernah menargetkannya. Tangkapan layar daemon ditolak selama ada kolom kata sandi di pohon layout.
- **Tangkapan layar daemon bersifat opt-in:** mati secara bawaan, hanya Anda yang bisa menyalakannya di dasbor, dimatikan lagi oleh emergency stop, dan tidak pernah dipulihkan dari backup.
- **Autentikasi token:** challenge–response HMAC-SHA256, sehingga token tidak pernah melintasi jaringan. Token disimpan di penyimpanan privat aplikasi, dienkripsi dengan kunci Android Keystore, dan dikecualikan dari backup Android dan transfer perangkat. Backup di dalam aplikasi tidak menyertakannya kecuali Anda memilihnya dengan passphrase.
- **Rencana yang kedaluwarsa:** aksi yang tertunda ditolak alih-alih dijalankan terlambat.
- **Lokal lebih dulu:** storyboard dan rekaman teach tetap di ponsel kecuali Anda mengirim, membagikan, atau mengekspornya.
- **Paket adalah data, bukan kode:** JSON dan gambar paket dibaca; file mirip kode dicantumkan lalu diabaikan. Setiap pemasangan dan setiap run yang diminta agen butuh persetujuan Anda.
- **Hanya contoh sintetis:** semua alamat, token, dan nama di repositori ini adalah contoh (`192.0.2.10`, `change-me`, `com.example.app`).

## Belum ada

- Belum diverifikasi di perangkat nyata. Waktu gestur, perilaku overlay, dan batas laju tangkapan layar perlu diuji di perangkat. Daftar uji perangkat pertama (berbahasa Inggris) ada di [docs/DEVICE-TESTING.md](docs/DEVICE-TESTING.md).
- Belum ada TLS di kanal daemon (gunakan `adb reverse`, tunnel SSH, atau VPN).
- **Dukungan MaaFramework berupa importer plus subset runner untuk node dasar, bukan port MaaFramework.**
  - Yang didukung: TemplateMatch (di tangkapan layar yang diperkecil), FeatureMatch (didekati sebagai template match), DirectHit, dan OCR **hanya sebagai teks aksesibilitas**. Tidak ada OCR di perangkat, jadi node OCR di game/aplikasi canvas tidak akan cocok.
  - TemplateMatch dengan daftar template menyimpan hingga 8 template per langkah (sisanya dibuang dengan WARN) dan mengenali langkah lewat template dengan skor terbaik, sama di run otomatis, langkah demi langkah, shadow mode, kondisi keyframe, dan tunggu keyframe daemon. Batasannya: setiap template adalah satu pencocokan penuh tambahan per frame, jadi langkah dengan 8 template butuh sekitar 8× waktu pencocokan; `threshold` pertama berlaku untuk semua template (threshold per template yang berbeda memberi WARN); gambar template yang hilang dilaporkan satu per satu, dan langkah tetap jalan (WARN) selama minimal satu gambar bisa dipakai. Backup, share, dan paket terpasang ikut menyimpan gambar tambahan; versi aplikasi lama tetap bisa membaca storyboard yang sama tetapi hanya memakai template pertama.
  - ColorMatch didukung untuk `method` 4 (RGB, bawaan), 40 (HSV, skala OpenCV: H 0..179, S/V 0..255), dan 6 (abu-abu, satu nilai); nama `"RGB"`/`"HSV"`/`"GRAY"` juga diterima. Satu atau beberapa rentang `lower`/`upper`, `count`, `roi`, dan `inverse`. Metode lain (mis. 66 HSV_FULL) dilaporkan tidak didukung. Batasannya: piksel dihitung di tangkapan layar yang diperkecil (lebar 360 px saat run otomatis), jadi detail berwarna yang tipis atau anti-aliased bisa kabur keluar rentang; HSV dan abu-abu dihitung dari piksel yang sudah diperkecil (dirata-rata), jadi detail kecil yang jenuh di latar abu-abu kehilangan saturasi dan hue bisa bergeser di tepi warna; rentang HSV dengan hue bawah lebih besar dari hue atas dianggap melingkar lewat merah (MaaFramework tidak akan mencocokkan apa pun di sana; impor memberi peringatan); `count` diskalakan menurut luas dari resolusi paket; `connected` didekati dengan jumlah total piksel (WARN); Click/LongPress pada kotak node itu sendiri mengetuk tengah `roi`, bukan piksel yang cocok (WARN); butuh tangkapan layar (Android 11+); shadow mode memeriksa langkah warna di frame-nya sendiri selebar 192 px, jadi jumlah piksel yang nyaris di batas bisa berbeda dari run otomatis. Definisi yang rusak diimpor sebagai langkah *tanya pengguna* dengan alasannya di laporan.
  - Aksi yang didukung: Click, LongPress, Swipe dengan titik akhir tetap (`begin_offset`/`end_offset` dipakai seperti di MaaFramework; `target_offset` pada Swipe diabaikan dengan WARN; offset yang mendorong titik keluar layar dijepit ke tepi layar dengan WARN), MultiSwipe, tombol 3 HOME / 4 BACK / 187 APP_SWITCH (recents) / 83 NOTIFICATION (membuka panel notifikasi, tidak men-toggle), InputText, StartApp, StopTask, DoNothing.
  - MultiSwipe menjadi satu gestur aksesibilitas dengan hingga 10 goresan lurus, masing-masing dengan `begin`/`end` sendiri (titik akhir wajib tetap), `begin_offset`/`end_offset`, `duration`, dan jeda `starting`; goresan tanpa `starting` berjalan bersamaan, seperti di MaaFramework. Batasannya: semuanya harus selesai dalam 10 detik; `end_hold` diabaikan (WARN; jari terangkat di akhir goresan); `only_hover`, daftar `end` multi-titik, dan lebih dari 10 goresan tidak didukung; goresan dijalankan oleh sistem, jadi waktu dan kecepatan nyata bisa sedikit berbeda dari input ADB/MaaTouch MaaFramework, dan kecepatan goresan konstan sepanjang garisnya.
  - Yang tidak didukung: ColorMatch dengan metode selain 4/40/6, pengenal neural network, pengenal/aksi Custom, StopApp (butuh root), kode tombol lain (volume, power, enter, huruf… tidak bisa diinjeksi lewat aksesibilitas; tidak ada kode tombol untuk quick settings), dan banyak field penyetelan. Node-node ini diimpor sebagai langkah *tanya pengguna* yang ditandai jelas dan dicantumkan di laporan impor, tidak pernah dibuang diam-diam.
  - Paket resource MaaEnd/MAA yang nyata bergantung pada kode kustom dan akan terimpor dengan banyak langkah unsupported. Belum ada yang diuji di perangkat.
- Di Android 8–10 (tanpa tangkapan layar), langkah keyframe tidak bisa dikenali saat run langsung, dan penantian "frame stable" diganti dengan "tidak ada indikator loading".
- Runner otomatis masih baru dan belum diverifikasi di perangkat. Runner hanya beraksi di aplikasi yang ada di allowlist; ia berhenti saat jeda, kill switch, batas langkah, atau watchdog, dan melakukan eskalasi alih-alih menebak.
- Restore backup bekerja per storyboard utuh: merge memilih salinan yang lebih baru per id dan tidak menggabungkan langkah satu per satu. Jika passphrase hilang, token harus di-pairing ulang.
- Unduhan paket lewat `http://` diizinkan tetapi ditandai tidak terenkripsi. Sertakan SHA-256 yang diharapkan saat memasang dari URL.
- Tangkapan layar daemon berupa JPEG tunggal sesuai permintaan (lebar maks. 720 px, satu per detik, hanya Android 11+). Frame tidak di-stream. Deteksi kata sandi bergantung pada aplikasi yang menandai kolomnya sebagai kolom kata sandi di aksesibilitas, jadi papan PIN yang digambar sendiri atau kata sandi yang tampil sebagai teks biasa **tidak** terdeteksi. Overlay milik Muse Bridge bisa ikut terlihat di gambar. Pohon layout yang sangat besar (> 2400 node) dianggap "mungkin berisi kata sandi" dan ditolak.
- Wait keyframe dari daemon butuh id storyboard dan id langkah, serta Android 11+. Sama seperti run otomatis, pencocokan dilakukan pada frame yang diperkecil (360 px, dinilai pada 192 px), jadi keyframe yang sangat kecil bisa mendapat skor lebih rendah daripada di sandbox.
- Replay memeriksa kondisi teks dan aturan teks langkah berisiko hanya untuk langkah yang diajarkan setelah fitur teks rekaman ada. Rekaman lama, langkah keyframe yang ditandai manual, dan langkah impor tidak punya teks rekaman: replay menandainya NOT CHECKED dan teksnya hanya diperiksa saat run langsung. Teks rekaman dibatasi (40 teks berbeda × 80 karakter per sisi), jadi teks di bagian bawah daftar panjang atau lewat 80 karakter bisa hilang dan membuat pemeriksaan gagal padahal saat run langsung lolos. Teks di tampilan yang digambar sendiri (game, kanvas) tidak ada di aksesibilitas dan tidak pernah direkam. Teks "sesudah" dilewati bila langkah keluar dari aplikasi di allowlist. Paket share selalu membuang teks rekaman; backup menyimpannya.
- Teach mode memakai wilayah persegi tetap di sekitar sentuhan. Perhalus setelahnya dengan "Re-mark region".
- Bahasa Indonesia mencakup semua layar, dialog, toast, dan overlay, tetapi bagian berikut sengaja tetap berbahasa Inggris:
  - **Diagnostik engine**: deskripsi aksi dan kondisi (`tap (0.500, 0.400)`, `text "Done" visible`), ringkasan pencocokan dan putusannya (`ACT` / `CANDIDATE`, alasan keputusan), baris cek teks saat replay, masalah dari verifikator paket, alasan pemblokiran, baris laporan impor, serta pesan galat yang diteruskan dari Android atau jaringan.
  - **Panel Log di dasbor** dan semua yang dikirim ke daemon (balasan protokol, hasil jalan otomatis). Dengan begitu laporan bug dan agen tetap memakai satu bahasa.
  - **Data tersimpan**: nama langkah, catatan riwayat versi, dan metadata paket tetap dalam bahasa saat dibuat. Nama langkah hasil ajar dibuat dalam bahasa yang aktif saat mengajar.
  - **Istilah teknis yang sengaja dipertahankan**: daemon, storyboard, keyframe, overlay, backup, allowlist, token, sandbox, replay, shadow, nama tingkat risiko (`navigation` / `normal` / `risky`), dan jenis edge graph (`next` / `interrupt` / `on_error`). Perintah shell di halaman ADB juga tidak diubah.
  - **Bagian yang mengikuti bahasa sistem**: deskripsi layanan aksesibilitas di Pengaturan Android dan nama kanal notifikasi mengikuti bahasa sistem ponsel (resource Inggris atau Indonesia), bukan pengaturan di aplikasi.
  - Teks bahasa Indonesia belum dicek di perangkat nyata. Kalimat panjang bisa terpotong ke baris berikutnya dengan cara yang berbeda.
- Token pairing dienkripsi saat disimpan dengan kunci AES-GCM dari Android Keystore. Ini hanya melindungi salinan yang tersimpan di ponsel ini. Enkripsi ini tidak mengamankan jaringan (TLS tetap belum ada, lihat di atas), dan tidak melindungi dari apa pun yang bisa menjalankan kode sebagai aplikasi ini di ponsel yang tidak terkunci. Jika kunci Keystore hilang atau tidak valid lagi, dasbor menampilkan *Pairing token: needs re-entry* dan Anda perlu mengetik ulang token. Token teks biasa dari versi lama dienkripsi saat pertama kali dibaca. Jika Keystore tidak bisa dipakai, token dianggap belum diisi; token tidak pernah disimpan sebagai teks biasa. Belum diverifikasi di perangkat nyata.

## Lisensi

MIT, © 2026 AtuyNee. Lihat [LICENSE](LICENSE).
