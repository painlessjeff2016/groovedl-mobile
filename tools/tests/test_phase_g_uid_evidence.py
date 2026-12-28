"""Fail-closed package/UID evidence, with synthetic PM output only. No ADB is executed."""
import contextlib,copy,io,json,sys,unittest
from unittest.mock import patch
from test_phase_g_guards import g,plan,approval,grant

class SyntheticDevice:
 def __init__(self,installed=()):
  self.plan=plan();self.plan['device'].update(user=0,isolation='main-session-separate-package',fingerprint_sha256=g.sha(b'G_SYNTHETIC_FINGERPRINT'),normal_app={'package':g.NORMAL,'sha256':'a'*64,'signer':'b'*64,'version':13,'uid':10001})
  self.packages=set(installed);self.identities={g.TARGET:'baseline',g.TEST:'test'};self.uid_values={g.NORMAL:10001,g.TARGET:10002,g.TEST:10003};self.override={};self.listed=None;self.mutations=[];self.after=None
  self.runner=g.Runner(self.plan,'G_SYNTHETIC_ADB','G_SYNTHETIC_TOOLS');self.runner.shell=self.shell;self.runner.installed=self.installed
  self.runner.artifacts=lambda:None;self.runner.endpoint=lambda:None;self.runner.operator_receipt=lambda:None
 def installed(self,package):
  if package==g.NORMAL:return {k:v for k,v in self.plan['device']['normal_app'].items() if k!='uid'}
  if package not in self.packages:return None
  return {k:self.plan['artifacts'][self.identities[package]][k] for k in ['package','sha256','version','signer']}
 def shell(self,*args):
  if args==('getprop','ro.kernel.qemu'):return '0'
  if args==('getprop','ro.build.fingerprint'):return 'G_SYNTHETIC_FINGERPRINT'
  if args==('am','get-current-user'):return '0'
  if args==('pm','list','users'):return 'UserInfo{0:Synthetic:13} running\nUserInfo{10:Other:10}'
  if args[:4]==('pm','list','packages','--user'):
   return '\n'.join('package:'+p for p in sorted(self.packages if self.listed is None else self.listed)) if args[4]==0 else ''
  if args[:4]==('pm','list','packages','-U'):
   prefix=args[-1]
   if prefix in self.override:
    value=self.override[prefix]
    if isinstance(value,Exception):raise value
    return value
   return '\n'.join('package:'+p+' uid:'+str(self.uid_values[p]) for p in sorted(self.packages|{g.NORMAL}) if p.startswith(prefix))
  raise AssertionError(args)
 def command(self,args,**kwargs):
  parts=list(map(str,args))
  if 'rev-parse' in parts:return self.plan['source_commit']
  if 'status' in parts:return ''
  if parts[-1]=='devices':return self.plan['device']['serial']+'\tdevice\n'
  self.mutations.append(parts)
  if 'install' in parts:
   name=parts[-1]
   key=next(k for k,v in self.plan['artifacts'].items() if v['path']==name)
   package=g.TEST if key=='test' else g.TARGET;self.packages.add(package);self.identities[package]=key
  if self.after:self.after(self)
  return 'Success'
 def check(self):
  with patch.object(g,'command',side_effect=self.command):self.runner.device()

