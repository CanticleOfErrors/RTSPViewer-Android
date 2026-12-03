#!/usr/bin/env python3
"""Observe a failed tokenized edit and recovery on a dedicated three-feed MediaMTX fixture."""
import argparse
import re
import subprocess
import time
import uuid
from pathlib import Path

READ = re.compile(r"\[session ([\w-]+)\] is reading from path '([^']+)'")
CLOSE = re.compile(r"\[session ([\w-]+)\] destroyed:")
DESCRIBE = re.compile(r"\[c->s\] DESCRIBE (\S+) RTSP/")


def check(args):
    def adb(*command):
        return subprocess.check_output([args.adb, "-s", args.serial, *command], text=True, timeout=30)

    paths = [args.edited, *args.keep]
    if len(set(paths)) != len(paths):
        raise ValueError("Use three distinct fixture paths")
    with args.server_log.open() as server:
        active = {}
        for line in server:
            reader, closed = READ.search(line), CLOSE.search(line)
            if reader:
                active[reader[1]] = reader[2]
            if closed:
                active.pop(closed[1], None)
        if any(list(active.values()).count(path) != 1 for path in paths):
            raise ValueError("Each fixture must have exactly one live reader before the test starts")
        protected = {sid for sid, path in active.items() if path in args.keep}
        old = next(sid for sid, path in active.items() if path == args.edited)
        boundary = "begin-" + uuid.uuid4().hex
        adb("shell", "log", "-t", "RtspWallCheck", boundary)
        print("Ready. Apply the failing URL, wait for two retries, then restore the edited feed.", flush=True)
        attempts = 0
        retired = False
        deadline = time.monotonic() + args.timeout
        while time.monotonic() < deadline:
            for line in server:
                request, reader, closed = DESCRIBE.search(line), READ.search(line), CLOSE.search(line)
                if request and args.marker in request[1]:
                    attempts += 1
                if (closed and closed[1] in protected) or (reader and reader[2] in args.keep):
                    raise ValueError("An unchanged feed lost or replaced its RTSP session")
                if closed and closed[1] == old:
                    retired = True
                if reader and reader[2] == args.edited:
                    if reader[1] == old or not retired or attempts < 2:
                        raise ValueError("Edited feed reconnected without the expected failed requests")
                    logs = adb("logcat", "-b", "all", "-d", "-v", "brief")
                    if boundary not in logs:
                        raise ValueError("The Android log window is incomplete")
                    if args.marker in logs.split(boundary, 1)[1]:
                        raise ValueError("The synthetic URL token appeared in Android logs")
                    print(f"PASS. {attempts} tokenized requests, zero token matches, "
                          f"both neighboring sessions retained, edited feed recovered.")
                    return
            time.sleep(0.25)
        raise ValueError("Timed out before the edited feed recovered")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True, help="ADB serial of the test device")
    parser.add_argument("--adb", default="adb")
    parser.add_argument("--server-log", required=True, type=Path, help="MediaMTX debug log for local fixtures")
    parser.add_argument("--marker", required=True, help="Unique nonsecret ASCII token for the failing test URL")
    parser.add_argument("--edited", default="B")
    parser.add_argument("--keep", nargs=2, default=["A", "C"])
    parser.add_argument("--timeout", type=int, default=180)
    args = parser.parse_args()
    try:
        check(args)
    except (ValueError, OSError, subprocess.SubprocessError) as error:
        parser.exit(1, f"FAIL. {error}\n")
