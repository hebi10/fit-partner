package com.haebi.fitpartner.photos

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.Paint
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.time.ZoneId

private val access=PhotoAccess("fixture-photo-preview",true,true)

private fun syntheticImage(index:Int):ByteArray{
    val bitmap=Bitmap.createBitmap(240,320,Bitmap.Config.ARGB_8888)
    try{
        val canvas=Canvas(bitmap)
        canvas.drawColor(AndroidColor.rgb(238,238,238))
        val paint=Paint(Paint.ANTI_ALIAS_FLAG)
        paint.color=AndroidColor.rgb(55,55,55)
        canvas.drawRect(26f,40f,214f,280f,paint)
        paint.color=AndroidColor.rgb(180,180,180)
        canvas.drawCircle(120f,110f+(index%4)*30,50f,paint)
        return ByteArrayOutputStream().use{check(bitmap.compress(Bitmap.CompressFormat.PNG,100,it));it.toByteArray()}
    }finally{bitmap.recycle()}
}
@Composable fun PrivatePhotoPreviewEntry(){
    var open by remember{mutableStateOf(false)}
    OutlinedButton(onClick={open=true},modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("photo_open")){Text("비공개 사진 기록 테스트")}
    if(open)Dialog(onDismissRequest={open=false},properties=DialogProperties(usePlatformDefaultWidth=false)){
        Surface(Modifier.fillMaxSize()){PrivatePhotoContent(onClose={open=false})}
    }
}
@Composable internal fun PrivatePhotoContent(onClose:()->Unit,namespace:String="fp-demo-photos-v1"){
    val ctx=LocalContext.current.applicationContext
    val store=remember(namespace){PrivatePhotoStore(ctx,namespace)}
    val scope=rememberCoroutineScope()
    var records by remember{mutableStateOf<List<PrivatePhoto>>(emptyList())}
    var selected by remember{mutableStateOf<List<String>>(emptyList())}
    var copies by remember{mutableStateOf<List<PhotoCopy>>(emptyList())}
    var busy by remember{mutableStateOf(true)}
    var failed by remember{mutableStateOf(false)}
    var pendingDelete by remember{mutableStateOf<PrivatePhoto?>(null)}
    suspend fun load(){records=withContext(Dispatchers.IO){store.list(access)};selected=selected.filter{id->records.any{it.id==id}}}
    LaunchedEffect(store){try{load()}catch(e:CancellationException){throw e}catch(_:Exception){failed=true}finally{busy=false}}
    LaunchedEffect(selected,records){
        val requested=selected.toList()
        try{
            // Publish the complete result once; avoid removing and recreating the comparison tree on every load.
            copies=withContext(Dispatchers.IO){requested.mapNotNull{store.get(access,it)}}
        }catch(e:CancellationException){throw e}catch(_:Exception){copies=emptyList();failed=true}
    }
    // Never display a stale copy after deselection, deletion or a revision change.
    val visibleCopies=selected.mapNotNull{id->
        copies.firstOrNull{copy->copy.record.id==id&&records.any{it.id==id&&it.revision==copy.record.revision}}
    }
    fun mutate(action:()->Unit){
        if(busy)return
        busy=true;failed=false
        scope.launch{
            try{withContext(Dispatchers.IO){action()};load()}
            catch(e:CancellationException){throw e}catch(_:Exception){failed=true}finally{busy=false}
        }
    }
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(rememberScrollState()).padding(20.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
        Text("비공개 사진 기록",style=MaterialTheme.typography.headlineMedium)
        Text("개발용 합성 이미지만 사용합니다. 원본 사진 선택·외부 전송·공개는 현재 연결하지 않았습니다.")
        Text("내부 저장 · 비공개",style=MaterialTheme.typography.labelLarge)
        if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
        if(failed)Text("사진 저장 또는 조회에 실패했습니다.",color=MaterialTheme.colorScheme.error)
        Button(onClick={
            val index=records.size
            mutate{ByteArrayInputStream(syntheticImage(index)).use{store.add(access,LocalDate.now(ZoneId.of("Asia/Seoul")),"테스트 기록",it)}}
        },enabled=!busy,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("photo_add")){Text("합성 사진 추가")}
        Text("비공개 기록 ${records.size}장",modifier=Modifier.testTag("photo_count"))
        if(records.isEmpty()&&!busy)Text("저장된 사진이 없습니다.",modifier=Modifier.testTag("photo_empty"))
        records.forEach{record->key(record.id){
            HorizontalDivider()
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                Column(Modifier.weight(1f)){
                    Text(record.date.toString());Text(record.memo)
                    Text("${record.width} × ${record.height} · 비공개",style=MaterialTheme.typography.bodySmall)
                }
                Checkbox(record.id in selected,{checked->
                    selected=if(checked)(selected+record.id).takeLast(2) else selected-record.id
                },enabled=!busy,modifier=Modifier.testTag("photo_select_"+record.id))
            }
            OutlinedButton(onClick={pendingDelete=record},enabled=!busy,modifier=Modifier.fillMaxWidth().testTag("photo_delete_"+record.id)){Text("삭제")}
        }}
        if(visibleCopies.isNotEmpty()){
            Text(if(visibleCopies.size==2)"선택한 두 사진 비교" else "사진 상세",style=MaterialTheme.typography.titleLarge,modifier=Modifier.testTag("photo_comparison"))
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                visibleCopies.forEach{copy->key(copy.record.id,copy.record.revision){
                    val bitmap=remember(copy.record.id,copy.record.revision){BitmapFactory.decodeByteArray(copy.png,0,copy.png.size)}
                    Column(Modifier.weight(1f)){
                        if(bitmap!=null)Image(bitmap.asImageBitmap(),contentDescription="합성 사진 ${copy.record.date}",modifier=Modifier.fillMaxWidth().aspectRatio(.75f))
                        Text(copy.record.date.toString())
                    }
                }}
            }
        }
        OutlinedButton(onClick=onClose,enabled=!busy,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)){Text("닫기")}
    }
    pendingDelete?.let{record->
        AlertDialog(onDismissRequest={pendingDelete=null},title={Text("비공개 사진 삭제")},text={Text("앱 내부의 합성 사본만 삭제합니다.")},
            confirmButton={TextButton(onClick={pendingDelete=null;mutate{check(store.delete(access,record.id,record.revision))}},modifier=Modifier.testTag("photo_confirm_delete")){Text("삭제")}},
            dismissButton={TextButton(onClick={pendingDelete=null}){Text("취소")}})
    }
}