class UIDEvidence(unittest.TestCase):
 def test_clean_absence_partial_install_and_complete_distinct_evidence_pass(self):
  for installed in [(),(g.TARGET,),(g.TEST,),(g.TARGET,g.TEST)]:
   with self.subTest(installed=installed):SyntheticDevice(installed).check()
 def test_reviewer_reproduction_installed_packages_without_uid_rows_is_rejected(self):
  f=SyntheticDevice((g.TARGET,g.TEST));f.override[g.TARGET]=''
  with self.assertRaisesRegex(g.Blocked,'pilot_uid_listing_mismatch'):f.check()
  self.assertEqual([],f.mutations)
 def test_every_installed_package_requires_exactly_one_valid_uid_row(self):
  for installed in [(g.TARGET,),(g.TEST,),(g.TARGET,g.TEST)]:
   for output in ['', 'package:'+installed[0], 'package:'+installed[0]+' uid:', 'package:'+installed[0]+' uid:broken', 'package:'+installed[0]+' uid:010002', 'package:'+installed[0]+' uid:10002\npackage:'+installed[0]+' uid:10002']:
    with self.subTest(installed=installed,output=output):
     f=SyntheticDevice(installed);f.override[g.TARGET]=output
     with self.assertRaises(g.Blocked):f.check()
 def test_absent_package_must_not_have_uid_evidence(self):
  for installed,extra in [((),g.TARGET),((),g.TEST),((g.TARGET,),g.TEST),((g.TEST,),g.TARGET)]:
   f=SyntheticDevice(installed);f.override[g.TARGET]='\n'.join('package:'+p+' uid:'+str(f.uid_values[p]) for p in sorted(set(installed)|{extra}))
   with self.assertRaisesRegex(g.Blocked,'pilot_uid_listing_mismatch'):f.check()
 def test_non_app_wrong_user_and_pairwise_collisions_are_rejected(self):
  for uid in [0,1000,9999,20000,29000,90000,99999,110002,-1]:
   f=SyntheticDevice((g.TARGET,g.TEST));f.uid_values[g.TARGET]=uid
   with self.subTest(uid=uid),self.assertRaises(g.Blocked):f.check()
  for a,b in [(g.TARGET,g.NORMAL),(g.TEST,g.NORMAL),(g.TARGET,g.TEST)]:
   f=SyntheticDevice((g.TARGET,g.TEST));f.uid_values[a]=f.uid_values[b]
   with self.subTest(pair=(a,b)),self.assertRaises(g.Blocked):f.check()
 def test_uid_query_disagreement_and_malformed_unrelated_rows_are_rejected(self):
  for output in ['', 'package:'+g.NORMAL, 'package:'+g.NORMAL+' uid:10001\npackage:'+g.NORMAL+' uid:10001', 'package:'+g.NORMAL+' uid:10001','package:'+g.NORMAL+' uid:10001\npackage:'+g.TARGET+' uid:10004','package:'+g.NORMAL+' uid:10001\npackage:'+g.TARGET, 'package:foreign.package uid:10005']:
   f=SyntheticDevice((g.TARGET,));f.override[g.NORMAL]=output
   with self.subTest(output=output),self.assertRaises(g.Blocked):f.check()
 def test_package_listing_duplicate_bare_and_unknown_rows_are_rejected(self):
  for output in ['package:'+g.TARGET+'\npackage:'+g.TARGET, g.TARGET,'package:'+g.TARGET+' uid:10002','package:'+g.TARGET+'.unknown']:
   f=SyntheticDevice((g.TARGET,));original=f.runner.shell
   f.runner.shell=lambda *a,output=output:output if a[:5]==('pm','list','packages','--user',0) else original(*a)
   with self.subTest(output=output),self.assertRaises(g.Blocked):f.check()
 def test_selected_user_app_uid_bounds(self):
  for user in [0,10]:
   for app in [10000,19999]:self.assertEqual({g.TARGET:user*100000+app},g.package_uids('package:'+g.TARGET+' uid:'+str(user*100000+app),g.TARGET,user))
   for app in [9999,20000,90000]:
    with self.assertRaises(g.Blocked):g.package_uids('package:'+g.TARGET+' uid:'+str(user*100000+app),g.TARGET,user)
  for user in [True,-1]:
   with self.assertRaises(g.Blocked):g.package_uids('',g.TARGET,user)
 def test_complete_install_and_upgrade_cross_check_each_successful_step(self):
  for action,installed,expected in [('install-baseline',(),2),('upgrade',(g.TARGET,g.TEST),1)]:
   f=SyntheticDevice(installed);grant(f.runner,action)
   with patch.object(g,'command',side_effect=f.command):f.runner.execute(action)
   self.assertEqual(expected,len(f.mutations));f.check()
 def test_post_install_and_upgrade_evidence_failure_is_partial_and_stops(self):
  for action,initial,fault_at in [('install-baseline',(),1),('install-baseline',(),2),('upgrade',(g.TARGET,g.TEST),1)]:
   for fault in ['empty','bare','duplicate','collision','contradictory-absence','wrong-user','non-app','query-disagreement','missing-normal','io']:
    with self.subTest(action=action,after=fault_at,fault=fault):
     f=SyntheticDevice(initial)
     def after(frame):
      if len(frame.mutations)!=fault_at:return
      if fault=='empty':frame.override[g.TARGET]=''
      elif fault=='bare':frame.override[g.TARGET]='package:'+g.TARGET
      elif fault=='duplicate':frame.override[g.TARGET]='package:'+g.TARGET+' uid:10002\npackage:'+g.TARGET+' uid:10002'
      elif fault=='collision':frame.uid_values[g.TEST]=frame.uid_values[g.TARGET]
      elif fault=='contradictory-absence':frame.listed=frame.packages-{g.TEST if fault_at==2 else g.TARGET}
      elif fault=='wrong-user':frame.uid_values[g.TARGET]=110002
      elif fault=='non-app':frame.uid_values[g.TARGET]=20000
      elif fault=='query-disagreement':frame.override[g.NORMAL]='package:'+g.NORMAL+' uid:10001'
      elif fault=='missing-normal':frame.override[g.NORMAL]=''
      else:frame.override[g.TARGET]=OSError('G_SYNTHETIC_PRIVATE_ERROR_DO_NOT_PRINT')
     f.after=after
     # The old full CLI install path is closed. Exercise the same complete
     # post-mutation matrix through the new bootstrap CLI, and upgrade through
     # the receipt-gated full CLI; all PM evidence remains synthetic.
     sys.path.insert(0,str(g.ROOT/'tools/phase_g'));sys.modules['physical_runner']=g
     import bootstrap_runner as bootstrap_cli
     if action=='install-baseline':
      f.plan.update(schema=3,purpose='tls-bootstrap',bootstrap_seconds=120);f.plan.pop('manual_scope');f.plan['artifacts'].pop('target')
      f.plan['endpoint'].update(origin='https://pilot.synthetic-tail.ts.net:9443',routing={'mode':'tailscale-node','addresses':['100.64.12.34']},normal_tls_go=False,operator_receipt_path='/G_PRIVATE_RECEIPT')
      runner=bootstrap_cli.Bootstrap(f.plan,'synthetic','synthetic');runner.__dict__.update(f.runner.__dict__);entry=bootstrap_cli;cli_action='install-bootstrap'
     else:
      f.plan.update(schema=3,purpose='synthetic-pilot',tls_receipt={'path':'/G_SYNTHETIC_RECEIPT','sha256':'d'*64})
      runner=f.runner;runner.tls_receipt=lambda:None;entry=g;cli_action=action
     a=approval(f.plan);a['actions']=[cli_action];out=io.StringIO()
     argv=['physical_runner.py',cli_action,'--plan','G_PRIVATE_PLAN','--approval','G_PRIVATE_APPROVAL','--confirm-plan-sha',a['plan_sha256'],'--adb','G_SYNTHETIC_ADB','--build-tools','G_SYNTHETIC_TOOLS']
     # Collision requires both installed packages; after only baseline simulate
     # a collision with the pinned normal UID instead.
     if fault=='collision' and fault_at==1 and not initial:
      f.after=lambda frame:frame.uid_values.update({g.TARGET:10001})
     with patch.object(entry,'Bootstrap' if entry is bootstrap_cli else 'Runner',return_value=runner),patch.object(g,'private_json',side_effect=[f.plan,a]),patch.object(g,'command',side_effect=f.command),patch.object(g.time,'time',return_value=1000),patch.object(sys,'argv',argv),contextlib.redirect_stdout(out):
      with self.assertRaises(SystemExit) as failure:entry.main()
     self.assertEqual(2,failure.exception.code);self.assertEqual(fault_at,len(f.mutations))
     record=json.loads(out.getvalue());self.assertEqual('BLOCKED',record['status']);self.assertTrue(record.get('device_change_authorized',True));self.assertEqual('UNKNOWN_PARTIAL_EXECUTION_VERIFY_AND_STOP',record['physical_execution']);self.assertNotIn('G_SYNTHETIC_PRIVATE_ERROR_DO_NOT_PRINT',out.getvalue())

