#!/usr/bin/env python3
"""Disposable LOCAL Docker/browser operator rehearsal. Never an installed-host deploy tool."""
import argparse,contextlib,hashlib,http.client,http.server,io,json,os,re,secrets,select,shutil,socket,socketserver,ssl,subprocess,tarfile,tempfile,threading,time,uuid
from pathlib import Path
PIN='fe5ed58d7b0b38e69e45e6a6bfd42eaeb43c11bb';ROOT=Path(__file__).resolve().parents[2]
def need(v):
 if not v:raise RuntimeError('Isolated G staging check failed; private details withheld')
def require_api_response(path,method,status,headers,raw):
 # Audit the actual backend fields before forwarding. No header repair.
 need([v for k,v in headers if k.lower()=='cache-control']==['no-store'])
 if path=='/api/v1/dataset/recovery':
  need(status in ([200,401,409,500] if method in ['GET','HEAD'] else [405]))
  need(not any(k.lower() in ['etag','last-modified','set-cookie'] for k,v in headers))
  if method=='HEAD' or status!=200:need(raw==b'')
class CommandFailure(RuntimeError):
 def __init__(self,stderr):super().__init__('Local staging command failed');self.stderr=stderr
def run(args,*,env=None,input=None):
 p=subprocess.run(list(map(str,args)),env=env,input=input,stdout=subprocess.PIPE,stderr=subprocess.PIPE,timeout=300)
 if p.returncode!=0:raise CommandFailure(p.stderr)
 return p.stdout
