/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.ComponentCallbacks
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.database.ContentObserver
import android.hardware.usb.UsbManager
import android.location.LocationManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings

/**
 * Short system events for the island, all rootless: public broadcasts, settings observers,
 * network callbacks and the audio device callback. Each pops the island open for a moment with
 * an icon and a line of text, and each has its own switch (System events page).
 */
class SystemEvents(private val context: Context, private val onFlash: (IslandEvent) -> Unit) {
    class Def(val id: String, val group: String, val title: String, val summary: String, val glyph: String, val tint: Int, val off: Boolean = false)

    companion object {
        private const val TEAL = 0xFF4FD8C8.toInt()
        private const val GREEN = 0xFF7EE08A.toInt()
        private const val PINK = 0xFFFF9EDB.toInt()
        private const val CYAN = 0xFF5AD8F5.toInt()
        private const val ORANGE = 0xFFFFAA66.toInt()
        private const val GREY = 0xFFD6D6D6.toInt()

        val ALL = listOf(
            Def("unlock", "Device", "Device unlock", "After you unlock your device", Symbols.LOCK_OPEN, TEAL),
            Def("charge_off", "Battery", "Charging stopped", "When you disconnect the charger", Symbols.BOLT, GREEN, off = true),
            Def("low_battery", "Battery", "Low battery warning", "When the battery drops to 5 percent", Symbols.BATTERY_ALERT, 0xFFFF6B5E.toInt()),
            Def("saver_on", "Battery Saver", "Battery Saver enabled", "When Battery Saver turns on", Symbols.ENERGY_SAVINGS_LEAF, GREEN),
            Def("saver_off", "Battery Saver", "Battery Saver disabled", "When Battery Saver turns off", Symbols.ENERGY_SAVINGS_LEAF, GREEN, off = true),
            Def("wifi_on", "Wi-Fi", "Wi-Fi connected", "When a Wi-Fi network connects", Symbols.WIFI, PINK),
            Def("wifi_off", "Wi-Fi", "Wi-Fi disconnected", "When the Wi-Fi network disconnects", Symbols.WIFI_OFF, PINK, off = true),
            Def("hotspot_on", "Hotspot", "Hotspot enabled", "When mobile hotspot turns on", Symbols.WIFI_TETHERING, PINK),
            Def("hotspot_off", "Hotspot", "Hotspot disabled", "When mobile hotspot turns off", Symbols.WIFI_TETHERING_OFF, PINK, off = true),
            Def("vpn_on", "VPN", "VPN enabled", "When a VPN connects", Symbols.VPN_KEY, PINK),
            Def("vpn_off", "VPN", "VPN disabled", "When the VPN disconnects", Symbols.VPN_KEY_OFF, PINK, off = true),
            Def("headphones_on", "Bluetooth", "Headphones connected", "Bluetooth, USB or wired; no extra permission", Symbols.HEADPHONES, CYAN),
            Def("headphones_off", "Bluetooth", "Headphones disconnected", "When they disconnect", Symbols.HEADSET_OFF, CYAN, off = true),
            Def("bt_on", "Bluetooth", "Bluetooth enabled", "When Bluetooth turns on", Symbols.BLUETOOTH, CYAN),
            Def("bt_off", "Bluetooth", "Bluetooth disabled", "When Bluetooth turns off", Symbols.BLUETOOTH_DISABLED, CYAN, off = true),
            Def("airplane_on", "Airplane mode", "Airplane mode turned on", "When Airplane mode turns on", Symbols.AIRPLANEMODE_ACTIVE, CYAN),
            Def("airplane_off", "Airplane mode", "Airplane mode turned off", "When Airplane mode turns off", Symbols.AIRPLANEMODE_INACTIVE, CYAN, off = true),
            Def("location_on", "Location", "Location enabled", "When device location turns on", Symbols.LOCATION_ON, CYAN),
            Def("location_off", "Location", "Location disabled", "When device location turns off", Symbols.LOCATION_OFF, CYAN, off = true),
            Def("sound_mode", "Sound", "Sound mode", "When you switch between sound, vibrate and mute", Symbols.VIBRATION, ORANGE),
            Def("dnd_on", "Sound", "Do not disturb enabled", "When Do not disturb turns on", Symbols.DO_NOT_DISTURB_ON, ORANGE),
            Def("dnd_off", "Sound", "Do not disturb disabled", "When Do not disturb turns off", Symbols.DO_NOT_DISTURB_OFF, ORANGE, off = true),
            Def("auto_brightness", "Display", "Adaptive brightness", "When you turn adaptive brightness on or off", Symbols.BRIGHTNESS_AUTO, ORANGE),
            Def("dark_theme", "Display", "Dark mode", "When you switch between light and dark mode", Symbols.DARK_MODE, ORANGE),
            Def("rotate_on", "Display rotation", "Auto rotate enabled", "When auto rotate turns on", Symbols.SCREEN_ROTATION, GREY),
            Def("rotate_off", "Display rotation", "Auto rotate disabled", "When auto rotate turns off", Symbols.SCREEN_LOCK_ROTATION, GREY, off = true),
            Def("usb_on", "USB device", "USB device connected", "When you connect a USB device or drive", Symbols.USB, GREY),
            Def("usb_off", "USB device", "USB device disconnected", "When you disconnect it", Symbols.USB_OFF, GREY, off = true),
            Def("torch_off", "Flashlight", "Flashlight off", "When the torch turns off (turning on opens the flashlight card)", Symbols.FLASHLIGHT_OFF, 0xFFFFD54F.toInt(), off = true),
        )
        private val byId = ALL.associateBy { it.id }
    }

