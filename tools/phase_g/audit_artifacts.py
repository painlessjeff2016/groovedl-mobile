#!/usr/bin/env python3
"""Offline APK audit; no ADB or credentials. Output contains artifact identities only."""
import argparse,json,subprocess
from pathlib import Path
from physical_runner import artifact,need,TARGET,TEST,ROOT

def main():
 p=argparse.ArgumentParser();p.add_argument('--build-tools',type=Path,required=True);p.add_argument('--baseline',type=Path,required=True);p.add_argument('--target',type=Path,required=True);p.add_argument('--test',type=Path,required=True);p.add_argument('--out',type=Path,required=True);a=p.parse_args()
 records={name:artifact(getattr(a,name),a.build_tools,name=='test') for name in ['baseline','target','test']}
 need(all(r['package']==(TEST if name=='test' else TARGET) for name,r in records.items()),'wrong_package')
 need(len({r['signer'] for r in records.values()})==1,'upgrade_signer_mismatch')
 need(records['baseline']['version']==records['target']['version']==13,'version_changed')
 result={'source_commit':subprocess.check_output(['git','-C',ROOT,'rev-parse','HEAD']).decode().strip(),'tracked_source_dirty':bool(subprocess.check_output(['git','-C',ROOT,'status','--porcelain'])),'physical':'NOT_RUN','network_security':'manifest cleartext/backup disabled; no test controllers in target; default platform TLS in test composition','artifacts':records}
 a.out.parent.mkdir(parents=True,exist_ok=True);a.out.write_text(json.dumps(result,indent=2)+'\n');print(json.dumps(result))
if __name__=='__main__':main()
