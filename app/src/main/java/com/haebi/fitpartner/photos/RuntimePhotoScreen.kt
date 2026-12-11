package com.haebi.fitpartner.photos

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.haebi.fitpartner.health.*
import com.haebi.fitpartner.records.RuntimeRecordAccess
import com.haebi.fitpartner.records.RuntimeRecordRepository
import com.haebi.fitpartner.runtime.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

internal fun photoReadAllowed(account:RuntimeAccountStatus)=account.registered&&account.photoConsent&&"privateMedia" in account.features
internal fun mealPhotoAllowed(account:RuntimeAccountStatus)=photoReadAllowed(account)&&account.aiConsent&&
    "mealPhoto" in account.features&&account.serviceState in setOf("paid_active","paid_grace","paid_canceled")
private fun purposeLabel(p:PhotoPurpose)=if(p==PhotoPurpose.PROGRESS)"변화 기록" else "식단 사진"
private class ViewedPhoto(val photo:RemotePhoto,val bitmap:Bitmap)
private class PendingPhoto(val key:String,val clean:PhotoSanitizer.Sanitized,val bitmap:Bitmap)
private data class ConfirmedConsent(val revision:Long,val accepted:Boolean)
@Composable internal fun RuntimePhotoControls(account:RuntimeAccountStatus,access:RuntimeRecordAccess,client:RuntimePhotoClient,
    nutrition:RuntimeNutritionClient?,zone:String,outerBusy:Boolean,onRefresh:()->Unit){
    var open by remember{mutableStateOf(false)}
    if("privateMedia" !in account.features){
        Text("비공개 사진 저장 서버가 아직 활성화되지 않았습니다.",modifier=Modifier.testTag("runtime_photo_disabled"))
        return
    }
    OutlinedButton(onClick={open=true},enabled=!outerBusy,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("runtime_photo_open")){
        Text("비공개 사진 기록")
    }
    if(open)Dialog(onDismissRequest={},properties=DialogProperties(usePlatformDefaultWidth=false,
        dismissOnBackPress=false,dismissOnClickOutside=false,securePolicy=SecureFlagPolicy.SecureOn)){
        Surface(Modifier.fillMaxSize()){
            RuntimePhotoContent(account,access,client,nutrition,zone,outerBusy,onRefresh,{open=false})
        }
    }
}
@Composable private fun PhotoButton(label:String,tag:String,enabled:Boolean,onClick:()->Unit){
    OutlinedButton(onClick=onClick,enabled=enabled,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag(tag)){Text(label)}
}
@Composable internal fun RuntimePhotoContent(account:RuntimeAccountStatus,access:RuntimeRecordAccess,client:RuntimePhotoClient,
    nutrition:RuntimeNutritionClient?,zone:String,outerBusy:Boolean,onRefresh:()->Unit,onClose:()->Unit){
    val ctx=LocalContext.current.applicationContext
    val scope=rememberCoroutineScope()
    val focus=LocalFocusManager.current
    val keyboard=LocalSoftwareKeyboardController.current
    val repo=remember(access.uid){RuntimeRecordRepository(ctx,access.uid,access.currentUid,access.healthAllowed)}
    val currentAccount by rememberUpdatedState(account)
    val currentAccess by rememberUpdatedState(access)
    val currentOuterBusy by rememberUpdatedState(outerBusy)
    var rows by remember{mutableStateOf<List<RemotePhoto>>(emptyList())}
    var pending by remember{mutableStateOf<PendingPhoto?>(null)}
    var viewed by remember{mutableStateOf<List<ViewedPhoto>>(emptyList())}
    var date by remember{mutableStateOf(LocalDate.now(ZoneId.of(zone)))}
    var purpose by remember{mutableStateOf(PhotoPurpose.PROGRESS)}
    var memo by remember{mutableStateOf("")}
    var confirmedUpload by remember{mutableStateOf(false)}
    var confirmedFood by remember{mutableStateOf(false)}
    var consentDialog by remember{mutableStateOf<Boolean?>(null)}
    var consentChange by remember{mutableStateOf<ConfirmedConsent?>(null)}
    var delete by remember{mutableStateOf<RemotePhoto?>(null)}
    var editMemo by remember{mutableStateOf<RemotePhoto?>(null)}
    var memoDraft by remember{mutableStateOf("")}
    var download by remember{mutableStateOf<RemotePhoto?>(null)}
    var busy by remember{mutableStateOf(false)}
    var notice by remember{mutableStateOf("")}
    var estimate by remember{mutableStateOf<NutritionRange?>(null)}
    var analyzed by remember{mutableStateOf<RemotePhoto?>(null)}
    var food by remember{mutableStateOf("")}
    var grams by remember{mutableStateOf("")}
    var mealType by remember{mutableStateOf(MealType.LUNCH)}
    var confirmedEstimate by remember{mutableStateOf(false)}
    val locked=busy||outerBusy
    val today=LocalDate.now(ZoneId.of(zone))
    fun owner()=currentAccess.uid==access.uid&&currentAccess.currentUid()==access.uid&&currentAccount.registered&&
        "privateMedia" in currentAccount.features&&!currentOuterBusy
    fun readable()=owner()&&photoReadAllowed(currentAccount)&&currentAccess.healthAllowed()&&consentChange==null
    fun aiAllowed()=readable()&&nutrition!=null&&mealPhotoAllowed(currentAccount)
    fun clearEstimate(){estimate=null;analyzed=null;confirmedFood=false;confirmedEstimate=false;food="";grams=""}
    fun clearImages(){pending?.clean?.png?.fill(0);pending=null;viewed=emptyList();confirmedUpload=false;editMemo=null;memoDraft="";download=null;clearEstimate()}
    val latestPending by rememberUpdatedState(pending)
    DisposableEffect(access.uid){onDispose{latestPending?.clean?.png?.fill(0)}}
    LaunchedEffect(account.accountRevision,account.photoConsent,account.aiConsent,account.features,account.serviceState){
        val change=consentChange
        if(change!=null&&account.accountRevision>=change.revision&&account.photoConsent==change.accepted)consentChange=null
        if(!photoReadAllowed(account)||!access.healthAllowed()){
            clearImages();rows=rows.map{it.copy(memo="",memoRevision=1)}
        }
        else if(!mealPhotoAllowed(account))clearEstimate()
    }
    suspend fun load(){
        check(owner())
        val result=client.list(access.uid)
        check(owner())
        rows=if(readable())result else result.map{it.copy(memo="",memoRevision=1)}
        viewed=if(readable())viewed.mapNotNull{v->rows.firstOrNull{samePhotoImage(it,v.photo)}?.let{ViewedPhoto(it,v.bitmap)}}else emptyList()
        analyzed?.let{a->val current=rows.firstOrNull{samePhotoImage(it,a)}
            if(current==null||!readable())clearEstimate()else analyzed=current}
    }
    fun run(action:suspend()->Unit){
        if(busy||!owner())return
        busy=true;notice=""
        focus.clearFocus();keyboard?.hide()
        scope.launch{
            try{action()}
            catch(e:CancellationException){throw e}
            catch(_:Exception){notice="사진 또는 계정 상태를 확인하지 못했습니다. 목록과 서버 상태를 다시 확인해 주세요."}
            finally{busy=false}
        }
    }
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()){uri->
        if(uri!=null&&readable()&&!busy)run{
            val clean=withContext(Dispatchers.IO){
                requireNotNull(ctx.contentResolver.openInputStream(uri)).use{PhotoSanitizer.sanitize(it)}
            }
            try{
                check(readable())
                val preview=withContext(Dispatchers.IO){requireNotNull(android.graphics.BitmapFactory.decodeByteArray(clean.png,0,clean.png.size))}
                check(readable())
                pending?.clean?.png?.fill(0)
                pending=PendingPhoto(UUID.randomUUID().toString(),clean,preview)
                confirmedUpload=false
            }catch(e:Throwable){clean.png.fill(0);throw e}
        }
    }
    BackHandler{if(!locked)onClose()}
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding()
        .verticalScroll(rememberScrollState()).padding(20.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
        Text("비공개 사진 기록",style=MaterialTheme.typography.headlineMedium)
        Text("원본은 수정하지 않습니다. 선택한 JPEG/PNG 사본의 위치 등 메타데이터를 제거한 뒤 서버에 비공개로 저장합니다. 커뮤니티에는 공개되지 않습니다.")
        Text("사진 저장 동의: "+if(account.photoConsent)"동의" else "미동의")
        if(consentChange!=null){
            Text("변경된 동의 상태를 서버에서 확인해 주세요.")
            PhotoButton("서버 동의 상태 새로고침","runtime_photo_refresh_consent",!locked,onRefresh)
        }else PhotoButton(if(account.photoConsent)"사진 저장 동의 철회" else "사진 저장 동의","runtime_photo_consent",
            !locked&&owner()&&(account.photoConsent||access.healthAllowed())){consentDialog=!account.photoConsent}
        PhotoButton("사진 목록 확인","runtime_photo_list",!locked&&owner()){run{load();notice="사진 목록을 확인했습니다."}}
        if(locked)LinearProgressIndicator(Modifier.fillMaxWidth())
        if(notice.isNotBlank())Text(notice,modifier=Modifier.testTag("runtime_photo_notice"))
        if(readable()){
            HorizontalDivider()
            Text("새 사진",style=MaterialTheme.typography.titleLarge)
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                FilterChip(purpose==PhotoPurpose.PROGRESS,{if(pending==null)purpose=PhotoPurpose.PROGRESS},
                    enabled=!locked&&pending==null,label={Text("변화 기록")})
                FilterChip(purpose==PhotoPurpose.MEAL,{if(pending==null)purpose=PhotoPurpose.MEAL},
                    enabled=!locked&&pending==null,label={Text("식단")})
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                TextButton(onClick={date=date.minusDays(1)},enabled=!locked&&pending==null){Text("이전 날짜")}
                Text(date.toString(),modifier=Modifier.testTag("runtime_photo_date"))
                TextButton(onClick={date=date.plusDays(1)},enabled=!locked&&pending==null&&date<today){Text("다음 날짜")}
            }
            OutlinedTextField(memo,{memo=it.take(200);confirmedUpload=false},enabled=!locked&&pending==null,singleLine=true,
                label={Text("메모 (선택)")},modifier=Modifier.fillMaxWidth().testTag("runtime_photo_memo"))
            PhotoButton("기기에서 사진 선택","runtime_photo_picker",!locked&&pending==null){
                if(readable())picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            }
            pending?.let{copy->
                Image(copy.bitmap.asImageBitmap(),contentDescription="전송 전 선택 사진",modifier=Modifier.fillMaxWidth().heightIn(max=280.dp),contentScale=ContentScale.Fit)
                Text("선택한 사본 "+copy.clean.width+" × "+copy.clean.height)
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    Checkbox(confirmedUpload,{confirmedUpload=it},enabled=!locked,modifier=Modifier.testTag("runtime_photo_upload_confirm"))
                    Text("이 사본을 비공개 서버에 저장하는 데 동의합니다.")
                }
                PhotoButton("비공개 저장","runtime_photo_upload",!locked&&confirmedUpload){
                    if(!readable()||!confirmedUpload)return@PhotoButton
                    run{
                        val result=client.upload(access.uid,copy.key,date,purpose,memo.trim(),copy.clean)
                        check(owner())
                        copy.clean.png.fill(0);pending=null;confirmedUpload=false
                        load()
                        notice=if(result.requiresCleanup)"저장 상태 확인이 필요합니다. 목록에서 처리 상태를 확인하세요."
                            else "비공개 사진 저장을 확인했습니다."
                    }
                }
                PhotoButton("선택 취소","runtime_photo_cancel_selection",!locked){copy.clean.png.fill(0);pending=null;confirmedUpload=false}
            }
        }else Text("저장 동의가 없으면 새 사진·사진 내용 조회·AI 분석은 사용할 수 없습니다. 기존 사진의 삭제 요청은 가능합니다.")
        HorizontalDivider()
        Text("저장된 사진 "+rows.size+"장",style=MaterialTheme.typography.titleLarge,modifier=Modifier.testTag("runtime_photo_count"))
        rows.forEach{photo->key(photo.id){
            Text(photo.date.toString()+" · "+purposeLabel(photo.purpose),style=MaterialTheme.typography.titleMedium)
            if(readable()&&photo.memo.isNotBlank())Text(photo.memo)
            Text(when(photo.state){"ready"->"비공개 저장";"staging"->"저장 처리 확인 필요";else->"삭제 처리 확인 필요"})
            if(readable()&&photo.state=="ready"){
                PhotoButton("메모 수정","runtime_photo_edit_memo_"+photo.id,!locked){editMemo=photo;memoDraft=photo.memo}
                PhotoButton("기기에 다운로드","runtime_photo_download_"+photo.id,!locked){download=photo}
                PhotoButton("사진 보기","runtime_photo_view_"+photo.id,!locked){run{
                    check(readable());val b=client.read(access.uid,photo);check(readable())
                    clearEstimate();viewed=listOf(ViewedPhoto(photo,b))
                }}
                if(photo.purpose==PhotoPurpose.PROGRESS)PhotoButton("비교에 추가","runtime_photo_compare_"+photo.id,
                    !locked&&viewed.none{it.photo.id==photo.id}&&viewed.size<2&&viewed.all{it.photo.purpose==PhotoPurpose.PROGRESS}){run{
                    check(readable());val b=client.read(access.uid,photo);check(readable())
                    clearEstimate();viewed=viewed+ViewedPhoto(photo,b)
                }}
            }
            PhotoButton(if(photo.state=="deleting")"삭제 다시 확인" else "이 사진 삭제","runtime_photo_delete_"+photo.id,
                !locked&&owner()&&photo.state!="staging"){delete=photo}
            HorizontalDivider()
        }}
        if(readable()&&viewed.isNotEmpty()){
            Text(if(viewed.size==2)"변화 사진 비교" else "선택 사진",style=MaterialTheme.typography.titleLarge)
            viewed.forEach{v->key(v.photo.id,v.photo.revision){
                Text(v.photo.date.toString()+" · "+purposeLabel(v.photo.purpose))
                Image(v.bitmap.asImageBitmap(),contentDescription="비공개 사진 "+v.photo.date,
                    modifier=Modifier.fillMaxWidth().heightIn(max=320.dp),contentScale=ContentScale.Fit)
            }}
            PhotoButton("보기 닫기","runtime_photo_close_view",!locked){viewed=emptyList();clearEstimate()}
            val selected=viewed.singleOrNull()?.photo?.takeIf{it.purpose==PhotoPurpose.MEAL}
            if(selected!=null){
                Text("AI 식단 사진 추정",style=MaterialTheme.typography.titleLarge)
                Text("사진 속 음식의 보이는 분량을 추정합니다. 실제 무게나 영양값을 측정하지 않으며, 음식이 아닌 사진은 분석하지 마세요.")
                if(aiAllowed()){
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        Checkbox(confirmedFood,{confirmedFood=it},enabled=!locked,modifier=Modifier.testTag("runtime_photo_food_consent"))
                        Text("음식만 찍힌 사진이며 외부 AI에 이 사진을 전달하는 데 동의합니다.")
                    }
                    PhotoButton("사진 영양값 추정","runtime_photo_analyze",!locked&&confirmedFood){
                        if(!aiAllowed()||!confirmedFood)return@PhotoButton
                        run{
                            val api=requireNotNull(nutrition)
                            val key=aiIntentKey("meal-photo-v1",selected.id,selected.revision,currentAccount.accountRevision)
                            estimate=null;analyzed=null;confirmedEstimate=false
                            val r=api.mealPhoto(access.uid,selected.id,selected.revision,key)
                            check(aiAllowed())
                            if(r.range!=null){estimate=r.range;analyzed=selected;notice="추정 범위를 확인해 주세요."}
                            else notice=if(r.insufficient)"정보가 부족합니다. 수동 식단 기록을 이용하세요." else "분석 결과를 확인하지 못했습니다. 새 사진 요청 대신 기존 요청을 확인하세요."
                        }
                    }
                }else Text("사진 AI 분석은 유료 구독 및 사진·AI 동의와 서버 활성화가 필요합니다. 수동 식단 기록은 유지됩니다.")
                val r=estimate
                if(r!=null&&analyzed==selected&&readable()){
                    Text("열량 "+r.lower.energyKcal+"~"+r.upper.energyKcal+" kcal",style=MaterialTheme.typography.titleMedium,modifier=Modifier.testTag("runtime_photo_estimate"))
                    Text("단백질 "+requireNotNull(r.lower.proteinDeciGrams)/10+"~"+requireNotNull(r.upper.proteinDeciGrams)/10+" g")
                    Text("탄수화물 "+requireNotNull(r.lower.carbsDeciGrams)/10+"~"+requireNotNull(r.upper.carbsDeciGrams)/10+" g")
                    Text("지방 "+requireNotNull(r.lower.fatDeciGrams)/10+"~"+requireNotNull(r.upper.fatDeciGrams)/10+" g")
                    OutlinedTextField(food,{food=it.take(80);confirmedEstimate=false},label={Text("음식명")},singleLine=true,enabled=!locked,modifier=Modifier.fillMaxWidth().testTag("runtime_photo_food"))
                    OutlinedTextField(grams,{grams=it.take(4);confirmedEstimate=false},label={Text("실제 먹은 양 (g, 아는 경우만)")},singleLine=true,enabled=!locked,
                        keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number),modifier=Modifier.fillMaxWidth().testTag("runtime_photo_grams"))
                    Text("알고 있는 섭취량은 기록용입니다. 사진 추정 범위를 실제 무게로 자동 보정하지 않습니다.")
                    MealType.entries.chunked(2).forEach{types->Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){types.forEach{t->
                        FilterChip(mealType==t,{mealType=t;confirmedEstimate=false},enabled=!locked,label={Text(when(t){
                            MealType.BREAKFAST->"아침";MealType.LUNCH->"점심";MealType.DINNER->"저녁";MealType.SNACK->"간식"
                        })})
                    }}}
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        Checkbox(confirmedEstimate,{confirmedEstimate=it},enabled=!locked,modifier=Modifier.testTag("runtime_photo_estimate_confirm"))
                        Text("사진에 보이는 분량 기준 추정치이며, 중간값과 원래 범위를 기록하는 데 동의합니다.")
                    }
                    val name=normalizedFood(food)
                    val amount=grams.toIntOrNull()?.takeIf{it in 1..2000}
                    PhotoButton("식단 기록에 저장","runtime_photo_estimate_save",!locked&&confirmedEstimate&&name!=null&&(grams.isBlank()||amount!=null)&&selected.date<=today){
                        if(!readable()||!confirmedEstimate||name==null)return@PhotoButton
                        run{
                            val id=UUID.nameUUIDFromBytes(("fp-photo-meal-v1:"+selected.id+":"+selected.revision).toByteArray(Charsets.UTF_8)).toString()
                            repo.saveConfirmedPhotoEstimate(MealRecord(id,selected.date,zone,mealType,name,amount,
                                NutritionEntry(r.midpoint(),NutritionSource.AI_ESTIMATE,estimateRange=r)))
                            clearEstimate();notice="확인한 추정 범위를 식단 기록에 저장했습니다."
                        }
                    }
                }
            }
        }
        PhotoButton("닫기","runtime_photo_close",!locked,onClose)
    }
    consentDialog?.let{accepted->AlertDialog(onDismissRequest={consentDialog=null},
        title={Text(if(accepted)"비공개 사진 저장 동의" else "사진 저장 동의 철회")},
        text={Text(if(accepted)"선택한 사본은 소유자 전용 서버 저장소에 보관됩니다. 사진을 공개하거나 AI에 전송하려면 별도 동의가 필요합니다."
            else "새 사진 저장과 내용 조회·AI 분석을 중단합니다. 기존 서버 사본은 자동 삭제되지 않으며 목록에서 삭제할 수 있습니다.")},
        confirmButton={TextButton(onClick={
            consentDialog=null;clearImages()
            run{
                val result=client.consent(access.uid,currentAccount.accountRevision,accepted)
                consentChange=ConfirmedConsent(result.revision,result.accepted)
                notice="동의 상태 변경을 확인했습니다. 서버 정보를 새로고침합니다."
                onRefresh()
            }
        },enabled=!locked){Text(if(accepted)"동의" else "철회")}},dismissButton={TextButton(onClick={consentDialog=null}){Text("취소")}})}
    editMemo?.takeIf{readable()}?.let{photo->AlertDialog(onDismissRequest={editMemo=null;memoDraft=""},
        title={Text("비공개 사진 메모 수정")},text={
            Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
                Text("메모는 소유자에게만 표시되며 이미지와 공개 게시물은 변경하지 않습니다.")
                OutlinedTextField(memoDraft,{memoDraft=it.take(200)},singleLine=true,enabled=!locked,
                    label={Text("메모 (비우면 삭제)")},keyboardOptions=KeyboardOptions(imeAction=ImeAction.Done),
                    keyboardActions=KeyboardActions(onDone={focus.clearFocus();keyboard?.hide()}),
                    modifier=Modifier.fillMaxWidth().testTag("runtime_photo_memo_edit_input"))
                Text(memoDraft.length.toString()+"/200")
            }
        },
        confirmButton={TextButton(onClick={
            val value=memoDraft.trim();if(!readable()||!validPhotoMemo(value))return@TextButton
            editMemo=null;memoDraft=""
            run{
                val updated=client.editMemo(access.uid,photo,value);check(readable())
                rows=rows.map{if(it.id==updated.id)updated else it}
                viewed=viewed.map{if(samePhotoImage(it.photo,updated))ViewedPhoto(updated,it.bitmap)else it}
                if(analyzed?.let{samePhotoImage(it,updated)}==true)analyzed=updated
                notice="비공개 사진 메모를 저장했습니다."
            }
        },enabled=!locked&&validPhotoMemo(memoDraft.trim()),modifier=Modifier.testTag("runtime_photo_confirm_memo")){Text("저장")}},
        dismissButton={TextButton(onClick={editMemo=null;memoDraft=""}){Text("취소")}})}
    download?.takeIf{readable()}?.let{photo->AlertDialog(onDismissRequest={download=null},
        title={Text("기기에 사진 다운로드")},text={Text("메타데이터가 제거된 서버 사본(PNG)을 갤러리의 FitPartner 폴더에 저장합니다. 다른 앱에서도 볼 수 있는 별도 사본이며, 서버에서 사진을 삭제하거나 동의를 철회해도 기기에 저장된 사본은 남습니다. 메모는 파일에 포함되지 않습니다.")},
        confirmButton={TextButton(onClick={
            download=null
            if(!readable())return@TextButton
            run{
                check(readable())
                val png=client.readPng(access.uid,photo)
                try{
                    check(readable())
                    PrivatePhotoDownload(ctx).save(photo,png){readable()}
                    notice="갤러리의 FitPartner 폴더에 사진을 저장했습니다."
                }finally{png.fill(0)}
            }
        },enabled=!locked,modifier=Modifier.testTag("runtime_photo_confirm_download")){Text("다운로드")}},
        dismissButton={TextButton(onClick={download=null}){Text("취소")}})}
    delete?.let{photo->AlertDialog(onDismissRequest={delete=null},title={Text("비공개 사진 삭제")},
        text={Text("선택한 서버 사본의 삭제를 요청합니다. 기기의 원본, 다운로드한 사본 및 이미 저장한 식단 기록은 삭제하지 않습니다.")},
        confirmButton={TextButton(onClick={delete=null;viewed=viewed.filterNot{it.photo.id==photo.id};clearEstimate();run{
            val result=client.remove(access.uid,photo);load()
            notice=if(result.deleted)"서버 사진 삭제를 확인했습니다." else "삭제 처리 중입니다. 목록에서 다시 확인하세요."
        }},enabled=!locked){Text("삭제")}},dismissButton={TextButton(onClick={delete=null}){Text("취소")}})}
}
