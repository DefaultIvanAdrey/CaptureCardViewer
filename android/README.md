# Capture Viewer — Android (Kotlin)

Native Android version of [Capture Viewer](https://defaultivanadrey.github.io/CaptureCardViewer/).

## Why this version can see the capture card
Android's Camera2 API only lists USB cameras on devices whose camera HAL enables
"external cameras" — most phones don't, so you only get the front/rear cameras.
Like **Noir**, this app talks to the capture card **directly over USB host (OTG)** using a
userspace UVC driver (libusb + libuvc, via [UVCAndroid](https://github.com/shiyinghan/UVCAndroid)).

## Features (mirrors the web app)
- Video source / audio source / resolution picker, auto-picks the capture card
- Exact video-mode picker (resolution · format · fps) in Settings, remembered per card
- UAC pass-through audio with in-app volume + mute (never uses the phone mic)
- Pause, Fit / Fill / Stretch, PNG screenshots (Pictures/Capture Viewer), fullscreen
- Auto-hiding toolbar, keep screen awake, light / dark / system theme (shadcn zinc)
- Opens automatically when a capture card is plugged in
- Same keyboard shortcuts: Enter, F, Space, M, ↑/↓, A, S, `,`, ?, Esc

## Tuned for high-refresh USB 2.0 phones (e.g. TECNO Camon 50 Ultra 5G)
- **Resolution first:** *Auto* keeps 1920×1080 and picks the highest frame rate the card
  offers at 1080p (MJPEG preferred). It only drops resolution if 1080p isn't available.
  Choose *720p* if you'd rather have 60 fps.
- **Refresh-rate matching:** switches the screen to a rate that divides evenly by the video
  fps (60 Hz for 30/60 fps) instead of 144 Hz. For 50 fps sources no common rate divides
  evenly, so the highest rate is used. Toggle in Settings → Performance.
  If HiOS *Display → Refresh rate* is forced to 144 Hz, set it to *Smart switch* so the app can change it.
- **Sustained performance mode** while streaming (where the phone supports it).
- **Battery exemption:** asks once to run unrestricted so HiOS doesn't throttle the stream.

## Build
- **GitHub Actions:** push to `main` → Actions → download `CaptureCardViewer-apk`.
  Push a `v*` tag to attach the APK to a Release.
- **Android Studio:** open the `android/` folder → Run.

## Troubleshooting
| Problem | Fix |
|---|---|
| "No capture card detected" | Phone needs USB OTG; use a real UVC capture card (not a USB-C hub / HDMI adapter). |
| Laggy preview | USB 2.0 card/port: pick an MJPEG mode. For 60 fps, use 720p. |
| Black screen from PS5/PS4 | Disable HDCP on the console (Settings → System → HDMI). |
| Stopped working suddenly | Unplug/replug the card, or restart the phone. |
| No audio | Pick the card in *Audio source*; some phones don't expose the card's audio while video is open. |
