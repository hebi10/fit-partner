import {fail,validInt,validatePricing} from './runtime-contract.mjs';
import {selectionInput,validateSelection} from './plan-selection.mjs';
import {readJson} from './openai-report.mjs';

const URL='https://api.openai.com/v1/responses';
const SYSTEM='Select one push, one pull and one lower-body exercise identifier per supplied visit offset, in order. Use only the supplied identifiers from each respective group. Return only the structured selection. Never generate instructions, health advice, load, repetitions or free text. The server assigns reviewed training limits.';
export function planRequest(pricing,prepared){
 const input=selectionInput(prepared),id=values=>({type:'string',enum:values});
 return {model:pricing.model,store:false,stream:false,max_output_tokens:pricing.outputLimit,
  input:[{role:'system',content:SYSTEM},{role:'user',content:JSON.stringify(input)}],
  text:{format:{type:'json_schema',name:'workout_plan_selection',strict:true,schema:{type:'object',additionalProperties:false,
   required:['days'],properties:{days:{type:'array',items:{type:'object',additionalProperties:false,
    required:['offset','pushExerciseId','pullExerciseId','lowerExerciseId'],properties:{
     offset:{type:'integer',enum:input.visitOffsets},pushExerciseId:id(input.pushExerciseIds),
     pullExerciseId:id(input.pullExerciseIds),lowerExerciseId:id(input.lowerExerciseIds)}}}}}}}};
}
export function parsePlanResponse(raw,pricing,prepared){
 if(raw?.model!==pricing.model||!validInt(raw?.usage?.input_tokens,0,100_000_000)||
   !validInt(raw?.usage?.output_tokens,0,100_000_000))fail(502,'provider_usage_unknown');
 const usage={inputTokens:raw.usage.input_tokens,outputTokens:raw.usage.output_tokens};
 let selection=null;
 if(raw.status==='completed'&&Array.isArray(raw.output)){
  const content=raw.output.filter(x=>x.type==='message'&&x.role==='assistant').flatMap(x=>Array.isArray(x.content)?x.content:[]);
  if(content.length===1&&content[0].type==='output_text'&&typeof content[0].text==='string'&&content[0].text.length<=8192){
   try{selection=validateSelection(prepared,JSON.parse(content[0].text))}catch{/* Known usage still settles. */}
  }
 }
 return {usage,selection};
}
export function createOpenAiPlanProvider({enabled=false,pricing,getApiKey,transport=fetch}={}){
 if(enabled!==true)fail(503,'ai_provider_disabled');
 const config=validatePricing(pricing);
 if(typeof getApiKey!=='function'||typeof transport!=='function')fail(503,'ai_provider_config_required');
 return async(prepared,reservationPricing)=>{
  if(JSON.stringify(validatePricing(reservationPricing))!==JSON.stringify(config))fail(503,'pricing_changed');
  const body=JSON.stringify(planRequest(config,prepared));
  if(Buffer.byteLength(body,'utf8')>32768)fail(422,'provider_input_too_large');
  let raw;
  try{
   const key=await getApiKey();
   if(typeof key!=='string'||key.length<16||key.length>16384||/[\r\n]/.test(key))fail(503,'ai_secret_unavailable');
   const response=await transport(URL,{method:'POST',redirect:'error',
    headers:{authorization:'Bearer '+key,'content-type':'application/json',accept:'application/json'},
    body,signal:AbortSignal.timeout(20000)});
   if(!response.ok){await response.body?.cancel().catch(()=>{});fail(503,'provider_result_unknown')}
   raw=await readJson(response);
  }catch{fail(503,'provider_result_unknown')}
  return parsePlanResponse(raw,config,prepared);
 };
}
