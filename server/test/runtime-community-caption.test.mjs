import test from 'node:test';
import assert from 'node:assert/strict';
import {validCommunityCaption} from '../runtime/media-publication.mjs';
import {createRuntime} from '../runtime/create-runtime.mjs';
test('bounded community captions and feature-disabled routes',async()=>{
 assert.equal(validCommunityCaption('합성 운동 기록',false),true);
 assert.equal(validCommunityCaption('',true),true);
 for(const s of ['','   ','a'.repeat(301),'a\nb','a\u202eb','a\u0000b'])assert.equal(validCommunityCaption(s,false),false);
 const runtime=createRuntime({auth:{verifyIdToken:async()=>({uid:'fixture'})},appCheck:{verifyToken:async()=>({appId:'fixture'})},
  db:{doc(){throw Error('No DB read')},runTransaction(){throw Error('No DB write')}},allowedAppIds:['fixture']});
 for(const path of ['mine','react','role','submit','queue','review']){
  await assert.rejects(runtime({path:'/v1/community-media/'+path,method:'POST',body:{}}),e=>e.code==='media_publication_disabled');
 }
});
