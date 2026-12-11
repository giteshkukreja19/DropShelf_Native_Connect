"""Build-time canonical source resolution; never writes runtime state or selectors."""
import hashlib, json, pathlib
ROOT=pathlib.Path(__file__).resolve().parents[1]
def digest(path): return hashlib.sha256(path.read_bytes()).hexdigest()
def contract(root=ROOT):
    c=json.loads((root/'shared/contract.json').read_text())
    if c['schema']!=1: raise ValueError('Unsupported source contract')
    return c
def engine_paths(version, root=ROOT):
    entry=contract(root)['engineSources'].get(version)
    if entry is None: raise ValueError('Unsupported engine source version')
    result=[]
    for key in ('server','manifest'):
        path=root/entry[key]
        if digest(path)!=entry['sha256'][key]: raise ValueError('Frozen engine source drift: '+str(path))
        result.append(path)
    return tuple(result)
def native_sources(root=ROOT):
    paths=[root/p for p in contract(root)['nativeKit']['sources']]
    if set(paths)!=set((root/'shared/NativeKit/Sources/ConnectNativeKit').rglob('*.swift')) or not all(p.is_file() for p in paths):
        raise ValueError('NativeKit source inventory mismatch')
    return paths

def extension_sources(root=ROOT):
    paths=[root/p for p in contract(root)['nativeKit']['extensionSources']]
    if not all(p.is_file() and not p.is_symlink() for p in paths): raise ValueError('Missing extension sources')
    return paths

def resource_path(name,root=ROOT):
    rel='shared/Resources/'+name
    expected=contract(root)['resources'].get(rel)
    p=root/rel
    if expected is None or p.is_symlink() or digest(p)!=expected: raise ValueError('Resource drift: '+rel)
    return p

def development_engine_paths(version, root=ROOT):
    entry=contract(root).get('developmentCandidates',{}).get(version)
    if not entry or entry.get('productionActivation') is not False: raise ValueError('Unsupported development engine')
    result=[]
    for key in ('server','manifest'):
        path=root/entry[key]
        if path.is_symlink() or digest(path)!=entry['sha256'][key]: raise ValueError('Development engine source drift: '+str(path))
        result.append(path)
    return tuple(result)
