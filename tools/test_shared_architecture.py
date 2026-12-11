#!/usr/bin/env python3
"""Authoritative source regression suite. Never reads/writes real pairing state."""
import argparse, pathlib, shutil, subprocess, sys, tempfile
from shared_sources import contract, native_sources, engine_paths, extension_sources
ROOT=pathlib.Path(__file__).resolve().parents[1];T=ROOT/'tests';J=ROOT/'android/app/src/main/java/com/boski/dropshelf/share'
def run(*args,cwd=ROOT):subprocess.run([str(x) for x in args],cwd=cwd,check=True)
def swift_tests():
    k={p.stem:p for p in native_sources(ROOT)}
    cases={
        'ClipboardPrivacyTest':(['ClipboardPrivacy'],[]),'ClipboardHistoryTest':(['ClipboardPrivacy','ClipboardHistory'],[]),
        'EngineReleaseCatalogTest':(['EngineReleaseCatalog'],[]),'EngineStartupPolicyTest':(['EngineStartupPolicy','ConnectHostLaunchBarrier'],[]),'EngineTrustPolicyTest':(['EngineTrustPolicy'],[]),
        'MultiDevicePolicyTest':(['MultiDevicePolicy'],[]),'NetworkStabilityTest':(['NetworkStability'],[]),'ReceivedFilesTest':(['ReceivedFiles'],[]),'RefreshCadenceTest':(['RefreshCadence'],[]),'ReleaseCheckTest':(['ReleaseCheck'],[]),
        'ManifestTest':(['ConnectManifest'],[ROOT/'integration/manifest-v1.json']), 'ModulePagesTest':(['ConnectManifest'],[ROOT/'integration/manifest-v1.json']),
        'Manifest044Test':(['ConnectManifest','EngineReleaseCatalog'],[ROOT/'core/candidates/manifest-0.44.0.json']),
        'ManifestV2Test':(['ConnectManifest','ConnectManifestV2'],[ROOT/'core/candidates/manifest-0.45.0.json',ROOT/'core/candidates/manifest-0.44.0.json']),
        'ShareInboxTests':(['ShareInbox'],[]),'DirectShareCoordinatorTest':(['ShareInbox','DirectShareCoordinator'],[]),
        'ManifestStrictTest':(['ConnectManifest'],[ROOT/'core/candidates/manifest-0.49.0.json']), 'SharedTransactionsTest':(['ClipboardPrivacy','ClipboardFlow','AdminWireModels','AdminTransport','QueueSubmission','ConnectBluetoothHostPolicy'],[]), 'SelectorContractTest':(['EngineTrustPolicy','ConnectManifest','ConnectSelectionPolicy','ConnectSharedSelection','SharedConnectDescriptor','ConnectHostLaunchBarrier'],[])}
    with tempfile.TemporaryDirectory(prefix='connect-shared-swift-') as d:
        for test,(names,args) in cases.items():
            out=pathlib.Path(d)/test
            run('swiftc',*[k[n] for n in names],T/(test+'.swift'),'-o',out)
            run(out,*args)
            print('PASS Swift',test,flush=True)
        binary=pathlib.Path(d)/'ManifestStrictTest'
        for v in contract(ROOT)['engineSources']:
            _,manifest=engine_paths(v,ROOT);run(binary,manifest,*( ["--reject"] if v=="0.46.0" else [] ))
        run('swift','build','--package-path',ROOT/'shared/NativeKit','--scratch-path',pathlib.Path(d)/'build')
        run('swiftc','-frontend','-parse',ROOT/'mac/Main.swift',ROOT/'mac/ShareInboxHost.swift',ROOT/'integration/ConnectManifestView.swift',*native_sources(ROOT),*extension_sources(ROOT)[1:])
    print('PASS Swift source suite (native runtime not verified)',flush=True)
def java_tests():
    with tempfile.TemporaryDirectory(prefix='connect-shared-java-') as d:
        run('java',T/'ParseJava.java',*sorted(J.glob('*.java')))
        names=['ConnectionPolicyTest','ManualPauseTest','Pause23Test','Recovery29Test','Stability30Test']
        run('javac','-d',d,*[J/(n+'.java') for n in ['ConnectionPolicy','ConnectionStability','WorkspaceConnection']],*[T/(n+'.java') for n in names])
        for n in names:run('java','-cp',d,'com.boski.dropshelf.share.'+n);print('PASS Java',n,flush=True)
    print('PASS Android Java syntax/pure policy tests (not an APK build)',flush=True)
def python_tests():
    run(sys.executable,'-m','unittest','-v','test_layer0_sources','test_engine_signing_049','test_upgrade_049','test_shared_host_regression','test_bluetooth_049','test_direct_offer_049','test_maintenance_049',cwd=T)
def main():
    p=argparse.ArgumentParser();p.add_argument('--only',choices=['swift','java','python']);a=p.parse_args()
    for label,func,requirements in [('python',python_tests,['openssl']),('swift',swift_tests,['swift','swiftc']),('java',java_tests,['java','javac'])]:
        if a.only not in (None,label):continue
        if not all(shutil.which(t) for t in requirements):raise SystemExit('Missing test prerequisites: '+str(requirements))
        func()
if __name__=='__main__':main()
