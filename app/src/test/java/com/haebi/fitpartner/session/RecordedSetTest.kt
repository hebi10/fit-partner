package com.haebi.fitpartner.session

import org.junit.Assert.*
import org.junit.Test

class RecordedSetTest{
    @Test fun actualInputOnlyAndOptionalMissingValues(){
        assertEquals(SetResult(8,null,null),recordedSet("8","",""))
        assertEquals(SetResult(10,205,6),recordedSet("10","20.5","6"))
        assertEquals(SetResult(1,0,null),recordedSet("1","0",""))
        for(values in listOf(
            listOf("","",""),listOf("0","",""),listOf("101","",""),listOf("8","-1",""),
            listOf("8","500.1",""),listOf("8","20.55",""),listOf("8","","11"),listOf("8","","0")
        ))assertNull(recordedSet(values[0],values[1],values[2]))
    }
}
