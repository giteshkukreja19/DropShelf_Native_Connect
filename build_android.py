#!/usr/bin/env python3
"""Build a debug APK on a machine with Android Studio's SDK and JDK 17/21."""
import hashlib, os, pathlib, re, shutil, subprocess, sys, struct, tempfile, urllib.request, zipfile
ROOT=pathlib.Path(__file__).resolve().parent
VERSION='8.9'
SHA='d725d707bfabd4dfdc958c624003b3c80accc03f7037b5122c4b1d0ef15cecab'
URL=f'https://services.gradle.org/distributions/gradle-{VERSION}-bin.zip'
def verify_scanner_classes(apk):
    required={"Landroidx/core/content/ContextCompat;", "Landroidx/core/app/ActivityCompat;", "Landroidx/fragment/app/Fragment;", "Lcom/journeyapps/barcodescanner/CaptureActivity;"}
    found=set()
    with zipfile.ZipFile(apk) as z:
        for name in z.namelist():
            if not re.fullmatch(r"classes(?:[0-9]+)?\.dex",name):continue
            d=z.read(name)
            if d[:4]!=b"dex\n":raise RuntimeError("Unexpected DEX format")
            u=lambda offset:struct.unpack_from("<I",d,offset)[0]
            strings,types,classes_n,classes_off=u(60),u(68),u(96),u(100)
            for i in range(classes_n):
                type_idx=u(classes_off+i*32); string_idx=u(types+type_idx*4); pos=u(strings+string_idx*4)
                while d[pos]&128:pos+=1
                pos+=1
                end=d.index(0,pos)
                desc=d[pos:end].decode("ascii",errors="replace")
                if desc in required:found.add(desc)
    missing=required-found
    if missing:raise RuntimeError("APK missing runtime scanner classes: "+", ".join(sorted(missing)))
    print("Verified scanner runtime class definitions in APK.")

def import_brand():
    # Resolve both canonical icons and verify their hashes before modifying resources.
    sys.path.insert(0,str(ROOT/'tools'))
    from shared_sources import resource_path
    sources=[(folder,resource_path(name+'.png',ROOT)) for folder,name in
             [('drawable','ConnectLight'),('drawable-night','ConnectDark')]]
    for folder,source in sources:
        out=ROOT/'android/app/src/main/res'/folder
        out.mkdir(parents=True,exist_ok=True)
        shutil.copy2(source,out/'ic_dropshelf.png')
        (out/'ic_dropshelf.xml').unlink(missing_ok=True)

def main():
    import_brand()
    env=os.environ.copy(); home=pathlib.Path.home()
    sdk_candidates=[env.get('ANDROID_HOME'),env.get('ANDROID_SDK_ROOT'),str(home/'Library/Android/sdk'),str(home/'Android/Sdk')]
    sdk=next((pathlib.Path(p).expanduser() for p in sdk_candidates if p and (pathlib.Path(p).expanduser()/'platforms/android-35/android.jar').is_file()),None)
    if not sdk: sys.exit('Install Android Studio, then SDK Manager > Android 15 (API 35), Android SDK Build-Tools 34.0.0 and Platform-Tools. Re-run this script.')
    env['ANDROID_HOME']=str(sdk); env['ANDROID_SDK_ROOT']=str(sdk)
    homes=[env.get('JAVA_HOME'),'/Applications/Android Studio.app/Contents/jbr/Contents/Home']
    if sys.platform=='darwin':
        for v in ('17','21'):
            p=subprocess.run(['/usr/libexec/java_home','-v',v],capture_output=True,text=True)
            if p.returncode==0:homes.insert(0,p.stdout.strip())
    java_candidates=[(pathlib.Path(h)/'bin/java',h) for h in homes if h and (pathlib.Path(h)/'bin/java').is_file()]
    java_candidates.append((shutil.which('java'),None))
    for java,h in java_candidates:
        if not java:continue
        p=subprocess.run([str(java),'-version'],capture_output=True,text=True)
        if re.search(r'version "(?:17|21)(?:[.\"]|$)',p.stderr+p.stdout):
            if h:env['JAVA_HOME']=str(h)
            else:env.pop('JAVA_HOME',None)
            break
    else:sys.exit('JDK 17 or 21 required. Set JAVA_HOME to a compatible JDK (Android Studio JBR may work).')
    cache=home/'.cache'/'dropshelf-connect-build';cache.mkdir(parents=True,exist_ok=True)
    distribution=cache/f'gradle-{VERSION}-bin.zip'; executable=cache/f'gradle-{VERSION}'/'bin/gradle'
    def digest(p):
        h=hashlib.sha256()
        with p.open('rb') as f:
            for b in iter(lambda:f.read(1024*1024),b''):h.update(b)
        return h.hexdigest()
    if not distribution.is_file() or digest(distribution)!=SHA:
        with tempfile.NamedTemporaryFile(dir=cache,delete=False) as f: tmp=pathlib.Path(f.name)
        try:
            print('Downloading Gradle 8.9 from official distribution URL…',flush=True)
            with urllib.request.urlopen(URL,timeout=120) as src,tmp.open('wb') as dst:shutil.copyfileobj(src,dst)
            if digest(tmp)!=SHA:raise RuntimeError('Gradle SHA-256 mismatch')
            tmp.replace(distribution)
        finally:tmp.unlink(missing_ok=True)
    # Use a fresh directory, extract only the verified archive, never overwrite unrelated files.
    with tempfile.TemporaryDirectory(dir=cache,prefix='gradle-') as td:
        work=pathlib.Path(td)
        with zipfile.ZipFile(distribution) as z:
            for i in z.infolist():
                p=(work/i.filename).resolve()
                if not p.is_relative_to(work.resolve()) or (i.external_attr>>16)&0o170000==0o120000:raise RuntimeError('Unexpected distribution member')
                z.extract(i,work)
                if not i.is_dir():p.chmod(((i.external_attr>>16)&0o777) or 0o644)
        executable=work/f'gradle-{VERSION}'/'bin/gradle'; executable.chmod(0o755)
        log=ROOT/'android-build.log'
        with log.open('w') as f:
            proc=subprocess.Popen([str(executable),'--no-daemon','--console=plain',':app:assembleDebug'],cwd=ROOT/'android',env=env,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,text=True,bufsize=1)
            for line in proc.stdout:print(line,end='');f.write(line);f.flush()
            if proc.wait()!=0:sys.exit(f'Android build failed. Send {log}')
    src=ROOT/'android/app/build/outputs/apk/debug/app-debug.apk'; out=ROOT/'DropShelf-Connect-Android-1.4.30-debug.apk'
    if not src.is_file():sys.exit('APK output not found.')
    verify_scanner_classes(src)
    shutil.copy2(src,out);print('APK:',out)
    if sys.platform=='darwin':subprocess.run(['open','-R',str(out)],check=False)
if __name__=='__main__':main()