class Stage:
 def __init__(self,root,source,image):
  self.root=root;self.private=root/'private';self.private.mkdir();self.source=self.private/'server';self.source.mkdir();self.project='gdg_'+uuid.uuid4().hex[:12];self.volume=self.project+'_data';self.network=self.project+'_network';self.image=image;self.nonce=secrets.token_hex(32);self.setup=secrets.token_hex(32);self.password=secrets.token_hex(24);self.inventory={};self.capture=[];self.users={};self.known_secrets=[self.setup,self.password,self.nonce];self.lock=threading.RLock();self.checks={};self.started=False;self.hold=None;self.barriers={}
  need(run(['git','-C',source,'rev-parse','HEAD']).decode().strip()==PIN and not run(['git','-C',source,'status','--porcelain']).strip())
  with tarfile.open(fileobj=io.BytesIO(run(['git','-C',source,'archive',PIN]))) as t:t.extractall(self.source,filter='data')
  with socket.socket() as s:s.bind(('127.0.0.1',0));self.port=s.getsockname()[1]
  compose={'services':{'server':{'image':image,'environment':{'GROOVEDL_SETUP_TOKEN':'${GROOVEDL_SETUP_TOKEN}','GROOVEDL_COOKIE_SECURE':'true'},'volumes':['data:/data'],'labels':{'org.groovedl.phase':'g','org.groovedl.run':self.project},'restart':'no'}},'volumes':{'data':{'name':self.volume,'labels':{'org.groovedl.phase':'g','org.groovedl.run':self.project}}},'networks':{'default':{'name':self.network,'internal':True,'labels':{'org.groovedl.phase':'g','org.groovedl.run':self.project}}}}
  self.composefile=self.source/'compose.g.json';self.composefile.write_text(json.dumps(compose));self.env=os.environ|{'COMPOSE_PROJECT_NAME':self.project,'COMPOSE_FILE':str(self.composefile),'GROOVEDL_SETUP_TOKEN':self.setup}
  self.container=None;self.backup_path=None;self.backend_host='127.0.0.1'
 def compose(self,*args,input=None):return run(['docker','compose','--project-name',self.project,'--file',self.composefile,*args],env=self.env,input=input)
 def guard(self,require_running=True):
  need(self.container)
  value=json.loads(run(['docker','inspect',self.container]).decode())[0]
  need(value['Config']['Labels'].get('org.groovedl.run')==self.project and value['Image']==self.image_config)
  mounts=[m for m in value['Mounts'] if m['Destination']=='/data'];need(len(mounts)==1 and mounts[0]['Type']=='volume' and mounts[0]['Name']==self.volume)
  net=json.loads(run(['docker','network','inspect',self.network]).decode())[0];need(net['Internal'] and net['Labels'].get('org.groovedl.run')==self.project)
  address=value['NetworkSettings']['Networks'][self.network]['IPAddress']
  need(value['State']['Running'] or not require_running)
  if value['State']['Running']:need(address);self.backend_host=address;self.port=8787
 def start(self):
  need(not os.environ.get('DOCKER_HOST') or os.environ['DOCKER_HOST'].startswith('unix://'))
  endpoint=run(['docker','context','inspect','--format','{{.Endpoints.docker.Host}}']).decode().strip();need(endpoint.startswith('unix://'))
  for kind,name in [('volume',self.volume),('network',self.network)]:
   p=subprocess.run(['docker',kind,'inspect',name],stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL);need(p.returncode!=0)
  image=json.loads(run(['docker','image','inspect',self.image]).decode())[0];need(image['Config']['Labels'].get('org.groovedl.server.commit')==PIN);self.image_config=image['Id']
  self.compose('up','-d','--no-build');self.started=True;self.container=self.compose('ps','-q','server').decode().strip();self.guard()
  self.wait();self.checks['docker_isolation']='PASS';self.checks['image_config_digest']=self.image_config
 def wait(self):
  for _ in range(150):
   try:
    if self.api('GET','/health')[0]==200:return
   except (OSError,http.client.HTTPException):pass
   time.sleep(.1)
  logs=self.compose('logs','--no-color')
  for secret in self.known_secrets:logs=logs.replace(secret.encode(),b'<synthetic-secret>')
  (self.root/'startup-redacted.log').write_bytes(logs)
  raise RuntimeError('Staging health timeout')
 def api(self,method,path,body=None,headers=None):
  h=dict(headers or {});data=None if body is None else json.dumps(body,separators=(',',':')).encode()
  if data is not None:h['Content-Type']='application/json'
  c=http.client.HTTPConnection(self.backend_host,self.port,timeout=30)
  try:c.request(method,path,data,h);r=c.getresponse();return r.status,r.read(),list(r.headers.items())
  finally:c.close()
 def identity(self):
  status,raw,_=self.api('GET','/api/v1/dataset');need(status==200);return json.loads(raw)
 def json_api(self,method,path,body=None,headers=None):
  status,raw,_=self.api(method,path,body,headers);need(status==200);return json.loads(raw)
 def sql(self,text):
  self.guard();return self.compose('exec','-T','server','sqlite3','-batch','-bail','/data/groovedl.db',input=text.encode()).decode()
 def initialize(self):
  admin=self.json_api('POST','/api/v1/setup',{'username':'G_Admin','password':self.password,'device':'G disposable operator'},{'x-setup-token':self.setup});self.admin=admin
  for label in ['A','B']:
   invite=self.json_api('POST','/api/v1/invitations',{}, {'Authorization':'Bearer '+admin['token']})['invitation']
   user=self.json_api('POST','/api/v1/register',{'username':'G_Browser_'+label,'password':self.password,'device':'G synthetic '+label,'invitation':invite});user['username']='G_Browser_'+label;self.users[label]=user;self.known_secrets.append(user['token'])
  self.known_secrets.append(admin['token']);self.dataset=self.identity()
  uid=self.users['A']['user_id'];metadata=json.dumps({'schema_version':1,'name':'G quarantined','artist_rules':[],'genre_rules':[],'opaque':{'accountToken':'SYNTHETIC_PRIVATE_SENTINEL'}}).replace("'","''")
  self.sql(f"BEGIN IMMEDIATE;INSERT INTO profile_changes(user_id,profile_key,kind,metadata,deleted) VALUES('{uid}','G_quarantine','profile','{metadata}',0);INSERT INTO profiles VALUES('{uid}','G_quarantine','profile','{metadata}',0,last_insert_rowid());COMMIT;")
 def invalid_backup(self):
  self.guard();before=self.identity();prior=self.sql('SELECT count(*) FROM users; SELECT count(*) FROM devices; SELECT count(*) FROM favourite_changes;')
  bad=self.private/'invalid-backup.sqlite3';bad.write_bytes(b'G_SYNTHETIC_NOT_SQLITE')
  result=subprocess.run(['sh',str(self.source/'scripts/restore.sh'),str(bad),'--confirm-restore'],env=self.env,stdout=subprocess.PIPE,stderr=subprocess.PIPE,timeout=120)
  need(result.returncode!=0)
  state=json.loads(run(['docker','inspect',self.container]).decode())[0];need(state['State']['Running'] is False)
  # Explicit operator recovery of ONLY the owned disposable project after a rejected input.
  self.guard(require_running=False);self.compose('up','-d','--no-build');self.container=self.compose('ps','-q','server').decode().strip();self.guard();self.wait()
  need(self.identity()==before and self.sql('SELECT count(*) FROM users; SELECT count(*) FROM devices; SELECT count(*) FROM favourite_changes;')==prior)
  self.checks['invalid_backup_fails_stopped_without_mutation']='PASS'
 def backup(self):
  self.guard();self.compose('exec','-T','server','sqlite3','-readonly','/data/groovedl.db','PRAGMA integrity_check;')
  output=run(['sh',self.source/'scripts/backup.sh'],env=self.env).decode();match=re.search(r'Backup saved: (backups/[A-Za-z0-9.\-]+)',output);need(match);self.backup_path=self.source/match[1]
  need(self.backup_path.is_file())
  import sqlite3
  with sqlite3.connect(self.backup_path) as db:
   need(db.execute('PRAGMA integrity_check').fetchone()[0]=='ok' and not db.execute('PRAGMA foreign_key_check').fetchall())
   history=db.execute('SELECT version,hex(checksum) FROM _sqlx_migrations WHERE success=1 ORDER BY version').fetchall()
  need(history);self.checks['backup_migration_sha256']=hashlib.sha256(json.dumps(history).encode()).hexdigest();self.checks['online_backup']='PASS';self.checks['backup_sha256']=hashlib.sha256(self.backup_path.read_bytes()).hexdigest()
  config=self.private/'config-backup';config.mkdir(exist_ok=True);shutil.copyfile(self.composefile,config/'compose.json');(config/'setup-secret').write_text(self.setup);(config/'image').write_text(self.image_config)
  (config/'dataset-audit-only-never-restore').write_bytes(self.compose('exec','-T','server','cat','/data/groovedl.dataset'));self.checks['separate_configuration_backup']='PASS'
  return {'status':'PASS'}
 def restore(self):
  self.guard();need(self.backup_path);before=self.identity()
  probe=self.compose('run','--rm','--no-deps','-T','--entrypoint','sh','server','-ec',"""p=$(mktemp /data/.g-stdin.XXXXXX); trap 'rm -f \"$p\"' EXIT; cat > \"$p\"; sha256sum \"$p\"; sqlite3 -readonly \"$p\" 'PRAGMA integrity_check;'""",input=self.backup_path.read_bytes()).decode()
  need(probe.split()[0]==hashlib.sha256(self.backup_path.read_bytes()).hexdigest() and probe.splitlines()[-1]=='ok');self.checks['compose_restore_stdin_integrity']='PASS'
  run(['sh',self.source/'scripts/restore.sh',self.backup_path,'--confirm-restore'],env=self.env)
  self.container=self.compose('ps','-q','server').decode().strip();self.guard();self.wait();after=self.identity()
  need(before['deployment_id']==after['deployment_id'] and before['generation']!=after['generation']);self.dataset=after
  names=self.compose('exec','-T','server','sh','-c','ls /data/pre-restore.*').decode().splitlines();names=[n for n in names if re.fullmatch(r'/data/pre-restore\.[A-Za-z0-9]{6}',n)];need(names)
  for name in names:need(name.startswith('/data/pre-restore.') and self.compose('exec','-T','server','sqlite3','-readonly',name,'PRAGMA integrity_check;').decode().strip()=='ok')
  prior=self.sql('SELECT count(*) FROM favourites; SELECT count(*) FROM favourite_changes;')
  status,raw,headers=self.api('POST','/api/v1/favourites/sync',{'changes':[{'key':'tido:track:G_STALE_REVIEW','kind':'track','base_revision':0,'deleted':False,'metadata':{'title':'G stale reviewed synthetic favourite'}}]},{'Authorization':'Bearer '+self.users['B']['token'],'X-GrooveDL-Deployment':before['deployment_id'],'X-GrooveDL-Generation':before['generation']})
  need(status==409 and json.loads(raw)['error']['code']=='reset_required' and prior==self.sql('SELECT count(*) FROM favourites; SELECT count(*) FROM favourite_changes;'))
  need([v for k,v in headers if k.lower()=='cache-control']==['no-store'])
  self.checks['old_reviewed_write_rejected_without_mutation']='PASS'
  self.checks['restore_rotation_and_safety_copy']='PASS';return {'status':'PASS'}
 def control(self,action,data):
  if action=='cache-positive-count':return {'count':self.checks.get('cache_positive_backend_requests',0)}
  if action=='recovery-count':return {'count':sum(v for (m,p,s),v in self.inventory.items() if m=='GET' and p=='/api/v1/dataset/recovery')}
  if action=='hold':
   need(data.get('path')=='/api/v1/favourites' and self.hold is None);id=str(uuid.uuid4());self.hold={'id':id,'path':data['path']};self.barriers[id]={'reached':False,'release':threading.Event()};return {'id':id}
  if action=='barrier':return {'reached':self.barriers[data['id']]['reached']}
  if action=='release':self.barriers[data['id']]['release'].set();return {'status':'PASS'}
  if action=='revoke-app-a':
   need(self.api('POST','/api/v1/logout',{}, {'Authorization':'Bearer '+self.users['A']['token']})[0]==200);return {'status':'PASS'}
  if action=='backup':return self.backup()
  if action=='restore':return self.restore()
  if action=='expire':
   need(data.get('user') in {u['user_id'] for u in self.users.values()} and re.fullmatch('[a-f0-9-]{36}',data.get('device','')))
   self.sql(f"UPDATE devices SET expires_at=unixepoch()-1 WHERE user_id='{data['user']}' AND id='{data['device']}';");return {'status':'PASS'}
  raise RuntimeError('Unknown local synthetic control')
 def stop(self):
  if self.started:
   self.guard(require_running=False);self.compose('down','--volumes');self.started=False
