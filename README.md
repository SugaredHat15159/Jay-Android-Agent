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

## Install
1. Install **Tailscale** on the tablet and sign in to the same tailnet.
2. Download the APK from the latest release, open it, allow "install unknown apps" for your browser/Files.
3. Open JAY → settings → enter the broker password (same as the PC app) → **Save and connect**.
4. Tap the permission buttons: battery (unrestricted), draw over other apps, install updates.

## Build
CI (`.github/workflows/build.yml`) builds and lints on every push; a `v*` tag publishes a signed APK as a release.
The signing key lives in the `JAY_KEYSTORE_B64` / `JAY_KEYSTORE_PASSWORD` secrets — keep it, or updates won't install over old builds.
