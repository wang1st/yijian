package dev.patrickgold.florisboard.yijian.learner.expressions

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import dev.patrickgold.florisboard.FlorisApplication
import dev.patrickgold.florisboard.yijian.learner.report.EnglishTeacher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.text.Normalizer
import java.io.File
import java.time.LocalDate
import java.time.YearMonth
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import org.json.JSONObject
import java.text.SimpleDateFormat
import dev.patrickgold.florisboard.yijian.learner.practice.PersonalPractice

internal class ExpressionHistory(context: Context, name: String? = "expression_history.db") :
    SQLiteOpenHelper(context, name, null, 3) {
    companion object {
        private const val SYNC_PREFS = "expression_history_sources"
        internal fun archiveChanged(context: Context) {
            synchronized(ExpressionHistory::class.java) {
                val prefs = context.getSharedPreferences(SYNC_PREFS,Context.MODE_PRIVATE)
                prefs.edit().putLong("archive",prefs.getLong("archive",0)+1).commit()
            }
        }
        val shared by lazy { ExpressionHistory(FlorisApplication.getHack()) }
        fun id(e: Expression): String = MessageDigest.getInstance("SHA-256")
            .digest("${e.timestamp}\u0000${e.original}\u0000${e.better}".toByteArray())
            .joinToString("") { "%02x".format(it) }
        fun normalized(s: String) = Normalizer.normalize(s, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
            .replace('’', '\'').replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
        fun matches(e: Expression, query: String): Boolean {
            val words = normalized(query).split(" ").filter { it.isNotEmpty() }
            val fields = listOf(e.original, e.better, e.translation).map(::normalized)
            return words.all { word -> fields.any { word in it } }
        }
        fun day(e: Expression): String = if (e.timestamp <= 0) "" else Instant.ofEpochMilli(e.timestamp)
            .atZone(ZoneId.systemDefault()).toLocalDate().toString()
    }

    private val persistent = name != null
    private val syncMutex = Mutex()
    private val preferences = context.getSharedPreferences(SYNC_PREFS,Context.MODE_PRIVATE)
    private val filesDir = context.filesDir
    private val changes = java.util.concurrent.atomic.AtomicLong(0)
    val revision: Long get() = changes.get()

    override fun onCreate(db: SQLiteDatabase) {
        if(persistent) preferences.edit().remove("legacy_done").remove("log_done").remove("archive_done").commit()
        db.execSQL("CREATE TABLE deleted(id TEXT PRIMARY KEY)")
        db.execSQL("CREATE TABLE history(id TEXT PRIMARY KEY, ts INTEGER, original TEXT, better TEXT, meaning TEXT, why TEXT, usage TEXT, search TEXT NOT NULL DEFAULT '')")
        db.execSQL("CREATE INDEX history_time ON history(ts DESC,id)")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) db.execSQL("CREATE TABLE deleted(id TEXT PRIMARY KEY)")
        if (oldVersion < 3) {
            db.execSQL("ALTER TABLE history ADD COLUMN search TEXT NOT NULL DEFAULT ''")
            db.execSQL("CREATE INDEX history_cursor ON history(ts DESC,id)")
            db.rawQuery("SELECT id,original,better,meaning FROM history",null).use { rows ->
                val statement = db.compileStatement("UPDATE history SET search=? WHERE id=?")
                try {
                    while(rows.moveToNext()) {
                        statement.bindString(1,normalized(listOf(rows.getString(1),rows.getString(2),rows.getString(3)).joinToString(" ")))
                        statement.bindString(2,rows.getString(0))
                        statement.executeUpdateDelete()
                    }
                } finally { statement.close() }
            }
        }
    }

    fun delete(id: String) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.execSQL("INSERT OR IGNORE INTO deleted VALUES(?)", arrayOf(id))
            db.delete("history", "id=?", arrayOf(id))
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        changes.incrementAndGet()
    }

    fun isDeleted(id: String): Boolean = android.database.DatabaseUtils.queryNumEntries(
        readableDatabase,"deleted","id=?",arrayOf(id)) > 0

    suspend fun erase(e: Expression) = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            delete(id(e))
            purgeSources(e)
        }
    }

    private suspend fun purgeSources(e: Expression) {
        ExpressionStore.removeOccurrence(e)
        EnglishTeacher.removeOccurrence(e)
        dev.patrickgold.florisboard.yijian.learner.mistakes.MistakeStore.removeOccurrence(e.timestamp,e.original)
        val archive = PersonalPractice.shared.writableDatabase
        val sourceIds = archive.rawQuery("SELECT id,data FROM source",null).use { c ->
            buildList {
                while(c.moveToNext()) if(id(fromArchive(JSONObject(c.getString(1)))) == id(e)) add(c.getString(0))
            }
        }
        archive.beginTransaction()
        try {
            sourceIds.forEach {
                archive.delete("evidence","source=?",arrayOf(it))
                archive.delete("source","id=?",arrayOf(it))
            }
            archive.setTransactionSuccessful()
        } finally { archive.endTransaction() }
        val sessions = FlorisApplication.getHack().getSharedPreferences("expression_rounds",Context.MODE_PRIVATE)
        val edit = sessions.edit()
        sessions.all.forEach { (key,value) ->
            if(key == id(e) || value.toString().contains(id(e))) edit.remove(key)
        }
        edit.apply()
    }

    private fun fromArchive(row: JSONObject): Expression {
        val format = SimpleDateFormat("yyyy-MM-dd HH:mm",Locale.ROOT).apply { isLenient = false }
        val at = runCatching { format.parse(row.optString("at"))?.time ?: 0L }.getOrDefault(0L)
        return Expression(row.optString("original"),row.optString("better"),row.optString("translation"),
            row.optString("note"),"",at)
    }

    private fun readRow(c: android.database.Cursor) = Expression(c.getString(0),c.getString(1),
        c.getString(2),c.getString(3),c.getString(4),c.getLong(5))

    fun find(id: String): Expression? = readableDatabase.rawQuery(
        "SELECT original,better,meaning,why,usage,ts FROM history WHERE id=?",arrayOf(id)
    ).use { if(it.moveToFirst()) readRow(it) else null }

    data class Cursor(val timestamp: Long, val id: String)
    data class Page(val entries: List<Expression>, val next: Cursor?, val hasMore: Boolean)

    fun page(query: String = "", date: String = "", after: Cursor? = null, size: Int = 40): Page {
        require(size in 1..200)
        val clauses = mutableListOf<String>()
        val args = mutableListOf<String>()
        normalized(query).split(" ").filter { it.isNotEmpty() }.forEach {
            clauses.add("search LIKE ?")
            args.add("%$it%")
        }
        if(date.isNotEmpty()) {
            val day = LocalDate.parse(date)
            val zone = ZoneId.systemDefault()
            clauses.add("ts>0 AND ts>=? AND ts<?")
            args.add(day.atStartOfDay(zone).toInstant().toEpochMilli().toString())
            args.add(day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli().toString())
        }
        if(after != null) {
            clauses.add("(ts<? OR (ts=? AND id>?))")
            args.add(after.timestamp.toString())
            args.add(after.timestamp.toString())
            args.add(after.id)
        }
        val where = if(clauses.isEmpty()) "" else " WHERE "+clauses.joinToString(" AND ")
        val rows = readableDatabase.rawQuery(
            "SELECT original,better,meaning,why,usage,ts FROM history$where ORDER BY ts DESC,id LIMIT ${size+1}",
            args.toTypedArray()
        ).use { c -> buildList { while(c.moveToNext()) add(readRow(c)) } }
        val visible = rows.take(size)
        return Page(visible,visible.lastOrNull()?.let { Cursor(it.timestamp,id(it)) },rows.size>size)
    }

    fun daysInMonth(month: YearMonth): Set<String> {
        val zone = ZoneId.systemDefault()
        val start = month.atDay(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val end = month.plusMonths(1).atDay(1).atStartOfDay(zone).toInstant().toEpochMilli()
        return readableDatabase.rawQuery(
            "SELECT DISTINCT date(ts/1000,'unixepoch','localtime') FROM history WHERE ts>0 AND ts>=? AND ts<?",
            arrayOf(start.toString(),end.toString())
        ).use { c -> buildSet { while(c.moveToNext()) add(c.getString(0)) } }
    }

    fun hasEntries(): Boolean = readableDatabase.rawQuery("SELECT 1 FROM history LIMIT 1",null).use { it.moveToFirst() }


    fun append(e: Expression) {
        if (e.better.isBlank()) return
        writableDatabase.execSQL("INSERT OR IGNORE INTO history SELECT ?,?,?,?,?,?,?,? WHERE NOT EXISTS (SELECT 1 FROM deleted WHERE id=?)",
            arrayOf<Any>(id(e),e.timestamp,e.original,e.better,e.translation,e.why,e.usage,normalized(listOf(e.original,e.better,e.translation).joinToString(" ")),id(e)))
        changes.incrementAndGet()
    }

    suspend fun sync(): Boolean = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            fun stamp(name: String) = File(filesDir,name).let { "${it.lastModified()}:${it.length()}" }
            val legacyStamp = stamp("yijian_expressions.json")
            val logStamp = stamp("yijian_practice.jsonl")
            val archiveStamp = preferences.getLong("archive",0).toString()
            val legacyChanged = preferences.getString("legacy_done",null) != legacyStamp
            val logChanged = preferences.getString("log_done",null) != logStamp
            val archiveChanged = preferences.getString("archive_done",null) != archiveStamp
            if(!legacyChanged && !logChanged && !archiveChanged) return@withLock false

            val records = mutableListOf<Expression>()
            if(legacyChanged) records.addAll(ExpressionStore.read())
            if(archiveChanged) {
                PersonalPractice.shared.readableDatabase.rawQuery("SELECT data FROM source",null).use { c ->
                    while(c.moveToNext()) records.add(fromArchive(JSONObject(c.getString(0))))
                }
            }
            if(logChanged) records.addAll(EnglishTeacher.readEntriesStatic().map {
                Expression(it.original,it.corrected,it.translation,it.note,"",it.timestamp)
            })
            records.filter { isDeleted(id(it)) }.distinctBy(::id).forEach { purgeSources(it) }
            val db = writableDatabase
            db.beginTransaction()
            try {
                records.forEach(::append)
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
            // A source changed during the import remains dirty for the next synchronization.
            preferences.edit().putString("legacy_done",legacyStamp).putString("log_done",logStamp)
                .putString("archive_done",archiveStamp).commit()
            records.isNotEmpty()
        }
    }

    fun all(): List<Expression> = readableDatabase.rawQuery(
        "SELECT original,better,meaning,why,usage,ts FROM history ORDER BY ts DESC,id",null
    ).use { c -> buildList { while(c.moveToNext()) add(Expression(
        c.getString(0),c.getString(1),c.getString(2),c.getString(3),c.getString(4),c.getLong(5))) } }
}
