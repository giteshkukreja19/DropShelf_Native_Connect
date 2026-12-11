#!/usr/bin/env python3
"""Opt-in, read-only Connect baseline. Never export raw status, logs, or identifiers."""
import argparse
import collections
import datetime
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import time
import urllib.request

PACKAGE = 'com.boski.dropshelf.connect.native.beta'
ROOT = Path.home() / 'Library/Application Support/DropShelfConnectNative'
MAX_STATUS = 8 * 1024 * 1024
EVENTS = {'upload.verified', 'download.acknowledged', 'pair.completed', 'pair.revoked', 'listener.ready', 'direct.discovery.ready', 'direct.discovery.unavailable'}
ROUTES = {'Local Wi-Fi', 'Direct Wi-Fi', 'Ethernet', 'VPN'}

class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        return None

OPENER = urllib.request.build_opener(urllib.request.ProxyHandler({}), NoRedirect())

def run(args):
    try:
        p = subprocess.run(args, capture_output=True, text=True, timeout=5)
        return p.stdout if p.returncode == 0 else ''
    except (OSError, subprocess.TimeoutExpired, UnicodeError):
        return ''

def summarize_status(status):
    devices = status.get('devices', [])
    routes = collections.Counter(d.get('route') if d.get('route') in ROUTES else 'other' for d in devices if d.get('online'))
    return {'mac_paused': bool(status.get('macPaused')), 'online': sum(bool(d.get('online')) for d in devices),
            'phone_paused': sum(bool(d.get('paused')) for d in devices), 'routes': dict(routes),
            'incoming_pending': len(status['pending']) if 'pending' in status else None,
            'outgoing_pending': sum(not x.get('done') for x in status['offers']) if 'offers' in status else None,
            'incoming_stalled': sum(bool(x.get('stalled')) for x in status['pending']) if 'pending' in status else None}

def engine_snapshot(root=ROOT):
    try:
        descriptor = root / 'shared-engine.json'
        if descriptor.is_symlink() or descriptor.stat().st_uid != os.getuid() or descriptor.stat().st_mode & 0o077:
            return None, None
        if descriptor.stat().st_size > 65536:
            return None, None
        d = json.loads(descriptor.read_text())
        port, pid, token, version = (d[k] for k in ('adminPort', 'pid', 'token', 'engineVersion'))
        if type(port) is not int or not 1 <= port <= 65535 or type(pid) is not int or pid <= 1 or not isinstance(token, str) or not re.fullmatch(r'[A-Za-z0-9_-]{20,128}', token) or not isinstance(version, str) or not re.fullmatch(r'\d+\.\d+\.\d+', version):
            return None, None
        req = urllib.request.Request(f'http://127.0.0.1:{port}/status', headers={'Authorization': 'Bearer ' + token})
        with OPENER.open(req, timeout=3) as response:
            raw = response.read(MAX_STATUS + 1)
        if len(raw) > MAX_STATUS:
            return None, None
        return {'version': version, **summarize_status(json.loads(raw))}, pid
    except (OSError, ValueError, TypeError, KeyError, AttributeError):
        return None, None

def process_usage(pid):
    if not pid:
        return None
    fields = run(['ps', '-p', str(pid), '-o', '%cpu=,rss=']).split()
    try:
        cpu, rss = float(fields[0]), int(fields[1])
        return {'cpu_percent_ps': cpu, 'rss_kib': rss} if cpu >= 0 and rss >= 0 else None
    except (IndexError, ValueError):
        return None

def standalone_usage():
    pids = []
    for line in run(['ps', '-axo', 'pid=,comm=']).splitlines():
        row = line.strip().split(None, 1)
        if len(row) == 2 and row[0].isdigit() and row[1].endswith('/DropShelf Connect Native.app/Contents/MacOS/DropShelfConnectNative'):
            pids.append(int(row[0]))
    return process_usage(pids[0]) if len(pids) == 1 else None

def android_pss(text):
    m = re.search(r'(?m)^\s*TOTAL PSS:\s*(\d+)', text) or re.search(r'(?m)^\s*TOTAL\s+(\d+)\s+\d+', text)
    return int(m.group(1)) if m else None

def android_cpu(text):
    # dumpsys cpuinfo is a recent system sampling window, not an instant measurement.
    values = re.findall(r'(?m)^\s*(\d+(?:\.\d+)?)%\s+\d+/' + re.escape(PACKAGE) + r':\s', text)
    return float(values[0]) if len(values) == 1 else None

def adb_target(serial):
    sdk = Path.home() / 'Library/Android/sdk/platform-tools/adb'
    adb = shutil.which('adb') or (str(sdk) if sdk.is_file() else None)
    if not adb:
        return None
    rows = [line.split() for line in run([adb, 'devices']).splitlines()]
    ready = [row[0] for row in rows if len(row) >= 2 and row[1] == 'device']
    if serial is not None:
        return [adb, '-s', serial] if serial in ready else None
    return [adb, '-s', ready[0]] if len(ready) == 1 else None

