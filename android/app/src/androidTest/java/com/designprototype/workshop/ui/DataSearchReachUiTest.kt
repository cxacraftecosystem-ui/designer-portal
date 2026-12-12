package com.designprototype.workshop.ui

import com.designprototype.workshop.explorer.MainThreadCalls
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.SemanticsMatcher
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import android.view.View
import com.designprototype.workshop.explorer.ui.LocalExplorerSearchAll
import androidx.compose.ui.test.SemanticsNodeInteractionsProvider
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.printToLog
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.designprototype.workshop.data.ApiClient
import com.designprototype.workshop.data.TokenStore
import com.designprototype.workshop.data.WorkshopRepository
import com.designprototype.workshop.data.WorkshopRepositoryApi
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Collections

@RunWith(AndroidJUnit4::class)
class DataSearchReachUiTest {
    @get:Rule
    val compose = createComposeRule()

    private val asked: MutableList<String> = Collections.synchronizedList(mutableListOf())

    @After
    fun quiesce() {
        var seen = -1
        compose.waitUntil(15_000) {
            compose.waitForIdle()
            val now = asked.size
            val settled = now == seen
            seen = now
            if (!settled) Thread.sleep(500)
            settled
        }
    }

    private val artisans = 31

    private val products = 3

    private var unifiedOff = false

    private var clusters = 0

    private fun unifiedItem(type: String, id: String, title: String) =
        """{"portal":"designer","local":true,"type":"$type","id":"$id","title":"$title","subtitle":null,"snippet":"","highlights":[],"place":null,"craftCodes":[],"recordDate":null,"href":"/$type/$id","openUrl":null,"score":0.016393}"""

    private fun unifiedGroup(type: String, label: String, total: Int, prefix: String, title: String, offset: Int, limit: Int): String? {
        if (total == 0) return null
        val items = (offset until minOf(total, offset + limit)).joinToString(",") { unifiedItem(type, "$prefix${it + 1}", "$title ${it + 1}") }
        return """{"type":"$type","label":"$label","total":$total,"localTotal":$total,"remoteTotal":0,"items":[$items]}"""
    }

    private fun unified(q: String, type: String?, page: Int, limit: Int): String {
        val offset = (page - 1) * limit
        val groups = listOfNotNull(
            unifiedGroup("artisans", "Artisans", artisans, "a", "Artisan", offset, limit).takeIf { type == null || type == "artisans" },
            unifiedGroup("products", "Products", products, "p", "Product", offset, limit).takeIf { type == null || type == "products" },
            unifiedGroup("clusters", "Clusters", clusters, "k", "Cluster", offset, limit).takeIf { type == null || type == "clusters" },
        ).joinToString(",")
        val typed = if (type != null) ""","type":"$type"""" else ""
        return """{"query":"$q","suggestion":null,"mode":"text","groups":[$groups],"remote":{"portal":"fieldRepository","label":"Field Repository","status":"off"},"typesRefused":[],"page":$page,"limit":$limit$typed}"""
    }

    private fun records(types: List<String>?, page: Int, pageSize: Int): String {
        val offset = (page - 1) * pageSize
        val wanted = types == null || "artisans" in types
        val rows = if (!wanted) "" else (offset until minOf(artisans, offset + pageSize)).joinToString(",") {
            """{"id":"a${it + 1}","name":"Artisan ${it + 1}","place":"Kutch","status":"APPROVED","createdAt":"2026-10-01T10:00:00Z"}"""
        }
        val total = if (wanted) artisans else 0
        return """{"query":null,"page":$page,"pageSize":$pageSize,"types":["artisans"],"artisans":[$rows],"workshops":[],"products":[],"tools":[],"media":[],"totals":{"artisans":$total,"workshops":0,"products":0,"tools":0,"media":0},"total":$total,"pageCount":${maxOf(1, (total + pageSize - 1) / pageSize)}}"""
    }

