"""Isolated HTTPS regression tests for scoped remote catalog API."""
import unittest
from test_core import uid
from test_layer1_transfer_050 import Transfer050 as Base
class Catalog(unittest.TestCase):
    script=Base.script; held=False; parent=None
    setUp=Base.setUp; tearDown=Base.tearDown; start=Base.start; stop=Base.stop; req=Base.req; pair=Base.pair; admin_req=Base.admin_req
    def phone(self,p,op,body,expected=200):return self.req('/v1/remote-files/'+op,'POST',body,token=p['token'],route='Local Wi-Fi',expected=expected)
    def listing(self,p,expected=200,**kw):return self.admin_req('/remote-files/list',dict(device=p['id'],**kw),expected)
    def test_legacy_and_paginated_media(self):
        p=self.pair();self.assertEqual(self.admin_req('/component/info')['remoteCatalogAPI'],1)
        entries=[{'id':uid(),'name':f'Photo-{i:02}.jpg','size':i,'media':'image'} for i in range(24)]
        entries.extend([{'id':uid(),'name':'Clip.MOV'},{'id':uid(),'name':'report.pdf'},{'id':uid(),'name':'not-image.jpg','media':'other'}])
        grant=self.phone(p,'publish',{'files':entries})['grant'];self.assertEqual(self.listing(p)['files'],entries)
        first=self.listing(p,query='PHOTO',kind='media',limit=20);self.assertEqual(first['total'],24);self.assertEqual(first['nextOffset'],20)
        second=self.listing(p,query='PHOTO',kind='media',limit=20,offset=20,grant=grant);self.assertIsNone(second['nextOffset']);self.assertEqual([x['id'] for x in first['files']+second['files']],[x['id'] for x in entries[:24]])
        v=self.listing(p,kind='video');self.assertEqual(v['files'][0]['name'],'Clip.MOV');self.assertEqual(v['files'][0]['media'],'video')
        self.assertEqual(self.listing(p,kind='image')['total'],24);self.assertEqual(self.listing(p,kind='media')['total'],25)
        self.listing(p,400,offset=20);self.listing(p,404,offset=20,grant=uid())
        for kw in [{'limit':21},{'limit':True},{'query':'x'*101},{'query':[]},{'kind':'audio'},{'offset':-1}]:self.listing(p,400,**kw)
    def test_consent_isolation_and_revocation(self):
        p=self.pair();q=self.pair();temp=self.pair(False);f={'id':uid(),'name':'photo.jpg','size':1024,'media':'image'}
        self.phone(temp,'publish',{'files':[f]},403)
        g=self.phone(p,'publish',{'files':[f]})['grant'];self.listing(q,404,kind='media')
        self.req('/remote-files/list','POST',{'device':p['id'],'kind':'media'},token=p['token'],expected=404)
        request=self.admin_req('/remote-files/request',{'device':p['id'],'grant':g,'file':f['id']})['request']
        self.assertEqual(self.phone(p,'inbox',{'grant':g})['request']['id'],request)
        self.phone(p,'resolve',{'grant':g,'request':request,'approve':False});self.assertEqual(self.admin_req('/status')['received'],[])
        self.phone(p,'revoke',{'grant':g});self.listing(p,404,kind='media')
        new=self.phone(p,'publish',{'files':[f]})['grant'];self.assertNotEqual(g,new);self.listing(p,404,grant=g,kind='media')
        policy=next(d['permissions'] for d in self.admin_req('/status')['devices'] if d['id']==p['id']);policy['remoteFiles']=False;self.admin_req('/device-privacy',{'device':p['id'],'permissions':policy});self.listing(p,403,kind='media')
    def test_metadata_bounds(self):
        p=self.pair();f={'id':uid(),'name':'photo.jpg'}
        for extra in [{'path':'/private'},{'size':True},{'size':-1},{'size':2**63},{'media':'audio'},{'media':{}},{'thumbnail':'abc'}]:self.phone(p,'publish',{'files':[dict(f,**extra)]},400)
        self.phone(p,'publish',{'files':[dict(f,name='../secret')]},400)
        self.phone(p,'publish',{'files':[f]*51},400)
        self.phone(p,'publish',{'files':[f]});self.stop();self.start();self.req('/v1/ping',token=p['token']);self.listing(p,404,kind='media')
del Base
if __name__=='__main__':unittest.main()
