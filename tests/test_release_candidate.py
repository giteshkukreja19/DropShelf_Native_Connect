import hashlib
import json
from pathlib import Path
import sys
import unittest
import tempfile

sys.path.insert(0, str(Path(__file__).resolve().parents[1]/'tools'))
import release

class ReleaseCandidateTests(unittest.TestCase):
    def test_version_and_frozen_payload(self):
        release.check_source()
        data={'format':1,'component':'com.boski.dropshelf.connect.engine','version':release.ENGINE,
              'uiSchema':1,'adminAPI':1,'peerProtocol':1,'stateFormat':1,
              'files':{'server.py':release.FROZEN['core/server.py'],'manifest-v1.json':release.FROZEN['integration/manifest-v1.json']}}
        self.assertEqual(hashlib.sha256(json.dumps(data,sort_keys=True,separators=(',',':')).encode()).hexdigest(),release.METADATA_SHA)
    def test_asset_hashes_detect_changes(self):
        with tempfile.TemporaryDirectory() as d:
            root=Path(d)
            for name in release.ASSETS: (root/name).write_bytes(name.encode())
            before=release.checks(root)
            (root/release.APK).write_bytes(b'modified')
            after=release.checks(root)
            self.assertNotEqual(before[release.APK],after[release.APK])
            self.assertEqual(before[release.ENGINE_ZIP],after[release.ENGINE_ZIP])
    def test_release_names(self):
        self.assertEqual(release.APK,'DropShelf-Connect-Android-1.1.0-debug.apk')
        self.assertEqual(release.DMG,'DropShelf-Connect-1.1.0.dmg')
        self.assertEqual(release.ENGINE_ZIP,'Connect-Engine-0.43.0.zip')

if __name__=='__main__': unittest.main()
