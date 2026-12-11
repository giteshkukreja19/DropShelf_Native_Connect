#!/usr/bin/env python3
"""Isolated engine, shared Swift and Android policy tests. No live state or signing."""
import pathlib,sys,tempfile,subprocess,runpy,json
from shared_sources import development_engine_paths,engine_paths,native_sources,ROOT
T=ROOT/'tests'; J=ROOT/'android/app/src/main/java/com/boski/dropshelf/share'
def run(*a,cwd=ROOT):subprocess.run([str(x) for x in a],cwd=cwd,check=True)
def main():
    s,m=development_engine_paths('0.50.0',ROOT);assert runpy.run_path(str(s))['UI_MANIFEST']==json.loads(m.read_text());engine_paths('0.49.0',ROOT)
    try:engine_paths('0.50.0',ROOT)
    except ValueError:pass
    else:raise RuntimeError('Candidate must not resolve for production')
    run(sys.executable,'-m','unittest','-v','test_layer1_controls_050','test_layer1_transfer_050',cwd=T)
    k={p.stem:p for p in native_sources(ROOT)}
    with tempfile.TemporaryDirectory() as tmp:
        d=pathlib.Path(tmp)
        for test,src in [('Layer1DeviceControlsTest',['Layer1DeviceControls']),('ShareInboxTests',['ShareInbox']),('DirectShareCoordinatorTest',['ShareInbox','DirectShareCoordinator'])]:
            out=d/test;run('swiftc',*[k[n] for n in src],T/(test+'.swift'),'-o',out);run(out)
        names=['SmartRoute050Test','TransferRoutePolicyTest','FileShareGateTest']
        run('javac','-d',d,*[J/(n+'.java') for n in ['RouteRanking','TransferRoutePolicy','DownloadChunkPolicy','FileShareGate']],*[T/(n+'.java') for n in names])
        for n in names:run('java','-cp',d,'com.boski.dropshelf.share.'+n)
        run('java',T/'ParseJava.java',*sorted(J.glob('*.java')))
        run('swiftc','-frontend','-parse',ROOT/'mac/Main.swift',*native_sources(ROOT))
    print('PASS combined source tests; native acceptance remains required')
if __name__=='__main__':main()
