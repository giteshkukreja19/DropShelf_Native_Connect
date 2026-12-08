"""Local engine candidate security regressions, not a production security audit."""
import importlib.util, pathlib, socket, ssl, unittest
import test_core
spec=importlib.util.spec_from_file_location('candidate_security',pathlib.Path(__file__).resolve().parents[1]/'core/server.py')
m=importlib.util.module_from_spec(spec); spec.loader.exec_module(m)

class BudgetTest(unittest.TestCase):
    def test_expiry_and_bound(self):
        now=[10.]; b=m.PairAttemptBudget(lambda:now[0],limit=2,window=60,capacity=3)
        for _ in range(2): b.check('a'); b.failed('a')
        with self.assertRaises(m.Fault) as cm:b.check('a')
        self.assertEqual(cm.exception.code,429); b.check('b')
        now[0]=70.; b.check('a')
        for i in range(1000):b.failed(i)
        self.assertEqual(len(b.entries),3)

class LiveTest(unittest.TestCase):
    setUp=test_core.CoreTest.setUp; start=test_core.CoreTest.start; stop=test_core.CoreTest.stop
    tearDown=test_core.CoreTest.tearDown; req=test_core.CoreTest.req; pair=test_core.CoreTest.pair
    def test_pair_limit_does_not_block_existing_peer(self):
        phone=self.pair();token=phone['token']
        for _ in range(11):self.req('/v1/pair','POST',{'invite':'invalid'},expected=403)
        self.req('/v1/pair','POST',{'invite':'invalid'},expected=429)
        self.assertTrue(self.req('/v1/ping',token=token)['ok'])
        self.req('/v1/ping',token='invalid',expected=401)
        self.req('/status',admin=True)
    def test_encryption_and_stalled_handshake(self):
        phone=self.pair()
        self.assertIn(self.req('/v1/ping',token=phone['token'])['tls'],('TLSv1.2','TLSv1.3'))
        # A client restricted to pre-1.2 cannot negotiate the peer transport.
        context=ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT);context.check_hostname=False;context.verify_mode=ssl.CERT_NONE
        context.maximum_version=ssl.TLSVersion.TLSv1_1;context.minimum_version=ssl.TLSVersion.TLSv1
        with socket.create_connection(('127.0.0.1',self.info['peerPort']),timeout=3) as raw:
            with self.assertRaises(ssl.SSLError):context.wrap_socket(raw,server_hostname='localhost')
        # Stalled TLS connection must be closed by the server within its handshake deadline.
        with socket.create_connection(('127.0.0.1',self.info['peerPort']),timeout=8) as raw:
            self.assertEqual(raw.recv(1),b'')
        self.assertTrue(self.req('/v1/ping',token=phone['token'])['ok'])
