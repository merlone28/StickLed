package com.mirko.stickled

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView

class MainActivity : Activity() {

    private val prefs by lazy { SyncOptions.preferences(this) }
    private lateinit var button: Button
    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val padding = (24 * resources.displayMetrics.density).toInt()
        status = TextView(this).apply { textSize = 16f; gravity = Gravity.CENTER }
        button = Button(this).apply { setOnClickListener { toggle() } }

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(padding, padding, padding, padding)
            addView(TextView(context).apply {
                text = "StickLed"
                textSize = 28f
                gravity = Gravity.CENTER
            })
            addView(status)
            addView(button)
        }
        val left = content.addSlider(
            "Luminosità stick sinistro", SyncOptions.LEFT_BRIGHTNESS, 100, SyncOptions.DEFAULT_BRIGHTNESS,
        )
        val right = content.addSlider(
            "Luminosità stick destro", SyncOptions.RIGHT_BRIGHTNESS, 100, SyncOptions.DEFAULT_BRIGHTNESS,
        )
        val saturation = content.addSlider(
            "Saturazione", SyncOptions.SATURATION, SyncOptions.MAX_SATURATION, SyncOptions.DEFAULT_SATURATION,
        )
        val swap = Switch(this).apply {
            text = "Inverti sinistra/destra"
            isChecked = prefs.getBoolean(SyncOptions.SWAP, false)
            setOnCheckedChangeListener { _, checked -> prefs.edit().putBoolean(SyncOptions.SWAP, checked).apply() }
        }
        val sameColor = Switch(this).apply {
            text = "Stesso colore sui due stick"
            isChecked = prefs.getBoolean(SyncOptions.SAME_COLOR, false)
            setOnCheckedChangeListener { _, checked ->
                swap.isEnabled = !checked
                prefs.edit().putBoolean(SyncOptions.SAME_COLOR, checked).apply()
            }
        }
        swap.isEnabled = !sameColor.isChecked
        content.addView(sameColor)
        content.addView(swap)
        content.addView(Button(this).apply {
            text = "Ripristina impostazioni"
            setOnClickListener {
                prefs.edit()
                    .remove(SyncOptions.LEFT_BRIGHTNESS)
                    .remove(SyncOptions.RIGHT_BRIGHTNESS)
                    .remove(SyncOptions.SATURATION)
                    .remove(SyncOptions.SAME_COLOR)
                    .remove(SyncOptions.SWAP)
                    .apply()
                left.progress = SyncOptions.DEFAULT_BRIGHTNESS
                right.progress = SyncOptions.DEFAULT_BRIGHTNESS
                saturation.progress = SyncOptions.DEFAULT_SATURATION
                sameColor.isChecked = false
                swap.isChecked = false
            }
        })
        setContentView(ScrollView(this).apply {
            isFillViewport = true
            addView(content)
        })
    }

    private fun LinearLayout.addSlider(title: String, key: String, limit: Int, default: Int): SeekBar {
        val label = TextView(context)
        val slider = SeekBar(context).apply {
            id = View.generateViewId()
            max = limit
            progress = prefs.getInt(key, default)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, value: Int, fromUser: Boolean) {
                    label.text = "$title · $value%"
                    if (fromUser) prefs.edit().putInt(key, value).apply()
                }

                override fun onStartTrackingTouch(bar: SeekBar) = Unit
                override fun onStopTrackingTouch(bar: SeekBar) = Unit
            })
        }
        label.labelFor = slider.id
        label.text = "$title · ${slider.progress}%"
        addView(label)
        addView(slider)
        return slider
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        val on = SyncService.running
        button.text = if (on) "Ferma" else "Avvia"
        status.text = if (on) "Sincronizzazione attiva" else "Sincronizzazione disattivata"
    }

    private fun toggle() {
        if (SyncService.running) {
            stopService(Intent(this, SyncService::class.java))
            button.postDelayed({ refresh() }, 300)
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 0)
        }
        startActivityForResult(getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent(), 1)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode != 1 || resultCode != RESULT_OK || data == null) return
        startForegroundService(
            Intent(this, SyncService::class.java)
                .putExtra(SyncService.EXTRA_CODE, resultCode)
                .putExtra(SyncService.EXTRA_DATA, data),
        )
        button.postDelayed({ refresh() }, 500)
    }
}
