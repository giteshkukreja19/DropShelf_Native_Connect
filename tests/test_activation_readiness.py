"""Local, isolated candidate checks. Never targets the installed engine."""
import hashlib
import json
import os
import ssl
import subprocess
import sys
import time
import unittest
from pathlib import Path
import test_core
ROOT=test_core.ROOT; uid=test_core.uid

class ReadinessTests(unittest.TestCase):
    setUp=test_core.CoreTest.setUp; start=test_core.CoreTest.start; stop=test_core.CoreTest.stop
    tearDown=test_core.CoreTest.tearDown; req=test_core.CoreTest.req; pair=test_core.CoreTest.pair

    def test_two_clients_and_membership_change(self):
        a,b=uid(),uid(); pid=os.getpid()
        for client in (a,b): self.req('/client/lease','POST',{'client':client,'pid':pid},admin=True)
        token=self.req('/maintenance/begin','POST',{},admin=True)['reservation']
        body={'reservation':token}
        def call(route, extra=None, expected=200, auth=None):
            return self.req('/maintenance/'+route,'POST',{**body,**(extra or {})},admin=True,expected=expected,token=auth)
        call('prepare',expected=401,auth='wrong')
        self.assertFalse(call('prepare')['allClientsReady'])
        call('ack',{'client':uid(),'pid':pid},409)
        self.assertFalse(call('ack',{'client':a,'pid':pid})['allClientsReady'])
        self.req('/client/lease','POST',{'client':a,'pid':pid},admin=True)
        result=call('ack',{'client':b,'pid':pid})
        self.assertTrue(result['allClientsReady']); self.assertFalse(result['activationAllowed'])
        self.assertTrue(call('readiness')['allClientsReady'])
        self.req('/client/lease','POST',{'client':uid(),'pid':pid},admin=True)
        call('readiness',expected=409)
        call('cancel');call('readiness',expected=409)

class RestartRehearsal(unittest.TestCase):
    setUp=test_core.CoreTest.setUp; stop=test_core.CoreTest.stop; tearDown=test_core.CoreTest.tearDown
    req=test_core.CoreTest.req; pair=test_core.CoreTest.pair
    script=ROOT/'core/compat/server-0.42.0.py'
    def start(self):
        self.ready.unlink(missing_ok=True)
        self.proc=subprocess.Popen([sys.executable,str(self.script),'--state',str(self.state),'--ready',str(self.ready),'--port','0'],env={**os.environ,'DROPSHELF_ADMIN_TOKEN':self.admin},stdout=subprocess.DEVNULL,stderr=subprocess.PIPE)
        for _ in range(200):
            if self.ready.exists():break
            if self.proc.poll() is not None:self.fail(self.proc.stderr.read().decode())
            time.sleep(.03)
        else:self.fail('start timeout')
        self.info=json.loads(self.ready.read_text()); self.context=ssl.create_default_context(cafile=str(self.state/'cert.pem'));self.context.check_hostname=False
    def test_offline_candidate_and_rollback_preserve_pairing_and_file(self):
        phone=self.pair(); token=phone['token']; data=b'preserved sample'; ident=uid(); batch=uid()
        self.req('/v1/uploads','POST',{'id':ident,'batch':batch,'name':'sample.bin','size':len(data),'sha':hashlib.sha256(data).hexdigest()},token=token)
        self.req('/v1/uploads/'+ident+'?offset=0','PUT',token=token,raw=data)
        self.req('/v1/uploads/'+ident+'/finish','POST',{},token=token)
        before=self.req('/status',admin=True)['received']; self.assertEqual(len(before),1)
        pin=self.info['pin']; self.stop()
        for script, version in [(ROOT/'core/server.py','0.43.0'),(ROOT/'core/compat/server-0.42.0.py','0.42.0')]:
            self.script=script;self.start()
            self.assertEqual(self.req('/component/info',admin=True)['engineVersion'],version)
            self.assertEqual(self.info['pin'],pin)
            self.assertTrue(self.req('/v1/ping',token=token)['ok'])
            after=self.req('/status',admin=True)['received'];self.assertEqual(after,before)
            self.assertIn(data,[p.read_bytes() for p in (self.state/'Received/Files').rglob('*') if p.is_file()])
            self.stop()

if __name__=='__main__': unittest.main()
