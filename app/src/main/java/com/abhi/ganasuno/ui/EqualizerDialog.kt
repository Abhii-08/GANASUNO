@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.abhi.ganasuno.ui

import android.app.Activity
import android.media.audiofx.Equalizer
import android.widget.ScrollView
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import com.abhi.ganasuno.player.PlayerHub
import com.abhi.ganasuno.data.LibraryStore
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/** Hardware-dependent Android EQ; band count is provided by the device, not simulated. */
object EqualizerDialog {
    private var eq: Equalizer?=null
    private var sessionId=0
    fun release(){runCatching{eq?.release()};eq=null;sessionId=0}
    fun apply(){val id=PlayerHub.player?.audioSessionId?:return;if(id<=0)return;if(eq==null||sessionId!=id){release();runCatching{eq=Equalizer(0,id);sessionId=id}};eq?.let{e->runCatching{for(i in 0 until e.numberOfBands.toInt())e.setBandLevel(i.toShort(),LibraryStore.option("eq_$i").coerceIn(e.bandLevelRange[0].toInt(),e.bandLevelRange[1].toInt()).toShort());e.enabled=LibraryStore.option("eq_enabled")==1}}}
    fun show(activity: Activity, openSystemPanel: () -> Unit) {
        apply()
        val device = eq
        if (device == null) {
            MaterialAlertDialogBuilder(activity).setTitle("Device equalizer")
                .setMessage("Device equalizer unavailable. Start a song to open a playback session.")
                .setNeutralButton("Android audio effects") { _, _ -> openSystemPanel() }
                .setPositiveButton("Close", null).show()
            return
        }
        val panel = AudioControlStyle.panel(activity)
        val minimum = device.bandLevelRange[0].toInt()
        val maximum = device.bandLevelRange[1].toInt()
        val enabled = MaterialSwitch(activity).apply {
            text = "Enable device equalizer"
            isChecked = device.enabled
            minimumHeight = GlassFeatureStyle.dp(activity, 48)
            setOnCheckedChangeListener { _, checked ->
                LibraryStore.option("eq_enabled", if (checked) 1 else 0, true)
                runCatching { device.enabled = checked }
            }
        }
        panel.addView(enabled)

        fun action(title: String, onClick: () -> Unit) {
            panel.addView(MaterialButton(activity).apply {
                text = title
                isAllCaps = false
                setOnClickListener { onClick() }
            })
        }

        val bands = mutableListOf<SeekBar>()
        action("Device EQ presets") {
            val names = Array(device.numberOfPresets.toInt()) { device.getPresetName(it.toShort()) }
            if (names.isEmpty()) {
                Toast.makeText(activity, "No hardware presets", Toast.LENGTH_SHORT).show()
            } else {
                MaterialAlertDialogBuilder(activity).setTitle("Equalizer presets")
                    .setItems(names) { _, preset ->
                        runCatching {
                            device.usePreset(preset.toShort())
                            device.enabled = true
                            enabled.isChecked = true
                            bands.forEachIndexed { index, slider ->
                                val level = device.getBandLevel(index.toShort()).toInt()
                                LibraryStore.option("eq_$index", level, true)
                                slider.progress = level - minimum
                            }
                        }.onFailure { Toast.makeText(activity, "Preset unavailable", Toast.LENGTH_SHORT).show() }
                    }.setNegativeButton("Cancel", null).show()
            }
        }
        action("Flat") {
            bands.forEachIndexed { index, slider ->
                val level = 0.coerceIn(minimum, maximum)
                LibraryStore.option("eq_$index", level, true)
                runCatching { device.setBandLevel(index.toShort(), level.toShort()) }
                slider.progress = level - minimum
            }
        }
        action("Android audio effects", openSystemPanel)

        repeat(device.numberOfBands.toInt()) { index ->
            val band = index.toShort()
            val hz = device.getCenterFreq(band) / 1000
            val label = TextView(activity)
            fun render(level: Int) { label.text = "$hz Hz · ${level / 100.0} dB" }
            panel.addView(label)
            val slider = SeekBar(activity).apply {
                AudioControlStyle.slider(this)
                max = maximum - minimum
                progress = device.getBandLevel(band).toInt() - minimum
                contentDescription = "$hz Hz equalizer band"
                render(progress + minimum)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                        val level = progress + minimum
                        render(level)
                        if (fromUser) {
                            LibraryStore.option("eq_$index", level, true)
                            runCatching { device.setBandLevel(band, level.toShort()) }
                        }
                    }

                    override fun onStartTrackingTouch(bar: SeekBar?) = Unit
                    override fun onStopTrackingTouch(bar: SeekBar?) = Unit
                })
            }
            bands.add(slider)
            panel.addView(slider)
        }
        MaterialAlertDialogBuilder(activity).setBackground(GlassFeatureStyle.dialog(activity))
            .setTitle("Device equalizer")
            .setView(ScrollView(activity).apply { addView(panel) })
            .setPositiveButton("Close", null).show()
    }

}
