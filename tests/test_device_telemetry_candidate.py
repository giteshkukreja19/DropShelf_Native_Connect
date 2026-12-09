"""Candidate-only integration: authenticated volatile device status, no live state."""
import importlib.util, pathlib, time, unittest
import test_remote_files_candidate as remote
ROOT=pathlib.Path(__file__).resolve().parents[1]
class DeviceTelemetryTests(unittest.TestCase):
    setUp=remote.RemoteFilesTests.setUp
    tearDown=remote.RemoteFilesTests.tearDown
    stop=remote.RemoteFilesTests.stop
    start=remote.RemoteFilesTests.start
    req=remote.RemoteFilesTests.req
    pair=remote.RemoteFilesTests.pair
    def publish(self,p,data,expected=200,route='Local Wi-Fi'):
        return self.req('/v1/device-telemetry','POST',data,token=p['token'],route=route,expected=expected)
    def device(self,p):
        return next(d for d in self.req('/status',admin=True)['devices'] if d['id']==p['id'])
    def test_auth_pause_revoke_restart(self):
        a=self.pair();b=self.pair();temp=self.pair(False)
        self.assertEqual(self.req('/component/info',admin=True)['deviceTelemetryAPI'],1)
        self.assertEqual(self.req('/v1/ping',token=a['token'])['deviceTelemetryAPI'],1)
        data={'battery':{'percent':72,'charging':True},'notifications':[{'app':'com.example.mail','count':2}]}
        self.req('/v1/device-telemetry','POST',data,route='Local Wi-Fi',expected=401)
        self.publish(temp,data,403);self.publish(a,data,403,route='Private VPN')
        self.publish(a,data);self.assertEqual(self.device(a)['telemetry'],data);self.assertIsNone(self.device(b)['telemetry'])
        self.req('/status',token=b['token'],expected=404)
        self.publish(a,{'battery':{'percent':71,'charging':False}});self.assertNotIn('notifications',self.device(a)['telemetry'])
        self.publish(a,{});self.assertIsNone(self.device(a)['telemetry'])
        self.publish(a,data);self.req('/v1/ping?heartbeat=1&phonePaused=1',token=a['token']);self.assertIsNone(self.device(a)['telemetry']);self.publish(a,data,409)
        self.req('/v1/ping?heartbeat=1&phonePaused=0',token=a['token']);self.assertIsNone(self.device(a)['telemetry'])
        self.publish(a,data);self.req('/connection-policy','POST',{'paused':True,'windowOpen':True},admin=True);self.assertIsNone(self.device(a)['telemetry']);self.req('/connection-policy','POST',{'paused':False,'windowOpen':True},admin=True)
        self.publish(a,data);self.stop();self.start();self.req('/v1/ping',token=a['token']);self.assertIsNone(self.device(a)['telemetry'])
        self.publish(a,data);self.req('/v1/unpair','POST',{},token=a['token']);self.publish(a,data,401)
    def test_payload_validation(self):
        a=self.pair()
        for bad in [{'battery':{'percent':True,'charging':False}}, {'battery':{'percent':101,'charging':False}}, {'notifications':[{'app':'com.example.mail','count':1,'body':'secret'}]}, {'notifications':[{'app':'com.example.mail','count':0}]}, {'notifications':[{'app':'com.example.mail','count':2}]*2}, {'notifications':[{'app':'com.example.a'+str(i),'count':1} for i in range(13)]}, {'notifications':[{'app':'../bad','count':1}]}, {'title':'secret'}]:self.publish(a,bad,400)
        self.req('/v1/device-telemetry','POST',raw=b'x'*8193,token=a['token'],route='Local Wi-Fi',expected=413)
        self.assertIsNone(self.device(a)['telemetry'])
    def test_expiry(self):
        spec=importlib.util.spec_from_file_location('candidate',ROOT/'core/candidates/server-0.44.0.py');mod=importlib.util.module_from_spec(spec);spec.loader.exec_module(mod)
        class Fake:
            state={'devices':{'a':{}}};mac_paused=False;phone_paused={}
        t=mod.DeviceTelemetry(Fake());t.publish('a',{'battery':{'percent':42,'charging':False}});t.samples['a']=(time.monotonic()-1,t.samples['a'][1]);self.assertIsNone(t.view('a'));t.prune();self.assertFalse(t.samples)
if __name__=='__main__':unittest.main()
