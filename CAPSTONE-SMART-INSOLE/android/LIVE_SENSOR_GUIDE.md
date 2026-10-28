# Aplikasi HP: alur terbaru

## Penggunaan

Aplikasi Android native Kotlin/Compose, terhubung langsung ke dua ESP melalui
BLE. Tidak memakai WebSocket AWS atau data demo di layar utama. Berikan izin
Bluetooth saat diminta, nyalakan Bluetooth, dan gunakan mode BLE pada insole.
Pencarian, pemantauan kanal, usia paket dan sinkronisasi berjalan otomatis.

Empat tab: **Sensor**, **Kalibrasi**, **Rekam**, **Hasil**.

1. Sensor menampilkan kedua heatmap dan grafik kanal. Satu insole bisa ditampilkan
   dan direkam; analisis bilateral tetap memerlukan kedua kaki.
2. Kalibrasi tekanan: tanpa beban selama 10 detik. Kalibrasi IMU: diam 3 detik.
3. Rekam: isi ID subjek, pilih aktivitas, Mulai rekam, lalu **Stop & analisis**.
4. CSV ditutup dulu, kemudian CNN membaca jendela berjalan valid dari file.
5. Hasil menampilkan ringkasan dan timeline; ekspor ZIP membawa data asli,
   metadata kalibrasi dan semua folder hasil analisis. Riwayat membaca folder
   dataset perangkat, sehingga sesi tetap ditemukan setelah aplikasi dibuka ulang.

ID sesi dibuat otomatis. CSV menyimpan activity_label terpisah; ground_truth_label kosong kecuali label peneliti NORMAL/ABNORMAL diberikan. Label aktivitas bukan ground truth NORMAL/ABNORMAL;
hasil CNN tidak dipakai sebagai ground truth. Rekaman lama tetap tersimpan.
Sesi lama tanpa status complete hanya bisa diekspor, bukan dianggap tervalidasi.
App menjaga layar menyala saat rekaman. Tetap gunakan di foreground; tidak
ditambahkan foreground service background dalam revisi ini. Jika Android
menghentikan proses, metadata recording/interrupted/error menandai sesi parsial.

## Kalibrasi dan tampilan

BLE v1 mengirim respons firmware 8 kanal dan IMU, **bukan raw FDC**. Karena itu
kalibrasi tekanan HP adalah tare (median respons firmware), bukan baseline
raw yang tersedia pada UDP laptop. Respons firmware sudah di-clamp; informasi
negatif yang hilang tidak bisa dipulihkan. Tidak ada kalibrasi kg/kPa.
Ambang stabilitas std <= max(5 counts, 2% baseline); minimal 70% sampel 30Hz.
Operator harus memastikan tidak ada beban; beban konstan tidak terdeteksi hanya
dari kestabilan. Warning amplitudo tidak dikirim BLE.

Kalibrasi IMU mengurangi bias gyro; akselerasi termasuk gravitasi tidak di-zero.
Pemeriksaan diam mengasumsikan ACC_RANGE=0x03, 16384 counts/g. Gerakan/stream
terputus/invalid menggagalkan kalibrasi; profil lama hanya diganti setelah
pengambilan baru berhasil. Disconnect, device berubah atau timestamp mundur
menonaktifkan profil. Profil tidak dipulihkan dari cache lama pada boot app.
Perubahan kalibrasi dikunci selama rekaman/penyimpanan/analisis.

Diproses = tare jika tersedia + median3 + EMA tau0.06s. Respons ESP = angka
asli firmware. Filter mempengaruhi grafik dan kolom turunan saja. Filter
menambah delay dan belum divalidasi pada gait nyata. Heatmap kiri/kanan memakai
skala sama 0..1200 counts, tidak auto-scale per kaki. Grafik 10s, maksimal 320
point/foot; Jeda menghentikan gambar grafik saja, penerimaan/rekaman tetap jalan.
Nilai stale/kanal invalid tampil kosong, bukan nol seolah data fisik.

## Kontrak data

