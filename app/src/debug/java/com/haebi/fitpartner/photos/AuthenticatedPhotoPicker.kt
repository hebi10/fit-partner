package com.haebi.fitpartner.photos

import android.graphics.BitmapFactory
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId

@Composable fun AuthenticatedPhotoEntry(owner:String){
    var open by remember(owner){mutableStateOf(false)}
    OutlinedButton(onClick={open=true},modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("authenticated_photo_open")){Text("계정별 암호화 사진 선택 테스트")}
    if(open)Dialog(onDismissRequest={},properties=DialogProperties(dismissOnBackPress=false,dismissOnClickOutside=false,usePlatformDefaultWidth=false)){
        Surface(Modifier.fillMaxSize()){AuthenticatedPhotoContent(owner,onClose={open=false})}
    }
}

@Composable internal fun AuthenticatedPhotoContent(owner:String,onClose:()->Unit,namespace:String="fp-demo-encrypted-photos-v2"){
    val ctx=LocalContext.current.applicationContext
    val window=(LocalView.current.parent as? DialogWindowProvider)?.window
    DisposableEffect(window){
        val wasSecure=window?.attributes?.flags?.and(WindowManager.LayoutParams.FLAG_SECURE)!=0
        window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose{if(!wasSecure)window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)}
    }
    val vault=remember(owner,namespace){EncryptedPhotoVault(ctx,owner,namespace)}
    val scope=rememberCoroutineScope()
    var consent by remember(owner){mutableStateOf(false)}
    var busy by remember(owner){mutableStateOf(false)}
    var error by remember(owner){mutableStateOf(false)}
    var records by remember(owner){mutableStateOf<List<PrivatePhoto>>(emptyList())}
    var selected by remember(owner){mutableStateOf<String?>(null)}
    var photo by remember(owner){mutableStateOf<PhotoCopy?>(null)}
    var purge by remember(owner){mutableStateOf(false)}
    var pendingDelete by remember(owner){mutableStateOf<PrivatePhoto?>(null)}
    suspend fun refresh(){records=withContext(Dispatchers.IO){vault.list(true)}}
    fun run(action:suspend ()->Unit){
        if(busy)return
        busy=true;error=false
        scope.launch{
            try{action()}catch(e:CancellationException){throw e}catch(_:Exception){error=true}
            finally{busy=false}
        }
    }
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()){uri->
        if(uri!=null&&consent&&!busy)run{
            withContext(Dispatchers.IO){
                val stream=ctx.contentResolver.openInputStream(uri)?:throw IllegalArgumentException("Selected image unavailable")
                stream.use{vault.importSelected(true,LocalDate.now(ZoneId.of("Asia/Seoul")),it)}
            }
            refresh()
        }
    }
    LaunchedEffect(consent){
        if(consent){busy=true;error=false;try{refresh()}catch(e:CancellationException){throw e}catch(_:Exception){error=true}finally{busy=false}}
        else{records=emptyList();selected=null;photo?.png?.fill(0);photo=null}
    }
    LaunchedEffect(selected,consent){
        photo?.png?.fill(0);photo=null
        if(consent&&selected!=null){
            try{photo=withContext(Dispatchers.IO){vault.get(true,requireNotNull(selected))}}
            catch(e:CancellationException){throw e}catch(_:Exception){error=true}
        }
    }
    DisposableEffect(owner){onDispose{photo?.png?.fill(0)}}
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(rememberScrollState()).padding(20.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
        Text("계정별 비공개 사진",style=MaterialTheme.typography.headlineMedium)
        Text("개발용 인증 계정입니다. 개인정보가 없는 테스트 이미지만 선택해 주세요. 선택한 JPEG/PNG의 위치 등 메타데이터를 제거한 암호화 사본을 기기 안에 저장합니다. 원본을 수정하거나 서버로 보내지 않습니다.")
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
            Checkbox(consent,{consent=it},enabled=!busy,modifier=Modifier.testTag("private_photo_consent"))
            Text("이 계정의 테스트 사진 선택·저장·조회에 동의")
        }
        Button(onClick={picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))},
            enabled=consent&&!busy,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("private_photo_picker")){Text("기기에서 테스트 사진 선택")}
        if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
        if(error)Text("사진을 불러오거나 저장할 수 없습니다. 형식, 크기 또는 암호화 키를 확인해 주세요.",color=MaterialTheme.colorScheme.error)
        if(consent){
            Text("저장 ${records.size}장 · 암호화 · 비공개",modifier=Modifier.testTag("private_photo_count"))
            records.forEach{r->
                HorizontalDivider()
                Text(r.date.toString()+" · "+r.width+" × "+r.height)
                OutlinedButton(onClick={selected=r.id},enabled=!busy,modifier=Modifier.fillMaxWidth()){Text("보기")}
                OutlinedButton(onClick={pendingDelete=r},enabled=!busy,modifier=Modifier.fillMaxWidth()){Text("이 사본 삭제")}
            }
            photo?.let{copy->
                val bitmap=remember(copy.record.id){BitmapFactory.decodeByteArray(copy.png,0,copy.png.size)}
                if(bitmap!=null)Image(bitmap.asImageBitmap(),contentDescription="선택한 비공개 테스트 사진",modifier=Modifier.fillMaxWidth().heightIn(max=360.dp))
                TextButton(onClick={selected=null}){Text("사진 닫기")}
            }
        }
        OutlinedButton(onClick={purge=true},enabled=!busy,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("private_photo_purge")){Text("이 계정의 테스트 사본 모두 삭제")}
        OutlinedButton(onClick=onClose,enabled=!busy,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)){Text("닫기")}
    }
    if(purge)AlertDialog(onDismissRequest={purge=false},title={Text("테스트 사진 모두 삭제")},text={Text("이 계정의 암호화 사본과 암호화 키만 삭제합니다. 원본과 다른 계정 자료는 유지합니다.")},
        confirmButton={TextButton(onClick={purge=false;selected=null;run{check(withContext(Dispatchers.IO){vault.purgeAll()});records=emptyList()}}){Text("모두 삭제")}},
        dismissButton={TextButton(onClick={purge=false}){Text("취소")}})
    pendingDelete?.let{r->AlertDialog(onDismissRequest={pendingDelete=null},title={Text("사본 삭제")},text={Text("선택한 암호화 사본만 삭제합니다.")},
        confirmButton={TextButton(onClick={pendingDelete=null;selected=null;run{check(withContext(Dispatchers.IO){vault.delete(r.id,r.revision)});refresh()}}){Text("삭제")}},
        dismissButton={TextButton(onClick={pendingDelete=null}){Text("취소")}})}
}
