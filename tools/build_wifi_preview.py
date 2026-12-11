#!/usr/bin/env python3
"""Build only the isolated macOS beta; never touches DropShelf.app."""
import argparse, os, pathlib, plistlib, platform, re, shutil, subprocess, sys, tempfile
root=pathlib.Path(__file__).resolve().parents[1]
from shared_sources import contract, engine_paths, native_sources, extension_sources, resource_path
if platform.system()!='Darwin': sys.exit('Run on your Mac with Xcode Command Line Tools installed.')
if sys.version_info<(3,9): sys.exit('Python 3.9+ required.')
subprocess.run(['xcrun','--find','swiftc'],check=True)
parser=argparse.ArgumentParser()
parser.add_argument('--output-app',type=pathlib.Path,required=True,help='Build a fresh app bundle without installing or launching it')
parser.add_argument('--sign-identity',default=os.environ.get('CONNECT_SHARE_SIGN_IDENTITY',''),help='Apple Development or Developer ID Application certificate hash/name')
args=parser.parse_args()
identity=args.sign_identity
if not identity:
    output=subprocess.check_output(['security','find-identity','-v','-p','codesigning'],text=True)
    matches=re.findall(r'^\s*\d+\)\s+([A-Fa-f0-9]{40})\s+"(?:Apple Development|Developer ID Application|Mac Developer):',output,re.M)
    if len(matches)!=1: sys.exit('Exactly one Apple signing identity is required for the Share extension. Run security find-identity -v -p codesigning and pass --sign-identity HASH.')
    identity=matches[0]