30Hz; 8 respons + 6 IMU per kaki, 60x28 per jendela, stride15. Urutan listrik
A CH0..3 lalu B CH0..3 tetap; mapping fisik ada pada SensorLayout.kt. Tidak ada
sensor toe terpisah yang dikarang. Kanonik IMU accelXYZ/gyroXYZ; decoder
mengoreksi wire firmware FDC yang gyro dahulu. Raw signed counts dipertahankan.

received_packets.csv mempertahankan respons asli, IMU, timestamp dan identitas,
ditambah sensor_valid_mask, cal1..8, filtered1..8, corrected_ax..gz,
pressure_calibrated, imu_calibrated, calibration_epoch. Kolom cal kosong bila
profil tekanan tidak tersedia. Reboot/koneksi baru membuat segmen/epoch baru.
Metadata menyimpan profil awal, basis respons (bukan raw), unit dan status.
synchronized_frames.csv tetap memuat frame bilateral beserta flag valid,
interpolasi dan waktu bersama. Frame asli tidak diubah kalibrasi tampilan.

Penulisan packet/frame ditunggu melalui mutex recorder, tidak di-drop diam-diam
oleh shared display flow. Kegagalan disk menghentikan rekaman dan menandai error
jika media masih dapat ditulis. Flush berkala/close bukan fsync atau jaminan
tahan mati listrik. Penutupan normal tidak menjamin nol loss BLE.

## CNN setelah stop

Tidak ada inference di loop penerimaan. Setelah recorder menutup semua file,
worker IO membaca synchronized_frames.csv dengan parser CSV quoted, memeriksa
kedua sisi valid dan semua 28 kanal termasuk IMU. Gate berjalan diterapkan
ulang pada respons asli. Gap >50ms/invalid mereset window agar segmen tidak
digabung. Tidak ada pengisian IMU hilang memakai nilai mean model.

60 frame berjalan per jendela, stride15. Model legacy tetap tensor200 melalui
adapter60to200 dan normalisasi lama. Belum retrained native30Hz/kapasitif;
purpose FUNCTIONAL_TEST_ONLY. Kalibrasi/filter host baru tidak masuk input
model legacy. Tidak cukup berjalan/satu kaki menghasilkan Data belum cukup,
bukan NORMAL. Ringkasan = rata-rata P(abnormal) semua jendela valid, threshold
metadata. Angka belum dikalibrasi sebagai probabilitas klinis.

analysis-<id>/predictions.csv dan result.json disimpan di folder dataset, tanpa
menimpa hasil lama. Folder gagal ditandai INCOMPLETE.txt. Detail layar hanya
30 jendela pertama, seluruh hasil tersedia pada file. Riwayat UI 100 folder
terbaru. Hasil sesi panjang masih disimpan di RAM: ganti ke paging/streaming
jika durasi eksperimen melampaui kapasitas perangkat.

## Build dan tes

Gunakan JDK17/21 (Gradle8.14), Android SDK36, minSdk26.

```powershell
.\gradlew.bat testDebugUnitTest assembleDebug assembleDebugAndroidTest
adb install -r app\build\outputs\apk\debug\app-debug.apk
adb install -r app\build\outputs\apk\androidTest\debug\app-debug-androidTest.apk
adb shell am instrument -w com.example.smart_insole_gait_app.test/com.example.smart_insole_gait_app.PipelineInstrumentation
```

Instrumentation membuat dataset sintetis unik, menjalankan TFLite asli,
memeriksa file hasil, membersihkan folder uji itu saja, dan opsional mengambil screenshot
empat tab ke external-files/ui-qa. Izin BLE diperlukan untuk pemeriksaan UI.
Ini pengujian pipeline, bukan bukti akurasi atau pengujian insole fisik.
Backup file yang diganti ada di local-backups/before-mobile-web-parity.

Untuk screenshot opsional pada emulator sehat, tambahkan -e screenshots true pada adb shell am instrument. Pada verifikasi revisi ini cold boot emulator terhalang disk tidak cukup; navigasi/screenshot empat layar belum terverifikasi penuh. Build dan 19 tes unit lolos; jalur recorder CSV ke TFLite asli sudah lolos dengan 14 jendela sintetis.
