"""Real isolated HTTPS tests for Layer 1 transfer candidate."""
import hashlib, os, pathlib, runpy, tempfile, unittest
from unittest.mock import patch
import test_maintenance_049 as old
from test_core import uid
CANDIDATE=old.ROOT/'core/candidates/server-0.50.0.py'
class Transfer050(unittest.TestCase):
    script=CANDIDATE; held=False; parent=None
    setUp=old.Maintenance049.setUp; start=old.Maintenance049.start; stop=old.Maintenance049.stop
    tearDown=old.Maintenance049.tearDown; req=old.Maintenance049.req; pair=old.Maintenance049.pair
    admin_req=old.Maintenance049.admin_req; upload=old.Maintenance049.upload; offer=old.Maintenance049.offer
    def test_offline_queue_restart_and_isolation(self):
        a=self.pair(); b=self.pair(); self.stop(); self.start(); t=a['token']
        self.assertFalse(next(v for v in self.admin_req('/status')['devices'] if v['id']==a['id'])['online'])
        f=self.dir/'offline.bin'; f.write_bytes(b'queued offline'); queued=self.admin_req('/queue',{'device':a['id'],'paths':[str(f)]})
        self.stop(crash=True); self.start(); self.assertEqual(self.req('/v1/offers',token=b['token'])['offers'],[])
        o=self.req('/v1/offers',token=t)['offers'][0]; self.assertEqual(o['batch'],queued['batch']); path='/v1/offers/'+o['id']
        self.assertEqual(self.req(path+'?offset=0&length=3',token=t),b'que'); self.stop(); self.start(); self.assertEqual(self.req(path+'?offset=3',token=t),b'ued offline')
        self.req(path+'/finish','POST',{'sha':'0'*64},token=t,expected=422)
        for _ in range(2): self.req(path+'/finish','POST',{'sha':o['sha']},token=t)
        self.assertEqual(self.req('/v1/offers',token=t)['offers'],[])
    def test_replaced_file_and_symlink(self):
        p=self.pair(); t=p['token']; a=self.dir/'a.bin'; a.write_bytes(b'abc'); b=self.dir/'b.bin'; b.write_bytes(b'xyz'); link=self.dir/'link.bin'; link.symlink_to(a)
        self.admin_req('/queue',{'device':p['id'],'paths':[str(link)]},400); self.admin_req('/queue',{'device':p['id'],'paths':[str(a),str(b)]})
        offers={v['name']:v for v in self.req('/v1/offers',token=t)['offers']}; st=a.stat(); a.unlink(); a.write_bytes(b'123'); os.utime(a,ns=(st.st_atime_ns,st.st_mtime_ns))
        path='/v1/offers/'+offers[a.name]['id']; self.req(path,token=t,expected=409); a.unlink(); a.symlink_to(b); self.req(path,token=t,expected=409)
        self.assertEqual(self.req('/v1/offers/'+offers[b.name]['id'],token=t),b'xyz')
    def test_resume_corruption_and_receipt(self):
        p=self.pair(); t=p['token']; data=b'abcdefgh'; obj=self.upload(t,data); path='/v1/uploads/'+obj['id']
        self.req(path+'?offset=0','PUT',raw=b'abcd',token=t); self.stop(crash=True); self.start(); self.assertEqual(self.req('/v1/uploads','POST',obj,token=t)['offset'],4)
        self.req(path+'?offset=0','PUT',raw=b'abcd',token=t,expected=409); self.req(path+'?offset=4','PUT',raw=b'xxxx',token=t); self.req(path+'/finish','POST',{},token=t,expected=422)
        self.assertEqual(self.req(path,token=t)['offset'],0); self.assertEqual(self.admin_req('/status')['received'],[])
        self.req(path+'?offset=0','PUT',raw=data,token=t); self.req(path+'/finish','POST',{},token=t); self.stop(); self.start(); self.assertTrue(self.req(path+'/finish','POST',{},token=t)['done']); rows=self.admin_req('/status')['received']; self.assertEqual(len(rows),1); self.assertEqual(pathlib.Path(rows[0]['path']).read_bytes(),data)
    def test_legacy_compatibility(self):
        self.stop(); self.script=old.CANDIDATE; self.start(); p=self.pair(); t=p['token']; data=b'previous version'; offer=self.offer(t,p['id'],data); obj=self.upload(t,data); path='/v1/uploads/'+obj['id']
        self.req(path+'?offset=0','PUT',raw=data[:4],token=t); self.stop(); self.script=CANDIDATE; self.start(); self.assertEqual(self.req('/v1/offers/'+offer['id'],token=t),data); self.assertEqual(self.req(path,token=t)['offset'],4)
        self.req(path+'?offset=4','PUT',raw=data[4:],token=t); self.req(path+'/finish','POST',{},token=t); self.stop(); self.script=old.CANDIDATE; self.start(); self.assertTrue(self.req(path,token=t)['done'])
    def test_offline_text_survives_restart(self):
        p=self.pair(); self.stop(); self.start(); self.admin_req('/queue-text',{'device':p['id'],'text':'queued text'}); self.stop(); self.start()
        o=self.req('/v1/offers',token=p['token'])['offers'][0]; self.assertEqual(o['kind'],'text'); self.assertEqual(self.req('/v1/offers/'+o['id'],token=p['token']),b'queued text')
    def test_partial_text_retry(self):
        p=self.pair(); t=p['token']; text='hello recovery'; data=text.encode(); ident=uid(); path='/v1/uploads/'+ident
        obj={'id':ident,'batch':ident,'name':'DropShelf-Text.txt','size':len(data),'sha':hashlib.sha256(data).hexdigest()}; self.req('/v1/uploads','POST',obj,token=t); self.req(path+'?offset=0','PUT',raw=data[:3],token=t)
        self.assertTrue(self.req('/v1/text','POST',{'id':ident,'text':text},token=t)['done']); self.assertEqual(pathlib.Path(self.admin_req('/status')['received'][0]['path']).read_bytes(),data)
