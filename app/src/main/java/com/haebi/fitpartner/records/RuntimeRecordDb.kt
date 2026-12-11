package com.haebi.fitpartner.records

import android.content.Context
import androidx.room.*

/** Metadata limited to hashed account namespace, random storage ID, revision and ciphertext.
 * Record type, logical identifier, date, health data and exercise details are encrypted.
 */
@Entity(tableName="private_records",primaryKeys=["owner","slot"])
internal data class PrivateRecordRow(val owner:String,val slot:String,val revision:Long,val encrypted:ByteArray)

@Dao internal interface PrivateRecordDao{
    @Query("SELECT * FROM private_records WHERE owner=:owner")
    fun all(owner:String):List<PrivateRecordRow>
    @Query("SELECT COUNT(*) FROM private_records WHERE owner=:owner")
    fun count(owner:String):Int
    @Query("SELECT COALESCE(SUM(length(encrypted)),0) FROM private_records WHERE owner=:owner")
    fun bytes(owner:String):Long
    @Insert(onConflict=OnConflictStrategy.ABORT)
    fun insert(row:PrivateRecordRow)
    @Query("UPDATE private_records SET revision=:next, encrypted=:encrypted WHERE owner=:owner AND slot=:slot AND revision=:expected")
    fun replace(owner:String,slot:String,expected:Long,next:Long,encrypted:ByteArray):Int
    @Query("DELETE FROM private_records WHERE owner=:owner AND slot=:slot AND revision=:expected")
    fun remove(owner:String,slot:String,expected:Long):Int
    @Query("DELETE FROM private_records WHERE owner=:owner")
    fun purge(owner:String):Int
}
@Database(entities=[PrivateRecordRow::class],version=1,exportSchema=true)
internal abstract class RuntimeRecordDb:RoomDatabase(){
    abstract fun rows():PrivateRecordDao
    companion object{
        fun open(context:Context):RuntimeRecordDb=Room.databaseBuilder(
            context.applicationContext,RuntimeRecordDb::class.java,"fp-private-records-v1.db"
        ).build()
    }
}
