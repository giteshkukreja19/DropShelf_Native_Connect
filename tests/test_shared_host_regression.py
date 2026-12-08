"""Engine-only two-host rehearsal. No native apps, real data or activation."""
import hashlib
import os
import pathlib
import subprocess
import sys
import unittest
import test_core
import test_activation_readiness

class SharedHostRegression(unittest.TestCase):
    setUp = test_activation_readiness.RestartRehearsal.setUp
    start = test_activation_readiness.RestartRehearsal.start
    stop = test_activation_readiness.RestartRehearsal.stop
    tearDown = test_activation_readiness.RestartRehearsal.tearDown
    req = test_core.CoreTest.req
    pair = test_core.CoreTest.pair
    script = test_core.ROOT / 'core/compat/server-0.42.0.py'

    def test_migration_and_two_host_lease_failover(self):
        peer = self.pair(); token = peer['token']; pin = self.info['pin']
        content = b'one verified receipt before migration'; ident = test_core.uid(); batch = test_core.uid()
        path = '/v1/uploads/' + ident
        self.req('/v1/uploads','POST',dict(id=ident,batch=batch,name='fixture.txt',size=len(content),sha=hashlib.sha256(content).hexdigest()),token=token)
        self.req(path+'?offset=0','PUT',raw=content,token=token)
        self.req(path+'/finish','POST',{},token=token)
        before = self.req('/status',admin=True)['received']
        self.stop(); self.script = test_core.ROOT / 'core/server.py'; self.start()
        self.assertEqual(self.info['pin'],pin)
        self.assertEqual(self.req('/component/info',admin=True)['engineVersion'],'0.43.0')
        self.assertTrue(self.req('/v1/ping',token=token)['ok'])
        self.assertEqual(self.req('/status',admin=True)['received'],before)
        self.assertEqual(pathlib.Path(before[0]['path']).read_bytes(),content)
        # These are distinct OS processes acting as lease holders, not the native apps.
        for _ in range(2):
            clients = [subprocess.Popen([sys.executable,'-c','import time; time.sleep(60)']) for _ in range(2)]
            ids = [test_core.uid(),test_core.uid()]
            try:
                def lease(i): return self.req('/client/lease','POST',dict(client=ids[i],pid=clients[i].pid),admin=True)['primary']
                self.assertTrue(lease(0)); self.assertFalse(lease(1))
                # One engine, same revision and snapshots from both local clients.
                self.req('/v1/ping?heartbeat=1&phonePaused=1',token=token)
                for _ in clients:
                    status = self.req('/status',admin=True)
                    self.assertEqual(status['devices'][0]['connectionState'],'paused')
                    self.assertEqual(status['received'],before)
                clients[0].terminate(); clients[0].wait(timeout=5)
                self.assertTrue(lease(1))
                self.req('/v1/ping?heartbeat=1&phonePaused=0',token=token)
                self.assertEqual(self.req('/status',admin=True)['devices'][0]['connectionState'],'connected')
            finally:
                for p in clients:
                    if p.poll() is None: p.terminate(); p.wait(timeout=5)
        self.req('/v1/unpair','POST',{},token=token)
        self.assertEqual(self.req('/status',admin=True)['devices'],[])
        self.req('/v1/ping',token=token,expected=401)
        self.assertEqual(pathlib.Path(before[0]['path']).read_bytes(),content)

if __name__=='__main__': unittest.main()
