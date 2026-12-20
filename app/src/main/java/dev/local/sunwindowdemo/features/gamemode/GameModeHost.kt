package dev.local.sunwindowdemo

import android.content.*
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.*
import android.widget.FrameLayout
import dev.local.sunwindowdemo.features.gamemode.GameModePolicy
import dev.local.sunwindowdemo.features.gamemode.GameModeStore
import dev.local.sunwindowdemo.feature.runtime.GameCornerGeometry
import dev.local.sunwindowdemo.feature.runtime.CompanionRuntime
import dev.local.sunwindowdemo.feature.runtime.HandleLayout
import dev.local.sunwindowdemo.feature.runtime.HandleSwipe
import dev.local.sunwindowdemo.foundation.CoalescedRead
import dev.local.sunwindowdemo.features.gamemode.GameHandleGeometry
import java.util.concurrent.Executors

/** Only this small edge target excludes Back; the rest of the display remains native. */
internal fun gameModeHandle(context: Context, right: Boolean, open: () -> Unit): View {
    fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()
    val frame = FrameLayout(context)
    val bar = object : View(context) {
        private val shape = GradientDrawable().apply { cornerRadius = dp(3).toFloat() }
        init {
            background = shape
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            updateColor(resources.configuration)
        }
        private fun updateColor(config: android.content.res.Configuration) {
            val dark = config.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK == android.content.res.Configuration.UI_MODE_NIGHT_YES
            shape.setColor((PanelViews.handleColor(dark) and 0x00ffffff) or 0xb8000000.toInt())
        }
        override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
            super.onConfigurationChanged(newConfig)
            updateColor(newConfig)
        }
    }
    frame.addView(bar, FrameLayout.LayoutParams(dp(GameHandleGeometry.BAR_WIDTH_DP), dp(GameHandleGeometry.BAR_HEIGHT_DP), Gravity.CENTER_VERTICAL or if (right) Gravity.RIGHT else Gravity.LEFT))
    frame.addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
        view.systemGestureExclusionRects = listOf(Rect(0, 0, view.width, view.height))
    }
    frame.contentDescription = "游戏助手"
    frame.setOnClickListener { open() }
    val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    val threshold = maxOf(slop, dp(18).toFloat())
    val touch = HandleSwipe.Direct(right, slop, threshold)
    frame.setOnTouchListener { view, event ->
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> touch.down(event.rawX, event.rawY, event.pointerCount == 1)
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> touch.cancel()
            MotionEvent.ACTION_MOVE -> if (touch.move(event.rawX, event.rawY, event.pointerCount == 1)) open()
            MotionEvent.ACTION_UP -> if (touch.click(event.rawX, event.rawY)) view.performClick()
        }
        true
    }
    return frame
}

/** Native property animation; cancellation must never run a stale window-removal callback. */
internal fun gamePanelSlide(view: View, right: Boolean, entering: Boolean, distance: Int,
    initial: Float = view.translationX, position: (Float) -> Unit = { view.translationX = it },
    finished: () -> Unit): android.animation.ValueAnimator {
    val offscreen = distance.toFloat() * if (right) 1 else -1
    val start = if (entering) offscreen else initial
    val end = if (entering) 0f else offscreen
    if (entering) position(start)
    return android.animation.ValueAnimator.ofFloat(start, end).apply {
        duration = if (entering) 240L else 180L
        interpolator = android.view.animation.PathInterpolator(.2f, 0f, 0f, 1f)
        addUpdateListener { position(it.animatedValue as Float) }
        addListener(object : android.animation.AnimatorListenerAdapter() {
            private var cancelled = false
            override fun onAnimationCancel(animation: android.animation.Animator) { cancelled = true }
            override fun onAnimationEnd(animation: android.animation.Animator) { if (!cancelled) finished() }
        })
    }
}

