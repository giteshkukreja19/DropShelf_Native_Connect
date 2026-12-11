#!/usr/bin/env python3
"""Build a local release candidate; publish only explicitly after testing and local commit."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import plistlib
import re
import shutil
import subprocess
import sys
import tempfile
import zipfile

from engine_asset import PRODUCTION_RAW_SHA256
ROOT = Path(__file__).resolve().parents[1]
REPO = 'giteshkukreja19/DropShelf_Native_Connect'
VERSION, BUILD, ENGINE = '1.2.2', '83', '0.44.0'
PACKAGE = 'com.boski.dropshelf.connect.native.beta'
# Freeze the reviewed 0.44.0 candidate metadata. Production signing is local.
METADATA_SHA = '8e34314e8ff7479ef60a9a4d666e274fffd5b5ea6753664818115ac2270b05a2'
FROZEN = {'core/server.py':'5e1317e8c6b69f2edcbc4c3bea788d9976e12e20a03cee34adeff526b5ef7279',
          'core/compat/server-0.42.0.py':'8e01ea462f99372ddb55c1446cb8a371adacdc56397e98d015aff2edb76af3c5',
          'integration/manifest-v1.json':'b0ccf01b45a1540c3a1cb68b8d4279250456a126bbc31ffb3a249f7839a8d002'}
ENGINE_PAYLOAD = {'server.py': 'core/candidates/server-0.44.0.py', 'manifest-v1.json': 'core/candidates/manifest-0.44.0.json'}
FROZEN.update({
    'core/candidates/server-0.44.0.py': '8ea92476d9d32c514cd5af18c5bf3b6dc295d78823e50be90fc35d489cbbcfd7',
    'core/candidates/manifest-0.44.0.json': '0839966fc4f2696dd631803a2c4d2f5c5cdb9c63e08fd4c44749290a29e7a3e4',
})
DMG = f'DropShelf-Connect-{VERSION}.dmg'
APK = f'DropShelf-Connect-Android-{VERSION}-debug.apk'
ENGINE_ZIP = f'Connect-Engine-{ENGINE}.zip'
ASSETS = (DMG, APK, ENGINE_ZIP, 'engine-release.json', 'engine-release.sig')
OUT = ROOT/'release-output'/VERSION

def digest(path):
    with Path(path).open('rb') as f:
        h = hashlib.sha256()
        for chunk in iter(lambda: f.read(1024*1024), b''): h.update(chunk)
        return h.hexdigest()

def run(*args, capture=False):
    p = subprocess.run([str(a) for a in args], cwd=ROOT, check=True, text=True, stdout=subprocess.PIPE if capture else None)
    return p.stdout.strip() if capture else None

def git(*args): return run('git', *args, capture=True)

def check_source():
    if (ROOT/'shared/contract.json').exists(): raise ValueError('Historical 1.2.2 release workflow is frozen. Layer 0 uses signed component packaging; no release authorized.')
    for path, sha in FROZEN.items():
        if digest(ROOT/path) != sha: raise ValueError(f'Frozen engine mismatch: {path}')
    gradle = (ROOT/'android/app/build.gradle').read_text()
    mac = (ROOT/'update.py').read_text()
    if f"versionName '{VERSION}'" not in gradle or f'versionCode {BUILD}' not in gradle or f"'CFBundleShortVersionString':'{VERSION}'" not in mac or f"'CFBundleVersion':'{BUILD}'" not in mac:
        raise ValueError('Mac/Android version mismatch')

def verify_engine(package):
    sys.path.insert(0, str(ROOT/'integration'))
    from verify_package import verify
    _, metadata_hash = verify(package, ROOT/'integration/trust/connect-public.pem', ENGINE, '0.43.0', PRODUCTION_RAW_SHA256)
    if metadata_hash != METADATA_SHA: raise ValueError('Engine differs from the frozen 0.44.0 candidate')
    with zipfile.ZipFile(package) as z:
        for name, source in ENGINE_PAYLOAD.items():
            if hashlib.sha256(z.read(name)).hexdigest() != FROZEN[source]: raise ValueError('Frozen package payload mismatch')
        return z.read('release.json'), z.read('release.sig')

def clean_checkout():
    if git('branch','--show-current') != 'main': raise ValueError('Use local main branch')
    if git('status','--porcelain'): raise ValueError('Review and commit local changes first; leave generated files ignored')
    for name in git('ls-files').splitlines():
        p = Path(name); low = p.name.lower()
        if (p.suffix.lower() in {'.apk','.dmg','.aab','.jks','.keystore','.key','.p12','.p8','.zip'} or low.startswith('.env') or low in {'local.properties','keystore.properties','signing.properties','sha256sums.txt'} or (p.suffix.lower()=='.pem' and name!='integration/trust/connect-public.pem')):
            raise ValueError(f'Review tracked generated or sensitive file: {name}')
    return git('rev-parse','HEAD')

def android_tools():
    roots = [os.environ.get('ANDROID_HOME'),os.environ.get('ANDROID_SDK_ROOT'),str(Path.home()/'Library/Android/sdk')]
    for root in roots:
        if not root: continue
        d=Path(root).expanduser()/'build-tools'
        if not d.is_dir(): continue
        for item in sorted(d.iterdir(),reverse=True):
            if (item/'aapt').is_file() and (item/'apksigner').is_file(): return item
    raise ValueError('Android SDK build-tools (aapt and apksigner) not found')

def check_apk(apk):
    tools=android_tools()
    badging=run(tools/'aapt','dump','badging',apk,capture=True)
    line=next((s for s in badging.splitlines() if s.startswith('package: ')), '')
    for expected in (f"name='{PACKAGE}'",f"versionCode='{BUILD}'",f"versionName='{VERSION}'"):
        if expected not in line: raise ValueError('APK package or version mismatch: '+line)
    run(tools/'apksigner','verify','--verbose','--print-certs',apk)

def checks(directory):
    return {name:digest(directory/name) for name in ASSETS}

def validate_output(directory, commit):
    receipt=json.loads((directory/'build-receipt.json').read_text())
    if receipt.get('commit')!=commit or receipt.get('version')!=VERSION or receipt.get('assets')!=checks(directory): raise ValueError('Build receipt does not match source commit or assets; rebuild and test')
    raw,sig=verify_engine(directory/ENGINE_ZIP)
    if (directory/'engine-release.json').read_bytes()!=raw or (directory/'engine-release.sig').read_bytes()!=sig: raise ValueError('Detached metadata mismatch')
    expected=''.join(f'{sha}  {name}\n' for name,sha in checks(directory).items())
    if (directory/'SHA256SUMS.txt').read_text()!=expected: raise ValueError('Checksum file mismatch')

def build():
    commit=clean_checkout(); check_source()
    package=ROOT/ENGINE_ZIP
    raw,sig=verify_engine(package)
    OUT.parent.mkdir(parents=True,exist_ok=True)
    if OUT.exists(): raise ValueError(f'Candidate already exists: {OUT}; archive it before rebuilding')
    with tempfile.TemporaryDirectory(prefix='connect-release-',dir=OUT.parent) as td:
        work=Path(td); output=work/'output'; output.mkdir(); stage=work/'stage'; stage.mkdir()
        app=stage/'DropShelf Connect Native.app'
        run(sys.executable,'build_android.py')
        apk=ROOT/APK; check_apk(apk); shutil.copy2(apk,output/APK)
        run(sys.executable,'update.py','--output-app',app)
        info=plistlib.loads((app/'Contents/Info.plist').read_bytes())
        if (info.get('CFBundleShortVersionString'),info.get('CFBundleVersion'),info.get('CFBundleIdentifier'))!=(VERSION,BUILD,PACKAGE): raise ValueError('Mac version or identifier mismatch')
        run('codesign','--verify','--strict',app)
        run('lipo','-archs',app/'Contents/MacOS/DropShelfConnectNative')
        (stage/'Applications').symlink_to('/Applications')
        run('hdiutil','create','-volname','DropShelf Connect','-srcfolder',stage,'-format','UDZO',output/DMG)
        run('hdiutil','verify',output/DMG)
        shutil.copy2(package,output/ENGINE_ZIP)
        (output/'engine-release.json').write_bytes(raw); (output/'engine-release.sig').write_bytes(sig)
        hashes=checks(output)
        (output/'SHA256SUMS.txt').write_text(''.join(f'{sha}  {name}\n' for name,sha in hashes.items()))
        (output/'build-receipt.json').write_text(json.dumps({'commit':commit,'version':VERSION,'assets':hashes},indent=2)+'\n')
        if clean_checkout()!=commit: raise ValueError('Source changed during build')
        validate_output(output,commit)
        output.rename(OUT)
    print('Local release candidate:',OUT,'\nNo GitHub push. Test both apps before publishing.')

def publish():
    commit=clean_checkout(); check_source(); validate_output(OUT,commit)
    remote=git('remote','get-url','origin')
    if remote not in {f'https://github.com/{REPO}.git',f'https://github.com/{REPO}',f'git@github.com:{REPO}.git'}: raise ValueError('Unexpected origin')
    run('gh','auth','status'); run('git','fetch','origin','main','--tags')
    run('git','merge-base','--is-ancestor','origin/main','HEAD')
    tag='v'+VERSION
    existing=subprocess.run(['git','rev-parse','--verify',tag],cwd=ROOT,capture_output=True,text=True)
    if existing.returncode==0: raise ValueError('Release tag already exists; review manually rather than overwrite')
    run('git','push','origin','main'); run('git','tag',tag); run('git','push','origin',tag)
    run('gh','release','create',tag,*[OUT/n for n in ASSETS],OUT/'SHA256SUMS.txt','--repo',REPO,'--verify-tag','--title',f'DropShelf Connect {tag}','--notes-file',ROOT/'docs/releases/1.2.2.md','--prerelease','--draft')
    run('gh','release','edit',tag,'--repo',REPO,'--draft=false','--prerelease')

def main():
    p=argparse.ArgumentParser(description=__doc__); p.add_argument('--publish',action='store_true'); p.add_argument('--tested-preview',action='store_true',help='Confirm real-device smoke tests and approve preview publication')
    a=p.parse_args()
    if a.publish and not a.tested_preview: p.error('Publication requires explicit --tested-preview approval')
    if sys.platform!='darwin': p.error('Build and publish on your Mac')
    try: publish() if a.publish else build()
    except (ValueError,OSError,subprocess.CalledProcessError) as e: sys.exit(str(e))
if __name__=='__main__':main()
