// G-only BODY/IDENTITY validator. Cache-Control is audited independently by staging.py.
// Recovery policy is now mandatory on the adopted pin; non-JSON recovery errors/HEAD are audited separately.
// This never changes the original strict A-F response validator or repairs HTTP traffic.
// Additional actual socket traffic validation; pinned validator separately covers required fixture matrices.
import fs from 'node:fs';
import Ajv from 'ajv/dist/2020.js';
import {parse as lossless,isLosslessNumber} from 'lossless-json';
const spec=JSON.parse(fs.readFileSync('docs/openapi.yaml','utf8'));
const ajv=new Ajv({strict:false,allErrors:false});ajv.addFormat('int64',true);
ajv.addSchema({$id:'https://groovedl.invalid/e',components:spec.components});
const compiled=new Map();let count=0;
function need(value){if(!value)throw Error('Actual network contract validation failed (raw data withheld)');}
function exact(v){need(isLosslessNumber(v)&&/^(0|[1-9][0-9]*)$/.test(v.value)&&BigInt(v.value)<=9223372036854775807n);}
function wire(value){
 if(Array.isArray(value)){for(const row of value)wire(row);return;}
 if(value===null||typeof value!=='object'||isLosslessNumber(value))return;
 for(const [key,v] of Object.entries(value)){
  if(['metadata','opaque'].includes(key))continue;
  if(['revision','base_revision','cursor','count','at_ms','heard_ms','duration_ms','qualification_version','expires_at','expires_in','revoked','removed'].includes(key)&&v!==null)exact(v);
  else wire(v);
 }
}
for(const line of fs.readFileSync(process.argv[2],'utf8').trim().split('\n')){
 const c=JSON.parse(line);const path=c.path.split('?')[0].replace(/^\/api\/v1\/devices\/(?!inactive$|revoke-others$).+$/,'/api/v1/devices/{id}');
 const key=c.method+' '+path+' '+c.status;const response=spec.paths[path]?.[c.method.toLowerCase()]?.responses[String(c.status)];need(response?.content?.['application/json']?.schema);
 need(/^application\/json(?:;|$)/i.test(c.content_type));
 if(!compiled.has(key)){const schema=JSON.parse(JSON.stringify(response.content['application/json'].schema).replaceAll('"#/components/schemas/','"https://groovedl.invalid/e#/components/schemas/'));compiled.set(key,ajv.compile(schema));}
 const value=JSON.parse(c.raw);need(compiled.get(key)(value));wire(lossless(c.raw));
 const header=name=>{const values=(c.header_fields||Object.entries(c.headers)).filter(([key])=>key.toLowerCase()===name.toLowerCase());need(values.length===1);return values[0][1];};
 if(/^\/api\/v1\/(favourites|profiles|library|songs|media\/mappings|history)(\/|$)/.test(path)||path==='/api/v1/taste/sanitize'||path==='/api/v1/export'){
  need(header('X-GrooveDL-Deployment')===c.expected_dataset.deployment_id);need(header('X-GrooveDL-Generation')===c.expected_dataset.generation);
 }
 need(!c.raw.includes('SYNTHETIC_PRIVATE_SENTINEL')&&!c.raw.includes('PROVIDER_E_SENTINEL'));count++;
}
console.log('G actual response bodies and identity headers validated (no-store audited separately): '+count+'; method/route/status combinations: '+compiled.size);
