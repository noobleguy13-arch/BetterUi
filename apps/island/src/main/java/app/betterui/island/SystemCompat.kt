// BetterUI Core: portable paths for system controls. GPL-3.0-or-later.
package app.betterui.island

import android.app.NotificationManager
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Resources
import android.media.AudioManager
import android.os.Build
import android.provider.Settings
import android.telephony.TelephonyManager
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sqrt

/**
 * Everything the quick panel asks of the system, with a fallback for each step, so a tile
 * never depends on one OEM (One UI, HyperOS, ColorOS or stock Android) having a given screen.
 *
 * Rootless limits this can't lift, by Android's design:
 * - Wi-Fi: [android.net.wifi.WifiManager.setWifiEnabled] does nothing for apps on Android 10+.
 * - Bluetooth: [BluetoothAdapter.enable]/disable do nothing for apps on Android 13+. Turning
 *   it on can still go through the system's own one-tap "Turn on Bluetooth?" prompt.
 * - Mobile data: only the system (MODIFY_PHONE_STATE) can switch it.
 * Those tiles open the system's in-place panel (or the nearest settings page) instead.
 */
object SystemCompat {

    /** Starts the first intent that resolves; false when none did. */
    fun launchFirst(context: Context, intents: List<Intent>): Boolean {
        for (i in intents) {
            try {
                context.startActivity(Intent(i).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return true
            } catch (e: ActivityNotFoundException) {
                continue
            } catch (e: SecurityException) {
                continue
            } catch (e: RuntimeException) {
                continue
            }
        }
        return false
    }

    // ---- Wi-Fi, Bluetooth, mobile data ----------------------------------------------------------

    fun wifiIntents() = listOf(
        Intent(Settings.Panel.ACTION_WIFI),
        Intent(Settings.ACTION_WIFI_SETTINGS),
        Intent(Settings.ACTION_WIRELESS_SETTINGS),
    )

    fun dataIntents() = listOf(
        Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY),
        Intent(Settings.ACTION_NETWORK_OPERATOR_SETTINGS),
        Intent(Settings.ACTION_DATA_ROAMING_SETTINGS),
        Intent(Settings.ACTION_WIRELESS_SETTINGS),
    )

    fun bluetoothSettingsIntents() = listOf(
        Intent(Settings.ACTION_BLUETOOTH_SETTINGS),
        Intent(Settings.ACTION_WIRELESS_SETTINGS),
    )

    fun canConnectBluetooth(context: Context) = Build.VERSION.SDK_INT < 31 ||
        context.checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    fun bluetoothOn(context: Context): Boolean = try {
        context.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true
    } catch (e: SecurityException) {
        false
    }

