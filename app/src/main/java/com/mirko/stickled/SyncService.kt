package com.mirko.stickled

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Parcel
import android.os.SystemClock
import android.provider.Settings
import android.widget.Toast
import java.io.FileOutputStream
import java.io.IOException

/** Captures the screen at a tiny size and drives the Odin joystick LEDs (sysfs) with the left/right average colour. */
class SyncService : Service() {

    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var thread: HandlerThread? = null
    private val viaService = mutableSetOf<String>()
    private val thor = Build.MANUFACTURER.lowercase().contains("ayn") && Build.MODEL.lowercase().contains("thor")
    private val pServer: IBinder? by lazy {
        runCatching {
            val sm = Class.forName("android.os.ServiceManager")
            sm.getDeclaredMethod("getService", String::class.java).invoke(sm, "PServerBinder") as? IBinder
        }.getOrNull()
    }
    private var level = 1f
    private val prefs by lazy { SyncOptions.preferences(this) }
    private lateinit var options: SyncOptions
    private var optionsListener: SharedPreferences.OnSharedPreferenceChangeListener? = null
    private var lastLeft: Int? = null
    private var lastRight: Int? = null
    private var lastFrame = 0L
    private var sampledLeft: Int? = null
    private var sampledRight: Int? = null
    private var left = 0
    private var right = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (running || intent == null) return START_NOT_STICKY
        val data = intent.getParcelableExtra<Intent>(EXTRA_DATA)
        if (data == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        startForeground(1, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        running = true
        options = SyncOptions.read(prefs)

        // Same brightness the user chose in the Odin settings (0..1).
        level = Settings.System.getString(contentResolver, KEY_LEVEL)?.toFloatOrNull()
            ?.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 1f
        // The right stick is optional: some consoles (Retroid Pocket Mini) only have the left LED.
        write(RIGHT, "enable", "1")
        if (!write(LEFT, "enable", "1")) {
            Toast.makeText(this, "Impossibile controllare i LED su questo dispositivo", Toast.LENGTH_LONG).show()
            stopSelf()
            return START_NOT_STICKY
        }

        val t = HandlerThread("stickled").also { it.start(); thread = it }
        val handler = Handler(t.looper)
        val mgr = getSystemService(MediaProjectionManager::class.java)
        val p = mgr.getMediaProjection(intent.getIntExtra(EXTRA_CODE, 0), data)
        if (p == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        projection = p
        p.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() = stopSelf()
        }, handler)

        val dm = resources.displayMetrics
        val w = 96
        val h = (w * dm.heightPixels / dm.widthPixels).coerceAtLeast(2)
        val r = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
        reader = r
        display = p.createVirtualDisplay(
            "stickled", w, h, dm.densityDpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            r.surface, null, handler,
        )
        optionsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            handler.post { updateOptions() }
        }.also(prefs::registerOnSharedPreferenceChangeListener)
        r.setOnImageAvailableListener({ onFrame(it) }, handler)
        return START_NOT_STICKY
    }

    @Synchronized
    private fun onFrame(r: ImageReader) {
        if (reader !== r) return
        val img = r.acquireLatestImage() ?: return
        try {
            val now = SystemClock.uptimeMillis()
            if (now - lastFrame < FRAME_MS) return
            lastFrame = now
            val plane = img.planes[0]
            val buf = plane.buffer
            val w = img.width
            val h = img.height
            val half = w / 2
            val sum = LongArray(8) // per half: r, g, b weighted by colourfulness, then total weight
            for (y in 0 until h) {
                val row = y * plane.rowStride
                for (x in 0 until w) {
                    val i = row + x * 4
                    val r = buf.get(i).toInt() and 0xff
                    val g = buf.get(i + 1).toInt() and 0xff
                    val bl = buf.get(i + 2).toInt() and 0xff
                    // Vivid pixels count far more than grey ones, otherwise every scene averages to mud.
                    val chroma = maxOf(r, g, bl) - minOf(r, g, bl)
                    val wt = 1L + chroma * chroma / 16
                    val o = if (x < half) 0 else 4
                    sum[o] += r * wt
                    sum[o + 1] += g * wt
                    sum[o + 2] += bl * wt
                    sum[o + 3] += wt
                }
            }
            val leftSample = sampleColor(sum, 0)
            val rightSample = sampleColor(sum, 4)
            sampledLeft = leftSample
            sampledRight = rightSample
            // Smooth (EMA) so the LEDs do not flicker between frames.
            left = smooth(left, boost(leftSample))
            right = smooth(right, boost(rightSample))
            render()
        } finally {
            img.close()
        }
    }

    private fun sampleColor(sum: LongArray, offset: Int): Int {
        val weight = sum[offset + 3]
        return Color.rgb(
            (sum[offset] / weight).toInt(),
            (sum[offset + 1] / weight).toInt(),
            (sum[offset + 2] / weight).toInt(),
        )
    }

    @Synchronized
    private fun updateOptions() {
        if (reader == null) return
        val previous = options
        options = SyncOptions.read(prefs)
        val leftSample = sampledLeft ?: return
        val rightSample = sampledRight ?: return
        if (options.saturation != previous.saturation) {
            left = boost(leftSample)
            right = boost(rightSample)
        }
        render()
    }

    private fun render() {
        val (leftColor, rightColor) = when {
            options.sameColor -> {
                val average = Color.rgb(
                    (Color.red(left) + Color.red(right)) / 2,
                    (Color.green(left) + Color.green(right)) / 2,
                    (Color.blue(left) + Color.blue(right)) / 2,
                )
                average to average
            }
            options.swap -> right to left
            else -> left to right
        }
        val leftOutput = scale(leftColor, level * options.leftBrightness)
        val rightOutput = scale(rightColor, level * options.rightBrightness)
        if (leftOutput != lastLeft) {
            setColor(LEFT, leftOutput)
            lastLeft = leftOutput
        }
        if (rightOutput != lastRight) {
            setColor(RIGHT, rightOutput)
            lastRight = rightOutput
        }
    }

    private fun scale(color: Int, brightness: Float): Int = Color.rgb(
        (Color.red(color) * brightness).toInt(),
        (Color.green(color) * brightness).toInt(),
        (Color.blue(color) * brightness).toInt(),
    )

    /** The LED driver takes "mode-R:G:B" (mode 1 = static). */
    private fun setColor(side: String, color: Int) {
        val r = Color.red(color)
        val g = Color.green(color)
        val b = Color.blue(color)
        write(side, "brightness", "1-$r:$g:$b")
        // AYN Thor has two LED zones per stick.
        if (thor) write(side, "brightness", "2-$r:$g:$b")
    }

    /** Direct sysfs write; if the file is not writable for apps, fall back to the system PServerBinder service. */
    private fun write(side: String, node: String, value: String): Boolean {
        val path = "/sys/class/$side/led/$node"
        if (side !in viaService) {
            try {
                FileOutputStream(path).use { it.write(value.toByteArray()) }
                return true
            } catch (e: IOException) {
                viaService += side
            }
        }
        return runAsSystem("echo $value > $path")
    }

    /** Same call the AYN/Retroid firmware exposes to its own apps: PServerBinder runs a shell command with system rights. */
    private fun runAsSystem(command: String): Boolean {
        val binder = pServer ?: return false
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeStringArray(arrayOf(command, "1"))
            binder.transact(0, data, reply, IBinder.FLAG_ONEWAY)
            true
        } catch (e: Exception) {
            false
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    /** Apply the chosen saturation and lift the brightness for the LEDs. */
    private fun boost(color: Int): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(color, hsv)
        hsv[1] = (hsv[1] * options.saturation).coerceAtMost(1f)
        hsv[2] = Math.sqrt(hsv[2].toDouble()).toFloat()
        return Color.HSVToColor(hsv)
    }

    private fun smooth(old: Int, new: Int): Int {
        fun mix(shift: Int) = ((((old shr shift) and 0xff) + ((new shr shift) and 0xff) * 2) / 3) shl shift
        return mix(16) or mix(8) or mix(0)
    }

    private fun notification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("sync", "StickLed", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, "sync")
            .setContentTitle("StickLed attivo")
            .setContentText("I LED seguono i colori dello schermo")
            .setSmallIcon(android.R.drawable.presence_online)
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }

    /** Put back what the Odin settings app has saved: colours, on/off, same as the settings screen would. */
    private fun restore() {
        val on = Settings.System.getString(contentResolver, KEY_ENABLED)?.split(",") ?: listOf("1", "1")
        val colors = Settings.System.getString(contentResolver, KEY_COLORS)?.split(",") ?: return
        listOf(LEFT, RIGHT).forEachIndexed { i, side ->
            val c = runCatching { Color.parseColor(colors[i]) }.getOrNull() ?: return@forEachIndexed
            write(side, "enable", on.getOrElse(i) { "1" })
            setColor(side, scale(c, level))
        }
    }

    @Synchronized
    override fun onDestroy() {
        if (running) {
            optionsListener?.let(prefs::unregisterOnSharedPreferenceChangeListener)
            display?.release()
            reader?.close()
            reader = null
            projection?.stop()
            thread?.quit()
            restore()
        }
        running = false
        super.onDestroy()
    }

    companion object {
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"
        const val KEY_COLORS = "joystick_led_light_picker_color"
        const val KEY_ENABLED = "joystick_light_enabled"
        const val KEY_LEVEL = "led_light_brightness_percent"
        const val LEFT = "sn3112l"
        const val RIGHT = "sn3112r"
        // ponytail: ~20 updates/s. Raise if the LEDs look jerky.
        private const val FRAME_MS = 50L

        @Volatile
        var running = false
    }
}
