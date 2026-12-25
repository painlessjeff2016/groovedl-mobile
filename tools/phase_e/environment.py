"""Disposable Phase E fixture ONLY. No installed-server discovery or provider traffic."""
from __future__ import annotations
import contextlib, collections, hashlib, http.client, http.server, json, os, secrets, shutil, socket, sqlite3, ssl, subprocess, threading, time, uuid
from pathlib import Path
PIN='24ba7894049c2684775121bd0989be40372f3b49'
SYNC=[('favourites','favourite_key','favourite_changes'),('profiles','profile_key','profile_changes'),('library','library_key','library_changes'),('songs','song_key','song_changes')]

def run(args,**kw):
    p=subprocess.run([str(x) for x in args],stdout=subprocess.PIPE,stderr=subprocess.STDOUT,**kw)
    if p.returncode:raise RuntimeError('Fixture command failed (see private build log)' if kw.get('stdout') else 'Fixture command failed: '+str(args[0]))
    return p.stdout

def atomic(path:Path,data:bytes):
    tmp=path.with_name(path.name+'.tmp')
    with tmp.open('wb') as f:os.chmod(tmp,0o600);f.write(data);f.flush();os.fsync(f.fileno())
    os.replace(tmp,path)
    fd=os.open(path.parent,os.O_DIRECTORY);os.fsync(fd);os.close(fd)

