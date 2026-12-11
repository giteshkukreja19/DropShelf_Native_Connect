#!/usr/bin/env python3
"""Isolated, portable beta transport. All peer requests use pinned TLS."""
import base64, binascii, math, unicodedata, sys, stat, argparse, fcntl, hashlib, hmac, http.server, ipaddress, json, os, re, secrets, shutil, socket, ssl, subprocess, threading, time, uuid
from pathlib import Path
from collections import OrderedDict
from itertools import chain
from urllib.parse import urlsplit, parse_qs

CHUNK = 8 * 1024 * 1024
DEFAULT_CHUNK = 4 * 1024 * 1024
SYNC_INTERVAL = 16 * 1024 * 1024
PAIR_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
ONLINE_LEASE = 15.0
LEGACY_LEASE = 15.0
UPLOAD_IDLE = 120.0
MAX_FILE = 100 * 1024**3
ID = re.compile(r'^[a-f0-9]{32}$')
HASH = re.compile(r'^[a-f0-9]{64}$')

ENGINE_VERSION = '0.50.0'
PAYLOAD_SHA256 = hashlib.sha256(Path(__file__).read_bytes()).hexdigest()
UI_SCHEMA = 1
# Declarative presentation only: no URLs, executable code, paths or raw HTTP routes.
# Native slots are the existing, host-owned complex controls.
UI_MANIFEST = {
    'schema': UI_SCHEMA, 'engineVersion': ENGINE_VERSION,
    'sections': [
        {'id':'pairing','title':'Pair Android','controls':[
            {'id':'pairingPanel','kind':'slot','slot':'pairing','label':'Pair Android'}]},
        {'id':'network','title':'Direct Wi-Fi','controls':[
            {'id':'networkHelp','kind':'text','label':'Share over a private local network without internet.'},
            {'id':'autoJoin','kind':'toggle','label':'Auto-join selected trusted phone','binding':'autoJoin'},
            {'id':'autoReturn','kind':'toggle','label':'Return to previous Wi-Fi after transfers','binding':'autoReturn'},
            {'id':'wifiAccess','kind':'button','label':'Allow Wi-Fi discovery','action':'host.wifiAccess'},
            {'id':'directPanel','kind':'slot','slot':'directNetwork','label':'Direct network status'}]},
        {'id':'devices','title':'Devices','controls':[
            {'id':'pause','kind':'toggle','label':'Pause connection','binding':'manualPause'},
            {'id':'devicePanel','kind':'slot','slot':'devices','label':'Paired devices'}]},
        {'id':'send','title':'Send to Android','controls':[
            {'id':'sendPanel','kind':'slot','slot':'sendShelf','label':'Send shelf'}]},
        {'id':'clipboard','title':'Clipboard','controls':[
            {'id':'autoCopy','kind':'toggle','label':'Phone → Mac: automatically receive copied text','binding':'autoCopy'},
            {'id':'autoSend','kind':'toggle','label':'Mac → Phone: automatically send copied text','binding':'autoSend'},
            {'id':'clipboardHelp','kind':'text','label':'Text only, trusted devices and local Wi-Fi. On Android, automatic sending requires the selected DropShelf Keyboard; manual clipboard sharing is available with other keyboards. Turn off sync before copying private information.'},
            {'id':'sendClipboard','kind':'button','label':'Send clipboard to phone','action':'host.sendClipboard'}]},
        {'id':'history','title':'Receiving shelves','controls':[
            {'id':'historyPanel','kind':'slot','slot':'receivedHistory','label':'Received files'},
            {'id':'receivedFolder','kind':'button','label':'Received folder','action':'host.receivedFolder'},
            {'id':'clearHistory','kind':'button','label':'Clear history (keep files)','action':'engine.clearHistory','confirmation':True}]},
        {'id':'diagnostics','title':'Engine health & diagnostics','controls':[
            {'id':'diagnosticsPanel','kind':'slot','slot':'diagnostics','label':'Connection diagnostics'},
            {'id':'engineHealthHelp','kind':'text','label':'Run a local engine health check. The result is recorded in diagnostic logs.'},
            {'id':'engineHealth','kind':'button','label':'Check engine health','action':'engine.checkHealth','confirmation':True},
            {'id':'openLogs','kind':'button','label':'Open logs','action':'host.openLogs'},
            {'id':'clearLogs','kind':'button','label':'Clear diagnostic logs','action':'engine.clearLogs','confirmation':True}]}
    ],
    'pages':[{'id':'pageDevices','title':'Devices','sectionIDs':['pairing','network','devices']},
             {'id':'pageSharing','title':'Sharing','sectionIDs':['send','clipboard']},
             {'id':'pageHistory','title':'History','sectionIDs':['history']},
             {'id':'pageLogs','title':'Logs','sectionIDs':['diagnostics']}],
    'shelfActions':[{'id':'sendAndroid','label':'Send to Android','action':'host.sendShelfSelection'}]
}

# Optional signed presentation extension; legacy UI schema stays 1.
UI_MANIFEST['uiV2'] = {'schema': 2,
 'engineVersion': ENGINE_VERSION,
 'sections': [{'id': 'pairing',
               'title': 'Pair Android',
               'controls': [{'id': 'pairingPanel',
                             'kind': 'slot',
                             'slot': 'pairing',
                             'label': 'Pair Android'}]},
              {'id': 'network',
               'title': 'Direct Wi-Fi',
               'controls': [{'id': 'networkHelp',
                             'kind': 'text',
                             'label': 'Share over a private local network without internet.'},
                            {'id': 'autoJoin',
                             'kind': 'toggle',
                             'label': 'Auto-join selected trusted phone',
                             'binding': 'autoJoin'},
                            {'id': 'autoReturn',
                             'kind': 'toggle',
                             'label': 'Return to previous Wi-Fi after transfers',
                             'binding': 'autoReturn'},
                            {'id': 'wifiAccess',
                             'kind': 'button',
                             'label': 'Allow Wi-Fi discovery',
                             'action': 'host.wifiAccess'},
                            {'id': 'directPanel',
                             'kind': 'slot',
                             'slot': 'directNetwork',
                             'label': 'Direct network status'}]},
              {'id': 'devices',
               'title': 'Devices',
               'controls': [{'id': 'pause',
                             'kind': 'toggle',
                             'label': 'Pause connection',
                             'binding': 'manualPause'},
                            {'id': 'devicePanel',
                             'kind': 'slot',
                             'slot': 'devices',
                             'label': 'Paired devices'},
                            {'id': 'batteryPanel',
                             'kind': 'capability',
                             'capability': 'deviceBattery',
                             'label': 'Battery & charging'},
                            {'id': 'notificationPanel',
                             'kind': 'capability',
                             'capability': 'notificationCounts',
                             'label': 'Notification counts'}]},
              {'id': 'send',
               'title': 'Send to Android',
               'controls': [{'id': 'sendPanel', 'kind': 'slot', 'slot': 'sendShelf', 'label': 'Send shelf'},
                            {'id': 'multiSendPanel',
                             'kind': 'capability',
                             'capability': 'multiRecipient',
                             'label': 'Send to multiple devices'},
                            {'id': 'remoteFilesPanel',
                             'kind': 'capability',
                             'capability': 'remoteFiles',
                             'label': 'Browse shared phone files'}]},
              {'id': 'clipboard',
               'title': 'Clipboard',
               'controls': [{'id': 'autoCopy',
                             'kind': 'toggle',
                             'label': 'Phone → Mac: automatically receive copied text',
                             'binding': 'autoCopy'},
                            {'id': 'autoSend',
                             'kind': 'toggle',
                             'label': 'Mac → Phone: automatically send copied text',
                             'binding': 'autoSend'},
                            {'id': 'clipboardHelp',
                             'kind': 'text',
                             'label': 'Text only, trusted devices and local Wi-Fi. On Android, automatic '
                                      'sending requires the selected DropShelf Keyboard; manual clipboard '
                                      'sharing is available with other keyboards. Turn off sync before '
                                      'copying private information.'},
                            {'id': 'sendClipboard',
                             'kind': 'button',
                             'label': 'Send clipboard to phone',
                             'action': 'host.sendClipboard'},
                            {'id': 'clipboardHistoryPanel',
                             'kind': 'capability',
                             'capability': 'clipboardHistory',
                             'label': 'Clipboard history'},
                            {'id': 'linkHandoffPanel',
                             'kind': 'capability',
                             'capability': 'linkHandoff',
                             'label': 'Link Handoff'}]},
              {'id': 'history',
               'title': 'Transfer history',
               'controls': [{'id': 'activityPanel',
                             'kind': 'capability',
                             'capability': 'transferActivity',
                             'label': 'Transfer activity'},
                            {'id': 'cancelPanel',
                             'kind': 'capability',
                             'capability': 'transferCancellation',
                             'label': 'Cancel transfer batch'},
                            {'id': 'historyPanel',
                             'kind': 'slot',
                             'slot': 'receivedHistory',
                             'label': 'Received files'},
                            {'id': 'receivedFolder',
                             'kind': 'button',
                             'label': 'Received folder',
                             'action': 'host.receivedFolder'},
                            {'id': 'clearHistory',
                             'kind': 'button',
                             'label': 'Clear history (keep files)',
                             'action': 'engine.clearHistory',
                             'confirmation': True},
                            {'id': 'storagePanel',
                             'kind': 'capability',
                             'capability': 'receiveStorage',
                             'label': 'Receiving folder'}]},
              {'id': 'diagnostics',
               'title': 'Engine health & diagnostics',
               'controls': [{'id': 'diagnosticsPanel',
                             'kind': 'slot',
                             'slot': 'diagnostics',
                             'label': 'Connection diagnostics'},
                            {'id': 'engineHealthHelp',
                             'kind': 'text',
                             'label': 'Run a local engine health check. The result is recorded in diagnostic '
                                      'logs.'},
                            {'id': 'engineHealth',
                             'kind': 'button',
                             'label': 'Check engine health',
                             'action': 'engine.checkHealth',
                             'confirmation': True},
                            {'id': 'openLogs',
                             'kind': 'button',
                             'label': 'Open logs',
                             'action': 'host.openLogs'},
                            {'id': 'clearLogs',
                             'kind': 'button',
                             'label': 'Clear diagnostic logs',
                             'action': 'engine.clearLogs',
                             'confirmation': True}]}],
 'pages': [{'id': 'pageDevices', 'title': 'Devices', 'sectionIDs': ['pairing', 'network', 'devices']},
           {'id': 'pageSharing', 'title': 'Sharing', 'sectionIDs': ['send', 'clipboard']},
           {'id': 'pageHistory', 'title': 'History', 'sectionIDs': ['history']},
           {'id': 'pageLogs', 'title': 'Logs', 'sectionIDs': ['diagnostics']}],
 'shelfActions': [{'id': 'sendAndroid', 'label': 'Send to Android', 'action': 'host.sendShelfSelection'}]}

def component_info():
    return {'engineVersion':ENGINE_VERSION,'payloadSHA256':PAYLOAD_SHA256,'uiSchema':UI_SCHEMA,'adminAPI':1,
            'peerProtocol':1,'stateFormat':1,'androidBaseline':'0.42.0','maintenanceAPI':3,'activationHoldAPI':1,'gracefulShutdownAPI':1,'updateContractAPI':1,'receiveStorageAPI':1,'clipboardAPI':2,'bluetoothClipboardAPI':1,'bluetoothDirectOfferAPI':1,'transferCancelAPI':1,'transferControlAPI':1,'devicePrivacyAPI':1,'deviceStorageAPI':1,'deviceStateAPI':1,'remoteFilesAPI':1,'remoteCatalogAPI':1,'remotePreviewAPI':1,'deviceTelemetryAPI':1,'uiManifestExtension':2}

LOG_LOCK = threading.Lock()

def log(event):
    with LOG_LOCK:
        print(time.strftime("%Y-%m-%dT%H:%M:%SZ",time.gmtime()),event,flush=True)

def clear_log(path):
    # Reset the actual inherited file descriptors, not a second handle whose
    # truncation would leave the writer at its old offset (sparse log holes).
    with LOG_LOCK:
        try:
            expected = path.stat()
            streams = (sys.stdout, sys.stderr)
            fds = [stream.fileno() for stream in streams]
            for fd in fds:
                st = os.fstat(fd)
                if not stat.S_ISREG(st.st_mode) or (st.st_dev, st.st_ino) != (expected.st_dev, expected.st_ino):
                    raise Fault(409,'Diagnostic log is not attached to the running core')
            for stream in streams: stream.flush()
            os.ftruncate(fds[0],0)
            for fd in fds: os.lseek(fd,0,os.SEEK_SET)
        except OSError:
            raise Fault(500,'Could not clear diagnostic log')
    return {'ok':True}

def digest(p):
    h = hashlib.sha256()
    with open(p, 'rb') as f:
        for b in iter(lambda: f.read(1024*1024), b''): h.update(b)
    return h.hexdigest()

def file_identity(st):
    return (st.st_dev, st.st_ino, st.st_size, st.st_mtime_ns, st.st_ctime_ns)

def open_regular(path):
    # No leaf symlink, FIFO or device access; use the opened descriptor for checks and I/O.
    try:
        fd=os.open(path,os.O_RDONLY|os.O_NOFOLLOW|os.O_NONBLOCK)
        f=os.fdopen(fd,'rb')
    except OSError: raise Fault(409,'Original source missing or changed')
    if not stat.S_ISREG(os.fstat(f.fileno()).st_mode):
        f.close(); raise Fault(409,'Only regular source files are supported')
    return f

def offer_identity_matches(v,st):
    if not stat.S_ISREG(st.st_mode) or (st.st_size,st.st_mtime_ns)!=(v['size'],v['mtime']): return False
    # Existing 0.49 receipts remain readable. Newly queued files bind full identity.
    return 'sourceIdentity' not in v or list(file_identity(st))==v['sourceIdentity']

def atom(p, data):
    tmp = p.with_suffix('.tmp')
    with open(tmp, 'w') as f:
        os.chmod(tmp, 0o600); json.dump(data, f); f.flush(); os.fsync(f.fileno())
    os.replace(tmp, p)

