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
package com.android.launcher3.taskbar

import android.content.Context
import android.database.ContentObserver
import android.graphics.Canvas
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Bundle
import android.os.IRemoteCallback
import android.provider.Settings
import android.view.Gravity
import android.view.SurfaceControlViewHost.SurfacePackage
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import com.android.launcher3.R
import com.android.launcher3.util.Executors.getTaskbarUiThread
import com.android.launcher3.views.BaseDragLayer
import com.android.quickstep.SystemUiProxy
import java.lang.ref.WeakReference
import java.util.function.Consumer
import kotlin.math.roundToInt

class NavbarPulseController(
    private val context: TaskbarActivityContext,
    private val navButtonsView: ViewGroup,
    private val isPhoneMode: Boolean,
    private val runningListener: Consumer<Boolean>,
) {
    private val handler = getTaskbarUiThread().handler
    private val systemUiProxy = SystemUiProxy.INSTANCE.get(context)
    private val isGestureNav = context.isGestureNav

    private var surfaceView: PulseSurfaceView? = null
    private var surfaceCallback: SurfaceCallback? = null
    private val visibleRect = Rect()
    private var imeVisible = false
    private var destroyed = false

    private var lastWidth = -1
    private var lastHeight = -1
    private var lastGravity = Gravity.NO_GRAVITY
    private var lastVisible = false

    private val settingObserver =
        object : ContentObserver(handler) {
            override fun onChange(selfChange: Boolean) = updateEnabled()
        }

    private val proxyStateListener = Runnable { handler.post(::requestSurface) }

    private val holderCallback =
        object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                if (surfaceCallback == null) requestSurface()
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, w: Int, h: Int) =
                updateHost()

            override fun surfaceDestroyed(holder: SurfaceHolder) {}
        }

    private val attachListener =
        object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {}

            override fun onViewDetachedFromWindow(v: View) = releaseSurface()
        }

    fun init() {
        context.contentResolver.registerContentObserver(
            Settings.Secure.getUriFor(Settings.Secure.NAVIGATION_PULSE_ENABLED),
            false,
            settingObserver,
        )
        systemUiProxy.addOnStateChangeListener(proxyStateListener)
        updateEnabled()
    }

    fun onDestroy() {
        destroyed = true
        context.contentResolver.unregisterContentObserver(settingObserver)
        systemUiProxy.removeOnStateChangeListener(proxyStateListener)
        removeSurfaceView()
    }

    fun setImeVisible(visible: Boolean) {
        if (imeVisible == visible) return
        imeVisible = visible
        updateHost()
    }

    private fun updateEnabled() {
        if (destroyed) return
        val enabled =
            Settings.Secure.getInt(
                context.contentResolver,
                Settings.Secure.NAVIGATION_PULSE_ENABLED,
                0,
            ) == 1
        if (enabled && surfaceView == null) {
            addSurfaceView()
        } else if (!enabled && surfaceView != null) {
            removeSurfaceView()
        }
    }

    private fun addSurfaceView() {
        val sv = PulseSurfaceView(context, isPhoneMode, ::updateHost)
        sv.holder.setFormat(PixelFormat.TRANSLUCENT)
        sv.holder.addCallback(holderCallback)
        sv.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        sv.addOnAttachStateChangeListener(attachListener)
        sv.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateHost() }
        if (isGestureNav) {
            // Gesture nav bar is always at the bottom, so draw a taller strip above the handle.
            val height = gesturePulseHeight()
            val dragLayer = context.dragLayer
            dragLayer.addView(
                sv,
                dragLayer.indexOfChild(navButtonsView) + 1,
                BaseDragLayer.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height).apply {
                    gravity = Gravity.BOTTOM
                    ignoreInsets = true
                },
            )
            context.setNavbarPulseHeight(height)
        } else {
            navButtonsView.addView(
                sv,
                0,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )
        }
        surfaceView = sv
    }

    private fun gesturePulseHeight(): Int {
        val res = context.resources
        return res.getDimensionPixelSize(R.dimen.taskbar_stashed_size) +
            (GESTURE_EXTRA_HEIGHT_DP * res.displayMetrics.density).roundToInt()
    }

    private fun removeSurfaceView() {
        val sv = surfaceView ?: return
        releaseSurface()
        surfaceView = null
        sv.holder.removeCallback(holderCallback)
        sv.removeOnAttachStateChangeListener(attachListener)
        (sv.parent as? ViewGroup)?.removeView(sv)
        if (isGestureNav) context.setNavbarPulseHeight(0)
    }

    private fun requestSurface() {
        if (destroyed || !systemUiProxy.isActive()) return
        val sv = surfaceView ?: return
        if (!sv.isAttachedToWindow || sv.holder.surface?.isValid != true) return
        val hostToken = sv.hostToken ?: return
        if (sv.width <= 0 || sv.height <= 0) return
        releaseSurface()
        val callback = SurfaceCallback(this)
        surfaceCallback = callback
        systemUiProxy.requestNavbarPulseSurface(
            hostToken,
            context.displayId,
            sv.width,
            sv.height,
            callback,
        )
    }

    private fun releaseSurface() {
        surfaceCallback?.let { systemUiProxy.releaseNavbarPulseSurface(it) }
        surfaceCallback = null
        setRunning(false)
        lastWidth = -1
        lastHeight = -1
        lastGravity = Gravity.NO_GRAVITY
        lastVisible = false
    }

    private fun onSurfacePackage(callback: SurfaceCallback, pkg: SurfacePackage) {
        val sv = surfaceView
        if (destroyed || sv == null || callback !== surfaceCallback || !sv.isAttachedToWindow) {
            pkg.release()
            return
        }
        sv.setChildSurfacePackage(pkg)
        updateHost()
    }

    private fun onRunningChanged(callback: SurfaceCallback, running: Boolean) {
        if (callback !== surfaceCallback) return
        setRunning(running)
    }

    private fun setRunning(running: Boolean) {
        val sv = surfaceView ?: return
        if (sv.punchThrough == running) return
        sv.punchThrough = running
        runningListener.accept(running)
    }

    private fun updateHost() {
        val sv = surfaceView ?: return
        val callback = surfaceCallback ?: return requestSurface()
        val width = sv.width
        val height = sv.height
        val gravity = barGravity(sv, width, height)
        val visible =
            sv.isShown && sv.windowVisibility == View.VISIBLE && !imeVisible &&
                sv.getGlobalVisibleRect(visibleRect)
        if (width == lastWidth && height == lastHeight && gravity == lastGravity &&
            visible == lastVisible) {
            return
        }
        lastWidth = width
        lastHeight = height
        lastGravity = gravity
        lastVisible = visible
        systemUiProxy.updateNavbarPulseSurface(callback, width, height, gravity, visible)
    }

    private fun barGravity(sv: View, width: Int, height: Int): Int {
        if (width >= height) return Gravity.BOTTOM
        val location = IntArray(2)
        sv.getLocationOnScreen(location)
        val displayWidth =
            context.getSystemService(WindowManager::class.java)
                ?.maximumWindowMetrics?.bounds?.width() ?: 0
        return if (location[0] + width / 2 < displayWidth / 2) Gravity.LEFT else Gravity.RIGHT
    }

    private class SurfaceCallback(controller: NavbarPulseController) : IRemoteCallback.Stub() {
        private val controllerRef = WeakReference(controller)

        override fun sendResult(data: Bundle?) {
            if (data == null) return
            val controller = controllerRef.get()
            val pkg = data.getParcelable(KEY_SURFACE_PACKAGE, SurfacePackage::class.java)
            if (pkg != null) {
                if (controller == null) {
                    pkg.release()
                } else {
                    controller.handler.post { controller.onSurfacePackage(this, pkg) }
                }
            } else if (controller != null && data.containsKey(KEY_RUNNING)) {
                val running = data.getBoolean(KEY_RUNNING)
                controller.handler.post { controller.onRunningChanged(this, running) }
            }
        }
    }

    private class PulseSurfaceView(
        context: Context,
        private val canPunchThrough: Boolean,
        private val onStateChanged: () -> Unit,
    ) : SurfaceView(context) {

        var punchThrough = false
            set(value) {
                if (field == value) return
                field = value
                invalidate()
            }

        override fun dispatchDraw(canvas: Canvas) {
            if (punchThrough && canPunchThrough) super.dispatchDraw(canvas)
        }

        override fun onVisibilityAggregated(isVisible: Boolean) {
            super.onVisibilityAggregated(isVisible)
            onStateChanged()
        }

        override fun onWindowVisibilityChanged(visibility: Int) {
            super.onWindowVisibilityChanged(visibility)
            onStateChanged()
        }
    }

    companion object {
        private const val KEY_SURFACE_PACKAGE = "surface_package"
        private const val KEY_RUNNING = "running"
        private const val GESTURE_EXTRA_HEIGHT_DP = 32f
    }
}
