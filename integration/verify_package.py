#!/usr/bin/env python3
"""Reference format-1 verification, for host tests. Not a host updater or trust bootstrap."""
import argparse, hashlib, json, os, pathlib, re, stat, subprocess, tempfile, zipfile
PAYLOAD={'server.py','manifest-v1.json'}
LIMITS={'release.json':16384,'release.sig':64,'server.py':2*1024*1024,'manifest-v1.json':65536}
VERSION=re.compile(r'(0|[1-9][0-9]{0,5})\.(0|[1-9][0-9]{0,5})\.(0|[1-9][0-9]{0,5})\Z')
HASH=re.compile(r'[0-9a-f]{64}\Z')
def version(s):
    if not isinstance(s,str) or not VERSION.fullmatch(s): raise ValueError('invalid version')
    return tuple(map(int,s.split('.')))
def pairs(items):
    result={}
    for k,v in items:
        if k in result: raise ValueError('duplicate JSON key')
        result[k]=v
    return result
def parse(raw):
    def reject(s): raise ValueError('invalid JSON constant')
    return json.loads(raw.decode('utf-8'),object_pairs_hook=pairs,parse_constant=reject)
def read(z,entry):
    with z.open(entry) as f: b=f.read(LIMITS[entry.filename]+1)
    if len(b)!=entry.file_size or len(b)>LIMITS[entry.filename]: raise ValueError('entry size mismatch')
    return b
def verify(package,key,expected,floor,pinned_raw_sha256):
    package=pathlib.Path(package); key=pathlib.Path(key)
    if package.stat().st_size>8*1024*1024: raise ValueError('package too large')
    openssl=os.environ.get('CONNECT_OPENSSL','openssl')
    der=subprocess.check_output([openssl,'pkey','-pubin','-in',str(key),'-pubout','-outform','DER'])
    prefix=bytes.fromhex('302a300506032b6570032100')
    if len(der)!=44 or not der.startswith(prefix) or hashlib.sha256(der[12:]).hexdigest()!=pinned_raw_sha256: raise ValueError('wrong pinned public key')
    with zipfile.ZipFile(package) as z:
        entries=z.infolist(); names=[e.filename for e in entries]
        if len(names)!=4 or set(names)!=set(LIMITS): raise ValueError('unexpected or duplicate member')
        for e in entries:
            mode=(e.external_attr>>16)&0xffff
            if e.is_dir() or stat.S_IFMT(mode) not in (0,stat.S_IFREG) or e.flag_bits&1 or e.compress_type not in (zipfile.ZIP_STORED,zipfile.ZIP_DEFLATED) or e.file_size>LIMITS[e.filename]: raise ValueError('invalid member')
        raw=read(z,z.getinfo('release.json')); sig=read(z,z.getinfo('release.sig'))
        if len(sig)!=64: raise ValueError('invalid signature length')
        with tempfile.TemporaryDirectory() as tmp:
            p=pathlib.Path(tmp); (p/'release').write_bytes(raw); (p/'sig').write_bytes(sig); (p/'pub').write_bytes(der)
            subprocess.run([openssl,'pkeyutl','-verify','-rawin','-pubin','-keyform','DER','-inkey',str(p/'pub'),'-in',str(p/'release'),'-sigfile',str(p/'sig')],check=True,stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
        m=parse(raw)
        if not isinstance(m,dict) or set(m)!={'format','component','version','uiSchema','adminAPI','peerProtocol','stateFormat','files'}: raise ValueError('metadata shape')
        if m['component']!='com.boski.dropshelf.connect.engine' or any(type(m[k]) is not int or m[k]!=1 for k in ('format','uiSchema','adminAPI','peerProtocol','stateFormat')): raise ValueError('incompatible contract')
        if m['version']!=expected or version(m['version'])<=version(floor): raise ValueError('version mismatch or downgrade')
        if not isinstance(m['files'],dict) or set(m['files'])!=PAYLOAD: raise ValueError('invalid file list')
        payload={n:read(z,z.getinfo(n)) for n in PAYLOAD}
        for n,b in payload.items():
            h=m['files'][n]
            if not isinstance(h,str) or not HASH.fullmatch(h) or hashlib.sha256(b).hexdigest()!=h: raise ValueError('file hash mismatch')
        ui=parse(payload['manifest-v1.json'])
        if not isinstance(ui,dict) or type(ui.get('schema')) is not int or ui['schema']!=1 or ui.get('engineVersion')!=expected: raise ValueError('UI identity mismatch')
        # Full UI validation is the native host's ConnectManifest.validated step.
        return m,hashlib.sha256(raw).hexdigest()
if __name__=='__main__':
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('--package',required=True);p.add_argument('--public-key',required=True);p.add_argument('--expected-version',required=True);p.add_argument('--minimum-version',required=True);p.add_argument('--pinned-raw-sha256',required=True);a=p.parse_args()
    m,h=verify(a.package,a.public_key,a.expected_version,a.minimum_version,a.pinned_raw_sha256);print(json.dumps({'metadata':m,'releaseMetadataSHA256':h},indent=2))
