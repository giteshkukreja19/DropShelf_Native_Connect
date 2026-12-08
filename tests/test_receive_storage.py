"""Candidate-only tests; never touch real application data."""
import hashlib
import unittest
from pathlib import Path
import test_core

class ReceiveStorageTests(unittest.TestCase):
    setUp=test_core.CoreTest.setUp; start=test_core.CoreTest.start; stop=test_core.CoreTest.stop
    tearDown=test_core.CoreTest.tearDown; req=test_core.CoreTest.req; pair=test_core.CoreTest.pair
    def upload(self, phone, name='test.bin', data=b'example', finish=True):
        uid=test_core.uid(); token=phone['token']
        path='/v1/uploads/'+uid
        self.req('/v1/uploads','POST',{'id':uid,'batch':test_core.uid(),'name':name,'size':len(data),'sha':hashlib.sha256(data).hexdigest()},token=token)
        self.req(path+'?offset=0','PUT',token=token,raw=data)
        if finish: self.req(path+'/finish','POST',{},token=token)
        return uid
    def select(self, path, expected=200):
        return self.req('/receive-storage','POST',{'folder':str(path) if path is not None else None},admin=True,expected=expected)
    def test_auth_storage_collision_restart_reset(self):
        phone=self.pair(); folder=self.dir.resolve()/'custom'; folder.mkdir(); original=folder/'test.bin'; original.write_bytes(b'do not replace')
        self.req('/receive-storage',admin=True,token='wrong',expected=401)
        self.req('/receive-storage','POST',{'folder':str(folder)},token=phone['token'],expected=404)
        self.assertFalse(self.req('/receive-storage',admin=True)['custom'])
        self.select(self.state,400); self.select(self.dir/'missing',400)
        self.assertEqual(self.select(folder)['folder'],str(folder))
        ident=self.upload(phone); record=next(r for r in self.req('/status',admin=True)['received'] if r['id']==ident)
        saved=Path(record['path']); self.assertEqual(saved.parent,folder); self.assertNotEqual(saved,original); self.assertEqual(original.read_bytes(),b'do not replace'); self.assertEqual(saved.read_bytes(),b'example')
        self.req('/v1/uploads/'+ident+'/finish','POST',{},token=phone['token']); self.assertEqual(len(list(folder.iterdir())),2)
        self.stop(); self.start(); self.assertTrue(self.req('/receive-storage',admin=True)['custom']); self.assertTrue(self.req('/v1/ping',token=phone['token'])['ok'])
        self.assertFalse(self.select(None)['custom']); self.assertTrue(saved.exists()); nextid=self.upload(phone,'default.bin'); self.assertTrue((self.state/'Received/Files/default.bin').exists())
        self.assertEqual(len(self.req('/status',admin=True)['received']),2)
    def test_pending_and_replaced_folder(self):
        phone=self.pair(); folder=self.dir.resolve()/'custom'; folder.mkdir(); self.select(folder)
        ident=self.upload(phone,finish=False); self.select(None,409)
        folder.rename(self.dir/'original'); folder.mkdir()
        self.assertFalse(self.req('/receive-storage',admin=True)['available'])
        self.req('/v1/uploads/'+ident+'/finish','POST',{},token=phone['token'],expected=409)
        self.assertFalse(list(folder.iterdir())); folder.rmdir(); (self.dir/'original').rename(folder)
        self.req('/v1/uploads/'+ident+'/finish','POST',{},token=phone['token']); self.assertEqual((folder/'test.bin').read_bytes(),b'example')
        self.req('/v1/text','POST',{'id':test_core.uid(),'text':'hello'},token=phone['token']); self.assertEqual(len(list(folder.iterdir())),1)
        self.select(None)
if __name__=='__main__': unittest.main()
