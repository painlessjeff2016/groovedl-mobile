#!/usr/bin/env python3
"""Guarded *physical-only* operator runner. Default plan performs no device change.
No reset/uninstall/trust modification/ADB reverse/arbitrary instrumentation path exists.
Private plan + independent acceptance + owner confirmation are all required for actions.
"""
import argparse,hashlib,http.client,ipaddress,json,os,re,shlex,socket,ssl,subprocess,tempfile,time,urllib.parse
from pathlib import Path
ROOT=Path(__file__).resolve().parents[2]
TARGET='org.groovedl.android.physicalpilot'
TEST=TARGET+'.test'
PIN='24ba7894049c2684775121bd0989be40372f3b49'
BASELINE='1b582ad6eff45bf225bc30da16dad768b5fd8652'
ACTIONS=('plan','install-baseline','seed','upgrade','verify-upgrade','run','interactive','stop','collect')
class Blocked(Exception):pass
def need(value,reason):
 if not value:raise Blocked(reason)
def sha(data):return hashlib.sha256(data).hexdigest()
def private_json(path):
 p=Path(path);need(not p.is_symlink() and p.is_file() and p.stat().st_mode&0o077==0,'private_file_permissions')
 return json.loads(p.read_text())
def canonical_origin(value):
 u=urllib.parse.urlsplit(value)
 need(u.scheme=='https' and u.hostname and not u.username and not u.password and not u.query and not u.fragment and not u.path,'https_origin_required')
 need(u.hostname==u.hostname.lower() and u.hostname.isascii() and u.port!=443 and u.netloc==u.netloc.lower(),'canonical_origin_required')
 need(not u.hostname.endswith(('.invalid','.test','.localhost')) and u.hostname!='localhost','physical_private_endpoint_required')
 return u.hostname,u.port or 443
PRIVATE=[ipaddress.ip_network(x) for x in ['10.0.0.0/8','172.16.0.0/12','192.168.0.0/16','fc00::/7']]
def private_address(value):
 address=ipaddress.ip_address(value.split('%')[0]);return any(address.version==n.version and address in n for n in PRIVATE)
def approved(plan,approval,action,confirmation,now=None):
 need(action in ACTIONS and action!='plan','invalid_action')
 need(approval.get('schema')==1 and approval.get('plan_sha256')==sha(json.dumps(plan,sort_keys=True,separators=(',',':')).encode()),'approval_plan_mismatch')
 need(confirmation==approval['plan_sha256'],'explicit_owner_plan_confirmation_required')
 need(approval.get('source_commit')==plan['source_commit'] and approval.get('independent_acceptance') is True and approval.get('owner_device_endpoint_go') is True,'independent_and_owner_go_required')
 need(re.fullmatch(r'https://github.com/painlessjeff2016/GrooveDL-Server/issues/1#issuecomment-[0-9]+',approval.get('review_url','')),'review_record_required')
 now=int(time.time()) if now is None else now;expires=approval.get('expires_at')
 need(type(expires) is int and now<expires<=now+86400,'approval_expired_or_unbounded')
 need(action in approval.get('actions',[]),'action_not_approved')
def validate_plan(plan):
 need(plan.get('schema')==1 and plan.get('server_commit')==PIN and re.fullmatch('[a-f0-9]{40}',plan.get('source_commit','')),'source_pin_required')
 need(plan.get('baseline_source')==BASELINE and plan.get('synthetic_only') is True and plan.get('live_sync_allowed') is False,'synthetic_gated_plan_required')
 d=plan.get('device',{});need(d.get('serial') and not d['serial'].startswith('emulator-'),'explicit_physical_serial_required')
 need(type(d.get('user')) is int and d['user']>=0,'explicit_user_required')
 need(d.get('isolation')=='dedicated-user' and d['user']>=10 or d.get('isolation')=='spare-device' and d['user']==0,'dedicated_user_or_spare_device_required')
 need(re.fullmatch('[a-f0-9]{64}',d.get('fingerprint_sha256','')),'private_device_fingerprint_required')
 endpoint=plan.get('endpoint',{});canonical_origin(endpoint.get('origin',''))
 need(endpoint.get('normal_tls_go') is True and endpoint.get('staging_independently_reviewed') is True,'trusted_private_staging_not_ready')
 for name in ['deployment','generation']:need(re.fullmatch('[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}',endpoint.get(name,'')),'dataset_identity_required')
 need(re.fullmatch('sha256:[a-f0-9]{64}',endpoint.get('image','')),'reviewed_staging_image_required')
 scope=plan.get('manual_scope',{});need(scope.get('favourite_keys')==['tido:track:G_SYNTHETIC_0','tido:track:G_SYNTHETIC_1'],'exact_synthetic_favourite_allowlist_required')
 need(type(scope.get('max_seconds')) is int and 30<=scope['max_seconds']<=600,'bounded_foreground_window_required')
 accounts=scope.get('accounts');need(isinstance(accounts,list) and 1<=len(accounts)<=2 and len(set(accounts))==len(accounts) and all(isinstance(x,str) and 0<len(x)<=256 for x in accounts),'reviewed_synthetic_accounts_required')
 need(set(plan.get('artifacts',{}))=={'baseline','target','test'},'exact_artifact_pair_and_baseline_required')
 for label in ['baseline','target','test']:
  a=plan.get('artifacts',{}).get(label,{})
  need(a.get('package')==(TEST if label=='test' else TARGET),'production_or_unknown_package_refused')
  need(re.fullmatch('[a-f0-9]{64}',a.get('sha256','')) and re.fullmatch('[a-f0-9]{64}',a.get('signer','')),'artifact_hash_and_signer_required')
 need(len({a['signer'] for a in plan['artifacts'].values()})==1,'same_signer_pair_required')
 need(plan['artifacts']['baseline']['version']==plan['artifacts']['target']['version']==13,'unreviewed_version_change')
