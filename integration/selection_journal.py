"""Reference for shared engine selection; isolated simulation only.

Does not inspect live processes, launch an engine, or grant activation permission.
Host must supply authenticated quiescence and verified package identities before
porting the transaction protocol to a production coordinator.
"""
import copy
import fcntl
import json
import os
from pathlib import Path
import re
import tempfile

VERSION = re.compile(r'(0|[1-9][0-9]{0,5})\.(0|[1-9][0-9]{0,5})\.(0|[1-9][0-9]{0,5})\Z')
DIGEST = re.compile(r'[0-9a-f]{64}\Z')


def ver(value):
    if not isinstance(value, str) or not VERSION.fullmatch(value):
        raise ValueError('invalid version')
    return tuple(map(int, value.split('.')))


def identity(value):
    if not isinstance(value, dict) or set(value) != {'version', 'digest'}:
        raise ValueError('invalid identity')
    ver(value['version'])
    if not isinstance(value['digest'], str) or not DIGEST.fullmatch(value['digest']):
        raise ValueError('invalid digest')
    return copy.deepcopy(value)


def validate(state):
    if not isinstance(state, dict) or set(state) != {'schema', 'active', 'floor', 'candidate', 'phase'} or type(state['schema']) is not int or state['schema'] != 1:
        raise ValueError('invalid journal')
    active = identity(state['active'])
    floor = ver(state['floor'])
    if floor < ver(active['version']):
        raise ValueError('invalid floor')
    phase = state['phase']
    if phase == 'idle':
        if state['candidate'] is not None: raise ValueError('unexpected candidate')
    elif phase in ('staged', 'probing'):
        candidate = identity(state['candidate'])
        if ver(candidate['version']) <= ver(active['version']) or ver(candidate['version']) != floor:
            raise ValueError('invalid staged candidate')
    else: raise ValueError('invalid phase')
    return state


class SelectionSimulation:
    """Private temp-dir journal to exercise host invariants, never live state."""
    def __init__(self, baseline):
        self._temp = tempfile.TemporaryDirectory(prefix='connect-selection-test-')
        self.root = Path(self._temp.name)
        self.path = self.root / 'journal.json'
        self.lock = self.root / 'journal.lock'
        self._write({'schema': 1, 'active': identity(baseline), 'floor': baseline['version'], 'candidate': None, 'phase': 'idle'})

    def close(self): self._temp.cleanup()

    def _write(self, state):
        validate(state)
        fd, name = tempfile.mkstemp(dir=self.root, prefix='.journal-')
        try:
            with os.fdopen(fd, 'w') as out:
                json.dump(state, out, sort_keys=True, separators=(',', ':'))
                out.flush(); os.fsync(out.fileno())
            os.replace(name, self.path)
            dfd = os.open(self.root, os.O_RDONLY)
            try: os.fsync(dfd)
            finally: os.close(dfd)
        finally:
            Path(name).unlink(missing_ok=True)

    def _edit(self, transition):
        with self.lock.open('a+b') as lock:
            fcntl.flock(lock, fcntl.LOCK_EX)
            state = validate(json.loads(self.path.read_text()))
            updated = transition(copy.deepcopy(state))
            self._write(updated)
            return copy.deepcopy(updated)

    def read(self): return validate(json.loads(self.path.read_text()))

    def stage(self, verified_identity):
        # Caller supplies a previously verified identity; not a signature verifier.
        candidate = identity(verified_identity)
        def edit(s):
            if s['phase'] != 'idle': raise ValueError('transaction already pending')
            if ver(candidate['version']) <= ver(s['floor']): raise ValueError('downgrade or reused version')
            s.update(candidate=candidate, floor=candidate['version'], phase='staged')
            return s
        return self._edit(edit)

    def simulate_probe(self, *, all_clients_ready, engine_idle):
        def edit(s):
            if s['phase'] != 'staged' or all_clients_ready is not True or engine_idle is not True:
                raise ValueError('not ready for simulated probe')
            s['phase'] = 'probing'
            return s
        return self._edit(edit)

    def simulate_commit(self, observed_identity):
        observed = identity(observed_identity)
        def edit(s):
            if s['phase'] != 'probing' or observed != s['candidate']: raise ValueError('health identity mismatch')
            s.update(active=observed, candidate=None, phase='idle')
            return s
        return self._edit(edit)

    def recover(self):
        # Interrupted staging/probe leaves the last committed active identity.
        # Keep the anti-downgrade floor even when a candidate fails.
        def edit(s):
            s.update(candidate=None, phase='idle')
            return s
        return self._edit(edit)
