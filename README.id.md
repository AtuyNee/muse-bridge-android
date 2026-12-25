# Muse Bridge (Android)

<p align="center"><img src="docs/assets/readme/hero.png" alt="Plat logo Muse Bridge: ring bone terbuka di kanan, rel keluar lewat celahnya menuju tab tepi oranye, di atas plat tiket arang" width="720"></p>

[English](README.md)

Muse Bridge adalah aplikasi pendamping Android native yang menjembatani agen AI ("Muse")
yang berjalan di mesin lain ke ponsel Anda. Sesi kontrol ponsel jadi lebih cepat dan murah
karena ponsel mengirim data terstruktur yang ringkas, bukan tangkapan layar, dan Anda dapat
mengonfirmasi aksi dengan satu ketukan.

> **Status: 0.2.5, teruji di satu perangkat nyata, masih kasar.** Alur inti (tab tepi/rel,
> afirmasi, rekaman lini waktu, ajari/shadow/run, pairing daemon) sudah dijalankan di ponsel
> Xiaomi/MIUI (Android 13) sepanjang checkpoint 0.2.x; alur lain baru tercakup unit test.
> Belum "usable" ujung ke ujung — lihat "Belum ada" di bawah dan
> [docs/DEVICE-TESTING.md](docs/DEVICE-TESTING.md) untuk yang benar-benar terverifikasi.

## Seperti apa tampilannya

Screenshot perangkat di bawah berasal dari ponsel itu (dipotong agar status bar tidak ikut).
Oranye adalah satu-satunya aksen: aksi utama, atau hal yang
menunggu Anda. Label mikro mono adalah keadaan, bukan dekorasi.

### Penyiapan (sekali)

Pasang APK, lalu di **Setelan**: pilih bahasa, aktifkan layanan aksesibilitas (Android akan
bertanya; aplikasi tidak bisa mengaktifkan dirinya sendiri), izinkan app yang boleh dilihat
Muse, dan pasangkan daemon (host/port + token; token tersimpan terenkripsi). Home lalu
menampilkan satu ring kesiapan dan satu aksi utama — penyiapan tidak menghalangi sampai ia
benar-benar menghambat sesuatu.

<p align="center"><img src="docs/assets/readme/home-device.webp" alt="Screenshot perangkat (0.2.5): Home Tugas Lone Trail bertuliskan 'Needs your answer' dengan aksi oranye Resume automation, delapan pintu tugas bernomor, satu tugas terbaru, dan rel 01 Tasks / 02 Library / 03 Settings" width="280"></p>

*Home — screenshot perangkat, 0.2.5. Otomasi sedang dijeda dan menunggu jawaban Anda; tugas
terbaru adalah storyboard tes dari pengujian perangkat.*

### Tab tepi dan rel

Tab kecil berada di tepi layar di atas app yang sedang di depan. Ia tidak pernah mengambil
fokus keyboard dan tidak menutupi layar. Ketuk tab itu dan rel terbuka: Capture, Mark, Run,
Shadow, Messages, Hide 5 min, Finish. Headernya menyebut keadaan yang jujur (siap, merekam,
rekaman dijeda oleh otomasi, …). Seret tab ke tepi mana saja; tekan lama adalah menu lolos.

<p align="center"><img src="docs/assets/readme/rail-device.webp" alt="Screenshot perangkat (0.2.4): rel terbuka di atas Setelan Android dengan Capture, Mark, Run, Shadow, Messages, Hide 5 min dan Finish; tab di sini di tepi kiri dan bisa di tepi mana saja" width="320"></p>

*Rel di atas Setelan — screenshot perangkat, 0.2.4. Tab bisa di tepi mana saja.*

### Afirmasi: satu ketukan, rencana lokal

Saat Muse butuh keputusan, ia mengirim opsi siap yang masing-masing membawa rencana aksi
lokalnya, risiko, dan kedaluwarsa. Satu ketukan menjalankan rencana itu di ponsel saat itu
juga — tanpa menunggu agen berpikir lagi. Mengabaikan atau kehabisan waktu tidak menjalankan
apa pun. Tab lalu menampilkan strip hasil (Berjalan / Selesai / Dijawab / Tidak jalan /
Waktu habis).

