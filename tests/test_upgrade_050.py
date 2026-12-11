"""Isolated signed-package engine-side migration, not a native Main updater test."""
import hashlib, importlib.util, json, os, pathlib, subprocess, tempfile, unittest, zipfile
import test_maintenance_049 as maintenance
from test_maintenance_049 import CANDIDATE as BASE, ROOT, uid
CANDIDATE=ROOT/'core/candidates/server-0.50.0.py'
from unittest.mock import patch
from test_engine_signing_049 import load

class Upgrade050(unittest.TestCase):
    setUp=maintenance.Maintenance049.setUp; start=maintenance.Maintenance049.start; stop=maintenance.Maintenance049.stop
    tearDown=maintenance.Maintenance049.tearDown; req=maintenance.Maintenance049.req; pair=maintenance.Maintenance049.pair
    admin_req=maintenance.Maintenance049.admin_req; begin=maintenance.Maintenance049.begin; m=maintenance.Maintenance049.m
    offer=maintenance.Maintenance049.offer; upload=maintenance.Maintenance049.upload
    script=BASE; held=False; parent=None
    def test_verified_signed_upgrade_abort_and_commit(self):
        signer=load('signer049_upgrade','integration/component_package.py')
        verifier=load('verifier049_upgrade','integration/verify_package.py')
        ssl=os.environ.get('CONNECT_OPENSSL','openssl')
        key=self.dir/'test-key.pem'; pub=self.dir/'test-pub.pem'; asset=self.dir/'test-asset.zip'
        subprocess.run([ssl,'genpkey','-algorithm','ED25519','-out',str(key)],check=True); key.chmod(0o600)
        subprocess.run([ssl,'pkey','-in',str(key),'-pubout','-out',str(pub)],check=True)
        der=subprocess.check_output([ssl,'pkey','-pubin','-in',str(pub),'-pubout','-outform','DER']); pin=hashlib.sha256(der[12:]).hexdigest()
        # Test-only override; production signer remains unable to resolve 0.50.0.
        with self.assertRaises(ValueError): signer.payload_paths('0.50.0')
        with patch.object(signer,'payload_paths',return_value=(CANDIDATE,ROOT/'core/candidates/manifest-0.50.0.json')): signer.make(key,asset,'0.50.0')
        meta,_=verifier.verify(asset,pub,'0.50.0','0.49.0',pin)
        builder=load('builder050','tools/engine_asset.py')
        with self.assertRaises(ValueError): verifier.verify(asset,pub,'0.50.0','0.49.0',builder.PRODUCTION_RAW_SHA256)
        with self.assertRaises(ValueError): verifier.verify(asset,pub,'0.50.0','0.50.0',pin)
        candidate=self.dir/'verified-server.py'
        with zipfile.ZipFile(asset) as z: candidate.write_bytes(z.read('server.py')); ui=json.loads(z.read('manifest-v1.json'))
        self.assertEqual(hashlib.sha256(candidate.read_bytes()).hexdigest(),meta['files']['server.py'])
        oldinfo=self.admin_req('/component/info'); self.assertEqual(oldinfo['engineVersion'],'0.49.0')
        phone=self.pair(); token=phone['token']; cert=self.info['pin']; data=b'engine upgrade receipt'*4096
        obj=self.upload(token,data); p='/v1/uploads/'+obj['id']; self.req(p+'?offset=0','PUT',raw=data,token=token); self.req(p+'/finish','POST',{},token=token)
        before=self.admin_req('/status')['received']; self.assertEqual(pathlib.Path(before[0]['path']).read_bytes(),data)
        reqid=uid(); res=self.begin(reqid); rid=res['reservation']; self.assertTrue(res['durable']); self.assertIsNone(res['expiresIn'])
        self.m('prepare',rid); self.m('shutdown',rid); self.assertEqual(self.proc.wait(timeout=8),0); self.stop()
        self.script=candidate; self.held=True; self.start(); info=self.admin_req('/component/info')
        self.assertEqual(info['engineVersion'],'0.50.0'); self.assertEqual(info['payloadSHA256'],meta['files']['server.py'])
        self.assertEqual({k:info[k] for k in oldinfo if k not in ('engineVersion','payloadSHA256')},{k:v for k,v in oldinfo.items() if k not in ('engineVersion','payloadSHA256')}); self.assertEqual(info['transferControlAPI'],1); self.assertEqual(info['remotePreviewAPI'],1)
        self.assertEqual(self.admin_req('/ui/manifest'),ui); self.assertEqual(self.info['pin'],cert)
        self.req('/v1/ping',token=token,expected=503)
        self.admin_req('/activation/abort',{'activationToken':self.secret,'payloadSHA256':info['payloadSHA256']}); self.assertEqual(self.proc.wait(timeout=8),0); self.stop()
        # Pre-commit recovery to 0.49, explicitly cancel the recovered durable reservation.
        self.script=BASE; self.held=False; self.start(); self.assertEqual(self.admin_req('/maintenance/status')['phase'],'stopping'); self.m('cancel',rid)
        self.assertTrue(self.req('/v1/ping',token=token)['ok']); self.assertEqual(self.admin_req('/status')['received'],before)
        rid=self.begin()['reservation']; self.m('prepare',rid); self.m('shutdown',rid); self.assertEqual(self.proc.wait(timeout=8),0); self.stop()
        self.script=candidate; self.held=True; self.start(); info=self.admin_req('/component/info')
        self.admin_req('/activation/commit',{'activationToken':self.secret,'payloadSHA256':info['payloadSHA256']})
        self.assertTrue(self.req('/v1/ping',token=token)['ok']); self.assertEqual(self.info['pin'],cert); self.assertEqual(self.admin_req('/status')['received'],before); self.assertEqual(pathlib.Path(before[0]['path']).read_bytes(),data)
        self.assertFalse((self.state/'maintenance-reservation-v1.json').exists()); self.assertFalse(self.admin_req('/maintenance/status')['reserved'])
        self.stop(); self.held=False; self.start(); self.assertTrue(self.req('/v1/ping',token=token)['ok']); self.assertEqual(self.admin_req('/status')['received'],before)
if __name__=='__main__': unittest.main()