def command(args,input=None):
 p=subprocess.run([str(a) for a in args],input=input,stdout=subprocess.PIPE,stderr=subprocess.PIPE,timeout=120)
 need(p.returncode==0,'local_tool_or_device_command_failed');return p.stdout.decode()
def artifact(path,tools,test=False):
 import zipfile
 p=Path(path);need(not p.is_symlink() and p.is_file(),'artifact_missing_or_symlink')
 badging=command([tools/'aapt2','dump','badging',p]);match=re.search(r"package: name='([^']+)' versionCode='([0-9]*)'",badging);need(match and (match[2] or test),'invalid_apk_manifest')
 manifest=command([tools/'aapt2','dump','xmltree',p,'--file','AndroidManifest.xml'])
 cert=command([tools/'apksigner','verify','--print-certs',p]);signers=re.findall(r'certificate SHA-256 digest: ([a-f0-9]{64})',cert);need(len(signers)==1,'ambiguous_signers')
 with zipfile.ZipFile(p) as z:
  for name in z.namelist():
   if name.endswith('.dex'):
    data=z.read(name)
    banned=[b'PhaseEFixture',b'PhaseFProductTest',b'PhaseFRestartProbe',b'X-Phase-E-Nonce',b'/_phase_e/',b'https://localhost:1844']
    if not test:banned += [b'PhaseGPhysicalPilotTest',b'PhaseGUpgradeTest']
    need(not any(t in data for t in banned),'fixture_controller_in_wrong_apk')
 if test:need(re.search(r'android:targetPackage[^\n]*="'+re.escape(TARGET)+r'"',manifest),'incorrect_instrumentation_target')
 else:
  for key in ['usesCleartextTraffic','allowBackup']:need(re.search(r'android:'+key+r'[^\n]*=(?:false|0x0)(?:\s|$)',manifest),'unsafe_network_or_backup_manifest')
  need('SYNTHETIC PILOT' in badging,'unmistakable_pilot_label_required')
 return {'sha256':sha(p.read_bytes()),'package':match[1],'version':int(match[2] or 0),'signer':signers[0]}