class Failure050(unittest.TestCase):
    def test_failed_sync_rolls_back(self):
        mod=runpy.run_path(str(CANDIDATE)); fault=mod['Fault']
        with tempfile.TemporaryDirectory() as d:
            c=mod['Core'](pathlib.Path(d)); owner=uid(); ident=uid(); data=b'abc'; c.start_upload(owner,dict(id=ident,batch=uid(),name='x',sha=hashlib.sha256(data).hexdigest(),size=3))
            with patch.object(os,'fsync',side_effect=OSError('disk error')):
                with self.assertRaises(fault) as e: c.append(owner,ident,0,data)
                self.assertEqual(e.exception.code,507)
            self.assertEqual(c.upload_status(owner,ident)['offset'],0); self.assertEqual(c.append(owner,ident,0,data)['offset'],3)
    def test_failed_receipt_save_recovers(self):
        mod=runpy.run_path(str(CANDIDATE)); fault=mod['Fault']
        with tempfile.TemporaryDirectory() as d:
            c=mod['Core'](pathlib.Path(d)); owner=uid(); ident=uid(); data=b'abc'; c.start_upload(owner,dict(id=ident,batch=uid(),name='x',sha=hashlib.sha256(data).hexdigest(),size=3)); c.append(owner,ident,0,data)
            save=c.save; count=[0]
            def fail_second():
                count[0]+=1
                if count[0]==2: raise OSError('disk error')
                save()
            with patch.object(c,'save',side_effect=fail_second):
                with self.assertRaises(fault): c.finish(owner,ident)
            self.assertFalse(c.state['uploads'][ident]['done']); self.assertTrue(c.finish(owner,ident)['done']); self.assertEqual(len(list(c.files.iterdir())),1)
class Maintenance050(old.Maintenance049):
    script=CANDIDATE
    # Reuse the shared maintenance cases with the new candidate; migration-specific
    # 0.48-to-0.49 cases remain owned by their original suite.
    test_no_timeout_and_exclusive_lock=None
    test_initial_migration_preserves_048_state=None
if __name__=='__main__': unittest.main()
