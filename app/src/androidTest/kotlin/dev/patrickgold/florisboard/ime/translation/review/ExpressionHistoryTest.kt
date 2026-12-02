package dev.patrickgold.florisboard.ime.translation.review

import androidx.test.platform.app.InstrumentationRegistry
import dev.patrickgold.florisboard.yijian.learner.expressions.Expression
import dev.patrickgold.florisboard.yijian.learner.expressions.ExpressionHistory
import org.junit.Assert.*
import org.junit.Test
import android.graphics.Bitmap
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ActivityScenario
import dev.patrickgold.florisboard.app.LocalNavController
import dev.patrickgold.florisboard.app.components.LocalPreviewFieldController
import dev.patrickgold.florisboard.app.components.PreviewFieldController
import dev.patrickgold.florisboard.app.settings.review.ExpressionBookScreen


class ExpressionHistoryTest {
    @Test fun expressionBookRendersNaturalEnglishAndCapturesLayout() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val history = ExpressionHistory.shared
        val now = System.currentTimeMillis()
        listOf(
            Expression("Keep copy","Could you set a copy aside for me?","能帮我留一份吗？","","",now),
            Expression("time leave","What time does the last ferry leave?","最后一班渡轮几点开？","","",now-60000),
            Expression("nice place","This looks like a lovely place to unwind.","这里看起来很适合放松。","","",now-86400000)
        ).forEach(history::append)
        ActivityScenario.launch(ComponentActivity::class.java).use { screen ->
            screen.onActivity { activity -> activity.setContent {
                CompositionLocalProvider(LocalNavController provides rememberNavController(),
                    LocalPreviewFieldController provides PreviewFieldController()) {
                    ExpressionBookScreen(embedded = true)
                }
            } }
            fun showsEnglish(node: android.view.accessibility.AccessibilityNodeInfo?): Boolean {
                if(node == null) return false
                if(node.text?.toString() == "Could you set a copy aside for me?") return true
                return (0 until node.childCount).any { showsEnglish(node.getChild(it)) }
            }
            val deadline = SystemClock.uptimeMillis()+10000
            while(!showsEnglish(instrumentation.uiAutomation.rootInActiveWindow)) {
                assertTrue("Expression book did not render",SystemClock.uptimeMillis()<deadline)
                SystemClock.sleep(100)
            }
            val bitmap = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
            val bytes = java.io.ByteArrayOutputStream().apply {
                bitmap.compress(Bitmap.CompressFormat.PNG,100,this)
            }.toByteArray()
            val encoded = android.util.Base64.encodeToString(bytes,android.util.Base64.NO_WRAP)
            encoded.chunked(2500).forEachIndexed { index, chunk ->
                android.util.Log.i("BookVisual","BOOK_SCREENSHOT_$index=$chunk")
            }

        }
    }

    @Test fun deletedOccurrenceCannotReturnAfterReopenOrReimport() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "history-delete-test.db"
        context.deleteDatabase(name)
        val e = Expression("old input","Please keep one copy.","请留一份。","","",1700000000000)
        ExpressionHistory(context,name).use { db ->
            db.append(e)
            db.append(e.copy(timestamp = e.timestamp+86400000))
            db.delete(ExpressionHistory.id(e))
        }
        ExpressionHistory(context,name).use { db ->
            db.append(e)
            assertEquals(1,db.all().size)
            assertEquals(e.timestamp+86400000,db.all().single().timestamp)
            assertTrue(db.isDeleted(ExpressionHistory.id(e)))
        }
        context.deleteDatabase(name)
    }

    @Test fun erasingOccurrencePurgesLegacyAndReportCopies() = kotlinx.coroutines.runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val e = Expression("delete regression original","Please remove this test record.","删除测试。","","",1700000040000)
        val store = dev.patrickgold.florisboard.yijian.learner.expressions.ExpressionStore
        val teacher = dev.patrickgold.florisboard.yijian.learner.report.EnglishTeacher
        store.write(store.read()+e)
        val log = java.io.File(context.filesDir,"yijian_practice.jsonl")
        val row = dev.patrickgold.florisboard.yijian.learner.report.PracticeEntry(
            e.timestamp,e.original,e.better,e.translation,emptyList(),"")
        log.appendText(row.toJson().toString()+"\n")
        val archive = dev.patrickgold.florisboard.yijian.learner.practice.PersonalPractice.shared.writableDatabase
        val data = org.json.JSONObject().put("original",e.original).put("better",e.better).put("at","2023-11-15 06:14")
        // Use the local zone to preserve the same timestamp on the emulator.
        data.put("at",java.text.SimpleDateFormat("yyyy-MM-dd HH:mm",java.util.Locale.ROOT).format(java.util.Date(e.timestamp)))
        archive.execSQL("INSERT OR REPLACE INTO source VALUES(?,?)",arrayOf("delete-regression",data.toString()))
        val db = ExpressionHistory.shared
        db.sync()
        db.erase(e)
        assertFalse(store.read().any { ExpressionHistory.id(it) == ExpressionHistory.id(e) })
        assertFalse(teacher.readEntriesStatic().any { it.original == e.original })
        assertEquals(0L,android.database.DatabaseUtils.queryNumEntries(archive,"source","id=?",arrayOf("delete-regression")))
        db.sync()
        assertNull(db.find(ExpressionHistory.id(e)))
    }

    @Test fun repeatedImportsKeepSeparateOccurrencesAndUnknownDates() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        ExpressionHistory(context,null).use { db ->
            val e = Expression("save copy","Could you set a copy aside?","帮我留一份","test","",1700000000000)
            repeat(2) { db.append(e) }
            db.append(e.copy(timestamp = e.timestamp+86400000))
            db.append(e.copy(timestamp = 0))
            assertEquals(3,db.all().size)
            assertEquals("",ExpressionHistory.day(db.all().last()))
            assertEquals(3,db.all().map(ExpressionHistory::id).distinct().size)
            assertTrue(ExpressionHistory.matches(e,"留一份"))
            assertTrue(ExpressionHistory.matches(e,"SET ASIDE"))
            assertTrue(ExpressionHistory.matches(e,"save copy"))
            assertFalse(ExpressionHistory.matches(e,"random string"))
        }
    }
}