<p align="center"><img src="docs/assets/readme/affirmation-device.webp" alt="Screenshot perangkat (0.2.1): kartu afirmasi bertanya 'Buka Bluetooth?' dengan pilihan oranye yang dapat dieksekusi, pilihan jawab-saja, dan Nanti saja" width="420"></p>

*Kartu afirmasi — screenshot perangkat, 0.2.1.*

### Rekaman dan lini waktu

Rekaman bersifat eksplisit dan berkelanjutan: hanya app yang diizinkan, celah (gap) di
tempat Anda keluar dari daftar izin atau menjeda, tidak pernah teks ketikan atau kata sandi.
Label membedakan *Merekam*, *Dijeda oleh Anda*, *Dijeda oleh otomasi* (dimulai saat otomasi
dijeda: ia menunggu dan tidak menangkap apa pun sampai Anda melanjutkan otomasi), dan
*Aksesibilitas dimulai ulang*. Sesudahnya, tinjau lini waktu, pilih rentang, lalu jadikan
tugas, opsi ulangi lokal, atau batch untuk Muse.

<p align="center"><img src="docs/assets/readme/timeline-device.webp" alt="Screenshot perangkat: tinjauan lini waktu rekaman Setelan 14 kejadian dengan Make task, Make repeat option, Send to Muse, dan kejadian layout, layar, scroll, dan ketuk yang dikelompokkan" width="320"></p>

*Tinjauan lini waktu — screenshot perangkat (status bar dipotong).*

### Shadow dan Run

**Shadow** memeriksa tugas yang diajarkan terhadap layar langsung dan tidak mengetuk apa
pun: ia melaporkan *Would act* / *Would wait* beserta skor kecocokan (0,89 ACT di atas
berarti langkah itu cukup cocok untuk bertindak). **Run** menjalankan langkah yang sama
sungguhan, memeriksa ulang syarat sebelum setiap aksi dan berhenti bertanya saat layar
tidak cocok.

<p align="center"><img src="docs/assets/readme/shadow-device.webp" alt="Screenshot perangkat (0.2.3): panel mode Shadow yang menyatakan tidak mengetuk apa pun, langkah would-run dengan skor kecocokan ACT, Check screen dan Cancel" width="520"></p>

*Cek Shadow — screenshot perangkat, 0.2.3. Tidak ada yang diketuk.*

### Diagnosis

Setelan menyimpan diagnosis aksesibilitas: sambung/putus beserta dugaan penyebabnya (80
transisi terakhir, tersimpan melewati restart), dengan **Salin laporan** dan **Hapus** di
atas pratinjau singkat yang bisa diperluas. Tanpa isi layar, teks ketikan, atau nama app
lain. Daemon melihat ringkasan yang sama di `status.a11y_diag` (konsol: `diag`).

<details>
<summary>Catatan rilis (0.2.5 dan checkpoint sebelumnya)</summary>

## 0.2.5: label rekaman yang jujur, aksi diagnosis, branding

- **Label rekaman berkata jujur.** Rekaman yang dimulai (atau dibiarkan berjalan) saat
  otomasi dijeda kini terbaca *Dijeda oleh otomasi — tidak menangkap* di Home, Lini waktu,
  header rel, notifikasi, dan `status` daemon (`recording_reason: "automation_paused"`,
  keadaan wire tidak berubah), dengan aksi **Lanjutkan otomasi** yang jelas. *Dijeda oleh
  Anda*, *Aksesibilitas dimulai ulang*, *Menghentikan*, dan *Berhenti* dibedakan; otomasi
  tidak pernah dilanjutkan otomatis.
- **Aksi diagnosis mudah dijangkau.** Salin laporan / Hapus berada di atas teks laporan,
  yang mulai sebagai pratinjau singkat (bisa diperluas), dan penyegaran tidak pernah
  menghancurkan seleksi teks.
- **Branding.** Marka Lone Trail asli (ring + rel + tab tepi oranye) sebagai ikon launcher
  adaptif dan monokrom serta siluet notifikasi; sumber brand di
  [docs/assets/brand](docs/assets/brand/README.md), panduan visual di atas.

