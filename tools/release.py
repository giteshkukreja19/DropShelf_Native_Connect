#!/usr/bin/env python3
"""Build a fresh preview; optionally publish to the configured GitHub repository."""
import argparse, hashlib, pathlib, plistlib, re, subprocess, sys, tempfile
ROOT=pathlib.Path(__file__).resolve().parents[1]
REPO='giteshkukreja19/DropShelf_Native_Connect'
def run(*args, capture=False):
    p=subprocess.run(args,cwd=ROOT,check=True,text=True,stdout=subprocess.PIPE if capture else None)
    return p.stdout.strip() if capture else None
def git(*args):return run('git',*args,capture=True)
def main():
    parser=argparse.ArgumentParser();parser.add_argument('--publish',action='store_true',help='Push current main and publish a GitHub pre-release after successful builds');args=parser.parse_args()
    if sys.platform!='darwin':sys.exit('Build the release on macOS.')
    gradle=(ROOT/'android/app/build.gradle').read_text();version=re.search(r"versionName '([0-9]+\.[0-9]+\.[0-9]+)'",gradle).group(1)
    mac=(ROOT/'update.py').read_text();assert f"'CFBundleShortVersionString':'{version}'" in mac,'App version mismatch'
    notes=ROOT/'docs/releases'/f'{version}.md';assert notes.is_file(),'Missing release notes'
    apk=ROOT/f'DropShelf-Connect-Android-{version}-debug.apk';dmg=ROOT/f'DropShelf-Connect-{version}.dmg';tag='v'+version
    if args.publish:
        if git('branch','--show-current')!='main' or git('status','--porcelain','--untracked-files=no'):sys.exit('Commit reviewed source changes on main before publishing.')
        if git('ls-files','--',str(apk),str(dmg),'SHA256SUMS.txt'):sys.exit('Do not track release binaries/checksums in Git.')
        remote=git('remote','get-url','origin')
        if remote not in (f'https://github.com/{REPO}.git',f'https://github.com/{REPO}',f'git@github.com:{REPO}.git'):sys.exit('Unexpected origin URL')
        run('gh','auth','status')
        run('git','fetch','origin','main','--tags')
        head=git('rev-parse','HEAD');existing=subprocess.run(['git','rev-parse','--verify',f'{tag}^{{commit}}'],cwd=ROOT,capture_output=True,text=True)
        if existing.returncode==0 and existing.stdout.strip()!=head:sys.exit('Existing tag points to a different commit; never overwrite a release tag.')
    # Build fresh assets without installing or launching either Mac app.
    apk.unlink(missing_ok=True)
    run(sys.executable,'build_android.py')
    if not apk.is_file() or not apk.stat().st_size:sys.exit('APK missing')
    with tempfile.TemporaryDirectory(prefix='connect-release-') as td:
        stage=pathlib.Path(td)/'stage';stage.mkdir();app=stage/'DropShelf Connect Native.app'
        run(sys.executable,'update.py','--output-app',str(app))
        info=plistlib.loads((app/'Contents/Info.plist').read_bytes())
        if info.get('CFBundleShortVersionString')!=version:sys.exit('Mac build version mismatch')
        run('codesign','--verify','--strict',str(app))
        (stage/'Applications').symlink_to('/Applications')
        temp=pathlib.Path(td)/dmg.name
        run('hdiutil','create','-volname','DropShelf Connect','-srcfolder',str(stage),'-format','UDZO',str(temp))
        run('hdiutil','verify',str(temp));import shutil;shutil.copy2(temp,dmg)
    checks=ROOT/'SHA256SUMS.txt'
    checks.write_text(''.join(f'{hashlib.sha256(p.read_bytes()).hexdigest()}  {p.name}\n' for p in (dmg,apk)))
    print('Built:',dmg,apk,checks,flush=True)
    if args.publish:
        if git('rev-parse','HEAD')!=head or git('status','--porcelain','--untracked-files=no'):sys.exit('Source changed during build; review before publishing.')
        run('git','push','origin','main')
        if existing.returncode!=0:run('git','tag',tag)
        run('git','push','origin',tag)
        run('gh','release','create',tag,str(dmg),str(apk),str(checks),'--repo',REPO,'--verify-tag','--title',f'DropShelf Connect {tag}','--notes-file',str(notes),'--prerelease','--draft')
        run('gh','release','edit',tag,'--repo',REPO,'--draft=false','--prerelease')
if __name__=='__main__':main()
