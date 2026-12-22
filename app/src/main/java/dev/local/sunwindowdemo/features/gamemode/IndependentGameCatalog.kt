package dev.local.sunwindowdemo

import android.content.*
import android.net.Uri
import android.os.Handler
import dev.local.sunwindowdemo.contracts.GameCatalog
import dev.local.sunwindowdemo.core.HostSnapshot
import dev.local.sunwindowdemo.feature.runtime.GameSelections
import dev.local.sunwindowdemo.foundation.CoalescedRead
import dev.local.sunwindowdemo.features.gamemode.GameModeStore
import java.util.concurrent.Executor

internal object GameSettings {
    // Read the old barrage-only cache once when upgrading offline, without re-enabling the panel.
    fun selected(context: Context, read: HostSnapshot.Result): Set<String>? {
        val snapshot = read.config() ?: HostSnapshot.open(context, "gamemode").cached()
        return snapshot?.getStringArrayList("apps")?.filterNotNullTo(HashSet())
    }
}

/** Fallback only when the game panel host could not start. Uses the consumer's existing worker. */
internal class IndependentGameCatalog(
    private val context: Context, private val main: Handler, private val worker: Executor,
    private val selections: GameSelections = GameSelections()
) : GameCatalog by selections, AutoCloseable {
    constructor(context: Context, main: Handler, worker: Executor) : this(context, main, worker, GameSelections())
    private var closed = false
    private val reads = CoalescedRead(::readSettings)
    private val reload = Runnable { load() }
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            if (sentFromUid == runCatching { c.packageManager.getPackageUid(dev.local.sunwindowdemo.core.ModuleIdentity.CURRENT.packageName(), 0) }.getOrNull()) load()
        }
    }
    init {
        context.registerReceiver(receiver, IntentFilter(GameModeStore.CHANGED), null, main, Context.RECEIVER_EXPORTED)
        var started = false
        try { load(); started = true } finally { if (!started) close() }
    }
    private fun load() {
        if (closed) return
        main.removeCallbacks(reload)
        reads.request()
    }
    private fun readSettings(ticket: CoalescedRead.Ticket) {
        worker.execute { try {
            val snapshot = HostSnapshot.open(context, "game_mode")
            val read = snapshot.read { context.contentResolver.call(Uri.parse("content://${GameModeStore.AUTHORITY}"), "read", null, null) }
            val packages = GameSettings.selected(context, read)
            val delay = snapshot.retryDelay(3000)
            main.post {
                if (!ticket.finish()) return@post
                if (!read.live()) main.postDelayed(reload, delay)
                selections.publish(packages)
            }
        } catch (unavailable: RuntimeException) {
            main.post { if (ticket.finish()) main.postDelayed(reload, 5000) }
        } }
    }
    override fun close() {
        if (closed) return
        closed = true
        reads.close()
        main.removeCallbacks(reload)
        runCatching { context.unregisterReceiver(receiver) }
    }
}
