import unittest
import test_core

class ReceiveOfferIsolation(unittest.TestCase):
    setUp=test_core.CoreTest.setUp; start=test_core.CoreTest.start; stop=test_core.CoreTest.stop
    tearDown=test_core.CoreTest.tearDown; req=test_core.CoreTest.req; pair=test_core.CoreTest.pair
    def test_changed_file_does_not_block_other_offers(self):
        phone=self.pair(); token=phone['token']
        bad=self.dir/'changed.bin'; good=self.dir/'good.bin'
        bad.write_bytes(b'original'); good.write_bytes(b'good file')
        self.req('/queue','POST',{'device':phone['id'],'paths':[str(bad),str(good)]},admin=True)
        offers={o['name']:o for o in self.req('/v1/offers',token=token)['offers']}
        bad.write_bytes(b'changed length')
        self.req('/v1/offers/'+offers[bad.name]['id'],token=token,expected=409)
        path='/v1/offers/'+offers[good.name]['id']
        self.assertEqual(self.req(path,token=token),b'good file')
        self.req(path+'/finish','POST',{'sha':offers[good.name]['sha']},token=token)
        self.assertEqual([o['id'] for o in self.req('/v1/offers',token=token)['offers']],[offers[bad.name]['id']])
        self.assertEqual(bad.read_bytes(),b'changed length')
