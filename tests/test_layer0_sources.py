import importlib.util, json, pathlib, runpy, sys, tempfile, unittest, shutil, subprocess
ROOT=pathlib.Path(__file__).resolve().parents[1]
sys.path.insert(0,str(ROOT/'tools'))
import shared_sources as shared
class Layer0Sources(unittest.TestCase):
    def test_engine_sources(self):
        c=shared.contract(); self.assertEqual(c['reviewedEngine'],'0.49.0')
        for version in c['engineSources']:
            server, manifest=shared.engine_paths(version)
            ns=runpy.run_path(str(server)); self.assertEqual(ns['ENGINE_VERSION'],version)
            self.assertEqual(ns['UI_MANIFEST'],json.loads(manifest.read_bytes()))
        self.assertEqual(c['bundledCompatibilityEngine'],'0.42.0')
        self.assertFalse(c['productionActivation'])
    def test_signer_uses_same_source(self):
        spec=importlib.util.spec_from_file_location('signer',ROOT/'integration/component_package.py'); signer=importlib.util.module_from_spec(spec);spec.loader.exec_module(signer)
        for version in shared.contract()['engineSources']:
            if version=='0.42.0':
                with self.assertRaises(ValueError):signer.payload_paths(version)
            else:self.assertEqual(signer.payload_paths(version),shared.engine_paths(version))
    def test_frozen_payload_drift_rejected(self):
        with tempfile.TemporaryDirectory() as d:
            r=pathlib.Path(d);(r/'shared').mkdir();shutil.copy2(ROOT/'shared/contract.json',r/'shared/contract.json')
            for source in shared.engine_paths('0.49.0'):
                dest=r/source.relative_to(ROOT);dest.parent.mkdir(parents=True,exist_ok=True);shutil.copy2(source,dest)
            server,_=shared.engine_paths('0.49.0',r);server.write_bytes(server.read_bytes()+b'\n')
            with self.assertRaises(ValueError):shared.engine_paths('0.49.0',r)
    def test_single_native_source(self):
        paths=shared.native_sources();self.assertGreaterEqual(len(paths),20)
        for rel in ('mac/BluetoothTLSBridge.swift','mac/ReceivedFiles.swift','integration/EngineTrustPolicy.swift','mac/ShareInbox.swift','mac/BluetoothOfflineController.swift','integration/ConnectManifest.swift','mac/RefreshCadence.swift'):
            self.assertFalse((ROOT/rel).exists(),rel)
        builder=(ROOT/'tools/build_wifi_preview.py').read_text();self.assertIn('*map(str,native_sources(root))',builder)
        for p in paths:self.assertTrue(p.is_file())
    def test_deterministic_main_export(self):
        from export_main_source_kit import export
        with tempfile.TemporaryDirectory() as d:
            a=pathlib.Path(d)/'a';b=pathlib.Path(d)/'b'
            self.assertEqual(export(ROOT,a),export(ROOT,b))
            self.assertEqual((a/'SharedConnect/source-lock.json').read_bytes(),(b/'SharedConnect/source-lock.json').read_bytes())
            c=shared.contract();locked=json.loads((a/'SharedConnect/source-lock.json').read_text())
            for name in c['nativeKit']['mainGeneratedSources']:
                source=next(p for p in shared.native_sources() if p.name==name)
                self.assertEqual((a/'Sources/DropShelfConnect'/name).read_bytes(),source.read_bytes())
            self.assertFalse(locked['productionActivation'])
            self.assertFalse((a/'Sources/DropShelfConnect/ConnectUI.swift').exists())
    def test_shared_swift_policies(self):
        if not shutil.which('swiftc'):self.skipTest('Swift unavailable')
        with tempfile.TemporaryDirectory() as d:
            for name in ('ReceivedFiles','EngineTrustPolicy'):
                source=next(p for p in shared.native_sources() if p.stem==name);binary=pathlib.Path(d)/name
                subprocess.run(['swiftc',str(source),str(ROOT/'tests'/f'{name}Test.swift'),'-o',str(binary)],check=True)
                subprocess.run([str(binary)],check=True)
if __name__=='__main__':unittest.main()
