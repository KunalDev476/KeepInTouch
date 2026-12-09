package com.pragmaapps.keepintouch.data.db

import android.database.sqlite.SQLiteConstraintException
import androidx.room.Room
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.pragmaapps.keepintouch.data.db.entity.ScheduleCompletionEntity
import com.pragmaapps.keepintouch.domain.model.MatchConfidence
import com.pragmaapps.keepintouch.domain.model.ProcessingState
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * v8 -> v9: durable pipeline state on call_events and one completion per call event.
 *
 * Deliberately does not use MigrationTestHelper: in this project its schema loader crashes on a
 * kotlinx-serialization version clash inside Room's test artifact (the older migration tests in
 * DatabaseMigrationTest fail the same way), which has nothing to do with the schema. Instead the
 * real v8 schema is rebuilt from the exported 8.json, [Migrations.MIGRATION_8_9] is applied to it,
 * and the result is compared column-by-column and index-by-index with the exported 9.json.
 */
@RunWith(AndroidJUnit4::class)
class DatabaseV9MigrationTest {
    private val context = InstrumentationRegistry.getInstrumentation().context
    private lateinit var helper: androidx.sqlite.db.SupportSQLiteOpenHelper
    private lateinit var db: androidx.sqlite.db.SupportSQLiteDatabase

    private fun schema(version: Int): org.json.JSONObject =
        org.json.JSONObject(context.assets.open("com.pragmaapps.keepintouch.data.db.AppDatabase/$version.json").bufferedReader().readText())
            .getJSONObject("database")

    @Before fun openV8() {
        val config = androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(ApplicationProvider.getApplicationContext())
            .name(null)
            .callback(object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(8) {
                override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) = Unit
                override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            })
            .build()
        helper = FrameworkSQLiteOpenHelperFactory().create(config)
        db = helper.writableDatabase
        val entities = schema(8).getJSONArray("entities")
        for (i in 0 until entities.length()) {
            val e = entities.getJSONObject(i)
            val table = e.getString("tableName")
            db.execSQL(e.getString("createSql").replace("\${TABLE_NAME}", table))
            val indices = e.optJSONArray("indices")
            if (indices != null) for (j in 0 until indices.length()) db.execSQL(indices.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", table))
        }
    }

    @After fun close() = helper.close()

    private fun androidx.sqlite.db.SupportSQLiteDatabase.insertEvent(id: Int, endTime: String, qualified: Int, matched: String) = execSQL(
        """
        INSERT INTO call_events (id, packageName, notifKey, statesSeen, connected, isVideo, isGroupCall, direction, notificationName,
            postTime, ongoingWhen, ongoingPostedElapsedRealtime, endTime, inferredDurationMs, qualified, avatarHash, matchedScheduleId,
            matchConfidence, rawJson)
        VALUES ($id, 'com.whatsapp', 'k$id', '', 1, 0, 0, 'OUTGOING', 'n', 0, NULL, NULL, $endTime, NULL, $qualified, NULL, $matched, NULL, '[]')
        """.trimIndent()
    )

    private fun completion(id: Int, callEventId: String, at: Int) = db.execSQL(
        "INSERT INTO schedule_completions (id, scheduleId, dueDate, completedAt, callEventId, matchConfidence, matchMethod) VALUES ($id, 7, 0, $at, $callEventId, 'EXACT', 'm')"
    )

    @Test
    fun existingRowsSurviveAndGetTerminalOrOpenStates_andDuplicateCompletionsCollapse() {
        db.insertEvent(1, "100", 1, "7")      // finalized, qualified, matched -> COMPLETED
        db.insertEvent(2, "100", 0, "NULL")   // finalized, not qualified      -> DISCARDED
        db.insertEvent(3, "NULL", 0, "NULL")  // still open                    -> OBSERVED
        completion(1, "1", 10)                // the same call completing twice - what the unique index forbids
        completion(2, "1", 20)
        completion(3, "NULL", 30)             // manual completions have no call event; all must survive
        completion(4, "NULL", 40)

        Migrations.MIGRATION_8_9.migrate(db)

        fun state(id: Int) = db.query("SELECT processingState, outcome, attemptCount, episodeId FROM call_events WHERE id = $id").use {
            it.moveToFirst(); listOf(it.getString(0), it.getString(1), it.getInt(2).toString(), it.getString(3))
        }
        assertEquals(listOf("COMPLETED", "COMPLETED_SCHEDULE", "0", ""), state(1))
        assertEquals("DISCARDED", state(2)[0])
        assertEquals("OBSERVED", state(3)[0])
        assertEquals("no row was lost", 3, db.query("SELECT COUNT(*) FROM call_events").use { it.moveToFirst(); it.getInt(0) })

        val completions = db.query("SELECT id FROM schedule_completions ORDER BY id").use { c -> generateSequence { if (c.moveToNext()) c.getInt(0) else null }.toList() }
        assertEquals("the earliest duplicate and both manual completions remain", listOf(1, 3, 4), completions)

        try {
            db.execSQL("INSERT INTO schedule_completions (scheduleId, dueDate, completedAt, callEventId, matchConfidence, matchMethod) VALUES (7, 0, 50, 1, 'EXACT', 'm')")
            fail("the unique index must reject a second completion for the same call event")
        } catch (expected: SQLiteConstraintException) {
        }
    }

