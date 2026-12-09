package com.haebi.fitpartner.storage

import android.content.Context
import androidx.room.*

/** Debug-only development database. Never use this unencrypted store for real user records. */
@Entity(tableName="demo_records", primaryKeys=["owner","kind","recordId"])
data class DemoRow(
    val owner: String,
    val kind: String,
    val recordId: String,
    val revision: Long,
    val dateKey: String,
    val updatedAt: Long,
    val payload: String?
)

@Dao
interface DemoRowDao {
    @Query("SELECT * FROM demo_records WHERE owner=:owner AND kind=:kind AND recordId=:id")
    fun find(owner:String,kind:String,id:String):DemoRow?
    @Query("SELECT * FROM demo_records WHERE owner=:owner AND kind=:kind ORDER BY dateKey, updatedAt, recordId")
    fun list(owner:String,kind:String):List<DemoRow>
    @Query("SELECT * FROM demo_records WHERE owner=:owner AND kind=:kind AND dateKey>=:from AND dateKey<=:to ORDER BY dateKey, recordId")
    fun range(owner:String,kind:String,from:String,to:String):List<DemoRow>
    @Insert(onConflict=OnConflictStrategy.IGNORE)
    fun insert(row:DemoRow):Long
    @Query("UPDATE demo_records SET revision=:nextRevision,dateKey=:dateKey,updatedAt=:updatedAt,payload=:payload WHERE owner=:owner AND kind=:kind AND recordId=:id AND revision=:expectedRevision AND payload IS NOT NULL")
    fun replace(owner:String,kind:String,id:String,expectedRevision:Long,nextRevision:Long,dateKey:String,updatedAt:Long,payload:String?):Int
}
@Database(entities=[DemoRow::class],version=1,exportSchema=true)
abstract class DemoRecordDb:RoomDatabase(){
    abstract fun rows():DemoRowDao
    companion object {
        fun open(context:Context,name:String="fp-demo-records-v1.db"):DemoRecordDb {
            require(name.matches(Regex("fp-demo-[a-zA-Z0-9_-]+[.]db")))
            return Room.databaseBuilder(context.applicationContext,DemoRecordDb::class.java,name).build()
        }
    }
}

class DemoRows(private val dao:DemoRowDao,private val owner:String,private val kind:String){
    init {
        require(owner.matches(Regex("fixture-[a-zA-Z0-9_-]{1,100}")))
        require(kind in setOf("session","checkin","meal","report"))
    }
    fun find(id:String)=dao.find(owner,kind,id)
    fun all()=dao.list(owner,kind)
    fun range(from:String,to:String)=dao.range(owner,kind,from,to)
    fun insert(id:String,revision:Long,dateKey:String,payload:String):Boolean {
        require(revision>=0 && payload.length<=262_144)
        return dao.insert(DemoRow(owner,kind,id,revision,dateKey,System.currentTimeMillis(),payload))!=-1L
    }
    /** One SQL compare-and-swap. A tombstone cannot be overwritten even with a fresh revision. */
    fun replace(id:String,expectedRevision:Long,dateKey:String,payload:String?):Boolean {
        require(expectedRevision in 0 until Long.MAX_VALUE && (payload==null||payload.length<=262_144))
        return dao.replace(owner,kind,id,expectedRevision,expectedRevision+1,dateKey,System.currentTimeMillis(),payload)==1
    }
}
