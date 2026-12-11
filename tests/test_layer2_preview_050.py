import base64,unittest
from test_core import uid
from test_layer2_catalog_050 import Catalog as Base
class Preview(unittest.TestCase):
    script=Base.script;held=False;parent=None
    setUp=Base.setUp;tearDown=Base.tearDown;start=Base.start;stop=Base.stop;req=Base.req;pair=Base.pair;admin_req=Base.admin_req;phone=Base.phone;listing=Base.listing
    def test_preview_scope_and_legacy(self):
        p=self.pair();q=self.pair();thumb=base64.b64encode(b'\xff\xd8\xff\xe0\x00\x02\xff\xd9').decode();self.assertEqual(self.admin_req('/component/info')['remotePreviewAPI'],1)
        a={'id':uid(),'name':'a.jpg','media':'image','folder':'Camera/2026','thumbnail':thumb};b={'id':uid(),'name':'b.mp4','media':'video','folder':'Camera'};c={'id':uid(),'name':'c.txt'}
        grant=self.phone(p,'publish',{'files':[a,b,c]})['grant'];old=self.listing(p);self.assertNotIn('thumbnail',old['files'][0]);self.assertNotIn('folder',old['files'][0]);self.assertNotIn('folders',old)
        modern=self.listing(p,previews=True,folder='Camera/2026');self.assertEqual(modern['files'],[a]);self.assertEqual(modern['folders'],['','Camera','Camera/2026'])
        self.assertNotIn('thumbnail',self.listing(p,kind='image')['files'][0]);self.assertEqual(self.listing(p,previews=True,folder='')['files'][0]['id'],c['id'])
        self.listing(q,404,previews=True);self.listing(p,404,previews=True,folder='unselected');self.listing(p,404,previews=True,grant=uid());self.phone(p,'revoke',{'grant':grant});self.listing(p,404,previews=True)
    def test_preview_bounds(self):
        p=self.pair();f={'id':uid(),'name':'a.jpg','media':'image'};t=base64.b64encode(b'\xff\xd8\xff\xe0\xff\xd9').decode()
        for name in ['../secret','x/../y','x//y','/a','a/','a\\b','a/b/c/d/e','a'*121]: self.phone(p,'publish',{'files':[dict(f,folder=name)]},400)
        for x in ['bad',[],base64.b64encode(b'no image').decode(),base64.b64encode(b'\xff\xd8\xff'+b'x'*8192+b'\xff\xd9').decode()]:self.phone(p,'publish',{'files':[dict(f,thumbnail=x)]},400)
        self.phone(p,'publish',{'files':[dict(f,media='other',thumbnail=t)]},400)
        self.phone(p,'publish',{'files':[dict(f,id=uid(),thumbnail=t) for i in range(13)]},400)
        self.phone(p,'publish',{'files':[f]});self.listing(p,400,previews='yes');self.listing(p,400,folder=['Camera']);self.listing(p,400,folder='..')
del Base