## 0.2.4: aksesibilitas yang dimulai ulang

Sebagian ponsel melepas lalu menyambungkan lagi layanan aksesibilitas sesaat padahal layanannya
tetap aktif (MIUI, dan Android sendiri selama alat seperti `uiautomator dump` tersambung).

- **Rekaman bertahan saat restart singkat.** Rekaman dijeda dengan celah yang terlihat (*aksesibilitas dimulai ulang*) dan lanjut sendiri bila layanan kembali dalam 90 dtk. Rekaman tetap langsung berhenti bila Anda mematikan layanan, saat berhenti darurat, saat batas 10 menit, atau bila layanan pergi lebih lama. Rekaman yang terputus karena app dimatikan tampil berhenti (*proses berakhir*), tidak pernah seolah masih berjalan. Teks ketikan dan kata sandi tetap tidak pernah direkam.
- **Rel: tidak ada alat yang hilang.** Ambil layar, Tandai, Jalankan, dan Bayangan muat semua di rel. Di layar pendek (lanskap) alat yang kurang mendesak ada di balik **Lainnya (n)**, yang membukanya. Pesan, Sembunyikan 5 mnt, dan Selesai selalu terlihat di bawah, dan kartu panjang bisa digulir alih-alih mendorong tombol keluar layar.
- **Nyalakan lagi dengan satu ketukan.** Saat layanan mati, tombol perbaikan di Beranda membuka halaman aksesibilitas Muse Bridge sendiri bila Android mengizinkan, jika tidak daftar aksesibilitas. App tidak bisa menyalakan layanannya sendiri. Setelah paksa berhenti, Beranda menyebutkan bahwa itulah yang mematikannya.
- **Diagnosis aksesibilitas** (Pengaturan): sambung, putus, dan dugaan penyebabnya, tersimpan melewati restart (80 transisi terakhir), dengan **Salin laporan** dan **Hapus**. Tidak pernah berisi isi layar, teks ketikan, atau nama app lain. Daemon menerima ringkasan yang sama di `status.a11y_diag` (konsol: `diag`).

## 0.2.1: hasil setelah memilih

Sebelum 0.2.1, mengetuk pilihan yang bisa dijalankan menutup rel, dan pegangan tepi bisa langsung
hilang bila tidak ada hal lain yang tertunda, tanpa tanda apa yang terjadi. Sekarang, setelah
pilihan apa pun:

- Rel tertutup. Tab melebar menjadi strip hasil kecil berisi glyph, satu kata status singkat, dan label pilihan.
  - **◌ Berjalan…** selama rencananya masih berjalan (tidak pernah centang sebelum selesai).
  - **✓ Selesai** bila rencananya benar-benar berjalan sampai akhir.
  - **↩ Dijawab** untuk pilihan yang hanya jawaban (tidak ada yang dijalankan di ponsel).
  - **✕ Tidak jalan** bila pilihan ditolak (kedaluwarsa, berhenti darurat, pilihan tidak valid) atau rencananya gagal, diblokir, dijeda, kedaluwarsa, atau dibatalkan.