    private val prefs = Prefs.get(context)
    private val main = Handler(Looper.getMainLooper())
    private val cr = context.contentResolver
    private var startedAt = 0L
    /** Callbacks report what already exists when they're registered; those aren't events. */
    private val settling get() = SystemClock.uptimeMillis() - startedAt < 2000L

    private fun fire(id: String, text: String? = null, title: String? = null, glyph: String? = null, progress: Float = -1f) {
        if (settling) return
        if (!Prefs.master(prefs)) return
        if (!prefs.getBoolean(Prefs.EV_SYS_PREFIX + id, true)) return
        val d = byId[id] ?: return
        onFlash(
            IslandEvent(
                key = "sys_" + d.group,
                kind = IslandEvent.Kind.SYSTEM,
                icon = null,
                tint = d.tint,
                title = title ?: d.title,
                text = text,
                progress = progress,
                shortText = text ?: if (d.off) "Off" else "On",
                glyph = glyph ?: d.glyph,
                off = d.off,
            ),
        )
    }

    /** The torch went off (from anywhere): a short "Flashlight off" pop-up, like the other toggles. */
    fun torchOff() {
        if (!prefs.getBoolean(Prefs.EV_FLASHLIGHT, true)) return
        fire("torch_off", "Off")
    }

    // ---- broadcasts ---------------------------------------------------------------------------
    private var lastBattery = -1
    private var lastRinger = -1
    private var lastLocation: Boolean? = null
    private var lastDnd: Boolean? = null
    private var lastSaver: Boolean? = null
    private var lastHotspot = -1

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val sticky = isInitialStickyBroadcast
            when (i.action) {
                Intent.ACTION_USER_PRESENT -> fire("unlock")
                Intent.ACTION_POWER_DISCONNECTED -> {
                    val level = context.getSystemService(BatteryManager::class.java)
                        .getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).coerceIn(0, 100)
                    fire("charge_off", "$level%", progress = level / 100f)
                }
                Intent.ACTION_BATTERY_CHANGED -> {
                    val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
                    val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) * 100 / scale
                    val plugged = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
                    if (!sticky && lastBattery > 5 && level in 0..5 && !plugged) fire("low_battery", "$level%", progress = level / 100f)
                    lastBattery = level
                }
                PowerManager.ACTION_POWER_SAVE_MODE_CHANGED -> {
                    val on = context.getSystemService(PowerManager::class.java).isPowerSaveMode
                    if (lastSaver != on) fire(if (on) "saver_on" else "saver_off")
                    lastSaver = on
                }
                AudioManager.RINGER_MODE_CHANGED_ACTION -> {
                    val mode = i.getIntExtra(AudioManager.EXTRA_RINGER_MODE, -1)
                    if (!sticky && lastRinger != -1 && mode != lastRinger) {
                        when (mode) {
                            AudioManager.RINGER_MODE_NORMAL -> fire("sound_mode", "Sound", glyph = Symbols.NOTIFICATIONS_ACTIVE)
                            AudioManager.RINGER_MODE_VIBRATE -> fire("sound_mode", "Vibrate", glyph = Symbols.VIBRATION)
                            AudioManager.RINGER_MODE_SILENT -> fire("sound_mode", "Mute", glyph = Symbols.NOTIFICATIONS_OFF)
                        }
                    }
                    lastRinger = mode
                }
                NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED -> {
                    val f = context.getSystemService(NotificationManager::class.java).currentInterruptionFilter
                    val on = f != NotificationManager.INTERRUPTION_FILTER_ALL && f != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
                    if (lastDnd != on) fire(if (on) "dnd_on" else "dnd_off")
                    lastDnd = on
                }
                LocationManager.MODE_CHANGED_ACTION -> {
                    val on = runCatching { context.getSystemService(LocationManager::class.java).isLocationEnabled }.getOrDefault(false)
                    if (lastLocation != on) fire(if (on) "location_on" else "location_off")
                    lastLocation = on
                }
                "android.net.wifi.WIFI_AP_STATE_CHANGED" -> {
                    // 13 = enabled, 11 = disabled (WifiManager's hidden constants, sent publicly).
                    val st = i.getIntExtra("wifi_state", -1)
                    if (!sticky && st != lastHotspot) {
                        if (st == 13) fire("hotspot_on") else if (st == 11 && lastHotspot == 13) fire("hotspot_off")
                    }
                    if (st == 11 || st == 13) lastHotspot = st
                }
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> fire("usb_on", deviceName(i))
                UsbManager.ACTION_USB_DEVICE_DETACHED -> fire("usb_off", deviceName(i))
                Intent.ACTION_MEDIA_MOUNTED -> fire("usb_on", "Storage")
                Intent.ACTION_MEDIA_UNMOUNTED, Intent.ACTION_MEDIA_REMOVED -> fire("usb_off", "Storage")
                "android.media.VOLUME_CHANGED_ACTION" -> volume(i)
            }
        }
    }

    private fun deviceName(i: Intent): String? {
        val d = if (Build.VERSION.SDK_INT >= 33) {
            i.getParcelableExtra(UsbManager.EXTRA_DEVICE, android.hardware.usb.UsbDevice::class.java)
        } else {
            @Suppress("DEPRECATION")
            i.getParcelableExtra(UsbManager.EXTRA_DEVICE)
        }
        return d?.productName?.takeIf { it.isNotBlank() }
    }

    private var lastVolumeAt = 0L

    /** Media volume while something plays: a level bar in the island. */
    private fun volume(i: Intent) {
        if (settling || !Prefs.master(prefs) || !prefs.getBoolean(Prefs.EV_VOLUME, true)) return
        if (i.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", -1) != AudioManager.STREAM_MUSIC) return
        val am = context.getSystemService(AudioManager::class.java)
        if (!am.isMusicActive) return
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val v = i.getIntExtra("android.media.EXTRA_VOLUME_STREAM_VALUE", am.getStreamVolume(AudioManager.STREAM_MUSIC))
        val pct = v * 100 / max
        lastVolumeAt = SystemClock.uptimeMillis()
        onFlash(
            IslandEvent(
                key = "sys_volume", kind = IslandEvent.Kind.SYSTEM, icon = null, tint = 0xFFC9A7FF.toInt(),
                title = "Volume", text = "$pct%", progress = v / max.toFloat(), shortText = "$pct%",
                glyph = if (v == 0) Symbols.NO_SOUND else Symbols.VOLUME_UP, off = v == 0,
            ),
        )
    }

    // ---- settings observers ---------------------------------------------------------------------
    private val values = HashMap<Uri, Int>()

    private fun read(uri: Uri): Int = runCatching {
        val name = uri.lastPathSegment ?: return -1
        when (uri.pathSegments.firstOrNull()) {
            "global" -> Settings.Global.getInt(cr, name, -1)
            "secure" -> Settings.Secure.getInt(cr, name, -1)
            else -> Settings.System.getInt(cr, name, -1)
        }
    }.getOrDefault(-1)

    private val bluetooth = Settings.Global.getUriFor(Settings.Global.BLUETOOTH_ON)
    private val airplane = Settings.Global.getUriFor(Settings.Global.AIRPLANE_MODE_ON)
    private val brightness = Settings.System.getUriFor(Settings.System.SCREEN_BRIGHTNESS_MODE)
    private val rotation = Settings.System.getUriFor(Settings.System.ACCELEROMETER_ROTATION)

    private val observer = object : ContentObserver(main) {
        override fun onChange(selfChange: Boolean, uri: Uri?) {
            val u = uri ?: return
            val v = read(u)
            val was = values.put(u, v)
            if (was == null || was == v || v < 0) return
            when (u) {
                bluetooth -> fire(if (v == 1) "bt_on" else "bt_off")
                airplane -> fire(if (v == 1) "airplane_on" else "airplane_off")
                brightness -> fire("auto_brightness", if (v == Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC) "On" else "Off")
                rotation -> fire(if (v == 1) "rotate_on" else "rotate_off")
            }
        }
    }

    // ---- dark mode ------------------------------------------------------------------------------
    private var night = -1
    private val config = object : ComponentCallbacks {
        override fun onConfigurationChanged(c: Configuration) {
            val n = c.uiMode and Configuration.UI_MODE_NIGHT_MASK
            if (night != -1 && n != night) fire("dark_theme", if (n == Configuration.UI_MODE_NIGHT_YES) "Dark" else "Light", glyph = if (n == Configuration.UI_MODE_NIGHT_YES) Symbols.DARK_MODE else Symbols.LIGHT_MODE)
            night = n
        }

        @Deprecated("Deprecated in Java")
        override fun onLowMemory() = Unit
    }

    // ---- networks ---------------------------------------------------------------------------------
    private val cm = context.getSystemService(ConnectivityManager::class.java)
    private val wifiNets = HashSet<Network>()
    private val vpnNets = HashSet<Network>()

    private fun netCallback(nets: MutableSet<Network>, on: String, off: String) = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(n: Network) {
            main.post {
                val first = nets.isEmpty()
                nets.add(n)
                if (first) fire(on)
            }
        }

        override fun onLost(n: Network) {
            main.post {
                if (nets.remove(n) && nets.isEmpty()) fire(off)
            }
        }
    }

    private val wifiCb = netCallback(wifiNets, "wifi_on", "wifi_off")
    private val vpnCb = netCallback(vpnNets, "vpn_on", "vpn_off")

    // ---- headphones ---------------------------------------------------------------------------------
    private val am = context.getSystemService(AudioManager::class.java)
    private val headphoneTypes = setOf(
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_USB_HEADSET,
    ) + (if (Build.VERSION.SDK_INT >= 31) setOf(AudioDeviceInfo.TYPE_BLE_HEADSET) else emptySet())
    private val connected = HashSet<String>()

    private val audioCb = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) {
            for (d in added) {
                if (!d.isSink || d.type !in headphoneTypes) continue
                val name = d.productName?.toString()?.takeIf { it.isNotBlank() } ?: "Headphones"
                if (connected.add(name)) fire("headphones_on", name)
            }
        }

        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) {
            for (d in removed) {
                if (!d.isSink || d.type !in headphoneTypes) continue
                val name = d.productName?.toString()?.takeIf { it.isNotBlank() } ?: "Headphones"
                if (connected.remove(name)) fire("headphones_off", name)
            }
        }
    }

    fun start() {
        startedAt = SystemClock.uptimeMillis()
        val f = IntentFilter().apply {
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
            addAction(AudioManager.RINGER_MODE_CHANGED_ACTION)
            addAction(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)
            addAction(LocationManager.MODE_CHANGED_ACTION)
            addAction("android.net.wifi.WIFI_AP_STATE_CHANGED")
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            addAction("android.media.VOLUME_CHANGED_ACTION")
        }
        val media = IntentFilter().apply {
            addAction(Intent.ACTION_MEDIA_MOUNTED)
            addAction(Intent.ACTION_MEDIA_UNMOUNTED)
            addAction(Intent.ACTION_MEDIA_REMOVED)
            addDataScheme("file")
        }
        for (filter in listOf(f, media)) {
            runCatching {
                if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
                else context.registerReceiver(receiver, filter)
            }
        }
        // Current states, so only changes count.
        lastSaver = context.getSystemService(PowerManager::class.java).isPowerSaveMode
        lastLocation = runCatching { context.getSystemService(LocationManager::class.java).isLocationEnabled }.getOrNull()
        lastRinger = am.ringerMode
        lastDnd = context.getSystemService(NotificationManager::class.java).currentInterruptionFilter.let {
            it != NotificationManager.INTERRUPTION_FILTER_ALL && it != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
        }
        for (u in listOf(bluetooth, airplane, brightness, rotation)) {
            values[u] = read(u)
            runCatching { cr.registerContentObserver(u, false, observer) }
        }
        night = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        context.registerComponentCallbacks(config)
        runCatching {
            cm.registerNetworkCallback(NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), wifiCb)
        }
        runCatching {
            cm.registerNetworkCallback(
                NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_VPN)
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build(),
                vpnCb,
            )
        }
        // Headphones already connected are reported right away; remember them without popping.
        am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).filter { it.type in headphoneTypes }
            .forEach { connected.add(it.productName?.toString()?.takeIf { n -> n.isNotBlank() } ?: "Headphones") }
        am.registerAudioDeviceCallback(audioCb, main)
    }

    fun stop() {
        runCatching { context.unregisterReceiver(receiver) }
        runCatching { cr.unregisterContentObserver(observer) }
        runCatching { context.unregisterComponentCallbacks(config) }
        runCatching { cm.unregisterNetworkCallback(wifiCb) }
        runCatching { cm.unregisterNetworkCallback(vpnCb) }
        runCatching { am.unregisterAudioDeviceCallback(audioCb) }
        main.removeCallbacksAndMessages(null)
    }
}