class Runner:
 def __init__(self,plan,adb,tools):self.plan=plan;self.adb=Path(adb);self.tools=Path(tools);self.expected=None;self.offline_stop=False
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
  for user in users:
   listed=self.shell('pm','list','packages','--user',user,TARGET).splitlines()
   packages={line.removeprefix('package:') for line in listed if line.startswith('package:')}
   need(packages<={TARGET,TEST},'ambiguous_package_prefix')
   if user!=self.plan['device']['user']:need(not packages,'target_shared_with_another_user')
 def installed(self,package):
  listed=self.shell('pm','list','packages','--user',self.plan['device']['user'],package).splitlines()
  if 'package:'+package not in listed:return None
  raw=self.shell('pm','path','--user',self.plan['device']['user'],package).strip()
  if not raw:return None
  lines=raw.splitlines();need(len(lines)==1 and lines[0].startswith('package:/data/app/') and lines[0].endswith('.apk'),'unexpected_installed_split_or_path')
  with tempfile.TemporaryDirectory(prefix='g-installed-') as d:
   path=Path(d)/'base.apk';command([self.adb,'-s',self.plan['device']['serial'],'pull',lines[0][8:],path]);return artifact(path,self.tools,package==TEST)
 def endpoint(self):
  e=self.plan['endpoint'];host,port=canonical_origin(e['origin'])
  ips={x[4][0] for x in socket.getaddrinfo(host,port,type=socket.SOCK_STREAM)};need(ips and all(private_address(x) for x in ips),'endpoint_not_private')
  # Pin an allowed IP for this exchange while keeping normal hostname/CA validation.
  for path in ['/api/v1/dataset','/api/v1/capabilities']:
   connection=http.client.HTTPSConnection(host,port,context=ssl.create_default_context(),timeout=15)
   raw=socket.create_connection((sorted(ips)[0],port),timeout=15)
   connection.sock=ssl.create_default_context().wrap_socket(raw,server_hostname=host)
   try:
    connection.request('GET',path,headers={'Cache-Control':'no-store'});response=connection.getresponse();need(response.status==200,'endpoint_redirect_or_failure')
    body=response.read(20971521);need(len(body)<=20971520,'endpoint_response_budget');value=json.loads(body)
    if path.endswith('/dataset'):need(value=={'deployment_id':e['deployment'],'generation':e['generation']},'endpoint_dataset_changed')
    else:need(value.get('contract_version')=='0.4.5-draft' and value.get('server_version')=='0.8.9-alpha.6' and value.get('mobile_sync_ready') is False,'endpoint_contract_changed')
   finally:connection.close()
 def verify(self):
  validate_plan(self.plan);need(command(['git','-C',ROOT,'rev-parse','HEAD']).strip()==self.plan['source_commit'],'runner_source_commit_changed');need(not command(['git','-C',ROOT,'status','--porcelain','--untracked-files=no']).strip(),'runner_source_dirty');self.artifacts();self.device();
  if not self.offline_stop:self.endpoint()
  if self.expected is not None:
   for package,expected in self.expected.items():need(self.installed(package)==expected,'installed_pair_changed_between_steps')
 def step(self,args,input=None):
  # Recheck artifacts, selected user/device, cross-user isolation and endpoint before EVERY mutation.
  self.verify();return command([self.adb,'-s',self.plan['device']['serial'],*args],input=input)
 def instrument(self,cls,extra=()):
  result=self.step(['shell','am','instrument','-w','--user',str(self.plan['device']['user']),'-e','class','org.groovedl.android.'+cls,*extra,TEST+'/androidx.test.runner.AndroidJUnitRunner'])
  need('OK (' in result and 'FAILURES' not in result and 'INSTRUMENTATION_FAILED' not in result,'instrumentation_failed')
  return result
 def execute(self,action,credentials=None):
  self.offline_stop=action=='stop';self.verify();target=self.installed(TARGET);test=self.installed(TEST);self.expected={TARGET:target,TEST:test};a=self.plan['artifacts'];user=str(self.plan['device']['user'])
  def known(value,names):return value is not None and any(all(value[k]==a[n][k] for k in value) for n in names)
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
   return record
  else:raise Blocked('unsupported_action')
def main():
 p=argparse.ArgumentParser(description=__doc__);p.add_argument('action',choices=ACTIONS);p.add_argument('--plan',type=Path,required=True);p.add_argument('--approval',type=Path);p.add_argument('--confirm-plan-sha',default='');p.add_argument('--adb',type=Path,required=True);p.add_argument('--build-tools',type=Path,required=True);p.add_argument('--credentials',type=Path);p.add_argument('--offline',action='store_true');p.add_argument('--evidence-out',type=Path);a=p.parse_args();os.umask(0o077);authorized=False
 try:
  plan=private_json(a.plan);validate_plan(plan);runner=Runner(plan,a.adb,a.build_tools);runner.artifacts()
  if a.action=='plan':
   if not a.offline:runner.verify()
   print(json.dumps({'status':'PLAN_ONLY','device_change':False,'plan_sha256':sha(json.dumps(plan,sort_keys=True,separators=(',',':')).encode()),'physical_execution':'NOT_RUN'}));return
  need(not a.offline and a.approval,'independent_and_owner_go_required');approved(plan,private_json(a.approval),a.action,a.confirm_plan_sha);authorized=True
  if a.action=='collect':need(a.evidence_out and not a.evidence_out.exists() and not a.evidence_out.is_symlink() and a.evidence_out.parent.resolve()==a.plan.parent.resolve(),'private_new_evidence_destination_required')
  record=runner.execute(a.action,a.credentials)
  if a.action=='collect':
   with a.evidence_out.open('x') as out:json.dump(record,out,sort_keys=True)
  print(json.dumps({'status':'WINDOW_ENDED_MATRIX_NOT_VERIFIED' if a.action=='interactive' else 'PASS','action':a.action,'synthetic_only':True,'live_sync_allowed':False}))
 except (Blocked,ValueError,OSError,KeyError,TypeError,subprocess.SubprocessError) as failure:
  # No exception repr: it may contain a private serial/origin/password or command args.
  print(json.dumps({'status':'BLOCKED','action':a.action,'device_change_authorized':authorized,'physical_execution':'UNKNOWN_PARTIAL_EXECUTION_VERIFY_AND_STOP' if authorized else 'NOT_RUN','reason':str(failure) if isinstance(failure,Blocked) else 'local_preflight_or_execution_error'}));raise SystemExit(2)
if __name__=='__main__':main()
