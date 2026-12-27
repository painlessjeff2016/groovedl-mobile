"""Synthetic-only scope regressions. No physical runner action or installed endpoint access."""
import copy,http.server,json,os,socket,ssl,subprocess,sys,tempfile,threading,unittest
from pathlib import Path
from unittest.mock import patch
from test_phase_g_guards import g,plan,approval,ROOT

ORIGIN='https://pilot.synthetic-tail.ts.net:9443'
ROUTE={'mode':'tailscale-node','addresses':['100.64.12.34','fd7a:115c:a1e0::1234']}

class Amendments(unittest.TestCase):
 def test_nonregular_private_file_is_rejected_without_waiting_for_a_writer(self):
  with tempfile.TemporaryDirectory() as directory:
   fifo=Path(directory)/'G_SYNTHETIC_FIFO';os.mkfifo(fifo,0o600)
   code="import sys;sys.path.insert(0,sys.argv[1]);import physical_runner as g\ntry:g.private_json(sys.argv[2])\nexcept g.Blocked:sys.exit(0)\nraise AssertionError('FIFO admitted')"
   result=subprocess.run([sys.executable,'-c',code,str(ROOT/'tools/phase_g'),str(fifo)],stdout=subprocess.PIPE,stderr=subprocess.PIPE,timeout=3)
   self.assertEqual(0,result.returncode)
 def test_shared_routing_cases(self):
  cases=json.loads((ROOT/'tools/phase_g/fixtures/routing-v1.json').read_text())['cases']
  for case in cases:
   with self.subTest(name=case['name']):
    try:g.reviewed_addresses(case['origin'],case['routing'],case['answers']);accepted=True
    except (g.Blocked,ValueError,TypeError):accepted=False
    self.assertEqual(case['allowed'],accepted)
 def test_main_session_requires_complete_pinned_normal_identity(self):
  p=plan();p['device'].update(user=0,isolation='main-session-separate-package')
  with self.assertRaisesRegex(g.Blocked,'normal_app_identity'):g.validate_plan(p)
  p['device']['normal_app']={'package':g.NORMAL,'sha256':'a'*64,'signer':'b'*64,'version':13,'uid':10001};g.validate_plan(p)
  for key,value in [('package',g.TARGET),('sha256',''),('signer',''),('version',True),('uid',True),('uid',0),('uid',100000)]:
   bad=copy.deepcopy(p);bad['device']['normal_app'][key]=value
   with self.assertRaises(g.Blocked):g.validate_plan(bad)
  for field in ['normal_app','isolation']:
   changed=copy.deepcopy(p);a=approval(p)
   if field=='normal_app':changed['device'][field]['sha256']='c'*64
   else:changed['device'][field]='spare-device'
   with self.assertRaises(g.Blocked):g.approved(changed,a,'upgrade',a['plan_sha256'],now=1000)
 def test_route_changes_invalidate_approval(self):
  p=plan();p['endpoint']['origin']=ORIGIN;p['endpoint']['routing']=copy.deepcopy(ROUTE);a=approval(p)
  for key,value in [('origin','https://other.synthetic-tail.ts.net:9443'),('routing',ROUTE|{'addresses':['100.64.12.35']})]:
   changed=copy.deepcopy(p);changed['endpoint'][key]=value
   with self.assertRaises(g.Blocked):g.approved(changed,a,'upgrade',a['plan_sha256'],now=1000)
 def test_receipt_is_hash_and_identity_bound_and_read_once(self):
  with tempfile.TemporaryDirectory() as directory:
   path=Path(directory)/'receipt.json';p=plan();e=p['endpoint'];e.update(origin=ORIGIN,routing=copy.deepcopy(ROUTE),operator_receipt_path=str(path))
   receipt={'server_commit':g.PIN,'origin':ORIGIN,'image_config':e['image'],'dataset':{'deployment_id':e['deployment'],'generation':e['generation']},'tailnet_addresses':ROUTE['addresses'],'linux_default_tls':'PASS','live_sync_allowed':False}
   def save(value):
    path.write_text(json.dumps(value));path.chmod(0o600);e['operator_receipt_sha256']=g.sha(path.read_bytes())
   save(receipt);r=g.Runner(p,'adb','tools');r.operator_receipt()
   for change in [{'origin':'https://other.synthetic-tail.ts.net:9443'},{'tailnet_addresses':['100.64.12.35']},{'dataset':{}},{'image_config':'sha256:'+'f'*64},{'live_sync_allowed':True},{'linux_default_tls':'NOT_RUN'}]:
    save(receipt|change)
    with self.assertRaises(g.Blocked):r.operator_receipt()
   save(receipt);path.write_text('{}')
   with self.assertRaisesRegex(g.Blocked,'operator_receipt_changed'):r.operator_receipt()
 def test_device_rechecks_normal_apk_uid_and_cross_user_isolation(self):
  p=plan();p['device'].update(user=0,isolation='main-session-separate-package',normal_app={'package':g.NORMAL,'sha256':'a'*64,'signer':'b'*64,'version':13,'uid':10001});r=g.Runner(p,'adb','tools')
  normal=p['device']['normal_app'];r.installed=lambda package:{k:normal[k] for k in ['package','sha256','signer','version']};r.uid=lambda package:10001 if package==g.NORMAL else None
  def shell(*args):
   if args==('getprop','ro.kernel.qemu'):return '0'
   if args==('getprop','ro.build.fingerprint'):return 'G_SYNTHETIC_FINGERPRINT'
   if args==('am','get-current-user'):return '0'
   if args==('pm','list','users'):return 'UserInfo{0:Synthetic:13} running\nUserInfo{10:Other:10}'
   if args[:3]==('pm','list','packages'):return ''
   raise AssertionError(args)
  r.shell=shell;p['device']['fingerprint_sha256']=g.sha(b'G_SYNTHETIC_FINGERPRINT')
  with patch.object(g,'command',return_value=p['device']['serial']+'\tdevice\n'):
   r.device()
   for field,value in [('sha256','c'*64),('signer','c'*64),('version',14)]:
    r.installed=lambda package,field=field,value=value:{k:normal[k] for k in ['package','sha256','signer','version']}|{field:value}
    with self.assertRaisesRegex(g.Blocked,'normal_app_identity_changed'):r.device()
   r.installed=lambda package:{k:normal[k] for k in ['package','sha256','signer','version']}
   r.uid=lambda package:10002 if package==g.NORMAL else None
   with self.assertRaisesRegex(g.Blocked,'normal_app_identity_changed'):r.device()
   r.uid=lambda package:10001
   with self.assertRaisesRegex(g.Blocked,'pilot_shares_normal_uid'):r.device()
   r.uid=lambda package:10001 if package==g.NORMAL else None
   old=r.shell;r.shell=lambda *args:'package:'+g.TARGET if args[:5]==('pm','list','packages','--user',10) else old(*args)
   with self.assertRaisesRegex(g.Blocked,'target_shared_with_another_user'):r.device()
 def test_main_session_identity_drift_after_command_stops_the_action(self):
  p=plan();p['device'].update(user=0,isolation='main-session-separate-package');r=g.Runner(p,'adb','tools');events=[]
  r.verify=lambda:events.append('preflight');r.operator_receipt=lambda:events.append('receipt')
  def changed():events.append('post-device');raise g.Blocked('normal_app_identity_changed')
  r.device=changed
  with patch.object(g,'command',side_effect=lambda *a,**kw:events.append('command') or ''):
   with self.assertRaisesRegex(g.Blocked,'normal_app_identity_changed'):r.step(['synthetic-action'])
  self.assertEqual(['preflight','command','receipt','post-device'],events)
 def test_uid_parser_does_not_confuse_prefix_or_absence_with_exact_package(self):
  r=g.Runner(plan(),'adb','tools');r.shell=lambda *args:'package:'+g.TARGET+' uid:10002'
  self.assertIsNone(r.uid(g.NORMAL));self.assertEqual(10002,r.uid(g.TARGET))
  r.shell=lambda *args:'package:'+g.NORMAL+' uid:broken'
  with self.assertRaises(g.Blocked):r.uid(g.NORMAL)
 def test_mismatched_transferred_route_never_writes_device_configuration(self):
  p=plan();r=g.Runner(p,'adb','tools');r.verify=lambda:None
  r.installed=lambda package:{k:p['artifacts']['test' if package==g.TEST else 'target'][k] for k in ['package','sha256','version','signer']}
  credentials={'origin':p['endpoint']['origin'],'deployment':p['endpoint']['deployment'],'generation':p['endpoint']['generation'],'user':p['device']['user'],'username':'G_SYNTHETIC_USER','routing':{'mode':'tailscale-node','addresses':['100.64.12.35']}}
  r.step=lambda *a,**kw:(_ for _ in ()).throw(AssertionError('Configuration must not be transferred'))
  with patch.object(g,'private_json',return_value=credentials):
   with self.assertRaisesRegex(g.Blocked,'credential_routing_mismatch'):r.execute('run','unused')
 def test_shared_uid_and_wrong_authority_are_rejected_before_install(self):
  import zipfile
  with tempfile.TemporaryDirectory() as d:
   apk=Path(d)/'synthetic.apk'
   with zipfile.ZipFile(apk,'w') as z:z.writestr('classes.dex',b'G_SYNTHETIC')
   manifest='android:usesCleartextTraffic(1)=false\nandroid:allowBackup(2)=false\nandroid:authorities(3)="'+g.TARGET+'.updates"\nandroid:authorities(4)="'+g.TARGET+'.androidx-startup"'
   for bad in [manifest+'\nandroid:sharedUserId(5)="shared"',manifest.replace(g.TARGET+'.updates',g.NORMAL+'.updates')]:
    outputs=["package: name='"+g.TARGET+"' versionCode='13'\napplication-label:'SYNTHETIC PILOT'",bad,'certificate SHA-256 digest: '+'a'*64]
    with patch.object(g,'command',side_effect=outputs):
     with self.assertRaises(g.Blocked):g.artifact(apk,Path('tools'))

