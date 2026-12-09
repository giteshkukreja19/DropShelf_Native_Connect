import unittest
import test_core

class MultiDeviceQueueTest(unittest.TestCase):
    setUp=test_core.CoreTest.setUp; start=test_core.CoreTest.start; stop=test_core.CoreTest.stop
    tearDown=test_core.CoreTest.tearDown; req=test_core.CoreTest.req; pair=test_core.CoreTest.pair
    def test_recipient_isolation(self):
        a,b,c=self.pair(),self.pair(),self.pair()
        f=self.dir/'shared.bin'; f.write_bytes(b'private file')
        def queue(d): return self.req('/queue','POST',{'device':d['id'],'paths':[str(f)]},admin=True)
        x,y=queue(a),queue(b)
        self.assertNotEqual(x['batch'],y['batch'])
        offers=lambda d:self.req('/v1/offers',token=d['token'])['offers']
        aa,bb=offers(a),offers(b)
        self.assertEqual(len(aa),1);self.assertEqual(len(bb),1);self.assertEqual(offers(c),[])
        self.assertNotEqual(aa[0]['id'],bb[0]['id'])
        self.req('/v1/offers/'+aa[0]['id']+'/finish','POST',{'sha':aa[0]['sha']},token=b['token'],expected=404)
        self.req('/v1/offers/'+aa[0]['id']+'/finish','POST',{'sha':aa[0]['sha']},token=a['token'])
        self.assertEqual(offers(a),[]);self.assertEqual(len(offers(b)),1)
        self.stop();self.start();self.assertEqual(len(offers(b)),1);self.assertEqual(offers(c),[])
