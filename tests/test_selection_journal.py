import concurrent.futures
import importlib.util
import pathlib
import unittest

path = pathlib.Path(__file__).resolve().parents[1] / 'integration/selection_journal.py'
spec = importlib.util.spec_from_file_location('selection_journal', path)
m = importlib.util.module_from_spec(spec); spec.loader.exec_module(m)
BASE = {'version': '0.42.0', 'digest': 'a'*64}
NEXT = {'version': '0.43.0', 'digest': 'b'*64}

class JournalTests(unittest.TestCase):
    def setUp(self):
        self.j = m.SelectionSimulation(BASE); self.addCleanup(self.j.close)
    def test_staging_keeps_active(self):
        s = self.j.stage(NEXT)
        self.assertEqual(s['active'], BASE); self.assertEqual(s['floor'], NEXT['version'])
    def test_busy_or_unready(self):
        self.j.stage(NEXT)
        for idle, ready in [(False, True), (True, False)]:
            with self.assertRaises(ValueError): self.j.simulate_probe(all_clients_ready=ready, engine_idle=idle)
        self.assertEqual(self.j.read()['phase'], 'staged')
    def test_commit_health(self):
        self.j.stage(NEXT); self.j.simulate_probe(all_clients_ready=True, engine_idle=True)
        with self.assertRaises(ValueError): self.j.simulate_commit(BASE)
        self.assertEqual(self.j.simulate_commit(NEXT)['active'], NEXT)
    def test_recovery_preserves_floor(self):
        self.j.stage(NEXT); self.j.simulate_probe(all_clients_ready=True, engine_idle=True)
        self.assertEqual(self.j.recover()['active'], BASE)
        with self.assertRaises(ValueError): self.j.stage(NEXT)
        self.assertEqual(self.j.stage({'version':'0.44.0','digest':'c'*64})['phase'], 'staged')
    def test_concurrent_staging(self):
        def attempt(_):
            try: self.j.stage(NEXT); return True
            except ValueError: return False
        with concurrent.futures.ThreadPoolExecutor(max_workers=4) as pool:
            self.assertEqual(sum(pool.map(attempt, range(8))), 1)
    def test_corrupt_journal_fails_closed(self):
        self.j.path.write_text('{}')
        with self.assertRaises(ValueError): self.j.recover()
        self.assertEqual(self.j.path.read_text(), '{}')
    def test_reject_bad_identity(self):
        with self.assertRaises(ValueError): self.j.stage({'version':'0.43.0','digest':'bad'})

if __name__ == '__main__': unittest.main()