class ActualTLS(unittest.TestCase):
 def test_actual_tls_exact_node_dns_drift_untrusted_ca_and_wrong_hostname(self):
  with tempfile.TemporaryDirectory() as directory:
   root=Path(directory);key=root/'key.pem';cert=root/'cert.pem';host='pilot.synthetic-tail.ts.net'
   subprocess.run(['openssl','req','-x509','-newkey','rsa:2048','-nodes','-keyout',str(key),'-out',str(cert),'-days','1','-subj','/CN='+host,'-addext','subjectAltName=DNS:'+host],stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL,check=True)
   p=plan();seen=[]
   class Handler(http.server.BaseHTTPRequestHandler):
    def log_message(self,*args):pass
    def do_GET(self):
     seen.append(self.path);value={'deployment_id':p['endpoint']['deployment'],'generation':p['endpoint']['generation']} if self.path.endswith('/dataset') else {'contract_version':'0.4.5-draft','server_version':'0.8.9-alpha.6','mobile_sync_ready':False};raw=json.dumps(value).encode();self.send_response(200);self.send_header('Content-Length',str(len(raw)));self.end_headers();self.wfile.write(raw)
   class Server(http.server.ThreadingHTTPServer):
    def handle_error(self,*args):pass
   with Server(('127.0.0.1',0),Handler) as server:
    tls=ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER);tls.load_cert_chain(cert,key);server.socket=tls.wrap_socket(server.socket,server_side=True);threading.Thread(target=server.serve_forever,daemon=True).start()
    e=p['endpoint'];e.update(origin=f'https://{host}:{server.server_port}',routing=copy.deepcopy(ROUTE));r=g.Runner(p,'adb','tools');r.operator_receipt=lambda:None
    trust=ssl.create_default_context(cafile=str(cert));real_dns=socket.getaddrinfo;real_connect=socket.create_connection;connects=[];dns_answers=['100.64.12.34']
    def dns(name,port,*args,**kw):return [(socket.AF_INET,socket.SOCK_STREAM,6,'',(dns_answers.pop(0) if len(dns_answers)>1 else dns_answers[0],port))] if name==host else real_dns(name,port,*args,**kw)
    def connect(address,**kw):
     connects.append(address);return real_connect(('127.0.0.1',server.server_port),**kw)
    try:
     with patch.object(g.socket,'getaddrinfo',side_effect=dns),patch.object(g.socket,'create_connection',side_effect=connect),patch.object(g.ssl,'create_default_context',return_value=trust):r.endpoint()
     self.assertEqual(['/api/v1/dataset','/api/v1/capabilities'],seen);self.assertTrue(all(a[0]=='100.64.12.34' for a in connects))
     seen.clear();connects.clear();dns_answers[:]=['100.64.12.34','100.64.12.35']
     with patch.object(g.socket,'getaddrinfo',side_effect=dns),patch.object(g.socket,'create_connection',side_effect=connect),patch.object(g.ssl,'create_default_context',return_value=trust):
      with self.assertRaises(g.Blocked):r.endpoint()
     self.assertEqual(['/api/v1/dataset'],seen);self.assertEqual(1,len(connects))
     seen.clear();dns_answers[:]=['100.64.12.34']
     with patch.object(g.socket,'getaddrinfo',side_effect=dns),patch.object(g.socket,'create_connection',side_effect=connect):
      with self.assertRaises(ssl.SSLError):r.endpoint()
     self.assertEqual([],seen)
     host='wrong.synthetic-tail.ts.net';e['origin']=f'https://{host}:{server.server_port}'
     with patch.object(g.socket,'getaddrinfo',side_effect=dns),patch.object(g.socket,'create_connection',side_effect=connect),patch.object(g.ssl,'create_default_context',return_value=trust):
      with self.assertRaises(ssl.SSLError):r.endpoint()
     self.assertEqual([],seen)
    finally:server.shutdown()