def clean_name(n):
    n = str(n).replace('\\', '/').split('/')[-1].replace('\x00','')
    n = ''.join(c for c in n if ord(c) >= 32 and c != '\x7f').strip()
    return (n.encode('utf-8')[:180].decode('utf-8','ignore') or 'File') if n not in ('', '.', '..') else 'File'

def addresses():
    result = []
    try:
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM); s.connect(('192.0.2.1', 9)); result.append(s.getsockname()[0]); s.close()
    except OSError: pass
    try:
        out = subprocess.check_output(['/sbin/ifconfig'], text=True, stderr=subprocess.DEVNULL)
        result.extend(re.findall(r'\binet (\d+\.\d+\.\d+\.\d+)', out))
    except (OSError, subprocess.SubprocessError): pass
    return list(dict.fromkeys(x for x in result if not ipaddress.ip_address(x).is_loopback))

class Fault(Exception):
    def __init__(self, code, msg): self.code, self.msg = code, msg

def strict_json_object(data):
    """Reject ambiguous or pathological control messages before dispatch."""
    def pairs(items):
        result={}
        for key,value in items:
            if key in result: raise ValueError('Duplicate JSON key')
            result[key]=value
        return result
    def invalid_constant(value): raise ValueError('Non-finite JSON number')
    try:
        value=json.loads(data,object_pairs_hook=pairs,parse_constant=invalid_constant)
        if not isinstance(value,dict): raise ValueError('Expected object')
        stack=[(value,0)]; count=0
        while stack:
            item,depth=stack.pop(); count+=1
            if depth>16 or count>10000: raise ValueError('JSON complexity limit')
            if isinstance(item,dict):
                if len(item)>10000-count-len(stack): raise ValueError('JSON complexity limit')
                stack.extend((v,depth+1) for v in item.values())
            elif isinstance(item,list):
                if len(item)>10000-count-len(stack): raise ValueError('JSON complexity limit')
                stack.extend((v,depth+1) for v in item)
            elif isinstance(item,float) and not math.isfinite(item): raise ValueError('Non-finite JSON number')
        return value
    except (ValueError,RecursionError): raise Fault(400,'Invalid JSON')

class RejectionLogBudget:
    """Limit untrusted error traffic to one line per interval and status."""
    def __init__(self,clock=time.monotonic): self.clock=clock; self.last={}; self.lock=threading.Lock()
    def allow(self,code):
        if code not in (400,401,403,404,405,409,410,411,413,417,422,429,500,503,507): return False
        if code==429: return False
        with self.lock:
            now=self.clock(); last=self.last.get(code)
            if last is not None and now-last<5: return False
            self.last[code]=now; return True
REJECTION_LOG=RejectionLogBudget()

class RemoteFiles:
    """Volatile, explicitly published file metadata. No paths or file access."""
    TTL=300
    MAX_FILES=50
    MAX_SESSIONS=32
    def __init__(self, core):
        self.core=core; self.sessions={}
    def prune(self):
        now=time.monotonic(); c=self.core
        for owner, session in list(self.sessions.items()):
            if owner not in c.state['devices'] or session['expires']<=now or c.mac_paused or c.phone_paused.get(owner,False):
                self.sessions.pop(owner,None)
    def trusted(self,owner):
        if not isinstance(owner,str) or not ID.fullmatch(owner) or owner not in self.core.state['devices']:
            raise Fault(403,'Trusted pairing required')
    def permitted(self,owner):
        self.trusted(owner)
        self.core.require_privacy(owner,'remoteFiles');self.core.require_privacy(owner,'receiveFiles')
        if self.core.mac_paused or self.core.phone_paused.get(owner,False): raise Fault(409,'Connection paused')
    def publish(self,owner,obj):
        self.prune(); self.permitted(owner)
        if set(obj)!={'files'} or not isinstance(obj['files'],list) or not 1<=len(obj['files'])<=self.MAX_FILES: raise Fault(400,'Select 1–50 files')
        items={}; preview_count=0
        for item in obj['files']:
            if not isinstance(item,dict) or not {'id','name'}<=set(item)<= {'id','name','size','media','folder','thumbnail'}: raise Fault(400,'Invalid file metadata')
            key,name=item['id'],item['name']
            if not isinstance(key,str) or not ID.fullmatch(key) or key in items or not isinstance(name,str) or not name or name!=clean_name(name) or len(name.encode('utf-8'))>180:
                raise Fault(400,'Invalid file metadata')
            entry={'id':key,'name':name}
            if 'size' in item:
                if type(item['size']) is not int or not 0<=item['size']<=2**63-1: raise Fault(400,'Invalid file size')
                entry['size']=item['size']
            if 'media' in item:
                if item['media'] not in ('image','video','other'): raise Fault(400,'Invalid media type')
                entry['media']=item['media']
            if 'folder' in item:
                folder=item['folder']
                if not self.valid_folder(folder): raise Fault(400,'Invalid folder label')
                if folder: entry['folder']=folder
            if 'thumbnail' in item:
                thumbnail=item['thumbnail']; preview_count+=1
                if entry.get('media') not in ('image','video') or preview_count>12 or not isinstance(thumbnail,str) or len(thumbnail)>10924: raise Fault(400,'Invalid thumbnail')
                try: raw=base64.b64decode(thumbnail,validate=True)
                except (ValueError,binascii.Error): raise Fault(400,'Invalid thumbnail')
                if not 4<=len(raw)<=8192 or not raw.startswith(b'\xff\xd8\xff') or not raw.endswith(b'\xff\xd9'): raise Fault(400,'Invalid thumbnail')
                entry['thumbnail']=thumbnail
            items[key]=entry
        if owner not in self.sessions and len(self.sessions)>=self.MAX_SESSIONS: raise Fault(429,'Too many browsing sessions')
        grant=uuid.uuid4().hex
        self.sessions[owner]={'grant':grant,'files':items,'expires':time.monotonic()+self.TTL,'request':None}
        return {'grant':grant,'expiresIn':self.TTL}
    def revoke(self,owner,obj):
        if set(obj)!={'grant'} or not isinstance(obj['grant'],str) or not ID.fullmatch(obj['grant']): raise Fault(400,'Invalid grant')
        session=self.sessions.get(owner)
        if session and session['grant']==obj['grant']: self.sessions.pop(owner,None)
        return {'ok':True}
    def get(self,owner):
        self.prune(); self.permitted(owner)
        session=self.sessions.get(owner)
        if not session: raise Fault(404,'No active phone browsing permission')
        return session
    @staticmethod
    def valid_folder(value):
        if not isinstance(value,str): return False
        try: return len(value.encode('utf-8'))<=512 and (not value or (len(value.split('/'))<=4 and all(part and part not in ('.','..') and part==clean_name(part) and len(part.encode('utf-8'))<=120 for part in value.split('/'))))
        except UnicodeError: return False
    def listing(self,obj):
        if not {'device'}<=set(obj)<= {'device','grant','query','kind','offset','limit','folder','previews'}: raise Fault(400,'Invalid device selection')
        owner=obj['device']; session=self.get(owner)
        if time.monotonic()-self.core.seen.get(owner,-1e9)>=ONLINE_LEASE: raise Fault(409,'Phone offline')
        result={'grant':session['grant'],'files':list(session['files'].values()),'expiresIn':max(0,int(session['expires']-time.monotonic())),'pending':session['request'] is not None}
        if set(obj)=={'device'}:
            result['files']=[{k:v for k,v in entry.items() if k not in ('folder','thumbnail')} for entry in result['files']]
            return result  # Legacy clients retain original shape.
        folder=obj.get('folder'); previews=obj.get('previews',False)
        if ('folder' in obj and not self.valid_folder(folder)) or type(previews) is not bool: raise Fault(400,'Invalid preview filter')
        folders=sorted({entry.get('folder','') for entry in result['files']},key=lambda name:(name.casefold(),name))
        if 'folder' in obj and folder not in folders: raise Fault(404,'Folder not in grant')
        if folder is not None: result['files']=[entry for entry in result['files'] if entry.get('folder','')==folder]
        if previews or 'folder' in obj: result['folders']=folders

        query=obj.get('query',''); kind=obj.get('kind','all'); offset=obj.get('offset',0); limit=obj.get('limit',20)
        if not isinstance(query,str) or len(query)>100 or any(ord(ch)<32 for ch in query) or kind not in ('all','image','video','media') or type(offset) is not int or not 0<=offset<=self.MAX_FILES or type(limit) is not int or not 1<=limit<=20: raise Fault(400,'Invalid catalog filter')
        if offset and 'grant' not in obj: raise Fault(400,'Pagination requires grant')
        if 'grant' in obj and obj['grant']!=session['grant']: raise Fault(404,'File permission expired')
        def category(entry):
            if 'media' in entry: return entry['media']
            ext=entry['name'].rsplit('.',1)[-1].lower() if '.' in entry['name'] else ''
            if ext in ('jpg','jpeg','png','heic','heif','webp','gif','tif','tiff','avif','bmp','dng'): return 'image'
            if ext in ('mp4','mov','mkv','webm','avi','m4v','3gp','mpeg','mpg'): return 'video'
            return 'other'
        rows=[entry for entry in result['files'] if query.casefold() in entry['name'].casefold() and (kind=='all' or category(entry)==kind or (kind=='media' and category(entry) in ('image','video')))]
        rows.sort(key=lambda entry:(entry['name'].casefold(),entry['id']))
        result['files']=[dict({k:v for k,v in entry.items() if (k!='thumbnail' or previews) and (k!='folder' or previews or folder is not None)},media=category(entry)) for entry in rows[offset:offset+limit]]
        result['total']=len(rows); result['nextOffset']=offset+limit if offset+limit<len(rows) else None
        return result
    def request(self,obj):
        if set(obj)!={'device','grant','file'} or any(not isinstance(obj[k],str) or not ID.fullmatch(obj[k]) for k in obj): raise Fault(400,'Invalid file request')
        owner=obj['device']; self.listing({'device':owner}); session=self.get(owner)
        if session['grant']!=obj['grant'] or obj['file'] not in session['files']: raise Fault(404,'File permission expired')
        if session['request']:
            if session['request']['file']==obj['file']: return {'ok':True,'request':session['request']['id']}
            raise Fault(409,'A request is already waiting for phone approval')
        request={'id':uuid.uuid4().hex,'file':obj['file']}; session['request']=request
        return {'ok':True,'request':request['id']}
    def inbox(self,owner,obj):
        if set(obj)!={'grant'}: raise Fault(400,'Invalid grant')
        session=self.get(owner)
        if session['grant']!=obj['grant']: raise Fault(404,'File permission expired')
        return {'request':session['request']}
    def resolve(self,owner,obj):
        if set(obj)!={'grant','request','approve'} or type(obj['approve']) is not bool: raise Fault(400,'Invalid approval')
        session=self.get(owner); request=session['request']
        if session['grant']!=obj['grant'] or not request or request['id']!=obj['request']: raise Fault(404,'Request expired')
        session['request']=None
        # A request is single-use even if delivery later fails. Existing upload queue
        # handles consented transfer retries; no new request is created automatically.
        return {'ok':True}

class DeviceTelemetry:
    """Opt-in volatile battery and notification counts; no message contents or persistence."""
    TTL=90
    MAX_DEVICES=32
    def __init__(self,core): self.core=core; self.samples={}
    def prune(self):
        c=self.core; now=time.monotonic()
        for owner,(expires,_) in list(self.samples.items()):
            if expires<=now or owner not in c.state['devices'] or c.mac_paused or c.phone_paused.get(owner,False): self.samples.pop(owner,None)
    def publish(self,owner,obj):
        self.prune(); c=self.core
        if owner not in c.state['devices']: raise Fault(403,'Trusted pairing required')
        if c.mac_paused or c.phone_paused.get(owner,False): raise Fault(409,'Connection paused')
        c.require_privacy(owner,'deviceStatus')
        if not set(obj)<= {'battery','notifications','storage'}: raise Fault(400,'Invalid device status')
        result={}
        if 'battery' in obj:
            b=obj['battery']
            if not isinstance(b,dict) or set(b)!={'percent','charging'} or type(b['percent']) is not int or not 0<=b['percent']<=100 or type(b['charging']) is not bool: raise Fault(400,'Invalid battery status')
            result['battery']=dict(b)
        if 'storage' in obj:
            d=obj['storage']
            if not isinstance(d,dict) or set(d)!={'availableBytes','totalBytes'} or any(type(v) is not int for v in d.values()) or not 0<=d['availableBytes']<=d['totalBytes']<=2**63-1 or d['totalBytes']==0:raise Fault(400,'Invalid device storage')
            result['storage']=dict(d)
        if 'notifications' in obj:
            n=obj['notifications']
            if not isinstance(n,list) or len(n)>12: raise Fault(400,'Invalid notification summary')
            seen=set(); items=[]
            for item in n:
                if not isinstance(item,dict) or set(item)!={'app','count'}: raise Fault(400,'Invalid notification summary')
                app,count=item['app'],item['count']
                if not isinstance(app,str) or not re.fullmatch(r'[A-Za-z0-9_]+(?:\.[A-Za-z0-9_]+)+',app) or len(app)>160 or app in seen or type(count) is not int or not 1<=count<=999: raise Fault(400,'Invalid notification summary')
                seen.add(app);items.append({'app':app,'count':count})
            result['notifications']=items
        if not result: self.samples.pop(owner,None); return {'ok':True}
        if owner not in self.samples and len(self.samples)>=self.MAX_DEVICES: raise Fault(429,'Too many device status sessions')
        self.samples[owner]=(time.monotonic()+self.TTL,result)
        return {'ok':True}
    def view(self,owner):
        sample=self.samples.get(owner)
        return sample[1] if sample and sample[0]>time.monotonic() else None

