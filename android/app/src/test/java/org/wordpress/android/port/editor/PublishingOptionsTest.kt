package org.wordpress.android.port.editor

import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.wordpress.android.port.Post

class PublishingOptionsTest {
    private val fixedClock = Clock.fixed(Instant.parse("2026-12-03T10:00:00Z"), ZoneOffset.UTC)

    @Test
    fun schedulePickerConvertsLocalDateAndTimeToUtcAcrossDayBoundary() {
        val day = Instant.parse("2027-06-08T00:00:00Z").toEpochMilli()
        val instant = scheduleInstant(day, 23, 30, ZoneId.of("America/Los_Angeles"))
        assertEquals("2027-06-09T06:30:00", PostSettingsDraft.formatUtc(instant))
    }

    @Test
    fun validatesScheduledDatesAndPrivatePasswordConstraints() {
        val missingDate = PostSettingsDraft(status = "future", scheduledDateGmt = "")
        assertNotNull(missingDate.validate(fixedClock))

        val pastDate = PostSettingsDraft(status = "future", scheduledDateGmt = "2026-12-03T09:00:00")
        assertNotNull(pastDate.validate(fixedClock))

        val withinOneMinute = PostSettingsDraft(status = "future", scheduledDateGmt = "2026-12-03T10:00:59")
        assertNotNull(withinOneMinute.validate(fixedClock))

        val exactlyOneMinute = PostSettingsDraft(status = "future", scheduledDateGmt = "2026-12-03T10:01:00")
        assertNotNull(exactlyOneMinute.validate(fixedClock))

        val justOverOneMinute = PostSettingsDraft(status = "future", scheduledDateGmt = "2026-12-03T10:01:01")
        assertNull(justOverOneMinute.validate(fixedClock))

        val malformedDate = PostSettingsDraft(status = "future", scheduledDateGmt = "not-a-date")
        assertNotNull(malformedDate.validate(fixedClock))

        val validFuture = PostSettingsDraft(status = "future", scheduledDateGmt = "2026-12-04T09:00:00")
        assertNull(validFuture.validate(fixedClock))
        assertEquals("2026-12-04T09:00:00", validFuture.normalizedDateGmtForApi())

        val privateWithPassword = PostSettingsDraft(status = "private", password = "secret")
        assertNotNull(privateWithPassword.validate(fixedClock))

        val stickyWithPassword = PostSettingsDraft(status = "publish", sticky = true, password = "secret")
        assertNotNull(stickyWithPassword.validate(fixedClock))

        val validPrivate = PostSettingsDraft(status = "private", password = "")
        assertNull(validPrivate.validate(fixedClock))
        assertEquals("Private", validPrivate.visibilityLabel())
    }

    @Test
    fun derivesSettingsFromPostAndComputesActionLabels() {
        val scheduled = Post(
            id = 5L,
            title = "Scheduled post",
            body = "",
            status = "future",
            dateGmt = Instant.parse("2026-12-10T15:30:00Z"),
            excerpt = "Short summary",
            slug = "scheduled-post",
            sticky = true,
            format = "aside",
            commentStatus = "closed",
            pingStatus = "closed",
            password = "pw",
        )
        val draft = PostSettingsDraft.fromPost(scheduled)
        assertEquals("future", draft.status)
        assertEquals("2026-12-10T15:30:00", draft.scheduledDateGmt)
        assertEquals("Short summary", draft.excerpt)
        assertEquals("scheduled-post", draft.slug)
        assertTrue(draft.sticky)
        assertEquals("aside", draft.format)
        assertFalse(draft.allowComments)
        assertFalse(draft.allowPings)
        assertEquals("pw", draft.password)
        assertEquals("Password protected", draft.visibilityLabel())
        assertEquals("Update schedule", draft.primaryActionLabel("future"))
        assertFalse(draft.needsPrepublishingConfirmation("future"))
        assertTrue(draft.needsPrepublishingConfirmation("draft"))
        assertEquals("Schedule…", draft.primaryActionLabel("draft"))
    }

    @Test
    fun editorHistorySupportsUndoRedoAndClearsRedoOnNewEdit() {
        var history = EditorHistory<String>(maxEntries = 2)
        assertFalse(history.canUndo)
        assertFalse(history.canRedo)

        history = history.record("v1")
        history = history.record("v2")
        history = history.record("v3") // evicts v1 (maxEntries = 2)
        assertEquals(listOf("v2", "v3"), history.undoStack)

        val (afterUndo, h1) = checkNotNull(history.undo("v4"))
        assertEquals("v3", afterUndo)
        assertTrue(h1.canRedo)

        val (afterRedo, h2) = checkNotNull(h1.redo("v3"))
        assertEquals("v4", afterRedo)
        assertFalse(h2.canRedo)

        val (_, h3) = checkNotNull(h2.undo("v4"))
        assertTrue(h3.canRedo)
        assertFalse(h3.clearRedo().canRedo)
        assertEquals(h3.undoStack, h3.clearRedo().undoStack)
        val h4 = h3.record("v3")
        assertFalse(h4.canRedo)
    }
}
