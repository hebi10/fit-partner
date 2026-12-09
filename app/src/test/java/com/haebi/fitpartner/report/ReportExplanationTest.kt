package com.haebi.fitpartner.report

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class ReportExplanationTest{
    private val day=LocalDate.of(2026,12,9)
    private val window=ReportWindow.of(ReportPeriod.DAILY,day)
    @Test fun unknownFactsAndDuplicateIdsAreRejected(){
        val m=ReportAggregator.calculate(window,day,null,emptyList(),emptyList(),emptyList())
        assertEquals(listOf("선택 기간의 기록이 부족합니다."),ReportExplanation.local(m))
        assertTrue(runCatching{ReportExplanation.fromFactIds(m,listOf("weight"))}.isFailure)
    }
    @Test fun factSelectionCannotSuppressSafetyAndUnknownValues(){
        val m=ReportAggregator.calculate(window,day,null,listOf(WorkoutFact("fixture",day,null,3,1,WorkoutOutcome.SAFETY_STOP)),
            listOf(CheckInFact(day,waterMl=0)),emptyList())
        val text=ReportExplanation.fromFactIds(m,listOf("water"))
        assertTrue(text[0].contains("0.0 ml"))
        assertTrue(text.last().contains("중단"))
        assertFalse(ReportExplanation.facts(m).containsKey("coverage"))
        assertTrue(runCatching{ReportExplanation.fromFactIds(m,listOf("water","water"))}.isFailure)
    }
}
