#!/usr/bin/env python3
"""Add RTSP Wall to the VLC 3 Android application source tree."""

import argparse
import hashlib
from pathlib import Path

MODULE = Path("application/vlc-android")
ACTIVITY = "org.videolan.vlc.gui.rtspwall.RtspWallActivity"
# Only replace known, unmodified files from previous overlay releases.
PREVIOUS_SOURCES = {
    "CameraEditor.java": {
        "bf75b4aec87822584d3de0b838ad369a2f45c6569b129ba092121e613e7b9655",
        "fb51992d6258a615522f2677c774b4d8fe7ec0284140719b965cd58ff899046b",
    },
    "PlaybackWatch.java": {
        "8aeb7a6e4db1c1c4cbec055a61ccc7aa64288686530f11191dc38dc56bd37614",
    },
    "RtspWallActivity.java": {
        "7a9e60790eada57107f7355ba7dd9545446a602b6b184e4abdeefbf1d227b3ea",
        "815c5aeb4be1640ce600c7efd9298f5d9c2c3ca381ef1f51af7ced9b71206ee2",
    },
    "WallConfig.java": {
        "d27d3abc9610596d6e59c0b9025b631d0fb8f6fd7ea8b9b8f9b93fb42aacdd19",
        "56cfe193eee97248af646ca0ce408fb4610703f236906bbb45495add057bd928",
    },
    "ZoomFrame.java": {
        "9dc399fd3ffb74a1721b48dda3160aa7e3ee62ad40fbeb0e32f8f69fa216aafd",
    },
}
MENU_ANCHOR = "    override fun onPrepareOptionsMenu(menu: Menu?): Boolean {"
MENU = """    private val rtspWallMenuId = android.view.View.generateViewId()

    override fun onPrepareOptionsMenu(menu: Menu?): Boolean {
        if (menu != null && menu.findItem(rtspWallMenuId) == null)
            menu.add(Menu.NONE, rtspWallMenuId, Menu.NONE, "RTSP Wall")"""
SELECT_ANCHOR = "    override fun onOptionsItemSelected(item: MenuItem): Boolean {"
SELECT = SELECT_ANCHOR + f"""
        if (item.itemId == rtspWallMenuId) {{
            startActivity(Intent(this, {ACTIVITY}::class.java))
            return true
        }}"""
MANIFEST_ANCHOR = "    <application>"
MANIFEST = MANIFEST_ANCHOR + f"""
        <activity
            android:name="{ACTIVITY}"
            android:configChanges="orientation|screenSize|smallestScreenSize|screenLayout|keyboardHidden"
            android:enableOnBackInvokedCallback="true"
            android:exported="false"
            android:hardwareAccelerated="true"
            android:label="RTSP Wall"
            android:theme="@android:style/Theme.Holo.NoActionBar" />
"""


def insert(text, anchor, replacement, path):
    if replacement in text:
        return text
    if text.count(anchor) != 1:
        raise ValueError(f"Expected exactly one integration point in {path}")
    return text.replace(anchor, replacement, 1)


def install(root, check):
    module = root / MODULE
    build = (root / "build.gradle").read_text(encoding="utf-8")
    if "libvlcVersion = vlcMajorVersion == 3 ? '3.7.7'" not in build:
        raise ValueError("Expected the VLC for Android source build that uses LibVLC 3.7.7")

    main = module / "src/org/videolan/vlc/gui/MainActivity.kt"
    main_text = insert(main.read_text(encoding="utf-8"), MENU_ANCHOR, MENU, main)
    main_text = insert(main_text, SELECT_ANCHOR, SELECT, main)

    manifest = module / "AndroidManifest.xml"
    manifest_text = manifest.read_text(encoding="utf-8")
    old_manifest = MANIFEST.replace('            android:enableOnBackInvokedCallback="true"\n', '')
    if old_manifest in manifest_text:
        manifest_text = manifest_text.replace(old_manifest, MANIFEST, 1)
    elif MANIFEST not in manifest_text and f'android:name="{ACTIVITY}"' in manifest_text:
        raise ValueError(f"Refusing to overwrite a modified RTSP Wall activity declaration in {manifest}")
    else:
        manifest_text = insert(manifest_text, MANIFEST_ANCHOR, MANIFEST, manifest)
    writes = {main: main_text, manifest: manifest_text}

    source = Path(__file__).resolve().parent / "src"
    for file in sorted(source.rglob("*.java")):
        destination = module / "src" / file.relative_to(source)
        text = file.read_text(encoding="utf-8")
        if destination.exists() and destination.read_text(encoding="utf-8") != text:
            if hashlib.sha256(destination.read_bytes()).hexdigest() not in PREVIOUS_SOURCES.get(file.name, ()):
                raise ValueError(f"Refusing to overwrite a modified source file at {destination}")
        writes[destination] = text

    if not check:
        for destination, text in writes.items():
            destination.parent.mkdir(parents=True, exist_ok=True)
            destination.write_text(text, encoding="utf-8")

    print(f"{'Checked' if check else 'Integrated'} RTSP Wall in {root}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("checkout", type=Path)
    parser.add_argument("--check", action="store_true", help="Validate without changing files")
    args = parser.parse_args()
    try:
        install(args.checkout.resolve(), args.check)
    except (OSError, ValueError) as error:
        parser.exit(1, f"{error}\n")
