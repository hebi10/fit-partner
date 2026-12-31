package com.haebi.fitpartner.records

import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import java.security.MessageDigest

/** The destination is chosen by the user. Never creates an app-cache plaintext file. */
@Composable internal fun RuntimeRecordExportControls(access:RuntimeRecordAccess,outerBusy:Boolean){
    val context=LocalContext.current.applicationContext
    val scope=rememberCoroutineScope()
    val latest by rememberUpdatedState(access)
    val latestBusy by rememberUpdatedState(outerBusy)
    val repo=remember(access.uid){RuntimeRecordRepository(context,access.uid,access.currentUid,access.healthAllowed)}
    var confirm by remember{mutableStateOf(false)}
    var awaiting by remember{mutableStateOf(false)}
    var working by remember{mutableStateOf(false)}
    var notice by remember{mutableStateOf("")}
    fun owns()=latest.uid==access.uid&&latest.currentUid()==access.uid
    fun allowed()=owns()&&latest.healthAllowed()
    val chooser=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")){ uri:Uri?->
        val requested=awaiting
        awaiting=false
        if(uri!=null&&requested){
            working=true
            scope.launch{
                var bytes:ByteArray?=null
                var completed=false
                try{
                    check(allowed()&&!latestBusy)
                    bytes=repo.exportDeviceRecords()
                    val data=requireNotNull(bytes)
                    withContext(Dispatchers.IO){
                        check(allowed())
                        val resolver=context.contentResolver
                        requireNotNull(resolver.openOutputStream(uri,"wt")).use{stream->
                            var start=0
                            while(start<data.size){
                                ensureActive()
                                check(allowed())
                                val size=minOf(65536,data.size-start)
                                stream.write(data,start,size)
                                start+=size
                            }
                            stream.flush()
                        }
                        val expected=MessageDigest.getInstance("SHA-256").digest(data)
                        val actual=MessageDigest.getInstance("SHA-256")
                        val buffer=ByteArray(65536)
                        try{
                            var total=0
                            requireNotNull(resolver.openInputStream(uri)).use{stream->
                                while(true){
                                    ensureActive()
                                    check(allowed())
                                    val n=stream.read(buffer)
                                    if(n<0)break
                                    check(n>0&&total+n<=data.size)
                                    actual.update(buffer,0,n)
                                    total+=n
                                }
                            }
                            check(total==data.size&&MessageDigest.isEqual(expected,actual.digest()))
                        }finally{buffer.fill(0);expected.fill(0)}
                        check(allowed())
                    }
                    ensureActive()
                    check(allowed())
                    completed=true
                    notice="기기 기록 JSON 파일을 저장했습니다. 선택한 위치에서 확인하세요."
                }catch(e:CancellationException){throw e}
                catch(_:Exception){notice="내보내기가 실패했습니다. 계정과 저장 위치를 확인하고 다시 시도하세요."}
                finally{
                    bytes?.fill(0)
                    if(!completed){
                        val removed=withContext(NonCancellable+Dispatchers.IO){
                            runCatching{DocumentsContract.deleteDocument(context.contentResolver,uri)}.getOrDefault(false)
                        }
                        if(!removed)notice="저장 실패 후 파일을 자동 정리하지 못했습니다. 선택한 위치의 불완전한 JSON 파일을 삭제하세요."
                    }
                    working=false
                }
            }
        }else if(uri!=null){
            // A stale result (e.g. process recreation) must not export under another account.
            notice="이전 저장 요청이 종료되었습니다. 선택한 위치의 빈 파일을 확인하고 다시 시도하세요."
        }else if(requested){
            notice="파일 저장을 취소했습니다. 기기 기록은 그대로 남아 있습니다."
        }
    }
    Text("기기 기록 내보내기",style=MaterialTheme.typography.titleLarge)
    Text("상태·식단·운동(진행 중 포함)·보고서 기록을 JSON으로 저장합니다. 서버 백업·프로필·사진·커뮤니티·캐시된 계획은 제외됩니다.")
    Text("내보낸 파일은 암호화되지 않습니다. 선택한 저장 위치의 제공자도 파일에 접근할 수 있습니다.")
    OutlinedButton(onClick={notice="";confirm=true},enabled=!outerBusy&&!working&&!awaiting&&allowed(),
        modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("runtime_export_device_records")){
        Text("기기 기록 내보내기")
    }
    if(!latest.healthAllowed())Text("건강정보 처리 동의가 필요한 상태입니다.")
    if(working||awaiting)LinearProgressIndicator(Modifier.fillMaxWidth())
    if(notice.isNotBlank())Text(notice,modifier=Modifier.testTag("runtime_export_notice").semantics{liveRegion=LiveRegionMode.Polite})
    if(confirm)AlertDialog(onDismissRequest={confirm=false},title={Text("기기 기록 파일 저장")},
        text={Text("현재 계정의 이 기기 기록만 저장합니다. 서버 백업·프로필·사진·커뮤니티·캐시된 계획은 제외됩니다.\n\n민감한 건강정보가 들어 있는 평문 JSON 파일입니다. 직접 관리할 수 있는 위치에만 저장하세요. 이후 앱에서 기록을 삭제해도 이 파일은 남습니다.",
            modifier=Modifier.testTag("runtime_export_scope"))},
        confirmButton={TextButton(onClick={
            confirm=false
            if(allowed()&&!latestBusy){
                awaiting=true
                try{chooser.launch("fit-partner-records.json")}catch(_:Exception){awaiting=false;notice="파일 저장 화면을 열 수 없습니다."}
            }
        },enabled=allowed()&&!latestBusy){Text("저장 위치 선택")}},
        dismissButton={TextButton(onClick={confirm=false}){Text("취소")}})
}
