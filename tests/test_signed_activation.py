"""Offline migration rehearsal, using a verified signed candidate and isolated data."""
import hashlib, importlib.util, os, pathlib, subprocess, tempfile, unittest
import test_core
import test_activation_readiness

ROOT=test_core.ROOT

def module(name,path):
    spec=importlib.util.spec_from_file_location(name,path); mod=importlib.util.module_from_spec(spec); spec.loader.exec_module(mod); return mod

class SignedActivation(unittest.TestCase):
    setUp=test_activation_readiness.RestartRehearsal.setUp; stop=test_activation_readiness.RestartRehearsal.stop
    tearDown=test_activation_readiness.RestartRehearsal.tearDown; req=test_activation_readiness.RestartRehearsal.req; pair=test_activation_readiness.RestartRehearsal.pair
    script=ROOT/'core/compat/server-0.42.0.py'
    def start(self):
        if not getattr(self,'held',False): return test_activation_readiness.RestartRehearsal.start(self)
        import json,ssl,sys,time
        self.ready.unlink(missing_ok=True)
        self.proc=subprocess.Popen([sys.executable,str(self.script),'--state',str(self.state),'--ready',str(self.ready),'--port','0','--activation-hold'],env={**os.environ,'DROPSHELF_ADMIN_TOKEN':self.admin,'DROPSHELF_ACTIVATION_TOKEN':self.secret},stdout=subprocess.DEVNULL,stderr=subprocess.PIPE)
        for _ in range(200):
            if self.ready.exists(): break
            if self.proc.poll() is not None: self.fail(self.proc.stderr.read().decode())
            time.sleep(.03)
        else: self.fail('held candidate startup timed out')
        self.info=json.loads(self.ready.read_text());self.context=ssl.create_default_context(cafile=str(self.state/'cert.pem'));self.context.check_hostname=False
    def test_signed_candidate_precommit_recovery(self):
        signer=module('signer',ROOT/'integration/component_package.py')
        verifier=module('verifier',ROOT/'integration/verify_package.py')
        key=self.dir/'test-key.pem'; pub=self.dir/'test-pub.pem'; pkg=self.dir/'candidate.zip'
        openssl=os.environ.get('CONNECT_OPENSSL','openssl')
        subprocess.run([openssl,'genpkey','-algorithm','ED25519','-out',str(key)],check=True)
        subprocess.run([openssl,'pkey','-in',str(key),'-pubout','-out',str(pub)],check=True)
        der=subprocess.check_output([openssl,'pkey','-pubin','-in',str(pub),'-outform','DER'])
        pin=hashlib.sha256(der[12:]).hexdigest()
        signer.make(key,pkg)
        meta,digest=verifier.verify(pkg,pub,'0.43.0','0.42.0',pin)
        self.assertEqual(len(digest),64)
        with self.assertRaises(ValueError): verifier.verify(pkg,pub,'0.43.0','0.42.0','0'*64)
        stage=self.dir/'signed'; signer.verify(pub,pkg,'0.42.0',stage)
        phone=self.pair(); token=phone['token']; ident=test_core.uid(); data=b'preserve original file'; path='/v1/uploads/'+ident
        self.req('/v1/uploads','POST',{'id':ident,'batch':test_core.uid(),'name':'sample.bin','size':len(data),'sha':hashlib.sha256(data).hexdigest()},token=token)
        self.req(path+'?offset=0','PUT',raw=data,token=token); self.req(path+'/finish','POST',{},token=token)
        before=self.req('/status',admin=True)['received']; cert=self.info['pin']; self.stop()
        import secrets
        self.secret=secrets.token_urlsafe(32); self.held=True; self.script=stage/'server.py'; self.start()
        info=self.req('/component/info',admin=True); self.assertEqual(info['engineVersion'],'0.43.0')
        self.assertEqual(info['payloadSHA256'],meta['files']['server.py']);self.assertEqual(self.info['pin'],cert)
        self.assertEqual(self.req('/ui/manifest',admin=True)['engineVersion'],'0.43.0')
        self.assertEqual(self.req('/status',admin=True)['received'],before)
        self.assertTrue(self.req('/maintenance/status',admin=True)['startupHeld'])
        self.req('/v1/ping',token=token,expected=503)
        self.req('/client/lease','POST',{'client':test_core.uid(),'pid':os.getpid()},admin=True,expected=503)
        self.req('/activation/commit','POST',{'activationToken':'wrong','payloadSHA256':info['payloadSHA256']},admin=True,expected=409)
        # Precommit recovery: no writes from peers on candidate before rollback.
        self.stop();self.held=False;self.script=ROOT/'core/compat/server-0.42.0.py';self.start()
        self.assertEqual(self.req('/component/info',admin=True)['engineVersion'],'0.42.0')
        self.assertTrue(self.req('/v1/ping',token=token)['ok']);self.assertEqual(self.info['pin'],cert)
        self.assertEqual(self.req('/status',admin=True)['received'],before)
        self.assertEqual(pathlib.Path(before[0]['path']).read_bytes(),data)

        # Rehearse successful activation after rollback, with the exact same signed payload.
        self.stop();self.held=True;self.script=stage/'server.py';self.start()
        proof={'activationToken':self.secret,'payloadSHA256':meta['files']['server.py']}
        self.req('/activation/commit','POST',proof,admin=True,token='wrong',expected=401)
        self.assertTrue(self.req('/activation/commit','POST',proof,admin=True)['ok'])
        self.assertFalse(self.req('/maintenance/status',admin=True)['startupHeld'])
        self.assertTrue(self.req('/v1/ping',token=token)['ok'])
        self.req('/activation/commit','POST',proof,admin=True,expected=409)
