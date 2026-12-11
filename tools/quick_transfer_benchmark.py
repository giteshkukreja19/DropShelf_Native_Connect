#!/usr/bin/env python3
"""Read-only single-file LAN benchmark. No credentials, file names or peer IDs exported."""
import argparse
import json
import os
from pathlib import Path
import time
from offline_baseline import ROOT, LogCounter, engine_snapshot

DIRECTIONS = {'mac-to-android': 'download.acknowledged', 'android-to-mac': 'upload.verified'}

def measure(direction, size, timeout):
    state, _ = engine_snapshot()
    if not state or state['online'] != 1 or state['mac_paused'] or state['phone_paused'] or state['incoming_pending'] != 0 or state['outgoing_pending'] != 0:
        raise RuntimeError('Need exactly one online, unpaused phone and empty engine queues.')
    log = LogCounter(ROOT / 'core.log')
    if not log.complete:
        raise RuntimeError('Engine log unavailable; no benchmark recorded.')
    print('GO: send exactly one file now; no other transfers.', flush=True)
    start = time.monotonic()
    event = DIRECTIONS[direction]
    while time.monotonic() - start < timeout:
        log.poll()
        if not log.complete:
            raise RuntimeError('Log changed or rotated; measurement invalid.')
        if log.counts.get(event, 0):
            elapsed = max(time.monotonic() - start, 0.001)
            # No IDs in log: cannot attribute an event independently to the chosen file.
            return {'direction': direction, 'user_reported_file_bytes': size, 'elapsed_to_first_event_seconds': round(elapsed, 3), 'observed_event': event, 'observed_event_count': log.counts[event], 'effective_MB_per_second_including_user_delay': round(size / 1_000_000 / elapsed, 3) if log.counts[event] == 1 else None, 'engine_version': state['version']}
        time.sleep(0.1)
    return {'direction': direction, 'user_reported_file_bytes': size, 'elapsed_to_first_event_seconds': None, 'observed_event': None, 'engine_version': state['version'], 'timed_out': True}

def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--direction', choices=DIRECTIONS, required=True)
    p.add_argument('--bytes', type=int, required=True, help='Exact size of the single test file')
    p.add_argument('--timeout', type=int, default=120)
    p.add_argument('--output', type=Path, required=True)
    a = p.parse_args()
    if not 0 < a.bytes <= 100 * 1024**3 or not 5 <= a.timeout <= 600:
        p.error('Use a positive file size up to 100 GiB and timeout 5–600 seconds.')
    if a.output.exists():
        p.error('Choose a new output filename.')
    input('Prepare one test file on the sending device. Press Enter immediately before sending: ')
    try:
        result = measure(a.direction, a.bytes, a.timeout)
        report = {'schema': 1, 'diagnostic_version': '1.2.15', **result, 'limitations': ['Includes operator reaction, selection, staging and verification time; not network wire speed.', 'File size supplied by operator; first matching event is not independently tied to a file ID.', 'Do not run concurrent transfers. Confirm the received file independently.']}
        fd = os.open(a.output, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600)
        with os.fdopen(fd, 'w') as f:
            json.dump(report, f, indent=2); f.write('\n')
        print(json.dumps(report, indent=2))
    except (RuntimeError, OSError) as e:
        p.exit(1, str(e) + '\n')

if __name__ == '__main__':
    main()
