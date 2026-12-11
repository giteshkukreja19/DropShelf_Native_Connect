#!/usr/bin/env python3
"""Compatibility entry point for the canonical standalone builder. No direct install."""
import pathlib, subprocess, sys
root=pathlib.Path(__file__).resolve().parent
if __name__=="__main__":
    raise SystemExit(subprocess.call([sys.executable,str(root/"tools/build_wifi_preview.py"),*sys.argv[1:]]))