- Strip bertahan sekitar 8 dtk (12 dtk untuk kegagalan). Setelah itu pegangan hilang bila tidak ada sesi, rekaman, opsi, atau pesan belum dibaca; bila masih ada, pegangan kembali ke tab biasa.
- **Ketuk** strip untuk membuka rel. Rel menampilkan kalimat hasil lengkap, hingga tiga hasil sebelumnya, **Tutup hasil**, dan seperti biasa **Sembunyikan 5 mnt** serta **Selesai**.
- **Selesai** dan **Sembunyikan** selalu menang. Hasil dari sebelum Selesai tidak pernah memunculkan pegangan lagi, walau rencananya baru selesai belakangan.
- Saat keyboard terbuka, tab tetap glyph 40dp (tanpa strip). Tab tetap tidak bisa difokus dan tanpa input teks. Di atas Muse Bridge sendiri dan UI sistem, pegangan tetap tersembunyi seperti sebelumnya.
- Notifikasi pegangan hanya dipasang selama rencana masih **berjalan**, bukan untuk hasil singkat yang sudah selesai.
- Pilihan yang bisa dicoba lagi (dijeda, app tidak diizinkan, layar berubah) tetap menampilkan catatan di kartu opsi seperti sebelumnya.
- **Waktu habis.** Opsi siap yang bisa dijalankan (dari perintah daemon `options`, pesan Muse dengan opsi yang bisa dijalankan, atau `affirm` versi lama) yang kedaluwarsa tanpa diketuk **tidak menjalankan apa pun**. Strip lalu menampilkan **✕ Waktu habis** sekitar 12 dtk. Pertanyaan yang hanya jawaban, opsi yang Anda tolak dengan *Nanti saja*, dan opsi ulang lokal kedaluwarsa tanpa tanda. Opsi yang datang sebelum **Selesai** atau berhenti darurat tidak pernah memunculkan pegangan lagi saat kedaluwarsa belakangan. Pilihan yang sedang berjalan tidak pernah dilaporkan sebagai waktu habis.
- **Selesai perlu dua ketukan.** Di rel, ketukan pertama pada **Selesai** mengubahnya menjadi **Ketuk lagi untuk selesai**, dan ketukan kedua dalam 3 dtk mengakhiri sesi. Ketukan dalam 0,4 dtk pertama setelah rel terbuka diabaikan. Jadi ketukan nyasar di samping tab tidak bisa mengakhiri sesi.
- **Seret lebih aman.** Selama diseret, tab tetap di dalam layar (di bawah bilah status, di atas area gestur dan keyboard). Melepas di mana pun, bahkan di sisi layar seberang, membuatnya menempel ke tepi terdekat dan posisinya disimpan. Bila sistem membatalkan sentuhan di tengah seretan, tab tetap menempel dan disimpan. Timer tekan lama yang terlambat tidak membuka menu darurat di tengah seretan. Menyeret menutup rel atau menu yang terbuka lebih dulu. Bila strip hasil habis waktunya di tengah seretan, tab tidak dilepas sampai jari diangkat.
- **Formulir pairing.** Di Pengaturan, setiap kolom punya label yang terlihat di atasnya, bukan hanya petunjuk. **Label perangkat (bukan rahasia)** ada sebelum **Token pairing (rahasia)**, yang diberi jarak di bawahnya. Token selalu disamarkan, tidak pernah ditawarkan ke isi otomatis, dan tidak dipelajari keyboard. Label dibatasi 40 karakter. **Simpan pengaturan** menolak label yang berisi token atau tampak seperti token (string hex atau gaya base64 yang panjang): kolom label dikembalikan dan ada pesan. Nilai token tidak pernah dicatat atau ditampilkan.

## Checkpoint desain ulang 0.2.0 (apa yang berubah)

- **Tampilan Lone Trail**: permukaan arang gelap, teks warna tulang, satu aksen oranye, garis 1dp dan sudut 1–2dp. Motifnya: rel, cincin, pelat tiket, perforasi, dan potongan. Huruf mono hanya untuk label kecil berhuruf kapital. Overlay memakai permukaan arang yang hampir pekat dengan tepi terang, jadi tetap terbaca di atas app terang maupun gelap. Hanya bahasa desainnya yang dipakai; tidak ada aset atau gambar pihak ketiga.
- **Beranda tugas yang ramping** (`MainActivity`): satu kata kesiapan, paling banyak satu penghalang pengaturan beserta tombol perbaikannya, pekerjaan saat ini, tepat satu aksi utama, pintu tugas (Rekam layar, Buat langkah, Ajari Muse, Coba tanpa mengetuk, Jalankan, Pesan, Pustaka, Pengaturan), dan tugas terbaru dengan **Jalankan / Tinjau**. Rel bawahnya **01 Tugas · 02 Pustaka · 03 Pengaturan**.
  - **Pengaturan** berisi bahasa, koneksi daemon, keamanan, opt-in rekaman, daftar persiapan, status kanal langsung (dibaca ulang tiap 2 dtk selama layar terlihat, jadi tidak pernah basi), ADB, dan Backup.
  - **Pustaka** berisi storyboard, rekaman, paket, berbagi, opsi ulang lokal, dan semua alat lama (layout viewer, allowlist, chat, uji afirmasi). Tidak ada yang dihapus; semuanya hanya dipindah dari beranda.
