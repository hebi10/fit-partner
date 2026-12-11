package com.haebi.fitpartner.records

import org.junit.Assert.*
import org.junit.Test
class RecordSyncPolicyTest{
    @Test fun boundedKeysAndMetadata(){
        assertEquals("checkin",SyncKey("checkin","2026-12-11").kind)
        assertFalse(runCatching{SyncKey("plan-cache","current")}.isSuccess)
        assertFalse(runCatching{SyncKey("checkin","2026-02-30")}.isSuccess)
        assertFalse(runCatching{SyncKey("meal","../other")}.isSuccess)
        assertFalse(runCatching{SyncMetadata(true,1,1,2,true,1)}.isSuccess)
        assertFalse(runCatching{SyncMetadata(false,1,1,0,false,1)}.isSuccess)
        assertFalse(runCatching{SyncMetadata(true,1,1,0,true,MAX_SYNC_ENTRIES+1)}.isSuccess)
    }
}
