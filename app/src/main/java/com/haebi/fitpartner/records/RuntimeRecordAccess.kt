package com.haebi.fitpartner.records

/** Created after server profile readback; no UID from editable fields. */
class RuntimeRecordAccess internal constructor(internal val uid:String,
    internal val currentUid:()->String?,internal val healthAllowed:()->Boolean){
    override fun toString()="RuntimeRecordAccess(redacted)"
}
