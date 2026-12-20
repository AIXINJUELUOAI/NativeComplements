package dev.local.sunwindowdemo

import android.app.Notification
import android.app.Person
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.view.WindowManager
import dev.local.sunwindowdemo.features.barrage.BarrageState
import dev.local.sunwindowdemo.features.barrage.BarrageStore
import dev.local.sunwindowdemo.features.gamemode.GameModeStore
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowContentResolver
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.util.ReflectionHelpers
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class BarrageHostTest {
    class Listener : NotificationListenerService()

    private class Provider : ContentProvider() {
        val history = mutableListOf<Bundle>()
        var lines = 3
        var save = true
        var size = 18
        override fun onCreate() = true
        override fun call(method: String, arg: String?, extras: Bundle?): Bundle = when (method) {
            "read" -> Bundle().apply {
                putBoolean("enabled", true)
                putInt("lines",lines)
                putInt("size",size)
            }
            "addHistory" -> {
                history += Bundle(requireNotNull(extras))
                Bundle().apply { putBoolean("saved", save) }
            }
            else -> error(method)
        }
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, order: String?): Cursor? = null
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0
    }

    private lateinit var context: Context
    private lateinit var host: BarrageHost
    private lateinit var listener: Listener
    private lateinit var provider: Provider
    private lateinit var worker: ExecutorService

    @Before fun setup() {
        ShadowChoreographer.setPaused(true)
        context = RuntimeEnvironment.getApplication()
        provider = Provider()
        provider.attachInfo(context, ProviderInfo().apply { authority = BarrageStore.AUTHORITY })
        ShadowContentResolver.registerProviderInternal(BarrageStore.AUTHORITY, provider)
        GameModeStore.prefs(context).edit().clear().putStringSet("apps", setOf("example.game")).commit()
        shadowOf(context.getSystemService(PowerManager::class.java)).setIsInteractive(true)
        shadowOf(context.getSystemService(android.app.KeyguardManager::class.java)).setKeyguardLocked(false)
        listener = Robolectric.buildService(Listener::class.java).create().get()
        host = ProductFeatures.barrage(context, null)
        worker = ReflectionHelpers.getField(host, "worker")
        drain()
        host.environment("example.game", true, false)
    }

    @After fun close() { host.close(); ShadowChoreographer.setPaused(false) }

    @Test fun injectedSelectionControlsLiveBarrageAndSurvivesConsumerRestart() {
        host.close()
        val games = dev.local.sunwindowdemo.feature.runtime.GameSelections()
        repeat(2) {
            host = ProductFeatures.barrage(context, games)
            worker = ReflectionHelpers.getField(host, "worker")
            drain()
            host.environment("example.game", true, false)
            val notice = notification("消息", it + 1L)
            assertFalse(host.suppressHeadsUp(notice))
            games.publish(setOf("example.game"))
            assertTrue(host.suppressHeadsUp(notice))
            games.publish(emptySet())
            assertTrue(entries().isEmpty())
            host.close()
            host.close()
        }
    }

    private fun drain() {
        // Advance a frame to clear addView's traversal barrier before history callbacks.
        repeat(2) {
            worker.submit {}.get(5, TimeUnit.SECONDS)
            shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS)
        }
    }

    private fun entries(): Map<Int, Any> = ReflectionHelpers.getField(host, "playing")
    private fun view(entry: Any): BarrageLyricsView = ReflectionHelpers.getField(entry, "view")
    private fun text(entry: Any): String = ReflectionHelpers.getField(view(entry), "text")
    private fun texts() = entries().values.map(::text)
    private fun finish(lane: Int) {
        ReflectionHelpers.getField<Runnable>(entries().getValue(lane), "expire").run()
    }

    private fun notification(text: String, time: Long, pkg: String = "example.qq", id: Int = 1): StatusBarNotification {
        val n = Notification().apply {
            extras.putString(Notification.EXTRA_TITLE, "QQ")
            extras.putString(Notification.EXTRA_TEXT, text)
        }
        return StatusBarNotification(pkg, pkg, id, null, 12345, 0, 0, n, Process.myUserHandle(), time)
    }

    private fun post(sbn: StatusBarNotification) {
        // The native notification tray keeps one version for a reused key.
        listener.cancelNotification(sbn.key)
        shadowOf(listener).addActiveNotification(sbn)
        host.notification( sbn)
    }

    @Test fun headsUpReplacementRetainsNotificationActionsAndNativeRemovalStillStopsTheLine() {
        val sbn = notification("保留原通知", 100)
        val click = android.app.PendingIntent.getActivity(context, 1, android.content.Intent("example.OPEN"), android.app.PendingIntent.FLAG_IMMUTABLE)
        sbn.notification.contentIntent = click
        sbn.notification.actions = arrayOf(Notification.Action.Builder(0, "回复", click).build())
        shadowOf(listener).addActiveNotification(sbn)
        assertTrue(host.suppressHeadsUp(sbn)) // May run before the listener's queued delivery.
        val original = entries().getValue(0)
        host.notification(sbn); drain()
        assertSame(original, entries().getValue(0))
        assertEquals(1, provider.history.size)
        assertEquals(listOf(sbn.key), listener.activeNotifications.map { it.key })
        assertSame(click, listener.activeNotifications.single().notification.contentIntent)
        assertEquals("回复", listener.activeNotifications.single().notification.actions.single().title)
        host.notificationRemoved(sbn)
        assertTrue(entries().isEmpty())
    }

    @Test fun interleavedHeadsUpAndListenerUpdatesDoNotDuplicatePlayingOrQueuedVersions() {
        val first = notification("第一条", 1)
        val second = notification("第二条", 2)
        assertTrue(host.suppressHeadsUp(first)); assertTrue(host.suppressHeadsUp(second))
        host.notification(first); host.notification(second); drain()
        assertEquals(listOf("QQ：第一条", "QQ：第二条"), texts())
        assertEquals(2, provider.history.size)
        finish(0); finish(1)
        assertTrue(host.suppressHeadsUp(second)) // Ranking updates after animation never re-alert.
        assertTrue(entries().isEmpty())
        post(notification("占满0", 3, "example.zero")); post(notification("占满1", 4, "example.one")); post(notification("占满2", 5, "example.two"))
        val queuedA = notification("队列A", 6)
        val queuedB = notification("队列B", 7)
        assertTrue(host.suppressHeadsUp(queuedA)); assertTrue(host.suppressHeadsUp(queuedB))
        host.notification(queuedA); host.notification(queuedB)
        assertEquals(2, ReflectionHelpers.getField<ArrayDeque<*>>(host, "pending").size)
    }

    @Test fun queueOverflowAndWindowFailureKeepTheNativeHeadsUp() {
        repeat(35) { assertTrue(host.suppressHeadsUp(notification("排队$it", it.toLong(), id = it))) }
        val overflow = notification("超出队列", 40, id = 40)
        assertFalse(host.suppressHeadsUp(overflow))
        finish(0)
        assertTrue(host.suppressHeadsUp(overflow)) // Overflow is not recorded as successfully handled.
        host.close()
        val real = context.getSystemService(WindowManager::class.java)
        val failing = java.lang.reflect.Proxy.newProxyInstance(javaClass.classLoader, arrayOf(WindowManager::class.java)) { _, method, args ->
            if (method.name == "addView") throw IllegalStateException("window unavailable")
            method.invoke(real, *(args ?: emptyArray()))
        } as WindowManager
        val overlay = object : android.content.ContextWrapper(context) {
            override fun getSystemService(name: String): Any? = if (name == Context.WINDOW_SERVICE) failing else super.getSystemService(name)
        }
        host = ProductFeatures.barrage(overlay, null); worker = ReflectionHelpers.getField(host, "worker")
        drain(); host.environment("example.game", true, false)
        assertFalse(host.suppressHeadsUp(notification("显示失败", 50)))
        assertTrue(entries().isEmpty())
    }

    @Test fun headsUpIsNotSuppressedOutsideEligibleGameOrForExcludedNotifications() {
        host.environment("example.game", true, true)
        assertFalse(host.suppressHeadsUp(notification("暂停", 1)))
        host.environment("example.game", false, false)
        assertFalse(host.suppressHeadsUp(notification("非全屏", 2)))
        host.environment("example.game", true, false)
        for (category in listOf(Notification.CATEGORY_CALL, Notification.CATEGORY_ALARM, Notification.CATEGORY_TRANSPORT)) {
            assertFalse(host.suppressHeadsUp(notification("特殊提醒", 3).apply { notification.category = category }))
        }
        assertFalse(host.suppressHeadsUp(notification("全屏提醒", 4).apply {
            notification.fullScreenIntent = android.app.PendingIntent.getActivity(context, 2, android.content.Intent("example.FSI"), android.app.PendingIntent.FLAG_IMMUTABLE)
        }))
        assertFalse(host.suppressHeadsUp(notification("游戏", 4, "example.game")))
        assertFalse(host.suppressHeadsUp(notification("进度", 5).apply { notification.extras.putInt(Notification.EXTRA_PROGRESS_MAX, 100) }))
        assertTrue(entries().isEmpty())
    }

    @Test fun tracksAvoidTheTopCutoutWhileKeepingTheFullHorizontalTravel() {
        host.close()
        val real = context.getSystemService(WindowManager::class.java)
        var bounds = android.graphics.Rect(0, 0, 1200, 2670)
        val insets = android.view.WindowInsets.Builder().setInsetsIgnoringVisibility(
            android.view.WindowInsets.Type.displayCutout() or android.view.WindowInsets.Type.systemBars(),
            android.graphics.Insets.of(120, 90, 60, 80)).build()
        val windows = java.lang.reflect.Proxy.newProxyInstance(javaClass.classLoader, arrayOf(WindowManager::class.java)) { _, method, args ->
            if (method.name == "getCurrentWindowMetrics") android.view.WindowMetrics(bounds, insets)
            else method.invoke(real, *(args ?: emptyArray()))
        } as WindowManager
        val overlayContext = object : android.content.ContextWrapper(context) {
            override fun getSystemService(name: String): Any? = if (name == Context.WINDOW_SERVICE) windows else super.getSystemService(name)
        }
        host = ProductFeatures.barrage(overlayContext, null)
        worker = ReflectionHelpers.getField(host, "worker")
        drain(); host.environment("example.game", true, false)
        for ((index, size) in listOf(1200 to 2670, 2670 to 1200).withIndex()) {
            bounds = android.graphics.Rect(0, 0, size.first, size.second)
            post(notification("不避让挖孔", index.toLong()))
            val p = view(entries().getValue(0)).layoutParams as WindowManager.LayoutParams
            assertEquals(size.first, p.width); assertEquals(0, p.x)
            assertTrue(p.y >= 90 + (12 * context.resources.displayMetrics.density).toInt())
            assertTrue(p.y + p.height <= size.second - 80)
            assertEquals(WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS, p.layoutInDisplayCutoutMode)
            assertEquals(0, p.fitInsetsTypes)
            finish(0)
        }
    }

    @Test fun freshBarrageTracksVaryInHeightWithoutTakingAnOccupiedSlot() {
        val random = kotlin.random.Random(23)
        val occupied = listOf(70 until 100)
        val sampled = List(20) { BarrageState.trackTop(36, 280, 30, 4, occupied, random) }
        assertTrue(sampled.toSet().size > 1)
        assertTrue(sampled.all { it >= 36 && it + 30 <= 280 && (it + 30 <= 70 || it >= 100) })
    }

    @Test fun fullscreenGameAndActualForegroundKeepTheirNativeNotifications() {
        host.environment("example.game", true, false, "example.qq")
        val game = notification("游戏自身", 1, "example.game")
        val foreground = notification("前台自身", 2)
        post(game); post(foreground); drain()
        assertTrue(entries().isEmpty())
        assertTrue(provider.history.isEmpty())
        assertEquals(setOf(game.key, foreground.key), listener.activeNotifications.map { it.key }.toSet())
        post(notification("后台聊天", 3, "example.other")); drain()
        assertEquals(listOf("QQ：后台聊天"), texts())
    }

    @Test fun focusChangeDropsOnlyItsOwnPlayingAndQueuedLinesWithoutCancellingNativeNotifications() {
        val blocked = CountDownLatch(1)
        worker.execute { blocked.await(5, TimeUnit.SECONDS) }
        try {
            post(notification("后台聊天", 1, "example.other"))
            val original = entries().getValue(0)
            post(notification("即将前台", 2))
            post(notification("第三行", 3, "example.third"))
            val queued = notification("前台排队", 4)
            post(queued)
            host.environment("example.game", true, false, "example.qq")
            assertSame(original, entries().getValue(0))
            assertEquals(listOf("QQ：后台聊天", "QQ：第三行"), texts())
            blocked.countDown(); drain()
            assertTrue(listener.activeNotifications.any { it.key == queued.key && it.postTime == 4L })
            finish(0); finish(2)
            assertTrue(entries().isEmpty())
        } finally { blocked.countDown() }
    }

    @Test fun nativeProgressIsSkippedButDefaultProgressExtrasAndChatUpdatesStillDisplay() {
        val progress = listOf(
            notification("下载", 1, "example.download").apply { notification.extras.putInt(Notification.EXTRA_PROGRESS_MAX, 100) },
            notification("上传", 2, "example.upload").apply { notification.extras.putInt(Notification.EXTRA_PROGRESS, 50) },
            notification("安装", 3, "example.install").apply { notification.extras.putBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE, true) },
        )
        progress.forEach(::post); drain()
        assertTrue(entries().isEmpty())
        assertTrue(provider.history.isEmpty())
        assertEquals(progress.map { it.key }.toSet(), listener.activeNotifications.map { it.key }.toSet())
        val chat = notification("聊天", 4).apply {
            notification.extras.putInt(Notification.EXTRA_PROGRESS_MAX, 0)
            notification.extras.putInt(Notification.EXTRA_PROGRESS, 0)
            notification.extras.putBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE, false)
        }
        post(chat); post(notification("聊天更新", 5)); drain()
        assertEquals(listOf("QQ：聊天", "QQ：聊天更新"), texts())
        assertEquals(2, provider.history.size)
    }

    @Test fun progressUpdateWithSameVersionAndTextIsNotCancelledByOlderHistoryCompletion() {
        val blocked = CountDownLatch(1)
        worker.execute { blocked.await(5, TimeUnit.SECONDS) }
        try {
            post(notification("相同正文", 1))
            val progress = notification("相同正文", 1).apply {
                notification.extras.putInt(Notification.EXTRA_PROGRESS_MAX, 100)
            }
            post(progress)
            blocked.countDown(); drain()
            assertTrue(listener.activeNotifications.any { it.key == progress.key })
        } finally { blocked.countDown() }
    }

    @Test fun sameNotificationUpdatesKeepThreeIndependentLinesAndQueueTheFourth() {
        post(notification("测试1", 1))
        val first = entries().getValue(0)
        post(notification("（两条消息）测试2", 2))
        post(notification("测试3", 3))
        post(notification("测试4", 4))
        assertSame(first, entries().getValue(0))
        assertEquals(listOf("QQ：测试1", "QQ：测试2", "QQ：测试3"), texts())
        val positions = entries().values.map { view(it).layoutParams as WindowManager.LayoutParams }.sortedBy { it.y }
        assertTrue(positions[0].y + positions[0].height <= positions[1].y)
        assertTrue(positions[1].y + positions[1].height <= positions[2].y)
        val second = entries().getValue(1)
        finish(0)
        assertEquals("QQ：测试4", text(entries().getValue(0)))
        assertSame(second, entries().getValue(1))
        drain()
        assertEquals(4, provider.history.size)
    }

    @Test fun anotherApplicationDoesNotReplaceTheCurrentLineAndDuplicatesDoNotRestartIt() {
        val first = notification("测试1", 1)
        post(first)
        val original = entries().getValue(0)
        post(notification("另一个应用", 2, "example.other"))
        post(first)
        assertEquals(2, entries().size)
        assertSame(original, entries().getValue(0))
        drain()
        assertEquals(2, provider.history.size)
    }

    @Test fun lineLimitChangesToFiveAndUnlimitedWithoutRemovingCurrentMessages() {
        repeat(7) { post(notification("消息$it",it.toLong())) }
        val first=entries().getValue(0)
        assertEquals(3,entries().size)
        val load=host.javaClass.getDeclaredMethod("load").apply { isAccessible=true }
        provider.lines=5;load.invoke(host);drain()
        assertEquals(5,entries().size)
        assertSame(first,entries().getValue(0))
        provider.lines=0;load.invoke(host);drain()
        repeat(35) { post(notification("无限$it",100L+it)) }
        assertEquals(42,entries().size)
        val screen=context.getSystemService(WindowManager::class.java).currentWindowMetrics.bounds.height()
        entries().values.forEach {
            val p=view(it).layoutParams as WindowManager.LayoutParams
            assertTrue(p.y>=0&&p.y+p.height<=screen)
        }
        provider.lines=3;load.invoke(host);drain()
        assertEquals(42,entries().size)
        assertSame(first,entries().getValue(0))
    }

    @Test fun anOldListenerCancellationDoesNotRemoveANewerVersionWithTheSameKey() {
        val first = notification("测试1", 1)
        post(first)
        drain()
        finish(0)
        val second = notification("测试2", 2)
        post(second)
        val current = entries().getValue(0)
        host.notificationRemoved(first)
        assertSame(current, entries().getValue(0))
        host.notificationRemoved(second)
        assertTrue(entries().isEmpty())
    }

    @Test fun savingAnOlderLineDoesNotCancelTheNewerNotificationThatIsStillQueued() {
        val blocked = CountDownLatch(1)
        worker.execute { blocked.await(5, TimeUnit.SECONDS) }
        try {
            post(notification("测试1", 1))
            post(notification("其他1", 2, "example.one"))
            post(notification("其他2", 3, "example.two"))
            val newest = notification("测试2", 4)
            post(newest)
            blocked.countDown()
            drain()
            assertTrue(listener.activeNotifications.any { it.key == newest.key && it.postTime == newest.postTime })
            assertFalse(texts().contains("QQ：测试2"))
            finish(1)
            drain()
            assertTrue(texts().contains("QQ：测试2"))
            assertTrue(ReflectionHelpers.getField<Boolean>(entries().getValue(1), "saved"))
            assertTrue(listener.activeNotifications.any { it.key == newest.key })
        } finally { blocked.countDown() }
    }

    @Test fun pausedUpdateCannotBeCancelledByOlderHistoryCompletion() {
        val blocked = CountDownLatch(1)
        worker.execute { blocked.await(5, TimeUnit.SECONDS) }
        try {
            post(notification("旧消息", 1))
            host.environment("example.game", true, true)
            val newest = notification("暂停期间的新消息", 2)
            post(newest)
            blocked.countDown(); drain()
            assertTrue(listener.activeNotifications.any { it.key == newest.key && it.postTime == 2L })
        } finally { blocked.countDown() }
    }

    @Test fun largestTextUsesLargerLaneAndNonFullscreenNeverDisplays() {
        provider.size = 32
        host.javaClass.getDeclaredMethod("load").apply { isAccessible = true }.invoke(host)
        drain()
        post(notification("大字号", 1))
        val height = (view(entries().getValue(0)).layoutParams as WindowManager.LayoutParams).height
        assertTrue(height >= 32 * context.resources.displayMetrics.scaledDensity)
        host.environment("example.game", false, false)
        post(notification("非全屏", 2))
        assertTrue(entries().isEmpty())
    }

    @Test fun historyFailureAndSuccessfulRetryBothKeepTheNativeNotification() {
        provider.save=false
        val notice=notification("保存重试",100)
        post(notice);drain()
        val entry=entries().getValue(0)
        assertFalse(ReflectionHelpers.getField<Boolean>(entry,"saved"))
        assertTrue(listener.activeNotifications.any { it.key==notice.key })
        provider.save=true;host.notification(notice);drain()
        assertSame(entry,entries().getValue(0))
        assertTrue(ReflectionHelpers.getField<Boolean>(entry,"saved"))
        assertTrue(listener.activeNotifications.any { it.key==notice.key })
    }

    @Test fun suspensionPausesAllLinesAndResumesTheirExistingViews() {
        repeat(3) { post(notification("测试$it", it.toLong())) }
        val before = entries().mapValues { view(it.value) }
        host.environment("example.game", true, true)
        before.values.forEach { assertEquals(android.view.View.INVISIBLE, it.visibility) }
        host.environment("example.game", true, false)
        before.forEach { (lane, original) ->
            assertSame(original, view(entries().getValue(lane)))
            assertEquals(android.view.View.VISIBLE, original.visibility)
        }
        host.environment("example.other", true, false)
        assertTrue(entries().isEmpty())
    }

    @Test fun structuredNotificationsUseTheLatestMessageAndPreserveLiteralMessageText() {
        val sender = Person.Builder().setName("发件人").build()
        val style = Notification.MessagingStyle(Person.Builder().setName("我").build())
            .addMessage("测试1", 10, sender)
            .addMessage("（两条消息）这是正文", 20, sender)
        val n = Notification.Builder(context, "test").setStyle(style).build()
        val parsed = BarrageHost.content(n, "QQ")
        assertEquals("发件人", parsed.sender)
        assertEquals("（两条消息）这是正文", parsed.text)
        assertEquals(20L, parsed.messageTime)
    }

    @Test fun inboxUsesTheLatestLineAndFallbackSummaryRemovesOnlyTheLeadingCounter() {
        val n = Notification().apply {
            extras.putString(Notification.EXTRA_TITLE, "QQ")
            extras.putString(Notification.EXTRA_TEXT, "（两条消息）测试2")
        }
        assertEquals("测试2", BarrageHost.content(n, "QQ").text)
        n.extras.putCharSequenceArray(Notification.EXTRA_TEXT_LINES, arrayOf("测试1", "测试2"))
        assertEquals("测试2", BarrageHost.content(n, "QQ").text)
        n.extras.remove(Notification.EXTRA_TEXT_LINES)
        n.extras.putString(Notification.EXTRA_TEXT, "正文里的（两条消息）保留")
        assertEquals("正文里的（两条消息）保留", BarrageHost.content(n, "QQ").text)
    }
}
