import hashlib, importlib.util, os, pathlib, subprocess, tempfile, unittest, zipfile
ROOT=pathlib.Path(__file__).resolve().parents[1]
def load(name,path):
    spec=importlib.util.spec_from_file_location(name,ROOT/path); mod=importlib.util.module_from_spec(spec); spec.loader.exec_module(mod); return mod
class Sign049(unittest.TestCase):
    def test_test_key_signature_and_production_pin(self):
        signer=load('component049','integration/component_package.py'); verifier=load('verify049','integration/verify_package.py'); builder=load('builder049','tools/engine_asset.py')
        with tempfile.TemporaryDirectory() as tmp:
            d=pathlib.Path(tmp); k=d/'key'; pub=d/'pub'; z=d/'candidate.zip'; ssl=os.environ.get('CONNECT_OPENSSL','openssl')
            subprocess.run([ssl,'genpkey','-algorithm','ED25519','-out',str(k)],check=True); k.chmod(0o600)
            subprocess.run([ssl,'pkey','-in',str(k),'-pubout','-out',str(pub)],check=True)
            raw=subprocess.check_output([ssl,'pkey','-pubin','-in',str(pub),'-pubout','-outform','DER']); pin=hashlib.sha256(raw[12:]).hexdigest()
            signer.make(k,z,'0.49.0'); m,h=verifier.verify(z,pub,'0.49.0','0.48.0',pin)
            self.assertEqual(m['files']['server.py'],hashlib.sha256((ROOT/'core/candidates/server-0.49.0.py').read_bytes()).hexdigest()); self.assertEqual(len(h),64)
            with self.assertRaises(ValueError): builder.require_production_key(pub)
            with self.assertRaises(ValueError): verifier.verify(z,pub,'0.49.0','0.49.0',pin)
            with self.assertRaises(ValueError): verifier.verify(z,pub,'0.49.0','0.48.0',builder.PRODUCTION_RAW_SHA256)
            bad=d/'bad.zip'
            with zipfile.ZipFile(z) as inp,zipfile.ZipFile(bad,'w') as out:
                for n in inp.namelist(): out.writestr(n,inp.read(n)+(b'\n' if n=='server.py' else b''))
            with self.assertRaises(ValueError): verifier.verify(bad,pub,'0.49.0','0.48.0',pin)
if __name__=='__main__': unittest.main()
