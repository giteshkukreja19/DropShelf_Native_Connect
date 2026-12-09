"""Local candidate regression, using isolated state and real authenticated TLS."""
import importlib.util, pathlib, unittest, http.client
import test_remote_files_candidate as remote
ROOT=pathlib.Path(__file__).resolve().parents[1]
spec=importlib.util.spec_from_file_location('candidate_hardening',ROOT/'core/candidates/server-0.44.0.py');m=importlib.util.module_from_spec(spec);spec.loader.exec_module(m)
class HardeningPolicy(unittest.TestCase):
    def test_strict_json(self):
        self.assertEqual(m.strict_json_object(b'{"a":[1,true,null,"hello"]}'),{'a':[1,True,None,'hello']})
        for body in (b'{"a":1,"a":2}',b'{"a":{"b":1,"b":2}}',b'{"a":NaN}',b'{"a":Infinity}',b'{"a":1e999}',b'[]',b'{"a":'+b'['*1100+b'0'+b']'*1100+b'}',b'{"a":'+b'['*20+b'0'+b']'*20+b'}',b'{"a":['+b'0,'*10001+b'0]}'):
            with self.subTest(body=body[:40]), self.assertRaises(m.Fault) as cm:m.strict_json_object(body)
            self.assertEqual(cm.exception.code,400)
    def test_bounded_logging(self):
        now=[0.];b=m.RejectionLogBudget(lambda:now[0]);self.assertTrue(b.allow(401));self.assertFalse(b.allow(401));self.assertTrue(b.allow(400));self.assertFalse(b.allow(429));now[0]=5.;self.assertTrue(b.allow(401));self.assertFalse(b.allow(401));self.assertFalse(b.allow(12345))
class LiveHardening(unittest.TestCase):
    setUp=remote.RemoteFilesTests.setUp;tearDown=remote.RemoteFilesTests.tearDown;start=remote.RemoteFilesTests.start;stop=remote.RemoteFilesTests.stop;req=remote.RemoteFilesTests.req;pair=remote.RemoteFilesTests.pair
    def test_malformed_messages_do_not_break_session(self):
        p=self.pair();t=p['token']
        for body in (b'{"battery":{"percent":1,"percent":2,"charging":true}}',b'{"battery":NaN}',b'{"a":'+b'['*1100+b'0'+b']'*1100+b'}'):
            self.req('/v1/device-telemetry','POST',raw=body,token=t,route='Local Wi-Fi',expected=400)
        self.req('/v1/remote-files/publish','POST',raw=b' '*32769,token=t,route='Local Wi-Fi',expected=413)
        self.req('/v1/ping?'+'&'.join('q'+str(i)+'=1' for i in range(33)),token=t,expected=400)
        self.req('/v1/ping?'+'a'*4096,token=t,expected=400)
        c=http.client.HTTPSConnection('127.0.0.1',self.info['peerPort'],context=self.context,timeout=5)
        try:
            c.putrequest('GET','/v1/ping');c.putheader('Authorization','Bearer '+t);c.putheader('Authorization','Bearer '+t);c.endheaders();resp=c.getresponse();self.assertEqual(resp.status,400);resp.read()
        finally:c.close()
        self.assertTrue(self.req('/v1/ping',token=t)['ok'])
        for text in ('abcdefghijkl','ABCD EFGH IJKL','ABCD—EFGH—IJKL','prefix dropshelf://pair?host=x'):
            self.req('/clipboard-send','POST',{'device':p['id'],'text':text},admin=True,expected=400)
        self.req('/clipboard-send','POST',{'device':p['id'],'text':'Meeting tomorrow at 10:30.'},admin=True)
if __name__=='__main__':unittest.main()