    /**
     * Bluetooth tile tap. Off: the system's one-tap "Turn on Bluetooth?" prompt (needs the Nearby
     * devices permission), else Bluetooth settings. On: settings, since apps can't turn it off.
     */
    fun toggleBluetooth(context: Context): Boolean {
        if (context.getSystemService(BluetoothManager::class.java)?.adapter == null) {
            return launchFirst(context, bluetoothSettingsIntents())
        }
        if (!bluetoothOn(context) && canConnectBluetooth(context)) {
            if (launchFirst(context, listOf(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)))) return true
        }
        return launchFirst(context, bluetoothSettingsIntents())
    }

    /**
     * Mobile data on? Asks the telephony service (ACCESS_NETWORK_STATE is enough on current
     * Android); falls back to "is the active network cellular", which reads off while on Wi-Fi.
     */
    fun mobileDataOn(context: Context, activeIsCellular: () -> Boolean): Boolean {
        if (Build.VERSION.SDK_INT >= 26) {
            val tm = context.getSystemService(TelephonyManager::class.java)
            val v = runCatching { tm?.isDataEnabled }.getOrNull()
            if (v != null) return v
        }
        return runCatching(activeIsCellular).getOrDefault(false)
    }

    // ---- Do not disturb ---------------------------------------------------------------------------

    fun dndOn(nm: NotificationManager) =
        runCatching { nm.currentInterruptionFilter > NotificationManager.INTERRUPTION_FILTER_ALL }.getOrDefault(false)

    fun dndSettingsIntents() = listOf(
        Intent("android.settings.ZEN_MODE_SETTINGS"),
        Intent("android.settings.ZEN_MODE_PRIORITY_SETTINGS"),
        Intent(Settings.ACTION_SOUND_SETTINGS),
    )

    /**
     * DND tile tap. Up to Android 14, [NotificationManager.setInterruptionFilter] switched the
     * phone's global DND. On Android 15+ (we target 35+) it only switches this app's own "mode"
     * (an implicit automatic rule): turning on still works, but turning off only ends DND that we
     * started. DND the user or another app started can't be ended by us, so after asking we
     * check, and open the DND page if it's still on.
     *
     * Returns false when the user has to act in settings (no access, or someone else's DND).
     */
    fun toggleDnd(context: Context, nm: NotificationManager, recheck: (Runnable, Long) -> Unit): Boolean {
        if (!nm.isNotificationPolicyAccessGranted) {
            launchFirst(context, listOf(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)))
            return false
        }
        val turningOff = dndOn(nm)
        val ok = runCatching {
            nm.setInterruptionFilter(
                if (turningOff) NotificationManager.INTERRUPTION_FILTER_ALL else NotificationManager.INTERRUPTION_FILTER_PRIORITY,
            )
        }.isSuccess
        if (!ok) {
            launchFirst(context, dndSettingsIntents())
            return false
        }
        if (turningOff && Build.VERSION.SDK_INT >= 35) {
            // The system applies the change asynchronously; look again in a moment.
            recheck(Runnable { if (dndOn(nm)) launchFirst(context, dndSettingsIntents()) }, 350L)
        }
        return true
    }

    // ---- Volume -----------------------------------------------------------------------------------

    /** Music volume as 0..1 across the stream's real range (min can be above 0). */
    fun musicVolume(audio: AudioManager): Float = runCatching {
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val min = if (Build.VERSION.SDK_INT >= 28) audio.getStreamMinVolume(AudioManager.STREAM_MUSIC) else 0
        if (max <= min) return 0f
        (audio.getStreamVolume(AudioManager.STREAM_MUSIC) - min) / (max - min).toFloat()
    }.getOrDefault(0f)

    /**
     * Sets music volume. Fails (false) instead of crashing on fixed-volume devices, while DND
     * blocks volume changes (SecurityException), or when the audio service refuses.
     */
    fun setMusicVolume(audio: AudioManager, fraction: Float): Boolean {
        if (runCatching { audio.isVolumeFixed }.getOrDefault(false)) return false
        return try {
            val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            val min = if (Build.VERSION.SDK_INT >= 28) audio.getStreamMinVolume(AudioManager.STREAM_MUSIC) else 0
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, min + Math.round(fraction.coerceIn(0f, 1f) * (max - min)), 0)
            true
        } catch (e: SecurityException) {
            false
        } catch (e: RuntimeException) {
            false
        }
    }

    // ---- Brightness -------------------------------------------------------------------------------

    /**
     * The brightness setting's range. It's 1..255 on Samsung and stock Android, but some OEMs
     * (Xiaomi HyperOS among them) use a wider range. Read from the framework's own config
     * (public resources lookup, no hidden API); the current value widens it if needed.
     */
    private fun brightnessRange(context: Context): Pair<Int, Int> {
        val sys = Resources.getSystem()
        fun cfg(name: String): Int? = runCatching {
            val id = sys.getIdentifier(name, "integer", "android")
            if (id != 0) sys.getInteger(id) else null
        }.getOrNull()
        val min = (cfg("config_screenBrightnessSettingMinimum") ?: 1).coerceAtLeast(0)
        var max = (cfg("config_screenBrightnessSettingMaximum") ?: 255).coerceAtLeast(min + 1)
        val now = runCatching { Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS) }.getOrNull()
        if (now != null && now > max) max = now
        return min to max
    }

    fun adaptiveBrightnessOn(context: Context) = runCatching {
        Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE) ==
            Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
    }.getOrDefault(false)

    /** Slider position (0..1, perceptual like the stock slider) of the brightness setting. */
    fun brightnessSlider(context: Context): Float {
        val (min, max) = brightnessRange(context)
        val v = runCatching { Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS) }.getOrDefault((min + max) / 2)
        return linearToGamma((v - min) / (max - min).toFloat())
    }

    /**
     * Sets brightness from a slider position. With adaptive brightness on, Android ignores the
     * manual level (apps can't reach the adaptive curve), so the slider would do nothing: a drag
     * turns adaptive off first, as stock Android did before its private adaptive API.
     * Needs "Modify system settings"; false when it isn't granted or the write fails.
     */
    fun setBrightnessSlider(context: Context, position: Float): Boolean {
        if (!Settings.System.canWrite(context)) return false
        return runCatching {
            val cr = context.contentResolver
            if (adaptiveBrightnessOn(context)) {
                Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
            }
            val (min, max) = brightnessRange(context)
            val v = min + Math.round(gammaToLinear(position.coerceIn(0f, 1f)) * (max - min))
            Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS, v.coerceIn(min, max))
        }.getOrDefault(false)
    }

    // Hybrid log-gamma curve, the same maths as AOSP's BrightnessUtils (Apache-2.0), so the
    // slider moves like the stock one instead of spending its top half on barely visible steps.
    private const val R = 0.5f
    private const val A = 0.17883277f
    private const val B = 0.28466892f
    private const val C = 0.55991073f

    fun gammaToLinear(g: Float): Float {
        val ret = if (g <= R) (g / R) * (g / R) else exp(((g - C) / A).toDouble()).toFloat() + B
        return (ret.coerceIn(0f, 12f) / 12f)
    }

    fun linearToGamma(l: Float): Float {
        val n = l.coerceIn(0f, 1f) * 12f
        val ret = if (n <= 1f) sqrt(n) * R else A * ln((n - B).toDouble()).toFloat() + C
        return ret.coerceIn(0f, 1f)
    }

    // ---- Media output ------------------------------------------------------------------------------

    /**
     * Opens the output switcher for [mediaPackage]. The Settings "media output" panel is AOSP's
     * (hidden) entry; where an OEM build lacks it, Android 14+ has a public system output switcher,
     * then Bluetooth and sound settings as the last resort.
     */
    fun openMediaOutput(context: Context, mediaPackage: String?): Boolean {
        val panel = Intent("com.android.settings.panel.action.MEDIA_OUTPUT")
            .putExtra("com.android.settings.panel.extra.PACKAGE_NAME", mediaPackage ?: "")
        if (launchFirst(context, listOf(panel))) return true
        if (Build.VERSION.SDK_INT >= 34) {
            val shown = runCatching { android.media.MediaRouter2.getInstance(context).showSystemOutputSwitcher() }.getOrDefault(false)
            if (shown) return true
        }
        return launchFirst(context, bluetoothSettingsIntents() + Intent(Settings.ACTION_SOUND_SETTINGS))
    }

    // ---- Device controls ---------------------------------------------------------------------------

    /** Smart-home apps we prefer when several are installed (any one works; none is required). */
    private val PREFERRED_CONTROLS = listOf(
        "com.google.android.apps.chromecast.app", // Google Home
        "com.samsung.android.oneconnect", // SmartThings
        "com.xiaomi.smarthome", // Xiaomi Home
        "com.heytap.smarthome", // OPPO / OnePlus HeyTap
        "com.amazon.dee.app", // Alexa
    )

    /**
     * Devices tile. Any app that offers Android's device controls (ControlsProviderService, the
     * standard since Android 11) qualifies, so nothing here depends on Samsung: a preferred app if
     * installed, else the first provider, else Bluetooth / connected devices settings.
     */
    fun openDeviceControls(context: Context): Boolean {
        val pm = context.packageManager
        val providers = runCatching {
            pm.queryIntentServices(Intent("android.service.controls.ControlsProviderService"), 0)
                .mapNotNull { it.serviceInfo?.packageName }
                .distinct()
        }.getOrDefault(emptyList())
        val ordered = PREFERRED_CONTROLS.filter { it in providers } + providers.filterNot { it in PREFERRED_CONTROLS } +
            PREFERRED_CONTROLS.filterNot { it in providers }
        val launches = ordered.mapNotNull { runCatching { pm.getLaunchIntentForPackage(it) }.getOrNull() }
        return launchFirst(context, launches + bluetoothSettingsIntents())
    }
}
