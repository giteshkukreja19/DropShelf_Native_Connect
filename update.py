#!/usr/bin/env python3
"""Build only the isolated macOS beta; never touches DropShelf.app."""
import argparse, os, pathlib, plistlib, platform, shutil, subprocess, sys, tempfile
root=pathlib.Path(__file__).resolve().parent
if platform.system()!='Darwin': sys.exit('Run on your Mac with Xcode Command Line Tools installed.')
if sys.version_info<(3,9): sys.exit('Python 3.9+ required.')
subprocess.run(['xcrun','--find','swiftc'],check=True)
parser=argparse.ArgumentParser()
parser.add_argument('--output-app',type=pathlib.Path,help='Build a fresh app bundle without installing or launching it')
args=parser.parse_args()
dest=args.output_app.resolve() if args.output_app else pathlib.Path.home()/'Applications'/'DropShelf Connect Native.app'
dest.parent.mkdir(parents=True,exist_ok=True)
if args.output_app and (dest.exists() or dest.is_symlink()): sys.exit('Output app already exists; choose a fresh staging path.')
if not args.output_app and subprocess.run(['pgrep','-x','DropShelfConnectNative'],stdout=subprocess.DEVNULL).returncode==0: sys.exit('Quit DropShelf Connect Native before updating.')
with tempfile.TemporaryDirectory(prefix='dropshelf-share-beta-') as temp:
    app=pathlib.Path(temp)/dest.name; c=app/'Contents'; (c/'MacOS').mkdir(parents=True); (c/'Resources').mkdir()
    shutil.copy2(root/'core'/'server.py',c/'Resources'/'server.py')
    info={'CFBundleExecutable':'DropShelfConnectNative','CFBundleIdentifier':'com.boski.dropshelf.connect.native.beta','CFBundleName':'DropShelf Connect Native','CFBundleDisplayName':'DropShelf Connect Native','CFBundlePackageType':'APPL','CFBundleShortVersionString':'1.0.1','CFBundleVersion':'45','LSMinimumSystemVersion':'14.0','NSLocationUsageDescription':'Find and join your trusted phone’s private Wi-Fi network.','NSLocationWhenInUseUsageDescription':'Find and join your trusted phone’s private Wi-Fi network.','NSLocalNetworkUsageDescription':'Find and transfer files with your paired Android device.','NSBonjourServices':['_dsconnect._tcp','_dspair._tcp'],'SharePython':sys.executable,'NSHighResolutionCapable':True,'NSAppTransportSecurity':{'NSAllowsLocalNetworking':True}}
    info['NSServices']=[{'NSMenuItem':{'default':'Copy to DropShelf Phone'},'NSMessage':'copyToPhone','NSPortName':'DropShelf Connect Native','NSSendTypes':['public.utf8-plain-text','NSStringPboardType']} ]
    for name in ('ConnectLight.png','ConnectDark.png','DropShelfConnect.icns'):
        shutil.copy2(root/'brand'/name,c/'Resources'/name)
    info['CFBundleIconFile']='DropShelfConnect.icns'
    with (c/'Info.plist').open('wb') as f: plistlib.dump(info,f)
    arch=platform.machine(); arch={'aarch64':'arm64','AMD64':'x86_64'}.get(arch,arch)
    subprocess.run(['xcrun','swiftc','-swift-version','5','-parse-as-library','-O','-target',arch+'-apple-macos14.0',str(root/'mac'/'Main.swift'),str(root/'mac'/'ReceivedFiles.swift'),str(root/'mac'/'RefreshCadence.swift'),str(root/'mac'/'ReleaseCheck.swift'),'-o',str(c/'MacOS'/'DropShelfConnectNative')],check=True)
    subprocess.run(['codesign','--force','--sign','-','--identifier','com.boski.dropshelf.connect.native.beta',str(app)],check=True)
    if dest.exists():
        existing=plistlib.loads((dest/'Contents'/'Info.plist').read_bytes())
        if existing.get('CFBundleIdentifier')!='com.boski.dropshelf.connect.native.beta': sys.exit('Refusing to overwrite another application.')
        backup_dir=pathlib.Path.home()/'Library'/'Application Support'/'DropShelfConnectBackups'; backup_dir.mkdir(parents=True,exist_ok=True)
        backup=backup_dir/('DropShelf Connect Native-'+__import__('uuid').uuid4().hex+'.app')
        if backup.exists():
            if plistlib.loads((backup/'Contents'/'Info.plist').read_bytes()).get('CFBundleIdentifier')!='com.boski.dropshelf.connect.native.beta': sys.exit('Unexpected backup identifier.')
            shutil.rmtree(backup)
        dest.rename(backup)
        try: shutil.copytree(app,dest)
        except BaseException:
            if dest.exists(): shutil.rmtree(dest)
            backup.rename(dest); raise
    else: shutil.copytree(app,dest)
installed=plistlib.loads((dest/'Contents/Info.plist').read_bytes())
if installed.get('CFBundleShortVersionString')!='1.0.1': sys.exit('Installed version mismatch; check backup and retry.')
print('Built:' if args.output_app else 'Installed:',dest,'version',installed['CFBundleShortVersionString'])
if not args.output_app: subprocess.run(['open',str(dest)],check=True)
