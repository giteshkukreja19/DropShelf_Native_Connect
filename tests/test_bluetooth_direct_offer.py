"""Tests the candidate over loopback TLS. Does not exercise physical radios."""
import json, pathlib, os, subprocess, sys, time, ssl, unittest, socket, http.client, hashlib
import test_core
ROOT=pathlib.Path(__file__).resolve().parents[1]
class DirectOfferTests(unittest.TestCase):
    setUp=test_core.CoreTest.setUp;tearDown=test_core.CoreTest.tearDown;stop=test_core.CoreTest.stop;req=test_core.CoreTest.req;pair=test_core.CoreTest.pair
    def start(self):
        self.ready.unlink(missing_ok=True)
        self.proc=subprocess.Popen([sys.executable,str(ROOT/'core/candidates/server-0.47.0.py'),'--state',str(self.state),'--ready',str(self.ready),'--port','0'],env={**os.environ,'DROPSHELF_ADMIN_TOKEN':self.admin},stdout=subprocess.DEVNULL,stderr=subprocess.PIPE)
        for _ in range(150):
            if self.ready.exists():break
            if self.proc.poll() is not None:self.fail(self.proc.stderr.read().decode())
            time.sleep(.03)
        else:self.fail('candidate start timeout')
        self.info=json.loads(self.ready.read_text());self.context=ssl.create_default_context(cafile=str(self.state/'cert.pem'));self.context.check_hostname=False
    def test_handoff(self):
        p=self.pair();q=self.pair(False);t=p['token'];r='Bluetooth';body={'ssid':'DropShelfTest','password':'test-only-123','mode':'hotspot'}
        self.assertEqual(self.req('/v1/ping',token=t,route=r)['bluetoothDirectOfferAPI'],1)
        for token,route,status in [(None,r,401),(q['token'],r,400),(t,'Private VPN',403)]:self.req('/v1/direct-offer','POST',body,token=token,route=route,expected=status)
        self.req('/v1/direct-offer','POST',dict(body,password='short'),token=t,route=r,expected=400)
        self.req('/v1/direct-offer','POST',body,token=t,route=r)
        offer=self.req('/status',admin=True)['directJoin'];self.assertEqual(offer['device'],p['id']);self.assertNotIn('password',offer);self.assertNotIn(body['password'],(self.state/'state.json').read_text())
        self.req('/direct-join','POST',{'id':offer['id']},admin=True,token='wrong',expected=401)
        self.assertEqual(self.req('/direct-join','POST',{'id':offer['id']},admin=True)['password'],body['password'])
        self.req('/direct-join','POST',{'id':offer['id']},admin=True,expected=404)
        self.req('/v1/direct-offer','POST',body,token=t,route='Local Wi-Fi')
        self.req('/v1/unpair','POST',{},token=t,route=r)
        self.assertIsNone(self.req('/status',admin=True)['directJoin'])
    def test_busy_and_nonloopback(self):
        p=self.pair();t=p['token'];r='Bluetooth';body={'ssid':'DropShelfTest','password':'test-only-123','mode':'hotspot'}
        self.req('/v1/uploads','POST',{'id':test_core.uid(),'batch':test_core.uid(),'name':'test.bin','size':3,'sha':hashlib.sha256(b'abc').hexdigest()},token=t,route=r)
        self.req('/v1/direct-offer','POST',body,token=t,route=r,expected=409)
        sock=socket.socket(socket.AF_INET,socket.SOCK_DGRAM)
        try:sock.connect(('192.0.2.1',80));ip=sock.getsockname()[0]
        except OSError:self.skipTest('no nonloopback network')
        finally:sock.close()
        if ip.startswith('127.'):self.skipTest('no nonloopback network')
        conn=http.client.HTTPSConnection(ip,self.info['peerPort'],context=self.context,timeout=5)
        try:
            conn.request('POST','/v1/direct-offer',json.dumps(body),headers={'Authorization':'Bearer '+t,'X-DS-Route':r,'Content-Type':'application/json'});resp=conn.getresponse();self.assertEqual(resp.status,400,resp.read())
        finally:conn.close()
if __name__=='__main__':unittest.main()
