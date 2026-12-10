import test from 'node:test';
import assert from 'node:assert/strict';
import {deflateSync,crc32} from 'node:zlib';
import {sanitizePrivatePng,decodePhotoInput} from '../runtime/private-image.mjs';
import {mealRequest,parseMealResponse,validateMealEstimate,createOpenAiMealPhotoProvider} from '../runtime/openai-meal-photo.mjs';
import {createRuntime} from '../runtime/create-runtime.mjs';
function chunk(name,body){
 const kind=Buffer.from(name),out=Buffer.alloc(body.length+12);out.writeUInt32BE(body.length);kind.copy(out,4);body.copy(out,8);
 out.writeUInt32BE(crc32(Buffer.concat([kind,body])),body.length+8);return out;
}
function png({width=1,height=1,pixels=Buffer.from([0,25,50,75]),metadata=true}={}){
 const head=Buffer.alloc(13);head.writeUInt32BE(width);head.writeUInt32BE(height,4);head[8]=8;head[9]=2;
 return Buffer.concat([Buffer.from([137,80,78,71,13,10,26,10]),chunk('IHDR',head),...(metadata?[chunk('tEXt',Buffer.from('Location\0TEST_ONLY'))]:[]),chunk('IDAT',deflateSync(pixels)),chunk('IEND',Buffer.alloc(0))]);
}
const price={version:'test-v1',model:'fixture-model',inputMilliKrwPerMillion:1000000,outputMilliKrwPerMillion:2000000,inputCeiling:2048,outputLimit:128,globalMonthlyBudgetMilliKrw:50000};
const estimate={status:'estimated',kcalMin:200,kcalMax:450,proteinMinG:10,proteinMaxG:25,carbMinG:20,carbMaxG:40,fatMinG:5,fatMaxG:15};
test('sanitizes PNG metadata, checks integrity and rejects trailing bytes',()=>{
 const original=png(),safe=sanitizePrivatePng(original);
 assert.equal(safe.width,1);assert.equal(safe.height,1);assert.ok(original.includes(Buffer.from('TEST_ONLY')));
 assert.ok(!safe.bytes.includes(Buffer.from('TEST_ONLY')));
 assert.equal(decodePhotoInput(original.toString('base64')).sha256,safe.sha256);
 const corrupt=Buffer.from(original);corrupt[corrupt.length-1]^=1;
 assert.throws(()=>sanitizePrivatePng(corrupt),e=>e.code==='invalid_png');
 assert.throws(()=>sanitizePrivatePng(Buffer.concat([original,Buffer.from([0])])),e=>e.code==='invalid_png');
});
test('rejects unsupported geometry, invalid raster and noncanonical encoding',()=>{
 assert.throws(()=>sanitizePrivatePng(png({width:1601})),e=>e.code==='unsupported_png');
 assert.throws(()=>sanitizePrivatePng(png({pixels:Buffer.alloc(100)})),e=>e.code==='invalid_png_pixels');
 assert.throws(()=>sanitizePrivatePng(png({pixels:Buffer.from([5,1,1,1])})),e=>e.code==='invalid_png_pixels');
 assert.throws(()=>decodePhotoInput('not a PNG'),e=>e.code==='invalid_image_encoding');
});
test('nutrition is a range requiring confirmation and does not accept provider prose',()=>{
 assert.equal(validateMealEstimate(estimate).requiresUserConfirmation,true);
 for(const e of [{...estimate,kcalMax:1},{...estimate,kcalMin:450},{...estimate,advice:'unsafe'}, {...estimate,fatMaxG:999}]){
  assert.equal(validateMealEstimate(e),null);
 }
 const unknown=Object.fromEntries(Object.keys(estimate).map(k=>[k,k==='status'?'insufficient':null]));
 assert.equal(validateMealEstimate(unknown).requiresManualEntry,true);
 const raw={status:'completed',model:price.model,usage:{input_tokens:100,output_tokens:20},output:[{type:'message',role:'assistant',content:[{type:'output_text',text:JSON.stringify(estimate)}]}]};
 assert.equal(parseMealResponse(raw,price).estimate.kcalMax,450);
 assert.equal(parseMealResponse({...raw,status:'incomplete'},price).estimate,null);
 assert.throws(()=>parseMealResponse({...raw,usage:null},price),e=>e.code==='provider_usage_unknown');
});
test('photo provider submits one stripped image with store disabled and known cost usage',async()=>{
 const original=png();let calls=0;
 const provider=createOpenAiMealPhotoProvider({enabled:true,pricing:price,getApiKey:async()=> 'fixture-not-real-secret',transport:async(url,opts)=>{
  calls++;assert.equal(url,'https://api.openai.com/v1/responses');assert.equal(opts.redirect,'error');
  const req=JSON.parse(opts.body);assert.equal(req.store,false);assert.equal(req.text.format.strict,true);
  const content=req.input[1].content;assert.equal(content[1].type,'input_image');assert.equal(content[1].detail,'low');
  const bytes=Buffer.from(content[1].image_url.split(',')[1],'base64');assert.ok(!bytes.includes(Buffer.from('TEST_ONLY')));
  return new Response(JSON.stringify({status:'completed',model:price.model,usage:{input_tokens:100,output_tokens:20},output:[{type:'message',role:'assistant',content:[{type:'output_text',text:JSON.stringify(estimate)}]}]}));
 }});
 assert.equal((await provider(original,price)).estimate.estimated,true);assert.equal(calls,1);
 await assert.rejects(provider(original,{...price,version:'other'}),e=>e.code==='pricing_changed');assert.equal(calls,1);
});
test('runtime media routes are disabled unless explicitly enabled',async()=>{
 const runtime=createRuntime({auth:{verifyIdToken:async()=>({uid:'fixture'})},appCheck:{verifyToken:async()=>({appId:'fixture'})},db:{doc(){},runTransaction(){}},allowedAppIds:['fixture']});
 for(const [path,code] of [['/v1/media/upload','private_media_disabled'],['/v1/community-media/feed','media_publication_disabled'],['/v1/ai/meal-photo','photo_ai_disabled']]){
  await assert.rejects(runtime({path,method:'POST',body:{}}),e=>e.code===code);
 }
});
