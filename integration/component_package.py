#!/usr/bin/env python3
"""Release-side detached Ed25519 signature, using OpenSSL 3. No production key bundled.
Verifies exact bytes before creating a staged payload. Does not activate/install anything.
"""
import argparse, hashlib, json, pathlib, subprocess, tempfile, zipfile, re, os
ROOT=pathlib.Path(__file__).resolve().parents[1]
FILES={'server.py','manifest-v1.json'}
MAX_SIZE=2*1024*1024

def sha(data): return hashlib.sha256(data).hexdigest()
def openssl(args): subprocess.run([os.environ.get('CONNECT_OPENSSL','openssl'),*args],check=True,stdout=subprocess.DEVNULL)
def payload_paths(engine_version='0.43.0'):
    # Preserve the published version allowlist; the 0.42 fallback is not a signed release.
    if engine_version == '0.42.0': raise ValueError('Legacy fallback is not a signed release')
    import importlib.util
    spec=importlib.util.spec_from_file_location('connect_shared_sources',ROOT/'tools/shared_sources.py')
    sources=importlib.util.module_from_spec(spec); spec.loader.exec_module(sources)
    return sources.engine_paths(engine_version, ROOT)

def make(key,out,engine_version='0.43.0'):
    import runpy
    script, manifest = payload_paths(engine_version)
    engine=runpy.run_path(str(script))
    payload={'server.py':script.read_bytes(), 'manifest-v1.json':manifest.read_bytes()}
    if engine['ENGINE_VERSION'] != engine_version or json.loads(payload['manifest-v1.json']) != engine['UI_MANIFEST']:
        raise ValueError('Engine/manifest identity mismatch')
    meta={'format':1, 'component':'com.boski.dropshelf.connect.engine', 'version':engine['ENGINE_VERSION'],'uiSchema':1,'adminAPI':1,'peerProtocol':1,'stateFormat':1,'files':{name:sha(data) for name,data in payload.items()}}
    raw=json.dumps(meta,sort_keys=True,separators=(',',':')).encode()
    with tempfile.TemporaryDirectory() as tmp:
        d=pathlib.Path(tmp); (d/'manifest').write_bytes(raw)
        openssl(['pkeyutl','-sign','-rawin','-inkey',str(key),'-in',str(d/'manifest'),'-out',str(d/'signature')])
        signature=(d/'signature').read_bytes()
        if len(signature)!=64: raise ValueError('Ed25519 key required')
        with zipfile.ZipFile(out,'x',compression=zipfile.ZIP_DEFLATED) as z:
            z.writestr('release.json',raw); z.writestr('release.sig',signature)
            for name,data in payload.items(): z.writestr(name,data)

def verify(key,package,minimum_version,stage=None):
    def version(s):
        if not isinstance(s,str) or not re.fullmatch(r'[0-9]{1,6}\.[0-9]{1,6}\.[0-9]{1,6}',s): raise ValueError('Invalid version')
        return tuple(map(int,s.split('.')))
    with zipfile.ZipFile(package) as z:
        entries=z.infolist(); names=[x.filename for x in entries]
        if len(names)!=4 or set(names)!=FILES|{'release.json','release.sig'} or any(x.file_size>MAX_SIZE or x.flag_bits&1 for x in entries): raise ValueError('Invalid package members')
        raw=z.read('release.json'); signature=z.read('release.sig')
        if len(raw)>16384 or len(signature)!=64: raise ValueError('Invalid signature metadata')
        with tempfile.TemporaryDirectory() as tmp:
            d=pathlib.Path(tmp); (d/'manifest').write_bytes(raw); (d/'signature').write_bytes(signature)
            openssl(['pkeyutl','-verify','-rawin','-pubin','-inkey',str(key),'-in',str(d/'manifest'),'-sigfile',str(d/'signature')])
        m=json.loads(raw)
        if m.get('component')!='com.boski.dropshelf.connect.engine' or any(type(m.get(k)) is not int or m[k]!=1 for k in ('format','uiSchema','adminAPI','peerProtocol','stateFormat')): raise ValueError('Incompatible component')
        if version(m['version'])<=version(minimum_version): raise ValueError('Version must be newer than installed/trusted floor')
        if set(m['files'])!=FILES: raise ValueError('Invalid signed file list')
        payload={n:z.read(n) for n in FILES}
        if any(sha(data)!=m['files'][n] for n,data in payload.items()): raise ValueError('Payload hash mismatch')
        ui=json.loads(payload['manifest-v1.json'])
        if ui.get('schema')!=1 or ui.get('engineVersion')!=m['version']: raise ValueError('UI version mismatch')
    if stage is not None:
        # Exclusive directory; never overwrite the current engine. Caller owns activation.
        stage.mkdir(mode=0o700,parents=False,exist_ok=False)
        for n,data in {**payload,'release.json':raw,'release.sig':signature}.items():
            with (stage/n).open('xb') as f: os.fchmod(f.fileno(),0o600); f.write(data)
    return m

def main():
    p=argparse.ArgumentParser(); subs=p.add_subparsers(dest='cmd',required=True)
    a=subs.add_parser('sign'); a.add_argument('--private-key',type=pathlib.Path,required=True); a.add_argument('--out',type=pathlib.Path,required=True); a.add_argument('--engine-version',choices=['0.43.0','0.44.0','0.46.0','0.47.0','0.48.0','0.49.0'],default='0.43.0')
    a=subs.add_parser('verify'); a.add_argument('--public-key',type=pathlib.Path,required=True); a.add_argument('--package',type=pathlib.Path,required=True); a.add_argument('--minimum-version',required=True); a.add_argument('--stage',type=pathlib.Path)
    a=p.parse_args()
    if a.cmd=='sign': make(a.private_key,a.out,a.engine_version)
    else: print(json.dumps(verify(a.public_key,a.package,a.minimum_version,a.stage),indent=2))
if __name__=='__main__': main()
