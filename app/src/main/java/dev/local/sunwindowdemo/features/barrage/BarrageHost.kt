package dev.local.sunwindowdemo

import android.app.*
import android.content.*
import android.graphics.PixelFormat
import android.net.Uri
import android.os.*
import android.service.notification.StatusBarNotification
import android.view.*
import androidx.core.app.NotificationCompat
import dev.local.sunwindowdemo.features.barrage.BarrageStore
import dev.local.sunwindowdemo.features.barrage.BarrageState
import dev.local.sunwindowdemo.features.barrage.BarrageState.Delivery
import dev.local.sunwindowdemo.features.iconlayers.IconAssets
import dev.local.sunwindowdemo.contracts.GameCatalog
import dev.local.sunwindowdemo.foundation.Operation
import dev.local.sunwindowdemo.foundation.CoalescedRead
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/** Notification display is independent of small-window enablement and has no input monitor. */
class BarrageHost(private val context: Context, source: (Handler, Executor) -> Catalog): AutoCloseable {
    class Catalog(val games: GameCatalog, val release: Operation)
    companion object {
        private val summaryPrefix = Regex("^[（(\\[【][0-9一二三四五六七八九十百千零〇两]+\\s*条(?:新)?消息[）)\\]】]\\s*")

        internal data class Content(val sender: String, val text: String, val messageTime: Long)

        internal fun content(notification: Notification, app: String): Content {
            val extras = notification.extras
            val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
            val conversation = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()?.trim().orEmpty()
            val latest = runCatching { NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification) }
                .getOrNull()?.messages?.lastOrNull { !it.text.isNullOrBlank() }
            val lines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
                ?.lastOrNull { !it.isNullOrBlank() }
            val structured = latest?.text ?: lines
            val fallback = extras.getCharSequence(Notification.EXTRA_TEXT)
                ?: extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
            val rawText = (structured ?: fallback)?.toString().orEmpty()
            val text = if (structured == null) rawText.trim().replaceFirst(summaryPrefix, "") else rawText
            val sender = conversation.ifBlank { latest?.person?.name?.toString()?.trim().orEmpty() }
                .ifBlank { title }.ifBlank { app }.take(40)
            return Content(sender, text.replace('\n', ' ').replace('\r', ' ').trim().take(120), latest?.timestamp ?: 0)
        }