def android_snapshot(adb):
    if not adb:
        return None
    pkg = run(adb + ['shell', 'dumpsys', 'package', PACKAGE])
    match = re.search(r'\bversionName=(\d+\.\d+\.\d+)\b', pkg)
    pid = run(adb + ['shell', 'pidof', PACKAGE]).strip()
    if not match or not pid:
        return None
    return {'version': match.group(1), 'pss_kib': android_pss(run(adb + ['shell', 'dumpsys', 'meminfo', PACKAGE])),
            'cpu_percent_recent_window': android_cpu(run(adb + ['shell', 'dumpsys', 'cpuinfo']))}

class LogCounter:
    """Count only complete allowlisted events appended after construction; detect gaps."""
    def __init__(self, path):
        self.path = path
        self.identity = None
        self.offset = 0
        self.complete = True
        self.counts = collections.Counter()
        self.fragment = b''
        try:
            st = path.stat()
            self.identity, self.offset = (st.st_dev, st.st_ino), st.st_size
        except OSError:
            self.complete = False
    def poll(self):
        try:
            with self.path.open('rb') as f:
                st = os.fstat(f.fileno())
                if self.identity != (st.st_dev, st.st_ino) or st.st_size < self.offset:
                    self.complete = False
                    self.identity, self.offset = (st.st_dev, st.st_ino), st.st_size
                    self.fragment = b''
                    return
                f.seek(self.offset)
                data = f.read(1024 * 1024 + 1)
                if len(data) > 1024 * 1024:
                    self.complete = False
                    self.offset = st.st_size
                    self.fragment = b''
                    return
                self.offset = f.tell()
        except OSError:
            self.complete = False
            return
        lines = (self.fragment + data).split(b'\n')
        self.fragment = lines.pop()
        if len(self.fragment) > 4096:
            self.complete = False
            self.fragment = b''
        for line in lines:
            m = re.fullmatch(rb'\d{4}-\d\d-\d\dT\d\d:\d\d:\d\dZ ([a-z.]+(?: status=\d{3})?)', line)
            if not m:
                continue
            event = m.group(1).decode('ascii')
            if event in EVENTS or re.fullmatch(r'request\.rejected status=[45]\d\d', event):
                self.counts[event] += 1

def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--phase', choices=['idle', 'mac-to-android', 'android-to-mac', 'background', 'router-free'], required=True)
    p.add_argument('--seconds', type=int, default=30)
    p.add_argument('--adb-serial', help='Select an already connected device; never exported')
    p.add_argument('--no-android', action='store_true', help='Avoid ADB during transport experiments')
    p.add_argument('--output', type=Path, help='Optional new report file; existing files are never overwritten')
    args = p.parse_args()
    if not 5 <= args.seconds <= 180:
        p.error('--seconds must be 5–180')
    if args.output and args.output.exists():
        p.error('Output exists; choose a new filename')
    adb = None if args.no_android else adb_target(args.adb_serial)
    log = LogCounter(ROOT / 'core.log')
    samples = []
    started = time.monotonic()
    while True:
        t = time.monotonic() - started
        state, pid = engine_snapshot()
        sample = {'elapsed_seconds': round(t, 2), 'engine': state, 'engine_process': process_usage(pid),
                  'standalone_mac_process': standalone_usage(), 'android': android_snapshot(adb)}
        samples.append(sample)
        log.poll()
        print(f"{t:.1f}s engine={state['version'] if state else 'unavailable'} online={state['online'] if state else 'unknown'} android={'sampled' if sample['android'] else 'unavailable'}", flush=True)
        remaining = args.seconds - (time.monotonic() - started)
        if remaining <= 0:
            break
        time.sleep(min(5, remaining))
    report = {'schema': 1, 'diagnostic_version': '1.2.4', 'phase_user_label': args.phase,
              'utc': datetime.datetime.now(datetime.timezone.utc).isoformat(), 'elapsed_seconds': round(time.monotonic() - started, 2),
              'samples': samples, 'engine_event_counts': dict(log.counts), 'log_window_complete': log.complete,
              'limitations': ['No transfer initiated by tool; phase is operator-supplied.', 'CPU/RSS/PSS are sampled estimates; ADB overhead not excluded.', 'Events are counts, not verified unique files or throughput.', 'No battery, thermal, or router-free certification; null means unavailable.']}
    result = json.dumps(report, indent=2) + '\n'
    if args.output:
        try:
            fd = os.open(args.output, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
            with os.fdopen(fd, 'w') as f:
                f.write(result)
        except OSError:
            p.exit(1, 'Unable to create new report; no existing file overwritten.\n')
        print('Report saved.', flush=True)
    else:
        print(result, end='')

if __name__ == '__main__':
    main()
