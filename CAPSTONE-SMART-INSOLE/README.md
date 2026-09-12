# Smart Insole — Kotlin

Versi Android native dari aplikasi Smart Insole. Project Flutter asli tetap berada di
`C:\Users\ROZAN\source\repos\CAPSTONE` dan tidak diperlukan untuk membangun project ini.

## Stack

- Kotlin dan Jetpack Compose Material 3
- ViewModel, StateFlow, dan Coroutines
- OkHttp WebSocket
- Preferences DataStore

## Menjalankan

Buka folder `android` di Android Studio, atau gunakan PowerShell:

```powershell
cd C:\Users\ROZAN\source\repos\CAPSTONEKOTLIN\CAPSTONE-SMART-INSOLE\android
.\gradlew.bat assembleDebug
```

APK dihasilkan di `app\build\outputs\apk\debug\app-debug.apk`.

Untuk memasang ke emulator yang sudah aktif:

```powershell
.\gradlew.bat installDebug
```

## Verifikasi

```powershell
.\gradlew.bat testDebugUnitTest assembleDebug
```

## Sumber data

Endpoint default masih `ws://YOUR_AWS_ENDPOINT/ws`. Selama placeholder itu belum diganti,
aplikasi menjalankan demo stream lokal. Ubah `GaitStreamRepository.DEFAULT_ENDPOINT` saat
endpoint sesungguhnya tersedia.
