import test from 'node:test';
import assert from 'node:assert/strict';
import {createRuntime} from '../runtime/create-runtime.mjs';
import {partitionSyncEntries,validateSyncEntries,MAX_SYNC_ENTRIES,MAX_SYNC_BYTES,BULK_SYNC_ENTRIES,BULK_SYNC_BYTES} from '../runtime/record-sync.mjs';

function fixture(count){
 return Array.from({length:count},(_,i)=>{
  const date=new Date(Date.UTC(2018,0,1)+i*86400000).toISOString().slice(0,10);
  return {kind:'checkin',id:date,value:JSON.stringify({schema:1,date,zone:'Asia/Seoul',weight:71000,sleep:480,condition:3,water:1000})};
 });
}
test('bulk partition keeps all records, validates global and per-page capacity, and preserves tombstones',()=>{
 const input=fixture(3000);input[5]={...input[5],value:null};
 const full=validateSyncEntries(input,{bulk:true});
 assert.ok(full.bytes.length>MAX_SYNC_BYTES);assert.ok(full.bytes.length<=BULK_SYNC_BYTES);
 full.bytes.fill(0);
 assert.throws(()=>validateSyncEntries(input),e=>e.code==='record_backup_capacity');
 const parts=partitionSyncEntries(input);
 assert.ok(parts.length>1);
 for(const p of parts){
  assert.ok(p.length<=MAX_SYNC_ENTRIES);
  const v=validateSyncEntries(p);assert.ok(v.bytes.length<=MAX_SYNC_BYTES);v.bytes.fill(0);
 }
 assert.deepEqual(parts.flat(),full.entries);
 assert.throws(()=>partitionSyncEntries([...input,input[5]]),e=>e.code==='duplicate_backup_record');
 assert.throws(()=>partitionSyncEntries(fixture(BULK_SYNC_ENTRIES+1)),e=>e.code==='record_backup_capacity');
 assert.deepEqual(partitionSyncEntries([]),[[]]);
});
test('bulk routes remain off by default and require the existing record sync runtime',async()=>{
 const db={doc(){throw Error('No DB access')},runTransaction(){throw Error('No DB access')}};
 const deps={db,auth:{verifyIdToken:async()=>({uid:'fixture'})},appCheck:{verifyToken:async()=>({appId:'fixture-app'})},allowedAppIds:['fixture-app']};
 const runtime=createRuntime(deps);
 for(const path of ['manifest','page','begin','stage','commit','discard'])
  await assert.rejects(runtime({method:'POST',path:'/v1/records/v2/'+path,body:{}}),e=>e.code==='record_backup_disabled');
 assert.throws(()=>createRuntime({...deps,features:{recordSyncV2:true}}),e=>e.code==='record_backup_disabled');
});
