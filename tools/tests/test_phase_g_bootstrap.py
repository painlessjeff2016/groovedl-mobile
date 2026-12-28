"""Synthetic inputs only; no real ADB, credentials, host or personal storage."""
import copy,importlib.util,json,sys,tempfile,time,unittest
from pathlib import Path
from unittest.mock import patch
from test_phase_g_guards import g,plan,approval,grant
sys.path.insert(0,str(g.ROOT/'tools/phase_g'))
sys.modules['physical_runner']=g
import bootstrap_runner as b
import bootstrap_receipt as proof
# Use the same module instance as the existing UID regressions.
b.g=g;proof.validate_plan=g.validate_plan
from test_phase_g_uid_evidence import SyntheticDevice

def bootstrap():
 p=plan();p.update(schema=3,purpose='tls-bootstrap',bootstrap_seconds=120);p.pop('manual_scope');p['artifacts'].pop('target')
 p['endpoint'].update(origin='https://pilot.synthetic-tail.ts.net:9443',routing={'mode':'tailscale-node','addresses':['100.64.12.34']},normal_tls_go=False,operator_receipt_path='/G_PRIVATE_RECEIPT');return p

def receipt(p):
 return {'schema':1,'bootstrap_plan':p,'bootstrap_plan_sha256':proof.digest(p),'status':'PASS','completed_at':1000,'probe':{'schema':1,'result':'PASS','plan_sha256':proof.digest(p),'default_android_tls':True,'requests':2,'credentials_sent':False,'music_data_writes':False}}
def pilot(p,r):
 f=plan();f.update(schema=3,purpose='synthetic-pilot',tls_receipt={'path':'/G_TLS_RECEIPT','sha256':'d'*64});f['endpoint']=p['endpoint']|{'normal_tls_go':True};f['artifacts'].update(p['artifacts']);return f

