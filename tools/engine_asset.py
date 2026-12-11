#!/usr/bin/env python3
"""Create and verify the signed Connect engine asset locally; never uploads."""
import argparse, importlib.util, json, pathlib, re, sys, tempfile, os, hashlib, subprocess
ROOT=pathlib.Path(__file__).resolve().parents[1]
PRODUCTION_RAW_SHA256 = "79d30f75c975d8d7e367cc1d03edf105db3476ebe977eb446efe633998a57cf6"
def require_production_key(public_key):
    der=subprocess.check_output([os.environ.get("CONNECT_OPENSSL","openssl"),"pkey","-pubin","-in",str(public_key),"-pubout","-outform","DER"])
    if len(der)!=44 or der[:12]!=bytes.fromhex("302a300506032b6570032100") or hashlib.sha256(der[12:]).hexdigest()!=PRODUCTION_RAW_SHA256:
        raise ValueError("Public key does not match the production pin")

def build_engine_asset(root, private_key, public_key, engine_version="0.43.0"):
    root=pathlib.Path(root).resolve()
    private_key=pathlib.Path(private_key).expanduser().resolve(strict=True)
    public_key=pathlib.Path(public_key).expanduser().resolve(strict=True)
    if private_key.is_relative_to(root):raise ValueError('Keep the private signing key outside the source checkout')
    if private_key.stat().st_mode & 0o077:raise ValueError('Private key must be owner-only (chmod 600)')
    require_production_key(public_key)
    spec=importlib.util.spec_from_file_location('component_package',root/'integration/component_package.py')
    signer=importlib.util.module_from_spec(spec);spec.loader.exec_module(signer)
    script, manifest = signer.payload_paths(engine_version)
    if engine_version == '0.44.0':
        for path, expected in ((script, '8ea92476d9d32c514cd5af18c5bf3b6dc295d78823e50be90fc35d489cbbcfd7'),
                               (manifest, '0839966fc4f2696dd631803a2c4d2f5c5cdb9c63e08fd4c44749290a29e7a3e4')):
            if hashlib.sha256(path.read_bytes()).hexdigest() != expected:
                raise ValueError('Reviewed 0.44.0 payload changed: ' + path.name)
    if engine_version == '0.46.0':
        for path, expected in ((script, '1051c9f98d064014d002325bc87386dfc9d16d3808e0573e7263fc2205ae5aa5'),
                               (manifest, 'f3f8708424a5a39ab068d5862d39ccc2f9cd8ce157b247185717469f09c39d1c')):
            if hashlib.sha256(path.read_bytes()).hexdigest() != expected:
                raise ValueError('Reviewed 0.46.0 payload changed: ' + path.name)
    if engine_version == '0.47.0':
        for path, expected in ((script, '145fb0b78359b1631611881dc0307480e89149b80d8286db281b7e89d46d410e'),
                               (manifest, '3bdcb0cc788248371e7c46636d79403ad7f6a8202cb861157332fba7ec0e13eb')):
            if hashlib.sha256(path.read_bytes()).hexdigest() != expected:
                raise ValueError('Reviewed 0.47.0 payload changed: ' + path.name)
    if engine_version == '0.48.0':
        for path, expected in ((script, '5f9b1106a896af74420a721cc4b46a429a58f61ad787ed769b149abea33a9557'),
                               (manifest, '3f21f2b6715be11cabd80f4435a82c020781762c5969188c4b618bd61a19d845')):
            if hashlib.sha256(path.read_bytes()).hexdigest() != expected:
                raise ValueError('Reviewed 0.48.0 payload changed: ' + path.name)
    if engine_version == '0.49.0':
        for path, expected in ((script, 'd2c0bebb554ebe271704038f4314ede035f35db4532077982f4c50ecc8ff97a9'),
                               (manifest, '3e9f5c4a26d48aa26578fbf8a54c6df587bfd1592c9b966a1d51757d63c3a8e6')):
            if hashlib.sha256(path.read_bytes()).hexdigest() != expected:
                raise ValueError('Reviewed 0.49.0 payload changed: ' + path.name)
    version=json.loads(manifest.read_text())['engineVersion']
    if version != engine_version: raise ValueError('Manifest version mismatch')
    if not re.fullmatch(r'(0|[1-9][0-9]{0,5})\.(0|[1-9][0-9]{0,5})\.(0|[1-9][0-9]{0,5})',version) or version=='0.0.0':raise ValueError('Invalid engine version')
    output=root/f'Connect-Engine-{version}.zip'
    with tempfile.TemporaryDirectory(dir=root,prefix='.engine-stage-') as temp:
        pkg=pathlib.Path(temp)/output.name
        signer.make(private_key,pkg,engine_version)
        verify_spec=importlib.util.spec_from_file_location("strict_verify",root/"integration/verify_package.py")
        verifier=importlib.util.module_from_spec(verify_spec);verify_spec.loader.exec_module(verifier)
        meta,_=verifier.verify(pkg,public_key,version,"0.0.0",PRODUCTION_RAW_SHA256)
        if meta['version']!=version:raise ValueError('Engine version mismatch')
        if output.exists():
            if output.read_bytes()!=pkg.read_bytes():
                # ZIP timestamps can differ; compare the signed metadata and every member instead.
                import zipfile
                with zipfile.ZipFile(output) as old, zipfile.ZipFile(pkg) as new:
                    if sorted(old.namelist())!=sorted(new.namelist()) or any(old.read(n)!=new.read(n) for n in new.namelist()):
                        raise ValueError("Existing engine asset has different content; bump engine version")
            verifier.verify(output,public_key,version,"0.0.0",PRODUCTION_RAW_SHA256)
        else: pkg.replace(output)
    return output
if __name__=='__main__':
    p=argparse.ArgumentParser(description=__doc__);p.add_argument('--private-key',type=pathlib.Path,required=True);p.add_argument('--public-key',type=pathlib.Path,required=True);p.add_argument('--engine-version',choices=['0.43.0','0.44.0','0.46.0','0.47.0','0.48.0','0.49.0'],default='0.43.0');a=p.parse_args()
    try: print(build_engine_asset(ROOT,a.private_key,a.public_key,a.engine_version))
    except Exception as e:sys.exit(str(e))