    private fun repository(): WorkshopRepository {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = TokenStore(context)
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val url = request.url
            asked += url.encodedPath + "?" + (url.encodedQuery ?: "")
            val path = url.encodedPath.trimEnd('/')
            val (code, body) = when {
                path.endsWith("/search/unified") && unifiedOff -> 404 to """{"detail":"Not Found"}"""
                path.endsWith("/search/unified") -> 200 to unified(
                    url.queryParameter("q").orEmpty(),
                    url.queryParameter("type"),
                    url.queryParameter("page")?.toIntOrNull() ?: 1,
                    url.queryParameter("limit")?.toIntOrNull() ?: 5,
                )
                path.endsWith("/search") -> 200 to records(
                    url.queryParameter("types")?.split(',')?.filter { it.isNotBlank() },
                    url.queryParameter("page")?.toIntOrNull() ?: 1,
                    url.queryParameter("pageSize")?.toIntOrNull() ?: 10,
                )
                else -> 404 to """{"detail":"Not Found"}"""
            }
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message("Canned")
                .body(body.toResponseBody("application/json".toMediaType()))
                .build()
        }.build()
        val api = ApiClient.retrofit(store).newBuilder().callFactory(MainThreadCalls.factory(client)).build().create(WorkshopRepositoryApi::class.java)
        return WorkshopRepository(api, store)
    }

    private fun waitFor(tag: String, text: String? = null, root: SemanticsNodeInteractionsProvider = compose) {
        val matcher = if (text == null) hasTestTag(tag) else hasTestTag(tag).and(hasText(text))
        compose.waitUntil(30_000) { root.onAllNodes(matcher, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun gone(tag: String): Boolean = compose.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isEmpty()

    private fun showUnified(opened: MutableList<String> = mutableListOf(), clustersOpened: MutableList<String>? = null) {
        val repo = repository()
        compose.setContent {
            MaterialTheme {
                DataUnifiedSearch(
                    repository = repo,
                    initial = "indigo",
                    onOpenInData = { type, id, _ -> opened += "$type:$id" },
                    onPlay = { _, _, _, _ -> },
                    onOpenRemote = null,
                    onClose = {},
                    onOpenCluster = clustersOpened?.let { list -> { name: String -> list += name } },
                )
            }
        }
    }

    private fun showQuick(opened: MutableList<String>) {
        val repo = repository()
        compose.setContent {
            MaterialTheme {
                DataRecordSearch(repo) { type, id, _ -> opened += "$type:$id" }
            }
        }
    }

    private fun openShowAll() {
        compose.onNodeWithTag("explorer.search.all", useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnClick)
        val shown = runCatching {
            compose.waitUntil(30_000) { compose.onAllNodes(hasTestTag("search.all.shown"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        }.isSuccess
        if (!shown) {
            val texts = compose.onAllNodes(hasText("", substring = true), useUnmergedTree = true).fetchSemanticsNodes()
                .mapNotNull { node -> node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") }
            throw AssertionError("Show all opened no list. Screen: " + texts.joinToString(" / ") + " · Requests: " + asked.joinToString(" | "))
        }
    }

    private fun tapUntilListed(chip: String) {
        repeat(3) {
            compose.onNodeWithText(chip).performSemanticsAction(SemanticsActions.OnClick)
            val listed = runCatching {
                compose.waitUntil(15_000) { compose.onAllNodes(hasTestTag("explorer.search.summary"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
            }.isSuccess
            if (listed) return
            compose.onRoot(useUnmergedTree = true).printToLog("quick-search")
        }
        waitFor("explorer.search.summary")
    }

    private fun reach(list: String, more: String, line: String, done: String) {
        compose.waitUntil(60_000) {
            if (compose.onAllNodes(hasTestTag(line).and(hasText(done)), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()) {
                true
            } else {
                val _ = runCatching { compose.onNodeWithTag(list, useUnmergedTree = true).performScrollToNode(hasTestTag(more)) }
                false
            }
        }
    }

    private fun scrollResultsTo(list: String, tag: String) {
        compose.onNodeWithTag(list, useUnmergedTree = true).performScrollToNode(hasTestTag(tag))
    }

    @Test
    fun aClusterResultOpensItsClusterAndALocatedResultStillLocates() {
        clusters = 1
        val opened = mutableListOf<String>()
        val clustersOpened = mutableListOf<String>()
        showUnified(opened, clustersOpened)
        waitFor("data.search.item.artisans.a1")
        scrollResultsTo("data.search.results", "data.search.item.clusters.k1")
        compose.onNodeWithTag("data.search.item.clusters.k1", useUnmergedTree = true).assertHasClickAction()
        compose.onNodeWithTag("data.search.item.clusters.k1", useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(listOf("Cluster 1"), clustersOpened)
        assertTrue(opened.isEmpty())
        scrollResultsTo("data.search.results", "data.search.item.artisans.a1")
        compose.onNodeWithTag("data.search.item.artisans.a1", useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(listOf("artisan:a1"), opened)
    }

    @Test
    fun theAllViewShowsResultsFromEveryGroup() {
        showUnified()
        waitFor("data.search.shown", "8 of 34 shown")
        waitFor("data.search.item.artisans.a1")
        compose.onNodeWithTag("data.search.group.artisans", useUnmergedTree = true).assertExists()
        scrollResultsTo("data.search.results", "data.search.item.products.p3")
        compose.onNodeWithTag("data.search.item.products.p3", useUnmergedTree = true).assertExists()
        assertTrue(asked.any { it.contains("search/unified") && !it.contains("type=") })
    }

    private fun requested(fragment: String) {
        compose.waitUntil(30_000) { asked.any { it.contains("search/unified") && fragment.split('&').all { part -> it.contains(part) } } }
    }

    @Test
    fun showAllArtisansReachesTheThirtyFirst() {
        val opened = mutableListOf<String>()
        showUnified(opened)
        waitFor("data.search.shown", "8 of 34 shown")
        scrollResultsTo("data.search.results", "data.search.all.artisans")
        compose.onNodeWithText("Show all 31 artisans").assertExists()
        compose.onNodeWithTag("data.search.all.artisans", useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnClick)
        requested("type=artisans&page=1")
        reach("data.search.results", "data.search.more", "data.search.shown", "All 31 shown")
        assertTrue(gone("data.search.item.products.p1"))
        scrollResultsTo("data.search.results", "data.search.item.artisans.a31")
        compose.onNodeWithTag("data.search.item.artisans.a31", useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(listOf("artisan:a31"), opened)
        assertTrue(gone("data.search.more"))
    }

    private fun tapThrough(list: String, more: String, line: String, done: String) {
        compose.waitUntil(60_000) {
            if (compose.onAllNodes(hasTestTag(line).and(hasText(done)), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()) {
                true
            } else {
                val _ = runCatching {
                    compose.onNodeWithTag(list, useUnmergedTree = true).performScrollToNode(hasTestTag(more))
                    compose.onNodeWithTag(more, useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnClick)
                }
                false
            }
        }
    }

    private fun settle() {
        compose.waitForIdle()
        Thread.sleep(1_500)
        compose.waitForIdle()
    }

    @Test
    fun theAllViewLoadsMoreOnlyWhenTapped() {
        showUnified()
        waitFor("data.search.shown", "8 of 34 shown")
        scrollResultsTo("data.search.results", "data.search.more")
        settle()
        scrollResultsTo("data.search.results", "data.search.all.artisans")
        settle()
        waitFor("data.search.shown", "8 of 34 shown")
        compose.onNodeWithText("Show all 31 artisans").assertExists()
        assertTrue(asked.none { it.contains("search/unified") && it.contains("page=2") })
        scrollResultsTo("data.search.results", "data.search.more")
        compose.onNodeWithTag("data.search.more", useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnClick)
        requested("page=2")
        waitFor("data.search.shown", "13 of 34 shown")
    }

    @Test
    fun loadMoreInTheAllViewPagesEveryGroupToItsEnd() {
        showUnified()
        waitFor("data.search.shown", "8 of 34 shown")
        tapThrough("data.search.results", "data.search.more", "data.search.shown", "All 34 shown")
        waitFor("data.search.shown", "All 34 shown")
        scrollResultsTo("data.search.results", "data.search.item.artisans.a31")
        compose.onNodeWithTag("data.search.item.artisans.a31", useUnmergedTree = true).assertExists()
        assertTrue(gone("data.search.more"))
        assertTrue(asked.any { it.contains("search/unified") && it.contains("page=7") && !it.contains("type=") })
    }

    @Test
    fun everythingWithNothingTypedLoadsAndShowAllReachesEveryHit() {
        val opened = mutableListOf<String>()
        showQuick(opened)
        compose.waitForIdle()
        assertTrue(gone("explorer.search.summary"))
        tapUntilListed("Everything")
        compose.onNodeWithText("Showing 8 of 31").assertExists()
        openShowAll()
        reach("search.all.list", "search.all.more.artisan", "search.all.shown", "All 31 shown")
        scrollResultsTo("search.all.list", "search.all.row.artisan.a31")
        compose.onNode(hasClickAction().and(hasAnyAncestor(hasTestTag("search.all.row.artisan.a31"))), useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(listOf("artisan:a31"), opened)
        assertTrue(gone("search.all.more.artisan"))
    }

    @Test
    fun aFilterOnlyQuickSearchReachesEveryHit() {
        val opened = mutableListOf<String>()
        showQuick(opened)
        tapUntilListed("Artisans")
        compose.waitUntil(30_000) { compose.onAllNodes(hasTestTag("explorer.search.all").and(hasText("Show all 31"))).fetchSemanticsNodes().isNotEmpty() }
        openShowAll()
        reach("search.all.list", "search.all.more.artisan", "search.all.shown", "All 31 shown")
        scrollResultsTo("search.all.list", "search.all.row.artisan.a31")
        compose.onNodeWithTag("search.all.row.artisan.a31", useUnmergedTree = true).assertExists()
        assertTrue(asked.any { it.contains("/search?") && it.contains("types=artisans") && !it.contains("q=") })
    }

    @Test
    fun theLegacyFallbackPagesToTheLastRecordToo() {
        unifiedOff = true
        showUnified()
        waitFor("search.all.shown")
        reach("search.all.list", "search.all.more.artisan", "search.all.shown", "All 31 shown")
        scrollResultsTo("search.all.list", "search.all.row.artisan.a31")
        compose.onNodeWithTag("search.all.row.artisan.a31", useUnmergedTree = true).assertExists()
    }

    @Test
    fun theTopSearchLeadsToEveryRecord() {
        val repo = repository()
        compose.setContent {
            MaterialTheme {
                AppSearchPanel(
                    appName = "the app",
                    logo = {},
                    localItems = emptyList(),
                    remoteSearch = { emptyList() },
                    onClose = {},
                    fullSearch = { q, back ->
                        DataUnifiedSearch(repository = repo, initial = q, onOpenInData = { _, _, _ -> }, onPlay = { _, _, _, _ -> }, onOpenRemote = null, onClose = back)
                    },
                )
            }
        }
        compose.onNodeWithContentDescription("Search the app").performTextInput("indigo")
        waitFor("app.search.all")
        compose.onNodeWithText(appSearchAllLine("indigo")).performSemanticsAction(SemanticsActions.OnClick)
        waitFor("data.search.shown", "8 of 34 shown")
        scrollResultsTo("data.search.results", "data.search.all.artisans")
        compose.onNodeWithTag("data.search.all.artisans", useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnClick)
        requested("type=artisans&page=1")
        reach("data.search.results", "data.search.more", "data.search.shown", "All 31 shown")
    }

    @Test
    fun searchEverythingClearsTheJumpFieldOnceAResultOpens() {
        val repo = repository()
        val opened = mutableListOf<String>()
        val everything = mutableListOf<String>()
        compose.setContent {
            MaterialTheme {
                var query by remember { mutableStateOf<String?>(null) }
                CompositionLocalProvider(LocalExplorerSearchAll provides { q: String -> everything += q; query = q }) {
                    Box(Modifier.fillMaxSize()) {
                        DataRecordSearch(repo) { type, id, _ -> opened += "jump:$type:$id" }
                        query?.let { q ->
                            DataUnifiedSearch(
                                repository = repo,
                                initial = q,
                                onOpenInData = { type, id, _ -> query = null; opened += "$type:$id" },
                                onPlay = { _, _, _, _ -> },
                                onOpenRemote = null,
                                onClose = { query = null },
                            )
                        }
                    }
                }
            }
        }
        compose.onNodeWithTag("explorer.search").performTextInput("indigo")
        waitFor("explorer.search.summary")
        compose.onNodeWithTag("explorer.search.everything", useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnClick)
        waitFor("data.search.item.artisans.a1")
        compose.onNodeWithTag("data.search.item.artisans.a1", useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitUntil(30_000) { gone("data.search.item.artisans.a1") }
        compose.waitForIdle()
        assertEquals(listOf("indigo"), everything)
        assertEquals(listOf("artisan:a1"), opened)
        assertEquals("", compose.onNodeWithTag("explorer.search").fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text)
        assertTrue(gone("explorer.search.summary"))
    }

    private fun focusedNodes(): Int =
        compose.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Focused, true), useUnmergedTree = true).fetchSemanticsNodes().size

    private fun keyboardUp(view: View?): Boolean =
        view != null && ViewCompat.getRootWindowInsets(view)?.isVisible(WindowInsetsCompat.Type.ime()) == true

    @Test
    fun openingAQuickJumpResultPutsTheKeyboardAway() {
        val repo = repository()
        val opened = mutableListOf<String>()
        var view: View? = null
        compose.setContent {
            view = LocalView.current
            MaterialTheme {
                DataRecordSearch(repo) { type, id, _ -> opened += "$type:$id" }
            }
        }
        compose.onNodeWithTag("explorer.search").performTextInput("indigo")
        waitFor("explorer.search.summary")
        assertTrue(focusedNodes() > 0)
        compose.onNode(hasClickAction().and(hasText("Artisan 1"))).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitUntil(15_000) { focusedNodes() == 0 && !keyboardUp(view) }
        assertEquals(listOf("artisan:a1"), opened)
    }

    @Test
    fun theFullSearchOpenedWithAQueryLeavesTheKeyboardDown() {
        showUnified()
        waitFor("data.search.item.artisans.a1")
        compose.waitForIdle()
        assertEquals(0, focusedNodes())
    }
}
