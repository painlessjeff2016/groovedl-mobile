"""Private receipt binding for the later distinct synthetic pilot approval."""
import json,time
from physical_runner import need,sha,validate_plan

def digest(plan):return sha(json.dumps(plan,sort_keys=True,separators=(',',':')).encode())
def validate_receipt(plan,receipt,now=None):
 need(set(receipt)=={'schema','bootstrap_plan','bootstrap_plan_sha256','probe','completed_at','status'},'tls_receipt_shape')
 b=receipt['bootstrap_plan'];validate_plan(b);probe=receipt['probe'];now=int(time.time()) if now is None else now
 need(type(receipt['schema']) is int and receipt['schema']==1 and receipt['status']=='PASS' and b.get('schema')==3 and b.get('purpose')=='tls-bootstrap','tls_bootstrap_proof_required')
 need(digest(b)==receipt['bootstrap_plan_sha256'],'bootstrap_digest_changed')
 need(type(receipt['completed_at']) is int and 0<=now-receipt['completed_at']<=86400,'tls_receipt_expired_or_future')
 need(b['source_commit']==plan['source_commit'] and b['server_commit']==plan['server_commit'] and b['device']==plan['device'],'tls_receipt_device_source_mismatch')
 for k in ['origin','routing','deployment','generation','image','operator_receipt_path','operator_receipt_sha256']:
  need(b['endpoint'][k]==plan['endpoint'][k],'tls_receipt_endpoint_mismatch')
 for k in ['baseline','test']:need(b['artifacts'][k]==plan['artifacts'][k],'tls_receipt_artifact_mismatch')
 validate_probe(probe,receipt['bootstrap_plan_sha256'])
def validate_probe(probe,plan_sha):
 need(probe=={'schema':1,'result':'PASS','plan_sha256':plan_sha,'default_android_tls':True,'requests':2,'credentials_sent':False,'music_data_writes':False},'invalid_android_probe_receipt')
 # Python's bool/int equality must not admit literal type substitutions.
 need(type(probe['schema']) is int and type(probe['requests']) is int and all(type(probe[k]) is bool for k in ['default_android_tls','credentials_sent','music_data_writes']),'invalid_android_probe_types')
