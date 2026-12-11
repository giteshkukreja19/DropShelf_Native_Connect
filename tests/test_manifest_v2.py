import hashlib, importlib.util, json, os, pathlib, runpy, subprocess, tempfile, unittest, zipfile
import test_signed_activation as prior
ROOT=pathlib.Path(__file__).resolve().parents[1]
CANDIDATE=ROOT/'core/candidates/server-0.45.0.py'
MANIFEST=ROOT/'core/candidates/manifest-0.45.0.json'
class ManifestV2(unittest.TestCase):
    def test_candidate_identity(self):
        info=runpy.run_path(str(CANDIDATE)); manifest=json.loads(MANIFEST.read_bytes())
        self.assertEqual(info['UI_MANIFEST'],manifest)
        self.assertEqual(info['component_info']()['uiManifestExtension'],2)
        self.assertEqual(manifest['schema'],1)
        self.assertEqual(manifest['uiV2']['schema'],2)
        self.assertEqual(hashlib.sha256((ROOT/'core/candidates/server-0.44.0.py').read_bytes()).hexdigest(),'8ea92476d9d32c514cd5af18c5bf3b6dc295d78823e50be90fc35d489cbbcfd7')
        self.assertEqual(hashlib.sha256((ROOT/'core/candidates/manifest-0.44.0.json').read_bytes()).hexdigest(),'0839966fc4f2696dd631803a2c4d2f5c5cdb9c63e08fd4c44749290a29e7a3e4')
    def test_test_key_signature(self):
        with tempfile.TemporaryDirectory() as tmp:
            d=pathlib.Path(tmp); key=d/'key'; pub=d/'pub'; raw=d/'release'; sig=d/'sig'; pkg=d/'test.zip'
            exe=os.environ.get('CONNECT_OPENSSL','openssl')
            subprocess.run([exe,'genpkey','-algorithm','ED25519','-out',str(key)],check=True)
            subprocess.run([exe,'pkey','-in',str(key),'-pubout','-out',str(pub)],check=True)
            der=subprocess.check_output([exe,'pkey','-pubin','-in',str(pub),'-outform','DER'])
            payload={'server.py':CANDIDATE.read_bytes(),'manifest-v1.json':MANIFEST.read_bytes()}
            meta={'format':1,'component':'com.boski.dropshelf.connect.engine','version':'0.45.0','uiSchema':1,'adminAPI':1,'peerProtocol':1,'stateFormat':1,'files':{k:hashlib.sha256(v).hexdigest() for k,v in payload.items()}}
            raw.write_bytes(json.dumps(meta,sort_keys=True,separators=(',',':')).encode())
            subprocess.run([exe,'pkeyutl','-sign','-rawin','-inkey',str(key),'-in',str(raw),'-out',str(sig)],check=True)
            with zipfile.ZipFile(pkg,'w') as z:
                for k,v in {**payload,'release.json':raw.read_bytes(),'release.sig':sig.read_bytes()}.items(): z.writestr(k,v)
            verifier=prior.module('v2verify',ROOT/'integration/verify_package.py')
            self.assertEqual(verifier.verify(pkg,pub,'0.45.0','0.44.0',hashlib.sha256(der[12:]).hexdigest())[0],meta)
            with zipfile.ZipFile(pkg,'a') as z: z.writestr('extra.json',b'{}')
            with self.assertRaises(ValueError): verifier.verify(pkg,pub,'0.45.0','0.44.0',hashlib.sha256(der[12:]).hexdigest())
class LiveV2(unittest.TestCase):
    setUp=prior.SignedActivation.setUp; tearDown=prior.SignedActivation.tearDown
    start=prior.SignedActivation.start; stop=prior.SignedActivation.stop; req=prior.SignedActivation.req; pair=prior.SignedActivation.pair
    script=CANDIDATE
    def test_authenticated_manifest_and_no_arbitrary_actions(self):
        self.assertEqual(self.req('/ui/manifest',admin=True),json.loads(MANIFEST.read_bytes()))
        self.assertEqual(self.req('/component/info',admin=True)['uiManifestExtension'],2)
        self.req('/ui/manifest',admin=True,token='wrong',expected=401)
        phone=self.pair(); self.req('/ui/manifest',token=phone['token'],expected=404)
        self.req('/ui/action','POST',{'schema':1,'action':'engine.checkHealth'},admin=True)
        self.req('/ui/action','POST',{'schema':2,'action':'engine.checkHealth'},admin=True,expected=400)
        self.req('/ui/action','POST',{'schema':1,'action':'engine.remoteFiles'},admin=True,expected=404)
        self.req('/ui/action','POST',{'schema':1,'action':'engine.checkHealth','url':'https://example.org'},admin=True,expected=400)
        self.assertTrue(self.req('/v1/ping',token=phone['token'])['ok'])
