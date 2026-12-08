"""Isolated candidate tests: acknowledged phone delivery and manifest contract."""
import unittest
import test_core

class ClipboardDeliveryTest(unittest.TestCase):
    setUp=test_core.CoreTest.setUp; start=test_core.CoreTest.start; stop=test_core.CoreTest.stop
    tearDown=test_core.CoreTest.tearDown; req=test_core.CoreTest.req; pair=test_core.CoreTest.pair
    def test_ack_retry_isolation_and_legacy(self):
        a,b,temp=self.pair(),self.pair(),self.pair(False)
        def read(who, obj=None, route='Local Wi-Fi', expected=200):
            return self.req('/v1/clipboard-read','POST',obj if obj is not None else {},token=who['token'],route=route,expected=expected)
        def send(text): return self.req('/clipboard-send','POST',{'device':a['id'],'text':text},admin=True)
        self.assertEqual(self.req('/v1/ping',token=a['token'])['clipboardAPI'],2)
        send('first clipboard value'); first=read(a);self.assertEqual(read(a),first);self.assertEqual(read(b),{})
        read(temp,expected=403);read(a,route='Private VPN',expected=403);read(a,{'ack':'invalid'},expected=400);read(a,{'path':'invalid'},expected=400)
        send('second clipboard value');second=read(a);self.assertNotEqual(second['id'],first['id']);read(a,{'ack':first['id']});self.assertEqual(read(a),second)
        read(a,{'ack':second['id']});self.assertEqual(read(a),{});read(a,{'ack':second['id']})
        send('legacy clipboard value');self.assertEqual(self.req('/v1/clipboard',token=a['token'],route='Local Wi-Fi')['text'],'legacy clipboard value');self.assertEqual(read(a),{})
        send('paused clipboard value'); self.req('/connection-policy','POST',{'paused':True,'windowOpen':True},admin=True);self.assertEqual(read(a),{})
        self.req('/connection-policy','POST',{'paused':False,'windowOpen':True},admin=True);self.assertEqual(read(a),{})
        send('revoked clipboard value');self.req('/revoke','POST',{'device':a['id']},admin=True);read(a,expected=401)
    def test_manifest(self):
        manifest=self.req('/ui/manifest',admin=True)
        pages=manifest['pages'];self.assertEqual([p['title'] for p in pages],['Devices','Sharing','History','Logs'])
        self.assertEqual(sorted(s for p in pages for s in p['sectionIDs']),sorted(s['id'] for s in manifest['sections']))
        controls=next(s['controls'] for s in manifest['sections'] if s['id']=='clipboard')
        self.assertEqual({c['binding'] for c in controls if c['kind']=='toggle'},{'autoCopy','autoSend'})
        self.assertEqual(self.req('/component/info',admin=True)['clipboardAPI'],2)
if __name__=='__main__':unittest.main()
