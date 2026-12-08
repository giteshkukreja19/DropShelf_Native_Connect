import importlib.util, pathlib, subprocess, tempfile, unittest, zipfile
ROOT=pathlib.Path(__file__).resolve().parents[1]
spec=importlib.util.spec_from_file_location('component_package',ROOT/'integration/component_package.py'); p=importlib.util.module_from_spec(spec); spec.loader.exec_module(p)
class PackageTest(unittest.TestCase):
    def test_signed_stage_and_rejections(self):
        with tempfile.TemporaryDirectory() as temp:
            d=pathlib.Path(temp); key=d/'key.pem'; pub=d/'public.pem'; pkg=d/'component.zip'
            subprocess.run(['openssl','genpkey','-algorithm','ED25519','-out',str(key)],check=True)
            subprocess.run(['openssl','pkey','-in',str(key),'-pubout','-out',str(pub)],check=True)
            p.make(key,pkg); m=p.verify(pub,pkg,'0.40.0',d/'stage'); self.assertEqual(m['version'],'0.42.0'); self.assertEqual((d/'stage/server.py').read_bytes(),(ROOT/'core/server.py').read_bytes())
            with self.assertRaises(ValueError): p.verify(pub,pkg,'0.42.0')
            bad=d/'bad.zip'
            with zipfile.ZipFile(pkg) as a, zipfile.ZipFile(bad,'w') as b:
                for name in a.namelist(): b.writestr(name,a.read(name)+(b'\n' if name=='server.py' else b''))
            with self.assertRaises(ValueError): p.verify(pub,bad,'0.39.0')
            extra=d/'extra.zip'
            with zipfile.ZipFile(pkg) as a, zipfile.ZipFile(extra,'w') as b:
                for name in a.namelist(): b.writestr(name,a.read(name))
                b.writestr('../escape',b'x')
            with self.assertRaises(ValueError): p.verify(pub,extra,'0.39.0')
            wrong=d/'wrong.pem'; wrongpub=d/'wrongpub.pem'
            subprocess.run(['openssl','genpkey','-algorithm','ED25519','-out',str(wrong)],check=True)
            subprocess.run(['openssl','pkey','-in',str(wrong),'-pubout','-out',str(wrongpub)],check=True)
            with self.assertRaises(subprocess.CalledProcessError): p.verify(wrongpub,pkg,'0.39.0')
if __name__=='__main__': unittest.main()
