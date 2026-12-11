import importlib.util
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import json
import os

spec = importlib.util.spec_from_file_location('offline_baseline', Path(__file__).resolve().parents[1] / 'tools/offline_baseline.py')
b = importlib.util.module_from_spec(spec)
spec.loader.exec_module(b)

class BaselineTest(unittest.TestCase):
    def test_status_privacy(self):
        s = b.summarize_status({'devices':[{'online':True,'route':'Local Wi-Fi','name':'SECRET','id':'SECRET'}, {'online':True,'route':'SECRET','paused':True}], 'pending':[{'path':'SECRET','stalled':True}], 'offers':[{'done':True},{'done':False,'name':'SECRET'}], 'token':'SECRET'})
        self.assertNotIn('SECRET',json.dumps(s)); self.assertEqual(s['routes'],{'Local Wi-Fi':1,'other':1}); self.assertEqual(s['outgoing_pending'],1); self.assertEqual(s['incoming_stalled'],1)
        self.assertIsNone(b.summarize_status({})['outgoing_pending'])
    def test_log_delta_and_redaction(self):
        with tempfile.TemporaryDirectory() as d:
            path=Path(d)/'core.log'; path.write_text('2026-12-09T12:00:00Z upload.verified\n'); c=b.LogCounter(path)
            with path.open('ab') as f:f.write(b'2026-12-09T12:00:01Z upload.ver')
            c.poll(); self.assertFalse(c.counts)
            with path.open('ab') as f:f.write(b'ified\n2026-12-09T12:00:02Z request.rejected status=503\n2026-12-09T12:00:02Z private /SECRET\n')
            c.poll(); c.poll(); self.assertEqual(dict(c.counts),{'upload.verified':1,'request.rejected status=503':1}); self.assertTrue(c.complete)
            path.write_text(''); c.poll(); self.assertFalse(c.complete)
    def test_adb_parsers(self):
        self.assertEqual(b.android_pss(' TOTAL PSS: 12345 TOTAL RSS: 23456'),12345)
        self.assertEqual(b.android_pss(' TOTAL 5678 8 9'),5678)
        self.assertIsNone(b.android_pss('No process found'))
        self.assertEqual(b.android_cpu('  12.4% 12/'+b.PACKAGE+': 9% user'),12.4)
        self.assertIsNone(b.android_cpu('  12.4% 12/'+b.PACKAGE+':service: 9% user'))
    def test_target_selection(self):
        with patch.object(b.shutil,'which',return_value='/adb'), patch.object(b,'run',return_value='List of devices attached\na device\nb device\nc offline\n'):
            self.assertIsNone(b.adb_target(None)); self.assertEqual(b.adb_target('b'),['/adb','-s','b']); self.assertIsNone(b.adb_target('c'))
    def test_bad_descriptor(self):
        with tempfile.TemporaryDirectory() as d:
            p=Path(d)/'shared-engine.json'; p.write_text('{"token":"SECRET"}'); p.chmod(0o600)
            self.assertEqual(b.engine_snapshot(Path(d)),(None,None))
            p.write_text(json.dumps({'adminPort':0,'pid':123,'token':'a'*32,'engineVersion':'0.43.0'}))
            self.assertEqual(b.engine_snapshot(Path(d)),(None,None))
    def test_unavailable(self):
        with patch.object(b,'run',return_value=''):
            self.assertIsNone(b.process_usage(123)); self.assertIsNone(b.android_snapshot(['/adb','-s','a']))

if __name__=='__main__':unittest.main()
