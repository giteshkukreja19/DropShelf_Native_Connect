"""Offline migration from 0.43 to exact signed 0.44 candidate; isolated test key and state."""
import hashlib, pathlib, subprocess, os, secrets, unittest, json
import test_core, test_signed_activation as prior
ROOT=test_core.ROOT
class Migration044(unittest.TestCase):
    setUp=prior.SignedActivation.setUp
    tearDown=prior.SignedActivation.tearDown
    start=prior.SignedActivation.start
    stop=prior.SignedActivation.stop
    req=prior.SignedActivation.req
    pair=prior.SignedActivation.pair
    script=ROOT/'core/server.py'
    def test_signed_offline_migration(self):
        signer=prior.module('signer044',ROOT/'integration/component_package.py')
        verifier=prior.module('verify044',ROOT/'integration/verify_package.py')
        key=self.dir/'key.pem'; pub=self.dir/'pub.pem'; pkg=self.dir/'candidate.zip'; stage=self.dir/'signed'
        exe=os.environ.get('CONNECT_OPENSSL','openssl')
        subprocess.run([exe,'genpkey','-algorithm','ED25519','-out',str(key)],check=True)
        subprocess.run([exe,'pkey','-in',str(key),'-pubout','-out',str(pub)],check=True)
        der=subprocess.check_output([exe,'pkey','-pubin','-in',str(pub),'-outform','DER'])
        pin=hashlib.sha256(der[12:]).hexdigest()
        signer.make(key,pkg,'0.44.0')
        meta,digest=verifier.verify(pkg,pub,'0.44.0','0.43.0',pin)
        import sys; sys.path.insert(0,str(ROOT/"tools")); import release
        self.assertEqual(digest,release.METADATA_SHA)
        with self.assertRaises(ValueError): verifier.verify(pkg,pub,'0.44.0','0.44.0',pin)
        signer.verify(pub,pkg,'0.43.0',stage)
        phone=self.pair(); token=phone['token']; cert=self.info['pin']
        data=b'original before migration'; ident=test_core.uid(); path='/v1/uploads/'+ident
        self.req('/v1/uploads','POST',dict(id=ident,batch=test_core.uid(),name='sample.bin',size=len(data),sha=hashlib.sha256(data).hexdigest()),token=token)
        self.req(path+'?offset=0','PUT',raw=data,token=token); self.req(path+'/finish','POST',{},token=token)
        before=self.req('/status',admin=True)['received']; self.stop()
        self.held=True; self.secret=secrets.token_urlsafe(32); self.script=stage/'server.py'; self.start()
        info=self.req('/component/info',admin=True)
        self.assertEqual(info['engineVersion'],'0.44.0'); self.assertEqual(info['payloadSHA256'],meta['files']['server.py']); self.assertEqual(cert,self.info['pin'])
        self.assertEqual(self.req('/ui/manifest',admin=True),json.loads((stage/'manifest-v1.json').read_text()))
        self.assertEqual(self.req('/status',admin=True)['received'],before)
        self.assertTrue(self.req('/maintenance/status',admin=True)['startupHeld'])
        self.req('/v1/ping',token=token,expected=503)
        self.req('/client/lease','POST',{'client':test_core.uid(),'pid':os.getpid()},admin=True,expected=503)
        self.stop(); self.held=False; self.script=ROOT/'core/server.py'; self.start()
        self.assertEqual(self.info['pin'],cert); self.assertTrue(self.req('/v1/ping',token=token)['ok']); self.assertEqual(self.req('/status',admin=True)['received'],before)
        self.stop(); self.held=True; self.secret=secrets.token_urlsafe(32); self.script=stage/'server.py'; self.start()
        self.req('/activation/commit','POST',{'activationToken':self.secret,'payloadSHA256':info['payloadSHA256']},admin=True)
        self.assertTrue(self.req('/v1/ping',token=token)['ok']); self.assertEqual(self.req('/status',admin=True)['received'],before)
        self.assertEqual(pathlib.Path(before[0]['path']).read_bytes(),data)
        self.req('/v1/device-telemetry','POST',{'battery':{'percent':65,'charging':False}},token=token,route='Local Wi-Fi')
        self.assertEqual(self.req('/status',admin=True)['devices'][0]['telemetry']['battery']['percent'],65)
        self.stop(); self.held=False; self.start()
        self.assertTrue(self.req('/v1/ping',token=token)['ok']); self.assertEqual(self.req('/status',admin=True)['received'],before)
if __name__=='__main__': unittest.main()
