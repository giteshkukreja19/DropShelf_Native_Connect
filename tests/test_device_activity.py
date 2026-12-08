"""Live authenticated state/cancellation regression tests; isolated data only."""
import hashlib, pathlib, unittest, test_core

class ActivityTest(unittest.TestCase):
    setUp=test_core.CoreTest.setUp; start=test_core.CoreTest.start; stop=test_core.CoreTest.stop
    tearDown=test_core.CoreTest.tearDown; req=test_core.CoreTest.req; pair=test_core.CoreTest.pair
    def test_pause_unpair_and_two_clients(self):
        a=self.pair(); b=self.pair(); t=a['token']; key=a['id']
        def state():return next(d for d in self.req('/status',admin=True)['devices'] if d['id']==key)
        self.req('/v1/ping?heartbeat=1&phonePaused=1',token=t,route='Local Wi-Fi')
        self.assertEqual(state()['connectionState'],'paused')
        self.req('/v1/ping?heartbeat=1&phonePaused=0',token=t)
        self.assertEqual(state()['connectionState'],'connected')
        self.req('/connection-policy','POST',{'paused':True,'windowOpen':True},admin=True)
        self.assertEqual(state()['connectionState'],'paused')
        self.req('/connection-policy','POST',{'paused':False,'windowOpen':True},admin=True)
        self.assertEqual(state()['connectionState'],'connected')
        self.stop();self.start();self.assertEqual(state()['connectionState'],'offline')
        self.req('/v1/ping?heartbeat=1&phonePaused=0',token=t)
        self.assertEqual(state()['connectionState'],'connected')
        old=self.req('/status',admin=True)['historyRevision']
        self.req('/v1/unpair','POST',{},token=t)
        for _ in range(2):
            s=self.req('/status?history='+old,admin=True);self.assertEqual([d['id'] for d in s['devices']],[b['id']])
        self.req('/v1/ping',token=t,expected=401)
        self.stop();self.start();self.assertEqual([d['id'] for d in self.req('/status',admin=True)['devices']],[b['id']])
    def test_cancel_batch_preserves_completed_and_rejects_retry(self):
        a=self.pair(); b=self.pair(); t=a['token']; batch=test_core.uid(); data=b'abc'
        def manifest():return {'id':test_core.uid(),'batch':batch,'name':'a.bin','size':3,'sha':hashlib.sha256(data).hexdigest()}
        first,second,third=manifest(),manifest(),manifest()
        for m in (first,second):self.req('/v1/uploads','POST',m,token=t)
        p='/v1/uploads/'+first['id'];self.req(p+'?offset=0','PUT',raw=data,token=t);self.req(p+'/finish','POST',{},token=t)
        p='/v1/uploads/'+second['id']; self.req(p+'?offset=0','PUT',raw=b'a',token=t)
        old=self.req('/status',admin=True)['historyRevision']; obj={'batch':batch,'direction':'incoming'}
        self.req('/v1/transfer-cancel','POST',obj,token=b['token'],expected=404)
        self.assertEqual(self.req('/v1/transfer-cancel','POST',obj,token=t),{'cancelled':1,'completed':1})
        self.assertEqual(self.req('/v1/transfer-cancel','POST',obj,token=t),{'cancelled':1,'completed':1})
        s=self.req('/status?history='+old,admin=True);self.assertEqual(s['pending'],[]); self.assertNotEqual(s['historyRevision'],old)
        self.assertEqual([x['id'] for x in s['cancelledTransfers']],[second['id']]);self.assertEqual([x['id'] for x in s['received']],[first['id']])
        self.assertEqual(pathlib.Path(s['received'][0]['path']).read_bytes(),data)
        self.req(p+'?offset=1','PUT',raw=b'bc',token=t,expected=410)
        self.req('/v1/uploads','POST',third,token=t,expected=410)
        self.stop();self.start();self.req(p+'/finish','POST',{},token=t,expected=410)
        self.assertEqual((self.state/'Partial'/(second['id']+'.part')).read_bytes(),b'a')
    def test_cancel_outgoing_rejects_finish(self):
        a=self.pair(); t=a['token']; f=self.dir/'original'; f.write_bytes(b'abc')
        batch=self.req('/queue','POST',{'device':a['id'],'paths':[str(f)]},admin=True)['batch']
        offer=self.req('/v1/offers',token=t)['offers'][0]
        path='/v1/offers/'+offer['id']; self.req('/transfer-cancel','POST',{'device':a['id'],'batch':batch,'direction':'outgoing'},admin=True)
        self.assertEqual(self.req('/v1/offers',token=t)['offers'],[])
        self.req(path+'?offset=0',token=t,expected=410); self.req(path+'/finish','POST',{'sha':offer['sha']},token=t,expected=410)
        self.assertEqual(f.read_bytes(),b'abc'); self.assertEqual(self.req('/status',admin=True)['cancelledTransfers'][0]['direction'],'outgoing')
