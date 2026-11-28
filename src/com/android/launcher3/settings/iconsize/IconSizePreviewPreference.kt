/*
 * Copyright (C) 2026 crDroid Android Project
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

package com.android.launcher3.settings.iconsize

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.text.TextUtils
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.preference.Preference
import androidx.preference.PreferenceViewHolder
import com.android.launcher3.InvariantDeviceProfile
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.R
import com.android.launcher3.deviceprofile.parser.DeviceTypedMap.INDEX_DEFAULT
import com.android.launcher3.model.data.AppInfo
import com.android.launcher3.settings.preferences.PreviewAppIcons
import com.android.launcher3.settings.preferences.PreviewWallpaper
import com.android.launcher3.util.Executors.MAIN_EXECUTOR
import com.android.launcher3.util.Executors.MODEL_EXECUTOR
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Live preview of app icons with their labels over a snippet of the wallpaper, drawn at the icon
 * and font sizes being edited. Its height fits the largest sizes, so it stays put while editing.
 */
class IconSizePreviewPreference
@JvmOverloads
constructor(context: Context, attrs: AttributeSet? = null) : Preference(context, attrs) {

    /** Icon size and text size at 100%, from the grid in use with the stored scales removed. */
    private val baseIconSizeDp: Float
    private val baseTextSizeSp: Float
    /** Columns of the home screen grid, so icons get the same share of the width. */
    private val columns: Int

    /** Icon size being previewed, in percent. */
    var iconScale: Int = LauncherPrefs.ICON_SIZE.get(context)
        set(value) {
            if (field == value) return
            field = value
            updateSizes()
        }

    /** Font size being previewed, in percent. */
    var fontScale: Int = LauncherPrefs.FONT_SIZE.get(context)
        set(value) {
            if (field == value) return
            field = value
            updateSizes()
        }

    /** Largest icon and font sizes that can be picked, in percent, kept room for in the preview. */
    var maxIconScale = DEFAULT_MAX_SCALE
    var maxFontScale = DEFAULT_MAX_SCALE

    private var loadStarted = false
    private var apps: List<AppInfo> = emptyList()
    private var icons: List<Drawable> = emptyList()
    private var wallpaper: Drawable? = null
    private var cells: List<Pair<ImageView, TextView>> = emptyList()

    init {
        layoutResource = R.layout.preference_icon_size_preview
        isSelectable = false
        isPersistent = false

        val idp = InvariantDeviceProfile.INSTANCE.get(context)
        columns = idp.numColumns.coerceAtLeast(1)
        baseIconSizeDp = idp.iconSize[INDEX_DEFAULT] * 100f / iconScale
        baseTextSizeSp = idp.iconTextSize[INDEX_DEFAULT] * 100f / fontScale
    }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        holder.isDividerAllowedAbove = false
        holder.isDividerAllowedBelow = false
        loadPreviewContent()

        (holder.findViewById(R.id.icon_size_preview_wallpaper) as ImageView)
            .setImageDrawable(wallpaper)

        val grid = holder.findViewById(R.id.icon_size_preview_grid) as LinearLayout
        if (grid.childCount == 0) buildGrid(grid)
        cells = (0 until grid.childCount).flatMap { row ->
            val rowView = grid.getChildAt(row) as LinearLayout
            (0 until rowView.childCount).map {
                val cell = rowView.getChildAt(it) as LinearLayout
                (cell.getChildAt(0) as ImageView) to (cell.getChildAt(1) as TextView)
            }
        }
        updateContent()
    }

    private fun buildGrid(grid: LinearLayout) {
        val res = context.resources
        val rowPadding = res.getDimensionPixelSize(R.dimen.icon_size_preview_row_padding)
        val labelPadding = res.getDimensionPixelSize(R.dimen.icon_size_preview_label_padding)
        val shadowRadius = res.getDimension(R.dimen.icon_size_preview_label_shadow_radius)
        val cellHeight = maxCellHeight(labelPadding)
        repeat(ROWS) {
            val row =
                LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    setPadding(0, rowPadding, 0, rowPadding)
                }
            repeat(columns) {
                val cell =
                    LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        gravity = Gravity.CENTER
                        setPadding(labelPadding, 0, labelPadding, 0)
                    }
                cell.addView(
                    ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_CENTER },
                    LinearLayout.LayoutParams(0, 0),
                )
                cell.addView(
                    newLabel(labelPadding).apply {
                        setShadowLayer(shadowRadius, 0f, 0f, LABEL_SHADOW_COLOR)
                    },
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ),
                )
                row.addView(cell, LinearLayout.LayoutParams(0, cellHeight, 1f))
            }
            grid.addView(row)
        }
        // Columns are only measured after layout, which may cap the icon size.
        grid.addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
            if (right - left != oldRight - oldLeft) grid.post { updateSizes() }
        }
    }

    private fun newLabel(topPadding: Int) =
        TextView(context).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(Color.WHITE)
            setPadding(0, topPadding, 0, 0)
        }

    /** Returns the height of an icon with its label at the largest sizes. */
    private fun maxCellHeight(labelPadding: Int): Int {
        val label =
            newLabel(labelPadding).apply {
                text = SAMPLE_LABEL
                setTextSize(TypedValue.COMPLEX_UNIT_SP, textSizeSp(maxFontScale))
            }
        val unspecified = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        label.measure(unspecified, unspecified)
        return iconSizePx(maxIconScale) + label.measuredHeight
    }

    private fun iconSizePx(scale: Int): Int =
        TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP,
                baseIconSizeDp * scale / 100f,
                context.resources.displayMetrics,
            )
            .roundToInt()

    private fun textSizeSp(scale: Int): Float = baseTextSizeSp * scale / 100f

    private fun updateContent() {
        cells.forEachIndexed { i, (iconView, labelView) ->
            iconView.setImageDrawable(icons.getOrNull(i))
            labelView.text = apps.getOrNull(i)?.title
        }
        updateSizes()
    }

    /** Resizes the bound views in place, so dragging a slider updates the preview smoothly. */
    private fun updateSizes() {
        if (cells.isEmpty()) return
        val iconSizePx = iconSizePx(iconScale)
        val textSizeSp = textSizeSp(fontScale)
        cells.forEach { (iconView, labelView) ->
            // Large icons on narrow screens are kept within their column.
            val cell = iconView.parent as LinearLayout
            val cellWidth = cell.width - cell.paddingLeft - cell.paddingRight
            val size = if (cellWidth > 0) min(iconSizePx, cellWidth) else iconSizePx
            iconView.layoutParams =
                iconView.layoutParams.apply {
                    width = size
                    height = size
                }
            labelView.setTextSize(TypedValue.COMPLEX_UNIT_SP, textSizeSp)
        }
    }

    private fun loadPreviewContent() {
        if (loadStarted) return
        loadStarted = true
        val appContext = context.applicationContext
        MODEL_EXECUTOR.execute {
            val loaded = PreviewAppIcons.loadApps(appContext, ROWS * columns)
            val drawables = loaded.map { PreviewAppIcons.newIcon(appContext, it.bitmap) }
            val wallpaper = PreviewWallpaper.load(appContext)
            MAIN_EXECUTOR.execute {
                apps = loaded
                icons = drawables
                this.wallpaper = wallpaper
                notifyChanged()
            }
        }
    }

    private companion object {
        const val ROWS = 2
        const val LABEL_SHADOW_COLOR = 0x8A000000.toInt()
        const val DEFAULT_MAX_SCALE = 150
        /** Text with ascenders and descenders, to measure the tallest label line. */
        const val SAMPLE_LABEL = "Ag"
    }
}
