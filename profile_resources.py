#!/usr/bin/env python3
"""Read-only resource snapshot; no log collection, no clipboard or transfer paths."""
import pathlib, subprocess, shutil, time, re, sys
ADB=pathlib.Path.home()/'Library/Android/sdk/platform-tools/adb'

def run(args):
    try: return subprocess.run(args, capture_output=True, text=True, timeout=15).stdout.strip()
    except (OSError, subprocess.TimeoutExpired): return ''

print('DropShelf Connect resource snapshot:',time.strftime('%Y-%m-%d %H:%M:%S'))
print('Mac process CPU (%) and resident memory (KiB):')
for line in run(['ps','-axo','pid,ppid,%cpu,rss,command']).splitlines():
    if 'DropShelf Connect Native.app/Contents/MacOS/DropShelfConnectNative' in line or ('DropShelf Connect Native.app/Contents/Resources/server.py' in line and '--parent-pid' in line):
        if 'ps -axo' not in line: print(' ', ' '.join(line.split()[:4]))
print('Android app memory (KiB):')
adb=str(ADB) if ADB.exists() else shutil.which('adb')
if adb:
    value=run([adb,'shell','dumpsys','meminfo','com.boski.dropshelf.connect.native.beta'])
    rows=[line.strip() for line in value.splitlines() if re.search(r'\bTOTAL\s+(?:PSS|RSS|SWAP PSS)\s*:|^\s*TOTAL\s+\d+',line)]
    print('\n'.join(rows) or 'App memory unavailable; connect one authorized Android device and start DropShelf Connect.')
else: print('ADB not found.')
print('Repeat under the same idle/active conditions. A single snapshot is not a battery-life benchmark.')
