import test from 'node:test';
import assert from 'node:assert/strict';
import { initializeApp, deleteApp } from 'firebase-admin/app';
import { getFirestore } from 'firebase-admin/firestore';
import { DemoProfileStore } from '../core/profile-demo-store.mjs';
import { assertDemoEnvironment, DEMO_PROJECT } from '../core/firebase-demo-ledger.mjs';
assertDemoEnvironment();
test('real Firestore demo profile transaction preserves owner and rejects stale revision', {timeout:90000}, async()=>{
  const app=initializeApp({projectId:DEMO_PROJECT},'profile-demo-test');
  const db=getFirestore(app);
  const store=new DemoProfileStore(db);
  const profile={consentVersion:'v1',adultConfirmed:true,termsAccepted:true,privacyAccepted:true,healthDataAccepted:true,externalAiAccepted:true,heightCm:'175',weightKg:'70',goal:'fitness',experience:'beginner',weeklyDays:3,equipmentIds:[],restrictions:[],timezone:'Asia/Seoul'};
  try {
    const owner='profile-fixture-a',other='profile-fixture-b';
    assert.equal((await store.save(owner,profile,0)).revision,1);
    assert.equal((await store.get(other)).profile,null);
    const results=await Promise.allSettled([store.save(owner,profile,1),store.save(owner,profile,1)]);
    assert.equal(results.filter(x=>x.status==='fulfilled').length,1);
    assert.equal(results.filter(x=>x.status==='rejected'&&x.reason.code==='profile_revision_conflict').length,1);
    const removed={...profile,healthDataAccepted:false,externalAiAccepted:false,heightCm:null,weightKg:null};
    await store.save(owner,removed,2);
    const data=await store.get(owner);
    assert.equal(data.revision,3);assert.equal(data.profile.weightKg,null);
  } finally {await db.terminate();await deleteApp(app);}
});
