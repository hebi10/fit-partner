package com.haebi.fitpartner.runtime

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.haebi.fitpartner.catalog.*
import com.haebi.fitpartner.onboarding.AccessMode
import com.haebi.fitpartner.records.RuntimeRecordAccess
import com.haebi.fitpartner.session.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.time.LocalDate
import java.time.ZoneId

/** Stable same-intent key, including after a screen/process restart. No automatic paid retries. */
internal fun planIntentKey(revision:Long,date:LocalDate,offsets:List<Int>,trial:Boolean):String =
    MessageDigest.getInstance("SHA-256").digest(
        ("fp-plan-v1|"+revision+"|"+date+"|"+offsets.sorted().joinToString(",")+"|"+trial).toByteArray(Charsets.UTF_8)
    ).joinToString(""){"%02x".format(it.toInt() and 255)}

internal fun exerciseContext(home:RuntimeHome):ExerciseContext = ExerciseContext(
    home.profile.training.equipmentIds,
    Difficulty.parse(requireNotNull(home.profile.training.experience).wire),
    home.profile.training.restrictions.map{it.wire}.toSet(),false
)
private fun eligiblePlan(plan:RuntimeWorkoutPlan,home:RuntimeHome,catalog:ExerciseCatalog):RuntimeWorkoutPlan{
    require(plan.days.count{it.workout}==home.profile.training.weeklyDays)
    val context=exerciseContext(home)
    plan.days.filter{it.workout}.forEach{VerifiedWorkoutDay.prepare(plan,it.date,catalog,context)}
    return plan
}

