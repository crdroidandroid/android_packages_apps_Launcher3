/*
 * SPDX-FileCopyrightText: crDroid Android Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.launcher3.remoteanimations

import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.RectF
import android.view.SurfaceControl
import android.view.View
import com.android.app.animation.Interpolators
import com.android.launcher3.Utilities
import com.android.quickstep.util.RectFSpringAnim.OnUpdateListener
import com.android.quickstep.util.SurfaceTransaction
import com.android.quickstep.util.SurfaceTransactionApplier

/**
 * [SpringAnimRunner] for a floating LMOFreeform window, which is not fullscreen. The leash holds
 * the window in screen coordinates and [windowBounds] is where its content is on screen.
 *
 * @param syncView view to sync the surface updates with, or null to apply them right away
 */
class FreeformWindowSpringRunner(
    private val leash: SurfaceControl,
    private val windowBounds: RectF,
    private val startRadius: Float,
    private val endRadius: Float,
    private val alphaEndProgress: Float,
    syncView: View?,
) : OnUpdateListener {

    private val matrix = Matrix()
    private val crop = RectF()
    private val tmpRect = Rect()
    private val surfaceApplier = syncView?.let { SurfaceTransactionApplier(it) }

    fun getCornerRadius(progress: Float): Float =
        Utilities.mapRange(progress, startRadius, endRadius)

    override fun onUpdate(currentRectF: RectF, progress: Float) {
        if (!leash.isValid) return
        // Scale the window to match currentRectF and crop it along the other axis.
        val scale: Float
        if (windowBounds.height() > windowBounds.width()) {
            scale = (currentRectF.width() / windowBounds.width()).coerceAtMost(1f)
            val height = (currentRectF.height() / scale).coerceAtMost(windowBounds.height())
            crop.set(windowBounds.left, windowBounds.top, windowBounds.right,
                windowBounds.top + height)
        } else {
            scale = (currentRectF.height() / windowBounds.height()).coerceAtMost(1f)
            val width = (currentRectF.width() / scale).coerceAtMost(windowBounds.width())
            crop.set(windowBounds.left, windowBounds.top, windowBounds.left + width,
                windowBounds.bottom)
        }
        matrix.setScale(scale, scale)
        matrix.postTranslate(currentRectF.left - crop.left * scale,
            currentRectF.top - crop.top * scale)
        crop.round(tmpRect)

        val transaction = SurfaceTransaction()
        transaction.forSurface(leash)
            .setMatrix(matrix)
            .setWindowCrop(tmpRect)
            .setAlpha(getWindowAlpha(progress))
            .setCornerRadius(getCornerRadius(progress) / scale.coerceAtLeast(0.01f))
        if (surfaceApplier != null) {
            surfaceApplier.scheduleApply(transaction)
        } else {
            transaction.transaction.apply()
        }
    }

    /** Same alpha curve as [SpringAnimRunner]. */
    private fun getWindowAlpha(progress: Float): Float =
        when {
            progress <= 0f -> 1f
            progress >= alphaEndProgress -> 0f
            else ->
                Utilities.mapToRange(progress, 0f, alphaEndProgress, 1f, 0f,
                    Interpolators.ACCELERATE_1_5)
        }
}
