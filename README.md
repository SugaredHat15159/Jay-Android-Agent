# JAY for Android

Companion app for [JAY](https://github.com/SugaredHat15159/Jay) on a Samsung Galaxy Tab.
It joins JAY's MQTT bus as one more agent (default name `tablet`), the same way the PC app does.

## Phase 1, step 1 (this build)
- JAY dashboard in a WebView (`https://jay.tail4772b7.ts.net`), in-page mic allowed
- Settings: broker host/port/user/password, device name, dashboard URL
- Foreground service: MQTT on `:1884`, retained heartbeat on `pc/status/<name>` every 30 s
  (version, device name, idle, battery, charging, DND), retained `offline` last will
- Actions on `pc/command/<name>`: `open_url`, `clipboard_set` (text → clipboard, image → saved for the overlay),
  `show_text`, `system {op: battery}`; anything else answers "not supported yet"
- Self-update from GitHub releases

## Phase 1, step 2 — tracing overlay (v0.2.0)
- See-through image over any app, with a small draggable control bubble
  - tap the bubble → opacity slider, Lock/Unlock, Fit, Flip, Image…, ✕; long-press the bubble = lock/unlock
  - unlocked: drag to move, pinch to zoom/rotate, double-tap to fit
  - locked: touches and the S Pen go to the app underneath (Android caps a pass-through overlay at ~80 % opacity)
- Image sources: a PC's "send my clipboard to the tablet" (opens automatically), Share → **JAY overlay**,
  the ▣ menu in the app (clipboard image, pick an image, last image)
- MQTT: `overlay_image {url}`, `overlay_opacity {value}`, `overlay_lock {locked}`, `overlay_close`, `overlay_toggle`

## v0.3.0 — a real tablet app
- Side menu: **Home** (status, quick actions, recent images/boards, send clipboard to a PC), **Dashboard**, **Trace**, **Boards**, Settings
- **Whiteboard**: S Pen pressure, pen / marker / eraser (pen side button or eraser end erases), 8 colours, 4 sizes,
  undo/redo, paper (white / dark / grid / dots), pen-only palm rejection, save to Gallery, share, send to a PC, "Trace it"
- **Draw over screen**: see-through whiteboard over any app, lock to pass touches through; auto-saved to Boards on close
- Image history for the tracing overlay; Quick Settings tiles **Trace** and **Whiteboard**; Trace / Whiteboard / Close buttons on the notification
- PC `whiteboard` command opens draw-over-screen on the tablet; setting to ask before auto-opening PC images

## Install
1. Install **Tailscale** on the tablet and sign in to the same tailnet.
2. Download the APK from the latest release, open it, allow "install unknown apps" for your browser/Files.
3. Open JAY → settings → enter the broker password (same as the PC app) → **Save and connect**.
4. Tap the permission buttons: battery (unrestricted), draw over other apps, install updates.

## Build
CI (`.github/workflows/build.yml`) builds and lints on every push; a `v*` tag publishes a signed APK as a release.
The signing key lives in the `JAY_KEYSTORE_B64` / `JAY_KEYSTORE_PASSWORD` secrets — keep it, or updates won't install over old builds.
