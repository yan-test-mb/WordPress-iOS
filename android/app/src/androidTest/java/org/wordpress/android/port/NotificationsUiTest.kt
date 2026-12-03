package org.wordpress.android.port

import android.app.Application
import android.content.SharedPreferences
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NotificationsUiTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun emptyWordPressComSitePickerCanOpenNotifications() {
        var opened = false
        compose.activityRule.scenario.onActivity { activity ->
            val posting = ViewModelProvider(activity)[PostingViewModel::class.java]
            activity.setContentView(ComposeView(activity).apply {
                setContent {
                    SitesScreen(
                        PostingState(screen = Screen.Sites, signedInToWordPressCom = true),
                        posting,
                    ) { opened = true }
                }
            })
        }

        compose.onNodeWithText("No sites were found for this account.").assertIsDisplayed()
        compose.onNodeWithText("Notifications").assertIsDisplayed().performClick()
        compose.runOnIdle { assertTrue(opened) }
    }

    @Test
    fun appHeaderBackReturnsFromDetailToInboxThenPosts() {
        val subject = "Reyansh Pawar commented on My Top 10 Pastry Recipes"
        openDemoNotification(subject)

        compose.onNodeWithText("Back").performClick()
        compose.onNodeWithText("Back to posts").assertIsDisplayed()
        compose.onNodeWithText(subject).assertIsDisplayed()
        compose.onNodeWithText("Back").performClick()
        compose.onNodeWithText("Posts").assertIsDisplayed()
        compose.onNodeWithText("Back to posts").assertDoesNotExist()
    }

    @Test
    fun restoringWithAFreshViewModelReopensNotificationDetail() {
        val subject = "Amechie Ajimobi and 5 others liked your post My Top 10 Pastry Recipes"
        openDemoNotification(subject)
        compose.onNodeWithText("Back to notifications").assertIsDisplayed()

        val scenario = compose.activityRule.scenario
        scenario.onActivity { it.viewModelStore.clear() }
        scenario.recreate()

        compose.waitUntil("notification detail is restored", 5_000) {
            compose.onAllNodes(hasText("Back to notifications")).fetchSemanticsNodes().size == 1
        }
        compose.onNodeWithText(subject).assertIsDisplayed()
        compose.onNodeWithText("Back to notifications").performClick()
        compose.onNodeWithText("Back to posts").assertIsDisplayed()
    }

    @Test
    fun restoringWithAFreshViewModelKeepsTheInboxFilter() {
        openDemoInbox()
        val comments = compose.onNode(hasText("Comments") and SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected))
        comments.performClick().assertIsSelected()

        val scenario = compose.activityRule.scenario
        scenario.onActivity { it.viewModelStore.clear() }
        scenario.recreate()

        compose.waitUntil("filtered inbox reloads", 5_000) {
            compose.onAllNodes(hasText("Reyansh Pawar commented on My Top 10 Pastry Recipes"))
                .fetchSemanticsNodes().isNotEmpty()
        }
        comments.assertIsSelected()
        compose.onNodeWithText("Reyansh Pawar commented on My Top 10 Pastry Recipes").assertIsDisplayed()
    }

    @Test
    fun restoringSignedInDemoInboxWaitsForDemoPostsInsteadOfOpeningTheLiveInbox() {
        openDemoInbox()
        val comments = compose.onNode(hasText("Comments") and SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected))
        comments.performClick().assertIsSelected()
        val demoPostsRead = CountDownLatch(1)
        val resumeDemoPosts = CountDownLatch(1)
        val liveInboxOpened = AtomicBoolean(false)
        val viewModels = ViewModelStore()
        val session = WordPressComSessionStore(compose.activity)
        session.saveToken("test-token")
        try {
            compose.activityRule.scenario.onActivity { activity ->
                val saved = ViewModelProvider(activity)[NotificationsViewModel::class].saveInboxState()
                val demoApplication = object : Application() {
                    init { attachBaseContext(activity.application) }

                    override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
                        val preferences = super.getSharedPreferences(name, mode)
                        return if (name != "demo") preferences else object : SharedPreferences by preferences {
                            override fun getString(key: String, defValue: String?): String? {
                                if (key == "posts") {
                                    demoPostsRead.countDown()
                                    check(resumeDemoPosts.await(15, TimeUnit.SECONDS))
                                }
                                return preferences.getString(key, defValue)
                            }
                        }
                    }
                }
                val transport = OkHttpClient.Builder().addInterceptor { chain ->
                    Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                        .code(200).message("OK").body("""{"notes":[]}""".toResponseBody()).build()
                }.build()
                val factory = viewModelFactory {
                    initializer { PostingViewModel(demoApplication, WordPressComOAuth("id", "secret", "https://example.org/callback")) }
                    initializer {
                        NotificationsViewModel { token ->
                            liveInboxOpened.set(true)
                            WordPressNotifications(token, client = transport)
                        }
                    }
                }
                val provider = ViewModelProvider(viewModels, factory)
                val posting = provider[PostingViewModel::class]
                val notifications = provider[NotificationsViewModel::class].also { it.restoreInboxState(saved) }
                val reader = ViewModelProvider(activity)[ReaderViewModel::class]
                posting.restoreDemo(Screen.Posts, null, null, null)
                activity.setContentView(ComposeView(activity).apply {
                    setContent { WordPressApp(posting, reader, notifications) {} }
                })
            }
            assertTrue(demoPostsRead.await(5, TimeUnit.SECONDS))
            compose.onNodeWithText("My Sites").assertIsDisplayed()
            assertTrue("Must not open the live inbox for the saved demo route", !liveInboxOpened.get())
            resumeDemoPosts.countDown()

            compose.waitUntil("demo notifications load", 5_000) {
                compose.onAllNodes(hasText("Reyansh Pawar commented on My Top 10 Pastry Recipes"))
                    .fetchSemanticsNodes().isNotEmpty()
            }
            comments.assertIsSelected()
        } finally {
            resumeDemoPosts.countDown()
            compose.runOnUiThread { viewModels.clear() }
            session.clearToken()
        }
    }

    @Test
    fun restoringWithAFreshViewModelKeepsDemoReadStatus() {
        val subject = "Amechie Ajimobi and 5 others liked your post My Top 10 Pastry Recipes"
        openDemoNotification(subject)
        compose.onNodeWithText("Mark as unread").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Back to notifications").performClick()

        val scenario = compose.activityRule.scenario
        scenario.onActivity { it.viewModelStore.clear() }
        scenario.recreate()

        val markUnread = SemanticsMatcher("has Mark Unread action") {
            it.config.getOrElse(SemanticsActions.CustomActions) { emptyList() }.any { action ->
                action.label == "Mark Unread"
            }
        }
        compose.waitUntil("inbox reloads", 5_000) {
            compose.onAllNodes(hasText(subject)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(hasText(subject) and markUnread).assertIsDisplayed()
    }

    @Test
    fun typingAnotherReplyDismissesThePreviousConfirmation() {
        val subject = "Reyansh Pawar commented on My Top 10 Pastry Recipes"
        openDemoNotification(subject)

        val replyField = hasSetTextAction() and hasText("Write a reply")
        val composer = compose.onNode(replyField)
        composer.performScrollTo().assertIsEnabled().performTextReplacement("First reply")
        composer.assertTextContains("First reply")
        // Use the Compose action so the soft keyboard does not intercept the tap.
        compose.onNodeWithText("Reply").performScrollTo().assertIsEnabled()
            .performSemanticsAction(SemanticsActions.OnClick)

        compose.waitUntil("reply was sent and the composer reset", 5_000) {
            compose.onAllNodes(hasText("Reply sent.")).fetchSemanticsNodes().size == 1 &&
                compose.onAllNodes(replyField and isEnabled() and !hasText("First reply")).fetchSemanticsNodes().size == 1
        }
        compose.onNodeWithText("Reply sent.").performScrollTo().assertIsDisplayed()
        composer.performScrollTo().performTextReplacement("Second reply")

        compose.onNodeWithText("Reply sent.").assertDoesNotExist()
        compose.onNode(hasSetTextAction() and hasText("Second reply")).assertExists()
    }

    @Test
    fun inboxGroupsByDateAndPullsToRefresh() {
        openDemoInbox()
        compose.onNodeWithText("Today").assertIsDisplayed()
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Yesterday"))
        compose.onNodeWithText("Yesterday").assertIsDisplayed()
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Refresh"))
        compose.onNode(hasScrollToNodeAction()).performTouchInput { swipeDown() }
        val refresh = hasText("Refresh")
        compose.waitUntil("pull starts refresh", 3_000) {
            compose.onAllNodes(refresh and isNotEnabled()).fetchSemanticsNodes().size == 1
        }
        compose.waitUntil("pull completes refresh", 5_000) {
            compose.onAllNodes(refresh and isEnabled()).fetchSemanticsNodes().size == 1
        }
        compose.onNodeWithText("Today").assertIsDisplayed()
    }

    @Test
    fun buttonAndPullRefreshClearRecentlyReadRowsFromUnread() {
        openDemoInbox()
        compose.onNode(hasText("Unread") and SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected)).performClick()
        val list = compose.onNode(hasScrollToNodeAction())
        val refresh = compose.onNodeWithText("Refresh")
        val first = "Amechie Ajimobi and 5 others liked your post My Top 10 Pastry Recipes"
        val second = "Kate Williams posted on Kate's Kitchen: French Toast Four Different Ways"
        for ((subject, pull) in listOf(first to false, second to true)) {
            list.performScrollToNode(hasText(subject))
            compose.onNodeWithText(subject).performClick()
            compose.onNodeWithText("Back to notifications").performClick()
            compose.onNodeWithText(subject).assertIsDisplayed()
            list.performScrollToNode(hasText("Refresh"))
            if (pull) list.performTouchInput { swipeDown() } else refresh.performClick()
            compose.waitUntil("read row disappears after refresh", 5_000) {
                compose.onAllNodes(hasText(subject)).fetchSemanticsNodes().isEmpty() &&
                    compose.onAllNodes(hasText("Refresh") and isEnabled()).fetchSemanticsNodes().size == 1
            }
        }
    }

    @Test
    fun leadingSwipeTogglesReadBothWaysWithoutOpeningDetails() {
        openDemoInbox()
        val subject = "Amechie Ajimobi and 5 others liked your post My Top 10 Pastry Recipes"
        val row = compose.onNodeWithText(subject)
        fun swipeAction(label: String) = SemanticsMatcher("has swipe action $label") {
            it.config.getOrElse(SemanticsActions.CustomActions) { emptyList() }.any { action -> action.label == label }
        }
        for ((before, after) in listOf("Mark Read" to "Mark Unread", "Mark Unread" to "Mark Read")) {
            compose.onNode(hasText(subject) and swipeAction(before)).assertIsDisplayed()
            row.performTouchInput { swipeRight() }
            compose.waitUntil("swipe changes to $after", 5_000) {
                compose.onAllNodes(hasText(subject) and swipeAction(after)).fetchSemanticsNodes().size == 1
            }
            compose.onNodeWithText("Notifications").assertIsDisplayed()
        }
        row.performClick()
        compose.onNodeWithText("6 Likes").assertIsDisplayed()
    }

    @Test
    fun slowLeadingSwipePast56DpTogglesReadBeforeHalfTheRowWidth() {
        openDemoInbox()
        val subject = "Amechie Ajimobi and 5 others liked your post My Top 10 Pastry Recipes"
        val row = compose.onNodeWithText(subject)
        row.performTouchInput {
            swipeRight(startX = left, endX = left + 96.dp.toPx(), durationMillis = 900)
        }
        val nowRead = SemanticsMatcher("offers Mark Unread") {
            it.config.getOrElse(SemanticsActions.CustomActions) { emptyList() }.any { action ->
                action.label == "Mark Unread"
            }
        }
        compose.waitUntil("slow swipe marks the row read", 5_000) {
            compose.onAllNodes(hasText(subject) and nowRead).fetchSemanticsNodes().size == 1
        }
    }

    @Test
    fun closingRevealedApprovalWithAFastSwipeDoesNotMarkCommentUnread() {
        openDemoInbox()
        val subject = "Reyansh Pawar commented on My Top 10 Pastry Recipes"
        val row = compose.onNodeWithText(subject)
        val unapprove = compose.onNodeWithText("Unapprove Comment")
        row.performTouchInput { swipeLeft() }
        unapprove.assertIsDisplayed()
        row.performTouchInput { swipeRight(durationMillis = 100) }
        unapprove.assertDoesNotExist()
        val stillRead = SemanticsMatcher("offers Mark Unread") {
            it.config.getOrElse(SemanticsActions.CustomActions) { emptyList() }.any { action ->
                action.label == "Mark Unread"
            }
        }
        compose.onNode(hasText(subject) and stillRead).assertIsDisplayed()
    }

    @Test
    fun trailingSwipeRevealsCommentApprovalButOnlyATapTogglesIt() {
        openDemoInbox()
        val comment = compose.onNodeWithText("Reyansh Pawar commented on My Top 10 Pastry Recipes")
        val like = compose.onNodeWithText("Amechie Ajimobi and 5 others liked your post My Top 10 Pastry Recipes")
        val approve = compose.onNodeWithText("Approve Comment")
        val unapprove = compose.onNodeWithText("Unapprove Comment")
        fun awaitInbox() = compose.waitUntil("inbox is ready", 5_000) {
            compose.onAllNodes(hasText("Refresh") and isEnabled()).fetchSemanticsNodes().size == 1
        }
        like.performTouchInput { swipeLeft() }
        approve.assertDoesNotExist()
        unapprove.assertDoesNotExist()

        comment.performTouchInput { swipeLeft() }
        unapprove.assertIsDisplayed()
        approve.assertDoesNotExist()
        unapprove.performTouchInput { click() }
        awaitInbox()
        unapprove.assertDoesNotExist()
        comment.performTouchInput { swipeLeft() }
        approve.assertIsDisplayed()
        unapprove.assertDoesNotExist()
        approve.performTouchInput { click() }
        awaitInbox()
        approve.assertDoesNotExist()
        comment.performTouchInput { swipeLeft() }
        unapprove.assertIsDisplayed()
        compose.onNodeWithText("Notifications").assertIsDisplayed()
    }

    @Test
    fun trailingApprovalKeepsRecentlyReadRowsInUnread() {
        openDemoInbox()
        val commentSubject = "Reyansh Pawar commented on My Top 10 Pastry Recipes"
        val like = compose.onNodeWithText("Amechie Ajimobi and 5 others liked your post My Top 10 Pastry Recipes")
        val comment = compose.onNodeWithText(commentSubject)
        val unapprove = compose.onNodeWithText("Unapprove Comment")
        val markRead = SemanticsMatcher("offers Mark Read") {
            it.config.getOrElse(SemanticsActions.CustomActions) { emptyList() }.any { action ->
                action.label == "Mark Read"
            }
        }
        comment.performTouchInput { swipeRight() }
        compose.waitUntil("comment is unread", 5_000) {
            compose.onAllNodes(hasText(commentSubject) and markRead).fetchSemanticsNodes().size == 1
        }
        compose.onNode(hasText("Unread") and SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected)).performClick()
        like.performClick()
        compose.onNodeWithText("Back to notifications").performClick()
        like.assertIsDisplayed()
        comment.performTouchInput { swipeLeft() }
        unapprove.assertIsDisplayed()
        unapprove.performTouchInput { click() }
        compose.waitUntil("approval write completes", 5_000) {
            compose.onAllNodes(hasText("Refresh") and isEnabled()).fetchSemanticsNodes().size == 1
        }
        like.assertIsDisplayed()
        comment.performTouchInput { swipeLeft() }
        compose.onNodeWithText("Approve Comment").assertIsDisplayed()
    }

    @Test
    fun commentCanBeMovedToTrash() {
        moderateComment("Move to Trash") {
            compose.onNodeWithText("In Trash").performScrollTo().assertIsDisplayed()
        }
    }

    @Test
    fun commentCanBeMarkedAsSpam() {
        moderateComment("Spam") {
            compose.onNodeWithText("Spam").performScrollTo().assertIsSelected()
        }
    }

    @Test
    fun commentStatusStaysPendingAcrossRefreshesUntilApprovedEvenIfTheNoteIsStale() {
        val approvedNote = """
            {"notes":[{"id":1,"type":"comment","unread":false,
              "body":[{"type":"comment","meta":{"ids":{"site":1,"comment":2}},
              "actions":{"approve-comment":true,"spam-comment":false}}]}]}
        """.trimIndent()
        val serverStatus = AtomicReference("approved")
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val body = when (request.url.encodedPath) {
                "/rest/v1.1/notifications/" -> approvedNote
                "/rest/v1.1/sites/1/comments/2" -> {
                    if (request.method == "POST") {
                        val body = Buffer()
                        checkNotNull(request.body).writeTo(body)
                        serverStatus.set(JSONObject(body.readUtf8()).getString("status"))
                    }
                    """{"status":"${serverStatus.get()}"}"""
                }
                else -> error("Unexpected request path: ${request.url.encodedPath}")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(body.toResponseBody()).build()
        }.build()
        val inbox = NotificationsViewModel { WordPressNotifications(it, client = client) }
        compose.runOnIdle {
            inbox.openInbox = NotificationInboxSource.WordPressCom
            inbox.enter(NotificationInboxSource.WordPressCom, accessToken = { "test-token" })
        }
        compose.waitUntil(5_000) { !inbox.state.busy && inbox.state.notes.size == 1 }
        compose.runOnIdle {
            inbox.open(inbox.state.notes.single())
            inbox.moderate(CommentModeration.Spam)
        }
        compose.waitUntil(5_000) { !inbox.state.busy && inbox.state.selected?.comment?.moderation == CommentModeration.Spam }
        compose.runOnIdle { inbox.back() }
        compose.waitUntil(5_000) {
            !inbox.state.busy && inbox.state.notes.single().comment?.moderation == CommentModeration.Spam
        }
        serverStatus.set("unapproved")
        repeat(2) {
            compose.runOnIdle { inbox.refresh() }
            compose.waitUntil(5_000) {
                !inbox.state.busy && inbox.state.notes.single().comment?.let { it.approved == false && it.moderation == null } == true
            }
        }
        compose.runOnIdle {
            inbox.open(inbox.state.notes.single())
            inbox.setApproval(true)
        }
        compose.waitUntil(5_000) { !inbox.state.busy && serverStatus.get() == "approved" }
        compose.runOnIdle { inbox.close() }
    }

    private fun moderateComment(action: String, assertModerated: () -> Unit) {
        val subject = "Reyansh Pawar commented on My Top 10 Pastry Recipes"
        openDemoNotification(subject)
        compose.onNodeWithText("STATUS").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(action).performScrollTo().assertIsEnabled().performClick()
        compose.waitUntil("moderation completes", 5_000) {
            compose.onAllNodes(hasText("Approved") and isEnabled()).fetchSemanticsNodes().size == 1
        }
        assertModerated()
        compose.onNodeWithText("Move to Trash").assertDoesNotExist()
        compose.onNodeWithText("Back to notifications").performClick()
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(subject))
        compose.onNodeWithText(subject).performClick()
        assertModerated()
        compose.onNodeWithText("Approved").performScrollTo().assertIsEnabled().performClick()
        compose.waitUntil("comment is restored", 5_000) {
            compose.onAllNodes(hasText("Move to Trash")).fetchSemanticsNodes().size == 1
        }
        compose.onNodeWithText("Approved").performScrollTo().assertIsSelected()
    }

    private fun openDemoNotification(subject: String) {
        openDemoInbox()
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(subject))
        compose.onNodeWithText(subject).assertIsDisplayed().performClick()
    }

    private fun openDemoInbox() {
        compose.onNodeWithText("Try demo").performScrollTo().performClick()
        compose.waitUntil("demo dashboard is ready", 5_000) {
            compose.onAllNodes(hasText("Posts") and isEnabled()).fetchSemanticsNodes().size == 1
        }
        compose.onNodeWithText("Posts").performClick()
        compose.waitUntil("demo posts are ready", 5_000) {
            compose.onAllNodes(hasText("Notifications") and isEnabled()).fetchSemanticsNodes().size == 1
        }
        compose.onNodeWithText("Notifications").performScrollTo().assertIsDisplayed().performClick()
        compose.waitUntil("notification inbox has loaded", 5_000) {
            compose.onAllNodes(hasText("Refresh") and isEnabled()).fetchSemanticsNodes().size == 1 &&
                compose.onAllNodes(hasScrollToNodeAction()).fetchSemanticsNodes().size == 1
        }
    }
}
