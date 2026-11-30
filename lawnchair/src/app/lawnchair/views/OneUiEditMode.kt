package app.lawnchair.views

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.util.AttributeSet
import android.view.View
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.Toast
import androidx.core.content.res.ResourcesCompat
import com.android.app.animation.Interpolators
import com.android.launcher3.Launcher
import com.android.launcher3.R
import com.android.launcher3.Workspace
import com.android.launcher3.views.OptionsPopupView

/**
 * BetterUi: the One UI 9 Home edit mode chrome, shown on top of Launcher3's EDIT_MODE state.
 *
 * - [OneUiEditTopBar]: house (set main page) and bin (remove page) above the centre page card.
 * - [OneUiEditBottomBar]: Wallpaper and style, Themes, Widgets, Settings.
 * - The page dots row (Lawnchair's EditModePageStrip, restyled) plus a "+" to add a page.
 *
 * Layout spec: CUSTOMIZATION MENUS/HOMEPAGE_EDIT capture (1080x2340, One UI 9).
 */
object OneUiEditMode {

    /** Galaxy Themes. Opened when installed; otherwise Themes falls back to BetterUi settings. */
    private const val GALAXY_THEMES_PACKAGE = "com.samsung.android.themestore"

    @JvmStatic
    fun show(launcher: Launcher, duration: Long) {
        val root = launcher.dragLayer
        listOf(R.id.oneui_edit_top_bar, R.id.oneui_edit_bottom_bar, R.id.oneui_edit_add_page)
            .mapNotNull { root.findViewById<View>(it) }
            .forEach { fadeIn(it, duration) }
        refresh(launcher)
    }

    @JvmStatic
    fun hide(launcher: Launcher, duration: Long) {
        val root = launcher.dragLayer
        listOf(R.id.oneui_edit_top_bar, R.id.oneui_edit_bottom_bar, R.id.oneui_edit_add_page)
            .mapNotNull { root.findViewById<View>(it) }
            .forEach { fadeOut(it, duration) }
    }

    /** Updates the house icon and page dots for the page now in the middle. */
    @JvmStatic
    fun refresh(launcher: Launcher) {
        launcher.dragLayer.findViewById<OneUiEditTopBar>(R.id.oneui_edit_top_bar)?.refresh(launcher)
        launcher.dragLayer.findViewById<EditModePageStrip>(R.id.edit_mode_page_strip)
            ?.setCurrentPage(launcher.workspace.nextPage)
    }

    private fun fadeIn(view: View, duration: Long) {
        view.animate().cancel()
        view.visibility = View.VISIBLE
        if (duration <= 0) {
            view.alpha = 1f
            return
        }
        view.alpha = 0f
        view.animate().alpha(1f).setDuration(duration)
            .setInterpolator(Interpolators.DECELERATE_2).start()
    }

    private fun fadeOut(view: View, duration: Long) {
        view.animate().cancel()
        if (duration <= 0) {
            view.visibility = View.GONE
            return
        }
        view.animate().alpha(0f).setDuration(duration)
            .setInterpolator(Interpolators.ACCELERATE)
            .withEndAction { view.visibility = View.GONE; view.alpha = 1f }
            .start()
    }

    internal fun setMainPage(launcher: Launcher) {
        val workspace = launcher.workspace
        if (workspace.isCurrentPageDefault) return
        workspace.setDefaultPage(workspace.nextPage)
        Toast.makeText(launcher, R.string.default_home_page_set, Toast.LENGTH_SHORT).show()
        launcher.dragLayer.findViewById<EditModePageStrip>(R.id.edit_mode_page_strip)?.refreshItems()
        refresh(launcher)
    }

    internal fun removePage(launcher: Launcher) {
        val workspace = launcher.workspace
        when (workspace.removeEmptyPageForEditMode(workspace.nextPage)) {
            Workspace.EDIT_PAGE_NOT_EMPTY ->
                Toast.makeText(launcher, R.string.oneui_edit_page_not_empty, Toast.LENGTH_SHORT).show()
            Workspace.EDIT_PAGE_CANNOT_REMOVE ->
                Toast.makeText(launcher, R.string.oneui_edit_last_page, Toast.LENGTH_SHORT).show()
            else -> {
                launcher.dragLayer.findViewById<EditModePageStrip>(R.id.edit_mode_page_strip)?.refreshItems()
                refresh(launcher)
            }
        }
    }

    internal fun addPage(launcher: Launcher) {
        if (launcher.workspace.addPageForEditMode() >= 0) {
            launcher.dragLayer.findViewById<EditModePageStrip>(R.id.edit_mode_page_strip)?.refreshItems()
            refresh(launcher)
        }
    }

    /** BetterUi: the Themes slot opens Adjust (app-open animation, refresh rate). */
    internal fun openAdjust(launcher: Launcher) {
        launcher.startActivity(
            Intent(launcher, app.lawnchair.adjust.AdjustActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    internal fun openThemes(launcher: Launcher, v: View) {
        val intent = launcher.packageManager.getLaunchIntentForPackage(GALAXY_THEMES_PACKAGE)
        if (intent != null) {
            val opened = try {
                launcher.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                true
            } catch (e: ActivityNotFoundException) {
                false
            } catch (e: SecurityException) {
                false
            }
            if (opened) return
        }
        OptionsPopupView.startSettings(v)
    }
}

/** House and bin above the centre page card. */
class OneUiEditTopBar @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : LinearLayout(context, attrs) {

    private lateinit var homeButton: ImageButton
    private lateinit var removeButton: ImageButton

    override fun onFinishInflate() {
        super.onFinishInflate()
        homeButton = findViewById(R.id.oneui_edit_home)
        removeButton = findViewById(R.id.oneui_edit_remove)
        homeButton.setOnClickListener { OneUiEditMode.setMainPage(Launcher.getLauncher(context)) }
        removeButton.setOnClickListener { OneUiEditMode.removePage(Launcher.getLauncher(context)) }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        // Line the icons up with the card edges: the card is a fixed share of the width.
        val fraction = ResourcesCompat.getFloat(resources, R.dimen.oneui_edit_card_width_fraction)
        val inset = (w * (1f - fraction) / 2f).toInt() +
            resources.getDimensionPixelSize(R.dimen.oneui_edit_top_bar_icon_inset)
        if (paddingStart != inset || paddingEnd != inset) {
            post { setPaddingRelative(inset, 0, inset, 0) }
        }
    }

    fun refresh(launcher: Launcher) {
        val isMain = launcher.workspace.isCurrentPageDefault
        homeButton.setImageResource(
            if (isMain) R.drawable.ic_oneui_home_filled else R.drawable.ic_oneui_home_outline,
        )
        homeButton.contentDescription = resources.getString(
            if (isMain) R.string.oneui_edit_is_home else R.string.oneui_edit_set_home,
        )
    }
}

/** Wallpaper and style, Themes, Widgets, Settings. */
class OneUiEditBottomBar @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : LinearLayout(context, attrs) {

    override fun onFinishInflate() {
        super.onFinishInflate()
        findViewById<View>(R.id.oneui_edit_wallpaper).setOnClickListener {
            OptionsPopupView.startWallpaperPicker(it)
        }
        findViewById<View>(R.id.oneui_edit_themes).setOnClickListener {
            OneUiEditMode.openAdjust(Launcher.getLauncher(context))
        }
        findViewById<View>(R.id.oneui_edit_widgets).setOnClickListener {
            OptionsPopupView.onWidgetsClicked(it)
        }
        findViewById<View>(R.id.oneui_edit_settings).setOnClickListener {
            OptionsPopupView.startSettings(it)
        }
    }
}
