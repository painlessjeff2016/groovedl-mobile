#!/usr/bin/env python3
"""Credential-free physical bootstrap only. No credentials argument or seed/write action.
No physical action without separately reviewed exact plan and explicit bounded owner GO.
"""
import argparse,json,os,shlex,time
from pathlib import Path
import physical_runner as g
from bootstrap_receipt import digest,validate_probe
ACTIONS=('plan','install-bootstrap','probe-tls','stop')

def authorize(plan,approval,action,confirmation,now=None):
 g.need(action in ACTIONS and action!='plan','bootstrap_action_required')
 # Exact source/hash/owner/reviewer/expiry checks, with disjoint action vocabulary.
 g.need(set(approval.get('actions',[]))<=set(ACTIONS)-{'plan'},'mixed_bootstrap_and_pilot_actions')
 g.approved(plan,approval,action,confirmation,now,allowed_actions=ACTIONS)
 g.need(approval['expires_at']<=(int(time.time()) if now is None else now)+plan['bootstrap_seconds'],'bootstrap_approval_window_exceeded')

class Bootstrap(g.Runner):
 def __init__(self,*args,**kwargs):
  super().__init__(*args,**kwargs);self.deadline=time.monotonic()+self.plan['bootstrap_seconds']
 def verify(self):
  g.need(time.monotonic()<self.deadline and time.time()<getattr(self,'approval_expires',float('inf')),'bootstrap_window_expired')
  super().verify()
 def step(self,args,input=None):
  result=super().step(args,input)
  if not self.offline_stop:self.endpoint()
  g.need(time.monotonic()<self.deadline and time.time()<getattr(self,'approval_expires',float('inf')),'bootstrap_window_expired')
  return result
 def instrument(self,cls,extra=()):
  g.need(cls=='PhaseGTlsBootstrapTest' and list(extra)==['-e','phaseGTlsBootstrap','confirmed'],'dedicated_bootstrap_probe_only')
  result=self.step(['shell','am','instrument','-w','--user',str(self.plan['device']['user']),'-e','class','org.groovedl.android.PhaseGTlsBootstrapTest',*extra,g.TEST+'/org.groovedl.android.PhaseGTlsBootstrapRunner'])
  g.need('OK (2 tests)' in result and 'FAILURES' not in result and 'INSTRUMENTATION_FAILED' not in result,'bootstrap_instrumentation_failed')
  return result
 def execute_bootstrap(self,action):
  self.offline_stop=action=='stop';self.verify()
  target=self.installed(g.TARGET);test=self.installed(g.TEST);a=self.plan['artifacts']
  self.expected={g.TARGET:target,g.TEST:test}
  identity=lambda name:{k:a[name][k] for k in ['sha256','package','version','signer']}
  if action=='install-bootstrap':
   g.need(target is None and test is None,'bootstrap_refuses_existing_packages')
   self.step(['install','--user',str(self.plan['device']['user']),a['baseline']['path']]);self.expected[g.TARGET]=identity('baseline')
   self.step(['install','--user',str(self.plan['device']['user']),a['test']['path']]);self.expected[g.TEST]=identity('test');self.verify();return None
  g.need(target==identity('baseline') and test==identity('test'),'exact_bootstrap_pair_required')
  if action=='stop':self.step(['shell','am','force-stop','--user',str(self.plan['device']['user']),g.TARGET]);return None
  g.need(action=='probe-tls','bootstrap_action_required')
  # Transfer allowlisted public protocol identity only, never account/provider credentials.
  e=self.plan['endpoint'];cfg={k:e[k] for k in ['origin','routing','deployment','generation']}
  uptime=self.shell('cat','/proc/uptime');match=g.re.fullmatch(r'([0-9]+)\.([0-9]{2}) [0-9]+\.[0-9]{2}\s*',uptime);g.need(match,'device_monotonic_clock_unavailable')
  elapsed=int(match[1])*1000+int(match[2])*10
  remaining=int(self.deadline-time.monotonic())-2
  cfg.update(user=self.plan['device']['user'],max_seconds=max(30,min(120,remaining)),deadline_elapsed_ms=elapsed+max(0,remaining)*1000,plan_sha256=digest(self.plan))
  g.need(self.deadline-time.monotonic()>=30,'insufficient_probe_window')
  self.step(['shell','-T',shlex.join(['run-as',g.TARGET,'--user',str(cfg['user']),'sh','-c','umask 077; mkdir -p no_backup/phase-g; test ! -e no_backup/phase-g/tls-bootstrap.json && cat > no_backup/phase-g/tls-bootstrap.json'])],json.dumps(cfg).encode())
  self.instrument('PhaseGTlsBootstrapTest',['-e','phaseGTlsBootstrap','confirmed'])
  self.verify();probe=json.loads(self.shell('run-as',g.TARGET,'--user',cfg['user'],'cat','no_backup/phase-g/tls-bootstrap-receipt.json'));validate_probe(probe,digest(self.plan));self.verify()
  return {'schema':1,'bootstrap_plan':self.plan,'bootstrap_plan_sha256':digest(self.plan),'probe':probe,'completed_at':int(time.time()),'status':'PASS'}