class BootstrapGuards(unittest.TestCase):
 def test_shared_synthetic_fixture_matches_executable_contract(self):
  fixture=json.loads((g.ROOT/'tools/phase_g/fixtures/tls-bootstrap-plan-v1.json').read_text());self.assertEqual(bootstrap(),fixture);g.validate_plan(fixture)
 def test_bootstrap_has_no_credentials_scope_or_target(self):
  p=bootstrap();g.validate_plan(p)
  for key in ['credentials','username','manual_scope','password','tls_receipt']:
   bad=copy.deepcopy(p);bad[key]='G_SYNTHETIC_SECRET'
   with self.assertRaises(g.Blocked):g.validate_plan(bad)
  for location in ['device','artifacts']:
   bad=copy.deepcopy(p)
   (bad['device'] if location=='device' else bad['artifacts']['test'])['password']='G_SYNTHETIC_SECRET'
   with self.assertRaises(g.Blocked):g.validate_plan(bad)
  for key,value in [('normal_tls_go',True),('staging_independently_reviewed',False),('routing',{'mode':'rfc1918-ula'})]:
   bad=copy.deepcopy(p);bad['endpoint'][key]=value
   with self.assertRaises(g.Blocked):g.validate_plan(bad)
  for value in [True,0,29,121]:
   bad=copy.deepcopy(p);bad['bootstrap_seconds']=value
   with self.assertRaises(g.Blocked):g.validate_plan(bad)
 def test_action_lists_expiry_hash_and_owner_are_separate(self):
  p=bootstrap();a=approval(p);a['actions']=['install-bootstrap','probe-tls','stop'];b.authorize(p,a,'probe-tls',proof.digest(p),now=1000)
  for action in ['seed','upgrade','run','interactive','collect','install-baseline']:
   with self.assertRaises(g.Blocked):b.authorize(p,a,action,proof.digest(p),now=1000)
  for change in [{'expires_at':1121},{'actions':['probe-tls','seed']},{'owner_device_endpoint_go':False},{'independent_acceptance':False},{'plan_sha256':'a'*64}]:
   with self.assertRaises(g.Blocked):b.authorize(p,a|change,'probe-tls',proof.digest(p),now=1000)
 def test_full_pilot_requires_exact_fresh_receipt_and_context(self):
  p=bootstrap();r=receipt(p);f=pilot(p,r);g.validate_plan(f);proof.validate_receipt(f,r,now=1100)
  for field in ['source_commit','device','endpoint','artifacts']:
   bad=copy.deepcopy(f)
   if field=='source_commit':bad[field]='e'*40
   elif field=='device':bad[field]['serial']='OTHER_SYNTHETIC_SERIAL'
   elif field=='endpoint':bad[field]['generation']='00000000-0000-4000-8000-000000000012'
   else:bad[field]['test']['sha256']='e'*64
   with self.assertRaises(g.Blocked):proof.validate_receipt(bad,r,now=1100)
  for now in [999,87401]:
   with self.assertRaises(g.Blocked):proof.validate_receipt(f,r,now=now)
  for change in [{'credentials_sent':True},{'music_data_writes':True},{'default_android_tls':False},{'requests':3},{'schema':True},{'extra':'private'}]:
   bad=copy.deepcopy(r);bad['probe'].update(change)
   with self.assertRaises(g.Blocked):proof.validate_receipt(f,bad,now=1100)
 def test_full_runner_rechecks_receipt_hash_each_time(self):
  p=bootstrap();r=receipt(p);f=pilot(p,r);runner=g.Runner(f,'synthetic','synthetic')
  raw=json.dumps(r).encode();f['tls_receipt']['sha256']=g.sha(raw)
  with patch('bootstrap_receipt.time.time',return_value=1100),patch.object(g,'private_bytes',return_value=raw):runner.tls_receipt()
  with patch.object(g,'private_bytes',return_value=b'{}'):
   with self.assertRaises(g.Blocked):runner.tls_receipt()
 def test_probe_transfer_is_allowlisted_and_no_next_step_on_failure(self):
  p=bootstrap();runner=b.Bootstrap(p,'synthetic','synthetic');runner.verify=lambda:None
  runner.installed=lambda pkg:{k:p['artifacts']['test' if pkg==g.TEST else 'baseline'][k] for k in ['sha256','package','version','signer']}
  calls=[]
  def step(args,input=None):calls.append((args,json.loads(input)));return ''
  runner.shell=lambda *args:'100.00 10.00';runner.step=step;runner.instrument=lambda *args:(_ for _ in ()).throw(g.Blocked('synthetic_failure'))
  with self.assertRaises(g.Blocked):runner.execute_bootstrap('probe-tls')
  self.assertEqual(1,len(calls));cfg=calls[0][1]
  self.assertEqual({'origin','routing','deployment','generation','user','max_seconds','deadline_elapsed_ms','plan_sha256'},set(cfg))
  self.assertEqual(proof.digest(p),cfg['plan_sha256'])
 def test_bootstrap_install_retains_positive_uid_matrix_and_stops_on_partial_failure(self):
  for fault_at in [1,2]:
   for fault in ['empty','bare','duplicate','collision','wrong-user','non-app','query-disagreement','io']:
    f=SyntheticDevice();p=bootstrap();p['device']=f.plan['device'];f.plan=p
    runner=b.Bootstrap(p,'synthetic','synthetic');runner.shell=f.shell;runner.installed=f.installed;grant(runner,'install-bootstrap')
    runner.artifacts=lambda:None;runner.endpoint=lambda:None;runner.operator_receipt=lambda:None
    def after(frame):
     if len(frame.mutations)!=fault_at:return
     if fault=='empty':frame.override[g.TARGET]=''
     elif fault=='bare':frame.override[g.TARGET]='package:'+g.TARGET
     elif fault=='duplicate':frame.override[g.TARGET]=('package:'+g.TARGET+' uid:10002\n')*2
     elif fault=='collision':frame.uid_values[g.TARGET]=10001
     elif fault=='wrong-user':frame.uid_values[g.TARGET]=110002
     elif fault=='non-app':frame.uid_values[g.TARGET]=20000
     elif fault=='query-disagreement':frame.override[g.NORMAL]='package:'+g.NORMAL+' uid:10001'
     else:frame.override[g.TARGET]=OSError('synthetic private error')
    f.after=after
    with self.subTest(at=fault_at,fault=fault),patch.object(g,'command',side_effect=f.command):
     with self.assertRaises((g.Blocked,OSError)):runner.execute_bootstrap('install-bootstrap')
     self.assertEqual(fault_at,len(f.mutations))
 def test_main_rejects_legacy_and_mixed_purpose_before_adb(self):
  import contextlib,io
  for p in [plan(),pilot(bootstrap(),{})]:
   with patch.object(g,'private_json',return_value=p),patch.object(sys,'argv',['bootstrap_runner.py','install-bootstrap','--plan','G_PLAN','--adb','G_ADB','--build-tools','G_TOOLS']),patch.object(g,'command',side_effect=AssertionError('Must not reach ADB')),contextlib.redirect_stdout(io.StringIO()):
    with self.assertRaises(SystemExit):b.main()

