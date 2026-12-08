import hmac, re, hashlib, http.client, json, os, pathlib, secrets, socket, ssl, subprocess, sys, tempfile, time, unittest, uuid
ROOT=pathlib.Path(__file__).resolve().parents[1]

def uid(): return uuid.uuid4().hex
class CoreTest(unittest.TestCase):
    def setUp(self):
        self.tmp=tempfile.TemporaryDirectory(); self.dir=pathlib.Path(self.tmp.name); self.state=self.dir/'data'; self.ready=self.dir/'ready.json'; self.admin=secrets.token_urlsafe(32); self.start()
    def start(self):
        self.ready.unlink(missing_ok=True)
        self.proc=subprocess.Popen([sys.executable,str(ROOT/'core/server.py'),'--state',str(self.state),'--ready',str(self.ready),'--port','0'],env={**os.environ,'DROPSHELF_ADMIN_TOKEN':self.admin},stdout=subprocess.DEVNULL,stderr=subprocess.PIPE)
        for _ in range(150):
            if self.ready.exists():break
            if self.proc.poll() is not None: self.fail(self.proc.stderr.read().decode())
            time.sleep(.03)
        else: self.fail('core start timeout')
        self.info=json.loads(self.ready.read_text()); self.context=ssl.create_default_context(cafile=str(self.state/'cert.pem')); self.context.check_hostname=False
        self.assertEqual(hashlib.sha256(ssl.PEM_cert_to_DER_cert((self.state/'cert.pem').read_text())).hexdigest(),self.info['pin'])
    def stop(self):
        self.proc.terminate(); self.proc.wait(timeout=5); self.proc.stderr.close()
    def tearDown(self):
        if self.proc.poll() is None: self.stop()
        self.tmp.cleanup()
    def req(self,path,method='GET',obj=None,token=None,admin=False,expected=200,raw=None,route=None):
        c=http.client.HTTPConnection('127.0.0.1',self.info['adminPort'],timeout=10) if admin else http.client.HTTPSConnection('127.0.0.1',self.info['peerPort'],context=self.context,timeout=10)
        body=raw if raw is not None else (json.dumps(obj).encode() if obj is not None else None)
        headers={}; auth=self.admin if admin and token is None else token
        if auth:headers['Authorization']='Bearer '+auth
        if route:headers['X-DS-Route']=route
        if body is not None:headers['Content-Type']='application/octet-stream' if raw is not None else 'application/json'
        try:
            c.request(method,path,body,headers); r=c.getresponse(); b=r.read(); self.assertEqual(r.status,expected,b)
            return json.loads(b) if r.getheader('Content-Type')=='application/json' else b
        finally:c.close()
    def pair(self,permanent=True):
        code=self.req('/invite','POST',{'host':'127.0.0.1','permanent':permanent},admin=True)['code']; secret=code.split('invite=')[1].split('&')[0]
        result=self.req('/v1/pair','POST',{'invite':secret,'name':'Test Android'}); self.req('/v1/pair','POST',{'invite':secret},expected=403); self.assertTrue(self.req('/v1/claim','POST',{'request':result['request']})['pending']); pending=self.req('/status',admin=True)['pairings']; self.assertEqual(pending[0]['pin'],result['pin']); self.req('/approve','POST',{'request':result['request'],'approve':True},admin=True); claim=self.req('/v1/claim','POST',{'request':result['request']}); self.req('/v1/claim','POST',{'request':result['request']},expected=403); return claim
    def test_shared_engine_attachment_and_lock(self):
        desc=self.state/'shared-engine.json'; d=json.loads(desc.read_text())
        self.assertEqual(desc.stat().st_mode & 0o777,0o600)
        self.assertEqual(d['adminPort'],self.info['adminPort']); self.assertEqual(d['token'],self.admin)
        self.assertNotIn('token',self.info)
        a,b=uid(),uid(); lease=lambda client: {'client':client,'pid':os.getpid()}
        self.req('/client/lease','POST',lease(a),admin=True,token='wrong',expected=401)
        self.assertTrue(self.req('/client/lease','POST',lease(a),admin=True)['primary'])
        self.assertFalse(self.req('/client/lease','POST',lease(b),admin=True)['primary'])
        phone=self.pair(); self.req('/client/lease','POST',lease(b),token=phone['token'],expected=404)
        rival=subprocess.run([sys.executable,str(ROOT/'core/server.py'),'--state',str(self.state),'--ready',str(self.dir/'rival.json'),'--port','0'],env={**os.environ,'DROPSHELF_ADMIN_TOKEN':'another-token'},capture_output=True,timeout=5)
        self.assertNotEqual(rival.returncode,0); self.assertEqual(json.loads(desc.read_text()),d)
        self.assertTrue(self.req('/v1/ping',token=phone['token'])['ok'])
        self.stop(); self.assertFalse(desc.exists())
        self.start(); self.assertTrue(self.req('/v1/ping',token=phone['token'])['ok'])

    def test_component_manifest_and_action_boundary(self):
        info=self.req('/component/info',admin=True); self.assertEqual(info['engineVersion'],'0.42.0'); self.assertEqual(info['uiSchema'],1)
        manifest=self.req('/ui/manifest',admin=True); self.assertEqual(manifest['engineVersion'],info['engineVersion'])
        self.assertEqual(manifest,json.loads((ROOT/'integration/manifest-v1.json').read_text()))
        self.req('/ui/manifest',admin=True,token='wrong',expected=401)
        phone=self.pair(); self.req('/ui/manifest',token=phone['token'],expected=404)
        self.req('/ui/action','POST',{'schema':1,'action':'engine.clearHistory'},token=phone['token'],expected=404)
        self.req('/ui/action','POST',{'schema':True,'action':'engine.clearHistory'},admin=True,expected=400)
        self.req('/ui/action','POST',{'schema':1,'action':'engine.clearHistory','paths':['/tmp/file']},admin=True,expected=400)
        self.req('/ui/action','POST',{'schema':1,'action':'/revoke'},admin=True,expected=404)
        self.assertEqual(self.req('/ui/action','POST',{'schema':1,'action':'engine.clearHistory'},admin=True),{'removed':0})
        self.assertTrue(self.req('/v1/ping',token=phone['token'])['ok'])
    def test_dynamic_health_action(self):
        phone=self.pair()
        before=self.req('/status',admin=True)
        body={'schema':1,'action':'engine.checkHealth'}
        m=self.req('/ui/manifest',admin=True)
        controls=[c for section in m['sections'] for c in section['controls']]
        self.assertEqual([c['id'] for c in controls if c.get('action')==body['action']],['engineHealth'])
        self.req('/ui/action','POST',body,admin=True,token='wrong',expected=401)
        self.req('/ui/action','POST',body,token=phone['token'],expected=404)
        self.req('/ui/action','POST',{**body,'path':'/tmp/file'},admin=True,expected=400)
        info=self.req('/component/info',admin=True)
        self.assertEqual(self.req('/ui/action','POST',body,admin=True),{'ok':True,**info})
        after=self.req('/status',admin=True)
        self.assertEqual(before['historyRevision'],after['historyRevision'])
        self.assertTrue(self.req('/v1/ping',token=phone['token'])['ok'])
    def test_revision_status_and_owner_offer_index(self):
        a=self.pair(); b=self.pair(); token=a['token']; other=b['token']
        first=self.req('/status',admin=True); revision=first['historyRevision']
        small=self.req('/status?history='+revision,admin=True)
        self.assertNotIn('received',small); self.assertNotIn('offers',small)
        self.assertEqual(small['historyRevision'],revision)
        self.assertEqual(self.req('/v1/offers',token=token)['offers'],[])
        source=self.dir/'indexed.bin'; source.write_bytes(b'abc')
        self.req('/queue','POST',{'device':a['id'],'paths':[str(source)]},admin=True)
        offered=self.req('/v1/offers',token=token)['offers'];self.assertEqual(len(offered),1)
        self.assertEqual(self.req('/v1/offers',token=other)['offers'],[])
        second=self.req('/status?history='+revision,admin=True);self.assertNotEqual(second['historyRevision'],revision);self.assertEqual(len(second['offers']),1)
        self.req('/v1/offers/'+offered[0]['id']+'/finish','POST',{'sha':offered[0]['sha']},token=token)
        self.assertEqual(self.req('/v1/offers',token=token)['offers'],[])
        third=self.req('/status?history='+second['historyRevision'],admin=True);self.assertTrue(third['offers'][0]['done'])
        ident=uid(); m={'id':ident,'batch':uid(),'name':'pending.bin','size':3,'sha':hashlib.sha256(b'abc').hexdigest()}
        self.req('/v1/uploads','POST',m,token=token); full=self.req('/status',admin=True);rev=full['historyRevision']
        self.assertEqual(full['pending'][0]['offset'],0)
        self.req('/v1/uploads/'+ident+'?offset=0','PUT',token=token,raw=b'abc')
        delta=self.req('/status?history='+rev,admin=True);self.assertNotIn('received',delta);self.assertEqual(delta['pending'][0]['offset'],3)
        self.req('/v1/uploads/'+ident+'/finish','POST',{},token=token)
        done=self.req('/status?history='+rev,admin=True);self.assertEqual(done['pending'],[]);self.assertEqual(done['received'][0]['id'],ident)
        self.stop();self.start(); restarted=self.req('/status?history='+done['historyRevision'],admin=True);self.assertIn('received',restarted)

    def test_connection_pause_resume_preserves_queue_and_active_file(self):
        a=self.pair(); b=self.pair(); token=a['token']; source=self.dir/'pause.bin'; source.write_bytes(b'abcdef')
        self.req('/queue','POST',{'device':a['id'],'paths':[str(source)]},admin=True)
        offer=self.req('/v1/offers',token=token)['offers'][0]
        path='/v1/offers/'+offer['id']
        self.req('/clipboard-send','POST',{'device':a['id'],'text':'test clipboard'},admin=True)
        self.req('/connection-policy','POST',{'paused':True,'windowOpen':False},token=token,expected=404)
        self.req('/connection-policy','POST',{'paused':True,'windowOpen':False},admin=True)
        beat=self.req('/v1/ping?heartbeat=1&phonePaused=0',token=token)
        self.assertTrue(beat['macPaused']);self.assertFalse(beat['windowOpen'])
        self.assertEqual(self.req('/v1/offers',token=token)['offers'],[])
        self.assertEqual(self.req(path+'?offset=0',token=token),b'abcdef')
        self.req('/queue','POST',{'device':a['id'],'paths':[str(source)]},admin=True,expected=409)
        self.req('/clipboard-send','POST',{'device':a['id'],'text':'test clipboard'},admin=True,expected=409)
        self.req('/connection-policy','POST',{'paused':False,'windowOpen':True},admin=True)
        self.assertEqual(self.req('/v1/offers',token=token)['offers'][0]['id'],offer['id'])
        self.req('/v1/ping?heartbeat=1&phonePaused=1',token=token)
        status=self.req('/status',admin=True)
        self.assertTrue(next(d for d in status['devices'] if d['id']==a['id'])['paused'])
        self.assertFalse(next(d for d in status['devices'] if d['id']==b['id'])['paused'])
        self.assertEqual(self.req('/v1/offers',token=token)['offers'],[])
        self.req('/v1/ping?heartbeat=1&phonePaused=0',token=token)
        self.assertEqual(self.req('/v1/offers',token=token)['offers'][0]['id'],offer['id'])
        self.req(path+'/finish','POST',{'sha':offer['sha']},token)
        self.assertEqual(self.req('/v1/offers',token=token)['offers'],[])
        self.assertEqual(self.req('/clipboard-receive','POST',{'device':a['id']},admin=True),{})
    def test_hide_history_preserves_files_and_retry_receipts(self):
        p=self.pair(); token=p['token']; batch=uid(); manifests=[]
        for i in range(3):
            payload=bytes([i]); m={'id':uid(),'batch':batch,'name':f'history-{i}.bin','size':1,'sha':hashlib.sha256(payload).hexdigest()}; manifests.append(m)
            self.req('/v1/uploads','POST',m,token); path='/v1/uploads/'+m['id']; self.req(path+'?offset=0','PUT',token=token,raw=payload)
            if i<2: self.req(path+'/finish','POST',{},token)
        before=self.req('/status',admin=True); self.assertEqual(len(before['received']),2); self.assertEqual(len(before['pending']),1)
        self.req('/history-hide','POST',{'mode':'all'},token=token,expected=404)
        self.req('/history-hide','POST',{'mode':'all'},admin=True,token='wrong',expected=401)
        self.req('/history-hide','POST',{'mode':'selected','ids':['bad']},admin=True,expected=400)
        self.assertEqual(self.req('/history-hide','POST',{'mode':'selected','ids':[manifests[0]['id'],manifests[2]['id']]},admin=True),{'removed':1})
        self.assertEqual(len(self.req('/status',admin=True)['received']),1)
        self.assertEqual(self.req('/history-hide','POST',{'mode':'all'},admin=True),{'removed':1})
        self.assertEqual(self.req('/history-hide','POST',{'mode':'all'},admin=True),{'removed':0})
        self.stop(); self.start(); after=self.req('/status',admin=True)
        self.assertEqual(after['received'],[]); self.assertEqual(len(after['pending']),1)
        for item in before['received']: self.assertTrue(pathlib.Path(item['path']).is_file())
        for m in manifests[:2]:
            self.assertTrue(self.req('/v1/uploads','POST',m,token)['done'])
            self.assertTrue(self.req('/v1/uploads/'+m['id']+'/finish','POST',{},token)['done'])
        self.req('/v1/uploads/'+manifests[2]['id']+'/finish','POST',{},token)
        self.assertEqual([x['id'] for x in self.req('/status',admin=True)['received']],[manifests[2]['id']])
    def test_stalled_upload_hide_and_resume(self):
        a=self.pair(); token=a['token']; data=b'abcdef'; ident=uid(); path='/v1/uploads/'+ident
        manifest={'id':ident,'batch':uid(),'name':'stalled.bin','size':len(data),'sha':hashlib.sha256(data).hexdigest()}
        self.req('/v1/uploads','POST',manifest,token); self.req(path+'?offset=0','PUT',token=token,raw=data[:3])
        item=self.req('/status',admin=True)['pending'][0]; self.assertEqual(item['offset'],3); self.assertFalse(item['stalled'])
        self.req('/pending-dismiss','POST',{'id':ident},admin=True,expected=409)
        self.req('/pending-dismiss','POST',{'id':ident},token=token,expected=404)
        self.stop(); statepath=self.state/'state.json'; state=json.loads(statepath.read_text()); old=time.time()-180; state['uploads'][ident]['created']=old; statepath.write_text(json.dumps(state)); part=self.state/'Partial'/(ident+'.part'); os.utime(part,(old,old)); self.start()
        self.assertTrue(self.req('/status',admin=True)['pending'][0]['stalled'])
        self.req('/pending-dismiss','POST',{'id':ident},admin=True,token='wrong',expected=401)
        self.assertEqual(self.req('/pending-dismiss','POST',{'id':ident},admin=True),{'ok':True}); self.assertEqual(self.req('/status',admin=True)['pending'],[]); self.assertEqual(part.read_bytes(),data[:3])
        self.stop(); self.start(); self.assertEqual(self.req('/status',admin=True)['pending'],[])
        self.assertEqual(self.req(path,token=token)['offset'],3); self.assertFalse(self.req('/status',admin=True)['pending'][0]['stalled'])
        self.req(path+'?offset=3','PUT',token=token,raw=data[3:]); self.req(path+'/finish','POST',{},token)
        status=self.req('/status',admin=True); self.assertEqual(status['pending'],[]); self.assertEqual(pathlib.Path(status['received'][0]['path']).read_bytes(),data)
        self.req('/pending-dismiss','POST',{'id':ident},admin=True,expected=409)
    def test_clear_log_resets_writer_offset(self):
        log=self.dir/'test.log'
        code="import sys; sys.path.insert(0,sys.argv[1]); from server import log,clear_log; from pathlib import Path; log('old message'); clear_log(Path(sys.argv[2])); log('new message')"
        with log.open('wb') as f:
            subprocess.run([sys.executable,'-c',code,str(ROOT/'core'),str(log)],stdout=f,stderr=f,check=True)
        self.assertIn(b'new message',log.read_bytes()); self.assertNotIn(b'old message',log.read_bytes()); self.assertNotIn(b'\0',log.read_bytes())
        self.req('/logs-clear','POST',{},admin=True,token='wrong',expected=401)
    def test_volatile_clipboard_channel(self):
        a=self.pair(); b=self.pair(); temporary=self.pair(False)
        def peer(p, method='GET', obj=None, route='Direct Wi-Fi', expected=200):
            conn=http.client.HTTPSConnection('127.0.0.1',self.info['peerPort'],context=self.context,timeout=5)
            try:
                headers={'Authorization':'Bearer '+p['token'],'X-DS-Route':route}
                if obj is not None: headers['Content-Type']='application/json'
                conn.request(method,'/v1/clipboard',None if obj is None else json.dumps(obj),headers=headers)
                r=conn.getresponse(); data=r.read();self.assertEqual(r.status,expected,data);return json.loads(data)
            finally:conn.close()
        send=lambda who,text:self.req('/clipboard-send','POST',{'device':who['id'],'text':text},admin=True)
        take=lambda who:self.req('/clipboard-receive','POST',{'device':who['id']},admin=True)
        send(a,'old clipboard');send(a,'new clipboard – unicode');self.assertEqual(peer(b),{})
        self.assertEqual(peer(a)['text'],'new clipboard – unicode');self.assertEqual(peer(a),{})
        peer(a,'POST',{'text':'phone clipboard'});self.assertEqual(take(b),{});self.assertEqual(take(a)['text'],'phone clipboard');self.assertEqual(take(a),{})
        peer(temporary,expected=403);peer(a,'POST',{'text':'secret'},route='Private VPN',expected=403)
        peer(a,'POST',{'text':'123456'},expected=400);peer(a,'POST',{'text':'ABCD-EFGH-IJKL'},expected=400)
        peer(a,'POST',{'text':'x'*(256*1024+1)},expected=400)
        send(a,'volatile secret');peer(a,'POST',{'text':'volatile return'});self.assertNotIn('volatile',(self.state/'state.json').read_text());self.assertFalse((self.state/'OutgoingText').exists())
        self.stop();self.start();self.assertEqual(peer(a),{});self.assertEqual(take(a),{})
        send(a,'discard on revoke');self.req('/revoke','POST',{'device':a['id']},admin=True);peer(a,expected=401)
        self.req('/clipboard-receive','POST',{'device':a['id']},admin=True,expected=403)
    def test_clipboard_acknowledged_delivery(self):
        a=self.pair(); b=self.pair()
        def put(text):
            c=http.client.HTTPSConnection('127.0.0.1',self.info['peerPort'],context=self.context,timeout=5)
            try:
                c.request('POST','/v1/clipboard',json.dumps({'text':text}),{'Authorization':'Bearer '+a['token'],'X-DS-Route':'Local Wi-Fi','Content-Type':'application/json'})
                response=c.getresponse(); self.assertEqual(response.status,200); response.read()
            finally:c.close()
        def read(who,**extra): return self.req('/clipboard-read','POST',{'device':who['id'],**extra},admin=True)
        put('first clipboard'); first=read(a); self.assertEqual(first['text'],'first clipboard'); self.assertEqual(read(a),first); self.assertEqual(read(b),{})
        put('new clipboard'); new=read(a); self.assertNotEqual(first['id'],new['id']); read(a,ack=first['id']); self.assertEqual(read(a),new)
        read(a,ack=new['id']); self.assertEqual(read(a),{})
        put('revoke clipboard'); self.req('/revoke','POST',{'device':a['id']},admin=True); self.req('/clipboard-read','POST',{'device':a['id']},admin=True,expected=403)
    def test_clipboard_expiry(self):
        import importlib.util
        spec=importlib.util.spec_from_file_location('ds25core',ROOT/'core/server.py'); m=importlib.util.module_from_spec(spec);spec.loader.exec_module(m)
        with tempfile.TemporaryDirectory() as tmp:
            c=m.Core(tmp); key=uid(); c.state['devices'][key]={'permanent':True}
            c.clipboard_put(key,{'text':'expires'},'to_mac');c.clipboard['to_mac'][key]['expires']=time.monotonic()-1
            self.assertEqual(c.clipboard_take(key,'to_mac'),{})
    def test_direct_join_handoff(self):
        p=self.pair(); temporary=self.pair(False)
        body={'ssid':'AndroidShare_Test','password':'test-only-secret','mode':'hotspot'}
        def offer(token, body, route='Local Wi-Fi', expected=200):
            c=http.client.HTTPSConnection('127.0.0.1',self.info['peerPort'],context=self.context,timeout=5)
            try:
                c.request('POST','/v1/direct-offer',json.dumps(body),headers={'Authorization':'Bearer '+token,'X-DS-Route':route,'Content-Type':'application/json'})
                r=c.getresponse(); data=r.read();self.assertEqual(r.status,expected,data)
            finally:c.close()
        offer('invalid',body,expected=401)
        offer(temporary['token'],body,expected=403)
        offer(p['token'],body,'Private VPN',403)
        offer(p['token'],dict(body,password='short'),expected=400)
        offer(p['token'],body)
        status=self.req('/status',admin=True); j=status['directJoin'];self.assertEqual(j['device'],p['id']);self.assertNotIn('password',j)
        self.assertNotIn(body['password'],(self.state/'state.json').read_text())
        data=b'abc'; uid_=uid(); manifest={'id':uid_,'batch':uid_,'name':'active.bin','size':len(data),'sha':hashlib.sha256(data).hexdigest()}
        self.req('/v1/uploads','POST',manifest,token=p['token'])
        self.req('/direct-join','POST',{'id':j['id']},admin=True,expected=409)
        self.req('/v1/uploads/'+uid_+'?offset=0','PUT',token=p['token'],raw=data)
        self.req('/v1/uploads/'+uid_+'/finish','POST',{},token=p['token'])
        self.req('/direct-join','POST',{'id':j['id']},token=p['token'],admin=True,expected=401)
        self.assertEqual(self.req('/direct-join','POST',{'id':j['id']},admin=True)['password'],body['password'])
        self.req('/direct-join','POST',{'id':j['id']},admin=True,expected=404)
        offer(p['token'],body);self.req('/revoke','POST',{'device':p['id']},admin=True)
        self.assertIsNone(self.req('/status',admin=True)['directJoin'])
    def test_coordinated_return(self):
        phone=self.pair(); other=self.pair(); temporary=self.pair(False)
        t=phone['token']; owner=phone['id']
        self.req('/direct-return','POST',{'device':temporary['id']},admin=True,expected=403)
        self.req('/direct-return','POST',{'device':owner},admin=True,expected=409)
        self.req('/v1/ping?heartbeat=1',token=t,route='Direct Wi-Fi')
        data=b'abc'; u=uid(); m={'id':u,'batch':u,'name':'pending.bin','size':len(data),'sha':hashlib.sha256(data).hexdigest()}
        self.req('/v1/uploads','POST',m,token=t)
        self.req('/direct-return','POST',{'device':owner},admin=True,expected=409)
        self.req('/v1/uploads/'+u+'?offset=0','PUT',token=t,raw=data)
        self.req('/v1/uploads/'+u+'/finish','POST',{},token=t)
        receipt=self.req('/direct-return','POST',{'device':owner},admin=True)
        self.assertEqual(self.req('/direct-return','POST',{'device':owner},admin=True),receipt)
        self.assertIsNone(self.req('/v1/ping?heartbeat=1',token=other['token'],route='Direct Wi-Fi')['directReturn'])
        self.assertIsNone(self.req('/v1/ping?heartbeat=1',token=t,route='Local Wi-Fi')['directReturn'])
        self.assertEqual(self.req('/v1/ping?heartbeat=1',token=t,route='Direct Wi-Fi')['directReturn'],receipt['id'])
        self.req('/v1/direct-return','POST',receipt,token=other['token'],route='Direct Wi-Fi',expected=404)
        self.req('/v1/direct-return','POST',receipt,token=t,route='Local Wi-Fi',expected=403)
        u=uid(); m['id']=u; m['batch']=u; self.req('/v1/uploads','POST',m,token=t)
        self.req('/v1/direct-return','POST',receipt,token=t,route='Direct Wi-Fi',expected=409)
        self.req('/v1/uploads/'+u+'?offset=0','PUT',token=t,raw=data)
        self.req('/v1/uploads/'+u+'/finish','POST',{},token=t)
        self.assertTrue(self.req('/v1/direct-return','POST',receipt,token=t,route='Direct Wi-Fi')['ok'])
        self.assertTrue(self.req('/status',admin=True)['directReturn']['ack'])
        self.assertIsNone(self.req('/v1/ping?heartbeat=1',token=t,route='Direct Wi-Fi')['directReturn'])
        self.req('/revoke','POST',{'device':owner},admin=True)
        self.assertIsNone(self.req('/status',admin=True)['directReturn'])
    def test_bidirectional_revocation_preserves_data_and_isolation(self):
        a=self.pair(); b=self.pair(); t=a['token']; other=b['token']; key=a['id']
        src=self.dir/'keep-original.bin'; src.write_bytes(b'original')
        self.req('/queue','POST',{'device':key,'paths':[str(src)]},admin=True)
        self.req('/queue','POST',{'device':b['id'],'paths':[str(src)]},admin=True)
        # A completed file stays visible; an incomplete one is hidden but retained.
        def upload(data,done):
            ident=uid(); path='/v1/uploads/'+ident
            self.req('/v1/uploads','POST',{'id':ident,'batch':uid(),'name':ident+'.bin','size':len(data),'sha':hashlib.sha256(data).hexdigest()},token=t)
            self.req(path+'?offset=0','PUT',token=t,raw=data if done else data[:2])
            if done:self.req(path+'/finish','POST',{},token=t)
            return ident
        finished=upload(b'finished',True); partial=upload(b'partial',False)
        self.req('/clipboard-send','POST',{'device':key,'text':'private text'},admin=True)
        self.req('/v1/unpair','POST',{'device':key},expected=401)
        self.req('/v1/ping',token=t)
        # Caller cannot revoke a different identity, even with a supplied ID.
        self.req('/v1/unpair','POST',{'device':b['id']},token=t)
        self.req('/v1/ping',token=t,expected=401)
        self.req('/v1/offers',token=t,expected=401)
        self.req('/v1/clipboard',token=t,expected=401,route='Local Wi-Fi')
        self.req('/v1/uploads/'+partial+'?offset=2','PUT',token=t,raw=b'rtial',expected=401)
        self.req('/v1/ping',token=other)
        status=self.req('/status',admin=True)
        self.assertEqual([d['id'] for d in status['devices']],[b['id']])
        self.assertEqual([v['id'] for v in status['received']],[finished])
        self.assertEqual(status['pending'],[])
        self.assertEqual([v['owner'] for v in status['offers']],[b['id']])
        self.assertEqual((self.state/'Partial'/(partial+'.part')).read_bytes(),b'pa')
        self.assertEqual(src.read_bytes(),b'original')
        self.assertTrue(list((self.state/'Received'/'Files').glob('*.bin')))
        self.assertEqual(self.req('/clipboard-receive','POST',{'device':b['id']},admin=True),{})
        self.stop();self.start()
        self.req('/v1/ping',token=t,expected=401)
        self.req('/v1/ping',token=other)
        self.req('/revoke','POST',{'device':b['id']},admin=True)
        self.req('/v1/ping',token=other,expected=401)
        self.assertEqual(self.req('/status',admin=True)['offers'],[])
        fresh=self.pair();self.req('/v1/ping',token=fresh['token']);self.req('/v1/ping',token=t,expected=401)

    def test_revoked_queue_does_not_block_remaining_direct_device(self):
        a=self.pair(); b=self.pair(); f=self.dir/'queued.bin';f.write_bytes(b'keep')
        self.req('/queue','POST',{'device':a['id'],'paths':[str(f)]},admin=True)
        self.req('/v1/ping?heartbeat=1',token=b['token'],route='Direct Wi-Fi')
        self.req('/direct-return','POST',{'device':b['id']},admin=True,expected=409)
        self.req('/revoke','POST',{'device':a['id']},admin=True)
        self.assertTrue(self.req('/direct-return','POST',{'device':b['id']},admin=True)['id'])
        self.assertEqual(f.read_bytes(),b'keep')

    def test_persistent_tls_and_revoke(self):
        p=self.pair(); token=p['token']; headers={'Authorization':'Bearer '+token}
        c=http.client.HTTPSConnection('127.0.0.1',self.info['peerPort'],context=self.context,timeout=5)
        try:
            c.request('GET','/v1/ping?heartbeat=1',headers=headers); r=c.getresponse(); data=json.loads(r.read()); self.assertEqual(r.status,200); self.assertEqual(r.version,11); self.assertFalse(r.will_close); self.assertIn(data['tls'],('TLSv1.2','TLSv1.3')); sock=c.sock
            for _ in range(8):
                c.request('GET','/v1/offers',headers=headers); r=c.getresponse(); r.read(); self.assertEqual(r.status,200); self.assertIs(c.sock,sock)
            payload=b'abc'; m={'id':uid(),'batch':uid(),'name':'persistent.bin','size':len(payload),'sha':hashlib.sha256(payload).hexdigest()}; path='/v1/uploads/'+m['id']
            for method,target,body in [('POST','/v1/uploads',json.dumps(m).encode()),('PUT',path+'?offset=0',payload),('POST',path+'/finish',b'{}'),('GET',path,None)]:
                c.request(method,target,body=body,headers=headers); r=c.getresponse(); r.read(); self.assertEqual(r.status,200); self.assertIs(c.sock,sock)
            self.req('/revoke','POST',{'device':p['id']},admin=True); c.request('GET','/v1/ping',headers=headers); r=c.getresponse(); r.read(); self.assertEqual(r.status,401); self.assertTrue(r.will_close)
        finally:c.close()
    def test_heartbeat_expires(self):
        p=self.pair(); token=p['token']; self.req('/v1/ping?heartbeat=1',token=token)
        self.assertTrue(self.req('/status',admin=True)['devices'][0]['online']); time.sleep(15.2)
        dev=self.req('/status',admin=True)['devices'][0]; self.assertFalse(dev['online']); self.assertTrue(dev['permanent'])
        self.req('/v1/ping?heartbeat=1',token=token); self.assertTrue(self.req('/status',admin=True)['devices'][0]['online'])
    def test_heartbeat_during_file_lock(self):
        import importlib.util, threading
        spec=importlib.util.spec_from_file_location('ds18core',ROOT/'core/server.py'); module=importlib.util.module_from_spec(spec);spec.loader.exec_module(module)
        with tempfile.TemporaryDirectory() as tmp:
            core=module.Core(tmp); token=secrets.token_urlsafe(32); key=uid()
            core.state['devices'][key]={'name':'Test','hash':hashlib.sha256(token.encode()).hexdigest(),'permanent':True}
            tls=ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER);tls.load_cert_chain(str(core.cert),str(core.key));server=module.Server(('127.0.0.1',0),core,tls=tls)
            ctx=ssl.create_default_context(cafile=str(core.cert));ctx.check_hostname=False
            thread=threading.Thread(target=server.serve_forever,daemon=True);thread.start()
            try:
                # Simulate hashing or disk I/O holding the file-state lock.
                with core.lock:
                    c=http.client.HTTPSConnection('127.0.0.1',server.server_port,timeout=2,context=ctx)
                    try:
                        c.request('GET','/v1/ping?heartbeat=1',headers={'Authorization':'Bearer '+token});r=c.getresponse();r.read();self.assertEqual(r.status,200)
                    finally:c.close()
                self.assertIn(key,core.heartbeat_peers)
            finally:server.shutdown();server.server_close();thread.join(timeout=2)

    def test_bad_http_framing_closes_socket(self):
        p=self.pair(); token=p['token']
        for extra in ('Content-Length: 1\r\n','Content-Length: 0\r\nContent-Length: 0\r\n','Transfer-Encoding: chunked\r\n'):
            with self.context.wrap_socket(socket.create_connection(('127.0.0.1',self.info['peerPort'])),server_hostname='127.0.0.1') as conn:
                conn.settimeout(3); conn.sendall(('GET /v1/ping HTTP/1.1\r\nHost: localhost\r\nAuthorization: Bearer '+token+'\r\n'+extra+'\r\n').encode()); response=b''
                while True:
                    chunk=conn.recv(65536)
                    if not chunk:break
                    response+=chunk
                self.assertIn(b'400',response.split(b'\r\n')[0]); self.assertIn(b'Connection: close',response)
    def test_opaque_pairing_and_route_probe(self):
        code=self.req('/invite','POST',{'opaque':True,'permanent':True},admin=True)['code']
        self.assertRegex(code,r'^[A-Z2-7]{4}(-[A-Z2-7]{4}){2}$'); secret=code.replace('-','')
        self.assertNotIn(self.info['pin'],code); self.assertNotIn('127.0.0.1',code)
        self.req('/v1/pair','POST',{'invite':'A'*24},expected=403)
        result=self.req('/v1/pair','POST',{'invite':secret,'name':'Opaque test'}); self.req('/v1/pair','POST',{'invite':secret},expected=403)
        self.assertTrue(self.req('/v1/claim','POST',{'request':result['request']})['pending'])
        self.req('/approve','POST',{'request':result['request'],'approve':True},admin=True)
        claim=self.req('/v1/claim','POST',{'request':result['request']}); token=claim['token']
        self.req('/v1/probe',expected=401)
        self.assertEqual(len(self.req('/v1/probe',token=token)),8*1024*1024)
        self.assertEqual(self.req('/v1/probe','PUT',token=token,raw=b'x'*(8*1024*1024))['bytes'],8*1024*1024)
        c=http.client.HTTPSConnection('127.0.0.1',self.info['peerPort'],context=self.context,timeout=5)
        try:
            c.request('GET','/v1/ping?heartbeat=1',headers={'Authorization':'Bearer '+token,'X-DS-Route':'Local Wi-Fi'}); response=c.getresponse();self.assertEqual(response.status,200);response.read()
        finally:c.close()
        self.assertEqual(self.req('/status',admin=True)['devices'][0]['route'],'Local Wi-Fi')
    def test_direct_discovery_policy_and_probe(self):
        import importlib.util
        spec=importlib.util.spec_from_file_location('ds17core',ROOT/'core/server.py');module=importlib.util.module_from_spec(spec);spec.loader.exec_module(module)
        service=self.info['service']; query=('DS17|'+service+'|'+'a'*32).encode()
        self.assertEqual(module.discovery_response(query,'192.168.43.20',service),query)
        self.assertIsNone(module.discovery_response(query,'8.8.8.8',service))
        self.assertIsNone(module.discovery_response(query+b'x','192.168.43.20',service))
        self.assertIsNone(module.discovery_response(query,'192.168.43.20','other'))
        p=self.pair(); self.assertEqual(len(self.req('/v1/probe?length=4194304',token=p['token'])),4194304)
        self.req('/v1/probe?length=999999999',token=p['token'],expected=400)
        c=http.client.HTTPSConnection('127.0.0.1',self.info['peerPort'],context=self.context,timeout=5)
        try:
            c.request('GET','/v1/ping?heartbeat=1',headers={'Authorization':'Bearer '+p['token'],'X-DS-Route':'Direct Wi-Fi'}); r=c.getresponse();self.assertEqual(r.status,200);r.read()
        finally:c.close()
        self.assertEqual(self.req('/status',admin=True)['devices'][0]['route'],'Direct Wi-Fi')
    def test_pair_advertisement_proof(self):
        import importlib.util
        from unittest.mock import patch
        spec=importlib.util.spec_from_file_location('ds16core',ROOT/'core/server.py');module=importlib.util.module_from_spec(spec);spec.loader.exec_module(module)
        with tempfile.TemporaryDirectory() as tmp:
            core=module.Core(tmp);core.port=43831
            with patch.object(module.shutil,'which',return_value='/usr/bin/dns-sd'),patch.object(module.subprocess,'Popen') as spawn:
                code=core.invite({'opaque':True,'permanent':True})['code'];secret=code.replace('-','');args=spawn.call_args.args[0]
                name='DS-'+hashlib.sha256(secret.encode('ascii')).hexdigest()[:32]
                proof=hmac.new(secret.encode('ascii'),('DS16|'+core.pin+'|'+core.service).encode('ascii'),hashlib.sha256).hexdigest()
                self.assertIn(name,args);self.assertIn('proof='+proof,args);self.assertNotIn(secret,' '.join(args));core.stop_pair_ad()
    def test_broadcast_pairing_proof_and_expiry(self):
        import importlib.util
        spec=importlib.util.spec_from_file_location('ds21core',ROOT/'core/server.py');module=importlib.util.module_from_spec(spec);spec.loader.exec_module(module)
        with tempfile.TemporaryDirectory() as tmp:
            core=module.Core(tmp);core.port=43831
            secret='ABCD2345EFGH';core.invites[secret]=(True,time.time()+120)
            tag=hashlib.sha256(secret.encode()).hexdigest()[:32];nonce='a'*32
            query=f'DS21PAIR|{tag}|{nonce}'.encode()
            reply=module.pairing_discovery_response(query,'192.168.1.25',core)
            self.assertIsNotNone(reply);data,proof=reply.rsplit(b'|',1)
            self.assertEqual(data,query+b'|'+core.pin.encode()+b'|'+core.service.encode())
            self.assertEqual(proof,hmac.new(secret.encode(),data,hashlib.sha256).hexdigest().encode())
            self.assertNotIn(secret.encode(),reply)
            self.assertIsNone(module.pairing_discovery_response(query,'8.8.8.8',core))
            self.assertIsNone(module.pairing_discovery_response(query.replace(tag.encode(),b'0'*32),'192.168.1.25',core))
            core.invites[secret]=(True,time.time()-1)
            self.assertIsNone(module.pairing_discovery_response(query,'192.168.1.25',core))
    def test_finish_does_not_block_core_status(self):
        import importlib.util, threading
        from unittest.mock import patch
        spec=importlib.util.spec_from_file_location('ds21core',ROOT/'core/server.py');module=importlib.util.module_from_spec(spec);spec.loader.exec_module(module)
        with tempfile.TemporaryDirectory() as tmp:
            core=module.Core(tmp); token=secrets.token_urlsafe(32); key=uid(); bearer='Bearer '+token
            core.state['devices'][key]={'name':'Test','hash':hashlib.sha256(token.encode()).hexdigest(),'permanent':True}
            data=b'hello world'; ident=uid();m={'id':ident,'batch':uid(),'name':'sample.bin','size':len(data),'sha':hashlib.sha256(data).hexdigest()}
            core.start_upload(key,m);core.append(key,ident,0,data)
            began=threading.Event();resume=threading.Event();result=[];original=module.digest
            def blocked_hash(p):
                began.set();resume.wait(3);return original(p)
            def finish():
                try: result.append(core.finalize_upload(bearer,ident))
                except Exception as e: result.append(e)
            with patch.object(module,'digest',side_effect=blocked_hash):
                t=threading.Thread(target=finish);t.start()
                try:
                    self.assertTrue(began.wait(2));acquired=core.lock.acquire(timeout=.5);self.assertTrue(acquired)
                    if acquired:
                        try:self.assertTrue(core.status()['pending'])
                        finally:core.lock.release()
                finally:resume.set();t.join(4)
            self.assertEqual(result,[{'offset':len(data),'done':True}]);self.assertEqual((core.files/'sample.bin').read_bytes(),data)
    def test_auth_and_pairing(self):
        self.req('/status',admin=True,token='wrong',expected=401); self.req('/v1/ping',expected=401); self.req('/v1/pair','POST',{'invite':'bad'},expected=403); p=self.pair(); self.req('/v1/ping',token=p['token']); self.req('/revoke','POST',{'device':p['id']},admin=True); self.req('/v1/ping',token=p['token'],expected=401)
        # Untrusted self-signed certificate must not be accepted by a normal TLS client.
        c=http.client.HTTPSConnection('127.0.0.1',self.info['peerPort'],context=ssl.create_default_context(),timeout=3)
        try:
            with self.assertRaises(ssl.SSLCertVerificationError): c.request('GET','/v1/ping')
        finally:c.close()
    def test_restart_resume_and_batch(self):
        p=self.pair(); temp=self.pair(False); token=p['token']; batch=uid(); content=os.urandom(5*1024*1024+17); sha=hashlib.sha256(content).hexdigest(); m={'id':uid(),'batch':batch,'name':'../video.bin','size':len(content),'sha':sha}; path='/v1/uploads/'+m['id']; self.req('/v1/uploads','POST',m,token); self.req(path+'?offset=0','PUT',token=token,raw=content[:4*1024*1024]); self.req(path+'?offset=0','PUT',token=token,raw=b'x',expected=409); self.req(path,token=temp['token'],expected=404); self.assertEqual(len(self.req('/status',admin=True)['received']),0)
        # Abruptly interrupt a request before its declared body completes.
        conn=self.context.wrap_socket(socket.create_connection(('127.0.0.1',self.info['peerPort'])),server_hostname='127.0.0.1'); conn.sendall(('PUT '+path+'?offset=4194304 HTTP/1.1\r\nHost: localhost\r\nAuthorization: Bearer '+token+'\r\nContent-Length: 100\r\n\r\nabc').encode()); conn.close(); time.sleep(.1)
        self.assertEqual(self.req(path,token=token)['offset'],4194304)
        old_pin=self.info['pin']; self.stop(); self.start(); self.assertEqual(old_pin,self.info['pin']); self.req('/v1/ping',token=temp['token'],expected=401); self.assertEqual(self.req(path,token=token)['offset'],4194304); self.req(path+'?offset=4194304','PUT',token=token,raw=content[4194304:]); self.req(path+'/finish','POST',{},token); self.req(path+'/finish','POST',{},token)
        m2={'id':uid(),'batch':batch,'name':'empty.txt','size':0,'sha':hashlib.sha256(b'').hexdigest()}; self.req('/v1/uploads','POST',m2,token); self.req('/v1/uploads/'+m2['id']+'/finish','POST',{},token)
        received=self.req('/status',admin=True)['received']; self.assertEqual(len(received),2); self.assertEqual({r['batch'] for r in received},{batch}); target=next(r for r in received if r['id']==m['id']); self.assertEqual(pathlib.Path(target['path']).read_bytes(),content); self.assertEqual(pathlib.Path(target['path']).name,'video.bin')
    def test_outgoing_and_integrity(self):
        p=self.pair(); other=self.pair(); token=p['token']; source=self.dir/'file.bin'; content=os.urandom(5*1024*1024); source.write_bytes(content); queued=self.req('/queue','POST',{'device':p['id'],'paths':[str(source)]},admin=True); offer=self.req('/v1/offers',token=token)['offers'][0]; self.assertEqual(queued,{'queued':1,'batch':offer['batch']}); path='/v1/offers/'+offer['id']; self.assertEqual(self.req('/v1/offers',token=other['token'])['offers'],[]); self.req(path,token=other['token'],expected=404); a=self.req(path+'?offset=0',token=token); b=self.req(path+'?offset='+str(len(a)),token=token); self.assertEqual(a+b,content); self.req(path+'/finish','POST',{'sha':'bad'},token,expected=422); self.req(path+'/finish','POST',{'sha':offer['sha']},token); self.assertEqual(self.req('/v1/offers',token=token)['offers'],[])
        bad={'id':uid(),'batch':uid(),'name':'wrong.bin','size':3,'sha':hashlib.sha256(b'abc').hexdigest()}; self.req('/v1/uploads','POST',bad,token); up='/v1/uploads/'+bad['id']; self.req(up+'?offset=0','PUT',token=token,raw=b'xyz'); self.req(up+'/finish','POST',{},token,expected=422); self.assertEqual(self.req(up,token=token)['offset'],0); self.assertEqual(self.req('/status',admin=True)['received'],[])
    def test_common_folder_and_collision(self):
        p=self.pair(); token=p['token']; batch=uid(); contents=[b'first',b'second']; ids=[]
        for data in contents:
            m={'id':uid(),'batch':batch,'name':'same.txt','size':len(data),'sha':hashlib.sha256(data).hexdigest()}; ids.append(m['id']); path='/v1/uploads/'+m['id']; self.req('/v1/uploads','POST',m,token); self.req(path+'?offset=0','PUT',token=token,raw=data); self.req(path+'/finish','POST',{},token)
        received=self.req('/status',admin=True)['received']; paths=[pathlib.Path(next(x['path'] for x in received if x['id']==i)) for i in ids]
        self.assertEqual(paths[0].parent,paths[1].parent); self.assertEqual(paths[0].parent,self.state/'Received'/'Files'); self.assertNotEqual(paths[0],paths[1]); self.assertEqual([x.read_bytes() for x in paths],contents)
        self.stop(); self.start(); self.assertEqual(len(self.req('/status',admin=True)['received']),2)
    def test_finish_recovery(self):
        p=self.pair(); token=p['token']; data=b'recover'; ident=uid(); path='/v1/uploads/'+ident
        self.req('/v1/uploads','POST',{'id':ident,'batch':uid(),'name':'recovery.bin','sha':hashlib.sha256(data).hexdigest(),'size':len(data)},token); self.req(path+'?offset=0','PUT',token=token,raw=data)
        self.stop(); statepath=self.state/'state.json'; state=json.loads(statepath.read_text()); final=self.state/'Received'/'Files'/'recovery.bin'; state['uploads'][ident]['destination']=str(final); statepath.write_text(json.dumps(state)); os.link(self.state/'Partial'/(ident+'.part'),final)
        self.start(); self.assertTrue(self.req(path,token=token)['done']); self.assertEqual(final.read_bytes(),data); self.assertFalse((self.state/'Partial'/(ident+'.part')).exists())
    def test_invite_replacement(self):
        a=self.req('/invite','POST',{'host':'127.0.0.1','permanent':False},admin=True)['code'].split('invite=')[1].split('&')[0]; self.req('/invite','POST',{'host':'127.0.0.1','permanent':True},admin=True); self.req('/v1/pair','POST',{'invite':a},expected=403)
    def test_text_and_pairing_decline(self):
        code=self.req('/invite','POST',{'host':'127.0.0.1','permanent':True},admin=True)['code']; secret=code.split('invite=')[1].split('&')[0]
        req=self.req('/v1/pair','POST',{'invite':secret}); self.req('/approve','POST',{'request':req['request'],'approve':True},admin=True,token='wrong',expected=401)
        self.req('/approve','POST',{'request':req['request'],'approve':False},admin=True); self.req('/v1/claim','POST',{'request':req['request']},expected=403)
        p=self.pair(); other=self.pair(); token=p['token']; text='Hello 🌏 \n DropShelf'; ident=uid(); self.req('/v1/text','POST',{'id':ident,'text':text},token); self.req('/v1/text','POST',{'id':ident,'text':text},token); items=self.req('/status',admin=True)['received']; self.assertEqual(len(items),1); self.assertEqual(items[0]['kind'],'text'); self.assertEqual(pathlib.Path(items[0]['path']).read_text(),text)
        self.req('/queue-text','POST',{'device':p['id'],'text':text},admin=True); self.assertEqual(self.req('/v1/offers',token=other['token'])['offers'],[]); offer=self.req('/v1/offers',token=token)['offers'][0]; self.assertEqual(offer['kind'],'text'); self.assertEqual(self.req('/v1/offers/'+offer['id'],token=token),text.encode()); self.req('/v1/text','POST',{'id':uid(),'text':'x'},expected=401)
if __name__=='__main__': unittest.main(verbosity=2)