class Runtime:
    def __init__(self,root:Path,binary:Path,port:int):
        self.root=root;root.mkdir(mode=0o700);self.binary=binary;self.port=port;self.db=root/'groovedl.db';self.proc=None
        self.setup=secrets.token_hex(32);self.password=secrets.token_hex(24);self.admin=None
    def start(self):
        env=os.environ|{'DATABASE_URL':'sqlite://'+str(self.db),'BIND_ADDR':f'127.0.0.1:{self.port}','GROOVEDL_SETUP_TOKEN':self.setup}
        self.log=(self.root/'server.log').open('ab');offset=self.log.tell();self.proc=subprocess.Popen([str(self.binary)],env=env,stdout=self.log,stderr=subprocess.STDOUT)
        for _ in range(300):
            if self.proc.poll() is not None:raise RuntimeError('Pinned fixture runtime stopped unexpectedly')
            try:
                # Never probe a listener until THIS process reports its successful bind.
                owned=f'GrooveDL Server listening on 127.0.0.1:{self.port}' in (self.root/'server.log').read_bytes()[offset:].decode()
                if owned and self.http('GET','/health')[0]==200:return
            except OSError:pass
            time.sleep(.1)
        raise RuntimeError('Pinned fixture runtime startup timeout')
    def stop(self):
        if self.proc is not None:
            self.proc.terminate();self.proc.wait(20);self.proc=None;self.log.close()
    def http(self,method,path,body=None,headers=None):
        h=dict(headers or {});data=None if body is None else json.dumps(body,ensure_ascii=False,separators=(',',':')).encode()
        if data is not None:h['Content-Type']='application/json'
        c=http.client.HTTPConnection('127.0.0.1',self.port,timeout=30)
        try:c.request(method,path,data,h);r=c.getresponse();return r.status,r.read(),dict(r.headers)
        finally:c.close()
    def initialize(self):
        status,raw,_=self.http('POST','/api/v1/setup',{'username':'FixtureAdmin','password':self.password,'device':'fixture-controller'},{'x-setup-token':self.setup})
        assert status==200;self.admin=json.loads(raw)
    def invite(self):
        s,raw,_=self.http('POST','/api/v1/invitations',{}, {'Authorization':'Bearer '+self.admin['token']});assert s==200
        return json.loads(raw)
    @contextlib.contextmanager
    def connect(self):
        db=sqlite3.connect(self.db,timeout=20);db.execute('PRAGMA foreign_keys=ON')
        try:
            with db:yield db
        finally:db.close()
    def identity(self):
        dep,gen=self.db.with_suffix('.dataset').read_text().split();return {'deployment':dep,'generation':gen,'admin':self.admin['user_id'] if self.admin else None}
    def digest(self):
        h=hashlib.sha256()
        with self.connect() as db:
            for table in ['favourites','favourite_changes','profiles','profile_changes','library','library_changes','songs','song_changes','media_mappings','media_mapping_changes','listening_events','listening_changes']:
                for row in db.execute(f'SELECT * FROM {table} ORDER BY rowid'):
                    h.update(json.dumps(row,separators=(',',':'),ensure_ascii=False).encode())
        return h.hexdigest()
    def seed(self,user,resource,key,kind,metadata):
        table,column,journal=next(x for x in SYNC if x[0]==resource)
        raw=json.dumps(metadata,ensure_ascii=False,separators=(',',':'))
        with self.connect() as db:
            rev=db.execute(f'INSERT INTO {journal}(user_id,{column},kind,metadata,deleted) VALUES(?,?,?,?,0)',(user,key,kind,raw)).lastrowid
            db.execute(f'INSERT OR REPLACE INTO {table}(user_id,{column},kind,metadata,deleted,revision) VALUES(?,?,?,?,0,?)',(user,key,kind,raw,rev))
        return rev
    def backup(self):
        target=self.root/'backup.sqlite3'
        with self.connect() as source,contextlib.closing(sqlite3.connect(target)) as dest:source.backup(dest);assert dest.execute('PRAGMA integrity_check').fetchone()[0]=='ok';assert not dest.execute('PRAGMA foreign_key_check').fetchall()
        os.chmod(target,0o600)
        return {'saved':True,'digest':self.digest()}
    def restore(self):
        self.stop();backup=self.root/'backup.sqlite3';assert backup.is_file()
        try:
            with self.connect() as db,contextlib.closing(sqlite3.connect(self.root/('pre-restore-'+str(uuid.uuid4())+'.sqlite3'))) as dest:
                db.backup(dest);assert db.execute('PRAGMA wal_checkpoint(TRUNCATE)').fetchone()[0]==0
                with contextlib.closing(sqlite3.connect(backup)) as src:
                    query='SELECT version,checksum FROM _sqlx_migrations WHERE success=1 ORDER BY version'
                    assert db.execute(query).fetchall()==src.execute(query).fetchall()
                    assert src.execute('PRAGMA integrity_check').fetchone()[0]=='ok' and not src.execute('PRAGMA foreign_key_check').fetchall()
            identity=self.identity();new=str(uuid.uuid4())
            atomic(self.db.with_suffix('.dataset'),f"{identity['deployment']} {new}\n".encode())
            replacement=self.root/'replacement.sqlite3'
            with contextlib.closing(sqlite3.connect(backup)) as src,contextlib.closing(sqlite3.connect(replacement)) as dest:src.backup(dest)
            for suffix in ['-wal','-shm']:
                side=Path(str(self.db)+suffix)
                if side.exists():side.unlink()
            os.replace(replacement,self.db);fd=os.open(self.root,os.O_DIRECTORY);os.fsync(fd);os.close(fd)
            self.start();return self.identity()
        except BaseException:raise RuntimeError('Disposable restore failed; fixture runtime remains stopped') from None