class Proxy(http.server.BaseHTTPRequestHandler):
 protocol_version='HTTP/1.1'
 def log_message(self,*args):pass
 def do_GET(self):self.exchange()
 def do_HEAD(self):self.exchange()
 def do_OPTIONS(self):self.exchange()
 def do_POST(self):self.exchange()
 def do_DELETE(self):self.exchange()
 def reply(self,status,body,headers=()):
  self.send_response(status)
  for k,v in headers:
   if k.lower() not in ['content-length','connection','transfer-encoding']:self.send_header(k,v)
  self.send_header('Content-Length',str(len(body)));self.end_headers();self.wfile.write(body)
 def exchange(self):
  stage=self.server.stage;path=self.path.split('?')[0];body=self.rfile.read(int(self.headers.get('Content-Length','0')))
  if path=='/_g/cache-positive' and self.command=='GET' and self.headers.get('X-G-Pilot-Nonce')==stage.nonce:
   with stage.lock:stage.checks['cache_positive_backend_requests']=stage.checks.get('cache_positive_backend_requests',0)+1
   self.reply(200,b'G_SYNTHETIC_CACHE_CONTROL',[('Cache-Control','public, max-age=3600'),('Content-Type','text/plain')]);return
  if path.startswith('/_g/'):
   if self.headers.get('X-G-Pilot-Nonce')!=stage.nonce:self.reply(403,b'{}');return
   try:value=stage.control(path[4:],json.loads(body or '{}'));self.reply(200,json.dumps(value).encode(),[('Content-Type','application/json')])
   except Exception as failure:
    import traceback
    stage.checks['control_failure']=path[4:];stage.checks['control_failure_class']=type(failure).__name__;stage.checks['control_failure_line']=traceback.extract_tb(failure.__traceback__)[-1].lineno
    diagnostic=getattr(failure,'stderr',b'')
    for secret in stage.known_secrets:diagnostic=diagnostic.replace(secret.encode(),b'<synthetic-secret>')
    (stage.root/'control-failure-redacted.log').write_bytes(diagnostic)
    self.reply(500,b'{"status":"FAILED"}',[('Content-Type','application/json')])
   return
  allowed=path in ['/','/health','/assets/app.js','/assets/style.css'] or re.fullmatch(r'/api/v1/(web/(login|logout)|login|logout|me|dataset(/recovery)?|capabilities|devices(/[^/]+)?|favourites(/(changes|sync))?|profiles(/(changes|sync))?|library(/(changes|sync))?|songs(/(changes|sync))?|taste/sanitize|export)',path)
  if not allowed:self.reply(403,b'{}');return
  expected=stage.identity();c=http.client.HTTPConnection(stage.backend_host,stage.port,timeout=30)
  try:
   c.putrequest(self.command,self.path,skip_host=True,skip_accept_encoding=True)
   for k,v in self.headers.items():
    if k.lower() not in ['host','connection','content-length'] and not k.lower().startswith('x-g-pilot'):c.putheader(k,v)
   c.putheader('Host',self.headers.get('Host'));c.putheader('Content-Length',str(len(body)));c.endheaders(body)
   r=c.getresponse();raw=r.read();headers=list(r.headers.items());status=r.status
  finally:c.close()
  if path.startswith('/api/v1/'):
   try:require_api_response(path,self.command,status,headers,raw)
   except RuntimeError:
    # Sanitized failure evidence without persisting untrusted raw header values.
    with stage.lock:
     stage.checks['all_api_no_store']='FAIL'
     stage.checks['failed_api_policy_route']='recovery' if path=='/api/v1/dataset/recovery' else 'other_api'
    raise
   with stage.lock:stage.checks.setdefault('all_api_no_store','PASS')
   need(b'SYNTHETIC_PRIVATE_SENTINEL' not in raw)
   if re.match(r'/api/v1/(favourites|profiles|library|songs|taste/sanitize|export)(/|$)',path):
    for name,key in [('X-GrooveDL-Deployment','deployment_id'),('X-GrooveDL-Generation','generation')]:need([v for k,v in headers if k.lower()==name.lower()]==[expected[key]])
   with stage.lock:
    key=(self.command,path,status);stage.inventory[key]=stage.inventory.get(key,0)+1
    normalized=re.sub(r'/api/v1/devices/(?!inactive$|revoke-others$).+', '/api/v1/devices/{id}',path)
    if normalized in stage.spec['paths'] and not (path=='/api/v1/dataset/recovery' and (self.command=='HEAD' or status!=200)):
     stage.capture.append({'path':self.path,'method':self.command,'status':status,'raw':raw.decode(),'content_type':next((v for k,v in headers if k.lower()=='content-type'),''),'headers':dict(headers),'header_fields':headers,'expected_dataset':expected})
  with stage.lock:
   hold=stage.hold if stage.hold and stage.hold['path']==path else None
   if hold:stage.hold=None;stage.barriers[hold['id']]['reached']=True
  if hold:need(stage.barriers[hold['id']]['release'].wait(40))
  self.reply(status,raw,headers)
