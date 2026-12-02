package dev.patrickgold.florisboard.app.settings.review

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import dev.patrickgold.florisboard.yijian.learner.expressions.Expression
import dev.patrickgold.florisboard.yijian.learner.expressions.ExpressionHistory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class ExpressionPages : ViewModel() {
    var entries by mutableStateOf<List<Expression>>(emptyList())
        private set
    var loaded by mutableStateOf(false)
        private set
    var loading by mutableStateOf(false)
        private set
    var error by mutableStateOf(false)
        private set
    var hasMore by mutableStateOf(false)
        private set
    var hasAny by mutableStateOf(false)
        private set
    var revision: Long = -1
        private set
    private var failedFirst = false
    private var generation = 0
    private var filter = "" to ""
    private var cursor: ExpressionHistory.Cursor? = null

    fun matchesFilter(query: String, date: String) = filter == (query to date)

    suspend fun first(query: String, date: String, force: Boolean = false) {
        if(!force && (loaded || loading) && matchesFilter(query,date)) return
        val changedFilter = !matchesFilter(query,date)
        filter = query to date
        val request = ++generation
        if(changedFilter) entries = emptyList()
        loading = true
        error = false
        failedFirst = false
        try {
            val (page, any) = withContext(Dispatchers.IO) {
                ExpressionHistory.shared.page(query,date) to ExpressionHistory.shared.hasEntries()
            }
            if(request != generation) return
            entries = page.entries
            cursor = page.next
            hasMore = page.hasMore
            hasAny = any
            loaded = true
            revision = ExpressionHistory.shared.revision
        } catch(e: CancellationException) { throw e }
        catch(e: Exception) { if(request == generation) { error = true; failedFirst = true } }
        finally { if(request == generation) loading = false }
    }

    suspend fun more() {
        if(loading || !hasMore || error) return
        val request = generation
        val after = cursor ?: return
        val (query,date) = filter
        loading = true
        try {
            val page = withContext(Dispatchers.IO) { ExpressionHistory.shared.page(query,date,after) }
            if(request != generation) return
            entries = (entries+page.entries).distinctBy(ExpressionHistory::id)
            cursor = page.next
            hasMore = page.hasMore
        } catch(e: CancellationException) { throw e }
        catch(e: Exception) { if(request == generation) error = true }
        finally { if(request == generation) loading = false }
    }

    suspend fun retry() {
        if(failedFirst || entries.isEmpty()) first(filter.first,filter.second,force = true)
        else { error = false; more() }
    }

    fun removed(entry: Expression) {
        entries = entries.filterNot { ExpressionHistory.id(it) == ExpressionHistory.id(entry) }
        revision = ExpressionHistory.shared.revision
    }
}