class Fixture:
    def __init__(self,root,binary,ports):
        self.root=root;self.nonce=secrets.token_hex(32);self.runtimes=[Runtime(root/f'server-{i}',binary,p) for i,p in enumerate(ports)]
        self.matrix=collections.Counter();self.fault=None;self.lock=threading.Lock();self.markers={};self.violations=0;self.control_errors=[];self.proxy_errors=[];self.token_owners={};self.sync_forbidden=[]
    def start(self):
        for i,server in enumerate(self.runtimes):
            server.start();server.initialize();self.token_owners[hashlib.sha256(server.admin['token'].encode()).hexdigest()]=i
    def close(self):
        for server in self.runtimes:server.stop()
    def command(self,action,args):
        runtime=self.runtimes[int(args.get('server',0))]
        if action=='invite':return runtime.invite()
        if action=='identity':return runtime.identity()
        if action=='stats':
            with self.lock:return {'inventory':[{'server':k[0],'method':k[1],'path':k[2],'status':k[3],'source':k[4],'count':v} for k,v in self.matrix.items()]}
        if action=='exists':
            table,column,_=next(x for x in SYNC if x[0]==args['resource'])
            with runtime.connect() as db:found=db.execute(f'SELECT revision,deleted FROM {table} WHERE user_id=? AND {column}=?',(args['user'],args['key'])).fetchone()
            return {'exists':found is not None,'revision':found[0] if found else None}
        if action=='digest':return {'digest':runtime.digest()}
        if action=='backup':return runtime.backup()
        if action=='restore':return runtime.restore()
        if action=='restart':
            prior=runtime.identity();runtime.stop();runtime.start();assert prior==runtime.identity();return prior
        if action=='fault':
            assert args['path'].startswith('/api/v1/') and args['action'] in ['drop','hold','redirect','503','malformed']
            with self.lock:
                assert self.fault is None;token=str(uuid.uuid4());self.fault=args|{'id':token};self.markers[token]={'reached':False,'release':False}
            return {'id':token}
        if action=='barrier':
            with self.lock:return dict(self.markers[args['id']])
        if action=='release':
            with self.lock:self.markers[args['id']]['release']=True
            return {'released':True}
        if action=='expire':
            with runtime.connect() as db:assert db.execute('UPDATE devices SET expires_at=? WHERE id=?',(args.get('until',int(time.time())-1),args['device'])).rowcount==1
            return {'staged':True}
        if action=='quota':
            assert args['scope'].startswith(('login:user:','register:'))
            with runtime.connect() as db:db.execute('INSERT OR REPLACE INTO auth_limits VALUES(?,?,unixepoch()+300)',(args['scope'],args['limit']))
            return {'staged':True}
        if action=='sensitive':
            cases=[('favourites','bad-track','track',{'title':'Private'}),('favourites','bad-artist','artist',{'name':'Private'}),('favourites','bad-album','album',{'title':'Private'}),('songs','youtube:AAAAAAAAAAA','track',{'youtube_id':'AAAAAAAAAAA','title':'Private'}),('profiles','bad-profile','profile',{'name':'Private'}),('profiles','active','selection',{'profile_key':None}),('library','bad-playlist','playlist',{'name':'Private','tracks':[]}),('library','settings','preferences',{'schema_version':1})]
            for r,k,kind,md in cases:runtime.seed(args['user'],r,k,kind,md|{'nested':{'accountToken':'SYNTHETIC_PRIVATE_SENTINEL'}})
            return {'count':len(cases)}
        if action=='opaque-profile':
            opaque={'future_rule':True}
            runtime.seed(args['user'],'profiles','opaque-profile','profile',{'schema_version':1,'name':'Opaque','artist_rules':[opaque,opaque],'genre_rules':[],'opaque':{'$serde_json::private::Number':'9007199254740993'}})
            runtime.seed(args['user'],'profiles','future-profile','profile',{'schema_version':2,'name':'Future','artist_rules':[],'genre_rules':[]});return {'seeded':True}
        if action=='legacy':
            runtime.seed(args['user'],'profiles','legacy-profile','profile',{'name':'Legacy','artists':['Unresolved'], 'opaque':{'$serde_json::private::Number':'9007199254740993'}})
            runtime.seed(args['user'],'library','settings','preferences',{'quality':'atmos','opaque':9007199254740993});return {'seeded':True}
        if action=='large-conflicts':
            for i in range(3):runtime.seed(args['user'],'library',f'budget:{i}','playlist',{'name':'Large synthetic conflict','tracks':[],'opaque':'x'*(8*1024*1024-1024)})
            return {'seeded':True}
        if action=='int64':
            with runtime.connect() as db:
                raw='{"title":"Boundary"}';maximum=9223372036854775807
                db.execute('INSERT INTO favourite_changes(revision,user_id,favourite_key,kind,metadata,deleted) VALUES(?,?,?,\'track\',?,0)',(maximum,args['user'],'max',raw))
                db.execute('INSERT INTO favourites VALUES(?,?,\'track\',?,0,?)',(args['user'],'max',raw,maximum))
            return {'seeded':True}
        if action=='history-v1':
            event=args['event'];raw=json.dumps(event,separators=(',',':'));assert event['qualification_version']==1
            with runtime.connect() as db:
                rev=db.execute('INSERT INTO listening_changes(user_id,event_id,event_json) VALUES(?,?,?)',(args['user'],event['event_id'],raw)).lastrowid
                db.execute('INSERT INTO listening_events VALUES(?,?,?,?)',(args['user'],event['event_id'],raw,rev))
            return {'seeded':True}
        if action=='opaque-user':
            # Historical-account fixture only, before any music state is created.
            name='OpaqueFixture';password=secrets.token_hex(24);invite=runtime.invite()['invitation']
            s,raw,_=runtime.http('POST','/api/v1/register',{'username':name,'password':password,'device':'fixture','invitation':invite});assert s==200
            user=json.loads(raw)['user_id'];db=sqlite3.connect(runtime.db);db.execute('PRAGMA foreign_keys=OFF')
            with db:db.execute('UPDATE users SET id=? WHERE id=?',('opaque-existing-account',user));db.execute('UPDATE devices SET user_id=? WHERE user_id=?',('opaque-existing-account',user))
            assert not db.execute('PRAGMA foreign_key_check').fetchall();db.close();return {'username':name,'password':password}
        raise RuntimeError('Unknown disposable fixture operation')

