"""Approval boundary regressions. Synthetic clocks/ADB only; never hardware."""
import contextlib,json,sys,tempfile,unittest
from pathlib import Path
from unittest.mock import patch
from test_phase_g_guards import g,plan,approval
from test_phase_g_bootstrap import b,bootstrap,proof
from test_phase_g_uid_evidence import SyntheticDevice

class Expiration(unittest.TestCase):
 def setUp(self):
  self.wall=1000.;self.mono=100.
  self.clock=patch.object(g.time,'time',side_effect=lambda:self.wall)
  self.monotonic=patch.object(g.time,'monotonic',side_effect=lambda:self.mono)
  self.clock.start();self.monotonic.start();self.addCleanup(self.clock.stop);self.addCleanup(self.monotonic.stop)
 def runner(self,bootstrap_mode=False,action=None):
  p=bootstrap() if bootstrap_mode else plan()
  r=(b.Bootstrap if bootstrap_mode else g.Runner)(p,'SYNTHETIC_ADB','SYNTHETIC_TOOLS')
  a=approval(p);a['actions']=[action or ('probe-tls' if bootstrap_mode else 'run')]
  r.bind_approval(a,a['actions'][0],a['plan_sha256'])
  r.verify=lambda:None;r.operator_receipt=lambda:None;r.device=lambda:None;r.endpoint=lambda:None
  return r
 def expire(self,clock):
  if clock=='wall':self.wall=1100.
  else:self.mono=200.
 def assert_halted(self,r,command):
  with self.assertRaises(g.Blocked):r.step(['install','SYNTHETIC.apk'])
  command.assert_not_called()
 def test_review_reproduction_slow_base_bootstrap_verify_dispatches_nothing(self):
  for clock in ['wall','monotonic']:
   with self.subTest(clock=clock):
    self.wall=1000.;self.mono=100.;r=self.runner(True);del r.verify
    def slow_verify(_):self.expire(clock)
    with patch.object(g.Runner,'verify',slow_verify),patch.object(g,'command') as command:
     with self.assertRaises(g.Blocked):r.step(['install','SYNTHETIC.apk'])
     command.assert_not_called()
 def test_each_dispatch_rechecks_both_clocks_after_slow_preflight(self):
  mutations=[['install','baseline.apk'],['install','test.apk'],['install','-r','target.apk'],
   ['shell','-T','SYNTHETIC_CONFIG_TRANSFER'],['shell','am','instrument','-w'],
   ['shell','am','force-stop','--user','10',g.TARGET]]
  for bootstrap_mode in [False,True]:
   for clock in ['wall','monotonic']:
    for args in mutations:
     with self.subTest(bootstrap=bootstrap_mode,clock=clock,args=args):
      self.wall=1000.;self.mono=100.;r=self.runner(bootstrap_mode)
      r.verify=lambda:self.expire(clock)
      with patch.object(g,'command') as command:
       with self.assertRaises(g.Blocked):r.step(args)
       command.assert_not_called()
       self.wall=1000.;self.mono=100.;r.verify=lambda:None;self.assert_halted(r,command)
 def test_bootstrap_second_install_cannot_start_after_slow_preflight(self):
  for clock in ['wall','monotonic']:
   with self.subTest(clock=clock):
    self.wall=1000.;self.mono=100.;r=self.runner(True,'install-bootstrap');f=SyntheticDevice()
    f.plan=r.plan;r.installed=f.installed;r.shell=f.shell;calls=[]
    def verify():
     calls.append('verify')
     if len(calls)==3:self.expire(clock)
    r.verify=verify
    with patch.object(g,'command',side_effect=f.command):
     with self.assertRaises(g.Blocked):r.execute_bootstrap('install-bootstrap')
    self.assertEqual(1,len(f.mutations))
 def test_command_timeout_is_the_remaining_budget_and_never_renewed(self):
  for bootstrap_mode in [False,True]:
   self.wall=1000.;self.mono=100.;r=self.runner(bootstrap_mode)
   self.wall=1097.5;self.mono=150.
   with patch.object(g,'command',return_value='Success') as command:r.step(['install','synthetic.apk'])
   self.assertEqual(2.5,command.call_args.kwargs['timeout'])
   self.wall=1000.;self.mono=200.
   with patch.object(g,'command') as command:
    with self.assertRaises(g.Blocked):r.step(['install','synthetic.apk'])
    command.assert_not_called()
 def test_full_pilot_config_and_each_instrumentation_boundary(self):
  for clock in ['wall','monotonic']:
   for expired_preflight in [2,3,4]:
    with self.subTest(clock=clock,boundary=expired_preflight):
     self.wall=1000.;self.mono=100.;r=self.runner();p=r.plan;scope=p['manual_scope'];e=p['endpoint'];calls=[]
     r.installed=lambda pkg:{k:p['artifacts']['test' if pkg==g.TEST else 'target'][k] for k in ['sha256','package','version','signer']}
     c={k:e[k] for k in ['origin','deployment','generation','routing']}
     c.update(user=p['device']['user'],username='G_SYNTHETIC_USER',allowed_favourite_keys=scope['favourite_keys'],allowed_accounts=scope['accounts'],account=scope['accounts'][0],max_seconds=scope['max_seconds'])
     def verify():
      calls.append('verify')
      if len(calls)==expired_preflight:self.expire(clock)
     r.verify=verify
     with patch.object(g,'private_json',return_value=c),patch.object(g,'command',return_value='OK (1 test)') as command:
      with self.assertRaises(g.Blocked):r.execute('run','G_CREDENTIALS')
      self.assertEqual(expired_preflight-2,command.call_count)
 def test_started_action_crossing_either_deadline_halts_before_postcheck(self):
  for bootstrap_mode in [False,True]:
   for clock in ['wall','monotonic']:
    with self.subTest(bootstrap=bootstrap_mode,clock=clock):
     self.wall=1000.;self.mono=100.;r=self.runner(bootstrap_mode);events=[]
     r.device=lambda:events.append('postcheck')
     def command(*a,**kw):self.expire(clock);return 'Success'
     with patch.object(g,'command',side_effect=command) as mutation:
      with self.assertRaises(g.Blocked):r.step(['install','synthetic.apk'])
      self.assertEqual(1,mutation.call_count);self.assertTrue(r.mutation_started)
     self.assertEqual([],events)
     with patch.object(g,'command') as mutation:self.assert_halted(r,mutation)
 def test_timeout_is_unknown_partial_and_no_subsequent_dispatch(self):
  r=self.runner()
  with patch.object(g,'command',side_effect=g.subprocess.TimeoutExpired('SYNTHETIC_PRIVATE_COMMAND',2)):
   with self.assertRaises(g.subprocess.TimeoutExpired):r.step(['install','synthetic.apk'])
  self.assertTrue(r.mutation_started)
  with patch.object(g,'command') as command:self.assert_halted(r,command)
 def test_expiry_during_device_or_bootstrap_endpoint_postcheck_halts(self):
  for clock in ['wall','monotonic']:
   for where in ['device','endpoint']:
    self.wall=1000.;self.mono=100.;r=self.runner(True)
    setattr(r,where,lambda:self.expire(clock))
    with patch.object(g,'command',return_value='Success') as command:
     with self.assertRaises(g.Blocked):r.step(['install','synthetic.apk'])
     self.assertEqual(1,command.call_count)
    with patch.object(g,'command') as command:self.assert_halted(r,command)
 def test_unbound_mutation_and_implicit_renewal_are_refused(self):
  r=g.Runner(plan(),'synthetic','synthetic');r.verify=lambda:None
  with patch.object(g,'command') as command:self.assert_halted(r,command)
  r=self.runner();a=approval(r.plan)
  with self.assertRaises(g.Blocked):r.bind_approval(a,'run',a['plan_sha256'])
 def test_receipt_never_passes_after_slow_final_verify_or_fsync(self):
  for bootstrap_mode in [False,True]:
   for clock in ['wall','monotonic']:
    for where in ['verify','fsync']:
     with self.subTest(bootstrap=bootstrap_mode,clock=clock,where=where),tempfile.TemporaryDirectory() as d:
      self.wall=1000.;self.mono=100.;r=self.runner(bootstrap_mode);path=Path(d)/'receipt.json'
      if where=='verify':r.verify=lambda:self.expire(clock)
      sync=(lambda _:self.expire(clock)) if where=='fsync' else (lambda _:None)
      with patch.object(g.os,'fsync',side_effect=sync):
       with self.assertRaises(g.Blocked):r.publish_record(path,{'status':'PASS'})
      self.assertFalse(path.exists() and b'PASS' in path.read_bytes())
 def test_expiry_during_receipt_atomic_publication_invalidates_pass(self):
  for clock in ['wall','monotonic']:
   with self.subTest(clock=clock),tempfile.TemporaryDirectory() as d:
    self.wall=1000.;self.mono=100.;r=self.runner();path=Path(d)/'receipt.json';replace=g.os.replace
    def late_replace(*args):replace(*args);self.expire(clock)
    with patch.object(g.os,'replace',side_effect=late_replace):
     with self.assertRaises(g.Blocked):r.publish_record(path,{'status':'PASS'})
    self.assertEqual('BLOCKED',json.loads(path.read_text())['status'])
 def test_receipt_within_budget_is_published_privately_and_cannot_clobber(self):
  with tempfile.TemporaryDirectory() as d:
   r=self.runner();path=Path(d)/'receipt.json';r.publish_record(path,{'status':'PASS'})
   self.assertEqual({'status':'PASS'},json.loads(path.read_text()));self.assertEqual(0o600,path.stat().st_mode&0o777)
   with self.assertRaises(FileExistsError):r.publish_record(path,{'status':'OTHER'})
   self.assertEqual({'status':'PASS'},json.loads(path.read_text()))
 def test_bootstrap_probe_readback_expiry_never_returns_pass_receipt(self):
  for clock in ['wall','monotonic']:
   self.wall=1000.;self.mono=100.;r=self.runner(True);p=r.plan
   r.installed=lambda pkg:{k:p['artifacts']['test' if pkg==g.TEST else 'baseline'][k] for k in ['sha256','package','version','signer']}
   def shell(*args):
    if args==('cat','/proc/uptime'):return '100.00 10.00'
    self.expire(clock)
    return json.dumps({'schema':1,'result':'PASS','plan_sha256':proof.digest(p),'default_android_tls':True,'requests':2,'credentials_sent':False,'music_data_writes':False})
   r.shell=shell
   with patch.object(g,'command',return_value='OK (2 tests)') as command:
    with self.assertRaises(g.Blocked):r.execute_bootstrap('probe-tls')
    self.assertEqual(2,command.call_count) # configuration + exact TLS instrumentation
   with patch.object(g,'command') as command:self.assert_halted(r,command)
 def test_full_pilot_evidence_readback_expiry_never_returns_success(self):
  for clock in ['wall','monotonic']:
   self.wall=1000.;self.mono=100.;r=self.runner(action='collect');p=r.plan
   r.installed=lambda pkg:{k:p['artifacts']['test' if pkg==g.TEST else 'target'][k] for k in ['sha256','package','version','signer']}
   def shell(*args):
    self.expire(clock)
    return json.dumps({k:None for k in ['schema','sdk','security_patch','fingerprint_sha256','keystore','screen_lock','key_invalidation','power_loss','synthetic_only']})
   r.shell=shell
   with patch.object(g,'command',return_value='OK (1 test)') as command:
    with self.assertRaises(g.Blocked):r.execute('collect')
    self.assertEqual(1,command.call_count)
 def test_cli_late_completion_reports_partial_without_printing_private_errors(self):
  import io
  for bootstrap_mode in [False,True]:
   for clock in ['wall','monotonic']:
    self.wall=1000.;self.mono=100.;p=bootstrap() if bootstrap_mode else plan()
    if not bootstrap_mode:p.update(schema=3,purpose='synthetic-pilot',tls_receipt={'path':'/G_RECEIPT','sha256':'d'*64})
    r=(b.Bootstrap if bootstrap_mode else g.Runner)(p,'synthetic','synthetic');r.artifacts=lambda:None;r.verify=lambda:None
    action='install-bootstrap' if bootstrap_mode else 'upgrade';a=approval(p);a['actions']=[action]
    def execute(*args):r.mutation_started=True;self.expire(clock)
    if bootstrap_mode:r.execute_bootstrap=execute
    else:r.execute=execute
    entry=b if bootstrap_mode else g;out=io.StringIO()
    argv=['synthetic.py',action,'--plan','G_PLAN','--approval','G_APPROVAL','--confirm-plan-sha',a['plan_sha256'],'--adb','G_ADB','--build-tools','G_TOOLS']
    with patch.object(entry,'Bootstrap' if bootstrap_mode else 'Runner',return_value=r),patch.object(g,'private_json',side_effect=[p,a]),patch.object(sys,'argv',argv),contextlib.redirect_stdout(out):
     with self.assertRaises(SystemExit):entry.main()
    result=json.loads(out.getvalue());self.assertEqual('BLOCKED',result['status']);self.assertEqual('UNKNOWN_PARTIAL_EXECUTION_VERIFY_AND_STOP',result['physical_execution'])

if __name__=='__main__':unittest.main()
