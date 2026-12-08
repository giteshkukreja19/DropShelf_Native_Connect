"""Isolated candidate tests; never touches the real Connect state."""
import hashlib, importlib.util, pathlib, threading, unittest
import test_core
from test_core import uid
ROOT=pathlib.Path(__file__).resolve().parents[1]
spec=importlib.util.spec_from_file_location('candidate', ROOT/'core/server.py')
m=importlib.util.module_from_spec(spec); spec.loader.exec_module(m)

class GateTest(unittest.TestCase):
    def test_admission_and_expiration(self):
        class Fake:
            lock=threading.RLock(); upload_inflight={}; invites={}; pairings={}; sessions={}; clipboard={}
            def switch_busy(self):return False
            def clipboard_prune(self):pass
            def current_join(self):return None
            def current_return(self):return None
        now=[100.0]; gate=m.MaintenanceGate(Fake(),lambda:now[0])
        entered=threading.Event(); release=threading.Event()
        def work():
            gate.enter(); entered.set(); release.wait(3); gate.leave()
        t=threading.Thread(target=work);t.start()
        try:
            self.assertTrue(entered.wait(2))
            with self.assertRaises(m.Fault) as err:gate.begin()
            self.assertEqual(err.exception.code,409)
        finally:release.set();t.join(3)
        lease=gate.begin();self.assertFalse(lease['activationAllowed'])
        with self.assertRaises(m.Fault) as err:gate.enter()
        self.assertEqual(err.exception.code,503)
        with self.assertRaises(m.Fault):gate.cancel({'reservation':'wrong'})
        now[0]+=21;gate.enter();gate.leave()
        self.assertFalse(gate.snapshot()['reserved'])
        with self.assertRaises(m.Fault):gate.cancel({'reservation':lease['reservation']})

class LiveMaintenanceTest(unittest.TestCase):
    # Reuse only fixture methods, not the entire existing regression test suite.
    setUp=test_core.CoreTest.setUp;start=test_core.CoreTest.start;stop=test_core.CoreTest.stop;tearDown=test_core.CoreTest.tearDown;req=test_core.CoreTest.req;pair=test_core.CoreTest.pair
    def begin(self,expected=200):return self.req('/maintenance/begin','POST',{},admin=True,expected=expected)
    def test_gate_and_recovery(self):
        phone=self.pair(); token=phone['token']
        self.assertEqual(self.req('/component/info',admin=True)['maintenanceAPI'],2)
        self.req('/maintenance/begin','POST',{},admin=True,token='wrong',expected=401)
        self.req('/maintenance/begin','POST',{},token=token,expected=404)
        self.req('/maintenance/begin','POST',{'extra':1},admin=True,expected=400)
        self.req('/clipboard-send','POST',{'device':phone['id'],'text':'pending sample'},admin=True)
        self.begin(409)
        self.req('/v1/clipboard',token=token,route='Local Wi-Fi')
        lease=self.begin();self.assertFalse(lease['activationAllowed'])
        self.assertTrue(self.req('/maintenance/status',admin=True)['reserved'])
        self.req('/status',admin=True)
        self.req('/client/lease','POST',{'client':uid(),'pid':__import__('os').getpid()},admin=True)
        self.begin(409)
        self.req('/v1/ping',token=token,expected=503)
        self.req('/queue-text','POST',{'device':phone['id'],'text':'test'},admin=True,expected=503)
        self.req('/maintenance/cancel','POST',{'reservation':'wrong'},admin=True,expected=409)
        self.req('/maintenance/cancel','POST',{'reservation':lease['reservation']},admin=True)
        self.assertTrue(self.req('/v1/ping',token=token)['ok'])
        self.stop();self.start();self.assertTrue(self.req('/v1/ping',token=token)['ok'])
    def test_pending_transfer_blocks_both_directions(self):
        phone=self.pair(); token=phone['token']; data=b'abc'; ident=uid()
        self.req('/v1/uploads','POST',{'id':ident,'batch':uid(),'name':'sample','size':len(data),'sha':hashlib.sha256(data).hexdigest()},token=token)
        self.begin(409)
        self.req('/v1/uploads/'+ident+'?offset=0','PUT',token=token,raw=data)
        self.begin(409)
        self.req('/v1/uploads/'+ident+'/finish','POST',{},token=token)
        source=self.dir/'out';source.write_bytes(data)
        self.req('/queue','POST',{'device':phone['id'],'paths':[str(source)]},admin=True)
        self.begin(409)
        offer=self.req('/v1/offers',token=token)['offers'][0]
        self.assertEqual(self.req('/v1/offers/'+offer['id'],token=token),data)
        self.req('/v1/offers/'+offer['id']+'/finish','POST',{'sha':offer['sha']},token=token)
        lease=self.begin();self.req('/maintenance/cancel','POST',{'reservation':lease['reservation']},admin=True)
    def test_temporary_pairing_blocks_reservation(self):
        self.pair(permanent=False); self.begin(409)
    def test_pending_invite_blocks_reservation(self):
        self.req('/invite','POST',{'host':'127.0.0.1','permanent':True},admin=True);self.begin(409)

if __name__=='__main__':unittest.main()
