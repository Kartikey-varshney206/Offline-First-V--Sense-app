package com.vsense.app

import android.app.Notification
import android.app.NotificationManager
import android.app.UiAutomation
import android.content.Context
import android.content.Intent
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MailboxDeviceTest {
    @Test fun exerciseOnlineMailbox() = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        val endpoint = args.getString("mailbox_endpoint").orEmpty()
        assumeTrue("Run with the dedicated HTTPS mailbox fixture.", endpoint.isNotBlank())
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val username = checkNotNull(args.getString("mailbox_username"))
        val role = Role.valueOf(checkNotNull(args.getString("mailbox_role")))
        val mode = checkNotNull(args.getString("mailbox_stage"))
        val user = User("mailbox-device-test-$username", "Synthetic device", role, "")
        Mailbox.init(context)
        if (Mailbox.readSession(user.id) == null) {
            Mailbox.signIn(context, user, endpoint, args.getString("mailbox_pin").orEmpty(), username,
                checkNotNull(args.getString("mailbox_password")), user.name, "", false)
        }
        val session = checkNotNull(Mailbox.readSession(user.id))
        Mailbox.sync(context, session)
        val dao = Mailbox.db.mailbox()
        val samples = args.getString("mailbox_samples")?.toIntOrNull() ?: 12
        when (mode) {
            "send" -> {
                assertEquals(1, Mailbox.enqueue(context, session, "MESSAGE", "Synthetic handset message.", capture = false))
                assertEquals(1, Mailbox.enqueue(context, session, "SOS", "Synthetic handset SOS.", capture = false))
                Mailbox.sync(context, session)
                assertEquals(2, dao.observeOutbox(session.scope).first().count { it.acceptedAt != null })
            }
            "receive" -> {
                val alerts = dao.observeInbox(session.scope).first()
                assertEquals(setOf("MESSAGE", "SOS"), alerts.map { it.kind }.toSet())
                assertEquals(2, alerts.size)
                alerts.forEach { Mailbox.acknowledge(session, it) }
            }
            "verify" -> {
                val sent = dao.observeOutbox(session.scope).first()
                assertEquals(2, sent.size)
                assertTrue(sent.all { it.acceptedAt != null && it.receivedAt != null && it.acknowledgedAt != null })
            }
            "send_samples" -> {
                val instrumentation = InstrumentationRegistry.getInstrumentation()
                instrumentation.runOnMainSync {
                    Store.currentUser = user
                    Mailbox.activate(user.id)
                    Assistant.startSos(context)
                    assertTrue(Assistant.sosCountdown > 0)
                    Assistant.cancelSos()
                    assertEquals(0, Assistant.sosCountdown)
                }
                try {
                    delay(5_100)
                    assertTrue("A cancelled countdown must not queue a message.", dao.observeOutbox(session.scope).first().isEmpty())
                } finally {
                    instrumentation.runOnMainSync { Store.currentUser = null; Mailbox.activate(null) }
                }
                repeat(samples) { index ->
                    val kind = if (index % 2 == 0) "SOS" else "MESSAGE"
                    assertEquals(1, Mailbox.enqueue(context, session, kind, "Synthetic timing sample ${index + 1}.", capture = false))
                    Mailbox.sync(context, session)
                    delay(600)
                }
                assertEquals(samples, dao.observeOutbox(session.scope).first().count { it.acceptedAt != null })
            }
            "watch_samples" -> {
                for (attempt in 0 until 36) {
                    Mailbox.sync(context, session)
                    val alerts = dao.observeInbox(session.scope).first()
                    if (alerts.size >= samples) {
                        assertEquals(samples, alerts.size)
                        alerts.forEach { Mailbox.acknowledge(session, it) }
                        return@runBlocking
                    }
                    delay(2_000)
                }
                error("Not all healthy-network timing samples arrived.")
            }
            "watch_background" -> watchBackground(context, user, session)
            "logout" -> Mailbox.signOut(context, session)
            else -> error("Unknown mailbox fixture stage.")
        }
    }

    private suspend fun watchBackground(context: Context, user: User, session: MailboxSession) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val notifications = context.getSystemService(NotificationManager::class.java)
        assertTrue("Pilot notifications are disabled on this device.", notifications.areNotificationsEnabled())
        val activity = instrumentation.startActivitySync(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ) as MainActivity
        val previousUser = Store.currentUser
        val previousSetupDone = ProfilePrefs.setupDone
        val ready = File(context.cacheDir, "guardian-lifecycle-ready-${session.username}")
        try {
            instrumentation.runOnMainSync {
                ProfilePrefs.setupDone = true
                Store.currentUser = user
                Mailbox.activate(user.id)
                assertTrue("Guardian sync service could not start.", GuardianSyncService.start(activity))
            }
            val automation = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
            val labels = listOf("Refresh mailbox", "Sign out of mailbox", "One-use invitation code")
            val exposed = mutableSetOf<String>()
            repeat(10) {
                automation.rootInActiveWindow?.let { root ->
                    val find = ArrayDeque<android.view.accessibility.AccessibilityNodeInfo>()
                    find.add(root)
                    while (find.isNotEmpty()) {
                        val node = find.removeFirst()
                        if (node.isVisibleToUser && node.packageName?.toString() == context.packageName) {
                            for (label in labels) {
                                if (listOf(node.text, node.contentDescription, node.hintText).any {
                                        it?.toString() == label
                                    }) exposed.add(label)
                            }
                        }
                        for (index in 0 until node.childCount) node.getChild(index)?.let(find::add)
                    }
                }
                if (exposed.size < labels.size) delay(200)
            }
            println("Guardian accessibility labels observed: ${exposed.joinToString().ifEmpty { "none" }}")
            android.os.ParcelFileDescriptor.AutoCloseInputStream(
                automation.executeShellCommand("input keyevent KEYCODE_HOME")
            ).use { it.readBytes() }
            awaitCondition("Activity stayed in the foreground.") {
                var background = false
                instrumentation.runOnMainSync { background = activity.lifecycle.currentState == Lifecycle.State.CREATED }
                background
            }
            awaitCondition("The Guardian foreground-service notification is missing.") {
                notifications.activeNotifications.any { it.id == 42 }
            }
            ready.writeText("ready")
            awaitCondition("The background inbox did not post the synthetic message notification.") {
                val rows = Mailbox.db.mailbox().observeInbox(session.scope).first()
                rows.any { row ->
                    row.kind == "MESSAGE" && !row.needsReceipt && notifications.activeNotifications.any {
                        it.id == (row.id + row.link).hashCode() && it.notification.channelId == "online_guardian" &&
                            it.notification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString() ==
                            "Open the Guardian inbox to view the alert."
                    }
                }
            }
        } finally {
            ready.delete()
            val rows = Mailbox.db.mailbox().observeInbox(session.scope).first()
            rows.forEach { notifications.cancel((it.id + it.link).hashCode()) }
            instrumentation.runOnMainSync {
                GuardianSyncService.stop(context)
                Store.currentUser = previousUser
                ProfilePrefs.setupDone = previousSetupDone
                Mailbox.activate(previousUser?.id)
                activity.finish()
            }
        }
    }

    private suspend fun awaitCondition(message: String, check: suspend () -> Boolean) {
        repeat(56) {
            if (check()) return
            delay(250)
        }
        error(message)
    }
}
