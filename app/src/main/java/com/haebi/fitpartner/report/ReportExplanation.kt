package com.haebi.fitpartner.report

import java.util.Locale

/** Code-computed facts only. No AI-generated numbers, prescriptions or arbitrary model text. */
object ReportExplanation {
    private fun decimal(value:Double)=String.format(Locale.KOREA,"%,.1f",value)
    fun facts(m:ReportMetrics):Map<String,String> = linkedMapOf<String,String>().apply {
        if(m.workoutSessions>0){
            put("workout","운동 기록 ${m.workoutSessions}건 중 완료 ${m.completeSessions}건, 부분 완료 ${m.partialSessions}건, 중단 ${m.stoppedSessions}건입니다.")
            put("sets","기록된 완료 세트는 ${m.completedSets}개입니다.")
        }
        m.planCoverage.percent?.let{put("coverage","기록된 계획 수행률은 ${decimal(it)}%입니다.")}
        m.weightAverage.value?.let{put("weight","평균 체중 ${decimal(it/1000)} kg, 측정 표본 ${m.weightAverage.samples}건입니다.")}
        m.weightChangeGrams?.let{put("weight_change","기간 내 첫 기록과 마지막 기록의 체중 차이는 ${decimal(it/1000.0)} kg입니다.")}
        m.sleepAverage.value?.let{put("sleep","평균 수면 ${decimal(it/60)}시간, 표본 ${m.sleepAverage.samples}건입니다.")}
        m.waterAverage.value?.let{put("water","기록된 평균 수분 ${decimal(it)} ml, 표본 ${m.waterAverage.samples}건입니다.")}
        m.conditionAverage.value?.let{put("condition","평균 컨디션 ${decimal(it)}, 표본 ${m.conditionAverage.samples}건입니다.")}
        m.recordedEnergyKcal?.let{put("nutrition","입력 열량 합계 ${it} kcal, 열량 표본 ${m.energySamples}/${m.mealCount}건이며 AI 추정 기록은 ${m.estimatedMealCount}건입니다. 전체 섭취량이 아닐 수 있습니다.")}
        if(m.stoppedSessions>0)put("safety","중단 기록을 존중하고 증상이 있다면 운동을 재개하지 마세요.")
    }
    /** Later model adapter may choose existing fact IDs only. It cannot supply text or change values. */
    fun fromFactIds(m:ReportMetrics,ids:List<String>):List<String>{
        val available=facts(m)
        require(ids.size<=7&&ids.count{it!="safety"}<=6&&ids.distinct().size==ids.size&&ids.all{it in available})
        val selected=ids.toMutableList()
        if("safety" in available&&"safety" !in selected)selected.add("safety")
        return if(selected.isEmpty())listOf("선택 기간의 기록이 부족합니다.") else selected.map{available.getValue(it)}
    }
    fun local(m:ReportMetrics):List<String> = fromFactIds(m,facts(m).keys.filter{it!="safety"}.take(6))
}
