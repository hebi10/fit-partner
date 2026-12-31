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
import com.haebi.fitpartner.records.*
import android.os.SystemClock
import java.util.UUID
import com.haebi.fitpartner.session.*
import com.haebi.fitpartner.community.canTrackChallenge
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
    home:RuntimeHome,access:RuntimeRecordAccess,client:RuntimePlanClient?,outerBusy:Boolean,onRefresh:()->Unit,
    catalogOverride:ExerciseCatalog?=null,enableTts:Boolean=true
){
    val context=LocalContext.current.applicationContext
    val scope=rememberCoroutineScope()
    val repo=remember(access.uid){RuntimeRecordRepository(context,access.uid,access.currentUid,access.healthAllowed)}
    val latestHome by rememberUpdatedState(home)
    val latestAccess by rememberUpdatedState(access)
    val latestBusy by rememberUpdatedState(outerBusy)
    val latestClient by rememberUpdatedState(client)
    val account=home.account
    val zone=home.profile.timezone
    val today=LocalDate.now(ZoneId.of(zone))
    val requiredDays=home.profile.training.weeklyDays?:0
    val feature="planGeneration" in account.features&&client!=null&&!home.offline
    val health=home.profile.consent.healthDataAccepted&&account.registered
    val trial=account.serviceState=="trial_not_started"
    val canGenerate=feature&&account.aiConsent&&home.profile.consent.accessMode()==AccessMode.AI_ELIGIBLE&&
        account.serviceState in setOf("trial_not_started","trial_active","paid_active","paid_grace","paid_canceled")
    var catalog by remember{mutableStateOf<ExerciseCatalog?>(null)}
    var catalogFailed by remember{mutableStateOf(false)}
    var loadingCatalog by remember{mutableStateOf(true)}
    var plan by remember{mutableStateOf<RuntimeWorkoutPlan?>(null)}
    var loaded by remember(account.profileRevision,home.offline,feature){mutableStateOf(false)}
    var fromCache by remember{mutableStateOf(false)}
    var working by remember{mutableStateOf(false)}
    var localLoading by remember{mutableStateOf(true)}
    var localFailed by remember{mutableStateOf(false)}
    var reloadToken by remember{mutableIntStateOf(0)}
    var unfinished by remember{mutableStateOf<List<RecordValue<GuidedSessionRecord>>>(emptyList())}
    var endTarget by remember{mutableStateOf<RecordValue<GuidedSessionRecord>?>(null)}
    var notice by remember{mutableStateOf("")}
    var safe by remember{mutableStateOf(false)}
    var trialConfirmed by remember{mutableStateOf(false)}
    var visit by remember(requiredDays,today){mutableStateOf(if(requiredDays==4)setOf(0,1,3,5)else setOf(0,2,4))}
    var sessionDay by remember{mutableStateOf<VerifiedWorkoutDay?>(null)}
    fun authorized()=latestAccess.uid==access.uid&&latestAccess.currentUid()==access.uid&&latestAccess.healthAllowed()
    fun currentProfile()=latestHome.account.profileRevision==account.profileRevision&&latestHome.profile.timezone==zone&&authorized()
    fun online()=currentProfile()&&!latestBusy&&!latestHome.offline&&"planGeneration" in latestHome.account.features&&latestClient!=null
    val currentCatalog=catalog
    val available=currentCatalog?.releaseReady==true&&health
    val locked=working||outerBusy||localLoading
    LaunchedEffect(catalogOverride){
        loadingCatalog=true;catalogFailed=false
        try{catalog=catalogOverride?:withContext(Dispatchers.IO){AndroidExerciseCatalogRepository(context).load()}}
        catch(e:CancellationException){throw e}
        catch(_:Exception){catalog=null;catalogFailed=true}
        finally{loadingCatalog=false}
    }
    suspend fun readLocal(c:ExerciseCatalog?){
        check(authorized())
        val sessions=repo.unfinishedSessions()
        check(authorized())
        if(c?.releaseReady!=true){unfinished=sessions;plan=null;return}
        val cached=repo.cachedPlan()
        check(currentProfile())
        val validated=if(cached?.matches(account.profileRevision,zone)==true)
            runCatching{eligiblePlan(cached.plan,latestHome,c)}.getOrNull()else null
        if(cached!=null&&validated==null)repo.clearCachedPlan()
        check(currentProfile())
        // Publish the plan and the resume action together after the last suspend point.
        plan=validated
        if(!loaded)fromCache=validated!=null
        unfinished=sessions
    }
    LaunchedEffect(currentCatalog,loadingCatalog,account.profileRevision,zone,health,home.offline,outerBusy,reloadToken){
        if(loadingCatalog||outerBusy||working)return@LaunchedEffect
        if(!health||!authorized()){
            plan=null;unfinished=emptyList();sessionDay=null;localLoading=false;loaded=false
            return@LaunchedEffect
        }
        localLoading=true;localFailed=false
        try{readLocal(currentCatalog)}
        catch(e:CancellationException){throw e}
        catch(_:Exception){plan=null;unfinished=emptyList();loaded=false;localFailed=true;notice="저장된 계획 또는 운동 기록을 확인하지 못했습니다."}
        finally{localLoading=false}
    }
    suspend fun install(result:CurrentRuntimePlan,c:ExerciseCatalog){
        check(currentProfile()&&online())
        when(result){
            is CurrentRuntimePlan.Ready->{
                val valid=try{eligiblePlan(result.plan,latestHome,c)}catch(e:Exception){
                    repo.clearCachedPlan();plan=null;loaded=false;throw e
                }
                repo.cachePlan(CachedWorkoutPlan(account.profileRevision,zone,valid))
                check(currentProfile()&&online())
                plan=valid;fromCache=false;loaded=true
                notice="저장된 최신 운동 계획을 확인했습니다."
            }
            CurrentRuntimePlan.None->{
                repo.clearCachedPlan();plan=null;fromCache=false;loaded=true
                notice="저장된 운동 계획이 없습니다."
            }
            CurrentRuntimePlan.ReviewRequired->{
                repo.clearCachedPlan();plan=null;fromCache=false;loaded=true
                notice="프로필 또는 운동 검수 기준이 바뀌었습니다. 새 계획을 확인하세요."
            }
        }
    }
    fun load(){
        val c=catalog?:return
        if(locked||!available||!online())return
        working=true;notice="";loaded=false
        scope.launch{
            try{install(requireNotNull(latestClient).current(access.uid),c)}
            catch(e:CancellationException){throw e}
            catch(e:RuntimeNetworkUnavailable){
                // Never turn an auth/consent rejection into local authorization.
                try{readLocal(c);fromCache=plan!=null;notice=if(plan!=null)"인터넷 연결이 끊겼습니다. 저장된 계획만 이용할 수 있습니다." else "인터넷 연결 및 저장된 계획이 없습니다."}
                catch(canceled:CancellationException){throw canceled}
                catch(_:Exception){plan=null;notice="저장된 계획을 확인하지 못했습니다."}
            }
            catch(_:Exception){
                // An explicit server rejection or malformed result must not reuse an older plan.
                try{repo.clearCachedPlan()}catch(e:CancellationException){throw e}catch(_:Exception){}
                plan=null;fromCache=false;notice="운동 계획을 확인하지 못했습니다. 서버 정보를 다시 확인해 주세요."
            }
            finally{working=false}
        }
    }
    fun generate(){
        val c=catalog?:return
        if(locked||!available||!canGenerate||!loaded||!safe||unfinished.isNotEmpty()||localFailed||
            (trial&&!trialConfirmed)||visit.size!=requiredDays||!online())return
        val date=LocalDate.now(ZoneId.of(zone))
        if(date!=today){notice="날짜가 바뀌었습니다. 서비스 정보를 새로고침해 주세요.";safe=false;return}
        val offsets=visit.sorted()
        val request=RuntimePlanRequest(planIntentKey(account.profileRevision,date,offsets,trial),account.profileRevision,date,offsets,false,trial)
        working=true;notice="";safe=false
        scope.launch{
            try{
                check(repo.unfinishedSessions().isEmpty())
                check(online())
                // Invalidate the old current pointer before a possibly ambiguous new request.
                // Existing sessions remain separately recoverable; no blind retry or stale new start.
                repo.clearCachedPlan();plan=null;fromCache=false;loaded=false
                val api=requireNotNull(latestClient)
                val result=api.generate(access.uid,request)
                check(currentProfile()&&online())
                if(result.plan!=null){
                    install(api.current(access.uid),c)
                    if(result.trialActivated&&plan!=null){
                        trialConfirmed=false;notice="첫 계획을 저장했습니다. 무료 체험은 서버 기준 7일입니다.";onRefresh()
                    }
                }else notice=when(result.status){
                    "unknown","reserved"->"요청 결과가 확정되지 않았습니다. 새 요청 대신 기존 계획을 확인하세요."
                    "released"->"요청이 전송되기 전에 취소되었습니다. 저장된 계획을 다시 조회하세요."
                    else->"계획이 생성되지 않았습니다. 저장된 계획을 다시 조회하세요."
                }
            }catch(e:CancellationException){throw e}
            catch(_:Exception){plan=null;loaded=false;notice="요청 결과를 확인하지 못했습니다. 기존 계획을 다시 조회해 주세요."}
            finally{working=false}
        }
    }
    fun resume(record:RecordValue<GuidedSessionRecord>){
        if(locked||!currentProfile())return
        val c=catalog?:return
        val current=LocalDate.now(ZoneId.of(zone))
        val value=record.value
        if(value.zone!=zone||value.date !in current.minusDays(1)..current){
            notice="이전 날짜의 운동은 완료한 기록을 유지한 채 종료할 수 있습니다.";return
        }
        val verified=runCatching{VerifiedWorkoutDay.recover(value.date,value.state.plan,c,exerciseContext(latestHome))}.getOrNull()
        if(verified==null){notice="현재 운동 검수 기준 또는 프로필에 맞지 않아 이어서 진행할 수 없습니다.";return}
        sessionDay=verified
    }
    Text("맞춤 운동 계획",style=MaterialTheme.typography.titleLarge)
    if(health&&!loadingCatalog){
        OutlinedButton(onClick={reloadToken++},enabled=!locked,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("runtime_plan_local_load")){
            Text("기기에 저장된 계획·미완료 운동 확인")
        }
    }
    if(working||localLoading)LinearProgressIndicator(Modifier.fillMaxWidth())
    if(notice.isNotBlank())Text(notice,modifier=Modifier.testTag("runtime_plan_notice"))
    if(health&&unfinished.isNotEmpty()){
        HorizontalDivider()
        Text("미완료 운동",style=MaterialTheme.typography.titleLarge)
        Text("완료한 세트는 이미 저장되어 있습니다. 이어서 진행하거나 저장된 세트를 유지하고 운동을 종료하세요.")
        unfinished.forEach{row->key(row.value.state.sessionId){
            val value=row.value
            Text(value.date.toString()+" · 완료 "+value.state.completed.size+" / "+value.state.plan.exercises.sumOf{it.sets}+"세트")
            val resumable=available&&value.zone==zone&&value.date in today.minusDays(1)..today&&
                runCatching{VerifiedWorkoutDay.recover(value.date,value.state.plan,requireNotNull(currentCatalog),exerciseContext(home))}.isSuccess
            if(resumable){
                OutlinedButton(onClick={resume(row)},enabled=!locked,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)
                    .testTag("runtime_plan_resume_"+value.state.sessionId)){Text("기록 이어서 진행")}
                if(value.date!=today)Text("이어서 완료하는 세트도 원래 날짜에 기록됩니다.",style=MaterialTheme.typography.bodySmall)
            }else Text("검수·프로필·날짜를 다시 확인해야 합니다. 기존 기록은 유지되며 종료할 수 있습니다.")
            OutlinedButton(onClick={endTarget=row},enabled=!locked,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)
                .testTag("runtime_plan_end_"+value.state.sessionId)){Text("기록 유지하고 종료")}
        }}
    }
    when{
        !health->Text("건강정보 처리 동의 후 운동 계획을 확인할 수 있습니다.")
        loadingCatalog->LinearProgressIndicator(Modifier.fillMaxWidth())
        catalogFailed->Text("운동 종목 정보를 불러오지 못했습니다.",color=MaterialTheme.colorScheme.error)
        currentCatalog?.releaseReady!=true->Text("운동 종목 전문 검수가 완료되면 맞춤 운동 계획과 음성 안내를 이용할 수 있습니다.",modifier=Modifier.testTag("runtime_plan_review_blocked"))
        else->{
            if(!feature)Text(if(home.offline)"오프라인: 저장된 계획·세션만 이용할 수 있습니다. 새 AI 요청은 불가능합니다."
                else "운동 계획 서버가 아직 활성화되지 않았습니다. 기존 저장 계획만 이용할 수 있습니다.",modifier=Modifier.testTag("runtime_plan_server_disabled"))
            Text("7일 계획 · 주 $requiredDays 회 운동")
            if(feature)OutlinedButton(onClick={load()},enabled=!locked,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("runtime_plan_load")){
                Text("저장된 운동 계획 확인")
            }
            plan?.takeIf{p->currentCatalog!=null&&runCatching{eligiblePlan(p,home,currentCatalog)}.isSuccess}?.let{p->
                if(fromCache||home.offline)Text("이 기기에 저장된 계획 · 새 AI 요청 없이 이용",modifier=Modifier.testTag("runtime_plan_cached"))
                p.days.forEach{d->key(d.date){
                    HorizontalDivider()
                    Text(d.date.toString()+" · "+if(d.workout)"운동일" else "휴식일",style=MaterialTheme.typography.titleMedium)
                    if(d.workout&&currentCatalog!=null){
                        val verified=VerifiedWorkoutDay.prepare(p,d.date,currentCatalog,exerciseContext(home))
                        d.exercises.forEachIndexed{i,e->
                            Text(requireNotNull(verified.exerciseAt(i)).name+" · "+e.sets+"세트 · "+e.minReps+"~"+e.maxReps+"회 · 휴식 "+e.restSeconds+"초")
                        }
                        if(d.date==today)Button(onClick={
                            if(currentProfile()&&LocalDate.now(ZoneId.of(zone))==d.date&&
                                unfinished.none{it.value.state.plan.id!=verified.sessionPlan.id})sessionDay=verified
                            else notice="계정·날짜 및 미완료 운동을 다시 확인해 주세요."
                        },enabled=!locked&&!localFailed&&unfinished.none{it.value.state.plan.id!=verified.sessionPlan.id},
                            modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("runtime_plan_session")){
                            Text("오늘 운동 시작·이어서 진행")
                        }
                    }
                }}
            }
            if(loaded&&canGenerate){
                HorizontalDivider()
                Text(if(trial)"무료 체험용 첫 계획" else "새 운동 계획",style=MaterialTheme.typography.titleMedium)
                if(unfinished.isNotEmpty())Text("미완료 운동을 먼저 종료하거나 완료해야 새 계획을 생성할 수 있습니다.")
                Text("오늘부터 7일 중 운동할 날짜 $requiredDays 일을 선택하세요. 같은 일정의 동일 요청은 중복 호출하지 않습니다.")
                for(i in 0..6){
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        Checkbox(i in visit,{checked->visit=if(checked)visit+i else visit-i;safe=false},
                            enabled=!locked,modifier=Modifier.testTag("runtime_plan_visit_$i"))
                        Text(today.plusDays(i.toLong()).toString()+" "+if(i in visit)"운동" else "휴식")
                    }
                }
                Text("선택 "+visit.size+"/"+requiredDays+"일")
                if(trial){
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        Checkbox(trialConfirmed,{trialConfirmed=it},enabled=!locked,modifier=Modifier.testTag("runtime_plan_trial_consent"))
                        Text("첫 계획 저장 성공 시 7일 무료 체험을 시작하는 데 동의합니다. 자동 결제되지 않습니다.")
                    }
                }
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    Checkbox(safe,{safe=it},enabled=!locked,modifier=Modifier.testTag("runtime_plan_safe"))
                    Text("현재 통증 또는 이상 증상이 없음을 확인했습니다.")
                }
                Button(onClick={generate()},enabled=!locked&&!localFailed&&unfinished.isEmpty()&&safe&&visit.size==requiredDays&&(!trial||trialConfirmed),
                    modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("runtime_plan_generate")){Text(if(trial)"계획 생성 및 무료 체험 시작" else "새 운동 계획 생성")}
            }else if(loaded&&!canGenerate)Text("새 AI 계획을 생성하려면 AI 동의 및 이용 권한이 필요합니다. 기존 기록 열람은 유지됩니다.")
        }
    }
    endTarget?.let{row->
        AlertDialog(onDismissRequest={endTarget=null},title={Text("미완료 운동 종료")},
            text={Text("완료한 세트를 유지하고 운동을 종료합니다. 완료하지 않은 세트는 운동 기록으로 추가하지 않습니다.")},
            confirmButton={TextButton(onClick={
                endTarget=null
                if(locked||!authorized())return@TextButton
                working=true
                scope.launch{
                    try{
                        repo.finishInterrupted(row,ClockReading(SystemClock.elapsedRealtime(),UUID.randomUUID().toString()))
                        unfinished=repo.unfinishedSessions();notice="완료한 세트를 유지하고 운동을 종료했습니다."
                    }catch(e:CancellationException){throw e}
                    catch(_:Exception){notice="종료 상태를 확인하지 못했습니다. 저장된 운동을 다시 조회하세요."}
                    finally{working=false}
                }
            },enabled=!locked,modifier=Modifier.testTag("runtime_plan_confirm_end")){Text("종료")}},
            dismissButton={TextButton(onClick={endTarget=null}){Text("취소")}})
    }
    sessionDay?.takeIf{available&&authorized()}?.let{day->
        key(day.sessionPlan.id){RuntimeGuidedSessionDialog(day,access,zone,onClose={sessionDay=null;reloadToken++},enableTts=enableTts,
            attendance=home.community?.challenges?.takeIf{!home.offline&&canTrackChallenge(account)})}
    }
}