class Server(http.server.ThreadingHTTPServer):
 daemon_threads=True
 def handle_error(self,*args):
  import sys,traceback
  kind=sys.exc_info()[0]
  if kind in [BrokenPipeError,ConnectionResetError,ssl.SSLEOFError]:
   with self.stage.lock:self.stage.checks['expected_transport_closures']=self.stage.checks.get('expected_transport_closures',0)+1
  else:
   self.stage.checks['proxy_error']='FAIL';self.stage.checks['proxy_error_class']=kind.__name__ if kind else 'unknown';self.stage.checks['proxy_error_line']=traceback.extract_tb(sys.exc_info()[2])[-1].lineno
class CacheTunnel(socketserver.StreamRequestHandler):
 def handle(self):
  line=self.rfile.readline(4097)
  for _ in range(64):
   header=self.rfile.readline(4097)
   if header in [b'\r\n',b'\n',b'']:break
  else:return
  expected=('CONNECT localhost:'+str(self.server.target_port)+' HTTP/1.1').encode()
  if line.rstrip(b'\r\n')!=expected:
   self.server.denied+=1;self.connection.sendall(b'HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\nConnection: close\r\n\r\n');return
  with socket.create_connection(('127.0.0.1',self.server.target_port),timeout=10) as upstream:
   self.server.allowed+=1;self.connection.sendall(b'HTTP/1.1 200 Connection Established\r\n\r\n')
   while True:
    ready,_,_=select.select([self.connection,upstream],[],[],30)
    if not ready:return
    for source in ready:
     data=source.recv(65536)
     if not data:return
     (upstream if source is self.connection else self.connection).sendall(data)
