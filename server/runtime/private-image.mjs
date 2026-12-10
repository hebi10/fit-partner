import {createHash} from 'node:crypto';
import {inflateSync,deflateSync,crc32} from 'node:zlib';
import {fail} from './runtime-contract.mjs';
const signature=Buffer.from([137,80,78,71,13,10,26,10]);
export const MAX_IMAGE_BYTES=8*1024*1024;
function chunk(name,body){
  const kind=Buffer.from(name,'ascii'),out=Buffer.alloc(body.length+12);
  out.writeUInt32BE(body.length);kind.copy(out,4);body.copy(out,8);
  out.writeUInt32BE(crc32(Buffer.concat([kind,body])),body.length+8);return out;
}
export const imageHash=b=>createHash('sha256').update(b).digest('hex');
/** Bounded Android-sanitized RGB/RGBA PNG input. Server independently validates and strips metadata.
 * Only non-interlaced, 8-bit PNG; reject other formats/critical chunks, malformed CRC and trailing data.
 */
export function sanitizePrivatePng(bytes){
  if(!Buffer.isBuffer(bytes)||bytes.length<45||bytes.length>MAX_IMAGE_BYTES||!bytes.subarray(0,8).equals(signature))fail(422,'invalid_png');
  let offset=8,header=null,end=false,started=false,closed=false,width=0,height=0,channels=0,count=0;
  const compressed=[];
  while(offset<bytes.length){
    if(++count>2048||offset+12>bytes.length)fail(422,'invalid_png');
    const size=bytes.readUInt32BE(offset),next=offset+12+size;
    if(next>bytes.length)fail(422,'invalid_png');
    const type=bytes.subarray(offset+4,offset+8),name=type.toString('ascii'),data=bytes.subarray(offset+8,next-4);
    if(!/^[A-Za-z]{4}$/.test(name)||crc32(bytes.subarray(offset+4,next-4))!==bytes.readUInt32BE(next-4))fail(422,'invalid_png');
    if(!header&&name!=='IHDR')fail(422,'invalid_png');
    if(name==='IHDR'){
      if(header||size!==13)fail(422,'invalid_png');
      width=data.readUInt32BE(0);height=data.readUInt32BE(4);channels=data[9]===2?3:data[9]===6?4:0;
      if(width<1||height<1||width>1600||height>1600||data[8]!==8||!channels||data[10]||data[11]||data[12])fail(422,'unsupported_png');
      header=Buffer.from(data);
    }else if(name==='IDAT'){
      if(closed||!size)fail(422,'invalid_png');
      started=true;compressed.push(data);
    }else if(name==='IEND'){
      if(size||!started||next!==bytes.length)fail(422,'invalid_png');
      end=true;break;
    }else{
      if(started)closed=true;
      // No palette/transparency or APNG. Reject all unknown critical chunks.
      if(name==='tRNS'||name==='acTL'||name==='fcTL'||name==='fdAT'||(type[0]&32)===0)fail(422,'unsupported_png');
      // Ancillary metadata (including eXIf, text, ICC) is deliberately not copied.
    }
    offset=next;
  }
  if(!end||!header)fail(422,'invalid_png');
  const row=width*channels+1,expected=row*height;
  let pixels;
  try{pixels=inflateSync(Buffer.concat(compressed),{maxOutputLength:expected});}catch{fail(422,'invalid_png_pixels')}
  if(pixels.length!==expected)fail(422,'invalid_png_pixels');
  for(let i=0;i<expected;i+=row)if(pixels[i]>4)fail(422,'invalid_png_pixels');
  const clean=Buffer.concat([signature,chunk('IHDR',header),chunk('IDAT',deflateSync(pixels)),chunk('IEND',Buffer.alloc(0))]);
  if(clean.length>MAX_IMAGE_BYTES)fail(422,'image_too_large');
  return {bytes:clean,width,height,sha256:imageHash(clean)};
}
export function decodePhotoInput(value){
  if(typeof value!=='string'||value.length>Math.ceil(MAX_IMAGE_BYTES/3)*4||!value.length||!/^[A-Za-z0-9+/]+={0,2}$/.test(value)||value.length%4!==0)fail(400,'invalid_image_encoding');
  const bytes=Buffer.from(value,'base64');
  if(bytes.toString('base64')!==value)fail(400,'invalid_image_encoding');
  return sanitizePrivatePng(bytes);
}
