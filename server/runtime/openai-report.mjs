import {fail,exact,normalizeFactIds,validInt,validatePricing} from './runtime-contract.mjs';

const URL='https://api.openai.com/v1/responses';
const SYSTEM='Select up to six relevant fact identifiers from the supplied identifiers. Return only the structured identifier list. Do not infer medical conditions, generate numerical values or write advice. Never add identifiers. The application renders verified facts itself.';
export function reportRequest(pricing,ids){
  const facts=normalizeFactIds(ids);
  return {
    model:pricing.model,store:false,stream:false,max_output_tokens:pricing.outputLimit,
    input:[{role:'system',content:SYSTEM},{role:'user',content:JSON.stringify({availableFactIds:facts})}],
    text:{format:{type:'json_schema',name:'report_fact_selection',strict:true,schema:{
      type:'object',additionalProperties:false,required:['factIds'],
      properties:{factIds:{type:'array',items:{type:'string',enum:facts}}}
    }}}
  };
}
export async function readJson(response){
  const reader=response.body?.getReader();if(!reader)fail(502,'provider_response_unknown');
  const parts=[];let bytes=0;
  try{
    while(true){
      const {done,value}=await reader.read();if(done)break;
      bytes+=value.byteLength;if(bytes>262144){await reader.cancel().catch(()=>{});fail(502,'provider_response_unknown')}
      parts.push(Buffer.from(value));
    }
    return JSON.parse(Buffer.concat(parts).toString('utf8'));
  }catch{fail(502,'provider_response_unknown')}
  finally{reader.releaseLock()}
}
export function parseReportResponse(raw,pricing,ids){
  const available=normalizeFactIds(ids);
  if(raw?.model!==pricing.model||!validInt(raw?.usage?.input_tokens,0,100_000_000)||
     !validInt(raw?.usage?.output_tokens,0,100_000_000))fail(502,'provider_usage_unknown');
  const usage={inputTokens:raw.usage.input_tokens,outputTokens:raw.usage.output_tokens};
  // Refusal, truncation, unknown IDs or excess output still incur known usage.
  let selected=null;
  if(raw.status==='completed'&&Array.isArray(raw.output)){
    const content=raw.output.filter(x=>x.type==='message'&&x.role==='assistant').flatMap(x=>Array.isArray(x.content)?x.content:[]);
    if(content.length===1&&content[0].type==='output_text'&&typeof content[0].text==='string'&&content[0].text.length<=4096){
      try{
        const result=JSON.parse(content[0].text);
        if(exact(result,['factIds'])&&Array.isArray(result.factIds)&&result.factIds.length>=1&&result.factIds.length<=6&&
          new Set(result.factIds).size===result.factIds.length&&result.factIds.every(id=>available.includes(id))){
          selected=[...result.factIds];if(available.includes('safety')&&!selected.includes('safety'))selected.push('safety');
        }
      }catch{/* retain usage and reject the text */}
    }
  }
  return {usage,factIds:selected};
}
/** Actual Responses API transport, not invoked by application startup or CI.
 * Only a server secret provider may supply the credential. No client or fixture config fallback.
 */
export function createOpenAiReportProvider({enabled=false,pricing,getApiKey,transport=fetch}={}){
  if(enabled!==true)fail(503,'ai_provider_disabled');
  const config=validatePricing(pricing);
  if(typeof getApiKey!=='function'||typeof transport!=='function')fail(503,'ai_provider_config_required');
  return async function generate(ids,reservationPricing){
    if(JSON.stringify(validatePricing(reservationPricing))!==JSON.stringify(config))fail(503,'pricing_changed');
    const payload=reportRequest(config,ids),body=JSON.stringify(payload);
    // Small fixed request. The operator must benchmark the input ceiling for the pinned model.
    if(Buffer.byteLength(body,'utf8')>16384)fail(422,'provider_input_too_large');
    let raw;
    try{
      const apiKey=await getApiKey();
      if(typeof apiKey!=='string'||apiKey.length<16||apiKey.length>16384||/[\r\n]/.test(apiKey))fail(503,'ai_secret_unavailable');
      const response=await transport(URL,{method:'POST',redirect:'error',
        headers:{authorization:'Bearer '+apiKey,'content-type':'application/json',accept:'application/json'},
        body,signal:AbortSignal.timeout(20000)});
      if(!response.ok){await response.body?.cancel().catch(()=>{});fail(503,'provider_result_unknown')}
      raw=await readJson(response);
    }catch{fail(503,'provider_result_unknown')}
    return parseReportResponse(raw,config,ids);
  };
}
