#!/usr/bin/env python3
"""Read-only shared-engine status, with no tokens, paths, names or contents in output."""
import argparse,json,time,urllib.request,urllib.error
from pathlib import Path

p=argparse.ArgumentParser();p.add_argument('--watch',type=int,default=0,help='Observe for up to 120 seconds');a=p.parse_args()
root=Path.home()/'Library/Application Support/DropShelfConnectNative'
if not 0<=a.watch<=120:p.error('--watch must be 0–120')
end=time.monotonic()+a.watch; last=None; previous=None
opener=urllib.request.build_opener(urllib.request.ProxyHandler({}))
class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self,*args,**kwargs):return None
opener.add_handler(NoRedirect())
while True:
    try:
        d=json.loads((root/'shared-engine.json').read_text());port=d['adminPort'];token=d['token']
        if type(port) is not int or not 1<=port<=65535 or not isinstance(token,str):raise ValueError()
        req=urllib.request.Request(f'http://127.0.0.1:{port}/status',headers={'Authorization':'Bearer '+token})
        with opener.open(req,timeout=4) as resp:s=json.load(resp)
        snap={'engine':d.get('engineVersion'),'macPaused':bool(s.get('macPaused')),
              'devices':[{'idSuffix':x['id'][-8:],'trusted':bool(x['permanent']),'online':bool(x['online']),'paused':bool(x.get('paused')),'state':x.get('connectionState') or ('offline' if not x['online'] else 'paused' if s.get('macPaused') or x.get('paused') else 'connected')} for x in s['devices']],
              'pendingIncoming':len(s.get('pending',[])), 'pendingOutgoing':sum(not x['done'] for x in s.get('offers',[])), 'cancelled':len(s.get('cancelledTransfers',[])) if 'cancelledTransfers' in s else 'unsupported', 'historyRevision':s.get('historyRevision')}
    except (OSError,ValueError,KeyError,TypeError,urllib.error.URLError):snap={'engine':'unavailable'}
    if snap!=previous:print(time.strftime('%H:%M:%S'),json.dumps(snap,separators=(',',':')),flush=True);previous=snap
    if time.monotonic()>=end:break
    time.sleep(min(1,max(0,end-time.monotonic())))
