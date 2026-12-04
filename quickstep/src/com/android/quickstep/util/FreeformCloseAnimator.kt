/*
 * SPDX-FileCopyrightText: crDroid Android Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.quickstep.util

import android.graphics.Rect
import android.graphics.RectF
import android.os.RemoteException
import android.os.ServiceManager
import android.os.UserHandle
import android.util.Log
import android.view.SurfaceControl
import com.android.launcher3.uioverrides.QuickstepLauncher
import com.android.launcher3.util.Executors.MAIN_EXECUTOR
import com.libremobileos.freeform.ILMOFreeformCloseAnimator
import com.libremobileos.freeform.ILMOFreeformCloseCallback
import com.libremobileos.freeform.ILMOFreeformUIService
import java.lang.ref.WeakReference

/** Closes LMOFreeform windows into their app icon, like apps going home. */
class FreeformCloseAnimator(launcher: QuickstepLauncher) : ILMOFreeformCloseAnimator.Stub() {

    private val launcherRef = WeakReference(launcher)

    fun register() = setAnimator(this)

    fun unregister() = setAnimator(null)

    override fun animateClose(
        packageName: String,
        userId: Int,
        leash: SurfaceControl,
        contentBounds: Rect,
        cornerRadius: Float,
        callback: ILMOFreeformCloseCallback,
    ) {
        MAIN_EXECUTOR.execute {
            val started =
                launcherRef.get()?.appTransitionManager?.let { manager ->
                    runCatching {
                            manager.animateFreeformWindowClose(
                                packageName,
                                UserHandle.of(userId),
                                leash,
                                RectF(contentBounds),
                                cornerRadius,
                            ) {
                                leash.release()
                                notify { callback.onAnimationFinished() }
                            }
                        }
                        .onFailure { Log.e(TAG, "Failed to animate $packageName", it) }
                        .getOrDefault(false)
                } ?: false
            notify { callback.onAnimationStarted(started) }
            if (!started) leash.release()
        }
    }

    private fun notify(call: () -> Unit) {
        try {
            call()
        } catch (e: RemoteException) {
            Log.w(TAG, "Failed to notify freeform window", e)
        }
    }

    companion object {
        private const val TAG = "FreeformCloseAnimator"
        private const val SERVICE_NAME = "lmo_freeform"

        private fun setAnimator(animator: ILMOFreeformCloseAnimator?) {
            val binder = ServiceManager.getService(SERVICE_NAME) ?: return
            try {
                ILMOFreeformUIService.Stub.asInterface(binder).setCloseAnimator(animator)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to set freeform close animator", e)
            }
        }
    }
}