- **Pegangan tepi** menggantikan dock sesi selebar layar.
  - Tab 40×72dp ada di tepi kanan secara bawaan. Seret untuk memindahkannya; tab menempel ke sisi terdekat dan menjauh dari area gestur bawah serta dari keyboard.
  - Tab menampilkan simbol (siap / opsi / merekam / dijeda / tidak diizinkan / tidak stabil) dan lencana. Item baru hanya membuat tab berdenyut; tidak ada yang terbuka sendiri.
  - **Ketuk** untuk membuka rel ringkas: paling banyak 3 opsi siap, lalu aksi sesuai konteks. **Sembunyikan 5 mnt** dan **Selesai** selalu ada. **Tekan lama** untuk membuka menu darurat singkat (jeda/lanjutkan, Sembunyikan, Selesai). Rel menutup sendiri setelah aksi atau 6–12 dtk tanpa sentuhan.
  - Pegangan mengikuti app yang sedang di depan. Di app yang diizinkan, pegangan menawarkan aksi. Di app yang tidak diizinkan, pegangan meredup dan menawarkan **Izinkan app ini**, ditambah jeda/berhenti bila rekaman sedang berjalan. Di atas Muse Bridge sendiri dan di atas UI sistem, pegangan disembunyikan.
  - Notifikasi berkelanjutan memberi jalan keluar yang sama dari sistem: Tampilkan / Sembunyikan 5 mnt / Selesai / Berhenti darurat.
  - Jendela overlay **tidak pernah bisa difokus** dan tidak pernah berisi kolom teks (`OverlayPolicyTest` memeriksa kode sumbernya). Mengetik pesan sekarang dilakukan di **ComposeActivity**, layar biasa dengan task sendiri, jadi menutupnya mengembalikan Anda ke app sebelumnya.
  - Saat aksesibilitas tersambung ulang, pegangan selalu dibuat baru dalam keadaan tertutup, jadi tidak pernah ada duplikat. Setelah Tandai/Simpan, menulis pesan, atau melanjutkan, aplikasi mencoba menampilkan pegangan tiga kali (0,25 / 0,9 / 2,2 dtk) dan mencatat ke log bila pegangan tetap tidak muncul.
- **Opsi siap (afirmasi dulu)**: Muse bisa mengirim pertanyaan yang pilihannya membawa **rencana aksi yang sudah dihitung**, tingkat risiko, batas waktu, dan **kondisi layar** (paket app + satu teks yang terlihat).
  - Satu ketukan di ponsel memeriksa ulang batas waktu, berhenti darurat, jeda, aksesibilitas, allowlist, dan kondisi layar, lalu menjalankan rencananya secara lokal tanpa inferensi Muse baru. Rencana berhenti di langkah pertama yang gagal. Habis waktu atau "Nanti saja" berarti tidak ada yang berjalan. Pilihan berisiko, akun, dan pembayaran harus ditekan lama.
  - Hasilnya (`executed` / `failed` / `blocked` / …) dikirim kembali ke Muse bersama balasan.
  - Perintah `affirm` lama sekarang muncul sebagai opsi siap di pegangan (hanya lencana). Panel overlay tetap ada sebagai cadangan bila aksesibilitas mati, dan tetap menjadi persetujuan eksplisit untuk pemasangan dan run dari daemon.
