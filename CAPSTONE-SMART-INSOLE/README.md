# Smart Insole Kotlin

Aplikasi HP Android native, BLE langsung ke smart insole kiri/kanan.
Kotlin + Jetpack Compose + coroutines + TensorFlow Lite. Tidak memerlukan
project Flutter CAPSTONE atau server AWS.

Desain cerah-biru mengikuti aplikasi laptop: heatmap bilateral, grafik kanal,
dua kalibrasi, rekaman dan CNN setelah Stop. Teks teknis berada di detail.

```powershell
cd android
.\gradlew.bat testDebugUnitTest assembleDebug
.\gradlew.bat installDebug
```

JDK17/21, Android SDK36. APK: android/app/build/outputs/apk/debug/app-debug.apk.

Panduan terbaru: [LIVE_SENSOR_GUIDE.md](android/LIVE_SENSOR_GUIDE.md).
Desain: [DESIGN.md](android/DESIGN.md).

Kalibrasi tekanan BLE adalah titik nol respons firmware karena BLE belum
mengirim raw FDC. Model masih FUNCTIONAL_TEST_ONLY; belum model riset terlatih
untuk sensor kapasitif saat ini. Gunakan dua kaki valid dan sinkron untuk CNN,
atau satu kaki untuk rekaman engineering. File lama tidak dihapus.