if identity=='-': sys.exit('Ad-hoc signing cannot establish the protected shared app group.')
dest=args.output_app.resolve() if args.output_app else pathlib.Path.home()/'Applications'/'DropShelf Connect Native.app'
dest.parent.mkdir(parents=True,exist_ok=True)
if args.output_app and (dest.exists() or dest.is_symlink()): sys.exit('Output app already exists; choose a fresh staging path.')
if not args.output_app and subprocess.run(['pgrep','-x','DropShelfConnectNative'],stdout=subprocess.DEVNULL).returncode==0: sys.exit('Quit DropShelf Connect Native before updating.')
with tempfile.TemporaryDirectory(prefix='dropshelf-share-beta-') as temp:
    app=pathlib.Path(temp)/dest.name; c=app/'Contents'; (c/'MacOS').mkdir(parents=True); (c/'Resources').mkdir()
    fallback,_=engine_paths(contract(root)['bundledCompatibilityEngine'],root)
    shutil.copy2(fallback,c/'Resources'/'server.py')
    info={'CFBundleExecutable':'DropShelfConnectNative','CFBundleIdentifier':'com.boski.dropshelf.connect.native.beta','CFBundleName':'DropShelf Connect Native','CFBundleDisplayName':'DropShelf Connect Native','CFBundlePackageType':'APPL','CFBundleShortVersionString':'1.4.32','CFBundleVersion':'186','LSMinimumSystemVersion':'14.0','NSLocationUsageDescription':'Inspect the existing local network.','NSLocationWhenInUseUsageDescription':'Inspect the existing local network.','NSBluetoothAlwaysUsageDescription':'Connect to your trusted Android device for offline transfers.', 'NSBluetoothPeripheralUsageDescription':'Connect to your trusted Android device for offline transfers.', 'NSLocalNetworkUsageDescription':'Find and transfer files with your paired Android device.','NSBonjourServices':['_dsconnect._tcp','_dspair._tcp'],'SharePython':sys.executable,'NSHighResolutionCapable':True,'NSAppTransportSecurity':{'NSAllowsLocalNetworking':True}}
    info['NSServices']=[
        {'NSMenuItem':{'default':'Send to Android (DropShelf Connect)'},'NSMessage':'sendToAndroid','NSPortName':'DropShelf Connect Native','NSSendTypes':['public.utf8-plain-text','NSStringPboardType','public.file-url'],'NSSendFileTypes':['public.data'],'NSRequiredContext':{}},
        {'NSMenuItem':{'default':'Copy to DropShelf Phone'},'NSMessage':'copyToPhone','NSPortName':'DropShelf Connect Native','NSSendTypes':['public.utf8-plain-text','NSStringPboardType'],'NSRequiredContext':{}}
    ]
    for name in ('ConnectLight.png','ConnectDark.png','DropShelfConnect.icns'):
        shutil.copy2(resource_path(name,root),c/'Resources'/name)
    info['CFBundleIconFile']='DropShelfConnect.icns'
    with (c/'Info.plist').open('wb') as f: plistlib.dump(info,f)
    arch=platform.machine(); arch={'aarch64':'arm64','AMD64':'x86_64'}.get(arch,arch)
    subprocess.run(['xcrun','swiftc','-swift-version','5','-parse-as-library','-O','-target',arch+'-apple-macos14.0',str(root/'mac'/'Main.swift'),str(root/'mac'/'ShareInboxHost.swift'),str(root/'integration'/'ConnectManifestView.swift'),*map(str,native_sources(root)),'-o',str(c/'MacOS'/'DropShelfConnectNative')],check=True)
    # Derive the actual TeamIdentifier from the chosen certificate; never guess or use the engine key.
    host=c/'MacOS'/'DropShelfConnectNative'
    subprocess.run(['codesign','--force','--sign',identity,str(host)],check=True)
    detail=subprocess.run(['codesign','-dv','--verbose=4',str(host)],capture_output=True,text=True,check=True).stderr
    match=re.search(r'^TeamIdentifier=([A-Z0-9]{10})$',detail,re.M)
    if not match: sys.exit('Signing identity has no usable Apple TeamIdentifier.')
    group=match.group(1)+'.com.boski.dropshelf.connect.share'
    info['DropShelfShareGroup']=group
    with (c/'Info.plist').open('wb') as f: plistlib.dump(info,f)
    extid=info['CFBundleIdentifier']+'.share'
    ext=c/'PlugIns'/'DropShelfShare.appex'; ec=ext/'Contents'; (ec/'MacOS').mkdir(parents=True); (ec/'Resources').mkdir()
    shutil.copy2(resource_path('DropShelfConnect.icns',root),ec/'Resources'/'DropShelfConnect.icns')
    extinfo={'CFBundleIdentifier':extid,'CFBundleExecutable':'DropShelfShare','CFBundleName':'DropShelf Connect','CFBundleDisplayName':'DropShelf Connect','CFBundlePackageType':'XPC!','CFBundleShortVersionString':'1.4.32','CFBundleVersion':'186','CFBundleSupportedPlatforms':['MacOSX'],'LSMinimumSystemVersion':'14.0','CFBundleIconFile':'DropShelfConnect.icns','DropShelfShareGroup':group,'NSExtension':{'NSExtensionPointIdentifier':'com.apple.share-services','NSExtensionPrincipalClass':'DSShareViewController','NSExtensionAttributes':{'NSExtensionActivationRule':{'NSExtensionActivationSupportsFileWithMaxCount':16,'NSExtensionActivationSupportsText':True}}}}
    with (ec/'Info.plist').open('wb') as f: plistlib.dump(extinfo,f)
    subprocess.run(['xcrun','swiftc','-swift-version','5','-parse-as-library','-O','-target',arch+'-apple-macos14.0','-application-extension',*map(str,extension_sources(root)),'-Xlinker','-e','-Xlinker','_NSExtensionMain','-o',str(ec/'MacOS'/'DropShelfShare')],check=True)
    host_ent=pathlib.Path(temp)/'host.entitlements'; ext_ent=pathlib.Path(temp)/'extension.entitlements'
    shared={'com.apple.security.application-groups':[group]}
    host_ent.write_bytes(plistlib.dumps(shared)); ext_ent.write_bytes(plistlib.dumps({**shared,'com.apple.security.app-sandbox':True,'com.apple.security.files.user-selected.read-only':True}))
    subprocess.run(['codesign','--force','--sign',identity,'--entitlements',str(ext_ent),str(ext)],check=True)
    subprocess.run(['codesign','--force','--sign',identity,'--entitlements',str(host_ent),str(app)],check=True)
    subprocess.run(['codesign','--verify','--deep','--strict',str(app)],check=True)
    if dest.is_symlink(): sys.exit("Refusing to replace a symlink.")
    if dest.exists():
        existing=plistlib.loads((dest/'Contents'/'Info.plist').read_bytes())
        if existing.get('CFBundleIdentifier')!='com.boski.dropshelf.connect.native.beta': sys.exit('Refusing to overwrite another application.')
        backup_dir=pathlib.Path.home()/'Library'/'Application Support'/'DropShelfConnectBackups'; backup_dir.mkdir(parents=True,exist_ok=True)
        # Archive before replacing. No persistent .app bundle outside Applications.
        old_version=re.sub(r'[^0-9A-Za-z._-]', '_', str(existing.get('CFBundleShortVersionString','unknown')))[:40]
        backup=backup_dir/('DropShelf-Connect-'+old_version+'-'+__import__('uuid').uuid4().hex+'.zip')
        partial=backup.with_suffix('.partial')
        try:
            subprocess.run(['/usr/bin/ditto','-c','-k','--sequesterRsrc','--keepParent',str(dest),str(partial)],check=True)
            subprocess.run(['/usr/bin/unzip','-tq',str(partial)],check=True)
            partial.rename(backup)
        finally:
            partial.unlink(missing_ok=True)
        # Stage beside the destination to make the final renames same-volume.
        swap=pathlib.Path(tempfile.mkdtemp(prefix='.connect-install-',dir=dest.parent))
        staged=swap/'new.app'; old=swap/'old.app'
        try:
            subprocess.run(['/usr/bin/ditto',str(app),str(staged)],check=True)
            subprocess.run(['codesign','--verify','--strict',str(staged)],check=True)
            dest.rename(old)
            try: staged.rename(dest)
            except BaseException:
                old.rename(dest); raise
        finally:
            # If both renames fail, retain the old bundle and the ZIP for recovery.
            if old.exists() and not dest.exists():
                print("Restore manually from:",old,"or",backup,file=sys.stderr)
            else: shutil.rmtree(swap)
        print('Previous version archived:',backup)
    else: shutil.copytree(app,dest)
installed=plistlib.loads((dest/'Contents/Info.plist').read_bytes())
if installed.get('CFBundleShortVersionString')!='1.4.32' or installed.get('CFBundleVersion')!='186': sys.exit('Installed version mismatch; check backup and retry.')
print('Built:' if args.output_app else 'Installed:',dest,'version',installed['CFBundleShortVersionString'])
if not args.output_app: subprocess.run(['open',str(dest)],check=True)