class CacheTunnelServer(socketserver.ThreadingTCPServer):
 daemon_threads=True
 def handle_error(self,*args):pass
def main():
 p=argparse.ArgumentParser();p.add_argument('--server-source',type=Path,required=True);p.add_argument('--image-id-file',type=Path,required=True);p.add_argument('--certutil',type=Path,required=True);p.add_argument('--playwright-root',type=Path,required=True);p.add_argument('--confirm-local-synthetic',action='store_true',required=True);a=p.parse_args()
 need(not run(['git','-C',ROOT,'status','--porcelain']).strip())
 os.umask(0o077);root=Path(tempfile.mkdtemp(prefix='phase-g-staging-',dir=ROOT/'.local-build'));print('Private rehearsal receipt:',root,flush=True)
 stage=Stage(root,a.server_source.resolve(),a.image_id_file.read_text().strip());server=None;tunnel=None;receipt={'accepted_server_pin':PIN,'prior_server_pin':'24ba7894049c2684775121bd0989be40372f3b49','server_commit':PIN,'android_commit':run(['git','rev-parse','HEAD']).decode().strip(),'tracked_source_dirty':bool(run(['git','status','--porcelain']).strip()),'physical':'NOT_RUN','normally_trusted_physical_tls':'BLOCKED_NO_CONFIRMED_ENDPOINT','cleanup':False}
 try:
  stage.start();stage.initialize();stage.invalid_backup();stage.spec=json.loads((stage.source/'docs/openapi.yaml').read_text())
  private=stage.private;ca=private/'ca';ca.mkdir();profiles=[private/'firefox-a',private/'firefox-b']
  for profile in profiles:profile.mkdir()
  run(['openssl','req','-x509','-newkey','rsa:2048','-nodes','-keyout',ca/'ca.key','-out',ca/'ca.pem','-days','1','-subj','/CN=G local browser fixture only','-addext','basicConstraints=critical,CA:TRUE','-addext','keyUsage=critical,keyCertSign,cRLSign','-addext','subjectKeyIdentifier=hash'])
  run(['openssl','req','-newkey','rsa:2048','-nodes','-keyout',ca/'leaf.key','-out',ca/'leaf.csr','-subj','/CN=localhost'])
  (ca/'ext').write_text('subjectAltName=DNS:localhost\nbasicConstraints=critical,CA:FALSE\nkeyUsage=critical,digitalSignature,keyEncipherment\nextendedKeyUsage=serverAuth\nsubjectKeyIdentifier=hash\nauthorityKeyIdentifier=keyid,issuer\n')
  run(['openssl','x509','-req','-in',ca/'leaf.csr','-CA',ca/'ca.pem','-CAkey',ca/'ca.key','-CAcreateserial','-out',ca/'leaf.pem','-days','1','-extfile',ca/'ext'])
  for profile in profiles:
   run([a.certutil,'-N','--empty-password','-d','sql:'+str(profile)]);run([a.certutil,'-A','-n','G local fixture only','-t','C,,','-i',ca/'ca.pem','-d','sql:'+str(profile)])
  server=Server(('127.0.0.1',0),Proxy);server.stage=stage;ctx=ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER);ctx.load_cert_chain(ca/'leaf.pem',ca/'leaf.key');server.socket=ctx.wrap_socket(server.socket,server_side=True);threading.Thread(target=server.serve_forever,daemon=True).start()
  # Verify the local CA did not become platform trust, and hostname checks remain active.
  for context,hostname in [(ssl.create_default_context(),'localhost'),(ssl.create_default_context(cafile=str(ca/'ca.pem')),'127.0.0.1')]:
   try:
    with socket.create_connection(('127.0.0.1',server.server_port),timeout=10) as raw:context.wrap_socket(raw,server_hostname=hostname)
   except ssl.SSLCertVerificationError:pass
   else:raise RuntimeError('Unexpected global CA trust or hostname bypass')
  stage.checks['fixture_ca_not_platform_trusted_and_hostname_enforced']='PASS'
  origin='https://localhost:'+str(server.server_port)
  tunnel=CacheTunnelServer(('127.0.0.1',0),CacheTunnel);tunnel.target_port=server.server_port;tunnel.allowed=0;tunnel.denied=0;threading.Thread(target=tunnel.serve_forever,daemon=True).start()
  c=http.client.HTTPConnection('127.0.0.1',tunnel.server_address[1],timeout=10);c.request('CONNECT','outside.invalid:443');r=c.getresponse();need(r.status==403 and r.read()==b'');c.close();stage.checks['tunnel_forbidden_destination_rejected']='PASS'
  recovery_matrix=[]
  def probe_recovery(method,fields,expected):
   c=http.client.HTTPSConnection('localhost',server.server_port,context=ssl.create_default_context(cafile=str(ca/'ca.pem')),timeout=20)
   try:
    c.putrequest(method,'/api/v1/dataset/recovery')
    for k,v in fields:c.putheader(k,v)
    c.endheaders();r=c.getresponse();raw=r.read();caches=r.headers.get_all('Cache-Control') or []
    need(r.status==expected and caches==['no-store'] and not r.headers.get('ETag') and not r.headers.get('Last-Modified') and not r.headers.get('Set-Cookie'))
    if method=='HEAD' or expected!=200:need(raw==b'')
    else:need(json.loads(raw)=={'account_id':stage.users['A']['user_id']})
    recovery_matrix.append({'method':method,'status':r.status,'cache_control':caches,'body_bytes':len(raw)})
   finally:c.close()
  auth=[('Authorization','Bearer '+stage.users['A']['token'])];account=[('X-GrooveDL-Account',stage.users['A']['user_id'])]
  for method,fields,expected in [('GET',auth+account,200),('GET',[],401),('GET',auth,409),('GET',auth+account+account,409),('GET',auth+account+[('If-None-Match','*')],200),('GET',[('If-None-Match','*')],401),('HEAD',auth+account,200),('HEAD',[],401),('HEAD',auth,409),('POST',[],405),('OPTIONS',[],405)]:probe_recovery(method,fields,expected)
  identity_before=stage.identity()
  stage.sql('ALTER TABLE devices RENAME TO G_recovery_fault_devices;')
  try:
   probe_recovery('GET',auth+account,500);probe_recovery('HEAD',auth+account,500);probe_recovery('GET',[],401)
  finally:stage.sql('ALTER TABLE G_recovery_fault_devices RENAME TO devices;')
  need(stage.api('GET','/api/v1/me',headers=dict(auth))[0]==200 and stage.identity()==identity_before)
  need(len(recovery_matrix)==14)
  stage.checks['recovery_https_header_status_matrix']=recovery_matrix
  cfg={'proxy_port':tunnel.server_address[1],'origin':origin,'nonce':stage.nonce,'password':stage.password,'users':stage.users,'profiles':list(map(str,profiles)),'ca':str(ca/'ca.pem'),'playwright':str(a.playwright_root.resolve()/'node_modules/@playwright/test/index.mjs'),'report':str(root/'browser-receipt.json')}
  (private/'browser.json').write_text(json.dumps(cfg));result=subprocess.run(['node',ROOT/'tools/phase_g/browser/rehearsal.mjs',private/'browser.json'],stdout=subprocess.PIPE,stderr=subprocess.PIPE,timeout=300)
  (root/'browser-run.log').write_bytes(result.stdout)
  need(result.returncode==0 and tunnel.allowed>0 and tunnel.denied>=1);stage.checks['cache_test_private_tls_tunnels']=tunnel.allowed;stage.checks['blocked_external_tunnels']=tunnel.denied;receipt['browser']=json.loads((root/'browser-receipt.json').read_text());need(not stage.checks.get('proxy_error'))
  need(stage.checks['all_api_no_store']=='PASS' and receipt['browser']['status']=='PASS_LOCAL_BROWSER_ONLY')
  need(len(receipt['browser']['cases'])==12 and all(receipt['browser']['cases'].get(k)=='PASS' for k in ['cacheable_control_proves_browser_cache_enabled','actual_default_cache_recovery_roundtrips','wrong_account_cannot_reuse_cached_recovery']))
  need(receipt['browser']['external_requests']==0 and receipt['browser']['page_errors']==0)
  # Known-schema responses use the accepted lossless status-specific validator; web endpoint headers are asserted above.
  (private/'network.jsonl').write_text(''.join(json.dumps(x)+'\n' for x in stage.capture))
  for name in ['package-lock.json']:(stage.source/name).write_bytes((ROOT/'tools/phase_e'/name).read_bytes())
  (stage.source/'package.json').write_text('{"private":true,"dependencies":{"ajv":"8.17.1","lossless-json":"4.1.1"}}')
  subprocess.run(['npm','ci','--ignore-scripts','--no-audit','--no-fund'],cwd=stage.source,stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL,check=True,timeout=180)
  shutil.copyfile(ROOT/'tools/phase_g/validate-bodies.mjs',stage.source/'validate-network.mjs')
  validated=subprocess.run(['node','validate-network.mjs',private/'network.jsonl'],cwd=stage.source,stdout=subprocess.PIPE,stderr=subprocess.PIPE,timeout=60);need(validated.returncode==0)
  receipt['schema_validated_responses']=len(stage.capture);receipt['raw_capture_sha256']=hashlib.sha256((private/'network.jsonl').read_bytes()).hexdigest()
  logs=stage.compose('logs','--no-color');need(not any(secret.encode() in logs for secret in stage.known_secrets));stage.checks['server_log_privacy']='PASS'
  receipt['checks']=stage.checks;receipt['inventory']=[{'method':m,'route':re.sub(r'[a-f0-9]{8}-[a-f0-9-]{27,}','<synthetic-id>',path),'status':status,'count':count} for (m,path,status),count in sorted(stage.inventory.items())];receipt['result']='PASS_LOCAL_REHEARSAL_ONLY'
 except Exception:
  receipt['result']='FAIL_OR_BLOCKED';receipt['checks']=stage.checks;raise
 finally:
  if tunnel:tunnel.shutdown();tunnel.server_close()
  if server:server.shutdown();server.server_close()
  try:stage.stop();shutil.rmtree(stage.private);receipt['cleanup']=True
  finally:(root/'receipt.json').write_text(json.dumps(receipt,indent=2)+'\n')
if __name__=='__main__':main()
