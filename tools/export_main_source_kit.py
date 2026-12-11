#!/usr/bin/env python3
"""Generate immutable Main source snapshots. No writes to Main's active source or runtime state."""
import argparse,json,pathlib,shutil
from shared_sources import ROOT,contract,native_sources,extension_sources,resource_path,digest

def export(root,out):
    c=contract(root); source={p.name:p for p in native_sources(root)};names=c['nativeKit']['mainGeneratedSources']
    if len(names)!=len(set(names)) or any(n not in source for n in names):raise ValueError('Invalid Main source inventory')
    out.mkdir(parents=True,exist_ok=False);lock={}
    def copy(src,rel):
        if src.is_symlink():raise ValueError('Symlink in canonical sources: '+str(src))
        dest=out/rel;dest.parent.mkdir(parents=True,exist_ok=True);shutil.copy2(src,dest);lock[rel]=digest(dest)
    for n in names:copy(source[n],'Sources/DropShelfConnect/'+n)
    for src in extension_sources(root):
        if src.name=='ShareViewController.swift':copy(src,'SharedConnect/Extension/'+src.name)
    for n in ['ConnectLight.png','ConnectDark.png']:copy(resource_path(n,root),'Sources/ShelfDemo/Resources/'+n)
    copy(root/'shared/contract.json','SharedConnect/contract.json')
    (out/'SharedConnect/source-lock.json').write_text(json.dumps({'version':c['sourceKitVersion'],'productionActivation':False,'sha256':lock},indent=2,sort_keys=True)+'\n')
    return lock
if __name__=='__main__':
    p=argparse.ArgumentParser(description=__doc__);p.add_argument('--output',required=True,type=pathlib.Path);a=p.parse_args();result=export(ROOT,a.output.expanduser().resolve());print('Generated canonical Main files:',len(result))
