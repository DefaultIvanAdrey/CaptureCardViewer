# Capture Viewer — Android (Kotlin)

Native Android version of [Capture Viewer](https://defaultivanadrey.github.io/CaptureCardViewer/).

## Why this version can see the capture card
Android's Camera2 API only lists USB cameras on devices whose camera HAL enables
"external cameras" — most phones don't, so you only get the front/rear cameras.
Like **Noir**, this app talks to the capture card **directly over USB host (OTG)** using a
userspace UVC driver (libusb + libuvc, via [UVCAndroid](https://github.com/shiyinghan/UVCAndroid)),
so it works on any phone with USB OTG.

## Features (mirrors the web app)
- Video source / audio source / resolution picker, auto-picks the capture card
- Prefers **MJPEG** modes (USB 2.0 cards need MJPEG for smooth 1080p)
- Exact video-mode picker (resolution · format · fps) in Settings, remembered per card
- UAC pass-through audio with in-app volume + mute (never uses the phone mic)
- Pause, Fit / Fill / Stretch, PNG screenshots (Pictures/Capture Viewer), fullscreen
- Auto-hiding toolbar, keep screen awake, light / dark / system theme (shadcn zinc)
- Opens automatically when a capture card is plugged in (tick "Always open" to skip the prompt)
- Same keyboard shortcuts: Enter, F, Space, M, ↑/↓, A, S, `,`, ?, Esc

## Build
- **GitHub Actions:** push to `main` → Actions → download `CaptureCardViewer-apk`.
  Push a `v*` tag to attach the APK to a Release.
- **Android Studio:** open the `android/` folder → Run.

## Troubleshooting
| Problem | Fix |
|---|---|
| "No capture card detected" | Phone needs USB OTG; use a real UVC capture card (not a USB-C hub / HDMI adapter). |
| Laggy preview | USB 2.0 card: pick an MJPEG mode ≤ 1080p30. USB 3.0 card: use a USB 3.0 cable/port. |
| Black screen from PS5/PS4 | Disable HDCP on the console (Settings → System → HDMI). |
| Stopped working suddenly | Unplug/replug the card, or restart the phone. |
| No audio | Pick the card in *Audio source*; some phones don't expose the card's audio while video is open. |
