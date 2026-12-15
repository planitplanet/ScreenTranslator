package com.example.screentranslator

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.drawable.GradientDrawable
import android.view.MotionEvent
import android.widget.TextView
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.DisplayMetrics
import android.os.SystemClock
import android.view.Choreographer
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.math.abs

/**
 * Accessibility service that:
 *  1. takes a screenshot whenever the screen changes (AccessibilityService.takeScreenshot),
 *  2. finds text in the active language packs and translates it (on-device OCR + translation),
 *  3. paints the translation on top of the original text in an accessibility overlay window.
 *
 * Controls are a notification: it is there while translation is active, its buttons cycle through
 * look presets and pack presets, and swiping it away stops translation.
 */
class TranslatorService : AccessibilityService(), SharedPreferences.OnSharedPreferenceChangeListener {

    companion object {
        private const val CHANGE_THRESHOLD = 3f
        private const val SETTLE_MS = 250L
        private const val REPEAT_MS = 500L
        @Volatile var running = false
        private const val CHANNEL = "controls_low"
        private const val A_TRANSLATE = "com.example.screentranslator.TRANSLATE"
        private const val A_LOOK = "com.example.screentranslator.NEXT_LOOK"
        private const val A_PACK = "com.example.screentranslator.NEXT_PACK"
        private const val A_DISMISS = "com.example.screentranslator.DISMISSED"
        private const val UPDATE_EVERY_MS = 12L * 60 * 60 * 1000
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val mutex = Mutex()
    private lateinit var wm: WindowManager
    private lateinit var prefs: SharedPreferences
    private var pipeline: TranslationPipeline? = null
    private var overlay: OverlayView? = null

    private var screenW = 0
    private var screenH = 0

    private var mode = 0          // 0 on touch, 1 repeating, 2 per screenshot (button)
    private var repeatJob: Job? = null
    private var button: TextView? = null
    private var lastMask: BooleanArray? = null
    private var enabled = true
    private var liveBusy = false
    private var dirty = false
    private var liveJob: Job? = null
    private var lastSig: ByteArray? = null
    private var gen = 0          // bumped whenever the overlay is cleared
    private var retries = 0

    // Keeping up with scrolling: boxes slide by the reported scroll distance, on display frame ticks.
    private var motionFps = 10
    private var hz = 60
    private var pendX = 0f
    private var pendY = 0f
    private var frameN = 0
    private var lastScrollAt = 0L
    private var frameQueued = false
    private val frameCb = Choreographer.FrameCallback {
        frameQueued = false
        val step = maxOf(1, hz / maxOf(1, motionFps))
        if (++frameN >= step) {
            frameN = 0
            if (pendX != 0f || pendY != 0f) { overlay?.shiftBy(pendX, pendY); pendX = 0f; pendY = 0f }
        }
        if (SystemClock.uptimeMillis() - lastScrollAt < 250) queueFrame()
    }

    private fun queueFrame() {
        if (!frameQueued) { frameQueued = true; Choreographer.getInstance().postFrameCallback(frameCb) }
    }

    // ---------------------------------------------------------------- lifecycle

    override fun onServiceConnected() {
        super.onServiceConnected()
        running = true
        AppLog.init(this)
        AppLog.i("service", "connected")
        wm = getSystemService(WindowManager::class.java)
        prefs = Prefs.sp(this)
        pipeline = TranslationPipeline(prefs.getString(Prefs.TARGET, "en") ?: "en") { toast(it) }
        mode = Prefs.mode(prefs)
        enabled = prefs.getBoolean(Prefs.ENABLED, true)
        readScreenSize()
        motionFps = prefs.getInt(Prefs.MOTION_FPS, 10)
        AppLog.i("motion", "refresh=${hz}Hz fps=$motionFps")
        addOverlay()
        registerReceivers()
        reloadPacks()
        prefs.registerOnSharedPreferenceChangeListener(this)
        if (enabled) postNotification()
        if (enabled) applyMode()
        scope.launch { // periodic self-update check
            delay(30_000)
            while (true) {
                if (Updater.enabled && prefs.getBoolean(Prefs.AUTO_UPDATE, true)) {
                    runCatching { Updater.checkAndInstall(this@TranslatorService) }
                }
                delay(UPDATE_EVERY_MS)
            }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (!enabled || event == null || event.packageName == packageName) return
        if (!active()) return
        // A finger lifted: the page has probably settled, so check it (cheap if nothing changed).
        if (event.eventType == AccessibilityEvent.TYPE_TOUCH_INTERACTION_END) {
            if (mode == 0) onChange()
            return
        }
        if (event.eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED) {
            lastScrollAt = SystemClock.uptimeMillis()
            val dx = event.scrollDeltaX
            val dy = event.scrollDeltaY
            if (motionFps > 0 && overlay?.hasContent == true && (dx != 0 || dy != 0)) {
                pendX -= dx; pendY -= dy   // content moves opposite to the scroll position
                queueFrame()
                if (mode == 0) onChange()  // one real re-read once it stops
                return
            }
        }
        // The page changed under the old translations: drop them now instead of leaving them floating.
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
            event.eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED
        ) {
            if (overlay?.hasContent == true) {
                AppLog.i("overlay", "cleared by event ${AccessibilityEvent.eventTypeToString(event.eventType)} from ${event.packageName}")
                clearOverlay()
            }
        }
        if (mode == 0) onChange() // repeating mode has its own timer; per-screenshot waits for the button
    }

    override fun onInterrupt() {}

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (overlay == null) return
        readScreenSize()
        overlay?.let {
            it.clear()
            wm.updateViewLayout(it, overlayParams())
        }
        lastSig = null
        onChange()
    }

