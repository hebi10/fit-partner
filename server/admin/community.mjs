let token=null,busy=false;
const $=id=>document.getElementById(id);
const status=s=>{$('status').textContent=s};
async function request(path,body){
 const res=await fetch(path,{method:'POST',headers:{'content-type':'application/json','x-fp-demo':'1',...(token?{authorization:'Bearer '+token}:{})},
  body:JSON.stringify(body),cache:'no-store',redirect:'error'});
 const data=await res.json();
 if(!res.ok){if(res.status===401||res.status===403)logout();throw Error('요청을 처리할 수 없습니다. 권한 또는 최신 상태를 확인하세요.');}
 return data;
}
function logout(){token=null;$('panel').hidden=true;$('login').hidden=false;$('queue').replaceChildren();$('audit').replaceChildren();$('password').value='';}
function text(tag,value){const el=document.createElement(tag);el.textContent=value;return el;}
async function refresh(){
 const [queue,audit]=await Promise.all([request('/v1/community/admin/queue',{}),request('/v1/community/admin/audit',{})]);
 $('queue').replaceChildren();
 if(!queue.length)$('queue').append(text('p','검토 대기 게시물이 없습니다.'));
 for(const item of queue){
  const section=document.createElement('section');
  section.append(text('h3',item.state==='reported'?'신고 접수':'승인 대기'),text('p',item.text),text('p','신고 사유: '+(item.reportReasons.join(', ')||'없음')));
  for(const [decision,label] of [['approve','승인'],['hide','숨김'],['delete','삭제']]){
   const button=text('button',label);button.type='button';button.addEventListener('click',()=>run(async()=>{
    if(decision==='delete'&&!confirm('이 합성 게시물을 삭제할까요?'))return;
    await request('/v1/community/admin/review',{postId:item.id,revision:item.revision,decision});await refresh();status('검토 결과를 저장했습니다.');
   }));section.append(button);
  }
  $('queue').append(section);
 }
 $('audit').replaceChildren(...audit.slice(-50).reverse().map(item=>text('li',new Date(item.at).toLocaleString('ko-KR')+' · '+item.action+' · '+item.target.slice(0,12))));
}
async function run(fn){
 if(busy)return;busy=true;
 try{await fn()}catch(e){status(e.message||'개발 서버에 연결할 수 없습니다.')}finally{busy=false;}
}
$('signin').addEventListener('click',()=>run(async()=>{
 if(!$('terms').checked){status('테스트 이용 조건을 확인해 주세요.');return;}
 const password=$('password').value;$('password').value='';
 const result=await request('/demo/admin-login',{email:$('email').value,password});
 token=result.idToken;
 await request('/v1/community/enroll',{adult:true,termsAccepted:true,version:'v1'});
 $('login').hidden=true;$('panel').hidden=false;await refresh();status('개발용 관리자 인증 완료');
}));
$('refresh').addEventListener('click',()=>run(refresh));
$('logout').addEventListener('click',()=>{logout();status('로그아웃했습니다.');});