- **Rekaman lini waktu** (irisan vertikal yang nyata tetapi terbatas): mulai / jeda / lanjutkan / hentikan dari layar Lini waktu atau dari pegangan.
  - Hanya app yang diizinkan yang direkam. Muse Bridge sendiri, UI sistem, dan keyboard dibuang; app lain dan masa jeda menjadi **celah**.
  - Yang direkam: ketukan (dengan label yang terlihat dan batasnya), gulir yang digabung, perubahan layar, dan catatan bahwa sebuah kolom diisi. Kata sandi dan teks yang diketik tidak pernah direkam.
  - Snapshot layout di-debounce (500 ms) dan dideduplikasi.
  - **Keyframe** opsional dan mati secara bawaan: paling banyak satu per 1,5 dtk, dideduplikasi dengan hash perseptual, 120 per rekaman, disimpan privat di app, dan tidak pernah diambil saat ada kolom kata sandi di layar.
  - Setiap rekaman berhenti sendiri setelah 10 menit atau 2000 kejadian, dan dihapus setelah 7 hari.
  - Di **tinjauan**, Anda bisa memilih rentang lalu:
    - **Jadikan tugas**: storyboard yang hanya ketukan dengan teks terlihat dan batasnya yang bisa bertindak, dan hanya saat teks itu terlihat; sisanya menjadi placeholder *jangan ketuk*.
    - **Buat opsi ulang**: opsi siap lokal yang muncul saat layar awal rekaman tampil lagi.
    - **Kirim ke Muse**: kotak keluar yang persisten. Sebuah batch dianggap sampai hanya setelah daemon mengonfirmasi sudah menyimpannya. Frame hanya dikirim dengan opt-in terpisah.
- **Kapan Muse memakai token**: hanya saat proses Muse membaca sesuatu yang Anda kirim (pesan, batch rekaman) dan saat menjawab. Rekaman, tinjauan, konversi, antrean, opsi siap, pencocokan, dan run lokal semuanya terjadi di ponsel dan tidak memakai token.

</details>

## Kanal

| Kanal | Fungsi |
|---|---|
| **Layout native** | AccessibilityService mengubah pohon tampilan di layar menjadi JSON ringkas (teks, content description, batas ternormalisasi, clickable/editable/scrollable, nama kelas). Isi kolom kata sandi **tidak pernah** dibaca. |
| **Visi storyboard** | Untuk layar kanvas, game, cloud-stream, atau video yang pohon layout-nya kosong. Anda menandai keyframe dengan poligon bebas (disimpan sebagai crop + mask + koordinat ternormalisasi, ditambah instruksi dan ambang keyakinan), lalu keyframe itu dicocokkan dengan frame langsung. |
| **Cadangan ADB** | Panduan Wireless debugging. Daemon ADB eksternal di mesin agen tetap menjadi jalur pemulihan. Aplikasi ini sendiri tidak pernah menjalankan ADB. |

## Fitur (bisa dijangkau dari Tugas, Pustaka, atau Pengaturan)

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

**Penandatanganan debug yang persisten (maintainer yang menguji di ponsel nyata).** Secara bawaan,
APK debug ditandatangani dengan `~/.android/debug.keystore` milik mesin build. Jika berkas itu tidak
disimpan (VM baru, container, runner CI), setiap lingkungan menandatangani dengan kunci berbeda, dan
Android menolak `adb install -r` di atas build yang sudah terpasang
(`INSTALL_FAILED_UPDATE_INCOMPATIBLE`); satu-satunya jalan keluar adalah uninstall, yang menghapus data
aplikasi. Agar tanda tangan debug tetap sama, arahkan build ke keystore di path absolut yang persisten
**di luar repo**:

```sh
export MUSE_BRIDGE_DEBUG_KEYSTORE=/path/di/luar/repo/muse-bridge-debug.keystore
# atau: ./gradlew -PmuseBridgeDebugKeystore=/path/... :app:assembleDebug
```

Override opsional (properti Gradle / variabel lingkungan, bawaannya nilai debug Android standar):
`museBridgeDebugStorePassword` / `MUSE_BRIDGE_DEBUG_STORE_PASSWORD` (`android`),
`museBridgeDebugKeyAlias` / `MUSE_BRIDGE_DEBUG_KEY_ALIAS` (`androiddebugkey`),
`museBridgeDebugKeyPassword` / `MUSE_BRIDGE_DEBUG_KEY_PASSWORD` (`android`). Properti Gradle
didahulukan daripada variabel lingkungan. Build tidak membuat keystore; jika path tidak ada,
penandatanganan gagal. Jika tidak diatur, bawaan AGP yang dipakai, sehingga CI dan kontributor tidak
perlu melakukan apa pun. Jangan pernah meng-commit keystore (`*.keystore` dan `*.jks` diabaikan git).

