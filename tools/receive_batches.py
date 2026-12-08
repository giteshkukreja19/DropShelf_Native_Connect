#!/usr/bin/env python3
"""Read-only diagnostic. Does not output filenames, paths, device IDs, tokens or clipboard contents."""
import argparse, collections, json, pathlib, time

def summarize(state, minutes, now=None):
    now = time.time() if now is None else now
    batches = collections.defaultdict(list)
    for ident, row in state.get('uploads', {}).items():
        if not row.get('done') or row.get('kind') == 'text' or row.get('created', 0) < now-minutes*60:
            continue
        batches[(row.get('owner'), row.get('batch'))].append((ident,row))
    print('Completed file batches:', len(batches))
    for (_, batch), rows in sorted(batches.items(),key=lambda x:max(r.get('created',0) for _,r in x[1]),reverse=True):
        counts=collections.Counter(r.get('sha') for _,r in rows if r.get('sha'))
        print('batch',batch, 'files', len(rows), 'distinct transfer IDs',len({i for i,_ in rows}), 'repeated content hashes',sum(n-1 for n in counts.values() if n>1))
        print('  transfer IDs:', ', '.join(i for i,_ in rows))
    return batches

def main():
    p=argparse.ArgumentParser(description=__doc__);p.add_argument('--minutes',type=int,default=30);p.add_argument('--state',type=pathlib.Path,default=pathlib.Path.home()/'Library/Application Support/DropShelfConnectNative/state.json');a=p.parse_args()
    if a.minutes<1: p.error('minutes must be positive')
    try: state=json.loads(a.state.read_text())
    except (OSError,ValueError) as e: raise SystemExit('Cannot read engine state: '+str(e))
    summarize(state,a.minutes)
if __name__=='__main__': main()