/** Game eligibility and shortcut content are independent. All windows belong to SystemUI main. */
class GameModeHost(private val context: Context, private val launch: (String) -> Unit, private val quick: (String) -> Unit) : AutoCloseable {
    private val selections = dev.local.sunwindowdemo.feature.runtime.GameSelections()
    val games: dev.local.sunwindowdemo.contracts.GameCatalog get() = selections
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val wm = context.getSystemService(WindowManager::class.java)
    private val prefs = context.getSharedPreferences("game_mode_host", Context.MODE_PRIVATE)
    private val cornerOverlay = GameCornerOverlay(context)
    private var config = Bundle()
    private var foreground = ""
    private var actualForeground = ""
    private var cornerConfigLive = false
    private val settingsReads = CoalescedRead(::readSettings)
    private var cornerProtected = intArrayOf()
    private var cornerExclusions = intArrayOf()
    private var cornerWidth = 0
    private var cornerHeight = 0
    private var sentDisabled = false
    private val cornerHeartbeat = object : Runnable {
        override fun run() {
            if (closed) return
            publishCorners()
            if (cornerWidth > 0) main.postDelayed(this, 1000)
        }
    }
    fun protectedRects(rectangles: IntArray) {
        if (closed || rectangles.size % 4 != 0 || cornerProtected.contentEquals(rectangles)) return
        cornerProtected = rectangles.clone()
        publishCorners()
    }
    fun blocksCorner(x: Float, y: Float): Boolean = GameCornerGeometry.inside(x, y, cornerWidth, cornerHeight,
        config.getFloat("corner_radius_percent", GameCornerGeometry.DEFAULT_PERCENT.toFloat())) && !protectedCorner(x, y)
    private fun protectedCorner(x: Float, y: Float): Boolean = cornerExclusions.indices.step(4).any {
        x >= cornerExclusions[it] && y >= cornerExclusions[it + 1] && x < cornerExclusions[it + 2] && y < cornerExclusions[it + 3]
    }
    private fun publishCorners(gameActive: Boolean? = null) {
        val enabled = !closed && cornerConfigLive && config.getBoolean("corner_rejection") &&
            foreground == actualForeground && !expanded && !collapsing && (gameActive ?: gaming())
        if (!enabled && sentDisabled) return
        sentDisabled = false
        val wasActive = cornerWidth > 0
        val bounds = if (enabled) wm.currentWindowMetrics.bounds else null
        cornerWidth = bounds?.width() ?: 0
        cornerHeight = bounds?.height() ?: 0
        if (cornerWidth > 0 && !wasActive) main.postDelayed(cornerHeartbeat, 1000)
        if (!enabled) main.removeCallbacks(cornerHeartbeat)
        val protected = if (enabled && config.getBoolean("panel", true)) {
            // The game's own non-focusable assistant handle must remain usable at the edge.
            val p = params()
            val left = if ((p.gravity and Gravity.HORIZONTAL_GRAVITY_MASK) == Gravity.RIGHT) cornerWidth - p.x - p.width else p.x
            cornerProtected + intArrayOf(left, p.y, left + p.width, p.y + p.height)
        } else cornerProtected
        cornerExclusions = protected
        cornerOverlay.update(cornerWidth, cornerHeight,
            config.getFloat("corner_radius_percent", GameCornerGeometry.DEFAULT_PERCENT.toFloat()), protected,
            enabled && config.getBoolean("corner_show_regions"))
        context.sendBroadcast(Intent(GameModeStore.CORNER_REGIONS).setPackage("android")
            .putExtra("width", cornerWidth).putExtra("height", cornerHeight)
            .putExtra("percent", config.getFloat("corner_radius_percent", GameCornerGeometry.DEFAULT_PERCENT.toFloat()))
            .putExtra("protected", protected).putExtra("package", if (enabled) foreground else ""), null,
            android.app.BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle())
        sentDisabled = !enabled
    }
    private var fullscreen = false
    private var blocked = true
    private var closed = false
    private var expanded = false
    private var apps = emptyList<AppCatalog.App>()
    private var catalog = emptyList<AppCatalog.App>()
    private var actions = emptyList<QuickActionCatalog.Action>()
    private var overlay: View? = null
    private var panelAnimator: android.animation.ValueAnimator? = null
    private var collapsing = false
    private var overlayLayout: WindowManager.LayoutParams? = null
    private val handleSwipe = GameHandleSwipe()
    @Volatile private var handleSwipeArea: GameHandleSwipe.Area? = null
    private var restingX = 0
    private var panelOffset = 0f
    private var geometry: GameHandleGeometry? = null
    private val iconsReloaded = Runnable { main.post { if (!closed) load() } }
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (i.action == Intent.ACTION_SCREEN_OFF) { blocked = true; hide(); publishCorners(); return }
            if (sentFromUid == runCatching { context.packageManager.getApplicationInfo(dev.local.sunwindowdemo.core.ModuleIdentity.CURRENT.packageName(), 0).uid }.getOrNull()) load()
        }
    }
    private val retry = Runnable { load() }
    init {
        var started = false
        try {
            context.registerReceiver(receiver, IntentFilter(GameModeStore.CHANGED).apply { addAction(Intent.ACTION_SCREEN_OFF) }, null, main, Context.RECEIVER_EXPORTED)
            dev.local.sunwindowdemo.features.iconlayers.IconAssets.onReload(iconsReloaded)
            restoreLegacyBrightness()
            load()
            started = true
        } finally {
            if (!started) close()
        }
    }
    private fun load() {
        if (closed) return
        main.removeCallbacks(retry)
        cornerConfigLive = false; publishCorners()
        settingsReads.request()
    }
    private fun readSettings(ticket: CoalescedRead.Ticket) {
        worker.execute {
            try { readOnWorker(ticket) }
            catch (unavailable: RuntimeException) {
                main.post { if (ticket.finish()) main.postDelayed(retry, 5000) }
            }
        }
    }
    private fun readOnWorker(ticket: CoalescedRead.Ticket) {
        val snapshot = dev.local.sunwindowdemo.core.HostSnapshot.open(context, "game_mode")
        val read = snapshot.read { context.contentResolver.call(Uri.parse("content://${GameModeStore.AUTHORITY}"), "read", null, null) }
        if (read.report()) android.util.Log.w("NativeComplements", "GAMEMODE_SETTINGS ${read.summary()}")
        val next = read.config() ?: Bundle()
        val games = GameSettings.selected(context, read)
        val delay = snapshot.retryDelay(3000)
        val chosen = next.getStringArrayList("quick_apps").orEmpty()
        val catalog = if (!next.getBoolean("enabled") || !next.getBoolean("panel", true)) emptyList()
            else runCatching { AppCatalog.load(context, ticket::current) }.getOrDefault(emptyList())
        val selected = chosen.mapNotNull { pkg -> catalog.firstOrNull { it.pkg == pkg } }
        val shortcuts = next.getStringArrayList("quick").orEmpty().mapNotNull { QuickActionCatalog.find(it) }
        main.post {
            if (!ticket.finish()) return@post
            config = next; cornerConfigLive = read.live(); apps = selected; this.catalog = catalog; actions = shortcuts
            if (!read.live()) main.postDelayed(retry, delay)
            selections.publish(games)
            hide(); apply()
        }
    }
    fun environment(pkg: String?, fullscreen: Boolean, blocked: Boolean, actualForeground: String? = null) {
        val nextForeground = pkg.orEmpty()
        val nextActual = actualForeground.orEmpty()
        if (foreground != nextForeground || this.actualForeground != nextActual) handleSwipeArea = null
        foreground = nextForeground; this.fullscreen = fullscreen; this.blocked = blocked
        this.actualForeground = nextActual
        apply()
    }
    private fun gaming(): Boolean {
        val enabled = !closed && !blocked && config.getBoolean("enabled")
        val selected = games.selectionOf(foreground) == dev.local.sunwindowdemo.contracts.GameCatalog.Selection.SELECTED
        if (!CompanionRuntime.gameCandidate(enabled, selected, fullscreen)) return false
        return GameModePolicy.gaming(enabled, selected, fullscreen,
            context.getSystemService(android.os.PowerManager::class.java).isInteractive,
            context.getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked)
    }

    private fun apply() {
        if (closed) return
        restoreLegacyBrightness()
        val active = gaming()
        publishCorners(active)
        if (!active || !config.getBoolean("panel", true)) { hide(); return }
        val model = GameHandleGeometry.read(context)
        if (geometry != model) { hide(); geometry = model }
        val right = GameModeStore.handleSide(config, model.landscape) == GameModeStore.SIDE_RIGHT
        if (!expanded && model.bounds(right, GameModeStore.handlePosition(config, model.landscape)).isEmpty) { hide(); return }
        if (overlay == null) show() else updateHandleSwipeArea(model)
    }

    fun handleSwipeInput(event: MotionEvent, claim: Runnable): Int {
        val area = handleSwipeArea
        val result = handleSwipe.event(event, area)
        if (result != GameHandleSwipe.CLAIM) return result
        if (handleSwipeArea !== area) {
            handleSwipe.claimFailed()
            return GameHandleSwipe.OBSERVE
        }
        try {
            claim.run()
        } catch (failed: RuntimeException) {
            handleSwipe.claimFailed()
            android.util.Log.w("NativeComplements", "GAMEMODE_SWIPE_CLAIM_FAILED", failed)
            return GameHandleSwipe.OBSERVE
        }
        main.post { if (handleSwipeArea === area) toggle() }
        return GameHandleSwipe.CONSUME
    }

    private fun updateHandleSwipeArea(model: GameHandleGeometry) {
        val layout = overlayLayout
        val next = if (layout != null && !expanded && foreground == actualForeground) {
            val right = (layout.gravity and Gravity.HORIZONTAL_GRAVITY_MASK) == Gravity.RIGHT
            val left = if (right) model.width - layout.x - layout.width else layout.x
            val handle = Rect(left, layout.y, left + layout.width, layout.y + layout.height)
            val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
            GameHandleSwipe.Area(handle, model.swipeBounds(handle), right, slop, maxOf(slop, dp(18).toFloat()))
        } else null
        if (next != handleSwipeArea) handleSwipeArea = next
    }
    /** Only release a previous test version's journal; never acquire a new brightness hold. */
    private fun restoreLegacyBrightness() {
        if (!prefs.getBoolean("brightness_hold", false)) return
        if (runCatching { Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE,
                Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC) }.getOrDefault(false))
            prefs.edit().putBoolean("brightness_hold", false).commit()
    }
    private fun WindowManager.LayoutParams.onRight() = (gravity and Gravity.HORIZONTAL_GRAVITY_MASK) == Gravity.RIGHT
    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()
    private fun toggle() {
        if (closed || collapsing || !gaming()) return
        val current = overlay
        if (expanded && current != null && android.animation.ValueAnimator.areAnimatorsEnabled()) {
            collapsing = true
            current.findViewWithTag<GameQuickView>("game-quick-page")?.suspendControls()
            panelAnimator?.cancel()
            val layout = requireNotNull(overlayLayout)
            panelAnimator = gamePanelSlide(current, layout.onRight(), false, layout.width + restingX,
                initial = panelOffset, position = { offset -> movePanel(current, offset) }) {
                if (overlay === current && !closed) { hide(); apply() }
            }.also { it.start() }
        } else {
            expanded = !expanded
            publishCorners()
            removeOverlay()
            show()
        }
    }
    private fun show() {
        try { attachOverlay() }
        catch (failed: RuntimeException) {
            hide()
            android.util.Log.w("NativeComplements", "GAMEMODE_OVERLAY_UNAVAILABLE", failed)
        }
    }
    private fun attachOverlay() {
        val root: View
        val layout = params()
        val right = layout.onRight()
        if (expanded) {
            root = gameModePanel(context, apps, catalog, actions, layout.width, layout.height, PanelViews.blurred(context),
                { pkg -> if (!collapsing && gaming() && catalog.any { it.pkg == pkg }) { hide(); launch(pkg) } },
                { id -> if (!closed && !collapsing && gaming() && actions.any { it.id() == id }) {
                    if (id !in GameQuickState.TOGGLE_IDS) hide()
                    quick(id)
                } }, right = right)
            root.setOnTouchListener { _, event -> if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) { toggle(); true } else false }
        } else {
            root = gameModeHandle(context, right) { toggle() }
        }
        restingX = layout.x
        val animate = expanded && android.animation.ValueAnimator.areAnimatorsEnabled()
        val distance = layout.width + restingX
        panelOffset = if (animate) distance.toFloat() * if (right) 1 else -1 else 0f
        if (animate) layout.x = -layout.width
        // Move the window itself: root translation would clip the card inside its final bounds.
        if (expanded) layout.flags = layout.flags or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        wm.addView(root, layout); overlay = root; overlayLayout = layout
        if (!expanded) updateHandleSwipeArea(GameHandleGeometry.read(context))
        if (animate) {
            panelAnimator = gamePanelSlide(root, right, true, distance,
                position = { offset -> movePanel(root, offset) }) {
                if (overlay === root) panelAnimator = null
            }.also { it.start() }
        }
    }
    /** Landscape keeps the menu geometry; portrait uses the same short-side height, centered safely. */
    internal fun expandedBounds(metrics: WindowMetrics = wm.currentWindowMetrics): Rect {
        val bounds = metrics.bounds
        val menu = PanelViews.size(context, metrics)
        val landscape = bounds.width() > bounds.height()
        val types = WindowInsets.Type.displayCutout() or if (landscape) 0 else WindowInsets.Type.systemBars()
        val safe = metrics.windowInsets.getInsetsIgnoringVisibility(types)
        val area = HandleLayout.Box(safe.left, safe.top, bounds.width() - safe.right, bounds.height() - safe.bottom)
        val panel = HandleLayout.panel(bounds.width(), bounds.height(), context.resources.displayMetrics.density,
            area, GameModeStore.handleSide(config, landscape) == GameModeStore.SIDE_RIGHT, menu.width(), menu.height(), menu.top())
        return Rect(panel.left, panel.top, panel.right, panel.bottom)
    }
    internal fun params(): WindowManager.LayoutParams {
        val metrics = wm.currentWindowMetrics
        val bounds = metrics.bounds
        val landscape = bounds.width() > bounds.height()
        val right = GameModeStore.handleSide(config, landscape) == GameModeStore.SIDE_RIGHT
        val target = if (expanded) expandedBounds(metrics) else
            GameHandleGeometry.read(context, metrics).bounds(right, GameModeStore.handlePosition(config, landscape))
        @Suppress("WrongConstant")
        val p = WindowManager.LayoutParams(target.width(), target.height(), SystemUiOverlay.TYPE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH, PixelFormat.TRANSLUCENT)
        p.gravity = Gravity.TOP or if (right) Gravity.RIGHT else Gravity.LEFT
        p.x = if (right) bounds.width() - target.right else target.left
        p.y = target.top
        p.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        p.setFitInsetsTypes(0); p.title = "NativeComplements-game-mode"; p.windowAnimations = 0
        SystemUiOverlay.trust(p)
        return p
    }
    private fun movePanel(root: View, offset: Float) {
        if (overlay !== root) return
        val layout = overlayLayout ?: return
        panelOffset = offset
        layout.x = restingX + kotlin.math.round(offset * if (layout.onRight()) -1 else 1).toInt()
        runCatching { wm.updateViewLayout(root, layout) }.onFailure { hide() }
    }
    private fun removeOverlay() {
        handleSwipeArea = null
        panelAnimator?.cancel(); panelAnimator = null; collapsing = false
        overlay?.let {
            it.findViewWithTag<GameQuickView>("game-quick-page")?.suspendControls()
            runCatching { wm.removeViewImmediate(it) }
        }
        overlay = null; overlayLayout = null; panelOffset = 0f
    }
    private fun hide() { removeOverlay(); expanded = false }
    override fun close() {
        if (closed) return
        closed = true
        settingsReads.close()
        runCatching { hide() }
        runCatching { publishCorners() }
        runCatching { restoreLegacyBrightness() }
        dev.local.sunwindowdemo.features.iconlayers.IconAssets.removeOnReload(iconsReloaded)
        runCatching { context.unregisterReceiver(receiver) }
        main.removeCallbacksAndMessages(null); worker.shutdownNow()
    }
}
