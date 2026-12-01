package dev.patrickgold.florisboard.yijian.learner.expressions

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import dev.patrickgold.florisboard.FlorisApplication
import dev.patrickgold.florisboard.yijian.learner.report.EnglishTeacher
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
    SQLiteOpenHelper(context, name, null, 1) {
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

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE history(id TEXT PRIMARY KEY, ts INTEGER, original TEXT, better TEXT, meaning TEXT, why TEXT, usage TEXT)")
        db.execSQL("CREATE INDEX history_time ON history(ts DESC)")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = error("Unsupported history version")

    fun find(id: String): Expression? = all().firstOrNull { Companion.id(it) == id }

    fun append(e: Expression) {
        if (e.better.isBlank()) return
        writableDatabase.execSQL("INSERT OR IGNORE INTO history VALUES(?,?,?,?,?,?,?)",
            arrayOf<Any>(id(e),e.timestamp,e.original,e.better,e.translation,e.why,e.usage))
    }

    suspend fun sync() = withContext(Dispatchers.IO) {
        val legacy = ExpressionStore.read()
        val format = SimpleDateFormat("yyyy-MM-dd HH:mm",Locale.ROOT).apply { isLenient = false }
        val archived = PersonalPractice.shared.readableDatabase.rawQuery("SELECT data FROM source",null).use { c ->
            buildList {
                while(c.moveToNext()) {
                    val row = JSONObject(c.getString(0))
                    val timestamp = runCatching { format.parse(row.optString("at"))?.time ?: 0L }.getOrDefault(0L)
                    add(Expression(row.optString("original"),row.optString("better"),row.optString("translation"),
                        row.optString("note"),"",timestamp))
                }
            }
        }
        val entries = EnglishTeacher.readEntriesStatic().map {
            Expression(it.original,it.corrected,it.translation,it.note,"",it.timestamp)
        }
        val db = writableDatabase
        db.beginTransaction()
        try {
            (legacy + entries + archived).forEach(::append)
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    fun all(): List<Expression> = readableDatabase.rawQuery(
        "SELECT original,better,meaning,why,usage,ts FROM history ORDER BY ts DESC,id",null
    ).use { c -> buildList { while(c.moveToNext()) add(Expression(
        c.getString(0),c.getString(1),c.getString(2),c.getString(3),c.getString(4),c.getLong(5))) } }
}
