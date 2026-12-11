import test from 'node:test';
import assert from 'node:assert/strict';
import {validateSyncEntries,RuntimeRecordSync,MAX_SYNC_ENTRIES} from '../runtime/record-sync.mjs';
import {createRuntime} from '../runtime/create-runtime.mjs';
const check={kind:'checkin',id:'2026-12-11',value:JSON.stringify({schema:1,date:'2026-12-11',zone:'Asia/Seoul',weight:71000,sleep:null,condition:3,water:0})};
test('bounded explicit schema and deletion markers; no active sessions, plan cache or duplicate records',()=>{
 const valid=validateSyncEntries([check,{kind:'meal',id:'fixture-meal-01',value:null}]);
 assert.equal(valid.entries.length,2);valid.bytes.fill(0);
 for(const input of [[check,check],[{...check,id:'2026-02-30'}],[{...check,value:JSON.stringify({...JSON.parse(check.value),owner:'other'})}],
  [{kind:'plan-cache',id:'fixture-plan-01',value:null}],[{kind:'session',id:'fixture-plan-2026-12-11',value:JSON.stringify({schema:1,date:'2026-12-11',zone:'Asia/Seoul',state:JSON.stringify({schema:1,planId:'fixture-plan-2026-12-11',phase:'SET_ACTIVE',completed:[]})})}]]){
  assert.throws(()=>validateSyncEntries(input),e=>e.status===422);
 }
 assert.throws(()=>validateSyncEntries(Array.from({length:MAX_SYNC_ENTRIES+1},(_,i)=>({kind:'meal',id:'fixture-meal-'+i,value:null}))),e=>e.code==='record_backup_capacity');
});
test('record runtime is off by default and demands a reviewed key adapter',async()=>{
 const deps={auth:{verifyIdToken:async()=>({uid:'fixture'})},appCheck:{verifyToken:async()=>({appId:'fixture-app'})},
  allowedAppIds:['fixture-app'],db:{doc(){},runTransaction(){}}};
 const runtime=createRuntime(deps);
 for(const path of ['status','consent','read','write','erase'])await assert.rejects(runtime({path:'/v1/records/'+path,method:'POST',body:{}}),e=>e.code==='record_backup_disabled');
 assert.throws(()=>createRuntime({...deps,features:{recordSync:true}}),e=>e.code==='profile_runtime_disabled');
 assert.throws(()=>new RuntimeRecordSync(deps.db),e=>e.code==='record_backup_key_required');
});