@Composable internal fun RuntimePlanControls(
    home:RuntimeHome,access:RuntimeRecordAccess,client:RuntimePlanClient,outerBusy:Boolean,onRefresh:()->Unit,
    catalogOverride:ExerciseCatalog?=null,enableTts:Boolean=true
){
    val context=LocalContext.current.applicationContext
    val scope=rememberCoroutineScope()
    val account=home.account
    val zone=home.profile.timezone
    val today=LocalDate.now(ZoneId.of(zone))
    val requiredDays=home.profile.training.weeklyDays?:0
    val feature="planGeneration" in account.features
    val health=home.profile.consent.healthDataAccepted&&account.registered
    val trial=account.serviceState=="trial_not_started"
    val canGenerate=account.aiConsent&&home.profile.consent.accessMode()==AccessMode.AI_ELIGIBLE&&
        account.serviceState in setOf("trial_not_started","trial_active","paid_active","paid_grace","paid_canceled")
    var catalog by remember{mutableStateOf<ExerciseCatalog?>(null)}
    var catalogFailed by remember{mutableStateOf(false)}
    var loadingCatalog by remember{mutableStateOf(true)}
    var plan by remember{mutableStateOf<RuntimeWorkoutPlan?>(null)}
    var loaded by remember{mutableStateOf(false)}
    var working by remember{mutableStateOf(false)}
    var notice by remember{mutableStateOf("")}
    var safe by remember{mutableStateOf(false)}
    var trialConfirmed by remember{mutableStateOf(false)}
    var visit by remember(requiredDays,today){mutableStateOf(if(requiredDays==4)setOf(0,1,3,5)else setOf(0,2,4))}
    var sessionDay by remember{mutableStateOf<VerifiedWorkoutDay?>(null)}
    fun authorized()=access.currentUid()==access.uid&&access.healthAllowed()
    LaunchedEffect(catalogOverride){
        try{catalog=catalogOverride?:withContext(Dispatchers.IO){AndroidExerciseCatalogRepository(context).load()}}
        catch(e:CancellationException){throw e}
        catch(_:Exception){catalogFailed=true}
        finally{loadingCatalog=false}
    }
    val currentCatalog=catalog
    val available=currentCatalog?.releaseReady==true&&feature&&health
    fun load(){
        val c=catalog?:return
        if(working||!available||outerBusy||!authorized())return
        working=true;notice="";plan=null;loaded=false
        scope.launch{
            try{
                val result=client.current(access.uid)
                check(authorized())
                when(result){
                    is CurrentRuntimePlan.Ready->{plan=eligiblePlan(result.plan,home,c);loaded=true}
                    CurrentRuntimePlan.None->{loaded=true;notice="저장된 운동 계획이 없습니다."}
                    CurrentRuntimePlan.ReviewRequired->{loaded=true;notice="프로필 또는 운동 검수 기준이 바뀌었습니다. 새 계획을 확인하세요."}
                }
            }catch(e:CancellationException){throw e}
            catch(_:Exception){plan=null;notice="운동 계획을 확인하지 못했습니다. 다시 조회해 주세요."}
            finally{working=false}
        }
    }
    LaunchedEffect(available,account.accountRevision){
        if(!available){plan=null;loaded=false;sessionDay=null}
    }
    fun generate(){
        val c=catalog?:return
        if(working||outerBusy||!available||!canGenerate||!loaded||!safe||
            (trial&&!trialConfirmed)||visit.size!=requiredDays||!authorized())return
        val date=LocalDate.now(ZoneId.of(zone))
        if(date!=today){notice="날짜가 바뀌었습니다. 서비스 정보를 새로고침해 주세요.";safe=false;return}
        val offsets=visit.sorted()
        val request=RuntimePlanRequest(planIntentKey(account.profileRevision,date,offsets,trial),account.profileRevision,date,offsets,false,trial)
        working=true;notice="";safe=false
        scope.launch{
            try{
                val result=client.generate(access.uid,request)
                check(authorized())
                if(result.plan!=null){
                    // Re-read the authoritative current pointer, not a historical replay.
                    val latest=client.current(access.uid)
                    check(authorized())
                    plan=(latest as? CurrentRuntimePlan.Ready)?.let{eligiblePlan(it.plan,home,c)}
                    loaded=plan!=null
                    notice=if(plan==null)"계획이 저장되었는지 다시 확인해 주세요."
                        else if(result.trialActivated)"첫 계획을 저장했습니다. 무료 체험은 서버 기준 7일입니다."
                        else "저장된 최신 운동 계획을 확인했습니다."
                    if(result.trialActivated){trialConfirmed=false;onRefresh()}
                }else{
                    if(result.status in setOf("unknown","reserved")){plan=null;loaded=false}
                    notice=when(result.status){
                        "unknown","reserved"->"요청 결과가 확정되지 않았습니다. 새 요청 대신 기존 계획을 확인하세요."
                        "released"->"요청이 전송되기 전에 취소되었습니다. 서비스 정보를 확인하세요."
                        else->"계획이 생성되지 않았습니다. 기존 계획은 유지됩니다."
                    }
                }
            }catch(e:CancellationException){throw e}
            catch(_:Exception){plan=null;loaded=false;notice="요청 결과를 확인하지 못했습니다. 기존 계획을 다시 조회해 주세요."}
            finally{working=false}
        }
    }
    Text("맞춤 운동 계획",style=MaterialTheme.typography.titleLarge)
    when{
        !health->Text("건강정보 처리 동의 후 운동 계획을 확인할 수 있습니다.")
        loadingCatalog->LinearProgressIndicator(Modifier.fillMaxWidth())
        catalogFailed->Text("운동 종목 정보를 불러오지 못했습니다.",color=MaterialTheme.colorScheme.error)
        currentCatalog?.releaseReady!=true->Text("운동 종목 전문 검수가 완료되면 맞춤 운동 계획과 음성 안내를 이용할 수 있습니다.",modifier=Modifier.testTag("runtime_plan_review_blocked"))
        !feature->Text("운동 계획 서버가 아직 활성화되지 않았습니다.",modifier=Modifier.testTag("runtime_plan_server_disabled"))
        else->{
            Text("7일 계획 · 주 $requiredDays 회 운동")
            OutlinedButton(onClick={load()},enabled=!working&&!outerBusy,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("runtime_plan_load")){Text("저장된 운동 계획 확인")}
            if(working)LinearProgressIndicator(Modifier.fillMaxWidth())
            if(notice.isNotBlank())Text(notice,modifier=Modifier.testTag("runtime_plan_notice"))
            plan?.let{p->
                p.days.forEach{d->key(d.date){
                    HorizontalDivider()
                    Text(d.date.toString()+" · "+if(d.workout)"운동일" else "휴식일",style=MaterialTheme.typography.titleMedium)
                    if(d.workout&&currentCatalog!=null){
                        val verified=VerifiedWorkoutDay.prepare(p,d.date,currentCatalog,exerciseContext(home))
                        d.exercises.forEachIndexed{i,e->
                            Text(requireNotNull(verified.exerciseAt(i)).name+" · "+e.sets+"세트 · "+e.minReps+"~"+e.maxReps+"회 · 휴식 "+e.restSeconds+"초")
                        }
                        if(d.date==today)Button(onClick={
                            if(authorized()&&LocalDate.now(ZoneId.of(zone))==d.date)sessionDay=verified
                            else notice="계정과 날짜를 다시 확인해 주세요."
                        },enabled=!working&&!outerBusy,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("runtime_plan_session")){
                            Text("오늘 운동 시작·이어서 진행")
                        }
                    }
                }}
            }
            if(loaded&&canGenerate){
                HorizontalDivider()
                Text(if(trial)"무료 체험용 첫 계획" else "새 운동 계획",style=MaterialTheme.typography.titleMedium)
                Text("오늘부터 7일 중 운동할 날짜 $requiredDays 일을 선택하세요. 같은 일정의 동일 요청은 중복 호출하지 않습니다.")
                for(i in 0..6){
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        Checkbox(i in visit,{checked->visit=if(checked)visit+i else visit-i;safe=false},
                            enabled=!working&&!outerBusy,modifier=Modifier.testTag("runtime_plan_visit_$i"))
                        Text(today.plusDays(i.toLong()).toString()+" "+if(i in visit)"운동" else "휴식")
                    }
                }
                Text("선택 "+visit.size+"/"+requiredDays+"일")
                if(trial){
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        Checkbox(trialConfirmed,{trialConfirmed=it},enabled=!working&&!outerBusy,modifier=Modifier.testTag("runtime_plan_trial_consent"))
                        Text("첫 계획 저장 성공 시 7일 무료 체험을 시작하는 데 동의합니다. 자동 결제되지 않습니다.")
                    }
                }
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    Checkbox(safe,{safe=it},enabled=!working&&!outerBusy,modifier=Modifier.testTag("runtime_plan_safe"))
                    Text("현재 통증 또는 이상 증상이 없음을 확인했습니다.")
                }
                Button(onClick={generate()},enabled=!working&&!outerBusy&&safe&&visit.size==requiredDays&&(!trial||trialConfirmed),
                    modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("runtime_plan_generate")){Text(if(trial)"계획 생성 및 무료 체험 시작" else "새 운동 계획 생성")}
            }else if(loaded&&!canGenerate)Text("새 AI 계획을 생성하려면 AI 동의 및 이용 권한이 필요합니다. 기존 기록 열람은 유지됩니다.")
        }
    }
    sessionDay?.takeIf{available&&authorized()}?.let{day->
        key(day.sessionPlan.id){RuntimeGuidedSessionDialog(day,access,zone,onClose={sessionDay=null},enableTts=enableTts)}
    }
}
