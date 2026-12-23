/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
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
        CAMERA -> "Open camera"
        SELFIE -> "Open selfie camera"
        TORCH -> "Torch on/off"
        SCREENSHOT -> "Take screenshot"
        LOCK -> "Lock screen"
        NOTIFICATIONS -> "Open notifications"
        PANEL -> "Open quick settings"
        PLAY_PAUSE -> "Play/pause music"
        ASSISTANT -> "Digital assistant"
        APP -> "Open an app"
        else -> "None"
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

    /** Runs the action set for [key]. Returns false when nothing is set. */
    fun run(service: IslandAccessibilityService, key: String, media: MediaWatcher?): Boolean {
        val id = get(service, key)
        when (id) {
            NONE -> return false
            CAMERA, SELFIE -> {
                val i = Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
                if (id == SELFIE) {
                    // Understood by many camera apps, including the stock one on Galaxy phones.
                    i.putExtra("android.intent.extras.CAMERA_FACING", 1)
                    i.putExtra("android.intent.extras.LENS_FACING_FRONT", 1)
                    i.putExtra("android.intent.extra.USE_FRONT_CAMERA", true)
                }
                start(service, i)
            }
            TORCH -> {
                // With the flashlight island running, it fades the torch in and out.
                service.flashlight?.let {
                    it.toggle()
                    return true
                }
                val cm = service.getSystemService(CameraManager::class.java)
                val cam = runCatching {
                    cm.cameraIdList.firstOrNull { cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
                }.getOrNull() ?: return true
                torchOn = !torchOn
                runCatching { cm.setTorchMode(cam, torchOn) }
            }
            SCREENSHOT -> service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT)
            LOCK -> service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN)
            // The system's own shade and quick settings (BetterUi's own panels were removed).
            NOTIFICATIONS -> service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS)
            PANEL -> service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS)
            PLAY_PAUSE -> media?.playPause()
            ASSISTANT -> start(service, Intent(Intent.ACTION_VOICE_COMMAND))
            APP -> {
                val pkg = Prefs.get(service).getString(key + Prefs.ACTION_APP_SUFFIX, null) ?: return true
                service.packageManager.getLaunchIntentForPackage(pkg)?.let { start(service, it) }
            }
        }
        return true
    }

    private fun start(service: AccessibilityService, intent: Intent) {
        runCatching { service.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }
}
