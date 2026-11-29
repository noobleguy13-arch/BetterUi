/*
 * Copyright (C) 2023 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.android.launcher3.states

import android.content.Context
import androidx.core.content.res.ResourcesCompat
import com.android.launcher3.Flags.enableScalingRevealHomeAnimation
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherState
import com.android.launcher3.R
import com.android.launcher3.logging.StatsLogManager
import com.android.launcher3.views.ActivityContext
import kotlin.math.min

/** Definition for Edit Mode state used for home gardening multi-select */
class EditModeState(id: Int) : LauncherState(id, StatsLogManager.LAUNCHER_STATE_HOME, STATE_FLAGS) {

    companion object {
        const val DEPTH_15_PERCENT = 0.15f

        private val STATE_FLAGS =
            (FLAG_MULTI_PAGE or
                FLAG_WORKSPACE_INACCESSIBLE or
                FLAG_DISABLE_RESTORE or
                FLAG_WORKSPACE_ICONS_CAN_BE_DRAGGED or
                FLAG_WORKSPACE_HAS_BACKGROUNDS)

        private fun getEditModePageStripHeightPx(launcher: Launcher): Int =
            launcher.resources.getDimensionPixelSize(R.dimen.edit_mode_page_strip_height)

        /**
         * BetterUi: One UI edit mode. The dock is hidden, so the page cards run from below the
         * house/bin row down to the page dots, which sit on top of the bottom bar.
         */
        private fun getEditModeWorkspaceVerticalBounds(launcher: Launcher): Pair<Float, Float> {
            val grid = launcher.deviceProfile
            val res = launcher.resources
            val insets = grid.getInsets()
            val top = (insets.top + res.getDimensionPixelSize(R.dimen.oneui_edit_workspace_top_space))
                .toFloat()
            val bottomChrome = res.getDimensionPixelSize(R.dimen.oneui_edit_bottom_bar_height) +
                res.getDimensionPixelSize(R.dimen.oneui_edit_bottom_bar_margin_bottom) +
                res.getDimensionPixelSize(R.dimen.edit_mode_page_strip_height) +
                res.getDimensionPixelSize(R.dimen.edit_mode_workspace_bottom_gap)
            val height = launcher.dragLayer.height.takeIf { it > 0 }
                ?: grid.deviceProperties.heightPx
            val bottom = (height - insets.bottom - bottomChrome).toFloat()
            return top to bottom
        }

        private fun getEditModeWorkspaceScale(
            launcher: Launcher,
            top: Float,
            bottom: Float,
        ): Float {
            val grid = launcher.deviceProfile
            val heightScale = min((bottom - top) / grid.cellLayoutHeight.toFloat(), 1f)
            // One UI cards take a fixed share of the screen width, with the neighbours peeking in.
            val widthScale = ResourcesCompat.getFloat(launcher.resources, R.dimen.oneui_edit_card_width_fraction)
            return min(heightScale, widthScale)
        }

        private fun getEditModeWorkspaceScaleAndTranslation(
            launcher: Launcher,
        ): ScaleAndTranslation {
            val ws = launcher.workspace
            if (ws.childCount == 0) {
                return ScaleAndTranslation(1f, 0f, 0f)
            }

            val (top, bottom) = getEditModeWorkspaceVerticalBounds(launcher)
            val scale = getEditModeWorkspaceScale(launcher, top, bottom)

            val halfHeight = ws.height / 2f
            val myCenter = ws.top + halfHeight
            val cellTopFromCenter = halfHeight - ws.getChildAt(0).top
            val actualCellTop = myCenter - cellTopFromCenter * scale
            // Centre the card in the space between the top row and the page dots.
            val cardHeight = launcher.deviceProfile.cellLayoutHeight * scale
            val targetTop = top + ((bottom - top) - cardHeight).coerceAtLeast(0f) / 2f
            return ScaleAndTranslation(scale, 0f, targetTop - actualCellTop)
        }
    }

    override fun getTransitionDuration(context: ActivityContext, isToState: Boolean) = 150

    override fun <T> getDepthUnchecked(context: T): Float where T : Context?, T : ActivityContext? {
        if (enableScalingRevealHomeAnimation()) {
            return DEPTH_15_PERCENT
        } else {
            return 0.5f
        }
    }

    override fun getWorkspaceScaleAndTranslation(launcher: Launcher): ScaleAndTranslation =
        getEditModeWorkspaceScaleAndTranslation(launcher)

    override fun getHotseatScaleAndTranslation(launcher: Launcher): ScaleAndTranslation {
        // BetterUi: the dock fades out in One UI edit mode; let it drop slightly as it goes.
        val offset = getEditModePageStripHeightPx(launcher).toFloat()
        return ScaleAndTranslation(1f, 0f, offset)
    }

    // BetterUi: One UI hides the dock, the search bar and the normal page indicator here.
    override fun getVisibleElements(launcher: Launcher): Int = 0

    // BetterUi: the One UI page card drawable has its own translucency.
    override fun getWorkspaceBackgroundAlpha(launcher: Launcher): Float = 1f

    override fun onLeavingState(launcher: Launcher?, toState: LauncherState?) {
        // cleanup any changes to workspace
    }
}
