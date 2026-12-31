# RideMate

## Build the APK (free)
- **Command line (Windows):** `.\gradlew.bat assembleDebug`
- **Command line (macOS/Linux):** `./gradlew assembleDebug`
- **Android Studio:** Open this folder, wait for sync, connect phone (USB debugging on), press Run.
- **GitHub Actions:** Upload all files (including `.github`), open Actions > Build APK, then download `RideMate-apk` and install `app-debug.apk`.

## Features
- **Rider Mode:** Start/Stop GPS ride tracking, offline maps (save + manage/delete), odometer, petrol mileage, ride history, service reminder, battery optimization prompt, reset trip, and CSV export.
- **Viewer Mode (Mom's phone):** Toggle under **More > Switch to Viewer Mode (Mom)**. Shows live location on the map, speed, trip distance, **battery %**, **last seen**, **last fuel stop**, **last rest stop**, and **SOS / Reached safely** alerts.
- **SOS button:** One tap sends an SOS alert to Firebase and opens WhatsApp (or share sheet) with your exact Google Maps GPS link.
- **Auto "Reached safely":** Save your Home spot under **More > Set Home spot**, or send manually with **More > Reached safely**.
- **Low-network queue:** Buffers fuel, rest, SOS, and arrival events offline and syncs automatically when signal returns.

## Family Live Sync Setup (Firebase Realtime Database — Free)
1. Go to [Firebase Console](https://console.firebase.google.com/) and create a free project (Spark plan).
2. Open **Build > Realtime Database > Create Database** (start in test mode, or restrict to your secret code path).
3. Copy your database URL (e.g., `https://your-app-default-rtdb.firebaseio.com`).
4. On both phones: open **More > Family sync setup**, paste the **Firebase RTDB URL**, enter the same secret **Ride Code** (e.g. `mom-2026`), and on your phone optionally enter **Mom's phone** for WhatsApp SOS.
5. On Mom's phone: tap **More > Switch to Viewer Mode (Mom)**.