    override fun onSharedPreferenceChanged(sp: SharedPreferences, key: String?) {
        when (key) {
            Prefs.TARGET -> {
                pipeline?.target = sp.getString(Prefs.TARGET, "en") ?: "en"
                clearOverlay()
                onChange()
                postNotification()
            }
            Prefs.MODE -> {
                mode = Prefs.mode(sp)
                postNotification()
                applyMode()
            }
            Prefs.ENABLED -> {
                enabled = sp.getBoolean(Prefs.ENABLED, true)
                if (enabled) {
                    postNotification()
                    applyMode()
                } else {
                    stopTranslating()
                }
            }
            Prefs.ACTIVE_PACKS, Prefs.SCRIPTS_REV -> {
                clearOverlay()
                reloadPacks()
                postNotification()
            }
            Prefs.CUR_LOOK, Prefs.DOWNLOADED -> postNotification()
            Prefs.BTN_X, Prefs.BTN_Y, Prefs.LIVE -> {}
            Prefs.MOTION_FPS -> motionFps = sp.getInt(Prefs.MOTION_FPS, 10)
            Prefs.AUTO_UPDATE, Prefs.THEME, Prefs.FIRST_RUN_DONE, Prefs.PRESETS -> {}
            else -> overlay?.setStyle(Prefs.style(this)) // a look setting changed
        }
    }

    override fun onDestroy() {
        if (::prefs.isInitialized) prefs.unregisterOnSharedPreferenceChangeListener(this)
        running = false
        removeButton()
        AppLog.i("service", "destroyed")
        scope.cancel()
        runCatching { overlay?.let { wm.removeView(it) } }
        runCatching { unregisterReceiver(receiver) }
        runCatching { unregisterReceiver(screenReceiver) }
        runCatching { getSystemService(NotificationManager::class.java).cancel(1) }
        pipeline?.close()
        super.onDestroy()
    }

    // ---------------------------------------------------------------- state helpers

    /** True only while translation is on, the screen is on and it's unlocked. */
    private fun active(): Boolean =
        enabled &&
            getSystemService(PowerManager::class.java).isInteractive &&
            !getSystemService(KeyguardManager::class.java).isKeyguardLocked

    private fun clearOverlay() {
        gen++
        overlay?.clear()
        lastSig = null
    }

    private fun stopTranslating() {
        liveJob?.cancel()
        repeatJob?.cancel()
        removeButton()
        dirty = false
        clearOverlay()
        runCatching { getSystemService(NotificationManager::class.java).cancel(1) }
    }

    private fun reloadPacks() {
        pipeline?.active = Prefs.activePacks(this)
        scope.launch {
            pipeline?.refreshScripts(this@TranslatorService)
            lastSig = null
            onChange()
        }
    }