        // ScreenshotUI is the native screenshot window, not an arbitrary SystemUI panel.
        // Screenshot focus must not hide/recreate the in-flight line or reset its animation.
        @JvmStatic fun shouldSuspend(systemOverlay: Boolean, overlayTitle: String?, keyboard: Boolean,
                                     menu: Boolean, waiting: Boolean): Boolean =
            BarrageState.shouldSuspend(systemOverlay, overlayTitle, keyboard, menu, waiting)
    }
    private val main=Handler(Looper.getMainLooper())
    private val worker=Executors.newSingleThreadExecutor()
    private val wm=context.getSystemService(WindowManager::class.java)
    private var config=Bundle()
    private var gamePackage=""
    private var foreground=""
    private var fullscreen=false
    private val games: GameCatalog
    private var releaseCatalog = Operation.NONE
    private var selectionWatch = Operation.NONE
    private var blocked=true
    private var closed=false
    private val settingsReads = CoalescedRead(::readSettings)
    private val retry=Runnable { load() }
    private data class Notice(
        val key: String,
        val packageName: String,
        val postTime: Long,
        val app: String,
        val content: Content,
        val delivery: Delivery,
    )
    private class Playing(val notice: Notice, val view: BarrageLyricsView, val expire: Runnable) {
        var saving = false
        var saved = false
    }
    private val pending = ArrayDeque<Notice>()
    private val playing = linkedMapOf<Int, Playing>()
    private val state = BarrageState()
    private val receiver=object: BroadcastReceiver() {
        override fun onReceive(c: Context,i: Intent) {
            if(i.action==Intent.ACTION_SCREEN_OFF)hide()
            else if(i.action==BarrageStore.CHANGED) {
                if(sentFromUid==runCatching {context.packageManager.getApplicationInfo(dev.local.sunwindowdemo.core.ModuleIdentity.CURRENT.packageName(),0).uid}.getOrNull())load()
            }
        }
    }
    init {
        var started=false
        try {
            val catalog = source(main, worker)
            games = catalog.games
            releaseCatalog = catalog.release
            selectionWatch = games.observeChanges {
                if (!closed) {
                    try { if (!eligible()) hide() else drain() }
                    catch (failure: RuntimeException) { android.util.Log.w("NativeComplements","BARRAGE_GAME_UPDATE_UNAVAILABLE") }
                }
            }
            context.registerReceiver(receiver,IntentFilter(BarrageStore.CHANGED).apply {addAction(Intent.ACTION_SCREEN_OFF)},null,main,Context.RECEIVER_EXPORTED)
            load()
            started=true
        } finally {
            if(!started)close()
        }
    }
    private fun load() {
        if(closed)return
        main.removeCallbacks(retry)
        settingsReads.request()
    }
    private fun readSettings(ticket: CoalescedRead.Ticket) {
        worker.execute { try {
            // A stopped module process keeps the last stored snapshot (including enabled); retries back off to 60s.
            val snapshot=dev.local.sunwindowdemo.core.HostSnapshot.open(context,"barrage")
            val read=snapshot.read { context.contentResolver.call(Uri.parse("content://${BarrageStore.AUTHORITY}"),"read",null,null) }
            if(read.report())android.util.Log.w("NativeComplements","BARRAGE_SETTINGS ${read.summary()}")
            val next=read.config()
            val delay=snapshot.retryDelay(3000)
            main.post {
                if(!ticket.finish())return@post
                if(!read.live())main.postDelayed(retry,delay)
                config=next ?: Bundle();if(!eligible())hide() else drain()
            }
        } catch (unavailable: RuntimeException) {
            main.post { if (ticket.finish()) main.postDelayed(retry, 5000) }
        } }
    }
    @JvmOverloads fun environment(gamePkg: String?,fullscreen: Boolean,suspended: Boolean,foregroundPkg: String? = gamePkg) {
        val changed=gamePackage!=gamePkg.orEmpty()||this.fullscreen!=fullscreen
        if(changed)hide()
        gamePackage=gamePkg.orEmpty();foreground=foregroundPkg.orEmpty();this.fullscreen=fullscreen;blocked=suspended
        // Focus may move to a small window without ending the fullscreen game underneath.
        pending.removeAll { it.packageName == foreground }
        playing.filterValues { it.notice.packageName == foreground }.keys.toList().forEach { finish(it, advance = false) }
        if(changed)return
        if(suspended){playing.values.forEach { it.view.pause() };return}
        if(!eligible()){hide();return}
        playing.values.forEach { it.view.resume() }
        drain()
    }
    private fun eligible()=fullscreen&&BarrageState.enabled(closed,blocked,config.getBoolean("enabled"),
        games.selectionOf(gamePackage) == GameCatalog.Selection.SELECTED)&&
        context.getSystemService(PowerManager::class.java).isInteractive&&!context.getSystemService(KeyguardManager::class.java).isKeyguardLocked
    private fun admissible(sbn: StatusBarNotification): Boolean {
        val n=sbn.notification
        return n.fullScreenIntent == null && sbn.packageName != gamePackage && sbn.packageName != foreground &&
            n.extras.getInt(Notification.EXTRA_PROGRESS_MAX) <= 0 &&
            n.extras.getInt(Notification.EXTRA_PROGRESS) <= 0 &&
            !n.extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE) &&
            BarrageState.admissible(sbn.user==Process.myUserHandle(),n.flags and Notification.FLAG_GROUP_SUMMARY!=0,
                n.flags and Notification.FLAG_ONGOING_EVENT!=0,n.visibility==Notification.VISIBILITY_SECRET,n.category)
    }
    fun notification(sbn: StatusBarNotification): Boolean {
        if(!eligible() || !admissible(sbn))return false
        val n=sbn.notification
        val appLabel=runCatching {context.packageManager.getApplicationLabel(context.packageManager.getApplicationInfo(sbn.packageName,0)).toString()}
            .getOrDefault(sbn.packageName)
        val content = content(n, appLabel)
        if(content.sender.isBlank()&&content.text.isBlank())return false
        val delivery = Delivery(content.sender, content.text, content.messageTime.takeIf { it > 0 } ?: sbn.postTime)
        // Native heads-up evaluation can precede several listener deliveries for the same key.
        val active = playing.values.firstOrNull { it.notice.key == sbn.key && it.notice.postTime == sbn.postTime && it.notice.delivery == delivery }
        if (active != null) { saveHistory(active); return true }
        if (pending.any { it.key == sbn.key && it.postTime == sbn.postTime && it.delivery == delivery }) return true
        if (state.observe(sbn.key, delivery, sbn.postTime)) {
            return true // An already completed delivery must not regain a heads-up on ranking updates.
        }
        // Barrage replaces only heads-up presentation; the native tray always retains ownership.
        if (!BarrageState.canEnqueue(pending.size)) { state.displayFailed(sbn.key, delivery, sbn.postTime); return false }
        pending.addLast(Notice(sbn.key, sbn.packageName, sbn.postTime, appLabel, content, delivery))
        drain()
        return state.current(sbn.key, delivery, sbn.postTime)
    }

    /** Called only on SystemUI's main-thread heads-up decision; failure leaves the native verdict. */
    fun suppressHeadsUp(sbn: StatusBarNotification): Boolean =
        Looper.myLooper() == Looper.getMainLooper() && notification(sbn)

    private fun drain() {
        val limit = BarrageStore.lineLimit(config.getInt("lines",3))
        while (eligible() && BarrageState.canPlay(pending.size, playing.size, limit)) {
            val lane = BarrageState.lane(playing.keys)
            show(pending.removeFirst(), lane)
        }
    }

    private fun show(notice: Notice, laneIndex: Int) {
        val sender = notice.content.sender
        val message = notice.content.text
        val line=when {
            message.isBlank() -> sender
            sender.isBlank() -> message
            else -> "$sender：$message"
        }
        val icon=runCatching {
            val original=context.packageManager.getApplicationIcon(notice.packageName)
            if(IconAssets.ready()) AppCatalog.icon(context,notice.packageName,original) else original
        }.getOrNull()
        var added: BarrageLyricsView? = null
        try {
            lateinit var lyrics: BarrageLyricsView
            lyrics=BarrageLyricsView(context,line,icon,config.getInt("color",android.graphics.Color.WHITE),
                config.getInt("speed",100),config.getInt("size",18)) {
                main.post { if (playing[laneIndex]?.view === lyrics) finish(laneIndex) }
            }
            val density=context.resources.displayMetrics.density
            val metrics=wm.currentWindowMetrics
            val width=metrics.bounds.width().coerceAtLeast(1)
            val lane=maxOf((30*density).toInt(),(BarrageStore.size(config.getInt("size",18))*context.resources.displayMetrics.scaledDensity+8*density).toInt())
            @Suppress("WrongConstant")
            val p=WindowManager.LayoutParams(width,lane,SystemUiOverlay.TYPE,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,PixelFormat.TRANSLUCENT)
            p.gravity=Gravity.TOP or Gravity.LEFT;p.x=0
            val safe = metrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.displayCutout())
            val topBars = metrics.windowInsets.getInsets(WindowInsets.Type.statusBars()).top
            val top = maxOf((36*density).toInt(), maxOf(safe.top, topBars) + (12*density).toInt())
            val occupied = playing.values.map {
                val layout = it.view.layoutParams as WindowManager.LayoutParams
                layout.y until layout.y + layout.height
            }
            p.y = BarrageState.trackTop(top, metrics.bounds.height() - safe.bottom, lane, (4*density).toInt(), occupied)
            p.layoutInDisplayCutoutMode=WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            p.setFitInsetsTypes(0);p.title="NativeComplements-barrage-$laneIndex";p.windowAnimations=0;SystemUiOverlay.trust(p)
            added = lyrics
            wm.addView(lyrics,p)
            val expire = Runnable { if (playing[laneIndex]?.view === lyrics) finish(laneIndex) }
            val entry = Playing(notice, lyrics, expire)
            playing[laneIndex] = entry
            main.postDelayed(expire,30_000)
            saveHistory(entry)
        } catch(error: Throwable) {
            playing.remove(laneIndex)?.let { main.removeCallbacks(it.expire) }
            added?.let { it.cancel(); runCatching { wm.removeViewImmediate(it) } }
            state.displayFailed(notice.key, notice.delivery, notice.postTime)
            android.util.Log.w("NativeComplements","BARRAGE_UNAVAILABLE",error)
        }
    }

    private fun saveHistory(entry: Playing) {
        if (!BarrageState.canSave(entry.saving, entry.saved)) return
        entry.saving = true
        val notice = entry.notice
        recordHistory(notice) { saved ->
            entry.saving = false
            entry.saved = saved
        }
    }

    private fun recordHistory(notice: Notice,done:(Boolean)->Unit){
        worker.execute {
            val saved=runCatching {
                val extras=Bundle().apply {
                    putLong("time",notice.postTime);putString("package",notice.packageName)
                    putString("app",notice.app);putString("source",notice.content.sender);putString("text",notice.content.text)
                }
                val result=context.contentResolver.call(Uri.parse("content://${BarrageStore.AUTHORITY}"),"addHistory",null,extras)
                result?.getBoolean("saved")==true
            }.getOrDefault(false)
            main.post {done(saved)}
        }
    }
    fun notificationRemoved(removed: StatusBarNotification) {
        pending.removeAll { it.key == removed.key && it.postTime == removed.postTime }
        val lanes = playing.filterValues { it.notice.key == removed.key && it.notice.postTime == removed.postTime }.keys.toList()
        lanes.forEach { finish(it, advance = false) }
        drain()
    }

    private fun finish(lane: Int, advance: Boolean = true) {
        val old = playing.remove(lane) ?: return
        main.removeCallbacks(old.expire)
        old.view.cancel()
        runCatching { wm.removeViewImmediate(old.view) }
        if (advance) drain()
    }

    private fun hide() {
        pending.forEach { state.displayFailed(it.key, it.delivery, it.postTime) }
        pending.clear()
        playing.keys.toList().forEach { finish(it, advance = false) }
    }
    override fun close() {
        if(closed)return
        closed=true
        settingsReads.close()
        runCatching { selectionWatch.close() }
        runCatching { releaseCatalog.close() }
        runCatching { hide() }
        state.clear()
        runCatching { context.unregisterReceiver(receiver) }
        main.removeCallbacksAndMessages(null);worker.shutdownNow()
    }
}
