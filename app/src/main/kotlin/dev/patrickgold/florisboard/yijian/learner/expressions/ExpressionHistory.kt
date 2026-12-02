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
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import org.json.JSONObject
import java.text.SimpleDateFormat
import dev.patrickgold.florisboard.yijian.learner.practice.PersonalPractice

internal class ExpressionHistory(context: Context, name: String? = "expression_history.db") :
    SQLiteOpenHelper(context, name, null, 2) {
    companion object {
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

    private val syncMutex = Mutex()

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE deleted(id TEXT PRIMARY KEY)")
        db.execSQL("CREATE TABLE history(id TEXT PRIMARY KEY, ts INTEGER, original TEXT, better TEXT, meaning TEXT, why TEXT, usage TEXT)")
        db.execSQL("CREATE INDEX history_time ON history(ts DESC)")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) db.execSQL("CREATE TABLE deleted(id TEXT PRIMARY KEY)")
    }

    fun delete(id: String) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.execSQL("INSERT OR IGNORE INTO deleted VALUES(?)", arrayOf(id))
            db.delete("history", "id=?", arrayOf(id))
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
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

    fun find(id: String): Expression? = all().firstOrNull { Companion.id(it) == id }

    fun append(e: Expression) {
        if (e.better.isBlank()) return
        writableDatabase.execSQL("INSERT OR IGNORE INTO history SELECT ?,?,?,?,?,?,? WHERE NOT EXISTS (SELECT 1 FROM deleted WHERE id=?)",
            arrayOf<Any>(id(e),e.timestamp,e.original,e.better,e.translation,e.why,e.usage,id(e)))
    }

    suspend fun sync() = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            val legacy = ExpressionStore.read()
            val archived = PersonalPractice.shared.readableDatabase.rawQuery("SELECT data FROM source",null).use { c ->
                buildList { while(c.moveToNext()) add(fromArchive(JSONObject(c.getString(0)))) }
            }
            val entries = EnglishTeacher.readEntriesStatic().map {
                Expression(it.original,it.corrected,it.translation,it.note,"",it.timestamp)
            }
            val records = legacy + entries + archived
            // A deletion interrupted during legacy cleanup is completed on the next sync.
            records.filter { isDeleted(id(it)) }.distinctBy(::id).forEach { purgeSources(it) }
            val db = writableDatabase
            db.beginTransaction()
            try {
                records.forEach(::append)
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
        }
    }

    fun all(): List<Expression> = readableDatabase.rawQuery(
        "SELECT original,better,meaning,why,usage,ts FROM history ORDER BY ts DESC,id",null
    ).use { c -> buildList { while(c.moveToNext()) add(Expression(
        c.getString(0),c.getString(1),c.getString(2),c.getString(3),c.getString(4),c.getLong(5))) } }
}
