<p align="center">
  <img src="glasstube.svg" width="96" alt="GlassTube logo" />
</p>

<h1 align="center">GlassTube</h1>

<p align="center">
  Lightweight, ad-free Liquid Glass YouTube players for Linux (GTK4 / libadwaita / GStreamer / yt-dlp) and Android.
</p>

---

## Features

### Linux Desktop (`glasstube/`)
- Native **GTK4 + libadwaita** UI with smooth GPU-cheap animations and a dark Liquid Glass theme.
- **Ad-free dual-stream playback** via `yt-dlp` and GStreamer (`glsinkbin` → `gtk4paintablesink`).
- Automatic decoder selection: prefers hardware **VA-API / `avdec_h264`** when available (sets `LIBVA_DRIVER_NAME=i965` automatically if the Intel Sandy Bridge driver is present) and falls back to VP9 otherwise.
- **SponsorBlock** auto-skip toggle (stored locally).
- **On-device library**: Watch History, Saved videos, and local Subscriptions in `~/.local/share/glasstube/library.json` — no account login required.
- Chapters strip, expandable description, playback speed popover, hover volume reveal, edge-to-edge fullscreen, **`'`** fullscreen + controls lock, and optional external `mpv` launch.

### Android (`android-app/`, app version `1.6.1`)
- Minimal, zero-dependency Java Android app (`minSdk 26`, `targetSdk 36`).
- Network-level and DOM ad/telemetry blocking (`AdBlocker.java` + `Scripts.java`).
- **SponsorBlock** auto-skip integration.
- **Non-pausing Picture-in-Picture (PiP)** with an on/off toggle in Settings and Previous / Play-Pause / Next controls.
- **Background Audio (Low Data)** foreground `MediaSession` service with lock-screen & notification controls (144p, video hidden).
- **Local Playlists** (`PlaylistStore.java`) that work completely offline with no login required, plus optional Google sign-in / switch account / sign-out inside Settings.
- Screen touch-lock overlay and auto-rotate support.

---

## Desktop Setup (Linux)

### Requirements
- Python 3.10+
- `yt-dlp`
- GTK4, `libadwaita`, PyGObject (`gi`), GStreamer 1.0 (`gtk4paintablesink`, `glsinkbin`, `uridecodebin`, audio plugins)
- Optional: `node` (for `yt-dlp` JS runtime), `mpv` (external playback), `libva-intel-driver` / FFmpeg codecs for hardware H.264 decoding

### Run
```bash
python3 main.py
```

### Keyboard Shortcuts
| Key | Action |
| --- | --- |
| `Space` / `K` | Play / Pause |
| `←` / `→` | Seek ±5s |
| `J` / `L` | Seek ±10s |
| `F` | Toggle Fullscreen |
| `'` | Lock / Unlock Fullscreen Controls |
| `M` | Mute / Unmute |
| `Ctrl + F` | Focus Search / Paste URL |
| `Esc` | Exit Fullscreen / Unfocus |

---

## Android Build

Requires Android SDK (`build-tools/36.0.0`, `platforms/android-36`) and JDK 17+.

### Debug Build
```bash
cd android-app
./build_apk.sh
```

### Release Build (Custom Keystore)
Pass your keystore and credentials via environment variables (never commit keystores or passwords):
```bash
cd android-app
KEYSTORE=/path/to/release.jks \
KEY_ALIAS=your-alias \
KEYSTORE_PASS='...' \
KEY_PASS='...' \
APK_NAME=GlassTube-v1.0.0.apk \
./build_apk.sh
```

---

## Privacy & Security Notes
- Desktop history, saved videos, subscriptions, and thumbnail cache stay strictly on-device (`~/.local/share/glasstube/`, `~/.cache/glasstube/`).
- Android sets `android:allowBackup="false"` so WebView session cookies and local preferences are not uploaded to cloud backups.
- Android disables WebView file/content access and restricts JS bridge callbacks and intents to `https` YouTube origins.
- SponsorBlock lookups send only the active YouTube video ID to `https://sponsor.ajay.app/api/skipSegments`.

## Disclaimer
GlassTube is an unofficial client and is not affiliated with, endorsed by, or sponsored by YouTube or Google.

## License
Licensed under the [MIT License](LICENSE).
