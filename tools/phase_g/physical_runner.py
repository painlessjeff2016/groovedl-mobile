#!/usr/bin/env python3
"""Guarded *physical-only* operator runner. Default plan performs no device change.
No reset/uninstall/trust modification/ADB reverse/arbitrary instrumentation path exists.
Private plan + independent acceptance + owner confirmation are all required for actions.
"""
import sys,argparse,hashlib,http.client,ipaddress,json,math,os,re,shlex,socket,ssl,stat,subprocess,tempfile,time,urllib.parse
from pathlib import Path
ROOT=Path(__file__).resolve().parents[2]
TARGET='org.groovedl.android.physicalpilot'
TEST=TARGET+'.test'
NORMAL='org.groovedl.android'
PIN='fe5ed58d7b0b38e69e45e6a6bfd42eaeb43c11bb'
BASELINE='1b582ad6eff45bf225bc30da16dad768b5fd8652'
ACTIONS=('plan','install-baseline','seed','upgrade','verify-upgrade','run','interactive','stop','collect')
class Blocked(Exception):pass
def need(value,reason):
 if not value:raise Blocked(reason)
def sha(data):return hashlib.sha256(data).hexdigest()
def package_names(output,prefix):
 result=set()
 for row in output.splitlines():
  match=re.fullmatch(r'package:([A-Za-z0-9_]+(?:\.[A-Za-z0-9_]+)+)',row)
  need(match and match[1].startswith(prefix) and match[1] not in result,'ambiguous_package_listing')
  result.add(match[1])
 return result
