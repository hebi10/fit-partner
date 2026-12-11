import test from 'node:test';
import assert from 'node:assert/strict';
import {challengeWeek,RuntimeWorkoutAttendance,attendanceSummary} from '../runtime/workout-attendance.mjs';
import {createRuntime} from '../runtime/create-runtime.mjs';

test('weekly attendance uses a fixed Monday-Sunday Korean server calendar',()=>{
 const before=challengeWeek(Date.parse('2026-12-13T14:59:59Z'));
 assert.equal(before.today,'2026-12-13');
 assert.deepEqual(before.dates,['2026-12-07','2026-12-08','2026-12-09','2026-12-10','2026-12-11','2026-12-12','2026-12-13']);
 const after=challengeWeek(Date.parse('2026-12-13T15:00:00Z'));
 assert.equal(after.today,'2026-12-14');assert.equal(after.dates[0],'2026-12-14');
 assert.equal(attendanceSummary(),'운동 계획 완료 · 6세트 (사용자 입력 기반 앱 진행 기록)');
});
test('attendance is default off, requires plan and community dependencies, rejects unconfirmed or extra client values',async()=>{
 const db={doc(){throw Error('No DB read')},runTransaction(){throw Error('No DB write')}};
 const deps={db,auth:{verifyIdToken:async()=>({uid:'fixture'})},appCheck:{verifyToken:async()=>({appId:'fixture-app'})},allowedAppIds:['fixture-app']};
 const runtime=createRuntime(deps);
 for(const path of ['week','consent','start','event'])await assert.rejects(runtime({method:'POST',path:'/v1/challenge/'+path,body:{}}),e=>e.code==='challenge_disabled');
 assert.throws(()=>createRuntime({...deps,features:{workoutChallenge:true}}),e=>e.code==='challenge_dependencies_required');
 const attendance=new RuntimeWorkoutAttendance(db);
 const start={sessionId:'fixture-session',planId:'fixture-plan',planDate:'2026-12-11',participationConfirmed:true};
 for(const v of [{...start,participationConfirmed:false},{...start,planDate:'2026-02-30'},{...start,reps:10},{...start,owner:'other'}])
  await assert.rejects(attendance.start('fixture-owner',v),e=>e.code==='invalid_challenge_start');
 const event={attemptId:'a'.repeat(64),expectedRevision:1,event:'finish'};
 for(const v of [{...event,completedSets:6},{...event,event:'credit'},{...event,expectedRevision:0},{...event,weight:60}])
  await assert.rejects(attendance.advance('fixture-owner',v),e=>e.code==='invalid_challenge_event');
});