    private fun readScreenSize() {
        val display = getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
        val m = DisplayMetrics()
        @Suppress("DEPRECATION") display.getRealMetrics(m)
        screenW = m.widthPixels
        screenH = m.heightPixels
        hz = Math.round(display.refreshRate).coerceAtLeast(30)
    }

    // ---------------------------------------------------------------- capture

    private suspend fun screenshot(): Bitmap? {
        repeat(3) {
            val bmp = suspendCancellableCoroutine<Bitmap?> { cont ->
                takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
                    override fun onSuccess(result: ScreenshotResult) {
                        val hw = Bitmap.wrapHardwareBuffer(result.hardwareBuffer, result.colorSpace)
                        val soft = hw?.copy(Bitmap.Config.ARGB_8888, false)
                        hw?.recycle()
                        result.hardwareBuffer.close()
                        cont.resume(soft)
                    }

                    override fun onFailure(errorCode: Int) {
                        cont.resume(null)
                    }
                })
            }
            if (bmp != null) return bmp
            delay(400) // screenshots are rate limited
        }
        return null
    }

    // ---------------------------------------------------------------- translate

    /** Starts what the current mode needs: a repeat timer, the floating button, or nothing until a touch. */
    private fun applyMode() {
        liveJob?.cancel()
        repeatJob?.cancel()
        if (!enabled || !::wm.isInitialized) { removeButton(); return }
        if (mode == 2) { if (active()) showButton() else removeButton() } else removeButton()
        when (mode) {
            0 -> if (active()) onChange()
            1 -> repeatJob = scope.launch {
                while (enabled && mode == 1 && active()) {
                    onChange()
                    delay(REPEAT_MS)
                }
            }
        }
        AppLog.i("mode", "mode=$mode")
    }

    /** Run at most one pass at a time; if the screen kept changing, run once more. */
    private fun onChange() {
        if (mode == 2 || !enabled) return
        if (liveBusy) {
            dirty = true
            return
        }
        liveBusy = true
        liveJob = scope.launch {
            try {
                do {
                    dirty = false
                    delay(SETTLE_MS)
                    tick()
                } while (dirty && mode != 2 && enabled)
            } finally {
                liveBusy = false
            }
        }
    }

    private suspend fun tick() = mutex.withLock {
        if (!active()) return@withLock
        // Still scrolling: wait until it stops before reading the screen.
        if (SystemClock.uptimeMillis() - lastScrollAt < SETTLE_MS) { dirty = true; return@withLock }
        val raw = screenshot() ?: run {
            if (retries++ < 2) { AppLog.i("scan", "screenshot failed, retrying"); dirty = true }
            return@withLock
        }
        retries = 0
        val sig = Sig.of(raw)
        val last = lastSig
        // Compare only what isn't under our own bars, so no second screenshot is needed.
        if (last != null && Sig.diff(sig, last, lastMask) < CHANGE_THRESHOLD) { raw.recycle(); return@withLock }
        // No overlay on screen: this screenshot is already clean. Otherwise take a clean one.
        cycle(manual = false, shot = if (overlay?.hasContent == true) null else raw)
    }

    private suspend fun translateNow() = mutex.withLock { cycle(manual = true, shot = null) }

    /** Screenshot with our overlay and button hidden, so OCR never reads translated text. */
    private suspend fun captureClean(): Bitmap? {
        val ov = overlay
        val hide = ov?.hasContent == true || button != null
        if (!hide) return screenshot()
        ov?.visibility = View.INVISIBLE
        button?.visibility = View.INVISIBLE
        return try {
            delay(60)
            screenshot()
        } finally {
            ov?.visibility = View.VISIBLE
            button?.visibility = View.VISIBLE
        }
    }

    private suspend fun cycle(manual: Boolean, shot: Bitmap?) {
        val p = pipeline ?: return
        if (!active()) return
        val startGen = gen
        val t0 = System.currentTimeMillis()
        try {
            val clean = shot ?: captureClean()
            if (clean == null) {
                if (manual) toast("Couldn't capture the screen")
                return
            }
            val sx = screenW.toFloat() / clean.width
            val sy = screenH.toFloat() / clean.height
            val top = resources.getIdentifier("status_bar_height", "dimen", "android")
                .let { if (it > 0) resources.getDimensionPixelSize(it) else 0 }
            val bottom = resources.getIdentifier("navigation_bar_height", "dimen", "android")
                .let { if (it > 0) resources.getDimensionPixelSize(it) else 0 }
            var firstMs = -1L
            val blocks = p.process(clean, top, bottom, (20 * resources.displayMetrics.density).toInt()) { boxes ->
                // Bars first: they appear as soon as text is found, the words follow.
                if (gen == startGen && active()) {
                    overlay?.setBlocks(boxes, sx, sy, Prefs.style(this))
                    firstMs = System.currentTimeMillis() - t0
                }
            }
            if (!active()) return // screen went off while we were working: draw nothing
            if (gen != startGen) { // something cleared the overlay meanwhile: scan again
                lastSig = null
                dirty = true
                return
            }
            overlay?.setBlocks(blocks, sx, sy, Prefs.style(this))
            AppLog.i("scan", "blocks=${blocks.size} bars=${firstMs}ms total=${System.currentTimeMillis() - t0}ms mode=$mode${if (manual) " manual" else ""}")
            if (manual && blocks.isEmpty()) toast("Nothing in your active packs found")
            // Remember how the clean screen looked (and where our bars sit) to detect later changes.
            lastSig = Sig.of(clean)
            lastMask = Sig.maskOf(blocks, clean.width, clean.height)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLog.err("scan", e)
            toast("Translation failed: ${e.message}")
        }
    }

    // ---------------------------------------------------------------- floating button (per-screenshot mode)

    private fun showButton() {
        if (button != null) return
        val d = resources.displayMetrics.density
        val size = (52 * d).toInt()
        val lp = WindowManager.LayoutParams(
            size, size, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = prefs.getInt(Prefs.BTN_X, screenW - size - (16 * d).toInt())
            y = prefs.getInt(Prefs.BTN_Y, screenH / 2)
        }
        val v = TextView(this).apply {
            text = "文"
            textSize = 20f
            gravity = Gravity.CENTER
            setTextColor(0xFFFFFFFF.toInt())
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xE64F8CFF.toInt()) }
            contentDescription = "Translate this screen"
        }
        v.setOnTouchListener(object : View.OnTouchListener {
            var sx = 0f; var sy = 0f; var ox = 0; var oy = 0; var moved = false
            override fun onTouch(view: View, e: MotionEvent): Boolean {
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { sx = e.rawX; sy = e.rawY; ox = lp.x; oy = lp.y; moved = false }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = e.rawX - sx; val dy = e.rawY - sy
                        if (abs(dx) > 8 * d || abs(dy) > 8 * d) moved = true
                        if (moved) {
                            lp.x = (ox + dx).toInt().coerceIn(0, screenW - size)
                            lp.y = (oy + dy).toInt().coerceIn(0, screenH - size)
                            runCatching { wm.updateViewLayout(view, lp) }
                        }
                    }
                    MotionEvent.ACTION_UP ->
                        if (moved) prefs.edit().putInt(Prefs.BTN_X, lp.x).putInt(Prefs.BTN_Y, lp.y).apply()
                        else scope.launch { translateNow() }
                }
                return true
            }
        })
        button = v
        runCatching { wm.addView(v, lp) }
    }

    private fun removeButton() {
        runCatching { button?.let { wm.removeView(it) } }
        button = null
    }

    // ---------------------------------------------------------------- overlay window

    private fun overlayParams() = WindowManager.LayoutParams(
        screenW, screenH,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
    }

    private fun addOverlay() {
        val v = OverlayView(this)
        overlay = v
        wm.addView(v, overlayParams())
    }

    // ---------------------------------------------------------------- notification

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.action) {
                A_TRANSLATE -> scope.launch { translateNow() }
                A_LOOK -> nextLook()
                A_PACK -> nextPack()
                // Swiping the notification away switches translation off.
                A_DISMISS -> if (prefs.getBoolean(Prefs.ENABLED, true)) prefs.edit().putBoolean(Prefs.ENABLED, false).apply()
            }
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    liveJob?.cancel()
                    repeatJob?.cancel()
                    removeButton()
                    dirty = false
                    clearOverlay()
                }
                Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> if (active()) applyMode()
            }
        }
    }

    private fun registerReceivers() {
        ContextCompat.registerReceiver(
            this, receiver,
            IntentFilter().apply { addAction(A_TRANSLATE); addAction(A_LOOK); addAction(A_PACK); addAction(A_DISMISS) },
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        ContextCompat.registerReceiver(
            this, screenReceiver,
            IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_USER_PRESENT)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        val nm = getSystemService(NotificationManager::class.java)
        nm.deleteNotificationChannel("controls")      // older channels
        nm.deleteNotificationChannel("controls_min")
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Translator controls", NotificationManager.IMPORTANCE_LOW))
    }

    private fun broadcast(a: String) =
        PendingIntent.getBroadcast(this, a.hashCode(), Intent(a).setPackage(packageName), PendingIntent.FLAG_IMMUTABLE)

    private fun packNames(): String {
        val langs = Prefs.activePacks(this).sorted()
        if (langs.isEmpty()) return "no pack"
        return langs.joinToString(" + ") { Locale.forLanguageTag(it).getDisplayName(Locale.ENGLISH) }
    }

    private fun postNotification() {
        if (!enabled) return
        val lookName = (prefs.getString(Prefs.CUR_LOOK, "") ?: "").ifEmpty { "Default" }
        val packName = packNames()
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val b = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle("Translating: ${packNames()}")
            .setContentText(listOf("On touch", "Repeating", "Per screenshot")[mode.coerceIn(0, 2)] + " · swipe away to stop")
            .setOngoing(false)               // swipe it away to stop translating
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .setDeleteIntent(broadcast(A_DISMISS))
            .addAction(0, "Look: $lookName ▸", broadcast(A_LOOK))
            .addAction(0, "Pack: $packName ▸", broadcast(A_PACK))
        if (mode == 2) b.addAction(0, "Translate", broadcast(A_TRANSLATE))
        getSystemService(NotificationManager::class.java).notify(1, b.build())
    }

    private fun nextLook() {
        val list = Prefs.presets(this)
        if (list.isEmpty()) {
            toast("No look presets yet. Save one in the app.")
            return
        }
        val cur = prefs.getString(Prefs.CUR_LOOK, "") ?: ""
        val i = list.indexOfFirst { it.getString("name") == cur }
        Prefs.applyPreset(this, list[(i + 1) % list.size])
    }

    private fun nextPack() {
        val list = Prefs.packChoices(this)
        if (list.isEmpty()) {
            toast("No languages downloaded yet. Open the app and add one.")
            return
        }
        val cur = Prefs.activePacks(this).firstOrNull()
        val i = list.indexOf(cur)
        Prefs.selectPack(this, list[(i + 1) % list.size])
    }

    private fun toast(msg: String) {
        Handler(Looper.getMainLooper()).post { Toast.makeText(applicationContext, msg, Toast.LENGTH_SHORT).show() }
    }
}