Spesifikasi: Kotlin, minSdk 26, compile/target SDK 36, paket `io.github.atuynee.musebridge`.
Dependensinya hanya AndroidX core-ktx (aplikasi) dan JUnit (tes). Tidak ada Compose, OkHttp, Room,
atau OpenCV; UI dibangun dari View terprogram dengan satu gaya datar "Web 1.0 anime" yang sama.

## Daemon

`server/bridge_daemon.py` hanya butuh pustaka standar Python 3.

```sh
python3 server/bridge_daemon.py gen-token                     # mencetak token acak
python3 server/bridge_daemon.py serve --host 127.0.0.1 --port 8765 --token change-me
```

**Pesan sesi:** pesan berjalan dua arah (ponsel ↔ daemon ↔ proses Muse; tanpa browser). Di ponsel, pesan muncul sebagai lencana di pegangan tepi dan dijawab di layar Pesan.

CLI daemon:

- `bridge_daemon.py msg "…" [--type question|data|choice] [--options a,b] [--wait]`
- `inbox [--wait N]`
- `ack <id>`

**Opsi siap (afirmasi dulu):**

```sh
python3 server/bridge_daemon.py options "Buka halaman Wi-Fi?" \
  --option "Buka=taptext:Settings;wait:text:Wi-Fi,4000;taptext:Wi-Fi" --option "Nanti saja" \
  --screen-package com.example.settings --screen-text Settings --timeout 120 --wait
```

`--option LABEL=PLANSPEC` bisa diulang, paling banyak 3 pilihan. Opsi yang bisa dijalankan wajib memakai `--screen-package`. `--risk risky|account|payment` membuat ponsel meminta tekan lama. Dengan `--wait`, balasannya memuat `result` dari run lokal.

**Batch rekaman:**

- `bridge_daemon.py timeline` menampilkan daftar batch yang dikirim ponsel.
- `timeline <batch>` mencetak satu batch.

Batch disimpan di `<state-dir>/timeline/` (mode 600) dan dideduplikasi berdasarkan id batch. Perintah ini juga bekerja saat `serve` tidak berjalan. Lihat docs/PROTOCOL.md §9–§10.

Di ponsel, isi host, port, dan token di Pengaturan, lalu tekan **Start bridge**. Cara menjangkau
daemon:

- **USB / Wireless debugging:** jalankan `adb reverse tcp:8765 tcp:8765` dan gunakan host `127.0.0.1` di ponsel.
- **LAN tepercaya:** `--host 0.0.0.0` dan alamat LAN PC, misalnya `192.0.2.10` (alamat contoh).
- **Dari tempat lain:** tunnel SSH atau VPN. Kanal ini terautentikasi tetapi **tidak terenkripsi**.

Kenapa sesi terasa lambat, dan opsi koneksi mana yang benar-benar membuatnya persisten (daemon outbound vs discovery mDNS vs ADB/Shizuku di dalam aplikasi): lihat [docs/CONNECTION.md](docs/CONNECTION.md).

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
| `POST_NOTIFICATIONS` | Notifikasi "bridge berjalan" dengan tombol STOP, dan notifikasi pegangan tepi (Tampilkan / Sembunyikan / Selesai / Berhenti darurat) |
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
- **Lokal lebih dulu:** storyboard, rekaman teach, dan rekaman lini waktu tetap di ponsel kecuali Anda mengirim, membagikan, atau mengekspornya. Rekaman lini waktu bersifat privat di app, tidak ikut backup, dan dihapus setelah 7 hari. Keyframe-nya hanya dikirim dengan opt-in terpisah.
- **Tanpa input di overlay:** jendela overlay tidak pernah bisa difokus dan tidak berisi kolom teks, jadi Back, gestur, dan keyboard selalu milik app di bawahnya.
- **Paket adalah data, bukan kode:** JSON dan gambar paket dibaca; file mirip kode dicantumkan lalu diabaikan. Setiap pemasangan dan setiap run yang diminta agen butuh persetujuan Anda.
- **Hanya contoh sintetis:** semua alamat, token, dan nama di repositori ini adalah contoh (`192.0.2.10`, `change-me`, `com.example.app`).

