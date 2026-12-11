"""Real loopback subprocess tests; never access live user state or production keys."""
import hashlib, http.client, json, os, pathlib, secrets, ssl, subprocess, sys, time, unittest, uuid, runpy
import test_core
ROOT=test_core.ROOT; uid=test_core.uid
CANDIDATE=ROOT/'core/candidates/server-0.49.0.py'
BASE=ROOT/'core/candidates/server-0.48.0.py'
class Maintenance049(unittest.TestCase):
    setUp=test_core.CoreTest.setUp; req=test_core.CoreTest.req; pair=test_core.CoreTest.pair
    script=CANDIDATE; held=False; parent=None
    def start(self):
        self.ready.unlink(missing_ok=True); self.admin=secrets.token_urlsafe(32)
        args=[sys.executable,str(self.script),'--state',str(self.state),'--ready',str(self.ready),'--port','0']
        env={**os.environ,'DROPSHELF_ADMIN_TOKEN':self.admin}
        if self.held:
            self.secret=secrets.token_urlsafe(32); env['DROPSHELF_ACTIVATION_TOKEN']=self.secret; args+=['--activation-hold']
        if self.parent: args+=['--parent-pid',str(self.parent)]
        self.proc=subprocess.Popen(args,env=env,stdout=subprocess.DEVNULL,stderr=subprocess.PIPE)
        for _ in range(200):
            if self.ready.exists(): break
            if self.proc.poll() is not None: self.fail(self.proc.stderr.read().decode())
            time.sleep(.025)
        else: self.fail('startup timeout')
        self.info=json.loads(self.ready.read_text()); self.context=ssl.create_default_context(cafile=str(self.state/'cert.pem')); self.context.check_hostname=False
    def stop(self,crash=False):
        if self.proc.poll() is None:
            (self.proc.kill if crash else self.proc.terminate)(); self.proc.wait(timeout=8)
        self.proc.stderr.close()
    def tearDown(self):
        self.stop(); self.tmp.cleanup()
    def admin_req(self,path,obj=None,expected=200,token=None):
        return self.req(path,'POST' if obj is not None else 'GET',obj,admin=True,expected=expected,token=token)
    def begin(self,requestID=None):
        return self.admin_req('/maintenance/begin',{'requestID':requestID or uid()})
    def m(self,op,reservation,extra=None,expected=200,token=None):
        return self.admin_req('/maintenance/'+op,{'reservation':reservation,**(extra or {})},expected,token)
    def offer(self,token,device,data):
        source=self.dir/'outbound.bin'; source.write_bytes(data)
        self.admin_req('/queue',{'device':device,'paths':[str(source)]})
        return self.req('/v1/offers',token=token)['offers'][0]
    def upload(self,token,data):
        obj=dict(id=uid(),batch=uid(),name='inbound.bin',size=len(data),sha=hashlib.sha256(data).hexdigest())
        self.req('/v1/uploads','POST',obj,token=token)
        return obj
    def test_drain_both_directions_and_graceful_shutdown(self):
        phone=self.pair(); token=phone['token']; data=b'abcdefgh'; out=self.offer(token,phone['id'],data); obj=self.upload(token,data); p='/v1/uploads/'+obj['id']
        self.req(p+'?offset=0','PUT',raw=data[:4],token=token)
        client=uid(); lease={'client':client,'pid':os.getpid()}; self.admin_req('/client/lease',lease)
        self.admin_req('/maintenance/begin',{'requestID':uid()},401,'wrong')
        res=self.begin(); rid=res['reservation']; self.assertIsNone(res['expiresIn']); self.assertTrue(res['durable'])
        self.assertEqual(self.begin(res['requestID'])['reservation'],rid)
        self.admin_req('/maintenance/begin',{'requestID':uid()},409)
        self.req('/v1/uploads','POST',dict(obj,id=uid()),token=token,expected=503)
        self.admin_req('/queue-text',{'device':phone['id'],'text':'new'},503)
        self.req('/v1/text','POST',{'id':uid(),'text':'new'},token=token,expected=503)
        self.m('prepare',rid,expected=409); self.m('shutdown',rid,expected=409)
        self.assertEqual(self.req('/v1/uploads','POST',obj,token=token)['offset'],4)
        self.req(p+'?offset=4','PUT',raw=data[4:],token=token); self.req(p+'/finish','POST',{},token=token)
        self.assertEqual(self.req('/v1/offers/'+out['id']+'?offset=0&length=8',token=token),data)
        self.req('/v1/offers/'+out['id']+'/finish','POST',{'sha':out['sha']},token=token)
        self.assertTrue(self.admin_req('/maintenance/status')['drained'])
        self.assertFalse(self.m('prepare',rid)['allClientsReady']); self.m('shutdown',rid,expected=409)
        self.m('ack',rid,lease,expected=401,token='wrong')
        self.assertTrue(self.m('ack',rid,lease)['allClientsReady'])
        self.m('shutdown','wrong',expected=409)
        self.assertTrue(self.m('shutdown',rid)['shutdownAccepted']); self.assertEqual(self.proc.wait(timeout=8),0)
        self.assertFalse((self.state/'shared-engine.json').exists()); self.assertTrue((self.state/'maintenance-reservation-v1.json').exists())
        self.assertEqual((self.state/'maintenance-reservation-v1.json').stat().st_mode&0o777,0o600)
        self.stop(); self.start(); self.req('/v1/ping',token=token,expected=503)
        self.assertEqual(self.admin_req('/maintenance/status')['phase'],'stopping'); self.m('cancel',rid)
        self.assertTrue(self.req('/v1/ping',token=token)['ok']); self.assertEqual(pathlib.Path(self.admin_req('/status')['received'][0]['path']).read_bytes(),data)
    def test_crash_durable_and_roster_changes(self):
        phone=self.pair(); token=phone['token']; a={'client':uid(),'pid':os.getpid()}; b={'client':uid(),'pid':os.getpid()}
        self.admin_req('/client/lease',a); res=self.begin(); rid=res['reservation']; self.m('prepare',rid); self.m('ack',rid,a)
        self.admin_req('/client/lease',b); self.m('shutdown',rid,expected=409)
        self.m('prepare',rid); self.assertFalse(self.m('ack',rid,a)['allClientsReady']); self.assertTrue(self.m('ack',rid,b)['allClientsReady'])
        self.stop(crash=True); self.start(); self.assertEqual(self.begin(res['requestID'])['reservation'],rid)
        self.req('/v1/text','POST',{'id':uid(),'text':'blocked'},token=token,expected=503)
        self.m('shutdown',rid,expected=409); self.assertFalse(self.m('prepare',rid)['allClientsReady']); self.assertFalse(self.m('ack',rid,a)['allClientsReady']); self.assertTrue(self.m('ack',rid,b)['allClientsReady']); self.m('cancel',rid)
        self.assertFalse(self.admin_req('/maintenance/status')['reserved'])
    def test_held_startup_abort_and_commit(self):
        phone=self.pair(); token=phone['token']; pin=self.info['pin']; obj=self.upload(token,b'ok'); path='/v1/uploads/'+obj['id']; self.req(path+'?offset=0','PUT',raw=b'ok',token=token); self.req(path+'/finish','POST',{},token=token)
        before=self.admin_req('/status')['received']; rid=self.begin()['reservation']; self.m('prepare',rid); self.m('shutdown',rid); self.proc.wait(timeout=8); self.stop()
        self.held=True; self.start(); info=self.admin_req('/component/info'); body={'activationToken':self.secret,'payloadSHA256':info['payloadSHA256']}
        self.req('/v1/ping',token=token,expected=503); self.admin_req('/client/lease',{'client':uid(),'pid':os.getpid()},503)
        self.admin_req('/activation/commit',dict(body,payloadSHA256='bad'),409); self.admin_req('/activation/abort',body); self.proc.wait(timeout=8); self.stop()
        self.start(); body={'activationToken':self.secret,'payloadSHA256':self.admin_req('/component/info')['payloadSHA256']}; self.admin_req('/activation/commit',body)
        self.assertTrue(self.req('/v1/ping',token=token)['ok']); self.assertEqual(self.info['pin'],pin); self.assertEqual(self.admin_req('/status')['received'],before); self.assertFalse((self.state/'maintenance-reservation-v1.json').exists())
    def test_no_timeout_and_exclusive_lock(self):
        res=self.begin(); rid=res['reservation']; time.sleep(0.1)
        # fake clock advances by days; no TTL logic may clear a live reservation.
        mod=runpy.run_path(str(CANDIDATE)); other=self.dir/'fake'; other.mkdir(); core=mod['Core'](other); core.client_registry=mod['ClientRegistry'](None)
        gate=core.maintenance; gate.begin({'requestID':uid()}); gate.clock=lambda: 10**9; self.assertTrue(gate.snapshot()['reserved']); self.assertIsNone(gate.snapshot()['expiresIn'])
        rival=subprocess.run([sys.executable,str(CANDIDATE),'--state',str(self.state),'--ready',str(self.dir/'rival.json'),'--port','0'],env={**os.environ,'DROPSHELF_ADMIN_TOKEN':'other'},capture_output=True,timeout=5)
        self.assertNotEqual(rival.returncode,0); self.m('cancel',rid)
    def test_admitted_upload_finishes_during_begin(self):
        phone=self.pair(); token=phone['token']; data=b'0123456789'; obj=self.upload(token,data); p='/v1/uploads/'+obj['id']
        c=http.client.HTTPSConnection('127.0.0.1',self.info['peerPort'],context=self.context,timeout=8)
        try:
            c.putrequest('PUT',p+'?offset=0'); c.putheader('Authorization','Bearer '+token); c.putheader('Content-Length',str(len(data))); c.endheaders(); c.send(data[:2])
            for _ in range(50):
                if self.admin_req('/maintenance/status')['inFlight']: break
                time.sleep(.02)
            else: self.fail('request did not enter')
            rid=self.begin()['reservation']; self.m('prepare',rid,expected=409)
            c.send(data[2:]); resp=c.getresponse(); self.assertEqual(resp.status,200); resp.read()
        finally: c.close()
        self.req(p+'/finish','POST',{},token=token); self.m('prepare',rid); self.m('cancel',rid)
    def test_initial_migration_preserves_048_state(self):
        self.stop(); self.script=BASE; self.start(); phone=self.pair(); token=phone['token']; pin=self.info['pin']; obj=self.upload(token,b'old'); p='/v1/uploads/'+obj['id']; self.req(p+'?offset=0','PUT',raw=b'old',token=token); self.req(p+'/finish','POST',{},token=token); before=self.admin_req('/status')['received']; self.stop()
        self.script=CANDIDATE; self.held=True; self.start(); self.assertEqual(self.info['pin'],pin); self.assertEqual(self.admin_req('/status')['received'],before)
        self.admin_req('/activation/commit',{'activationToken':self.secret,'payloadSHA256':self.admin_req('/component/info')['payloadSHA256']}); self.assertTrue(self.req('/v1/ping',token=token)['ok']); self.assertEqual(self.admin_req('/status')['received'],before)
if __name__=='__main__': unittest.main()