def package_uids(output,prefix,user):
 need(type(user) is int and user>=0,'invalid_uid_user')
 result={}
 for row in output.splitlines():
  match=re.fullmatch(r'package:([A-Za-z0-9_]+(?:\.[A-Za-z0-9_]+)+) uid:([1-9][0-9]*)',row)
  need(match and match[1].startswith(prefix) and match[1] not in result,'ambiguous_package_uid')
  uid=int(match[2])
  # Android application appIds exclude system, SDK-sandbox and isolated UIDs.
  need(uid//100000==user and 10000<=uid%100000<=19999,'non_app_or_wrong_user_uid')
  result[match[1]]=uid
 return result
def private_bytes(path):
 with os.fdopen(os.open(path,os.O_RDONLY|os.O_NOFOLLOW|os.O_NONBLOCK),'rb') as stream:
  info=os.fstat(stream.fileno());need(stat.S_ISREG(info.st_mode) and info.st_mode&0o077==0,'private_file_permissions')
  raw=stream.read(1048577);need(len(raw)<=1048576,'private_file_budget');return raw
def private_json(path):return json.loads(private_bytes(path))
def canonical_origin(value):
 u=urllib.parse.urlsplit(value)
 need(u.scheme=='https' and u.hostname and not u.username and not u.password and not u.query and not u.fragment and not u.path,'https_origin_required')
 need(u.hostname==u.hostname.lower() and u.hostname.isascii() and u.port!=443 and u.netloc==u.netloc.lower(),'canonical_origin_required')
 need(u.port is None or 1<=u.port<=65535,'canonical_origin_required')
 authority=('['+u.hostname+']') if ':' in u.hostname else u.hostname
 need(value=='https://'+authority+(':'+str(u.port) if u.port is not None else ''),'canonical_origin_required')
 need(not u.hostname.endswith(('.invalid','.test','.localhost')) and u.hostname!='localhost','physical_private_endpoint_required')
 return u.hostname,u.port or 443
PRIVATE=[ipaddress.ip_network(x) for x in ['10.0.0.0/8','172.16.0.0/12','192.168.0.0/16','fc00::/7']]
def private_address(value):
 address=ipaddress.ip_address(value);return '%' not in value and any(address.version==n.version and address in n for n in PRIVATE)
TAILNET=[ipaddress.ip_network(x) for x in ['100.64.0.0/10','fd7a:115c:a1e0::/48']]
def routing_policy(origin,routing):
 host,_=canonical_origin(origin)
 need(isinstance(routing,dict),'routing_policy_required')
 if routing.get('mode')=='rfc1918-ula':
  need(set(routing)=={'mode'},'unexpected_routing_fields');return None
 need(routing.get('mode')=='tailscale-node' and set(routing)=={'mode','addresses'},'routing_policy_required')
 need(re.fullmatch(r'[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.ts\.net',host),'exact_tailnet_hostname_required')
 values=routing.get('addresses');need(isinstance(values,list) and 1<=len(values)<=2 and all(isinstance(x,str) for x in values),'exact_node_addresses_required')
 addresses=[ipaddress.ip_address(x) for x in values]
 need(values==sorted(set(values)) and all(str(a)==v and '%' not in v for a,v in zip(addresses,values)),'canonical_node_addresses_required')
 need(len({a.version for a in addresses})==len(addresses) and all(any(a.version==n.version and a in n for n in TAILNET) for a in addresses),'exact_tailnet_node_required')
 return frozenset(addresses)
def reviewed_addresses(origin,routing,values):
 pins=routing_policy(origin,routing)
 need(values and all(isinstance(v,str) and '%' not in v for v in values),'endpoint_dns_empty_or_scoped')
 addresses={ipaddress.ip_address(v) for v in values}
 need(addresses and (addresses<=pins if pins is not None else all(private_address(str(v)) for v in addresses)),'endpoint_dns_outside_reviewed_route')
 return sorted(str(a) for a in addresses)
def approved(plan,approval,action,confirmation,now=None,allowed_actions=ACTIONS):
 need(action in allowed_actions and action!='plan','invalid_action')
 need(approval.get('schema')==1 and approval.get('plan_sha256')==sha(json.dumps(plan,sort_keys=True,separators=(',',':')).encode()),'approval_plan_mismatch')
 need(confirmation==approval['plan_sha256'],'explicit_owner_plan_confirmation_required')
 need(approval.get('source_commit')==plan['source_commit'] and approval.get('independent_acceptance') is True and approval.get('owner_device_endpoint_go') is True,'independent_and_owner_go_required')
 need(re.fullmatch(r'https://github.com/painlessjeff2016/GrooveDL-Server/issues/1#issuecomment-[0-9]+',approval.get('review_url','')),'review_record_required')
 now=int(time.time()) if now is None else now;expires=approval.get('expires_at')
 need(type(expires) is int and now<expires<=now+86400,'approval_expired_or_unbounded')
 need(action in approval.get('actions',[]),'action_not_approved')
def validate_plan(plan):
 need(isinstance(plan,dict) and plan.get('schema') in [2,3] and plan.get('server_commit')==PIN and re.fullmatch('[a-f0-9]{40}',plan.get('source_commit','')),'source_pin_required')
 need(plan.get('baseline_source')==BASELINE and plan.get('synthetic_only') is True and plan.get('live_sync_allowed') is False,'synthetic_gated_plan_required')
 d=plan.get('device',{});need(isinstance(d,dict),'device_policy_required');need(d.get('serial') and not d['serial'].startswith('emulator-'),'explicit_physical_serial_required')
 need(type(d.get('user')) is int and d['user']>=0,'explicit_user_required')
 need(d.get('isolation')=='dedicated-user' and d['user']>=10 or d.get('isolation') in ['spare-device','main-session-separate-package'] and d['user']==0,'explicit_isolation_mode_required')
 if d['isolation']=='main-session-separate-package':
  normal=d.get('normal_app',{})
  need(isinstance(normal,dict) and set(normal)=={'package','sha256','signer','version','uid'} and normal.get('package')==NORMAL,'normal_app_identity_required')
  need(all(isinstance(normal.get(k),str) and re.fullmatch('[a-f0-9]{64}',normal[k]) for k in ['sha256','signer']),'normal_app_identity_required')
  need(type(normal.get('version')) is int and normal['version']>0 and type(normal.get('uid')) is int and 10000<=normal['uid']<=19999,'normal_app_identity_required')
 else:need('normal_app' not in d,'normal_app_only_in_main_session_mode')
 need(re.fullmatch('[a-f0-9]{64}',d.get('fingerprint_sha256','')),'private_device_fingerprint_required')
 endpoint=plan.get('endpoint',{});need(isinstance(endpoint,dict),'endpoint_policy_required');canonical_origin(endpoint.get('origin',''))
 routing_policy(endpoint['origin'],endpoint.get('routing'))
 if endpoint['routing']['mode']=='tailscale-node':
  need(isinstance(endpoint.get('operator_receipt_path'),str) and Path(endpoint['operator_receipt_path']).is_absolute() and re.fullmatch('[a-f0-9]{64}',endpoint.get('operator_receipt_sha256','')),'bound_operator_receipt_required')
 bootstrap=plan.get('schema')==3 and plan.get('purpose')=='tls-bootstrap'
 if plan.get('schema')==3:need(plan.get('purpose') in ['tls-bootstrap','synthetic-pilot'],'explicit_plan_purpose_required')
 need(endpoint.get('staging_independently_reviewed') is True,'trusted_private_staging_not_ready')
 need(endpoint.get('normal_tls_go') is (False if bootstrap else True),'explicit_android_tls_stage_required')
 for name in ['deployment','generation']:need(re.fullmatch('[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}',endpoint.get(name,'')),'dataset_identity_required')
 need(re.fullmatch('sha256:[a-f0-9]{64}',endpoint.get('image','')),'reviewed_staging_image_required')
 if bootstrap:
  need(set(plan)=={'schema','purpose','source_commit','server_commit','baseline_source','synthetic_only','live_sync_allowed','device','endpoint','artifacts','bootstrap_seconds'},'bootstrap_fields_must_be_credential_free')
  need(type(plan.get('bootstrap_seconds')) is int and 30<=plan['bootstrap_seconds']<=120,'bounded_bootstrap_required')
  need(set(endpoint)=={'origin','deployment','generation','image','normal_tls_go','staging_independently_reviewed','routing','operator_receipt_path','operator_receipt_sha256'},'bootstrap_endpoint_fields_required')
  need(set(d)=={'serial','user','isolation','fingerprint_sha256'}|({'normal_app'} if d['isolation']=='main-session-separate-package' else set()),'bootstrap_device_fields_required')
  need(all(set(a)=={'path','package','sha256','version','signer'} for a in plan.get('artifacts',{}).values()),'bootstrap_artifact_fields_required')
  need(endpoint['routing']['mode']=='tailscale-node','bootstrap_exact_tailnet_required')
 else:
  if plan.get('schema')==3:
   proof=plan.get('tls_receipt',{});need(set(proof)=={'path','sha256'} and isinstance(proof['path'],str) and Path(proof['path']).is_absolute() and re.fullmatch('[a-f0-9]{64}',proof['sha256']),'successful_android_tls_receipt_required')
  validate_scope(plan)
 validate_artifacts(plan,bootstrap)
def validate_scope(plan):
 scope=plan.get('manual_scope',{});need(scope.get('favourite_keys')==['tido:track:G_SYNTHETIC_0','tido:track:G_SYNTHETIC_1'],'exact_synthetic_favourite_allowlist_required')
 need(type(scope.get('max_seconds')) is int and 30<=scope['max_seconds']<=600,'bounded_foreground_window_required')
 accounts=scope.get('accounts');need(isinstance(accounts,list) and 1<=len(accounts)<=2 and len(set(accounts))==len(accounts) and all(isinstance(x,str) and 0<len(x)<=256 for x in accounts),'reviewed_synthetic_accounts_required')
def validate_artifacts(plan,bootstrap=False):
 labels=['baseline','test'] if bootstrap else ['baseline','target','test']
 need(set(plan.get('artifacts',{}))==set(labels),'exact_artifact_pair_and_baseline_required')
 for label in labels:
  a=plan.get('artifacts',{}).get(label,{})
  need(a.get('package')==(TEST if label=='test' else TARGET),'production_or_unknown_package_refused')
  need(re.fullmatch('[a-f0-9]{64}',a.get('sha256','')) and re.fullmatch('[a-f0-9]{64}',a.get('signer','')),'artifact_hash_and_signer_required')
 need(len({a['signer'] for a in plan['artifacts'].values()})==1,'same_signer_pair_required')
 need(plan['artifacts']['baseline']['version']==13 and (bootstrap or plan['artifacts']['target']['version']==13),'unreviewed_version_change')
def command(args,input=None,timeout=120):
 p=subprocess.run([str(a) for a in args],input=input,stdout=subprocess.PIPE,stderr=subprocess.PIPE,timeout=timeout)
 need(p.returncode==0,'local_tool_or_device_command_failed');return p.stdout.decode()
def apk_identity(path,tools):
 p=Path(path);need(not p.is_symlink() and p.is_file(),'artifact_missing_or_symlink')
 badging=command([tools/'aapt2','dump','badging',p]);match=re.search(r"package: name='([^']+)' versionCode='([0-9]*)'",badging);need(match,'invalid_apk_manifest')
 manifest=command([tools/'aapt2','dump','xmltree',p,'--file','AndroidManifest.xml'])
 cert=command([tools/'apksigner','verify','--print-certs',p]);signers=re.findall(r'certificate SHA-256 digest: ([a-f0-9]{64})',cert);need(len(signers)==1,'ambiguous_signers')
 need('android:sharedUserId' not in manifest,'shared_uid_forbidden')
 return {'sha256':sha(p.read_bytes()),'package':match[1],'version':int(match[2] or 0),'signer':signers[0]},badging,manifest
def artifact(path,tools,test=False):
 import zipfile
 p=Path(path);identity,badging,manifest=apk_identity(p,tools)
 need(identity['package']==(TEST if test else TARGET),'wrong_pilot_package')
 with zipfile.ZipFile(p) as z:
  for name in z.namelist():
   if name.endswith('.dex'):
    data=z.read(name)
    banned=[b'PhaseEFixture',b'PhaseFProductTest',b'PhaseFRestartProbe',b'PhaseGCoexistenceProbe',b'X-Phase-E-Nonce',b'/_phase_e/',b'https://localhost:1844']
    if not test:banned += [b'PhaseGPhysicalPilotTest',b'PhaseGUpgradeTest',b'PhaseGPrivatePolicy',b'PhaseGTlsBootstrapTest',b'PhaseGTlsBootstrap',b'PhaseGTlsBootstrapRunner']
    need(not any(t in data for t in banned),'fixture_controller_in_wrong_apk')
 if test:
  need(re.search(r'android:targetPackage[^\n]*="'+re.escape(TARGET)+r'"',manifest),'incorrect_instrumentation_target')
  need(len(re.findall(r'android:targetPackage',manifest))==1 and re.search(r'android:name[^\n]*="org\.groovedl\.android\.PhaseGTlsBootstrapRunner"',manifest),'audited_physical_runner_required')
  need('android:authorities' not in manifest,'instrumentation_provider_forbidden')
 else:
  authorities=re.findall(r'android:authorities[^\n]*?="([^"]+)"',manifest)
  need(len(authorities)==2 and set(authorities)=={TARGET+'.updates',TARGET+'.androidx-startup'},'pilot_provider_authorities_required')
  for key in ['usesCleartextTraffic','allowBackup']:need(re.search(r'android:'+key+r'[^\n]*=(?:false|0x0)(?:\s|$)',manifest),'unsafe_network_or_backup_manifest')
  need('SYNTHETIC PILOT' in badging,'unmistakable_pilot_label_required')
 return identity
class Runner:
 def __init__(self,plan,adb,tools):
  self.plan=plan;self.adb=Path(adb);self.tools=Path(tools);self.expected=None;self.offline_stop=False
  self.authorization=None;self.halted=False;self.mutation_started=False
 def bind_approval(self,approval,action,confirmation):
  # A runner gets one immutable authorization. Reusing it never renews its budget.
  need(self.authorization is None and not self.halted,'approval_already_bound_or_halted')
  self.authorize(approval,action,confirmation)
  wall=time.time();mono=time.monotonic();remaining=approval['expires_at']-wall
  need(math.isfinite(wall) and math.isfinite(mono) and remaining>0,'approval_window_expired')
  self.deadline=min(getattr(self,'deadline',float('inf')),mono+remaining)
  self.authorization=(json.loads(json.dumps(approval)),action,confirmation)
  self.check_window()
 def authorize(self,approval,action,confirmation):approved(self.plan,approval,action,confirmation)
 def check_window(self):
  need(not self.halted,'runner_halted_after_failure')
  need(self.authorization is not None,'bound_approval_required')
  approval,action,confirmation=self.authorization
  try:
   wall=time.time();mono=time.monotonic()
   need(math.isfinite(wall) and math.isfinite(mono) and wall<approval['expires_at'] and mono<self.deadline,'approval_window_expired')
   self.authorize(approval,action,confirmation)
   wall=time.time();mono=time.monotonic()
   remaining=min(120,approval['expires_at']-wall,self.deadline-mono)
   need(math.isfinite(wall) and math.isfinite(mono) and remaining>0,'approval_window_expired')
   return remaining
  except BaseException:
   self.halted=True;raise
 def mutation_budget(self):
  remaining=self.check_window();need(remaining>0,'approval_window_expired');return remaining
 def complete(self):
  try:self.verify();self.check_window()
  except BaseException:
   self.halted=True;raise
 def publish_record(self,path,record,reserved_fd=None):
  # The public receipt path stays empty until serialization/fsync and all checks
  # finish in budget. Keep the reservation; a failed attempt must not look PASS.
  pending=None
  try:
   self.complete();raw=json.dumps(record,sort_keys=True).encode()
   if reserved_fd is None:reserved_fd=os.open(path,os.O_WRONLY|os.O_CREAT|os.O_EXCL|os.O_NOFOLLOW,0o600)
   with tempfile.NamedTemporaryFile(dir=path.parent,prefix='.g-receipt-',delete=False) as out:
    pending=Path(out.name);out.write(raw);out.flush();os.fsync(out.fileno())
   self.complete();self.check_window();os.replace(pending,path);pending=None
   # If publication itself crosses the deadline, atomically restore the empty
   # failed-attempt reservation. An already-started device action is not undone.
   try:self.check_window()
   except BaseException:
    with tempfile.NamedTemporaryFile(dir=path.parent,prefix='.g-failed-',delete=False) as out:
     pending=Path(out.name);out.write(b'{"status":"BLOCKED","physical_execution":"UNKNOWN_PARTIAL_EXECUTION_VERIFY_AND_STOP"}');out.flush();os.fsync(out.fileno())
    os.replace(pending,path);pending=None;raise
  finally:
   if reserved_fd is not None:os.close(reserved_fd)
   if pending is not None:pending.unlink()
 def shell(self,*args):return command([self.adb,'-s',self.plan['device']['serial'],'shell',*map(shlex.quote,map(str,args))])
 def artifacts(self):
  for name,a in self.plan['artifacts'].items():
   actual=artifact(a['path'],self.tools,name=='test')
   need(all(actual[k]==a[k] for k in actual),'artifact_changed')
 def device(self):
  serial=self.plan['device']['serial'];rows=command([self.adb,'devices']).splitlines()
  need(sum(line.split()==[serial,'device'] for line in rows)==1,'device_missing_unauthorized_or_ambiguous')
  need(self.shell('getprop','ro.kernel.qemu').strip()!='1','physical_runner_refuses_emulators')
  need(sha(self.shell('getprop','ro.build.fingerprint').strip().encode())==self.plan['device']['fingerprint_sha256'],'device_identity_changed')
  need(self.shell('am','get-current-user').strip()==str(self.plan['device']['user']),'selected_android_user_not_foreground')
  users=[int(x) for x in re.findall(r'UserInfo\{([0-9]+):',self.shell('pm','list','users'))];need(self.plan['device']['user'] in users,'user_missing')
  need(len(set(users))==len(users),'ambiguous_user_listing')
  selected=None
  for user in users:
   packages=package_names(self.shell('pm','list','packages','--user',user,TARGET),TARGET)
   need(packages<={TARGET,TEST},'ambiguous_package_prefix')
   if user!=self.plan['device']['user']:need(not packages,'target_shared_with_another_user')
   else:selected=packages
  pilot_uids=self.uids(TARGET)
  need(set(pilot_uids)==selected,'pilot_uid_listing_mismatch')
  need(len(set(pilot_uids.values()))==len(pilot_uids),'pilot_test_uid_collision')
  if self.plan['device']['isolation']=='main-session-separate-package':
   expected=self.plan['device']['normal_app']
   normal_uids=self.uids(NORMAL)
   need(self.installed(NORMAL)=={k:expected[k] for k in ['sha256','package','version','signer']} and normal_uids.get(NORMAL)==expected['uid'],'normal_app_identity_changed')
   need({p:u for p,u in normal_uids.items() if p.startswith(TARGET)}==pilot_uids,'pilot_uid_queries_disagree')
   need(expected['uid'] not in pilot_uids.values(),'pilot_shares_normal_uid')
 def uids(self,prefix):
  return package_uids(self.shell('pm','list','packages','-U','--user',self.plan['device']['user'],prefix),prefix,self.plan['device']['user'])
 def uid(self,package):
  return self.uids(package).get(package)
 def installed(self,package):
  listed=self.shell('pm','list','packages','--user',self.plan['device']['user'],package).splitlines()
  if 'package:'+package not in listed:return None
  raw=self.shell('pm','path','--user',self.plan['device']['user'],package).strip()
  if not raw:return None
  lines=raw.splitlines();need(len(lines)==1 and lines[0].startswith('package:/data/app/') and lines[0].endswith('.apk'),'unexpected_installed_split_or_path')
  with tempfile.TemporaryDirectory(prefix='g-installed-') as d:
   path=Path(d)/'base.apk';command([self.adb,'-s',self.plan['device']['serial'],'pull',lines[0][8:],path])
   if package==NORMAL:
    identity,_,_=apk_identity(path,self.tools);need(identity['package']==NORMAL,'normal_package_mismatch');return identity
   return artifact(path,self.tools,package==TEST)
 def operator_receipt(self):
  e=self.plan['endpoint']
  if e['routing']['mode']!='tailscale-node':return
  raw=private_bytes(e['operator_receipt_path']);need(sha(raw)==e['operator_receipt_sha256'],'operator_receipt_changed');r=json.loads(raw)
  need(isinstance(r,dict) and r.get('server_commit')==PIN and r.get('origin')==e['origin'] and r.get('image_config')==e['image'] and r.get('dataset')=={'deployment_id':e['deployment'],'generation':e['generation']},'operator_receipt_identity_mismatch')
  need(r.get('tailnet_addresses')==e['routing']['addresses'] and r.get('linux_default_tls')=='PASS' and r.get('live_sync_allowed') is False,'operator_receipt_route_mismatch')
 def endpoint(self):
  e=self.plan['endpoint'];host,port=canonical_origin(e['origin'])
  # Pin an allowed IP for this exchange while keeping normal hostname/CA validation.
  for path in ['/api/v1/dataset','/api/v1/capabilities']:
   self.operator_receipt()
   ips=reviewed_addresses(e['origin'],e['routing'],[x[4][0] for x in socket.getaddrinfo(host,port,type=socket.SOCK_STREAM)])
   connection=http.client.HTTPSConnection(host,port,context=ssl.create_default_context(),timeout=15)
   raw=socket.create_connection((ips[0],port),timeout=15)
   try:
    connection.sock=ssl.create_default_context().wrap_socket(raw,server_hostname=host)
    connection.request('GET',path,headers={'Cache-Control':'no-store'});response=connection.getresponse();need(response.status==200,'endpoint_redirect_or_failure')
    body=response.read(20971521);need(len(body)<=20971520,'endpoint_response_budget');value=json.loads(body)
    if path.endswith('/dataset'):need(value=={'deployment_id':e['deployment'],'generation':e['generation']},'endpoint_dataset_changed')
    else:need(value.get('contract_version')=='0.4.5-draft' and value.get('server_version')=='0.8.9-alpha.6' and value.get('mobile_sync_ready') is False,'endpoint_contract_changed')
   finally:connection.close();raw.close()
 def tls_receipt(self):
  if self.plan.get('schema')==3 and self.plan.get('purpose')=='synthetic-pilot':
   from bootstrap_receipt import validate_receipt
   proof=self.plan['tls_receipt'];raw=private_bytes(proof['path']);need(sha(raw)==proof['sha256'],'tls_receipt_changed');validate_receipt(self.plan,json.loads(raw))
 def verify(self):
  self.tls_receipt()
  validate_plan(self.plan);need(command(['git','-C',ROOT,'rev-parse','HEAD']).strip()==self.plan['source_commit'],'runner_source_commit_changed');need(not command(['git','-C',ROOT,'status','--porcelain','--untracked-files=no']).strip(),'runner_source_dirty');self.operator_receipt();self.artifacts();self.device();
  if not self.offline_stop:self.endpoint()
  if self.expected is not None:
   for package,expected in self.expected.items():need(self.installed(package)==expected,'installed_pair_changed_between_steps')
 def step(self,args,input=None):
  # Recheck artifacts, selected user/device, cross-user isolation and endpoint before EVERY mutation.
  try:
   self.check_window();self.verify()
   argv=[self.adb,'-s',self.plan['device']['serial'],*args]
   budget=self.mutation_budget() # Last check AFTER slow preflight; no I/O before dispatch.
   self.mutation_started=True
   result=command(argv,input=input,timeout=budget)
   self.check_window();self.operator_receipt();self.device();self.check_window()
   return result
  except BaseException:
   self.halted=True;raise
 def instrument(self,cls,extra=()):
  result=self.step(['shell','am','instrument','-w','--user',str(self.plan['device']['user']),'-e','class','org.groovedl.android.'+cls,*extra,TEST+'/org.groovedl.android.PhaseGTlsBootstrapRunner'])
  need('OK (' in result and 'FAILURES' not in result and 'INSTRUMENTATION_FAILED' not in result,'instrumentation_failed')
  return result
 def execute(self,action,credentials=None):
  self.offline_stop=action=='stop';self.verify();target=self.installed(TARGET);test=self.installed(TEST);self.expected={TARGET:target,TEST:test};a=self.plan['artifacts'];user=str(self.plan['device']['user'])
  def known(value,names):return value is not None and any(all(value[k]==a[n][k] for k in value) for n in names)
  if self.plan.get('schema')==3:need(self.plan.get('purpose')=='synthetic-pilot' and action!='install-baseline','bootstrap_install_only_in_bootstrap_runner')
  if action=='install-baseline':
   need(target is None and test is None,'refuse_existing_package_for_initial_install')
   self.step(['install','--user',user,a['baseline']['path']]);self.expected[TARGET]={k:a['baseline'][k] for k in ['sha256','package','version','signer']};self.step(['install','--user',user,a['test']['path']]);self.expected[TEST]={k:a['test'][k] for k in ['sha256','package','version','signer']};self.verify()
  elif action=='upgrade':
   need(known(target,['baseline']) and known(test,['test']),'upgrade_requires_exact_reviewed_baseline_pair')
   self.step(['install','--user',user,'-r',a['target']['path']]);self.expected[TARGET]={k:a['target'][k] for k in ['sha256','package','version','signer']};self.verify()
  elif action in ['seed','verify-upgrade']:
   need(known(target,['baseline'] if action=='seed' else ['target']) and known(test,['test']),'wrong_upgrade_stage')
   self.instrument('PhaseGUpgradeTest',['-e','phaseGUpgrade','seed' if action=='seed' else 'verify'])
  elif action in ['run','interactive']:
   need(known(target,['target']) and known(test,['test']),'matching_target_test_pair_required')
   c=private_json(credentials);need(c.get('origin')==self.plan['endpoint']['origin'] and c.get('deployment')==self.plan['endpoint']['deployment'] and c.get('generation')==self.plan['endpoint']['generation'],'credential_endpoint_mismatch')
   need(c.get('user')==self.plan['device']['user'] and re.fullmatch('G_[a-zA-Z0-9_]{8,60}',c.get('username','')),'synthetic_account_required')
   need(c.get('routing')==self.plan['endpoint']['routing'],'credential_routing_mismatch')
   need(re.fullmatch('[a-f0-9]{64}',self.plan['endpoint'].get('operator_receipt_sha256','')),'reviewed_operator_receipt_required')
   scope=self.plan['manual_scope'];need(c.get('allowed_favourite_keys')==scope['favourite_keys'] and c.get('allowed_accounts')==scope['accounts'] and c.get('account') in scope['accounts'] and c.get('max_seconds')==scope['max_seconds'],'credential_scope_mismatch')
   # run-as syntax is validated separately on the reserved disposable emulator, never guessed on a phone.
   script='umask 077; mkdir -p no_backup/phase-g; cat > no_backup/phase-g/config.json'
   self.step(['shell','-T',shlex.join(['run-as',TARGET,'--user',user,'sh','-c',script])],json.dumps(c).encode())
   self.instrument('PhaseGPhysicalGateTest');self.instrument('PhaseGPhysicalPilotTest',['-e','phaseGGo','confirmed','-e','phaseGMode',action])
  elif action=='stop':
   need(known(target,['baseline','target']),'unknown_target_refuse_stop')
   self.step(['shell','am','force-stop','--user',user,TARGET])
  elif action=='collect':
   need(known(target,['target']) and known(test,['test']),'matching_target_test_pair_required')
   self.instrument('PhaseGPhysicalEvidenceTest')
   # Read only this audited, fixed sanitized record. Never pull config/vault/database/raw HTTP.
   self.verify();raw=self.shell('run-as',TARGET,'--user',user,'cat','no_backup/phase-g/evidence.json')
   record=json.loads(raw);need(set(record)=={'schema','sdk','security_patch','fingerprint_sha256','keystore','screen_lock','key_invalidation','power_loss','synthetic_only'},'unexpected_evidence_fields')
   self.complete()
   return record
  else:raise Blocked('unsupported_action')
def main():
 p=argparse.ArgumentParser(description=__doc__);p.add_argument('action',choices=ACTIONS);p.add_argument('--plan',type=Path,required=True);p.add_argument('--approval',type=Path);p.add_argument('--confirm-plan-sha',default='');p.add_argument('--adb',type=Path,required=True);p.add_argument('--build-tools',type=Path,required=True);p.add_argument('--credentials',type=Path);p.add_argument('--offline',action='store_true');p.add_argument('--evidence-out',type=Path);a=p.parse_args();os.umask(0o077);authorized=False
 try:
  plan=private_json(a.plan);validate_plan(plan);need(plan.get('schema')==3 and plan.get('purpose')=='synthetic-pilot','staged_pilot_plan_required');runner=Runner(plan,a.adb,a.build_tools);runner.artifacts()
  if a.action=='plan':
   if not a.offline:runner.verify()
   print(json.dumps({'status':'PLAN_ONLY','device_change':False,'plan_sha256':sha(json.dumps(plan,sort_keys=True,separators=(',',':')).encode()),'physical_execution':'NOT_RUN'}));return
  need(not a.offline and a.approval,'independent_and_owner_go_required');runner.bind_approval(private_json(a.approval),a.action,a.confirm_plan_sha);authorized=True
  if a.action=='collect':need(a.evidence_out and not a.evidence_out.exists() and not a.evidence_out.is_symlink() and a.evidence_out.parent.resolve()==a.plan.parent.resolve(),'private_new_evidence_destination_required')
  record=runner.execute(a.action,a.credentials)
  if a.action=='collect':
   runner.publish_record(a.evidence_out,record)
  else:runner.complete();runner.check_window()
  print(json.dumps({'status':'WINDOW_ENDED_MATRIX_NOT_VERIFIED' if a.action=='interactive' else 'PASS','action':a.action,'synthetic_only':True,'live_sync_allowed':False}))
 except (Blocked,ValueError,OSError,KeyError,TypeError,subprocess.SubprocessError) as failure:
  # No exception repr: it may contain a private serial/origin/password or command args.
  print(json.dumps({'status':'BLOCKED','action':a.action,'device_change_authorized':authorized,'physical_execution':'UNKNOWN_PARTIAL_EXECUTION_VERIFY_AND_STOP' if authorized else 'NOT_RUN','reason':str(failure) if isinstance(failure,Blocked) else 'local_preflight_or_execution_error'}));raise SystemExit(2)
if __name__=='__main__':
 sys.modules['physical_runner']=sys.modules[__name__]
 main()

