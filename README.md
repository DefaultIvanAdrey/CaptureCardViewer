# Capture Viewer

A full-screen 16:9 viewer for USB capture cards, styled with [shadcn/ui](https://ui.shadcn.com/docs/components) design tokens.
It's handy for using a phone, tablet or laptop as an extra monitor: plug the source device (via DisplayPort Alt Mode / HDMI) into a capture card, connect the card to any device with a browser, and open Capture Viewer.

You can install it as a web app. After the first visit it **opens instantly and runs fully offline**, with no build step, no frameworks and no network requests.

## Features

- **Device picker:** choose video and audio inputs. Common capture cards (Elgato, AVerMedia, Cam Link, MacroSilicon/UVC) are picked automatically.
- **Resolution & frame rate:** 720p, 1080p, 1440p or 4K at 30, 60 or 120 fps (the card decides what it actually delivers).
- **Pass-through audio:** echo cancellation, noise suppression and auto-gain are turned off for clean audio.
- **Viewer controls:** pause, mute, volume, video fit (Fit / Fill / Stretch), PNG screenshots and fullscreen.
- **Auto-hiding toolbar and cursor** so nothing covers the picture.
- **Keep screen awake** while streaming (Screen Wake Lock API).
- **Live source switching** from the settings panel; the stream restarts automatically.
- **Light, dark and system themes.**
- **Remembers your settings** between launches (`localStorage`).
- **Clear error messages** for denied permission, a busy device, unplugged cards and unsupported settings.
- **Offline-first PWA** with an install button, an offline status badge and an "Update available" prompt.

## Keyboard shortcuts

| Key | Action |
| --- | --- |
| `Enter` | Start viewing |
| `F` | Toggle fullscreen (double-clicking the video also works) |
| `Space` | Pause / resume |
| `M` | Mute / unmute |
| `↑` / `↓` | Volume ±5% |
| `A` | Cycle video fit |
| `S` | Save screenshot |
| `,` | Open settings |
| `?` | Show shortcuts |
| `Esc` | Close panel, or stop capture |

## Project structure

```
capture-viewer/
├── index.html              # The whole app: markup, styles and logic
├── sw.js                   # Service worker (offline cache + updates)
├── manifest.webmanifest    # Install metadata (name, icons, fullscreen display)
├── icons/
│   ├── icon.svg
│   ├── icon-192.png
│   ├── icon-512.png
│   ├── icon-maskable-512.png
│   └── apple-touch-icon.png
└── README.md
```

## Running locally

Browsers only allow camera access and service workers in a **secure context**: HTTPS or `localhost`. Opening `index.html` straight from disk (`file://`) shows the UI, but offline mode and installing won't work, and some browsers will also block the camera.

Serve the folder with any static server:

```bash
# Python
python -m http.server 8080

# or Node
npx serve .
```

Then open <http://localhost:8080>.

## Deploying (GitHub Pages)

1. Push the folder's contents to a repository (for example to the root of `main`).
2. Go to **Settings → Pages → Build and deployment**, set **Source: Deploy from a branch**, and choose `main` / `(root)`.
3. Open `https://<user>.github.io/<repo>/`.

All paths are relative (`./`), so the app works from a sub-path like `/CaptureCardViewer/` without changes. Any other static host with HTTPS (Netlify, Cloudflare Pages, Vercel, etc.) works too.

## Installing as an app

| Platform | How |
| --- | --- |
| Chrome / Edge (Windows, macOS, Linux, ChromeOS) | Click **Install** in the app's top bar, or the install icon in the address bar |
| Android (Chrome) | Tap **Install**, or menu ⋮ → **Install app** |
| iOS / iPadOS (Safari) | Share → **Add to Home Screen** |

The installed app launches fullscreen in landscape with its own icon.

> **Note:** iOS and iPadOS don't support USB capture cards in Safari, so the viewer can be installed there but may find no video source.

## How offline mode works

`sw.js` is a cache-first service worker:

1. **First visit (online):** the worker downloads and caches every file in its `APP_SHELL` list. The badge in the top bar changes to **Offline ready** and a "Ready to work offline" message appears.
2. **Every launch after that:** all requests are served straight from the cache, so the app opens instantly with no network, even in airplane mode. Capture itself is always local; no video ever leaves the device.
3. **Updates:** when you're online, the app quietly checks for a new `sw.js` each time it regains focus. If one is found, the new files download in the background and an **Update available → Reload** message appears. Nothing changes until you accept, and it never reloads in the middle of an active capture.

### Shipping an update

After changing any cached file, bump the version in **`sw.js`**:

```js
const CACHE_VERSION = 'v1.0.1';
```

Optionally bump `APP_VERSION` in `index.html` too, so it shows the new number under **Settings → App**. If you add a new file, also add it to `APP_SHELL` in `sw.js`.

### Resetting the cache

In Chrome or Edge, open DevTools → **Application → Storage → Clear site data**, then reload.

## Browser support

Works in current Chromium browsers (Chrome, Edge, Opera, Samsung Internet), Firefox and Safari. Some features depend on the browser and are skipped where unsupported:

| Feature | Notes |
| --- | --- |
| Install prompt button | Chromium only. Elsewhere, use the browser's own "Add to Home Screen" or install option |
| Screen Wake Lock | Chromium, and Safari 16.4+ |
| Fullscreen | Not available on iPhone |

## Troubleshooting

| Problem | Fix |
| --- | --- |
| Device names show as "Camera 1 (grant access…)" | Click the refresh button and allow camera access |
| "Device is busy" | Close OBS, Zoom, Teams or anything else using the card |
| "Device rejected these settings" | Choose a lower resolution or frame rate |
| No audio | Pick the card's audio input (usually named like the card) and make sure *Pass-through audio* is on |
| Black screen | Check that the source device is outputting a signal, and try reconnecting the cable |
| Badge says "Offline (not cached)" | Open the app once while online so it can cache itself |
| Can't install / no offline badge | Make sure the page is served over HTTPS or `localhost`, not `file://` |

## Privacy

Everything runs in your browser. There are no analytics, no external fonts or CDNs, and no network requests besides loading the app's own files. Screenshots are saved straight to your device.

## License

GPL-3.0, matching the original [CaptureCardViewer](https://github.com/DefaultIvanAdrey/CaptureCardViewer) project.