class MaintenanceGate:
    """Durable admission fence. Lock order: gate -> core or registry; never reverse.

    A reservation blocks new work, not continuation of previously accepted work.
    No wall-clock or lease timeout may release it. Only a matching cancel or held
    activation commit can remove the durable fence. Local admin is trusted.
    """
    def __init__(self, core, clock=time.monotonic):
        self.core=core; self.clock=clock; self.lock=threading.Lock(); self.active=0
        self.path=core.root/'maintenance-reservation-v1.json'
        self.record=None; self.roster=None; self.acknowledged=set(); self.activation_token=None; self.closing=False
        if self.path.exists() or self.path.is_symlink():
            st=self.path.lstat()
            if not stat.S_ISREG(st.st_mode) or st.st_uid!=os.getuid() or st.st_mode & 0o077 or st.st_size>16384:
                raise ValueError('Unsafe maintenance journal')
            rec=strict_json_object(self.path.read_bytes())
            if (set(rec)!={'schema','reservation','requestID','phase','clients','parents'} or type(rec['schema']) is not int or rec['schema']!=1 or
                not isinstance(rec['reservation'],str) or not re.fullmatch(r'[A-Za-z0-9_-]{43}',rec['reservation']) or
                not isinstance(rec['requestID'],str) or not ID.fullmatch(rec['requestID']) or rec['phase'] not in ('draining','stopping') or
                not isinstance(rec['clients'],dict) or len(rec['clients'])>64 or
                any(not ID.fullmatch(k) or type(v) is not int or v<2 for k,v in rec['clients'].items()) or
                not isinstance(rec['parents'],list) or len(rec['parents'])>64 or any(type(v) is not int or v<2 for v in rec['parents'])):
                raise ValueError('Invalid maintenance journal; recovery required')
            self.record=rec
    def sync_dir(self):
        fd=os.open(self.core.root,os.O_RDONLY)
        try: os.fsync(fd)
        finally: os.close(fd)
    def persist(self, rec):
        # On uncertain fsync failure remain fenced in memory; never silently reopen.
        self.record=rec
        atom(self.path,rec); self.sync_dir()
    def clear(self):
        self.path.unlink(missing_ok=True); self.sync_dir()
        self.record=None; self.roster=None; self.acknowledged.clear()
    def restore_registry(self):
        if self.record:
            self.core.client_registry.freeze(self.record['clients'],self.record['parents'])
    def hold_startup(self, token):
        if not isinstance(token,str) or not re.fullmatch(r'[A-Za-z0-9_-]{43,128}',token): raise ValueError('Invalid activation secret')
        with self.lock: self.activation_token=token
    def startup_held(self):
        with self.lock: return self.activation_token is not None
    def commit_startup(self, obj):
        with self.lock:
            token=obj.get('activationToken')
            if set(obj)!={'activationToken','payloadSHA256'} or not isinstance(token,str) or obj.get('payloadSHA256')!=PAYLOAD_SHA256 or self.activation_token is None or not hmac.compare_digest(token,self.activation_token):
                raise Fault(409,'Activation proof rejected')
            if self.closing or (self.record and self.record['phase']!='stopping'): raise Fault(409,'Previous maintenance not drained')
            if self.record: self.clear(); self.core.client_registry.thaw()
            self.activation_token=None
            return {'ok':True,'payloadSHA256':PAYLOAD_SHA256}
    def abort_startup(self,obj):
        with self.lock:
            token=obj.get('activationToken')
            if set(obj)!={'activationToken','payloadSHA256'} or not isinstance(token,str) or obj.get('payloadSHA256')!=PAYLOAD_SHA256 or self.activation_token is None or not hmac.compare_digest(token,self.activation_token) or self.closing:
                raise Fault(409,'Activation proof rejected')
            self.closing=True
            return {'ok':True,'shutdownAccepted':True}
    def enter(self, admin, method, path):
        with self.lock:
            if self.activation_token is not None or self.closing: raise Fault(503,'Engine maintenance in progress')
            draining=self.record is not None
            if draining:
                if self.record['phase']!='draining': raise Fault(503,'Engine shutdown reserved')
                admin_ok={('POST','/approve'),('POST','/clipboard-read'),('POST','/clipboard-receive'),('POST','/transfer-cancel'),('POST','/pending-dismiss'),('POST','/direct-join'),('POST','/transfer-control')}
                peer_ok={('GET','/v1/ping'),('GET','/v1/offers'),('POST','/v1/uploads'),('POST','/v1/pair'),('POST','/v1/claim'),('POST','/v1/transfer-cancel'),('POST','/v1/clipboard-read'),('GET','/v1/clipboard'),('POST','/v1/direct-return'),('POST','/v1/remote-files/inbox'),('POST','/v1/remote-files/resolve'),('POST','/v1/remote-files/revoke')}
                continuation=bool(re.fullmatch(r'/v1/(uploads|offers)/[a-f0-9]{32}(?:/finish)?',path))
                if (method,path) not in (admin_ok if admin else peer_ok) and not (not admin and continuation):
                    raise Fault(503,'Engine draining; new work blocked')
            self.active+=1
            return draining
    def leave(self):
        with self.lock: self.active-=1
    def blockers(self):
        c=self.core
        with c.lock:
            now=time.time(); c.clipboard_prune()
            return {'uploads':sum(not v.get('done') and not v.get('cancelled') and (not v.get('pending_hidden') or bool(c.upload_inflight.get(k))) for k,v in c.state['uploads'].items()),
                    'offers':sum(not v.get('done') and not v.get('cancelled') for v in c.state['offers'].values()),
                    'uploadRequests':sum(c.upload_inflight.values()),
                    'pairing':sum(v[1]>now for v in c.invites.values())+sum(v['expires']>now for v in c.pairings.values()),
                    'temporarySessions':sum(v['expires']>now for v in c.sessions.values()),
                    'clipboard':sum(map(len,c.clipboard.values())),
                    'directTransition':int(bool(c.current_join() or c.current_return())),
                    'remoteRequests':sum(bool(v.get('request')) and v.get('expires',0)>time.monotonic() for v in c.remote_files.sessions.values())}
    def drained(self): return not self.active and not any(self.blockers().values())
    def snapshot(self):
        with self.lock:
            blockers=self.blockers()
            return {'reserved':bool(self.record),'requestID':self.record['requestID'] if self.record else None,
                    'phase':self.record['phase'] if self.record else 'idle','inFlight':self.active,'blockers':blockers,
                    'drained':not self.active and not any(blockers.values()),'expiresIn':None,'durable':True,
                    'activationAllowed':False,'startupHeld':self.activation_token is not None,'shutdownAccepted':self.closing}
    def owned(self,obj):
        token=obj.get('reservation')
        if not isinstance(token,str) or not self.record or not hmac.compare_digest(token,self.record['reservation']): raise Fault(409,'Maintenance reservation not owned')
    def begin(self,obj):
        if set(obj) not in (set(),{'requestID'}) or ('requestID' in obj and (not isinstance(obj['requestID'],str) or not ID.fullmatch(obj['requestID']))): raise Fault(400,'Invalid maintenance request')
        with self.lock:
            if self.activation_token is not None or self.closing: raise Fault(409,'Engine unavailable for maintenance')
            if self.record:
                if obj.get('requestID')!=self.record['requestID']: raise Fault(409,'Another maintenance reservation exists')
                # Re-persist before returning so a previous failed write is not mistaken for durable success.
                self.persist(self.record)
            else:
                registry=self.core.client_registry; registry.freeze(); roster=registry.roster()
                self.persist({'schema':1,'reservation':secrets.token_urlsafe(32),'requestID':obj.get('requestID',uuid.uuid4().hex),'phase':'draining','clients':roster['clients'],'parents':roster['parents']})
            return {'reservation':self.record['reservation'],'requestID':self.record['requestID'],'expiresIn':None,'durable':True,'activationAllowed':False}
    def cancel(self,obj):
        with self.lock:
            self.owned(obj)
            if self.closing or self.activation_token is not None: raise Fault(409,'Shutdown already accepted or startup held')
            self.clear(); self.core.client_registry.thaw()
            return {'ok':True}
    def lease(self,client,pid):
        with self.lock:
            if self.closing or self.activation_token is not None or (self.record and self.record['phase']=='stopping'): raise Fault(503,'Engine shutdown pending')
            result=self.core.client_registry.touch(client,pid)
            if self.record:
                roster=self.core.client_registry.roster()
                if roster['clients']!=self.record['clients'] or roster['parents']!=self.record['parents']:
                    self.persist(dict(self.record,clients=roster['clients'],parents=roster['parents']))
                result.update(maintenance=True,requestID=self.record['requestID'])
            return result
    def readiness(self,obj,operation):
        fields={'reservation','client','pid'} if operation=='ack' else {'reservation'}
        if set(obj)!=fields: raise Fault(400,'Invalid readiness request')
        with self.lock:
            self.owned(obj)
            if self.closing or self.activation_token is not None or self.record['phase']!='draining': raise Fault(409,'Not draining')
            roster=self.core.client_registry.roster()
            if operation=='prepare':
                if not self.drained(): raise Fault(409,'Waiting for accepted work to finish')
                if self.roster!=roster: self.roster=roster; self.acknowledged.clear()
            elif self.roster is None or self.roster!=roster: raise Fault(409,'Client roster changed; prepare again')
            if operation=='ack':
                client=obj['client']; pid=obj['pid']
                if not isinstance(client,str) or type(pid) is not int or roster['clients'].get(client)!=pid: raise Fault(409,'Client not in prepared roster')
                self.acknowledged.add(client)
            return self.ready_result(roster)
    def ready_result(self,roster):
        return {'clients':[{'client':k,'pid':v} for k,v in sorted(roster['clients'].items())],
                'acknowledged':sorted(self.acknowledged),'allClientsReady':not roster['unregisteredParent'] and set(roster['clients'])==self.acknowledged,
                'unregisteredParent':roster['unregisteredParent'],'expiresIn':None,'activationAllowed':False}
    def shutdown(self,obj):
        if set(obj)!={'reservation'}: raise Fault(400,'Invalid shutdown request')
        with self.lock:
            self.owned(obj)
            if self.closing or self.activation_token is not None or self.record['phase']!='draining': raise Fault(409,'Shutdown already accepted or not draining')
            roster=self.core.client_registry.roster()
            if self.roster is None or roster!=self.roster or not self.ready_result(roster)['allClientsReady'] or not self.drained(): raise Fault(409,'Waiting for transfers and client readiness')
            # Flush existing metadata before durable stop intent. No ordinary work can enter here.
            self.sync_dir()
            self.persist(dict(self.record,phase='stopping',clients=roster['clients'],parents=roster['parents']))
            self.closing=True
            return {'ok':True,'shutdownAccepted':True,'requestID':self.record['requestID']}
    def idle_exit(self):
        with self.lock:
            if self.record or self.activation_token or self.closing or not self.drained(): return False
            self.closing=True; return True

class PairAttemptBudget:
    """Fixed-window failure budget; caller holds Core.lock. Never retains credentials."""
    def __init__(self, clock=time.monotonic, limit=12, window=60, capacity=256):
        self.clock=clock; self.limit=limit; self.window=window; self.capacity=capacity
        self.entries=OrderedDict()
    def check(self, key):
        now=self.clock(); entry=self.entries.get(key)
        if entry and now>=entry[0]: self.entries.pop(key); entry=None
        if entry and entry[1]>=self.limit: raise Fault(429,'Too many pairing attempts; wait one minute')
    def failed(self, key):
        now=self.clock(); expiry,count=self.entries.pop(key,(now+self.window,0))
        if now>=expiry: expiry,count=now+self.window,0
        self.entries[key]=(expiry,count+1)
        while len(self.entries)>self.capacity: self.entries.popitem(last=False)

