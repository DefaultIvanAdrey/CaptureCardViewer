# Capture Viewer — Android (Kotlin)

Native Android port of the CaptureCardViewer web app. Full-screen, letterboxed viewer
for USB (UVC) capture cards using Camera2. No third-party dependencies.

## Features
- Auto-detects USB capture cards (`LENS_FACING_EXTERNAL`), hot-plug aware
- Resolution picker (defaults to 1080p, else largest 16:9), highest available FPS
- Pause freezes the current frame
- Optional USB audio passthrough (only uses a USB audio input — never the phone mic)
- Gruvbox / Charcoal themes, immersive fullscreen, screen kept awake while streaming
- Keyboard shortcuts: **F** fullscreen · **Space** pause · **Enter** start

## Build
**GitHub Actions:** push to `main` (or run the workflow manually) → download the
`CaptureCardViewer-apk` artifact. Push a `v*` tag to attach the APK to a Release.

**Android Studio:** open the `android/` folder and Run.

**CLI:** `gradle wrapper` once (generates `gradlew`), then `./gradlew assembleRelease`.
Requires JDK 17 and Android SDK 35.

## Compatibility
Requires Android 9+ **and** a device whose camera HAL exposes external USB cameras
(the same requirement as Chrome's `getUserMedia` on Android). Quick test: if the web
version can see your capture card in Chrome on the device, this app can too.
The release APK is signed with the debug key — use your own keystore for Play Store.