## Belum ada

- Baru terverifikasi di satu ponsel Xiaomi/MIUI (Android 13). Waktu gestur, perilaku overlay, dan batas laju tangkapan layar di ROM lain masih perlu diuji di perangkat. Daftar ujinya (berbahasa Inggris) ada di [docs/DEVICE-TESTING.md](docs/DEVICE-TESTING.md).
- **Desain ulang sudah dijalankan di ponsel itu** (seret/tempel tepi, strip hasil afirmasi, jeda/lanjut rekaman melewati restart aksesibilitas, alat rel), tetapi poligon freeform jari manusia, rel lanskap asli, ketahanan latar MIUI jangka panjang, dan beberapa alur backup/share/paket masih belum terverifikasi bersih.
  - Posisi pegangan dan ukuran rel mungkin perlu disetel di layar kecil dan mode lanskap.
  - Di beberapa ROM (MIUI/HyperOS), sinyal app di depan bisa terlambat, jadi pegangan bisa sesaat muncul di atas app yang salah.
- **Batas rekaman**:
  - Label hanya berasal dari aksesibilitas, jadi app game, kanvas, dan video merekam ketukan tanpa teks. Ketukan itu menjadi placeholder *jangan ketuk* dan tidak bisa diulang.
  - Gulir dan isian kolom dicatat tetapi tidak pernah diputar ulang.
  - Opsi ulang memutar ulang ketukan berdasarkan teks (`tunggu sampai terlihat → ketuk teks`) dan berhenti di teks pertama yang tidak ditemukan.
  - Keyframe butuh Android 11+.
  - Rekaman hanya dimulai atas persetujuan lokal: daemon tidak bisa memulainya.
  - Tipe event aksesibilitas yang dibutuhkan rekaman (ketuk, gulir, teks berubah, konten berubah) didaftarkan statis dan selalu aktif, karena mengubahnya saat rekaman mulai/berhenti membuat MIUI memulai ulang layanan. Di luar rekaman event itu langsung diabaikan, dan isi kolom yang bisa diedit/kata sandi tidak pernah dibaca. Biayanya nyata walau kecil: sistem tetap membangunkan app untuk event itu (IPC dan sedikit baterai) saat app lain mengubah layarnya.
- **Opsi siap**:
  - Kondisi layarnya berupa paket app ditambah satu teks yang terlihat, bukan pencocokan layar penuh.
  - Tanpa layanan aksesibilitas, `affirm` kembali memakai panel overlay lama yang tidak memeriksa kondisi layar (gerbang allowlist, jeda, dan batas waktu milik rencana itu tetap berlaku).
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
- Runner otomatis sudah menjalankan tugas ajar pendek di ponsel uji; run yang lebih panjang belum terverifikasi. Runner hanya beraksi di aplikasi yang ada di allowlist; ia berhenti saat jeda, kill switch, batas langkah, atau watchdog, dan melakukan eskalasi alih-alih menebak.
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
  - UI bahasa Indonesia sudah dipakai di ponsel uji; kalimat panjang masih bisa terpotong berbeda di layar lebih kecil.
- Token pairing dienkripsi saat disimpan dengan kunci AES-GCM dari Android Keystore. Ini hanya melindungi salinan yang tersimpan di ponsel ini. Enkripsi ini tidak mengamankan jaringan (TLS tetap belum ada, lihat di atas), dan tidak melindungi dari apa pun yang bisa menjalankan kode sebagai aplikasi ini di ponsel yang tidak terkunci. Jika kunci Keystore hilang atau tidak valid lagi, dasbor menampilkan *Pairing token: needs re-entry* dan Anda perlu mengetik ulang token. Token teks biasa dari versi lama dienkripsi saat pertama kali dibaca. Jika Keystore tidak bisa dipakai, token dianggap belum diisi; token tidak pernah disimpan sebagai teks biasa. Isian token ter-masking dan pairing Keystore terverifikasi di ponsel uji.

## Lisensi

MIT, © 2026 AtuyNee. Lihat [LICENSE](LICENSE).
