/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.lawnchair.allapps.views

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.provider.SearchRecentSuggestions
import android.provider.Settings
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import app.lawnchair.launcher
import app.lawnchair.search.LawnchairRecentSuggestionProvider
import app.lawnchair.search.adapter.SearchTargetCompat
import com.android.launcher3.model.data.AppInfo
import com.android.launcher3.util.ComponentKey

/**
 * BetterUi: the One UI 9 search start page in Apps (spec: the user's capture, 2026-11-30).
 * Three translucent cards: "Suggested apps" (4 x 2 icons with labels), "Settings topics" (pill
 * chips that open Settings pages) and "Recent searches" (pill chips with a close button, plus
 * "Clear all"). Cards: 26dp corners, white ~10% over the drawer, 16dp side margins.
 */
class OneUiSearchHome(context: Context, attrs: AttributeSet?) :
    LinearLayout(context, attrs),
    SearchResultView {

    private val dp = resources.displayMetrics.density

    init {
        orientation = VERTICAL
    }

    override val isQuickLaunch: Boolean = false
    override fun launch(): Boolean = false

    override fun bind(target: SearchTargetCompat, shortcuts: List<SearchTargetCompat>) {
        removeAllViews()
        setPadding(px(16f), px(8f), px(16f), px(120f))
        val apps = suggestedApps()
        if (apps.isNotEmpty()) addView(card("Suggested apps", null) { appGrid(it, apps) })
        addView(card("Settings topics", null) { chips(it, settingsTopics().map { (label, intent) -> chip(label, null) { open(intent) } }) })
        val recent = recentSearches()
        if (recent.isNotEmpty()) {
            addView(
                card("Recent searches", "Clear all" to {
                    SearchRecentSuggestions(context, LawnchairRecentSuggestionProvider.AUTHORITY, LawnchairRecentSuggestionProvider.MODE).clearHistory()
                    bind(target, shortcuts)
                }) {
                    chips(it, recent.map { q ->
                        chip(q, {
                            context.contentResolver.delete(SUGGESTIONS, "display1 = ?", arrayOf(q))
                            bind(target, shortcuts)
                        }) { search(q) }
                    })
                },
            )
        }
    }

    // ---- content -------------------------------------------------------------------------------

    private fun allApps(): List<AppInfo> = runCatching { context.launcher.appsView.appsStore.apps.toList() }.getOrDefault(emptyList())

    /** The apps launched most recently from Home or Apps, topped up alphabetically: 8 in all. */
    private fun suggestedApps(): List<AppInfo> {
        val all = allApps()
        if (all.isEmpty()) return emptyList()
        val byComponent = all.associateBy { it.componentName?.flattenToString() }
        val recent = app.lawnchair.adjust.Adjust.recentApps(context).mapNotNull { byComponent[it] }
        return (recent + all.sortedBy { it.title?.toString()?.lowercase() }).distinct().take(8)
    }

    private fun settingsTopics(): List<Pair<String, Intent>> = listOf(
        "Battery" to Intent(Intent.ACTION_POWER_USAGE_SUMMARY),
        "Display" to Intent(Settings.ACTION_DISPLAY_SETTINGS),
        "Privacy" to Intent(Settings.ACTION_PRIVACY_SETTINGS),
        "Eye comfort" to Intent(Settings.ACTION_NIGHT_DISPLAY_SETTINGS),
        "Wi-Fi" to Intent(Settings.ACTION_WIFI_SETTINGS),
    )

    private fun recentSearches(): List<String> = runCatching {
        val out = ArrayList<String>()
        context.contentResolver.query(SUGGESTIONS, arrayOf("display1"), null, null, "date DESC")?.use { c ->
            while (c.moveToNext() && out.size < 8) c.getString(0)?.takeIf { it.isNotBlank() && it !in out }?.let { out += it }
        }
        out
    }.getOrDefault(emptyList())

    private fun open(intent: Intent) {
        runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    private fun search(q: String) {
        runCatching {
            val edit = context.launcher.appsView.searchUiManager.editText ?: return
            edit.setText(q)
            edit.setSelection(q.length)
        }
    }

    // ---- views ---------------------------------------------------------------------------------

    private fun card(title: String, action: Pair<String, () -> Unit>?, fill: (LinearLayout) -> Unit): View {
        val c = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(px(20f), px(18f), px(20f), px(20f))
            background = GradientDrawable().apply {
                cornerRadius = 26f * dp
                setColor(0x1FFFFFFF)
            }
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = px(10f) }
        }
        val head = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(text(title, 18f, Typeface.BOLD, Color.WHITE), LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        action?.let { (label, run) ->
            head.addView(text(label, 15f, Typeface.BOLD, 0xCCFFFFFF.toInt()).apply { setOnClickListener { run() } })
        }
        c.addView(head)
        fill(c)
        return c
    }

    private fun appGrid(card: LinearLayout, apps: List<AppInfo>) {
        apps.chunked(4).forEach { rowApps ->
            val row = LinearLayout(context).apply { setPadding(0, px(14f), 0, 0) }
            for (i in 0 until 4) {
                val cell = LinearLayout(context).apply {
                    orientation = VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                }
                rowApps.getOrNull(i)?.let { a ->
                    cell.addView(ImageView(context).apply { setImageDrawable(a.bitmap.newIcon(context)) }, LayoutParams(px(58f), px(58f)))
                    cell.addView(text(a.title?.toString() ?: "", 13.5f, Typeface.BOLD, Color.WHITE).apply {
                        gravity = Gravity.CENTER
                        maxLines = 1
                        ellipsize = android.text.TextUtils.TruncateAt.END
                        setPadding(0, px(6f), 0, 0)
                    }, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                    cell.setOnClickListener { v ->
                        runCatching { context.launcher.startActivitySafely(v, a.intent, a) }
                    }
                }
                row.addView(cell, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            }
            card.addView(row)
        }
    }

    /** Chips wrap onto new lines like One UI's. */
    private fun chips(card: LinearLayout, items: List<View>) {
        val flow = FlowLayout(context, px(10f))
        items.forEach { flow.addView(it) }
        card.addView(flow, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(14f) })
    }

    private fun chip(label: String, onClose: (() -> Unit)?, onClick: () -> Unit): View {
        val c = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(18f), 0, px(if (onClose != null) 8f else 18f), 0)
            minimumHeight = px(42f)
            background = GradientDrawable().apply {
                cornerRadius = 21f * dp
                setColor(0x1FFFFFFF)
            }
            setOnClickListener { onClick() }
        }
        c.addView(text(label, 15.5f, Typeface.BOLD, Color.WHITE))
        onClose?.let { close ->
            c.addView(text("✕", 13f, Typeface.NORMAL, 0xCCFFFFFF.toInt()).apply {
                gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(0x1FFFFFFF)
                }
                setOnClickListener { close() }
            }, LayoutParams(px(28f), px(28f)).apply { leftMargin = px(10f) })
        }
        c.layoutParams = ViewGroup.MarginLayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, px(42f))
        return c
    }

    private fun text(t: String, sp: Float, style: Int, color: Int) = TextView(context).apply {
        text = t
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        setTypeface(Typeface.create(Typeface.DEFAULT, style))
        setTextColor(color)
    }

    private fun px(v: Float) = (v * dp).toInt()

    /** A simple wrapping row layout for the chips. */
    private class FlowLayout(context: Context, private val gap: Int) : ViewGroup(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val maxW = MeasureSpec.getSize(widthMeasureSpec)
            var x = 0
            var y = 0
            var rowH = 0
            for (i in 0 until childCount) {
                val ch = getChildAt(i)
                measureChild(ch, MeasureSpec.makeMeasureSpec(maxW, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
                if (x > 0 && x + ch.measuredWidth > maxW) {
                    x = 0
                    y += rowH + gap
                    rowH = 0
                }
                x += ch.measuredWidth + gap
                rowH = maxOf(rowH, ch.measuredHeight)
            }
            setMeasuredDimension(maxW, y + rowH)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val maxW = r - l
            var x = 0
            var y = 0
            var rowH = 0
            for (i in 0 until childCount) {
                val ch = getChildAt(i)
                if (x > 0 && x + ch.measuredWidth > maxW) {
                    x = 0
                    y += rowH + gap
                    rowH = 0
                }
                ch.layout(x, y, x + ch.measuredWidth, y + ch.measuredHeight)
                x += ch.measuredWidth + gap
                rowH = maxOf(rowH, ch.measuredHeight)
            }
        }
    }

    companion object {
        const val LAYOUT_TYPE = "betterui_oneui_search_home"
        private val SUGGESTIONS: Uri = Uri.parse("content://${LawnchairRecentSuggestionProvider.AUTHORITY}/suggestions")
    }
}
