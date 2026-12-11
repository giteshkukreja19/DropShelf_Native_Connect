"""Isolated HTTPS regression tests for Layer 1 controls. No live state."""
import hashlib, unittest, time
from test_core import uid
from test_layer1_transfer_050 import Transfer050 as Base
class Controls(unittest.TestCase):
    script=Base.script; held=False; parent=None
    setUp=Base.setUp; tearDown=Base.tearDown; start=Base.start; stop=Base.stop; req=Base.req; pair=Base.pair; admin_req=Base.admin_req; upload=Base.upload; offer=Base.offer
    def control(self,p,batch,direction,action,expected=200):return self.admin_req('/transfer-control',dict(device=p['id'],batch=batch,direction=direction,action=action),expected)
    def device(self,p):return next(d for d in self.admin_req('/status')['devices'] if d['id']==p['id'])
    def policy(self,p,**fields):
        policy={**self.device(p)['permissions'],**fields};return self.admin_req('/device-privacy',dict(device=p['id'],permissions=policy))
    def test_pause_outgoing_restart_cancel(self):
        a=self.pair();b=self.pair();t=a['token'];o=self.offer(t,a['id'],b'abcdefgh');path='/v1/offers/'+o['id']
        self.assertEqual(self.req(path+'?offset=0&length=4',token=t),b'abcd')
        self.control(b,o['batch'],'outgoing','pause',404);self.control(a,o['batch'],'outgoing','pause');self.assertEqual(self.req('/v1/offers',token=t)['offers'],[])
        self.req(path+'?offset=4',token=t,expected=423);self.stop(crash=True);self.start();self.req(path,token=t,expected=423)
        self.control(a,o['batch'],'outgoing','resume');self.assertEqual(self.req(path+'?offset=4',token=t),b'efgh')
        self.control(a,o['batch'],'outgoing','pause');self.admin_req('/transfer-cancel',dict(device=a['id'],batch=o['batch'],direction='outgoing'));self.control(a,o['batch'],'outgoing','resume',404);self.req(path,token=t,expected=410)
    def test_pause_incoming_resume(self):
        a=self.pair();t=a['token'];data=b'abcdefgh';o=self.upload(t,data);path='/v1/uploads/'+o['id'];self.req(path+'?offset=0','PUT',raw=data[:4],token=t)
        self.control(a,o['batch'],'incoming','pause');self.req(path+'?offset=4','PUT',raw=data[4:],token=t,expected=423);self.req('/v1/uploads','POST',dict(o,id=uid()),token=t,expected=423)
        self.stop();self.start();self.assertEqual(self.req(path,token=t)['offset'],4);self.control(a,o['batch'],'incoming','resume');self.req(path+'?offset=4','PUT',raw=data[4:],token=t);self.req(path+'/finish','POST',{},token=t);self.assertEqual(len(self.admin_req('/status')['received']),1)
    def test_privacy_persistence_isolation_and_existing_offers(self):
        a=self.pair();b=self.pair();t=a['token'];out=self.offer(t,a['id'],b'file');up=self.upload(t,b'abcd');path='/v1/uploads/'+up['id'];self.req(path+'?offset=0','PUT',raw=b'ab',token=t)
        self.policy(a,receiveFiles=False,sendFiles=False,clipboard=False,deviceStatus=False,remoteFiles=False)
        self.req(path+'?offset=2','PUT',raw=b'cd',token=t,expected=403);self.req('/v1/offers/'+out['id'],token=t,expected=403);self.assertEqual(self.req('/v1/offers',token=t)['offers'],[])
        self.admin_req('/queue-text',dict(device=a['id'],text='not allowed'),403);self.req('/v1/clipboard','POST',{'text':'sample clipboard'},token=t,route='Local Wi-Fi',expected=403);self.req('/v1/device-telemetry','POST',{'battery':{'percent':30,'charging':False}},token=t,route='Local Wi-Fi',expected=403)
        self.req('/v1/remote-files/publish','POST',{'files':[{'id':uid(),'name':'x'}]},token=t,route='Local Wi-Fi',expected=403)
        self.assertTrue(all(self.device(b)['permissions'].values()));self.stop();self.start();self.assertFalse(any(self.device(a)['permissions'].values()));self.req(path,token=t,expected=403)
        self.policy(a,receiveFiles=True,sendFiles=True);self.assertEqual(self.req(path,token=t)['offset'],2);self.assertEqual(self.req('/v1/offers/'+out['id'],token=t),b'file')
    def test_storage_opt_in_validation_and_clear(self):
        a=self.pair();t=a['token'];self.assertEqual(self.req('/v1/ping',token=t)['deviceStorageAPI'],1);self.assertIsNotNone(self.device(a)['lastSeen']);data={'storage':{'availableBytes':4,'totalBytes':10}}
        self.req('/v1/device-telemetry','POST',data,token=t,route='Local Wi-Fi');self.assertEqual(self.device(a)['telemetry'],data)
        for bad in [{'availableBytes':11,'totalBytes':10},{'availableBytes':True,'totalBytes':10},{'availableBytes':-1,'totalBytes':10}]:self.req('/v1/device-telemetry','POST',{'storage':bad},token=t,route='Local Wi-Fi',expected=400)
        self.req('/v1/device-telemetry','POST',{},token=t,route='Local Wi-Fi');self.assertIsNone(self.device(a)['telemetry']);self.req('/v1/device-telemetry','POST',data,token=t,route='Local Wi-Fi');self.policy(a,deviceStatus=False);self.assertIsNone(self.device(a)['telemetry'])
    def test_admin_controls_not_peer_accessible(self):
        a=self.pair();t=a['token'];self.req('/device-privacy','POST',dict(device=a['id'],permissions={}),token=t,expected=404);self.admin_req('/device-privacy',dict(device=a['id'],permissions={'receiveFiles':False}),400);self.admin_req('/device-privacy',dict(device=a['id'],permissions={}),401,'wrong')
del Base
if __name__=='__main__':unittest.main()
