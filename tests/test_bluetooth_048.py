"""Real TLS peer API tests; uses isolated temporary state, not hardware or live credentials."""
import hashlib, http.client, json, os, pathlib, ssl, subprocess, sys, time, unittest, socket
import test_core
uid=test_core.uid
ROOT=pathlib.Path(__file__).resolve().parents[1]
class BluetoothRC5Tests(unittest.TestCase):
    setUp=test_core.CoreTest.setUp;tearDown=test_core.CoreTest.tearDown;stop=test_core.CoreTest.stop;req=test_core.CoreTest.req;pair=test_core.CoreTest.pair
    def start(self):
        self.ready.unlink(missing_ok=True)
        self.proc=subprocess.Popen([sys.executable,str(ROOT/'core/candidates/server-0.48.0.py'),'--state',str(self.state),'--ready',str(self.ready),'--port','0'],env={**os.environ,'DROPSHELF_ADMIN_TOKEN':self.admin},stdout=subprocess.DEVNULL,stderr=subprocess.PIPE)
        for _ in range(150):
            if self.ready.exists():break
            if self.proc.poll() is not None:self.fail(self.proc.stderr.read().decode())
            time.sleep(.03)
        else:self.fail('candidate start timeout')
        self.info=json.loads(self.ready.read_text());self.context=ssl.create_default_context(cafile=str(self.state/'cert.pem'));self.context.check_hostname=False
    def test_trusted_clipboard_and_revocation(self):
        p=self.pair();q=self.pair(False);t=p['token'];r='Bluetooth'
        self.assertEqual(self.req('/v1/ping?heartbeat=1',token=t,route=r)['bluetoothClipboardAPI'],1)
        self.assertEqual(self.req('/status',admin=True)['devices'][0]['route'],r)
        self.req('/v1/clipboard','POST',{'text':'hello from phone'},token=t,route=r)
        result=self.req('/clipboard-read','POST',{'device':p['id']},admin=True);self.assertEqual(result['text'],'hello from phone')
        self.req('/clipboard-read','POST',{'device':p['id'],'ack':result['id']},admin=True)
        self.req('/clipboard-send','POST',{'device':p['id'],'text':'Hello from the Mac!'},admin=True)
        result=self.req('/v1/clipboard-read','POST',{},token=t,route=r);self.assertEqual(result['text'],'Hello from the Mac!')
        self.req('/v1/clipboard-read','POST',{'ack':result['id']},token=t,route=r)
        self.assertEqual(self.req('/v1/clipboard-read','POST',{},token=t,route=r),{})
        self.req('/v1/clipboard','POST',{'text':'123456'},token=t,route=r,expected=400)
        self.req('/v1/clipboard','GET',token=q['token'],route=r,expected=400)
        self.req('/v1/clipboard','GET',route=r,expected=401)
        self.req('/v1/clipboard','GET',token=t,route='Private VPN',expected=403)
        self.req('/v1/clipboard','POST',{'text':'LAN still works'},token=t,route='Local Wi-Fi')
        self.req('/v1/unpair','POST',{},token=t,route=r)
        self.req('/v1/ping',token=t,route=r,expected=401)
    def test_file_resume_digest_and_cancel(self):
        p=self.pair();t=p['token'];r='Bluetooth';data=bytes(range(256))*512
        ident=uid();batch=uid();path='/v1/uploads/'+ident
        manifest={'id':ident,'batch':batch,'name':'offline.bin','size':len(data),'sha':hashlib.sha256(data).hexdigest()}
        self.req('/v1/uploads','POST',manifest,token=t,route=r)
        self.req(path+'?offset=0','PUT',raw=data[:65536],token=t,route=r)
        self.assertEqual(self.req(path,token=t,route=r)['offset'],65536)
        self.req(path+'?offset=65536','PUT',raw=data[65536:],token=t,route=r)
        self.assertTrue(self.req(path+'/finish','POST',{},token=t,route=r)['done'])
        received=self.req('/status',admin=True)['received'];self.assertEqual(pathlib.Path(received[0]['path']).read_bytes(),data)
        f=self.dir/'from-mac.bin';f.write_bytes(data)
        self.req('/queue','POST',{'device':p['id'],'paths':[str(f)]},admin=True)
        o=self.req('/v1/offers',token=t,route=r)['offers'][0];base='/v1/offers/'+o['id']
        self.assertEqual(self.req(base+'?offset=0&length=65536',token=t,route=r)+self.req(base+'?offset=65536&length=65536',token=t,route=r),data)
        self.req(base+'/finish','POST',{'sha':o['sha']},token=t,route=r)
        manifest.update(id=uid(),batch=uid(),name='cancel.bin');self.req('/v1/uploads','POST',manifest,token=t,route=r)
        self.req('/v1/transfer-cancel','POST',{'batch':manifest['batch'],'direction':'incoming'},token=t,route=r)
        self.req('/v1/uploads/'+manifest['id']+'?offset=0','PUT',raw=data[:65536],token=t,route=r,expected=410)
    def test_nonloopback_bluetooth_rejected(self):
        p=self.pair();s=socket.socket(socket.AF_INET,socket.SOCK_DGRAM)
        try:s.connect(('192.0.2.1',80));ip=s.getsockname()[0]
        except OSError:self.skipTest('no non-loopback interface')
        finally:s.close()
        if ip.startswith('127.'):self.skipTest('no non-loopback interface')
        c=http.client.HTTPSConnection(ip,self.info['peerPort'],context=self.context,timeout=5)
        try:
            c.request('GET','/v1/clipboard',headers={'Authorization':'Bearer '+p['token'],'X-DS-Route':'Bluetooth'});res=c.getresponse();self.assertEqual(res.status,400,res.read())
        finally:c.close()
if __name__=='__main__':unittest.main()
