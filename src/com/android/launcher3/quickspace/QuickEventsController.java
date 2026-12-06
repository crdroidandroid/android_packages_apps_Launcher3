/*
 * Copyright (C) 2020-2026 crDroid Android Project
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
package com.android.launcher3.quickspace;

import android.content.Context;
import android.content.res.Resources;
import android.graphics.drawable.Drawable;
import android.icu.text.DateFormat;
import android.icu.text.DisplayContext;
import android.text.TextUtils;
import android.view.View.OnClickListener;

import androidx.core.content.ContextCompat;

import com.android.launcher3.LauncherPrefs;
import com.android.launcher3.R;

import java.util.Calendar;
import java.util.concurrent.ThreadLocalRandom;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

import com.android.launcher3.quickspace.receivers.QuickSpaceActionReceiver;

public class QuickEventsController {

    private final Context mContext;
    private final Resources mResources;

    private String mEventTitle;
    private String mEventTitleSub;
    private String mGreetings;
    private String mClockExt;
    private OnClickListener mEventTitleSubAction = null;
    private Drawable mEventSubIcon = null;

    private boolean mIsQuickEvent = false;

    private final Map<Integer, String[]> mCachedPSAMap = new HashMap<>();

    // PSA + Personality
    private String[] mPSAStr;

    // NowPlaying
    private boolean mEventNowPlaying = false;
    private String mNowPlayingTitle;
    private String mNowPlayingArtist;
    private Drawable mMediaIcon;
    private OnClickListener mLaunchMediaApp = null;
    private boolean mPlayingActive = false;

    public QuickEventsController(Context context) {
        mContext = context;
        mResources = context.getResources();
    }

    public void initQuickEvents() {
        updateQuickEvents();
    }

    public void updateQuickEvents() {
        nowPlayingEvent();
        initNowPlayingEvent();
        psonalityEvent();
    }

    public void updatePsonality() {
        psonalityEvent();
    }

    private void nowPlayingEvent() {
        if (mEventNowPlaying && !mPlayingActive) {
            mIsQuickEvent = false;
            mEventNowPlaying = false;
        }
    }

    private void initNowPlayingEvent() {
        if (!LauncherPrefs.SHOW_QUICKSPACE_NOWPLAYING.get(mContext)) return;

        if (!mPlayingActive) return;

        if (mNowPlayingTitle == null) return;

        mEventTitle = mNowPlayingTitle;
        mGreetings = mResources.getString(R.string.qe_now_playing_ext_one);
        mClockExt = "";
        if (mNowPlayingArtist == null ) {
            mEventTitleSub = mResources.getString(R.string.qe_now_playing_unknown_artist);
        } else {
            mEventTitleSub = mNowPlayingArtist;
        }
        mEventSubIcon = mMediaIcon;
        mIsQuickEvent = true;
        mEventNowPlaying = true;
        mEventTitleSubAction = mLaunchMediaApp;
    }

    private static String formatDateTime(Context context) {
        String styleText;
        DateFormat dateFormat;
        if (LauncherPrefs.SHOW_QUICKSPACE_ALT.get(context)) {
            styleText = context.getString(R.string.quickspace_date_format_minimalistic);
        } else {
            styleText = context.getString(R.string.quickspace_date_format);
        }
        dateFormat = DateFormat.getInstanceForSkeleton(styleText, Locale.getDefault());
        dateFormat.setContext(DisplayContext.CAPITALIZATION_FOR_STANDALONE);
        return dateFormat.format(System.currentTimeMillis());
    }

    private void psonalityEvent() {
        if (mEventNowPlaying) return;

	    mEventTitle = formatDateTime(mContext);
        mEventTitleSubAction = QuickSpaceActionReceiver.getCalendarAction();

        int hourOfDay = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);

        if (hourOfDay >= 5 && hourOfDay <= 9) {
            mGreetings = mResources.getString(R.string.quickspace_grt_morning);
            mClockExt = mResources.getString(R.string.quickspace_ext_one);
        } else if (hourOfDay >= 12 && hourOfDay <= 15) {
            mGreetings = mResources.getString(R.string.quickspace_grt_afternoon);
            mClockExt = mResources.getString(R.string.quickspace_ext_two);
        } else if (hourOfDay >= 16 && hourOfDay <= 20) {
            mGreetings = mResources.getString(R.string.quickspace_grt_evening);
            mClockExt = mResources.getString(R.string.quickspace_ext_two);
        } else if (hourOfDay >= 21 && hourOfDay <= 23) {
            mGreetings = mResources.getString(R.string.quickspace_grt_night);
            mClockExt = mResources.getString(R.string.quickspace_ext_two);
        } else if (hourOfDay >= 0 && hourOfDay <= 3) {
            mGreetings = mResources.getString(R.string.quickspace_grt_night);
            mClockExt = mResources.getString(R.string.quickspace_ext_two);
        } else {
            mGreetings = mResources.getString(R.string.quickspace_grt_general);
            mClockExt = mResources.getString(R.string.quickspace_ext_two);
        }

        if (!LauncherPrefs.SHOW_QUICKSPACE_PSONALITY.get(mContext)) {
            mIsQuickEvent = false;
            return;
        }

        mEventSubIcon = null;

        int luckNumber = getLuckyNumber(13);
        if (luckNumber < 7) {
            mIsQuickEvent = false;
            return;
        } else if (luckNumber == 7) {
            mPSAStr = mResources.getStringArray(R.array.quickspace_psa_random);
            mEventTitleSub = mPSAStr[getLuckyNumber(0, mPSAStr.length - 1)];
            mEventSubIcon = ContextCompat.getDrawable(mContext, R.drawable.ic_quickspace_crdroid);
            mIsQuickEvent = true;
            return;
        }

        mPSAStr = getPSAStr(hourOfDay);

        if (mPSAStr != null) {
            mEventTitleSub = mPSAStr[getLuckyNumber(0, mPSAStr.length - 1)];
            mIsQuickEvent = true;
        } else {
            mIsQuickEvent = false;
        }
    }

    private String[] getPSAStr(int hour) {
        if (hour >= 0 && hour <= 3) {
            return getCachedArray(R.array.quickspace_psa_midnight);
        } else if (hour >= 5 && hour <= 9) {
            return getCachedArray(R.array.quickspace_psa_morning);
        } else if (hour >= 12 && hour <= 15) {
            return getCachedArray(R.array.quickspace_psa_noon);
        } else if (hour >= 16 && hour <= 18) {
            return getCachedArray(R.array.quickspace_psa_early_evening);
        } else if (hour >= 19 && hour <= 21) {
            return getCachedArray(R.array.quickspace_psa_evening);
        } else {
            return null;
        }
    }

    public boolean isQuickEvent() {
        return mIsQuickEvent;
    }

    public String getTitle() {
        return mEventTitle;
    }

    public String getActionTitle() {
        return mEventTitleSub;
    }

    public String getClockExt() {
        return mClockExt;
    }

    public String getGreetings() {
        return mGreetings;
    }

    public OnClickListener getAction() {
        return mEventTitleSubAction;
    }

    public Drawable getActionIcon() {
        return mEventSubIcon;
    }

    public int getLuckyNumber(int max) {
        return getLuckyNumber(0, max);
    }

    public int getLuckyNumber(int min, int max) {
        return ThreadLocalRandom.current().nextInt(min, max + 1);
    }

    public boolean setMediaInfo(String title, String artist, boolean activePlayback,
            Drawable mediaIcon, OnClickListener launchMediaApp) {
        if (mPlayingActive == activePlayback && mMediaIcon == mediaIcon
                && mLaunchMediaApp == launchMediaApp
                && TextUtils.equals(mNowPlayingTitle, title)
                && TextUtils.equals(mNowPlayingArtist, artist)) {
            return false;
        }
        mNowPlayingTitle = title;
        mNowPlayingArtist = artist;
        mPlayingActive = activePlayback;
        mMediaIcon = mediaIcon;
        mLaunchMediaApp = launchMediaApp;
        return true;
    }

    public boolean isNowPlaying() {
        return mPlayingActive;
    }

    private String[] getCachedArray(int resId) {
        if (!mCachedPSAMap.containsKey(resId)) {
            mCachedPSAMap.put(resId, mResources.getStringArray(resId));
        }
        return mCachedPSAMap.get(resId);
    }
}
