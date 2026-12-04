/*
 * SPDX-FileCopyrightText: crDroid Android Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.quickstep.util

import android.os.ServiceManager
import android.util.Log
import com.android.launcher3.LauncherState
import com.android.launcher3.statemanager.StateManager.StateListener
import com.android.launcher3.util.Executors.UI_HELPER_EXECUTOR
import com.libremobileos.freeform.ILMOFreeformUIService

/**
 * Tells LMOFreeform while recents is shown, so its floating windows get out of the way instead
 * of covering it.
 */
class FreeformRecentsObserver : StateListener<LauncherState> {

    private var recentsVisible = false

    override fun onStateTransitionStart(toState: LauncherState) {
        // Hide the windows as soon as recents starts showing, show them only once it is gone.
        if (toState.isRecentsViewVisible) setRecentsVisible(true)
    }

    override fun onStateTransitionComplete(finalState: LauncherState) {
        setRecentsVisible(finalState.isRecentsViewVisible)
    }

    fun setRecentsVisible(visible: Boolean) {
        if (recentsVisible == visible) return
        recentsVisible = visible
        UI_HELPER_EXECUTOR.execute {
            val binder = ServiceManager.getService(SERVICE_NAME) ?: return@execute
            try {
                ILMOFreeformUIService.Stub.asInterface(binder).setRecentsVisible(visible)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to report recents visibility", e)
            }
        }
    }

    companion object {
        private const val TAG = "FreeformRecentsObserver"
        private const val SERVICE_NAME = "lmo_freeform"
    }
}