class Core:
    def __init__(self, root):
        self.root = Path(root); self.root.mkdir(mode=0o700, parents=True, exist_ok=True); os.chmod(self.root,0o700)
        self.received = self.root/'Received'; self.received.mkdir(mode=0o700, exist_ok=True)
        self.files = self.received/'Files'; self.files.mkdir(mode=0o700, exist_ok=True)
        self.partial = self.root/'Partial'; self.partial.mkdir(mode=0o700, exist_ok=True)
        self.lock = threading.RLock(); self.presence_lock = threading.RLock(); self.invites = {}; self.pairings = {}; self.sessions = {}; self.seen = {}; self.heartbeat_peers = set()
        self.statepath = self.root/'state.json'
        self.state = json.loads(self.statepath.read_text()) if self.statepath.exists() else {'id':uuid.uuid4().hex,'devices':{},'uploads':{},'offers':{}}
        self.history_revision = uuid.uuid4().hex; self._pending_ids = None; self._offers_cache = None
        self.save(); self.cert = self.root/'cert.pem'; self.key = self.root/'key.pem'
        if not self.cert.exists() or not self.key.exists():
            subprocess.run(['openssl','req','-x509','-newkey','rsa:2048','-nodes','-days','3650','-subj','/CN=DropShelf Connect Native','-keyout',str(self.key),'-out',str(self.cert)],check=True,stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
        os.chmod(self.key,0o600); self.pin = hashlib.sha256(ssl.PEM_cert_to_DER_cert(self.cert.read_text())).hexdigest()
        self.service = 'DSConnect-'+self.state['id'][:12]
        self._addresses=[]; self._addresses_at=-100.0
        self.pair_ad = None; self.pair_timer = None; self.routes = {}; self.join_offer = None; self.return_offer = None
        self.clipboard = {"to_phone": {}, "to_mac": {}}
        self.upload_activity = {}; self.upload_inflight = {}
        self.mac_paused = False; self.window_open = True; self.phone_paused = {}
        self.maintenance = MaintenanceGate(self)
        self.pair_attempts = PairAttemptBudget()
        self.remote_files=RemoteFiles(self)
        self.telemetry=DeviceTelemetry(self)
    def save(self):
        # Invalidate before writing: even a failed disk write cannot leave stale caches.
        self.history_revision = uuid.uuid4().hex
        self._pending_ids = None
        self._offers_cache = None
        atom(self.statepath,self.state)
    def history_snapshot(self):
        # The single Mac client keeps the completed rows. Don't retain a second
        # complete copy in the core; build only when the revision changes.
        return ([dict(v,id=k) for k,v in self.state['uploads'].items() if v.get('done') and not v.get('history_hidden')],
                [dict(v,id=k) for k,v in self.state['offers'].items() if not v.get('cancelled')])
    def pending_ids(self):
        if self._pending_ids is None:
            self._pending_ids = [k for k,v in self.state['uploads'].items() if not v.get('done') and not v.get('pending_hidden')]
        return self._pending_ids
    def pending_offers(self, owner):
        if not self.privacy(owner)['sendFiles']:return []
        if self._offers_cache is None:
            groups = {}
            for k,v in self.state['offers'].items():
                if not v['done'] and not v.get('cancelled') and not v.get('transferPaused'):
                    groups.setdefault(v['owner'],[]).append(k)
            self._offers_cache = groups
        return [{'id':k,**{a:v[a] for a in ('name','size','sha','batch')},'kind':v.get('kind','file')}
                for k in self._offers_cache.get(owner,[]) for v in (self.state['offers'][k],)]
    def auth(self, bearer):
        if not bearer.startswith('Bearer '): raise Fault(401,'Pair first')
        token=bearer[7:]
        if not re.fullmatch(r'[A-Za-z0-9_-]{43}',token): raise Fault(401,'Pairing expired or revoked')
        hashed = hashlib.sha256(token.encode('ascii')).hexdigest()
        now=time.time()
        with self.presence_lock:
            for key,d in chain(self.state['devices'].items(), self.sessions.items()):
                if hmac.compare_digest(d['hash'],hashed) and d.get('expires',now+1)>now:
                    self.seen[key]=time.monotonic(); return key
        raise Fault(401,'Pairing expired or revoked')
    def revoke(self, key):
        # Called under the core lock. Persist revocation before acknowledging it.
        if not isinstance(key,str) or not ID.fullmatch(key): raise Fault(400,'Invalid device ID')
        with self.presence_lock:
            device=self.state['devices'].pop(key,None); session=self.sessions.pop(key,None)
            changed=[]
            for v in self.state['offers'].values():
                if v['owner']==key and not v['done'] and not v.get('cancelled'):
                    v['cancelled']=True; changed.append((v,'cancelled'))
            for v in self.state['uploads'].values():
                if v['owner']==key and not v.get('done'):
                    for field in ('pending_hidden','cancelled'):
                        if not v.get(field): v[field]=True; changed.append((v,field))
            try: self.save()
            except OSError:
                if device is not None: self.state['devices'][key]=device
                if session is not None: self.sessions[key]=session
                for v,field in changed: v.pop(field,None)
                raise Fault(500,'Could not persist unpairing')
            self.seen.pop(key,None); self.heartbeat_peers.discard(key); self.routes.pop(key,None); self.phone_paused.pop(key,None)
        if self.join_offer and self.join_offer['device']==key: self.join_offer=None
        if self.return_offer and self.return_offer['device']==key: self.return_offer=None
        self.clipboard_prune()
        self.remote_files.sessions.pop(key,None)
        self.telemetry.samples.pop(key,None)
        log('pair.revoked')
        return {'ok':True}
    def stop_pair_ad(self):
        if self.pair_timer: self.pair_timer.cancel(); self.pair_timer=None
        if self.pair_ad:
            try:
                self.pair_ad.terminate(); self.pair_ad.wait(timeout=2)
            except (OSError,subprocess.TimeoutExpired): pass
            self.pair_ad=None
    def publish_pair_ad(self, secret):
        # The random invite itself is never advertised. The HMAC binds the public TLS pin
        # and service identity to the out-of-band code; discovery alone cannot assert trust.
        name='DS-'+hashlib.sha256(secret.encode('ascii')).hexdigest()[:32]
        proof=hmac.new(secret.encode('ascii'),('DS16|'+self.pin+'|'+self.service).encode('ascii'),hashlib.sha256).hexdigest()
        if shutil.which('dns-sd'):
            self.pair_ad=subprocess.Popen(['dns-sd','-R',name,'_dspair._tcp','local.',str(self.port),'pin='+self.pin,'svc='+self.service,'proof='+proof],stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
        def expire():
            with self.lock:
                if secret in self.invites:
                    self.invites.pop(secret,None); self.stop_pair_ad()
        self.pair_timer=threading.Timer(120,expire); self.pair_timer.daemon=True; self.pair_timer.start()
        return name,proof
    def invite(self, obj):
        self.stop_pair_ad()
        if obj.get('opaque') is True:
            secret=''.join(secrets.choice(PAIR_ALPHABET) for _ in range(12))
            self.invites.clear(); self.pairings.clear(); self.invites[secret]=(bool(obj.get('permanent')),time.time()+120)
            self.publish_pair_ad(secret)
            return {'code':'-'.join(secret[i:i+4] for i in range(0,12,4)), 'expiresIn':120}
        host = str(obj.get('host',''))
        try:
            ip = ipaddress.IPv4Address(host)
            if ip.is_multicast or ip.is_unspecified: raise ValueError()
        except ValueError: raise Fault(400,'Enter the Mac local IPv4 address')
        secret=secrets.token_urlsafe(32)
        self.invites.clear(); self.pairings.clear(); self.invites[secret]=(bool(obj.get('permanent')),time.time()+120)
        return {'code':'dropshelf://pair?host='+host+'&port='+str(self.port)+'&pin='+self.pin+'&invite='+secret+'&service='+self.service,'expiresIn':120}
    def pair(self, obj):
        secret = str(obj.get('invite','')); invite=self.invites.pop(secret,None)
        if not invite or invite[1]<time.time(): raise Fault(403,'Pairing code expired or already used')
        self.stop_pair_ad()
        request=secrets.token_urlsafe(32); pin=f'{secrets.randbelow(1000000):06d}'
        self.pairings[request]={'name':clean_name(obj.get('name','Android')), 'pin':pin, 'permanent':invite[0], 'expires':time.time()+120, 'approved':False}
        log('pair.requested'); return {'request':request,'pin':pin}
    def approve(self,obj):
        request=str(obj.get('request','')); d=self.pairings.get(request)
        if not d or d['expires']<time.time(): raise Fault(404,'Pairing request expired')
        if obj.get('approve') is not True: self.pairings.pop(request,None)
        else: d['approved']=True
        return {'ok':True}
    def claim(self,obj):
        request=str(obj.get('request','')); d=self.pairings.get(request)
        if not d or d['expires']<time.time(): raise Fault(403,'Pairing expired or declined')
        if not d['approved']: return {'pending':True}
        self.pairings.pop(request); key=uuid.uuid4().hex; token=secrets.token_urlsafe(32)
        entry={'name':d['name'], 'hash':hashlib.sha256(token.encode()).hexdigest(),'permanent':d['permanent']}
        with self.presence_lock:
            if d['permanent']: self.state['devices'][key]=entry
            else: entry['expires']=time.time()+3600; self.sessions[key]=entry
            self.seen[key]=time.monotonic()
        if d['permanent']: self.save()
        log('pair.completed'); return {'pending':False,'id':key,'token':token,'permanent':d['permanent'],'service':self.service}
    def receive_text(self,owner,obj):
        text=obj.get('text'); uid=obj.get('id')
        if not isinstance(text,str) or not isinstance(uid,str) or not ID.fullmatch(uid): raise Fault(400,'Invalid text')
        data=text.encode('utf-8')
        if not data or len(data)>256*1024: raise Fault(413,'Text must be 1–256 KiB')
        m={'id':uid,'batch':uid,'name':'DropShelf-Text.txt','sha':hashlib.sha256(data).hexdigest(),'size':len(data)}
        st=self.start_upload(owner,m,kind="text")
        if st['done']: return st
        if st['offset']<len(data): self.append(owner,uid,st['offset'],data[st['offset']:])
        self.state['uploads'][uid]['kind']='text'
        return self.finish(owner,uid)
    def queue_text(self,obj):
        self.require_privacy(str(obj.get('device','')),'sendFiles')
        if self.mac_paused or self.phone_paused.get(str(obj.get('device','')),False): raise Fault(409,'Connection paused')
        text=obj.get('text'); owner=str(obj.get('device',''))
        if not isinstance(text,str): raise Fault(400,'Invalid text')
        data=text.encode('utf-8')
        if not data or len(data)>256*1024: raise Fault(413,'Text must be 1–256 KiB')
        d=self.state['devices'].get(owner) or self.sessions.get(owner)
        if not d or d.get('expires',time.time()+1)<time.time(): raise Fault(404,'Device unavailable')
        if len(self.state['offers'])>=10000: raise Fault(507,'Beta transfer history limit')
        uid=uuid.uuid4().hex; directory=self.root/'OutgoingText'/uid; directory.mkdir(mode=0o700,parents=True)
        path=directory/'DropShelf-Text.txt'
        try:
            with path.open('xb') as f:
                f.write(data); f.flush(); os.fsync(f.fileno()); st=os.fstat(f.fileno())
            self.state['offers'][uid]={'owner':owner,'batch':uid,'name':path.name,'path':str(path),'size':len(data),'sha':hashlib.sha256(data).hexdigest(),'mtime':st.st_mtime_ns,'sourceIdentity':list(file_identity(st)),'done':False,'kind':'text'}
            self.save()
        except OSError:
            self.state['offers'].pop(uid,None)
            try: path.unlink(missing_ok=True); directory.rmdir()
            except OSError: pass
            raise Fault(507,'Could not persist queued text')
        return {'queued':1}
    def clipboard_put(self, owner, obj, direction):
        self.require_privacy(owner,'clipboard')
        # Caller holds core lock. Volatile latest-only mailbox, never persisted or logged.
        if not self.state['devices'].get(owner,{}).get('permanent'): raise Fault(403,'Trusted device required')
        if self.mac_paused or self.phone_paused.get(owner,False): raise Fault(409,'Connection paused')
        text=obj.get('text')
        if not isinstance(text,str) or not 1<=len(text.encode('utf-8'))<=256*1024: raise Fault(400,'Clipboard text must be 1–256 KiB')
        clean=text.strip()
        compact=[]
        for ch in clean:
            if not ch.isspace() and unicodedata.category(ch)!='Pd':
                compact.append(ch)
                if len(compact)>24: break
        compact=''.join(compact).upper()
        if re.fullmatch(r'[0-9]{4,8}',clean) or re.fullmatch(r'[A-Z2-7]{4}(?:-[A-Z2-7]{4}){2,5}',clean) or re.fullmatch(r'[A-Z2-7]{12}|[A-Z2-7]{24}',compact) or 'dropshelf://pair' in clean.lower() or '#pair=' in clean.lower(): raise Fault(400,'Sensitive clipboard text skipped')
        self.clipboard_prune()
        self.clipboard[direction][owner]={'id':uuid.uuid4().hex,'text':text,'expires':time.monotonic()+45}
        return {'queued':1}
    def clipboard_prune(self):
        for mailbox in self.clipboard.values():
            for key,value in list(mailbox.items()):
                if value['expires']<=time.monotonic() or key not in self.state['devices']: mailbox.pop(key,None)
    def clipboard_take(self, owner, direction):
        self.require_privacy(owner,'clipboard')
        if not self.state['devices'].get(owner,{}).get('permanent'): raise Fault(403,'Trusted device required')
        if self.mac_paused or self.phone_paused.get(owner,False): return {}
        self.clipboard_prune()
        value=self.clipboard[direction].pop(owner,None)
        return {'text':value['text'],'id':value['id']} if value else {}
    def clipboard_read(self, owner, obj, direction='to_mac'):
        self.require_privacy(owner,'clipboard')
        if not self.state['devices'].get(owner,{}).get('permanent'): raise Fault(403,'Trusted device required')
        if self.mac_paused or self.phone_paused.get(owner,False): return {}
        self.clipboard_prune()
        value=self.clipboard[direction].get(owner)
        if obj.get('ack') is not None:
            if not isinstance(obj['ack'],str) or not ID.fullmatch(obj['ack']): raise Fault(400,'Invalid clipboard acknowledgement')
            if value and value['id']==obj['ack']: self.clipboard[direction].pop(owner,None)
            return {'ok':True}
        return {'text':value['text'],'id':value['id']} if value else {}
    def direct_offer(self, owner, obj):
        # Volatile, short-lived control message; never written to state or logs.
        device=self.state['devices'].get(owner)
        if not device or not device.get('permanent'): raise Fault(403,'Trusted device required')
        ssid=obj.get('ssid'); password=obj.get('password'); mode=obj.get('mode')
        if not isinstance(ssid,str) or not 1<=len(ssid.encode('utf-8'))<=32 or any(ord(x)<32 or ord(x)==127 for x in ssid): raise Fault(400,'Invalid network name')
        if not isinstance(password,str) or not 8<=len(password)<=63 or any(not 32<=ord(x)<=126 for x in password): raise Fault(400,'Invalid protected network password')
        if mode not in ('hotspot','p2p'): raise Fault(400,'Invalid direct mode')
        current=self.current_join()
        if current and current['device']!=owner: raise Fault(409,'Another direct request is pending')
        self.join_offer={'id':uuid.uuid4().hex,'device':owner,'ssid':ssid,'password':password,'mode':mode,'expires':time.monotonic()+45}
        return {'ok':True}
    def current_join(self):
        x=self.join_offer
        if x and (x['expires']<=time.monotonic() or x['device'] not in self.state['devices'] or self.mac_paused or self.phone_paused.get(x['device'],False)): self.join_offer=None
        return self.join_offer
    def take_join(self, obj):
        x=self.current_join()
        if not x or obj.get('id')!=x['id']: raise Fault(404,'Direct request expired')
        if self.mac_paused or self.phone_paused.get(x['device'],False): raise Fault(409,'Connection paused')
        if not self.state['devices'].get(x['device'],{}).get('permanent'): raise Fault(403,'Trusted device required')
        if self.switch_busy(): raise Fault(409,'Finish pending transfers before switching Wi-Fi')
        self.join_offer=None
        return {'ssid':x['ssid'],'password':x['password']}
    def switch_busy(self):
        return any(not v.get('done') and (not v.get('pending_hidden') or self.upload_inflight.get(k)) for k,v in self.state['uploads'].items()) or any(not v.get('done') and not v.get('cancelled') for v in self.state['offers'].values())
    def current_return(self):
        x=self.return_offer
        if x and (x['expires']<=time.monotonic() or x['device'] not in self.state['devices']): self.return_offer=None
        return self.return_offer
    def request_return(self,obj):
        owner=obj.get('device')
        if not isinstance(owner,str) or not self.state['devices'].get(owner,{}).get('permanent'): raise Fault(403,'Trusted device required')
        if self.switch_busy(): raise Fault(409,'Finish transfers before returning to Wi-Fi')
        with self.presence_lock:
            if self.routes.get(owner)!='Direct Wi-Fi' or time.monotonic()-self.seen.get(owner,-100000)>45: raise Fault(409,'Phone is not connected over Direct Wi-Fi')
        x=self.current_return()
        if x and not x['ack']:
            if x['device']!=owner: raise Fault(409,'Another return request is pending')
            return {'id':x['id']}
        self.return_offer={'id':uuid.uuid4().hex,'device':owner,'ack':False,'expires':time.monotonic()+45}
        return {'id':self.return_offer['id']}
    def acknowledge_return(self,owner,obj):
        x=self.current_return()
        if not x or x['device']!=owner or obj.get('id')!=x['id']: raise Fault(404,'Return request expired')
        if self.switch_busy(): raise Fault(409,'Transfer pending; keep Direct Wi-Fi')
        x['ack']=True
        return {'ok':True}
    def return_for(self,owner,route):
        if not self.return_offer or self.return_offer['ack'] or route!='Direct Wi-Fi': return None
        with self.lock:
            x=self.current_return()
            return x['id'] if x and not x['ack'] and x['device']==owner and route=='Direct Wi-Fi' and not self.switch_busy() else None
    def status(self, history_revision=None):
        self.clipboard_prune(); self.remote_files.prune(); self.telemetry.prune()
        now=time.time(); mono=time.monotonic(); devices=[]
        if mono-self._addresses_at>=10:
            self._addresses=addresses(); self._addresses_at=mono
        with self.presence_lock:
            for k,v in list(self.state['devices'].items())+list(self.sessions.items()):
                if v.get('expires',now+1)>now:
                    phone_paused=self.phone_paused.get(k,False)
                    online=k in self.seen and mono-self.seen[k] < (45.0 if k in self.heartbeat_peers and (self.mac_paused or phone_paused) else ONLINE_LEASE if k in self.heartbeat_peers else LEGACY_LEASE)
                    devices.append({'id':k,'name':v['name'],'permanent':v['permanent'],'online':online,'route':self.routes.get(k,'') if online else '', 'paused':phone_paused, 'connectionState':'offline' if not online else 'paused' if self.mac_paused or phone_paused else 'connected','lastSeen':int(now-max(0,mono-self.seen[k])) if k in self.seen else None,'permissions':self.privacy(k) if v['permanent'] else None,'telemetry':self.telemetry.view(k) if online and not self.mac_paused and not phone_paused and self.privacy(k)['deviceStatus'] else None})
        snapshot = {'pairings':[{'request':k,'name':v['name'],'pin':v['pin']} for k,v in self.pairings.items() if not v['approved'] and v['expires']>now], 'devices':devices,'historyRevision':self.history_revision, 'pending':[self.pending_view(k,self.state['uploads'][k],now) for k in self.pending_ids()], 'addresses':self._addresses,'service':self.service, 'macPaused':self.mac_paused, 'directJoin':({k:j[k] for k in ('id','device','ssid','mode')} if (j:=self.current_join()) else None)}
        snapshot['directReturn'] = {k:x[k] for k in ('id','device','ack')} if (x:=self.current_return()) else None
        if history_revision != self.history_revision:
            snapshot['received'],snapshot['offers'] = self.history_snapshot()
            snapshot['cancelledTransfers']=[{'id':k,'batch':v['batch'],'owner':v['owner'],'direction':direction} for direction,records in (('incoming',self.state['uploads']),('outgoing',self.state['offers'])) for k,v in records.items() if v.get('cancelled') and not v.get('done')]
        return snapshot
    PRIVACY_FIELDS=('receiveFiles','sendFiles','clipboard','deviceStatus','remoteFiles')
    def privacy(self,owner):
        stored=self.state['devices'].get(owner,{}).get('privacy',{})
        return {k:stored.get(k,True) is True for k in self.PRIVACY_FIELDS}
    def require_privacy(self,owner,key):
        if not self.privacy(owner)[key]: raise Fault(403,'Device permission denied: '+key)
    def set_privacy(self,obj):
        if set(obj)!={'device','permissions'} or not isinstance(obj['device'],str) or not ID.fullmatch(obj['device']): raise Fault(400,'Invalid device selection')
        owner=obj['device']; d=self.state['devices'].get(owner); policy=obj['permissions']
        if not d or not d.get('permanent'): raise Fault(404,'Trusted device not found')
        if not isinstance(policy,dict) or set(policy)!=set(self.PRIVACY_FIELDS) or any(type(v) is not bool for v in policy.values()): raise Fault(400,'Invalid privacy policy')
        old=dict(d); d['privacy']=dict(policy)
        try:self.save()
        except OSError:
            d.clear();d.update(old);raise Fault(500,'Could not persist privacy policy')
        if not policy['clipboard']:
            for mailbox in self.clipboard.values():mailbox.pop(owner,None)
        if not policy['deviceStatus']:self.telemetry.samples.pop(owner,None)
        if not policy['remoteFiles'] or not policy['receiveFiles']:self.remote_files.sessions.pop(owner,None)
        return {'ok':True,'permissions':self.privacy(owner)}
    def transfer_control(self,obj):
        if set(obj)!={'device','batch','direction','action'} or not isinstance(obj['device'],str) or not ID.fullmatch(obj['device']) or not isinstance(obj['batch'],str) or not ID.fullmatch(obj['batch']) or obj['direction'] not in ('incoming','outgoing') or obj['action'] not in ('pause','resume'):raise Fault(400,'Invalid transfer control')
        owner=obj['device']; direction=obj['direction']; batch=obj['batch']
        if owner not in self.state['devices'] and owner not in self.sessions:raise Fault(404,'Device unavailable')
        records=self.state['uploads' if direction=='incoming' else 'offers']
        items=[v for v in records.values() if v['owner']==owner and v['batch']==batch and not v.get('done') and not v.get('cancelled')]
        if not items:raise Fault(404,'No pending transfer')
        old=[dict(v) for v in items]
        for v in items:
            if obj['action']=='pause':v['transferPaused']=True
            else:v.pop('transferPaused',None)
        try:self.save()
        except OSError:
            for v,prior in zip(items,old):v.clear();v.update(prior)
            raise Fault(500,'Could not persist transfer control')
        return {'ok':True,'paused':obj['action']=='pause','count':len(items)}
    def require_transfer(self,v):
        if not v.get('done') and v.get('transferPaused'):raise Fault(423,'Transfer paused by Mac; resume the same batch')
    def cancel_batch(self,owner,obj):
        # Explicit cancellation differs from pause, network loss and hiding history.
        # A cancelled batch cannot be revived by an in-flight chunk or retry.
        batch=obj.get('batch'); direction=obj.get('direction')
        if not isinstance(batch,str) or not ID.fullmatch(batch) or direction not in ('incoming','outgoing'):
            raise Fault(400,'Invalid cancellation')
        records=self.state['uploads'] if direction=='incoming' else self.state['offers']
        items=[v for v in records.values() if v['owner']==owner and v['batch']==batch]
        if not items: raise Fault(404,'Batch not found')
        # A destination may already have been committed immediately before a crash.
        # Let the verified-receipt recovery path resolve that ambiguity first.
        if direction=='incoming' and any(not v.get('done') and not v.get('cancelled') and v.get('destination') and Path(v['destination']).exists() for v in items):
            raise Fault(409,'Finish receipt recovery before cancellation')
        changes=[(v,dict(v)) for v in items if not v.get('done') and not v.get('cancelled')]
        for v,_ in changes:
            v['cancelled']=True
            if direction=='incoming': v['pending_hidden']=True
        try:
            if changes:self.save()
        except OSError:
            for v,old in changes:v.clear();v.update(old)
            raise Fault(500,'Could not persist cancellation')
        return {'cancelled':sum(bool(v.get('cancelled')) and not v.get('done') for v in items),'completed':sum(bool(v.get('done')) for v in items)}
    def pending_view(self, uid, v, now=None):
        now=time.time() if now is None else now
        try:
            st=(self.partial/(uid+'.part')).stat(); offset=min(v['size'],st.st_size); last=st.st_mtime
        except FileNotFoundError:
            offset=0; last=0
        last=max(last,v.get('created',0),self.upload_activity.get(uid,0))
        stalled=not self.upload_inflight.get(uid) and now-last>=UPLOAD_IDLE
        return dict(v,id=uid,offset=offset,stalled=stalled)
    def dismiss_pending(self,obj):
        uid=obj.get('id')
        if not isinstance(uid,str) or not ID.fullmatch(uid): raise Fault(400,'Invalid transfer ID')
        v=self.state['uploads'].get(uid)
        if not v or v.get('done'): raise Fault(409,'Transfer is no longer pending')
        if not self.pending_view(uid,v)['stalled']: raise Fault(409,'Transfer is active; wait until it is stalled')
        if not v.get('pending_hidden'):
            v['pending_hidden']=True
            try: self.save()
            except OSError:
                v.pop('pending_hidden',None); raise
        return {'ok':True}
    def begin_upload_request(self,owner,uid):
        v=self.own(owner,uid)
        if not v.get('done'):
            if v.pop('pending_hidden',None):
                try: self.save()
                except OSError:
                    v['pending_hidden']=True; raise
            self.upload_activity[uid]=time.time()
        self.upload_inflight[uid]=self.upload_inflight.get(uid,0)+1
    def end_upload_request(self,uid):
        n=self.upload_inflight.get(uid,0)-1
        if n>0: self.upload_inflight[uid]=n
        else: self.upload_inflight.pop(uid,None)
        v=self.state['uploads'].get(uid)
        if v and not v.get('done'): self.upload_activity[uid]=time.time()
        else: self.upload_activity.pop(uid,None)
    def hide_history(self, obj):
        # Retain the completed manifest and path as an idempotency receipt.
        # Never touch received files, incomplete transfers, pairing or offers.
        mode=obj.get('mode'); ids=obj.get('ids')
        if mode=='all':
            selected=self.state['uploads'].values()
        elif mode=='selected' and isinstance(ids,list) and 0<len(ids)<=10000 and all(isinstance(x,str) and ID.fullmatch(x) for x in ids):
            selected=[self.state['uploads'][uid] for uid in set(ids) if uid in self.state['uploads']]
        else: raise Fault(400,'Invalid history selection')
        changed=[v for v in selected if v.get('done') and not v.get('history_hidden')]
        for v in changed: v['history_hidden']=True
        try:
            if changed: self.save()
        except OSError:
            for v in changed: v.pop('history_hidden',None)
            raise Fault(500,'Could not save history changes')
        return {'removed':len(changed)}
    def storage_status(self):
        selected=self.state.get('receive_storage')
        available=True
        if selected:
            try:
                fd=self.open_storage(selected); os.close(fd)
            except (OSError, Fault): available=False
        return {'folder':selected['path'] if selected else str(self.files),
                'defaultFolder':str(self.files),'custom':bool(selected),'available':available}
    def open_storage(self, config):
        path=Path(config['path'])
        try:
            if path.resolve(strict=True)!=path: raise OSError('Folder path changed')
            fd=os.open(path,os.O_RDONLY|os.O_DIRECTORY|os.O_NOFOLLOW)
            st=os.fstat(fd)
            if (st.st_dev,st.st_ino)!=(config['device'],config['inode']) or st.st_uid!=os.getuid() or st.st_dev!=self.partial.stat().st_dev:
                os.close(fd); raise OSError('Folder identity changed')
            return fd
        except OSError: raise Fault(409,'Receiving folder unavailable or changed; restore it before retrying')
    def set_storage(self,obj):
        if set(obj)!={'folder'}: raise Fault(400,'Expected folder or null')
        if any(not v.get('done') and not v.get('cancelled') for v in self.state['uploads'].values()):
            raise Fault(409,'Finish pending incoming transfers before changing folders')
        folder=obj['folder']; config=None
        if folder is not None:
            if not isinstance(folder,str) or not folder.startswith('/') or len(folder)>4096 or '\x00' in folder:
                raise Fault(400,'Choose an existing absolute folder')
            try:
                path=Path(folder).resolve(strict=True); root=self.root.resolve()
                if path==root or root in path.parents or path in root.parents:
                    raise Fault(400,'Choose a separate receiving folder outside engine state')
                st=path.stat()
                if not stat.S_ISDIR(st.st_mode) or st.st_uid!=os.getuid() or st.st_dev!=self.partial.stat().st_dev or not os.access(path,os.W_OK|os.X_OK):
                    raise Fault(400,'Choose a writable user-owned folder on the same volume')
                config={'path':str(path),'device':st.st_dev,'inode':st.st_ino}
                fd=self.open_storage(config); os.close(fd)
            except OSError: raise Fault(400,'Receiving folder does not exist or is inaccessible')
        previous=self.state.get('receive_storage')
        if config: self.state['receive_storage']=config
        else: self.state.pop('receive_storage',None)
        try: self.save()
        except OSError:
            if previous: self.state['receive_storage']=previous
            else: self.state.pop('receive_storage',None)
            raise Fault(500,'Could not save receiving folder')
        return self.storage_status()
    def custom_recovery(self,v,final):
        fd=self.open_storage(v['storage_identity'])
        try:
            if final.parent!=Path(v['storage_identity']['path']): raise Fault(409,'Invalid recorded destination')
            try: item=os.open(final.name,os.O_RDONLY|os.O_NOFOLLOW|os.O_NONBLOCK,dir_fd=fd)
            except FileNotFoundError: return False
            except OSError: raise Fault(409,'Recorded destination is not accessible')
            with os.fdopen(item,'rb') as f:
                st=os.fstat(f.fileno())
                if not stat.S_ISREG(st.st_mode): raise Fault(409,'Recorded destination is not a regular file')
                if st.st_size!=v['size']: return False
                h=hashlib.sha256()
                for block in iter(lambda:f.read(1024*1024),b''): h.update(block)
                if file_identity(st)!=file_identity(os.fstat(f.fileno())): raise Fault(409,'Recorded destination changed during verification')
                return h.hexdigest()==v['sha']
        finally: os.close(fd)
    def start_upload(self, owner, obj, kind="file"):
        self.require_privacy(owner,'receiveFiles')
        uid=str(obj.get('id','')); batch=str(obj.get('batch','')); sha=str(obj.get('sha','')); name=clean_name(obj.get('name','File')); size=obj.get('size')
        if not ID.fullmatch(uid) or not ID.fullmatch(batch) or not HASH.fullmatch(sha) or type(size) is not int or not 0<=size<=MAX_FILE: raise Fault(400,'Invalid file manifest')
        old=self.state['uploads'].get(uid)
        if not old and any(v['owner']==owner and v['batch']==batch and v.get('cancelled') for v in self.state['uploads'].values()): raise Fault(410,'Transfer cancelled')
        if not old and any(v['owner']==owner and v['batch']==batch and v.get('transferPaused') and not v.get('done') and not v.get('cancelled') for v in self.state['uploads'].values()):raise Fault(423,'Transfer paused by Mac; resume the same batch')
        if old:
            if any(old[k]!=v for k,v in {'owner':owner,'batch':batch,'sha':sha,'name':name,'size':size}.items()): raise Fault(409,'Transfer ID conflict')
            self.require_transfer(old)
            self.begin_upload_request(owner,uid)
            try: return self.upload_status(owner,uid)
            finally: self.end_upload_request(uid)
        if kind=='file' and (config:=self.state.get('receive_storage')):
            fd=self.open_storage(config); os.close(fd)
        if shutil.disk_usage(self.root).free < size+16*1024**2: raise Fault(507,'Not enough disk space')
        if len(self.state['uploads'])>=10000: raise Fault(507,'Beta transfer history limit')
        record={'owner':owner,'batch':batch,'sha':sha,'name':name,'size':size,'done':False,'created':time.time()}
        if kind=='text': record['kind']='text'
        self.state['uploads'][uid]=record
        try: self.save()
        except OSError:
            self.state['uploads'].pop(uid,None); raise Fault(500,'Could not persist upload manifest')
        return {'offset':0,'done':False}
    def own(self, owner, uid):
        v=self.state['uploads'].get(uid)
        if not v or v['owner']!=owner: raise Fault(404,'Transfer not found')
        if v.get('cancelled') and not v.get('done'): raise Fault(410,'Transfer cancelled')
        return v
    def default_recovery(self,v,final):
        try: fd=os.open(final,os.O_RDONLY|os.O_NOFOLLOW|os.O_NONBLOCK)
        except FileNotFoundError: return False
        except OSError: raise Fault(409,'Recorded destination changed or is inaccessible')
        with os.fdopen(fd,'rb') as f:
            before=os.fstat(f.fileno())
            if not stat.S_ISREG(before.st_mode): raise Fault(409,'Recorded destination is not a regular file')
            if before.st_size!=v['size']: return False
            h=hashlib.sha256()
            for block in iter(lambda:f.read(1024*1024),b''): h.update(block)
            if file_identity(before)!=file_identity(os.fstat(f.fileno())): raise Fault(409,'Recorded destination changed during verification')
            return h.hexdigest()==v['sha']
    def upload_status(self,owner,uid):
        v=self.own(owner,uid); p=self.partial/(uid+'.part'); final=Path(v['destination']) if 'destination' in v else self.received/uid/v['name']
        if not v['done'] and (self.custom_recovery(v,final) if 'storage_identity' in v else self.default_recovery(v,final)):
            previous=dict(v)
            v.pop('pending_hidden',None); v.update(done=True,path=str(final))
            try: self.save()
            except OSError:
                v.clear(); v.update(previous); raise Fault(500,'Delivery receipt pending; retry finish')
        if v['done']:
            # A crash after receipt commit may leave the extra partial link behind.
            try: p.unlink(missing_ok=True)
            except OSError: pass
            return {'offset':v['size'],'done':True}
        try:
            st=p.lstat()
            if not stat.S_ISREG(st.st_mode): raise Fault(409,'Partial file is not a regular file')
            offset=st.st_size
        except FileNotFoundError: offset=0
        if offset>v['size']: raise Fault(409,'Partial file exceeds expected size; cancel and retry')
        return {'offset':offset,'done':v['done']}
    def append(self,owner,uid,offset,data):
        self.require_privacy(owner,'receiveFiles');v=self.own(owner,uid);self.require_transfer(v);current=self.upload_status(owner,uid)
        if current['done'] or not data or current['offset']!=offset or offset+len(data)>v['size']: raise Fault(409,'Offset mismatch; query status')
        p=self.partial/(uid+'.part')
        fd=os.open(p,os.O_RDWR|os.O_CREAT|os.O_NOFOLLOW|os.O_NONBLOCK,0o600)
        with os.fdopen(fd,'r+b',buffering=0) as f:
            st=os.fstat(f.fileno())
            if not stat.S_ISREG(st.st_mode) or st.st_size!=offset: raise Fault(409,'Partial file changed; query status')
            f.seek(offset)
            try:
                written=f.write(data)
                if written!=len(data): raise OSError('Short write')
                # A successful reply promises that this byte range has reached fsync.
                os.fsync(f.fileno())
            except OSError:
                try: f.truncate(offset); os.fsync(f.fileno())
                except OSError: pass
                raise Fault(507,'Could not persist upload chunk; query status before retry')
        return {'offset':offset+len(data)}
    def finish(self,owner,uid,verified_digest=None):
        self.require_privacy(owner,'receiveFiles');v=self.own(owner,uid);self.require_transfer(v);status=self.upload_status(owner,uid)
        if status['done']: return status
        if status['offset']!=v['size']: raise Fault(409,'File incomplete')
        p=self.partial/(uid+'.part')
        if not p.exists():
            try:
                fd=os.open(p,os.O_WRONLY|os.O_CREAT|os.O_EXCL|os.O_NOFOLLOW,0o600); os.close(fd)
            except FileExistsError: pass
        with open_regular(p) as f: os.fsync(f.fileno())
        if (digest(p) if verified_digest is None else verified_digest)!=v['sha']:
            p.unlink(); raise Fault(422,'SHA-256 mismatch; retry from zero')
        if 'destination' not in v:
            if v.get('kind')=='text': dest=self.received/uid/v['name']
            else:
                config=self.state.get('receive_storage')
                folder=Path(config['path']) if config else self.files
                if config:
                    fd=self.open_storage(config); os.close(fd)
                dest=folder/v['name']
                if dest.exists() or dest.is_symlink() or any(x.get('destination')==str(dest) for x in self.state['uploads'].values()):
                    dest=folder/(Path(v['name']).stem+'-'+uid+Path(v['name']).suffix)
                    if dest.exists() or dest.is_symlink(): raise Fault(409,'Destination already exists')
                if config: v['storage_identity']=dict(config)
            v['destination']=str(dest)
            try: self.save()
            except OSError:
                v.pop('destination',None); v.pop('storage_identity',None)
                raise Fault(500,'Could not persist destination; retry finish')
        dest=Path(v['destination'])
        # Atomic no-overwrite link. Custom folders are pinned to their directory identity.
        if 'storage_identity' in v:
            fd=self.open_storage(v['storage_identity'])
            try:
                if dest.parent!=Path(v['storage_identity']['path']): raise Fault(409,'Invalid recorded destination')
                os.link(p,dest.name,dst_dir_fd=fd,follow_symlinks=False)
            finally: os.close(fd)
        else:
            dest.parent.mkdir(mode=0o700,exist_ok=True); os.link(p,dest)
        previous=dict(v)
        v.pop('pending_hidden',None); v.update(done=True,path=str(dest))
        try: self.save()
        except OSError:
            v.clear(); v.update(previous); raise Fault(500,'Delivery receipt pending; retry finish')
        try: p.unlink(missing_ok=True)
        except OSError: pass
        log('upload.verified'); return {'offset':v['size'],'done':True}
    def finalize_upload(self,bearer,uid):
        # The hash may take seconds for a large file. Keep admin status and other uploads responsive.
        with self.lock:
            owner=self.auth(bearer); self.require_privacy(owner,'receiveFiles');v=self.own(owner,uid);self.require_transfer(v);status=self.upload_status(owner,uid)
            if status['done']: return status
            if status['offset']!=v['size']: raise Fault(409,'File incomplete')
            p=self.partial/(uid+'.part')
            if not p.exists():
                try:
                    fd=os.open(p,os.O_WRONLY|os.O_CREAT|os.O_EXCL|os.O_NOFOLLOW,0o600); os.close(fd)
                except FileExistsError: pass
            stamp=file_identity(p.lstat())
        try:
            with open_regular(p) as f:
                before=os.fstat(f.fileno()); h=hashlib.sha256()
                for block in iter(lambda:f.read(1024*1024),b''): h.update(block)
                if file_identity(before)!=stamp or file_identity(os.fstat(f.fileno()))!=stamp: raise Fault(409,'File changed during verification; retry finish')
                actual=h.hexdigest()
        except FileNotFoundError:
            with self.lock:
                owner=self.auth(bearer); self.require_privacy(owner,'receiveFiles'); status=self.upload_status(owner,uid)
                if status['done']: return status
            raise Fault(409,'File changed during verification; retry finish')
        with self.lock:
            owner=self.auth(bearer); self.require_privacy(owner,'receiveFiles'); status=self.upload_status(owner,uid)
            if status['done']: return status
            if file_identity(p.lstat())!=stamp: raise Fault(409,'File changed during verification; retry finish')
            return self.finish(owner,uid,verified_digest=actual)
    def queue(self,obj):
        owner=str(obj.get('device',''))
        with self.lock:
            self.require_privacy(owner,'sendFiles')
            if self.mac_paused or self.phone_paused.get(owner,False): raise Fault(409,'Connection paused')
        d=self.state['devices'].get(owner) or self.sessions.get(owner)
        if not d or d.get('expires',time.time()+1)<time.time(): raise Fault(404,'Device unavailable')
        paths=obj.get('paths',[])
        if not isinstance(paths,list) or not 1<=len(paths)<=100: raise Fault(400,'Choose 1–100 regular files')
        if len(self.state['offers'])+len(paths)>10000: raise Fault(507,'Beta transfer history limit')
        batch=uuid.uuid4().hex; result={}
        for raw in paths:
            if not isinstance(raw,str) or not raw or '\x00' in raw: raise Fault(400,'Invalid source path')
            selected=Path(raw)
            if selected.is_symlink(): raise Fault(400,'Symbolic link sources are not supported')
            p=selected.resolve(strict=True)
            with open_regular(p) as f:
                before=os.fstat(f.fileno())
                if before.st_size>MAX_FILE: raise Fault(400,'Only regular files up to 100 GiB')
                h=hashlib.sha256()
                for block in iter(lambda:f.read(1024*1024),b''): h.update(block)
                after=os.fstat(f.fileno())
                if file_identity(before)!=file_identity(after) or file_identity(p.lstat())!=file_identity(after): raise Fault(409,'Source changed while preparing')
            result[uuid.uuid4().hex]={'owner':owner,'batch':batch,'name':clean_name(p.name),'path':str(p),'size':after.st_size,'sha':h.hexdigest(),'mtime':after.st_mtime_ns,'sourceIdentity':list(file_identity(after)),'done':False}
        with self.lock:
            self.require_privacy(owner,'sendFiles')
            if self.mac_paused or self.phone_paused.get(owner,False): raise Fault(409,'Connection paused')
            d=self.state['devices'].get(owner) or self.sessions.get(owner)
            if not d or d.get('expires',time.time()+1)<=time.time(): raise Fault(404,'Device unavailable')
            if len(self.state['offers'])+len(result)>10000: raise Fault(507,'Beta transfer history limit')
            self.state['offers'].update(result)
            try: self.save()
            except OSError:
                for key in result: self.state['offers'].pop(key,None)
                raise
        return {'queued':len(result),'batch':batch}
    def offer(self,owner,uid):
        v=self.state['offers'].get(uid)
        if not v or v['owner']!=owner: raise Fault(404,'Offer not found')
        if v.get('cancelled') and not v.get('done'): raise Fault(410,'Transfer cancelled')
        return v

class Server(http.server.ThreadingHTTPServer):
    daemon_threads=True; allow_reuse_address=True
    def __init__(self, addr, core, admin=None, tls=None):
        self.core,self.admin,self.tls=core,admin,tls; self.slots=threading.BoundedSemaphore(16); super().__init__(addr,Handler)
    def process_request(self,request,address):
        if not self.slots.acquire(False): self.shutdown_request(request); return
        try: super().process_request(request,address)
        except BaseException: self.slots.release(); raise
    def process_request_thread(self,request,address):
        try:
            request.setsockopt(socket.IPPROTO_TCP,socket.TCP_NODELAY,1)
            if self.tls:
                # Bound the time a stalled TLS handshake can occupy a server slot.
                request.settimeout(5)
                request=self.tls.wrap_socket(request,server_side=True,do_handshake_on_connect=False)
                request.do_handshake()
            request.settimeout(30)
            super().process_request_thread(request,address)
        except (OSError,ssl.SSLError): self.shutdown_request(request)
        finally: self.slots.release()

class Handler(http.server.BaseHTTPRequestHandler):
    protocol_version = 'HTTP/1.1'
    def framing(self, method):
        # Persistent connections must not leave unread bytes or accept ambiguous framing.
        if len(self.path)>4096 or not self.path.startswith('/') or self.path.startswith('//'):
            raise Fault(400,'Invalid request target')
        for name in ('Authorization','X-DS-Route','Host'):
            if len(self.headers.get_all(name) or [])>1: raise Fault(400,'Duplicate request header')
        if self.headers.get_all('Transfer-Encoding'):
            raise Fault(400,'Transfer-Encoding not supported')
        lengths=self.headers.get_all('Content-Length') or []
        if len(lengths)>1 or (lengths and not re.fullmatch(r'[0-9]{1,12}',lengths[0])):
            raise Fault(400,'Invalid Content-Length')
        n=int(lengths[0]) if lengths else 0
        if method=='GET' and n: raise Fault(400,'GET body not supported')
        if method in ('POST','PUT') and not lengths: raise Fault(411,'Content-Length required')
        if n>CHUNK: raise Fault(413,'Request too large')
    def handle_expect_100(self):
        # All supported clients send known-length bodies without Expect.
        self.close_connection=True; self.send_error(417); return False
    def log_message(self,*a): pass
    def response(self,obj,code=200):
        data=json.dumps(obj,separators=(',',':')).encode(); self.send_response(code); self.send_header('Content-Type','application/json'); self.send_header('Content-Length',str(len(data))); self.send_header('Cache-Control','no-store');
        if self.close_connection: self.send_header('Connection','close')
        self.end_headers(); self.wfile.write(data)
    def body(self,limit):
        try: n=int(self.headers.get('Content-Length','0'))
        except ValueError: raise Fault(400,'Invalid length')
        if not 0<=n<=limit: raise Fault(413,'Request too large')
        data=self.rfile.read(n)
        if len(data)!=n: raise Fault(400,'Incomplete request')
        return data
    def obj(self,limit=2*1024*1024):
        return strict_json_object(self.body(limit))
    def do_GET(self): self.run('GET')
    def do_POST(self): self.run('POST')
    def do_PUT(self): self.run('PUT')
    def run(self,method):
        self.authenticated_owner=None; admitted=False; self.draining=False; self.stop_after_response=False
        gate=self.server.core.maintenance
        try:
            self.framing(method)
            path=urlsplit(self.path).path
            # A held candidate exposes only read-only health/manifest and the explicit commit.
            # Even leases are blocked until the coordinator commits the verified selection.
            if gate.startup_held() and not (self.server.admin is not None and (method,path) in {
                ('GET','/component/info'),('GET','/ui/manifest'),('GET','/status'),('GET','/maintenance/status'),('POST','/activation/commit'),('POST','/activation/abort')}):
                raise Fault(503,'Engine activation pending')
            # Only authenticated local control-plane reads/leases bypass admission.
            # A peer never gets an exemption, even if it uses the same path.
            exempt=self.server.admin is not None and (method,path) in {
                ('GET','/component/info'),('GET','/ui/manifest'),('GET','/status'),
                ('POST','/client/lease'),('GET','/maintenance/status'),
                ('POST','/maintenance/begin'),('POST','/maintenance/cancel'),
                ('POST','/maintenance/prepare'),('POST','/maintenance/ack'),('POST','/maintenance/readiness'),('POST','/maintenance/shutdown'),('POST','/activation/commit'),('POST','/activation/abort')}
            if not exempt: self.draining=gate.enter(self.server.admin is not None,method,path); admitted=True
            self.dispatch(method)
            owner=getattr(self,'authenticated_owner',None)
            if owner:
                with self.server.core.presence_lock:
                    c=self.server.core
                    if owner in c.state['devices'] or owner in c.sessions:
                        c.seen[owner]=time.monotonic()
        except Fault as e:
            self.close_connection=True
            # Repeated blocked pairing attempts must not amplify disk writes.
            if REJECTION_LOG.allow(e.code): log('request.rejected status='+str(e.code))
            self.response({'error':e.msg},e.code)
        except (BrokenPipeError,ConnectionResetError,TimeoutError): self.close_connection=True
        except (OSError,ValueError,TypeError,KeyError):
            self.close_connection=True; self.response({'error':'Request failed; check file, network or storage'},400)
        finally:
            if admitted: gate.leave()
            if self.stop_after_response:
                self.close_connection=True
                threading.Thread(target=self.server.shutdown,daemon=True).start()
    def dispatch(self,method):
        c=self.server.core; u=urlsplit(self.path); p=u.path; q=parse_qs(u.query,max_num_fields=32); bearer=self.headers.get('Authorization','')
        if self.server.admin is not None:
            if not hmac.compare_digest(bearer,'Bearer '+self.server.admin): raise Fault(401,'Unauthorized')
            if p=='/component/info' and method=='GET': return self.response(component_info())
            if p=='/activation/commit' and method=='POST': return self.response(c.maintenance.commit_startup(self.obj()))
            if p=='/activation/abort' and method=='POST':
                result=c.maintenance.abort_startup(self.obj()); self.stop_after_response=True; return self.response(result)
            if p=='/maintenance/shutdown' and method=='POST':
                result=c.maintenance.shutdown(self.obj()); self.stop_after_response=True; return self.response(result)
            if p=='/maintenance/status' and method=='GET': return self.response(c.maintenance.snapshot())
            if p=='/maintenance/begin' and method=='POST':
                return self.response(c.maintenance.begin(self.obj()))
            if p=='/maintenance/cancel' and method=='POST':
                obj=self.obj()
                if set(obj)!={'reservation'}: raise Fault(400,'Invalid maintenance cancellation')
                return self.response(c.maintenance.cancel(obj))
            if method=='POST' and p in ('/maintenance/prepare','/maintenance/ack','/maintenance/readiness'):
                return self.response(c.maintenance.readiness(self.obj(),p.rsplit('/',1)[1]))
            if p=='/client/lease' and method=='POST':
                obj=self.obj(); client=obj.get('client'); pid=obj.get('pid')
                if not isinstance(client,str) or not ID.fullmatch(client) or type(pid) is not int or pid<2: raise Fault(400,'Invalid client lease')
                registry=getattr(c,'client_registry',None)
                if registry is None: raise Fault(503,'Shared client registry unavailable')
                return self.response(c.maintenance.lease(client,pid))
            if p=='/ui/manifest' and method=='GET': return self.response(UI_MANIFEST)
            if p=='/ui/action' and method=='POST':
                obj=self.obj()
                # No generic route forwarding, parameter injection or arbitrary execution.
                if set(obj) != {'schema','action'} or type(obj['schema']) is not int or obj['schema'] != UI_SCHEMA or not isinstance(obj['action'],str):
                    raise Fault(400,'Invalid UI action')
                if obj['action']=='engine.checkHealth':
                    # Deliberately local and non-destructive: no network probe, state mutation or user data.
                    log('component.health ok version='+ENGINE_VERSION)
                    return self.response({'ok':True, **component_info()})
                with c.lock:
                    if obj['action']=='engine.clearHistory': return self.response(c.hide_history({'mode':'all'}))
                    if obj['action']=='engine.clearLogs': return self.response(clear_log(c.root/'core.log'))
                raise Fault(404,'Unsupported UI action')
            if p=='/receive-storage' and method=='GET':
                with c.lock: return self.response(c.storage_status())
            if p=='/queue' and method=='POST': return self.response(c.queue(self.obj()))
            if p=='/status' and method=='GET':
                with c.lock: snapshot=c.status(q.get('history',[None])[0])
                return self.response(snapshot)
            obj=self.obj() if method=='POST' else {}
            with c.lock:
                if p=='/remote-files/list' and method=='POST': return self.response(c.remote_files.listing(obj))
                if p=='/remote-files/request' and method=='POST': return self.response(c.remote_files.request(obj))
                if p=='/receive-storage' and method=='POST': return self.response(c.set_storage(obj))
                if p=='/connection-policy' and method=='POST':
                    if type(obj.get('paused')) is not bool or type(obj.get('windowOpen')) is not bool: raise Fault(400,'Invalid connection policy')
                    self.server.core.mac_paused=obj['paused']; self.server.core.window_open=obj['windowOpen']
                    if c.mac_paused:
                        for mailbox in c.clipboard.values(): mailbox.clear()
                        c.remote_files.sessions.clear()
                        c.telemetry.samples.clear()
                    return self.response({'ok':True})
                if p=='/history-hide' and method=='POST': return self.response(c.hide_history(obj))
                if p=='/pending-dismiss' and method=='POST': return self.response(c.dismiss_pending(obj))
                if p=='/transfer-control' and method=='POST':
                    if self.draining and obj.get('action')!='resume': raise Fault(503,'Engine draining; only resuming accepted work is allowed')
                    return self.response(c.transfer_control(obj))
                if p=='/device-privacy' and method=='POST':return self.response(c.set_privacy(obj))
                if p=='/transfer-cancel' and method=='POST':
                    owner=obj.get('device')
                    if not isinstance(owner,str) or not ID.fullmatch(owner): raise Fault(400,'Invalid device')
                    return self.response(c.cancel_batch(owner,obj))
                if p=='/logs-clear' and method=='POST': return self.response(clear_log(c.root/'core.log'))
                if p=='/clipboard-send' and method=='POST': return self.response(c.clipboard_put(str(obj.get('device','')),obj,'to_phone'))
                if p=='/clipboard-read' and method=='POST': return self.response(c.clipboard_read(str(obj.get('device','')),obj))
                if p=='/clipboard-receive' and method=='POST': return self.response(c.clipboard_take(str(obj.get('device','')),'to_mac'))
                if p=='/direct-join' and method=='POST': return self.response(c.take_join(obj))
                if p=='/direct-return' and method=='POST': return self.response(c.request_return(obj))
                if p=='/invite' and method=='POST': return self.response(c.invite(obj))
                if p=='/approve' and method=='POST': return self.response(c.approve(obj))
                if p=='/queue-text' and method=='POST': return self.response(c.queue_text(obj))
                if p=='/revoke' and method=='POST':
                    return self.response(c.revoke(obj.get('device')))
            raise Fault(404,'Not found')
        if p in ('/v1/pair','/v1/claim') and method=='POST':
            # Failed guesses are limited separately from authenticated transfer traffic.
            key=(self.client_address[0],p)
            with c.lock: c.pair_attempts.check(key)
            obj=self.obj()
            with c.lock:
                c.pair_attempts.check(key)
                try: result=c.pair(obj) if p=='/v1/pair' else c.claim(obj)
                except Fault as e:
                    if e.code==403: c.pair_attempts.failed(key)
                    raise
            return self.response(result)
        owner=c.auth(bearer); self.authenticated_owner=owner
        if p=='/v1/unpair' and method=='POST':
            self.obj()
            with c.lock: return self.response(c.revoke(c.auth(bearer)))
        if p=='/v1/transfer-cancel' and method=='POST':
            obj=self.obj()
            with c.lock: return self.response(c.cancel_batch(c.auth(bearer),obj))
        route=self.headers.get('X-DS-Route','')
        if route=='Bluetooth' and (not ipaddress.ip_address(self.client_address[0]).is_loopback or owner not in c.state['devices']): raise Fault(400,'Bluetooth requires trusted loopback relay')
        if route in ('Direct Wi-Fi','Local Wi-Fi','Local Ethernet','Private VPN','Bluetooth'):
            with c.presence_lock: c.routes[owner]=route
        if p=='/v1/device-telemetry' and method=='POST':
            if route not in ('Local Wi-Fi','Local Ethernet','Direct Wi-Fi'): raise Fault(403,'Local network required')
            obj=self.obj(8192)
            with c.lock: return self.response(c.telemetry.publish(c.auth(bearer),obj))
        if p.startswith('/v1/remote-files/') and method=='POST':
            if route not in ('Local Wi-Fi','Local Ethernet','Direct Wi-Fi'): raise Fault(403,'Local network required')
            obj=self.obj(196608 if p=='/v1/remote-files/publish' else 32768)
            with c.lock:
                owner=c.auth(bearer)
                if p=='/v1/remote-files/publish': return self.response(c.remote_files.publish(owner,obj))
                if p=='/v1/remote-files/revoke': return self.response(c.remote_files.revoke(owner,obj))
                if p=='/v1/remote-files/inbox': return self.response(c.remote_files.inbox(owner,obj))
                if p=='/v1/remote-files/resolve': return self.response(c.remote_files.resolve(owner,obj))
            raise Fault(404,'Not found')
        if p=='/v1/clipboard-read' and method=='POST':
            if route not in ('Local Wi-Fi','Local Ethernet','Direct Wi-Fi','Bluetooth'): raise Fault(403,'Local network required')
            obj=self.obj()
            if set(obj) not in (set(),{'ack'}) or ('ack' in obj and (not isinstance(obj['ack'],str) or not ID.fullmatch(obj['ack']))): raise Fault(400,'Invalid clipboard request')
            with c.lock: return self.response(c.clipboard_read(c.auth(bearer),obj,'to_phone'))
        if p=='/v1/clipboard' and method in ('GET','POST'):
            if route not in ('Local Wi-Fi','Local Ethernet','Direct Wi-Fi','Bluetooth'): raise Fault(403,'Local network required')
            obj=self.obj() if method=='POST' else {}
            with c.lock:
                owner=c.auth(bearer)
                return self.response(c.clipboard_put(owner,obj,'to_mac') if method=='POST' else c.clipboard_take(owner,'to_phone'))
        if p=='/v1/direct-return' and method=='POST':
            if route!='Direct Wi-Fi': raise Fault(403,'Direct network required')
            obj=self.obj()
            with c.lock: return self.response(c.acknowledge_return(c.auth(bearer),obj))
        if p=='/v1/direct-offer' and method=='POST':
            if route not in ('Local Wi-Fi','Local Ethernet','Bluetooth'): raise Fault(403,'Local network required')
            obj=self.obj(4096)
            with c.lock:
                owner=c.auth(bearer)
                if c.mac_paused or c.phone_paused.get(owner,False): raise Fault(409,'Connection paused')
                if route=='Bluetooth' and c.switch_busy(): raise Fault(409,'Finish pending transfers before switching Wi-Fi')
                return self.response(c.direct_offer(owner,obj))
        if p=='/v1/text' and method=='POST':
            obj=self.obj()
            with c.lock: return self.response(c.receive_text(c.auth(bearer),obj))
        if p=='/v1/ping' and method=='GET':
            if q.get('heartbeat')==['1']:
                with c.presence_lock:
                    c.auth(bearer); c.heartbeat_peers.add(owner)
                    route=self.headers.get('X-DS-Route',''); c.routes[owner]=route if route in ('Direct Wi-Fi','Local Wi-Fi','Local Ethernet','Private VPN','Bluetooth') else ''
            if q.get('heartbeat')==['1'] and q.get('phonePaused') in (['0'],['1']):
                paused=q['phonePaused']==['1']
                if c.phone_paused.get(owner,False)!=paused:
                    with c.lock:
                        owner=c.auth(bearer); c.phone_paused[owner]=paused
                        if paused:
                            for mailbox in c.clipboard.values(): mailbox.pop(owner,None)
                            c.remote_files.sessions.pop(owner,None)
                            c.telemetry.samples.pop(owner,None)
            return self.response({'ok':True,'tls':self.connection.version(),'localAddress':self.connection.getsockname()[0],'macPaused':c.mac_paused,'windowOpen':c.window_open,'clipboardAPI':2,'bluetoothClipboardAPI':1,'bluetoothDirectOfferAPI':1,'transferCancelAPI':1,'transferControlAPI':1,'devicePrivacyAPI':1,'deviceStorageAPI':1,'remoteFilesAPI':1,'remoteCatalogAPI':1,'remotePreviewAPI':1,'deviceTelemetryAPI':1,'directReturn':c.return_for(owner,route) if q.get('heartbeat')==['1'] else None})
        if p=='/v1/probe' and method=='GET':
            length=int(q.get('length',[str(CHUNK)])[0]);
            if not 1<=length<=CHUNK: raise Fault(400,'Invalid probe length')
            data=bytes(length); self.send_response(200); self.send_header('Content-Type','application/octet-stream'); self.send_header('Content-Length',str(len(data))); self.send_header('Cache-Control','no-store'); self.end_headers(); self.wfile.write(data); return
        if p=='/v1/probe' and method=='PUT':
            data=self.body(CHUNK)
            return self.response({'bytes':len(data)})
        if p=='/v1/uploads' and method=='POST':
            obj=self.obj()
            with c.lock:
                if self.draining and (not isinstance(obj.get('id'),str) or obj['id'] not in c.state['uploads'] or c.state['uploads'][obj['id']].get('pending_hidden')): raise Fault(503,'Engine draining; new upload blocked')
                return self.response(c.start_upload(c.auth(bearer),obj))
        parts=p.strip('/').split('/')
        if len(parts)>=3 and parts[:2]==['v1','uploads'] and ID.fullmatch(parts[2]):
            uid=parts[2]
            if (method in ('PUT','GET') and len(parts)==3) or (method=='POST' and parts[3:]==['finish']):
                with c.lock:
                    if self.draining and c.state['uploads'].get(uid,{}).get('pending_hidden'): raise Fault(503,'Hidden upload deferred until update completes')
                    owner=c.auth(bearer);c.require_privacy(owner,'receiveFiles');c.begin_upload_request(owner,uid)
                try:
                    if method=='PUT':
                        data=self.body(CHUNK); offset=int(q.get('offset',['-1'])[0])
                        with c.lock: result=c.append(c.auth(bearer),uid,offset,data)
                    elif method=='POST':
                        self.obj(); result=c.finalize_upload(bearer,uid)
                    else:
                        with c.lock:
                            owner=c.auth(bearer); c.require_privacy(owner,'receiveFiles'); result=c.upload_status(owner,uid)
                    return self.response(result)
                finally:
                    with c.lock: c.end_upload_request(uid)
        if p=='/v1/offers' and method=='GET':
            with c.lock:
                owner=c.auth(bearer); result={'offers':[] if c.mac_paused or c.phone_paused.get(owner,False) else c.pending_offers(owner)}
            return self.response(result)
        if len(parts)>=3 and parts[:2]==['v1','offers'] and ID.fullmatch(parts[2]):
            uid=parts[2]
            obj=self.obj() if method=='POST' and parts[3:]==['finish'] else {}
            with c.lock:
                owner=c.auth(bearer);c.require_privacy(owner,'sendFiles');v=dict(c.offer(owner,uid))
                if method=='GET':c.require_transfer(v)
                if method=='POST' and parts[3:]==['finish']:
                    if obj.get('sha')!=v['sha']: raise Fault(422,'Wrong digest')
                    record=c.state['offers'][uid]
                    if not record['done']:
                        record['done']=True
                        try: c.save()
                        except OSError:
                            record['done']=False; raise Fault(500,'Could not persist delivery receipt')
                        log('download.acknowledged')
                    return self.response({'ok':True})
            if method=='GET' and len(parts)==3:
                offset=int(q.get('offset',['0'])[0]); length=min(CHUNK,int(q.get('length',[str(DEFAULT_CHUNK)])[0])); file=Path(v['path'])
                if offset<0 or offset>v['size'] or length<1: raise Fault(400,'Invalid range')
                with open_regular(file) as f:
                    before=os.fstat(f.fileno())
                    if not offer_identity_matches(v,before): raise Fault(409,'Original source changed')
                    f.seek(offset); count=min(length,v['size']-offset); data=f.read(count)
                    after=os.fstat(f.fileno())
                    if len(data)!=count or file_identity(before)!=file_identity(after): raise Fault(409,'Original source changed during read')
                with c.lock:
                    owner=c.auth(bearer);c.require_privacy(owner,'sendFiles');c.require_transfer(c.offer(owner,uid))
                self.send_response(200); self.send_header('Content-Type','application/octet-stream'); self.send_header('Content-Length',str(len(data))); self.end_headers(); self.wfile.write(data); return
        raise Fault(404,'Not found')

def discovery_response(data, source, service):
    try:
        addr=ipaddress.IPv4Address(source)
        if not any(addr in net for net in (ipaddress.IPv4Network('10.0.0.0/8'),ipaddress.IPv4Network('172.16.0.0/12'),ipaddress.IPv4Network('192.168.0.0/16'))): return None
        prefix=('DS17|'+service+'|').encode('ascii')
        if data.startswith(prefix) and re.fullmatch(rb'[a-f0-9]{32}',data[len(prefix):]): return data
    except (ValueError,UnicodeError): pass
    return None

def pairing_discovery_response(data, source, core):
    # No credentials in broadcast queries; the reply proves knowledge of the short code.
    if not re.fullmatch(rb'DS21PAIR\|[a-f0-9]{32}\|[a-f0-9]{32}',data): return None
    try:
        ip=ipaddress.IPv4Address(source)
        if not any(ip in ipaddress.IPv4Network(n) for n in ('10.0.0.0/8','172.16.0.0/12','192.168.0.0/16')): return None
    except ValueError: return None
    _, tag, nonce=data.decode('ascii').split('|')
    if not core.lock.acquire(timeout=0.05): return None
    try:
        for secret, (_, expiry) in core.invites.items():
            if expiry<=time.time() or not re.fullmatch('[A-Z2-7]{12}',secret): continue
            if not hmac.compare_digest(tag,hashlib.sha256(secret.encode()).hexdigest()[:32]): continue
            payload='DS21PAIR|'+tag+'|'+nonce+'|'+core.pin+'|'+core.service
            proof=hmac.new(secret.encode(),payload.encode(),hashlib.sha256).hexdigest()
            return (payload+'|'+proof).encode('ascii')
    finally: core.lock.release()
    return None

def direct_discovery(sock, core, stop):
    sock.settimeout(1.0); window=time.monotonic(); sent=0
    while not stop.is_set():
        try:
            data, addr=sock.recvfrom(256)
            now=time.monotonic()
            if now-window>=1: window=now; sent=0
            reply=discovery_response(data,addr[0],core.service)
            if reply is None and sent<20: reply=pairing_discovery_response(data,addr[0],core)
            if reply is not None and sent<20:
                sock.sendto(reply,addr); sent+=1
        except socket.timeout: continue
        except OSError: break

class ClientRegistry:
    """Short-lived local UI leases. The launcher owns automatic side effects while alive."""
    def __init__(self, parent):
        self.parent=parent; self.lock=threading.Lock(); self.clients={}; self.primary=None; self.generation=0; self.frozen=False; self.parents=set([parent] if parent and parent>=2 else [])
    def alive(self,pid):
        if not pid: return False
        try: os.kill(pid,0); return True
        except OSError: return False
    def prune(self):
        now=time.monotonic()
        before=len(self.clients)
        self.clients={k:v for k,v in self.clients.items() if (self.frozen or v[1]>now) and self.alive(v[0])}
        if len(self.clients)!=before: self.generation+=1
        if self.primary not in self.clients: self.primary=None
    def touch(self,client,pid):
        if not self.alive(pid): raise Fault(400,'Client no longer running')
        with self.lock:
            self.prune()
            if client in self.clients and self.frozen and self.clients[client][0]!=pid: raise Fault(409,'Client identity changed during maintenance')
            if client not in self.clients and len(self.clients)>=16: raise Fault(429,'Too many local clients')
            if client not in self.clients or self.clients[client][0]!=pid: self.generation+=1
            self.clients[client]=(pid,time.monotonic()+30)
            if self.alive(self.parent): primary=pid==self.parent
            else:
                if self.primary is None: self.primary=client
                primary=self.primary==client
            return {'primary':primary}
    def roster(self):
        with self.lock:
            self.prune()
            clients={k:v[0] for k,v in self.clients.items()}
            return {'clients':clients,'generation':self.generation,
                    'parents':sorted(p for p in self.parents if self.alive(p)),
                    'unregisteredParent':any(self.alive(p) and p not in clients.values() for p in self.parents)}
    def freeze(self,clients=None,parents=None):
        with self.lock:
            self.frozen=True
            if clients:
                for k,pid in clients.items():
                    if self.alive(pid): self.clients[k]=(pid,time.monotonic()+30)
            if parents: self.parents.update(parents)
            self.prune()
    def thaw(self):
        with self.lock:
            self.frozen=False; self.parents=set([self.parent] if self.parent and self.parent>=2 else []); self.prune()
    def has_clients(self):
        with self.lock:
            self.prune(); return bool(self.clients)

def main():
    ap=argparse.ArgumentParser(); ap.add_argument('--state',required=True); ap.add_argument('--ready',required=True); ap.add_argument('--port',type=int,default=43831); ap.add_argument('--parent-pid',type=int); ap.add_argument('--activation-hold',action='store_true'); a=ap.parse_args()
    os.umask(0o077); root=Path(a.state); root.mkdir(mode=0o700,parents=True,exist_ok=True); instance=open(root/'instance.lock','a');
    try: fcntl.flock(instance,fcntl.LOCK_EX|fcntl.LOCK_NB)
    except BlockingIOError: raise SystemExit('Share Beta core is already running')
    descriptor=root/'shared-engine.json'
    # Only the holder of the state lock may replace the discovery descriptor.
    descriptor.unlink(missing_ok=True)
    registry=ClientRegistry(a.parent_pid)
    core=Core(a.state); token=os.environ['DROPSHELF_ADMIN_TOKEN']; context=ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER); context.minimum_version=ssl.TLSVersion.TLSv1_2; context.options |= ssl.OP_NO_COMPRESSION; context.load_cert_chain(core.cert,core.key)
    core.client_registry=registry
    core.maintenance.restore_registry()
    if a.activation_hold: core.maintenance.hold_startup(os.environ.pop('DROPSHELF_ACTIVATION_TOKEN',''))
    peer=Server(('0.0.0.0',a.port),core,tls=context); core.port=peer.server_port; admin=Server(('127.0.0.1',0),core,admin=token)
    if a.parent_pid:
        def watch_parent():
            idle_since=None
            while True:
                if registry.alive(a.parent_pid) or registry.has_clients(): idle_since=None
                elif idle_since is None: idle_since=time.monotonic()
                elif time.monotonic()-idle_since>=35 and core.maintenance.idle_exit(): admin.shutdown(); return
                time.sleep(2)
        threading.Thread(target=watch_parent,daemon=True).start()
    thread=threading.Thread(target=peer.serve_forever,daemon=True); thread.start(); advertisement=None
    discovery_sock=None; discovery_stop=threading.Event()
    try:
        discovery_sock=socket.socket(socket.AF_INET,socket.SOCK_DGRAM); discovery_sock.bind(('0.0.0.0',core.port)); threading.Thread(target=direct_discovery,args=(discovery_sock,core,discovery_stop),daemon=True).start(); log('direct.discovery.ready')
    except OSError:
        if discovery_sock: discovery_sock.close(); discovery_sock=None
        log('direct.discovery.unavailable')
    try:
        if shutil.which('dns-sd'): advertisement=subprocess.Popen(['dns-sd','-R',core.service,'_dsconnect._tcp','local.',str(core.port)],stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
        atom(descriptor,{'schema':1,'engineVersion':ENGINE_VERSION,'adminPort':admin.server_port,'pid':os.getpid(),'token':token}); log('listener.ready'); atom(Path(a.ready),{'adminPort':admin.server_port,'peerPort':core.port,'service':core.service,'pin':core.pin})
        # Never raise an asynchronous exception inside socketserver/threading locks.
        # The signal handler only sets a flag; the main thread coordinates shutdown.
        admin_thread=threading.Thread(target=admin.serve_forever,daemon=True); admin_thread.start()
        while admin_thread.is_alive():
            if STOP_REQUESTED:
                admin.shutdown(); admin_thread.join(); break
            admin_thread.join(timeout=0.2)
    finally:
        discovery_stop.set()
        if discovery_sock: discovery_sock.close()
        if advertisement: advertisement.terminate()
        with core.lock: core.stop_pair_ad()
        peer.shutdown(); peer.server_close(); admin.server_close()
        descriptor.unlink(missing_ok=True)

STOP_REQUESTED=False

if __name__=='__main__':
    import signal
    def stop(*_):
        global STOP_REQUESTED
        STOP_REQUESTED=True
    signal.signal(signal.SIGTERM,stop)
    signal.signal(signal.SIGINT,stop)
    main()
