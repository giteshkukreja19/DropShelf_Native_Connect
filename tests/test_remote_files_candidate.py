"""Integration tests for 0.44.0 only; no live state or production keys."""
import hashlib, json, os, pathlib, secrets, ssl, subprocess, sys, time, unittest
import test_core
ROOT=pathlib.Path(__file__).resolve().parents[1]
uid=test_core.uid
class RemoteFilesTests(unittest.TestCase):
    setUp=test_core.CoreTest.setUp
    tearDown=test_core.CoreTest.tearDown
    stop=test_core.CoreTest.stop
    req=test_core.CoreTest.req
    pair=test_core.CoreTest.pair
    def start(self):
        self.ready.unlink(missing_ok=True)
        self.proc=subprocess.Popen([sys.executable,str(ROOT/'core/candidates/server-0.44.0.py'),'--state',str(self.state),'--ready',str(self.ready),'--port','0'],env={**os.environ,'DROPSHELF_ADMIN_TOKEN':self.admin},stdout=subprocess.DEVNULL,stderr=subprocess.PIPE)
        for _ in range(150):
            if self.ready.exists(): break
            if self.proc.poll() is not None: self.fail(self.proc.stderr.read().decode())
            time.sleep(.03)
        else: self.fail('candidate start timeout')
        self.info=json.loads(self.ready.read_text());self.context=ssl.create_default_context(cafile=str(self.state/'cert.pem'));self.context.check_hostname=False
    def phone(self,p,path,obj,expected=200,route='Local Wi-Fi'):
        return self.req('/v1/remote-files/'+path,'POST',obj,token=p['token'],route=route,expected=expected)
    def admin_call(self,path,obj,expected=200):return self.req('/remote-files/'+path,'POST',obj,admin=True,expected=expected)
    def grant(self,p):
        file=uid();g=self.phone(p,'publish',{'files':[{'id':file,'name':'selected.pdf'}]})['grant'];return file,g
    def test_consent_and_recipient_isolation(self):
        a=self.pair();b=self.pair();temp=self.pair(False)
        self.assertEqual(self.req('/component/info',admin=True)['remoteFilesAPI'],1)
        self.assertEqual(self.req('/ui/manifest',admin=True),json.loads((ROOT/'core/candidates/manifest-0.44.0.json').read_text()))
        self.phone(temp,'publish',{'files':[{'id':uid(),'name':'temp.txt'}]},403)
        self.admin_call('list',{'device':a['id']},404)
        file,g=self.grant(a)
        self.admin_call('list',{'device':b['id']},404)
        self.phone(b,'inbox',{'grant':g},404)
        self.assertEqual(self.admin_call('list',{'device':a['id']})['files'],[{'id':file,'name':'selected.pdf'}])
        self.req('/remote-files/list','POST',{'device':a['id']},token=a['token'],expected=404)
        self.admin_call('request',{'device':a['id'],'grant':g,'file':uid()},404)
        body={'device':a['id'],'grant':g,'file':file}
        req=self.admin_call('request',body)['request'];self.assertEqual(req,self.admin_call('request',body)['request'])
        self.assertEqual(self.phone(a,'inbox',{'grant':g})['request'],{'id':req,'file':file})
        self.assertEqual(self.req('/status',admin=True)['received'],[])
        self.phone(a,'resolve',{'grant':g,'request':req,'approve':False})
        self.phone(a,'resolve',{'grant':g,'request':req,'approve':True},404)
        self.assertIsNone(self.phone(a,'inbox',{'grant':g})['request'])
        req=self.admin_call('request',body)['request'];self.phone(a,'resolve',{'grant':g,'request':req,'approve':True})
        # Approved request uses existing authenticated transfer protocol, not a raw path read.
        data=b'approved file';u=uid();manifest={'id':u,'batch':uid(),'name':'selected.pdf','size':len(data),'sha':hashlib.sha256(data).hexdigest()}
        self.req('/v1/uploads','POST',manifest,token=a['token']);self.req('/v1/uploads/'+u+'?offset=0','PUT',token=a['token'],raw=data);self.req('/v1/uploads/'+u+'/finish','POST',{},token=a['token'])
        self.assertEqual(len(self.req('/status',admin=True)['received']),1)
    def test_revoke_pause_restart_and_input_bounds(self):
        p=self.pair();f,g=self.grant(p)
        for bad in [{'id':uid(),'name':'../private'},{'id':uid(),'name':'ok','path':'/private'},{'id':uid(),'name':'x'*181}]:self.phone(p,'publish',{'files':[bad]},400)
        self.phone(p,'publish',{'files':[{'id':uid(),'name':'test'}]},403,route='Private VPN')
        self.phone(p,'publish',{'files':[{'id':uid(),'name':'x'} for _ in range(51)]},400)
        self.phone(p,'revoke',{'grant':g});self.admin_call('list',{'device':p['id']},404)
        self.grant(p);self.req('/v1/ping?heartbeat=1&phonePaused=1',token=p['token']);self.admin_call('list',{'device':p['id']},409)
        self.req('/v1/ping?heartbeat=1&phonePaused=0',token=p['token']);self.admin_call('list',{'device':p['id']},404)
        self.grant(p);self.req('/connection-policy','POST',{'paused':True,'windowOpen':True},admin=True);self.req('/connection-policy','POST',{'paused':False,'windowOpen':True},admin=True);self.admin_call('list',{'device':p['id']},404)
        self.grant(p);self.stop();self.start();self.req('/v1/ping',token=p['token']);self.admin_call('list',{'device':p['id']},404)
        self.grant(p);self.req('/v1/unpair','POST',{},token=p['token']);self.admin_call('list',{'device':p['id']},403)
    def test_expiry_and_stale_grant_unit(self):
        import importlib.util
        spec=importlib.util.spec_from_file_location('candidate',ROOT/'core/candidates/server-0.44.0.py');mod=importlib.util.module_from_spec(spec);spec.loader.exec_module(mod)
        class Fake:
            state={'devices':{uid():{}}};mac_paused=False;phone_paused={};seen={}
        c=Fake();owner=next(iter(c.state['devices']));r=mod.RemoteFiles(c);c.seen[owner]=time.monotonic();f=uid();g=r.publish(owner,{'files':[{'id':f,'name':'test'}]})['grant'];r.sessions[owner]['expires']=time.monotonic()-1
        with self.assertRaises(mod.Fault) as cm:r.listing({'device':owner})
        self.assertEqual(cm.exception.code,404)
        new=r.publish(owner,{'files':[{'id':f,'name':'test'}]})['grant'];self.assertNotEqual(g,new)
        r.revoke(owner,{'grant':g});self.assertEqual(r.listing({'device':owner})['grant'],new)
