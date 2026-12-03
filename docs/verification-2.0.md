# RTSP Wall 2.0 release verification

December 2, 2026. The signed standalone APK upgraded the published 1.7 (code 8) installation to **2.0 (code 9)** on Android 11 x86_64. Android Settings displayed **version 2.0**. The app kept its original UID, first-install timestamp, and encrypted camera configuration, which had the same SHA-256 before and after the update. The on-device APK digest matched the signed release artifact.

## Signed artifact

| Property | Verified value |
| --- | --- |
| APK | `RTSP-Wall-2.0-release.apk` |
| APK SHA-256 | `d2779169637c0645c317cba0c24104ab63020fe4b4c934c0e41d1af56bbdd81f` |
| Signing certificate SHA-256 | `21a5b9309142b46d07cfbd4cf2a36d404532c72a090b1fff9d1368b14c184f5f` (same as 1.7) |
| Package | `org.videolan.vlc.rtspwall`, non-debuggable release, minimum API 23, target API 36 |
| Signature and architectures | APK signature schemes v1, v2, and v3 verified. ARMv7, ARM64, x86, and x86_64 included. |

All 20 native libraries and both DEX files matched the published 1.7 APK byte for byte. Of the APK entries outside `META-INF/`, only the binary Android manifest changed. The manifest declares the same three permissions as 1.7 (`INTERNET`, `FOREGROUND_SERVICE`, and `FOREGROUND_SERVICE_SYSTEM_EXEMPTED`).

## Playback and privacy

Three local RTSP fixtures served H.264 video and mono AAC at 8 kHz. The standalone app used its per-app camera VPN. MediaMTX recorded requests and reader session IDs independently of Android. All query tokens were synthetic.

| Test | Result |
| --- | --- |
| Logging control on signed 1.6 | 3 failed requests put the token in 6 native VLC log lines. |
| Start 2.0 with a saved failing URL | 3 tokenized requests reached the fixture. All Android log buffers had zero token matches. A and C reached Live. |
| Edit B to a missing path and restore it | The repeatable check counted 7 tokenized requests and zero log matches. A and C retained their original sessions. B acquired one replacement reader and returned to Live. |
| Change B’s port with the VPN active | An unused port triggered a visible retry. Restoring the configured port recovered B. A and C kept both original sessions across the rule updates. |
| Apply, remove, and add | Applying the unchanged list retained all three sessions. A kept its manual mute across B’s edit. Removing and re-adding B left A and C connected and put B last in the Quick Stepper. |
| Integrated VLC overlay | The rebuilt VLC 3.7.2 debug host used its own network policy. The failing B URL reached the server, Android logs contained zero matches during the failure check, and A and C kept their sessions through B’s recovery. |

## Compatibility and coverage

The full VLC wall and new-stream editor opened on Android 4.2.2 (API 17) and 4.3.1 (API 18) emulators. Both displayed the inline validation message for an empty camera address. Android NewApi lint at the overlay’s minimum API 17 reported no issues. Standalone release lint reported zero errors and 25 warnings. Playback and upgrade checks used the Android 11 emulator. Physical ARM devices were outside this run.

The same three-feed procedure and observer can be used for subsequent releases. [Reproduction steps](verification-1.7.md#repeat-the-signed-build-regression-check) · [Regression checker](../release/checks/check-camera-edit.py)
