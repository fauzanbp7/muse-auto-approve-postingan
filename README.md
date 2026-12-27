# Muse Auto Approve Postingan

Aplikasi Android native (Kotlin) *open-source* untuk mengotomatiskan konfirmasi **Tinjau → Izinkan / Allow** pada **Meta Muse AI (`https://muse.ai`)** — termasuk tugas posting terjadwal maupun yang dikirim dari **WhatsApp** — agar postingan tidak pernah terlambat hanya karena menunggu klik persetujuan manual.

---

## Masalah yang Diselesaikan

Secara bawaan, setiap kali agen Muse AI hendak memposting konten (misalnya Reels / postingan Halaman Facebook), Muse menampilkan:
1. Tombol **`Tinjau`** / **`Review`**, lalu
2. Modal konfirmasi **`Izinkan` / `Tolak`** (`Allow` / `Deny`).

**Muse Auto Approve Postingan** memantau kartu persetujuan tersebut langsung di dalam WebView terisolasi dan mengklik alur 2 langkahnya secara otomatis di latar belakang, sambil tetap menjaga keamanan agar dialog pembayaran atau penghapusan akun tidak pernah disetujui sendiri.

---

## Fitur Utama

- **Auto-Approve & Auto-Tinjau 2 Langkah (`Tinjau → Izinkan / Allow → Posting`)**: Mendeteksi UI React/StyleX Muse (`display: contents`, nested `div[role="button"]`, Shadow DOM, iframe same-origin), mendukung Bahasa Indonesia & Inggris, dan mengklik otomatis dengan antrean *sequential* serta *retry*.
- **Filter Keamanan Cerdas**:
  - Memblokir dialog berbahaya seperti `konfirmasi pembayaran`, `bayar sekarang`, `selesaikan pembayaran`, `confirm payment`, `transfer dana`, `hapus akun`, dan `delete account`, lalu mengalihkannya ke tab **Keputusan** + notifikasi Android.
  - Mengabaikan teks di dalam bagian `Keterangan` / `Caption` pada postingan media sosial sehingga kata promo di dalam caption video tidak memicu blokir palsu.
- **Layanan Latar Depan (*Foreground Service*)**: Pemindaian tetap berjalan walau aplikasi berada di latar belakang, lengkap dengan tombol **Jeda / Lanjutkan** dan **Stop** pada notifikasi.
- **Multi-Akun Terisolasi**: Memakai `androidx.webkit` (`WebViewFeature.MULTI_PROFILE` + `ProfileStore`) agar tiap akun punya cookie dan sesi login sendiri. Pop-up OAuth (`auth.meta.com`, Facebook, Google, Cloudflare) terbuka di profil yang sama.
- **Inspeksi DOM Langsung + Salin Debug JSON**: Jika Meta mengubah teks tombol di Muse, pindai DOM langsung dari HP dan tambahkan label baru dalam 1 ketuk.
- **Simulator Bawaan**: Uji alur 2-langkah, antrean 3 kartu, dan blokir pembayaran tanpa menyentuh akun asli.
- **4 Tema & Tampilan Berbeda**: `Dark Slate`, `Midnight Violet`, `Kuning Sage`, dan `Light Clean`, dengan mode **Grid**, **List**, dan **Kompak**.
- **Ekspor / Impor JSON**: Cadangkan daftar akun dan aturan Auto-Approve langsung melalui *file picker* Android.

---

## Unduh & Pasang APK

1. Buka halaman **Releases** di repository ini (atau tab **Actions** → pilih run hijau terbaru → bagian **Artifacts** → unduh **`Muse-Auto-Approve-Postingan-APK`**).
2. Unduh file **`Muse-Auto-Approve-Postingan-v1.0.0.apk`** (ekstrak `.zip` jika diunduh dari Artifacts).
3. Pasang APK di HP Android Anda (izinkan *Install from Unknown Sources* bila diminta).

### Pengaturan Penting Setelah Pasang

1. Izinkan **Notifikasi** saat pertama kali membuka aplikasi.
2. Masuk ke tab **Setelan** → ketuk **⚡ Bebaskan dari Optimasi Baterai** agar Android tidak mematikan pemindaian di latar belakang.
3. Ketuk **+ Tambah Akun**, pilih **Muse AI (`https://muse.ai`)**, centang **Auto-Approve** & **Auto-Tinjau**, lalu login sekali.
4. Untuk mencoba dulu tanpa akun asli, ketuk **🧪 Simulator** di Beranda.

> **Tips:** Jika suatu saat Muse mengubah teks tombolnya, buka halaman akun → ketuk tombol **`DOM`** di kanan atas → tambahkan label baru atau salin **Debug JSON**.

---

## Build Sendiri (GitHub Actions / Lokal)

Repository ini sudah dilengkapi workflow [build-apk.yml](.github/workflows/build-apk.yml) yang otomatis menjalankan unit test Kotlin dan membangun `.apk` di setiap push ke `main` (serta otomatis menerbitkan GitHub Release setiap ada tag `v*`).

Verifikasi cepat struktur & logika JS secara lokal (tanpa perlu Android SDK):

```bash
node scripts/verify-android-project.js
```

---

## Privasi, Keamanan & Disclaimer

- Aplikasi ini berjalan **100% lokal di perangkat Android Anda** tanpa server pihak ketiga.
- Kata sandi akun Muse / Meta **tidak pernah diminta maupun disimpan** oleh aplikasi; login dilakukan langsung di WebView resmi.
- Proyek ini bersifat **independen / pihak ketiga** dan **tidak berafiliasi dengan Meta** maupun Muse Hub resmi.
- Gunakan fitur Auto-Approve secara bijak dan selalu periksa daftar **Kata Terlarang** di tab **Auto**.

## Lisensi

Dirilis di bawah lisensi [MIT](LICENSE).