/** Tiny grayscale thumbnail used to tell whether the screen changed. */
private object Sig {
    private const val W = 24
    private const val H = 40

    fun of(b: Bitmap): ByteArray {
        val s = Bitmap.createScaledBitmap(b, W, H, true)
        val px = IntArray(W * H)
        s.getPixels(px, 0, W, 0, 0, W, H)
        return ByteArray(W * H) { i ->
            val c = px[i]
            ((((c shr 16) and 255) * 3 + ((c shr 8) and 255) * 6 + (c and 255)) / 10).toByte()
        }
    }

    /** Mean difference, ignoring grid cells under our own bars ([mask] true = skip). */
    fun diff(a: ByteArray, b: ByteArray, mask: BooleanArray?): Float {
        var sum = 0L
        var n = 0
        for (i in a.indices) {
            if (mask != null && mask[i]) continue
            sum += abs((a[i].toInt() and 255) - (b[i].toInt() and 255))
            n++
        }
        return if (n == 0) 0f else sum.toFloat() / n
    }

    /** Grid cells that any translated block touches. */
    fun maskOf(blocks: List<TBlock>, bw: Int, bh: Int): BooleanArray {
        val m = BooleanArray(W * H)
        for (b in blocks) {
            val x0 = (b.rect.left * W / bw).coerceIn(0, W - 1)
            val x1 = (b.rect.right * W / bw).coerceIn(0, W - 1)
            val y0 = (b.rect.top * H / bh).coerceIn(0, H - 1)
            val y1 = (b.rect.bottom * H / bh).coerceIn(0, H - 1)
            for (y in y0..y1) for (x in x0..x1) m[y * W + x] = true
        }
        return m
    }
}
