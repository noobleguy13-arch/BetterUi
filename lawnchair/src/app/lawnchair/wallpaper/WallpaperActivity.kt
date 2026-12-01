/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.lawnchair.wallpaper

import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts

/**
 * Home screen menu > Wallpaper. A photo picked here (or BetterUi's own wallpaper) becomes the
 * wallpaper and is what the liquid glass bends. The system picker is still offered, but the glass
 * can't see a wallpaper set there.
 */
class WallpaperActivity : ComponentActivity() {

    private val pick = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) {
            finish()
            return@registerForActivityResult
        }
        Toast.makeText(this, "Setting wallpaper…", Toast.LENGTH_SHORT).show()
        BetterWallpaper.usePhoto(this, uri) { ok -> done(ok) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Wallpaper")
            .setItems(arrayOf("Choose a photo", "BetterUi wallpaper", "System wallpapers (no glass refraction)")) { _, which ->
                when (which) {
                    0 -> pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    1 -> BetterWallpaper.useDefault(this) { ok -> done(ok) }
                    else -> {
                        runCatching {
                            startActivity(Intent(Intent.ACTION_SET_WALLPAPER).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        }
                        finish()
                    }
                }
            }
            .setOnCancelListener { finish() }
            .show()
    }

    private fun done(ok: Boolean) {
        if (!ok) Toast.makeText(this, "Couldn't set the wallpaper", Toast.LENGTH_SHORT).show()
        finish()
    }
}