class Proxy(http.server.BaseHTTPRequestHandler):
    protocol_version='HTTP/1.1'
    def log_message(self,*args):pass
    def do_GET(self):self.exchange()
    def do_POST(self):self.exchange()
    def do_DELETE(self):self.exchange()
    def reply(self,status,body,headers=None):
        self.send_response(status)
        for k,v in (headers.items() if isinstance(headers,dict) else headers or []):
            if k.lower() not in ['content-length','transfer-encoding','connection','server','date']:self.send_header(k,v)
        self.send_header('Content-Length',str(len(body)));self.send_header('Connection','close');self.end_headers();self.wfile.write(body);self.close_connection=True
    def exchange(self):
        state=self.server.fixture;index=self.server.runtime_index;path=self.path.split('?')[0]
        body=self.rfile.read(int(self.headers.get('Content-Length','0')))
        if path.startswith('/_phase_e/'):
            if self.headers.get('X-Phase-E-Nonce')!=state.nonce:self.reply(403,b'{}');return
            try:value=state.command(path.rsplit('/',1)[1],json.loads(body or b'{}'));self.reply(200,json.dumps(value).encode(),{'Content-Type':'application/json'})
            except Exception as error:
                state.control_errors.append({'action':path.rsplit('/',1)[1],'type':type(error).__name__})
                self.reply(500,b'{"fixture_error":true}',{'Content-Type':'application/json'})
            return
        if not path.startswith('/api/v1/'):
            self.reply(404,b'{}');return
        forbidden=any(b'PROVIDER_E_SENTINEL' in v.encode() for v in self.headers.values()) or (path not in ['/api/v1/login','/api/v1/register'] and any(v in body for v in state.sync_forbidden))
        if forbidden or any(h.lower() in ['x-eclipse-access','x-provider-token'] for h in self.headers):state.violations+=1;self.reply(400,b'{}');return
        bearer=self.headers.get('Authorization','')
        if bearer.startswith('Bearer '):
            owner=state.token_owners.get(hashlib.sha256(bearer[7:].encode()).hexdigest())
            if owner is not None and owner!=index:state.violations+=1
        expected=state.runtimes[index].identity()
        with state.lock:
            fault=state.fault if state.fault and state.fault['path']==path and index==int(state.fault.get('server',0)) else None
            if fault:state.fault=None
        if fault and fault.get('before',False):
            if fault['action']=='hold':self.wait_hold(fault)
            else:self.fault_response(fault);return
        c=http.client.HTTPConnection('127.0.0.1',state.runtimes[index].port,timeout=60)
        try:
            c.putrequest(self.command,self.path,skip_host=True,skip_accept_encoding=True)
            for k,v in self.headers.items():
                if k.lower() not in ['connection','host','content-length'] and not k.lower().startswith('x-phase-e-'):c.putheader(k,v)
            c.putheader('Host','localhost');c.putheader('Content-Length',str(len(body)));c.endheaders(body)
            r=c.getresponse();raw=r.read();header_fields=list(r.headers.items());headers=dict(header_fields);status=r.status
            with state.lock:
                state.matrix[(index,self.command,path,status,'rust-host-preflight' if self.headers.get('X-Phase-E-Client')=='host-preflight' else 'rust')]+=1
                if status==200 and path in ['/api/v1/login','/api/v1/register']:
                    issued=json.loads(raw);state.token_owners[hashlib.sha256(issued['token'].encode()).hexdigest()]=index
                capture={'path':self.path,'method':self.command,'status':status,'raw':raw.decode(),'content_type':next((v for k,v in headers.items() if k.lower()=='content-type'),''), 'headers':headers,'header_fields':header_fields,'expected_dataset':{'deployment_id':expected['deployment'],'generation':expected['generation']}}
                with (state.root/'network.jsonl').open('a') as out:out.write(json.dumps(capture)+'\n')
        finally:c.close()
        if fault:
            if fault['action']=='hold':
                with state.lock:state.markers[fault['id']]['reached']=True
                for _ in range(1200):
                    with state.lock:release=state.markers[fault['id']]['release']
                    if release:break
                    time.sleep(.05)
                else:raise RuntimeError('Fixture barrier timed out')
            else:self.fault_response(fault);return
        self.reply(status,raw,header_fields)
    def wait_hold(self,fault):
        state=self.server.fixture
        with state.lock:state.markers[fault['id']]['reached']=True
        for _ in range(1200):
            with state.lock:release=state.markers[fault['id']]['release']
            if release:return
            time.sleep(.05)
        raise RuntimeError('Fixture barrier timed out')
    def fault_response(self,fault):
        state=self.server.fixture
        with state.lock:state.markers[fault['id']]['reached']=True;state.matrix[(self.server.runtime_index,self.command,self.path.split('?')[0],0,'injected-'+fault['action'])]+=1
        if fault['action']=='drop':self.close_connection=True;self.connection.shutdown(socket.SHUT_RDWR);return
        if fault['action']=='redirect':self.reply(307,b'{}',{'Location':fault.get('location','/api/v1/me')});return
        if fault['action']=='503':self.reply(503,b'{}',{'Retry-After':'0','Content-Type':'application/json'});return
        if fault['action']=='malformed':self.reply(200,b'{"invalid":true}',{'Content-Type':'application/json','Cache-Control':'no-store'});return
        raise RuntimeError('Invalid pre-request fault')

class Server(http.server.ThreadingHTTPServer):
    daemon_threads=True
    def handle_error(self,*args):
        # No raw bodies, exception repr or credentials in framework logs.
        import sys,traceback
        error=sys.exc_info()[0]
        kind=error.__name__ if error else 'unknown'
        if kind not in ['BrokenPipeError','ConnectionResetError']:
            frames=traceback.extract_tb(sys.exc_info()[2]);self.fixture.proxy_errors.append({'type':kind,'line':frames[-1].lineno if frames else None})
        self.fixture.matrix[(self.runtime_index,'PROXY','connection',0,'transport-interruption')]+=1

def serve(fixture,port,index,cert,key):
    server=Server(('127.0.0.1',port),Proxy);server.fixture=fixture;server.runtime_index=index
    ctx=ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER);ctx.load_cert_chain(cert,key);server.socket=ctx.wrap_socket(server.socket,server_side=True)
    threading.Thread(target=server.serve_forever,daemon=True).start();return server
