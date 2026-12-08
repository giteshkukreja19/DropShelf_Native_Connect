#!/usr/bin/env python3
"""Isolated process upgrade/rollback simulation. No host installation or real data."""
import hashlib, pathlib, runpy, subprocess, sys, tempfile
import test_core

ROOT=pathlib.Path(__file__).resolve().parents[1]

def main(old):
    if old.resolve()==ROOT: raise ValueError('Provide the extracted v0.40.0 source folder')
    with tempfile.TemporaryDirectory() as tmp:
        d=pathlib.Path(tmp); key=d/'key.pem'; pub=d/'public.pem'
        subprocess.run(['openssl','genpkey','-algorithm','ED25519','-out',str(key)],check=True)
        subprocess.run(['openssl','pkey','-in',str(key),'-pubout','-out',str(pub)],check=True,stdout=subprocess.DEVNULL)
        roots=[]
        for src,version,floor in [(old,'0.40.0','0.39.0'),(ROOT,'0.42.0','0.40.0')]:
            pack=runpy.run_path(str(src/'integration/component_package.py'))
            archive=d/(version+'.zip'); stage=d/version; stage.mkdir()
            pack['make'](key,archive)
            assert pack['verify'](pub,archive,floor,stage/'core')['version']==version
            roots.append(stage)
        previous=test_core.ROOT; test_core.ROOT=roots[0]
        case=test_core.CoreTest(); case.setUp()
        try:
            assert case.req('/component/info',admin=True)['engineVersion']=='0.40.0'
            phone=case.pair(); token=phone['token']; pin=case.info['pin']
            content=b'preserved across component versions'; ident=test_core.uid(); path='/v1/uploads/'+ident
            case.req('/v1/uploads','POST',{'id':ident,'batch':test_core.uid(),'name':'migration.txt','size':len(content),'sha':hashlib.sha256(content).hexdigest()},token)
            case.req(path+'?offset=0','PUT',token=token,raw=content); case.req(path+'/finish','POST',{},token)
            received=pathlib.Path(case.req('/status',admin=True)['received'][0]['path'])
            body={'schema':1,'action':'engine.checkHealth'}
            case.req('/ui/action','POST',body,admin=True,expected=404)
            for root,version,has_action in [(roots[1],'0.42.0',True),(roots[0],'0.40.0',False)]:
                case.stop(); test_core.ROOT=root; case.start()
                assert case.info['pin']==pin
                assert case.req('/component/info',admin=True)['engineVersion']==version
                assert case.req('/v1/ping',token=token)['ok']
                manifest=case.req('/ui/manifest',admin=True)
                assert any(c.get('action')==body['action'] for s in manifest['sections'] for c in s['controls'])==has_action
                case.req('/ui/action','POST',body,admin=True,expected=200 if has_action else 404)
                assert received.read_bytes()==content
                assert case.req('/status',admin=True)['received'][0]['id']==ident
                print('Verified',version,'pairing, certificate, history, received bytes, dynamic action',flush=True)
        finally:
            case.tearDown(); test_core.ROOT=previous
    print('Isolated upgrade and explicit rollback simulation passed. No host updater exercised.')

if __name__=='__main__':
    if len(sys.argv)!=2: raise SystemExit('Usage: python3 tests/validate_component_cycle.py /path/to/extracted/0.40.0')
    main(pathlib.Path(sys.argv[1]).resolve())
