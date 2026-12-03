# RTSP Wall 1.7 release verification

December 2, 2026. The non-debuggable standalone APK (version code 8, minimum API 23) installed over signed 1.6 with its existing camera configuration. The installed APK and the release file had the same SHA-256 digest, `c1fdcfa454b17e1dc09b548945d06b77350bf71fb204a196d4fbaef2eb41d392`. Android Build Tools verified the signature, and the signing certificate matched 1.6.

## Failed playback and camera edits

The test used an Android 11 x86_64 emulator, the standalone camera VPN, and three local RTSP feeds carrying H.264 video and mono AAC at 8 kHz. Each test used a synthetic query token. The fixture server recorded RTSP requests and session IDs independently of Android.

| Check | Observed result |
| --- | --- |
| Signed 1.6, middle feed changed to a missing path | Three tokenized DESCRIBE requests reached the fixture. Six native VLC log lines contained the token. |
| Signed 1.7, launched with the same saved failing URL | Three tokenized DESCRIBE requests reached the fixture. All Android log buffers had zero token matches. |
| Signed 1.7, edit B to a missing path and restore it | In the repeatable check, seven tokenized DESCRIBE requests reached the fixture. The token had zero matches from Apply through recovery. A and C kept their original reader sessions. B acquired one replacement reader and returned to Live. |
| Change B’s camera port | With the VPN active, changing B to an unused port produced a visible retry. Restoring the original port recovered B. A and C kept their original reader sessions across both firewall rule updates. |
| User state and list edits | A retained its manual mute selection. Applying the unchanged list kept all three reader sessions. Removing and re-adding B kept A and C connected and put B last in the Quick Stepper. |
| Full VLC Android 3.7.2 debug host | The integrated wall also kept A and C connected and restored B. The log buffers contained zero matches in the failed-playback check. The host used its own network policy. |

The wall sets negative verbosity and quiet mode on its private LibVLC engine before opening media. It retains tile status and watchdog messages. The Android VLC logger checks the engine’s verbosity before installing its logcat callback. [VideoLAN Android logger](https://github.com/videolan/vlc/blob/3.0.x/modules/logger/android.c)

## Android compatibility

On separate Android 4.2.2 (API 17) and 4.3.1 (API 18) emulators, the rebuilt full VLC host opened the wall and the new-stream editor. Pressing Next with an empty address displayed the expected validation message. Android’s NewApi lint check on the shared wall sources at minimum SDK 17 reported no issues. Standalone release lint reported zero errors and 25 warnings, including the two pre-KitKat guards that the standalone APK’s higher minimum SDK makes redundant. Runtime playback tests used the Android 11 emulator.

## Repeat the signed-build regression check

1. Run three isolated RTSP fixtures on MediaMTX with debug logging, using distinct paths A, B, and C. Open the signed wall on the ADB test device, enable its firewall, and wait for all three tiles to show Live. The wall should be the only reader of those paths.
2. Edit B to a missing path with a unique dummy query, such as `/missing?ticket=fixtureToken17`. Tap **Save changes** to stage the edit. Leave **Apply** pending.
3. Start the observer on the host. Supply the test device serial, the fixture server’s log file, and the same dummy marker.

   ```sh
   python3 release/checks/check-camera-edit.py --serial emulator-5554 \
     --server-log /tmp/mediamtx.log --marker fixtureToken17
   ```

4. When the observer prints **Ready**, tap **Apply**. Allow B to retry twice, then restore its original path and tap **Apply** again. The observer checks the failed requests, the Android log window, the two original reader sessions, and B’s replacement session. Confirm all three tiles return to Live.
