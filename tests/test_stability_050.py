"""Candidate-only regression tests. Uses disposable state and real HTTPS."""
import hashlib, os, pathlib, runpy, tempfile, unittest
from unittest.mock import patch
import test_maintenance_049 as old
from test_core import uid
CANDIDATE=old.ROOT/'core/candidates/server-0.50.0.py'
class Stability050(unittest.TestCase):
    script=CANDIDATE; held=False; parent=None
    setUp=old.Maintenance049.setUp; start=old.Maintenance049.start; stop=old.Maintenance049.stop
    tearDown=old.Maintenance049.tearDown; req=old.Maintenance049.req; pair=old.Maintenance049.pair
    admin_req=old.Maintenance049.admin_req; upload=old.Maintenance049.upload; offer=old.Maintenance049.offer
    begin=old.Maintenance049.begin; m=old.Maintenance049.m
    def test_resume_accepted_work_during_drain(self):
        p=self.pair(); token=p['token']; data=b'queued'; offer=self.offer(token,p['id'],data)
        control=dict(device=p['id'],batch=offer['batch'],direction='outgoing',action='pause')
        self.admin_req('/transfer-control',control); rid=self.begin()['reservation']
        self.admin_req('/transfer-control',control,503); self.admin_req('/transfer-control',dict(control,action='resume'))
        self.admin_req('/queue-text',dict(device=p['id'],text='new'),503)
        self.assertEqual(self.req('/v1/offers/'+offer['id'],token=token),data)
        self.req('/v1/offers/'+offer['id']+'/finish','POST',{'sha':offer['sha']},token=token)
        self.assertTrue(self.admin_req('/maintenance/status')['drained']); self.m('prepare',rid); self.m('cancel',rid)
    def test_repeated_graceful_shutdown_after_transfer(self):
        p=self.pair(); token=p['token']
        for _ in range(6):
            self.assertTrue(self.req('/v1/text','POST',{'id':uid(),'text':'shutdown regression'},token=token)['done'])
            self.stop(); self.assertEqual(self.proc.returncode,0); self.assertFalse((self.state/'shared-engine.json').exists()); self.start()
        self.assertTrue(self.req('/v1/ping',token=token)['ok'])
    def test_cancelled_upload_does_not_block_storage(self):
        p=self.pair(); token=p['token']; obj=self.upload(token,b'abc'); folder=self.dir/'new-receive';folder.mkdir()
        self.admin_req('/receive-storage',{'folder':str(folder)},409)
        self.admin_req('/transfer-cancel',dict(device=p['id'],batch=obj['batch'],direction='incoming'))
        self.assertEqual(self.admin_req('/receive-storage',{'folder':str(folder)})['folder'],str(folder.resolve(strict=True)))
        self.req('/v1/uploads/'+obj['id']+'?offset=0','PUT',raw=b'abc',token=token,expected=410)
        self.stop();self.start();self.assertEqual(self.admin_req('/receive-storage')['folder'],str(folder.resolve(strict=True)))
class Disk050(unittest.TestCase):
    def test_destination_save_failure_is_retryable(self):
        mod=runpy.run_path(str(CANDIDATE)); fault=mod['Fault']
        with tempfile.TemporaryDirectory() as d:
            c=mod['Core'](pathlib.Path(d)); owner=uid(); ident=uid(); data=b'abc'
            c.start_upload(owner,dict(id=ident,batch=uid(),name='x',sha=hashlib.sha256(data).hexdigest(),size=3)); c.append(owner,ident,0,data)
            with patch.object(c,'save',side_effect=OSError('disk unavailable')):
                with self.assertRaises(fault): c.finish(owner,ident)
            self.assertNotIn('destination',c.state['uploads'][ident]); self.assertEqual(list(c.files.iterdir()),[])
            self.assertTrue(c.finish(owner,ident)['done']); self.assertEqual(len(list(c.files.iterdir())),1)
    def test_privacy_revocation_before_finish_commit(self):
        mod=runpy.run_path(str(CANDIDATE)); fault=mod['Fault']
        with tempfile.TemporaryDirectory() as d:
            c=mod['Core'](pathlib.Path(d)); owner=uid(); ident=uid(); data=b'abc'
            c.state['devices'][owner]={'privacy':{'receiveFiles':True}}
            c.start_upload(owner,dict(id=ident,batch=uid(),name='x',sha=hashlib.sha256(data).hexdigest(),size=3)); c.append(owner,ident,0,data)
            calls=[0]
            def authenticate(_):
                calls[0]+=1
                if calls[0]==2: c.state['devices'][owner]['privacy']['receiveFiles']=False
                return owner
            with patch.object(c,'auth',side_effect=authenticate):
                with self.assertRaises(fault) as e: c.finalize_upload('test',ident)
            self.assertEqual(e.exception.code,403); self.assertFalse(c.state['uploads'][ident]['done']); self.assertEqual(list(c.files.iterdir()),[])
    def test_empty_upload(self):
        mod=runpy.run_path(str(CANDIDATE));
        with tempfile.TemporaryDirectory() as d:
            c=mod['Core'](pathlib.Path(d)); owner=uid(); ident=uid(); c.start_upload(owner,dict(id=ident,batch=uid(),name='zero',sha=hashlib.sha256(b'').hexdigest(),size=0)); self.assertTrue(c.finish(owner,ident)['done']); self.assertEqual((c.files/'zero').read_bytes(),b'')
if __name__=='__main__': unittest.main()