    @Test
    fun migratedSchemaMatchesTheExportedV9Schema() {
        Migrations.MIGRATION_8_9.migrate(db)
        val entities = schema(9).getJSONArray("entities")
        for (i in 0 until entities.length()) {
            val e = entities.getJSONObject(i)
            val table = e.getString("tableName")
            val expected = e.getJSONArray("fields").let { f ->
                (0 until f.length()).associate {
                    val o = f.getJSONObject(it)
                    o.getString("columnName") to Triple(o.getString("affinity"), o.optBoolean("notNull", false), o.optString("defaultValue", ""))
                }
            }
            val actual = db.query("PRAGMA table_info(`$table`)").use { c ->
                generateSequence { if (c.moveToNext()) c else null }.associate {
                    it.getString(1) to Triple(it.getString(2), it.getInt(3) == 1, it.getString(4) ?: "")
                }
            }
            assertEquals("columns of $table", expected.keys, actual.keys)
            expected.forEach { (name, exp) ->
                assertEquals("type of $table.$name", exp.first, actual.getValue(name).first)
                assertEquals("notNull of $table.$name", exp.second, actual.getValue(name).second)
                assertEquals("default of $table.$name", exp.third, actual.getValue(name).third)
            }
            val expectedIndices = e.optJSONArray("indices")?.let { a -> (0 until a.length()).associate { a.getJSONObject(it).getString("name") to a.getJSONObject(it).getBoolean("unique") } }.orEmpty()
            val actualIndices = db.query("PRAGMA index_list(`$table`)").use { c ->
                generateSequence { if (c.moveToNext()) c else null }
                    .filter { it.getString(3) == "c" } // created explicitly, not an automatic primary-key index
                    .associate { it.getString(1) to (it.getInt(2) == 1) }
            }
            assertEquals("indices of $table", expectedIndices, actualIndices)
        }
    }

    @Test
    fun migratingAnEmptyV8DatabaseWorks() {
        Migrations.MIGRATION_8_9.migrate(db)
        assertEquals(0, db.query("SELECT COUNT(*) FROM call_events").use { it.moveToFirst(); it.getInt(0) })
    }
}

@RunWith(AndroidJUnit4::class)
class DatabaseV9BehaviourTest {
    private lateinit var db: AppDatabase

    @Before fun create() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), AppDatabase::class.java).build()
    }

    @After fun close() = db.close()

    private fun completion(callEventId: Long?) = ScheduleCompletionEntity(
        scheduleId = 1, dueDate = 0, completedAt = 1, callEventId = callEventId, matchConfidence = MatchConfidence.EXACT, matchMethod = "m"
    )

    @Test fun duplicateCompletionForTheSameCallEventIsIgnored() = runTest {
        val dao = db.scheduleCompletionDao()
        assertTrue(dao.insert(completion(5)) > 0)
        assertEquals(-1L, dao.insert(completion(5)))
        assertEquals(1, dao.countForCallEvent(5))
    }

    @Test fun manualCompletionsAreNotSubjectToTheUniqueIndex() = runTest {
        val dao = db.scheduleCompletionDao()
        assertTrue(dao.insert(completion(null)) > 0)
        assertTrue(dao.insert(completion(null)) > 0)
    }

    @Test fun transactionRollsBackEverythingWhenALaterStepFails() = runTest {
        val runner = RoomTransactionRunner(db)
        try {
            runner.run {
                db.scheduleCompletionDao().insert(completion(9))
                throw IllegalStateException("simulated failure after the completion was written")
            }
            fail("expected the failure to propagate")
        } catch (expected: IllegalStateException) {
        }
        assertEquals("the completion written inside the failed transaction is gone", 0, db.scheduleCompletionDao().countForCallEvent(9))
    }

    @Test fun transactionCommitsWhenEverythingSucceeds() = runTest {
        RoomTransactionRunner(db).run { db.scheduleCompletionDao().insert(completion(11)) }
        assertEquals(1, db.scheduleCompletionDao().countForCallEvent(11))
    }

    @Test fun processingStateQueryFindsUnfinishedEvents() = runTest {
        val dao = db.callEventDao()
        val base = com.pragmaapps.keepintouch.data.db.entity.CallEventEntity(
            packageName = "p", notifKey = "k", statesSeen = "", connected = true, isVideo = false, isGroupCall = false,
            direction = com.pragmaapps.keepintouch.domain.model.Direction.OUTGOING, notificationName = "n", postTime = 1, ongoingWhen = null,
            ongoingPostedElapsedRealtime = null, endTime = 2, inferredDurationMs = null, qualified = false, avatarHash = null,
            matchedScheduleId = null, matchConfidence = null, rawJson = "[]"
        )
        dao.upsert(base.copy(processingState = ProcessingState.IN_PROGRESS))
        dao.upsert(base.copy(processingState = ProcessingState.COMPLETED))
        dao.upsert(base.copy(processingState = ProcessingState.RETRY_REQUIRED))
        val found = dao.findByProcessingStates(listOf(ProcessingState.IN_PROGRESS, ProcessingState.RETRY_REQUIRED))
        assertEquals(2, found.size)
    }
}
