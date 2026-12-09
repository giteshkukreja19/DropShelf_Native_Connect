"""Reopen the same upload manifest after a connection/process restart."""
import hashlib, pathlib, unittest, test_core
class ResumeTest(unittest.TestCase):
    setUp=test_core.CoreTest.setUp; start=test_core.CoreTest.start; stop=test_core.CoreTest.stop
    tearDown=test_core.CoreTest.tearDown; req=test_core.CoreTest.req; pair=test_core.CoreTest.pair
    def test_durable_offset_and_replayed_finish(self):
        p=self.pair(); t=p['token']; other=self.pair()['token']; batch=test_core.uid(); data=b'abcdefghijk'
        m={'id':test_core.uid(),'batch':batch,'name':'resume.bin','size':len(data),'sha':hashlib.sha256(data).hexdigest()}; path='/v1/uploads/'+m['id']
        self.req('/v1/uploads','POST',m,token=t); self.req(path+'?offset=0','PUT',raw=data[:4],token=t)
        self.stop();self.start()
        self.assertEqual(self.req('/v1/uploads','POST',m,token=t),{'offset':4,'done':False})
        self.req(path,token=other,expected=404)
        self.req(path+'?offset=0','PUT',raw=data[:4],token=t,expected=409)
        self.req(path+'?offset=4','PUT',raw=data[4:],token=t)
        self.assertTrue(self.req(path+'/finish','POST',{},token=t)['done'])
        self.assertEqual(self.req('/v1/uploads','POST',m,token=t),{'offset':len(data),'done':True})
        self.assertTrue(self.req(path+'/finish','POST',{},token=t)['done'])
        received=self.req('/status',admin=True)['received'];self.assertEqual(len(received),1);self.assertEqual(pathlib.Path(received[0]['path']).read_bytes(),data)
