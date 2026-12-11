import unittest
from unittest.mock import patch, Mock
from pathlib import Path
import sys
sys.path.insert(0,str(Path(__file__).resolve().parents[1]/'tools'))
import quick_transfer_benchmark as b

class BenchmarkTest(unittest.TestCase):
    def setUp(self):
        self.state=dict(online=1,mac_paused=False,phone_paused=0,incoming_pending=0,outgoing_pending=0,version='0.43.0')
    def test_reject_pending(self):
        with patch.object(b,'engine_snapshot',return_value=({**self.state,'outgoing_pending':1},1)):
            with self.assertRaises(RuntimeError): b.measure('mac-to-android',1024,10)
    def test_valid_event(self):
        log=Mock(complete=True,counts={'download.acknowledged':1})
        with patch.object(b,'engine_snapshot',return_value=(self.state,1)),patch.object(b,'LogCounter',return_value=log),patch.object(b.time,'monotonic',side_effect=[0,0.1,2]):
            result=b.measure('mac-to-android',2_000_000,10)
            self.assertEqual(result['effective_MB_per_second_including_user_delay'],1.0)
    def test_rotated_log(self):
        log=Mock(complete=True,counts={})
        log.poll.side_effect=lambda: setattr(log,'complete',False)
        with patch.object(b,'engine_snapshot',return_value=(self.state,1)),patch.object(b,'LogCounter',return_value=log):
            with self.assertRaises(RuntimeError): b.measure('android-to-mac',1024,10)
    def test_timeout(self):
        log=Mock(complete=True,counts={})
        with patch.object(b,'engine_snapshot',return_value=(self.state,1)),patch.object(b,'LogCounter',return_value=log),patch.object(b.time,'monotonic',side_effect=[0,11]):
            self.assertTrue(b.measure('android-to-mac',1024,10)['timed_out'])
if __name__=='__main__': unittest.main()
