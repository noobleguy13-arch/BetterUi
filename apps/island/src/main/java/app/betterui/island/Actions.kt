/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.SystemClock
import android.provider.MediaStore

/** Quick actions for gestures on the camera punch. All rootless. */
object Actions {
    const val NONE = "none"
    const val CAMERA = "camera"
    const val SELFIE = "selfie"
    const val TORCH = "torch"
    const val SCREENSHOT = "screenshot"
    const val LOCK = "lock"
    const val NOTIFICATIONS = "notifications"
    const val PANEL = "panel"
    const val PLAY_PAUSE = "play_pause"
    const val ASSISTANT = "assistant"
    const val APP = "app"

    val ALL = listOf(NONE, CAMERA, SELFIE, TORCH, SCREENSHOT, LOCK, NOTIFICATIONS, PANEL, PLAY_PAUSE, ASSISTANT, APP)

    fun label(id: String): String = when (id) {
        CAMERA -> tr(R.string.open_camera)
        SELFIE -> tr(R.string.open_selfie_camera)
        TORCH -> tr(R.string.torch_on_off)
        SCREENSHOT -> tr(R.string.take_screenshot)
        LOCK -> tr(R.string.lock_screen)
        NOTIFICATIONS -> tr(R.string.open_notifications)
        PANEL -> tr(R.string.open_quick_settings)
        PLAY_PAUSE -> tr(R.string.play_pause_music)
        ASSISTANT -> tr(R.string.digital_assistant)
        APP -> tr(R.string.open_an_app)
        else -> tr(R.string.none)
    }

    /** Defaults: double tap opens the camera, a swipe down opens notifications like the status bar. */
    fun default(key: String): String = when (key) {
        Prefs.ACTION_DOUBLE_TAP -> CAMERA
        Prefs.ACTION_SWIPE_DOWN -> NOTIFICATIONS
        Prefs.SHAKE_CHOP_ACTION, Prefs.SHAKE_FLICK_ACTION -> TORCH
        else -> NONE
    }

    fun get(service: AccessibilityService, key: String): String =
        Prefs.get(service).getString(key, default(key)) ?: NONE

    private var torchOn = false

    /** NONE: nothing is set. FAILED: something is, but it couldn't be done. */
    enum class Result { NONE, FAILED, ON, OFF }

    /** The ones that open an app, which doing them again can leave. */
    fun opensApp(id: String) = id == CAMERA || id == SELFIE || id == ASSISTANT || id == APP

    /** Runs the action set for [key]. Returns false when nothing is set. */
    fun run(service: IslandAccessibilityService, key: String, media: MediaWatcher?): Boolean =
        run(service, key, media, again = false) != Result.NONE

    /** With [again], an app that is already up is closed or taken back a page, if the user wants that. */
    fun run(service: IslandAccessibilityService, key: String, media: MediaWatcher?, again: Boolean): Result {
        val id = get(service, key)
        if (again && opensApp(id) && leave(service, key, id)) return Result.OFF
        when (id) {
            NONE -> return Result.NONE
            CAMERA, SELFIE -> {
                val i = Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
                if (id == SELFIE) {
                    // Understood by many camera apps, including the stock one on Galaxy phones.
                    i.putExtra("android.intent.extras.CAMERA_FACING", 1)
                    i.putExtra("android.intent.extras.LENS_FACING_FRONT", 1)
                    i.putExtra("android.intent.extra.USE_FRONT_CAMERA", true)
                }
                return open(service, id, i, runCatching { i.resolveActivity(service.packageManager)?.packageName }.getOrNull())
            }
            TORCH -> {
                // With the flashlight island running, it fades the torch in and out.
                service.flashlight?.let {
                    val was = it.isOn
                    it.toggle()
                    return if (was) Result.OFF else Result.ON
                }
                val cm = service.getSystemService(CameraManager::class.java)
                val cam = runCatching {
                    cm.cameraIdList.firstOrNull { cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
                }.getOrNull() ?: return Result.FAILED
                torchOn = !torchOn
                runCatching { cm.setTorchMode(cam, torchOn) }
                return if (torchOn) Result.ON else Result.OFF
            }
            SCREENSHOT -> service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT)
            LOCK -> service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN)
            // The system's own shade and quick settings (BetterUi's own panels were removed).
            NOTIFICATIONS -> service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS)
            PANEL -> service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS)
            PLAY_PAUSE -> {
                val was = media?.isPlaying ?: return Result.FAILED
                media.playPause()
                return if (was) Result.OFF else Result.ON
            }
            ASSISTANT -> return open(service, id, Intent(Intent.ACTION_VOICE_COMMAND), null)
            APP -> {
                val pkg = Prefs.get(service).getString(key + Prefs.ACTION_APP_SUFFIX, null) ?: return Result.FAILED
                val i = service.packageManager.getLaunchIntentForPackage(pkg) ?: return Result.FAILED
                return open(service, id, i, pkg)
            }
        }
        return Result.ON
    }

    private fun open(service: AccessibilityService, id: String, intent: Intent, pkg: String?): Result {
        FrontApp.launching(id, pkg, SystemClock.uptimeMillis())
        val ok = runCatching { service.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
        return if (ok) Result.ON else Result.FAILED
    }

    /** Leaves the app this action opens, if it is the one on the screen. */
    private fun leave(service: AccessibilityService, key: String, id: String): Boolean {
        val p = Prefs.get(service)
        if (!p.getBoolean(key + Prefs.AGAIN_SUFFIX, true)) return false
        val pkg = if (id == APP) p.getString(key + Prefs.ACTION_APP_SUFFIX, null) else null
        val locked = service.getSystemService(KeyguardManager::class.java).isKeyguardLocked
        if (!FrontApp.isUp(id, pkg, locked)) return false
        // Android lets no app end another one; going home is what closing looks like.
        val back = p.getString(key + Prefs.AGAIN_HOW_SUFFIX, Prefs.AGAIN_CLOSE) == Prefs.AGAIN_BACK
        return service.performGlobalAction(if (back) AccessibilityService.GLOBAL_ACTION_BACK else AccessibilityService.GLOBAL_ACTION_HOME)
    }
}

/**
 * Which app is on the screen, from the window events the service already gets, and which one each
 * action opened: the camera or assistant app is only known by the window that follows the launch.
 */
object FrontApp {
    private const val LEARN_MS = 4000L
    private var app: String? = null
    /** The screen has been off since [app] was seen, so on the lock screen it isn't up any more. */
    private var stale = false
    private val opens = HashMap<String, String>()
    private val openedBy = HashMap<String, String>()
    private var pending: String? = null
    private var pendingUntil = 0L

    fun seen(pkg: String, home: Boolean, now: Long) {
        val id = pending
        if (id != null && !home && pkg != app) {
            if (now < pendingUntil) {
                opens[id] = pkg
                openedBy[pkg] = id
            }
            pending = null
        }
        app = pkg
        stale = false
    }

    fun screenOff() {
        stale = true
    }

    /** [id] is about to open [pkg], or an app not known yet. */
    fun launching(id: String, pkg: String?, now: Long) {
        if (pkg != null) openedBy[pkg] = id
        pending = id
        pendingUntil = now + LEARN_MS
    }

    /**
     * True when the app of [id] ([pkg] when the user picked one) is on the screen. Not when another
     * action opened it: the selfie camera should still come up from the normal one.
     */
    fun isUp(id: String, pkg: String?, locked: Boolean): Boolean {
        val want = pkg ?: opens[id] ?: return false
        if (want != app || (locked && stale)) return false
        return (openedBy[want] ?: id) == id
    }
}
