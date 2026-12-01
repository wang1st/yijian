package dev.patrickgold.florisboard.ime.translation.review

import androidx.test.platform.app.InstrumentationRegistry
import dev.patrickgold.florisboard.yijian.learner.expressions.Expression
import dev.patrickgold.florisboard.yijian.learner.expressions.ExpressionHistory
import org.junit.Assert.*
import org.junit.Test

class ExpressionHistoryTest {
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
