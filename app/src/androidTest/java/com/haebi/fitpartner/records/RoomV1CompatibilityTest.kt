package com.haebi.fitpartner.records

import android.content.Context
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class RoomV1CompatibilityTest {
    @Test fun v1RowsSurviveReopenAndOwnerDeletion() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "fixture-v1-${UUID.randomUUID()}.db"
        val fixture = byteArrayOf(1, 2, 3)
        fun openCurrent() = Room.databaseBuilder(context, RuntimeRecordDb::class.java, name).build()
        try {
            // The checked-in version 1 schema is the oldest available baseline.
            // No Room identity table, so Room must validate the table on open.
            context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use { db ->
                db.execSQL("CREATE TABLE private_records (owner TEXT NOT NULL, slot TEXT NOT NULL, " +
                    "revision INTEGER NOT NULL, encrypted BLOB NOT NULL, PRIMARY KEY(owner, slot))")
                db.version = 1
                for (owner in listOf("fixture-a", "fixture-b")) {
                    db.execSQL("INSERT INTO private_records VALUES (?, ?, ?, ?)",
                        arrayOf<Any>(owner, "fixture-slot", 1L, fixture))
                }
                db.rawQuery("SELECT COUNT(*) FROM private_records", null).use {
                    assertTrue(it.moveToFirst())
                    assertEquals(2, it.getInt(0))
                }
            }
            val first = openCurrent()
            try {
                val rows = first.rows()
                assertEquals(2, rows.count("fixture-a") + rows.count("fixture-b"))
                assertTrue(rows.all("fixture-a").single().encrypted.contentEquals(fixture))
                assertEquals(1, rows.purge("fixture-a"))
            } finally {
                first.close()
            }
            val reopened = openCurrent()
            try {
                assertEquals(0, reopened.rows().count("fixture-a"))
                assertEquals(1, reopened.rows().count("fixture-b"))
            } finally {
                reopened.close()
            }
        } finally {
            context.deleteDatabase(name)
        }
    }
}