def main():
 p=argparse.ArgumentParser(description=__doc__);p.add_argument('action',choices=ACTIONS)
 p.add_argument('--plan',type=Path,required=True);p.add_argument('--approval',type=Path);p.add_argument('--confirm-plan-sha',default='')
 p.add_argument('--adb',type=Path,required=True);p.add_argument('--build-tools',type=Path,required=True);p.add_argument('--receipt-out',type=Path);p.add_argument('--offline',action='store_true')
 a=p.parse_args();os.umask(0o077);authorized=False
 try:
  plan=g.private_json(a.plan);g.validate_plan(plan);g.need(plan.get('schema')==3 and plan.get('purpose')=='tls-bootstrap','separate_bootstrap_plan_required')
  runner=Bootstrap(plan,a.adb,a.build_tools)
  if a.action=='plan':
   runner.artifacts()
   if not a.offline:runner.verify()
   print(json.dumps({'status':'PLAN_ONLY','plan_sha256':digest(plan),'device_change':False}));return
  g.need(not a.offline and a.approval,'independent_and_owner_go_required')
  approval=g.private_json(a.approval);authorize(plan,approval,a.action,a.confirm_plan_sha)
  # Deadline is both monotonic and bound to approval; no per-command renewal.
  runner.approval_expires=approval['expires_at'];runner.deadline=min(runner.deadline,time.monotonic()+approval['expires_at']-time.time())
  if a.action=='probe-tls':
   g.need(a.receipt_out and a.receipt_out.parent.resolve()==a.plan.parent.resolve(),'private_receipt_destination_required')
   # Reserve output before any phone mutation; never clobber previous proof or symlink.
   fd=os.open(a.receipt_out,os.O_WRONLY|os.O_CREAT|os.O_EXCL|os.O_NOFOLLOW,0o600)
  else:fd=None
  try:
   authorized=True;record=runner.execute_bootstrap(a.action)
   if record is not None:
    with os.fdopen(fd,'w') as out:fd=None;json.dump(record,out,sort_keys=True);out.flush();os.fsync(out.fileno())
   print(json.dumps({'status':'PASS','action':a.action,'credentials_sent':False,'live_sync_allowed':False}))
  finally:
   if fd is not None:os.close(fd) # Empty/partial output is retained as failed-attempt evidence.
 except (g.Blocked,ValueError,OSError,KeyError,TypeError,g.subprocess.SubprocessError):
  print(json.dumps({'status':'BLOCKED','physical_execution':'UNKNOWN_PARTIAL_EXECUTION_VERIFY_AND_STOP' if authorized else 'NOT_RUN'}));raise SystemExit(2)
if __name__=='__main__':main()
