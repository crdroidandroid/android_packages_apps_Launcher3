/*
 * Copyright (C) 2021-2026 crDroid Android Project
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

import static com.android.launcher3.util.Executors.MAIN_EXECUTOR;
import static com.android.launcher3.util.Executors.UI_HELPER_EXECUTOR;

import android.appwidget.AppWidgetHost;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.media.MediaMetadata;
import android.os.Handler;
import android.text.TextUtils;
import android.util.Log;
import android.view.View;
import android.view.View.OnClickListener;

import org.omnirom.omnijaws.client.OmniJawsClient;

import com.android.launcher3.LauncherPrefs;
import com.android.launcher3.R;
import com.android.launcher3.util.MediaSessionManagerHelper;

import io.chaldeaprjkt.seraphixgoogle.SeraphixDataProvider;
import io.chaldeaprjkt.seraphixgoogle.DataProviderListener;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

public class QuickspaceController implements OmniJawsClient.OmniJawsObserver,
        MediaSessionManagerHelper.MediaMetadataListener {

    private static final String TAG = "Launcher3:QuickspaceController";

    private final List<OnDataListener> mListeners = new CopyOnWriteArrayList<>();
    private final Context mContext;
    private final Map<String, Integer> mConditionMap;
    private QuickEventsController mEventsController;
    private OmniJawsClient mWeatherClient;
    private OmniJawsClient.WeatherInfo mWeatherInfo;
    private Drawable mConditionImage;
    private boolean mOmniRegistered = false;
    private boolean mMediaRegistered = false;

    private static final long PSA_UPDATE_DELAY_MS = 3 * 60 * 1000;
    private static final int SERAPHIX_HOST_ID = 1022;

    private final Handler mHandler = MAIN_EXECUTOR.getHandler();
    private final Handler mBgHandler = UI_HELPER_EXECUTOR.getHandler();

    private enum WeatherProvider { OMNIJAWS, SERAPHIX }
    private WeatherProvider mProvider;

    private SeraphixDataProvider mSeraphix;
    private String mSeraphixText;
    private String mSeraphixCondition;
    private Bitmap mSeraphixBitmap;
    private Bitmap mWeatherIconBitmap;
    private Drawable mWeatherIconDrawable;

    private SmartspaceWeatherSource mSmartspace;

    private final MediaSessionManagerHelper mMediaSessionHelper;
    private final OnClickListener mLaunchMediaApp;

    private final Runnable mOnDataUpdatedRunnable = new Runnable() {
            @Override
            public void run() {
                for (OnDataListener list : mListeners) {
                    list.onDataUpdated();
                }
            }
        };

    private final Runnable mWeatherRunnable = new Runnable() {
            @Override
            public void run() {
                try {
                    final OmniJawsClient client = mWeatherClient;
                    if (client == null) return;
                    client.queryWeather(mContext);
                    final OmniJawsClient.WeatherInfo info = client.getWeatherInfo();
                    final Drawable image = (info == null) ? null
                            : client.getWeatherConditionImage(mContext, info.conditionCode);
                    mHandler.post(() -> {
                        if (mWeatherClient == null) return;
                        mWeatherInfo = info;
                        if (info != null) mConditionImage = image;
                        notifyListeners();
                    });
                } catch (Exception e) {
                    Log.w(TAG, "weather query failed", e);
                }
            }
        };

    private final Runnable mPsaRunnable = new Runnable() {
            @Override
            public void run() {
                mHandler.removeCallbacks(this);
                if (mEventsController == null) return;
                mEventsController.updatePsonality();
                mHandler.postDelayed(this, PSA_UPDATE_DELAY_MS);
                notifyListeners();
            }
        };

    public interface OnDataListener {
        void onDataUpdated();
    }

    public QuickspaceController(Context context) {
        // Binder and singleton callbacks can outlive the activity.
        mContext = context.getApplicationContext();
        mConditionMap = initializeConditionMap();
        mEventsController = new QuickEventsController(mContext);
        mMediaSessionHelper = MediaSessionManagerHelper.Companion.getInstance(mContext);
        mLaunchMediaApp = view -> mMediaSessionHelper.launchMediaApp();
    }

    private void decideWeatherProvider() {
        if (!LauncherPrefs.SHOW_QUICKSPACE_WEATHER.get(mContext)) {
            if (mProvider != null) {
                unbindSeraphix();
                removeOmniIfRegistered();
                mProvider = null;
                notifyListeners();
            }
            releaseSeraphixHost();
            return;
        }

        String pref = LauncherPrefs.SHOW_QUICKSPACE_WEATHER_PROVIDER.get(mContext);
        WeatherProvider target = WeatherProvider.SERAPHIX;
        boolean seraphixBound = false;
        if ("seraphix".equals(pref)) {
            target = WeatherProvider.SERAPHIX;
        } else if ("auto".equals(pref)) {
            // Try seraphix first; if bind fails, fall back to OmniJaws
            seraphixBound = tryBindSeraphix(true);
            target = seraphixBound ? WeatherProvider.SERAPHIX : WeatherProvider.OMNIJAWS;
        } else if ("omnijaws".equals(pref)) {
            target = WeatherProvider.OMNIJAWS;
        }
        switchProvider(target, seraphixBound);
    }

    private void switchProvider(WeatherProvider target, boolean seraphixBound) {
        boolean changed = false;

        if (mProvider != target) {
            // Tear down old
            if (mProvider == WeatherProvider.SERAPHIX) {
                unbindSeraphix();
            } else if (mProvider == WeatherProvider.OMNIJAWS) {
                removeOmniIfRegistered();
            }
            mProvider = target;
            changed = true;
        }

        // Bring up (or re-validate) the chosen provider
        if (mProvider == WeatherProvider.SERAPHIX && !seraphixBound
                && !tryBindSeraphix(false)) {
            // fallback if bind fails at runtime
            mProvider = WeatherProvider.OMNIJAWS;
            changed = true;
        }
        if (mProvider == WeatherProvider.OMNIJAWS) {
            releaseSeraphixHost();
            addOmniJawsIfEnabled();
        } else if (mProvider == WeatherProvider.SERAPHIX) {
            startSmartspace();
        }

        if (changed) notifyListeners();
    }

    private void addOmniJawsIfEnabled() {
        if (!LauncherPrefs.SHOW_QUICKSPACE_WEATHER.get(mContext)) return;
        if (mWeatherClient == null) mWeatherClient = OmniJawsClient.get();
        if (!mOmniRegistered) {
            mWeatherClient.addObserver(mContext, this);
            mOmniRegistered = true;
        } else if (mWeatherInfo != null) {
            // Already kept fresh by the update broadcasts.
            return;
        }
        queryAndUpdateWeather();
    }

    private boolean tryBindSeraphix(boolean silent) {
        try {
            if (mSeraphix == null) {
                mSeraphix = new SeraphixDataProvider(mContext, SERAPHIX_HOST_ID,
                    LauncherPrefs.SERAPHIX_HOLDER_ID.get(mContext));
                mSeraphix.setOnDataUpdated(mSeraphixListener);
            }
            if (mSeraphix.bind(id ->
                    LauncherPrefs.get(mContext).put(LauncherPrefs.SERAPHIX_HOLDER_ID, id))) {
                return true;
            }
            if (!silent) Log.w(TAG, "Seraphix unavailable, falling back");
        } catch (Throwable t) {
            if (!silent) Log.w(TAG, "Seraphix bind failed, falling back", t);
        }
        unbindSeraphix();
        return false;
    }

    private void startSmartspace() {
        if (mSmartspace == null) {
            mSmartspace = new SmartspaceWeatherSource(mContext, this::notifyListeners);
        }
        if (!mSmartspace.start()) {
            mSmartspace = null;
        }
    }

    private void stopSmartspace() {
        if (mSmartspace != null) {
            mSmartspace.stop();
            mSmartspace = null;
        }
    }

    private boolean hasSmartspaceWeather() {
        return mProvider == WeatherProvider.SERAPHIX
                && mSmartspace != null && mSmartspace.hasWeather();
    }

    private void unbindSeraphix() {
        unbindSeraphix(true);
    }

    // Keep the widget id on lifecycle teardown so the next bind reuses it.
    private void unbindSeraphix(boolean deleteHost) {
        stopSmartspace();
        try {
            if (mSeraphix != null) {
                mSeraphix.setOnDataUpdated(null);
                mSeraphix.unbind(deleteHost);
            }
        } catch (Throwable ignored) {}
        mSeraphix = null;
        mSeraphixText = null;
        mSeraphixCondition = null;
        mSeraphixBitmap = null;
        mWeatherIconBitmap = null;
        mWeatherIconDrawable = null;
    }

    // Drop a widget id kept from an earlier session once Google weather is unused.
    private void releaseSeraphixHost() {
        if (LauncherPrefs.SERAPHIX_HOLDER_ID.get(mContext) < 0) return;
        try {
            new AppWidgetHost(mContext, SERAPHIX_HOST_ID).deleteHost();
        } catch (Throwable ignored) {}
        LauncherPrefs.get(mContext).put(LauncherPrefs.SERAPHIX_HOLDER_ID, -1);
    }

    private final DataProviderListener mSeraphixListener = card -> {
        try {
            updateWeatherData(card.getText(), card.getImage(), card.getCondition());
        } catch (Exception e) {
            Log.e(TAG, "Seraphix update error", e);
        }
    };

    private void updateWeatherData(String text, Bitmap image, String condition) {
        if (TextUtils.isEmpty(text)) {
            text = null;
            image = null;
            condition = null;
        }
        if (TextUtils.isEmpty(condition)) condition = null;
        final boolean sameImage = (image == null)
                ? mSeraphixBitmap == null
                : mSeraphixBitmap != null
                        && (image == mSeraphixBitmap || image.sameAs(mSeraphixBitmap));
        if (TextUtils.equals(text, mSeraphixText)
                && TextUtils.equals(condition, mSeraphixCondition) && sameImage) {
            return;
        }
        mSeraphixText = text;
        mSeraphixCondition = condition;
        mSeraphixBitmap = image;
        notifyListeners();
    }

    public void addListener(OnDataListener listener) {
        if (listener == null) return;
        boolean wasEmpty = mListeners.isEmpty();
        if (!mListeners.contains(listener)) {
            mListeners.add(listener);
        }
        if (wasEmpty) {
            decideWeatherProvider();
            registerMediaController();
            mEventsController.initQuickEvents();
            updatePSAevent();
        }
        listener.onDataUpdated();
    }

    private void removeOmniIfRegistered() {
        if (mOmniRegistered && mWeatherClient != null) {
            mWeatherClient.removeObserver(mContext, this);
            mOmniRegistered = false;
        }
        mBgHandler.removeCallbacks(mWeatherRunnable);
        mWeatherClient = null;
        mWeatherInfo = null;
        mConditionImage = null;
    }

    public void removeListener(OnDataListener listener) {
        if (listener == null) return;
        mListeners.remove(listener);
        if (mListeners.isEmpty()) {
            if (mProvider == WeatherProvider.OMNIJAWS) {
                removeOmniIfRegistered();
            } else {
                unbindSeraphix(false);
            }
            unregisterMediaController();
            removePendingCallbacks();
        }
    }

    public boolean isQuickEvent() {
        return mEventsController.isQuickEvent();
    }

    public QuickEventsController getEventController() {
        return mEventsController;
    }

    public boolean isWeatherAvailable() {
        if (!LauncherPrefs.SHOW_QUICKSPACE_WEATHER.get(mContext)) return false;
        if (mProvider == WeatherProvider.SERAPHIX) {
            return hasSmartspaceWeather() || !TextUtils.isEmpty(mSeraphixText);
        } else {
            // Set off the main thread; null when OmniJaws is disabled.
            return mWeatherClient != null && mWeatherInfo != null;
        }
    }

    public boolean isOmniJawsWeather() {
        return mProvider == WeatherProvider.OMNIJAWS;
    }

    public OmniJawsClient getOmniJawsClient() {
        return mWeatherClient != null ? mWeatherClient : OmniJawsClient.get();
    }

    /**
     * Fires Google's own weather action: the smartspace target's tap action if there is one,
     * otherwise a replayed tap on the hosted Google widget.
     */
    public boolean launchSeraphixWeather(View view) {
        if (mProvider != WeatherProvider.SERAPHIX) return false;
        try {
            if (hasSmartspaceWeather() && mSmartspace.launch(view)) return true;
            return mSeraphix != null && mSeraphix.launchWeather();
        } catch (Throwable t) {
            Log.w(TAG, "Seraphix weather launch failed", t);
            return false;
        }
    }

    public Drawable getWeatherIcon() {
        if (mProvider == WeatherProvider.SERAPHIX) {
            final Bitmap bitmap = hasSmartspaceWeather()
                    ? mSmartspace.getIcon() : mSeraphixBitmap;
            if (bitmap != mWeatherIconBitmap) {
                mWeatherIconBitmap = bitmap;
                mWeatherIconDrawable = bitmap != null
                        ? new BitmapDrawable(mContext.getResources(), bitmap) : null;
            }
            return mWeatherIconDrawable;
        } else {
            return mConditionImage;
        }
    }

    public String getWeatherTemp() {
        if (mProvider == WeatherProvider.SERAPHIX) {
            final boolean smartspace = hasSmartspaceWeather();
            final String temp = smartspace ? mSmartspace.getTemp() : mSeraphixText;
            final String condition = smartspace ? mSmartspace.getCondition() : mSeraphixCondition;
            if (TextUtils.isEmpty(temp)) return null;
            if (TextUtils.isEmpty(condition)
                    || !LauncherPrefs.SHOW_QUICKSPACE_WEATHER_TEXT.get(mContext)) {
                return temp;
            }
            return temp + " • " + capitalizeFirst(condition);
        } else {
            if (mWeatherInfo == null) return null;

            boolean shouldShowCity = LauncherPrefs.SHOW_QUICKSPACE_WEATHER_CITY.get(mContext);
            boolean showWeatherText = LauncherPrefs.SHOW_QUICKSPACE_WEATHER_TEXT.get(mContext);

            StringBuilder weatherTemp = new StringBuilder();
            if (shouldShowCity) {
                weatherTemp.append(mWeatherInfo.city).append(" ");
            }
            weatherTemp.append(mWeatherInfo.temp)
                       .append(mWeatherInfo.tempUnits);

            if (showWeatherText) {
                weatherTemp.append(" • ").append(getConditionText(mWeatherInfo.condition));
            }

            return weatherTemp.toString();
        }
    }

    private String getConditionText(String input) {
        if (input == null || input.isEmpty()) return "";

        Locale locale = mContext.getResources().getConfiguration().getLocales().get(0);
        boolean isEnglish = locale.getLanguage().toLowerCase(Locale.ROOT).startsWith("en");
        String lowerCaseInput = input.toLowerCase();

        if (!isEnglish) {
            for (Map.Entry<String, Integer> entry : mConditionMap.entrySet()) {
                if (lowerCaseInput.contains(entry.getKey())) {
                    return mContext.getResources().getString(entry.getValue());
                }
            }
        }
        return capitalizeWords(lowerCaseInput);
    }

    private Map<String, Integer> initializeConditionMap() {
        Map<String, Integer> map = new HashMap<>();
        map.put("clouds", R.string.quick_event_weather_clouds);
        map.put("rain", R.string.quick_event_weather_rain);
        map.put("clear", R.string.quick_event_weather_clear);
        map.put("storm", R.string.quick_event_weather_storm);
        map.put("snow", R.string.quick_event_weather_snow);
        map.put("wind", R.string.quick_event_weather_wind);
        map.put("mist", R.string.quick_event_weather_mist);
        return map;
    }

    private String capitalizeFirst(String input) {
        Locale locale = mContext.getResources().getConfiguration().getLocales().get(0);
        return input.substring(0, 1).toUpperCase(locale) + input.substring(1);
    }

    private String capitalizeWords(String input) {
        if (input == null || input.isEmpty()) return input;

        String[] words = input.split("\\s+");
        StringBuilder capitalized = new StringBuilder();
        for (String word : words) {
            if (!word.isEmpty()) {
                capitalized.append(Character.toUpperCase(word.charAt(0)))
                           .append(word.substring(1).toLowerCase())
                           .append(" ");
            }
        }
        return capitalized.toString().trim();
    }

    private void removePendingCallbacks() {
        mHandler.removeCallbacks(mPsaRunnable);
        mHandler.removeCallbacks(mOnDataUpdatedRunnable);
        mBgHandler.removeCallbacks(mWeatherRunnable);
    }

    public void onPause() {
        unregisterMediaController();
        removePendingCallbacks();
        if (mProvider == WeatherProvider.SERAPHIX && mSeraphix != null) {
            mSeraphix.pauseListening();
        }
    }

    public void onResume() {
        registerMediaController();
        updateMediaController();
        decideWeatherProvider();
        if (mProvider == WeatherProvider.SERAPHIX && mSeraphix != null) {
            mSeraphix.resumeListening();
        }
        if (mSmartspace != null) {
            mSmartspace.requestUpdate();
        }
        updatePSAevent();
        notifyListeners();
    }

    public void onDestroy() {
        unregisterMediaController();
        removePendingCallbacks();
        mListeners.clear();
        removeOmniIfRegistered();
        unbindSeraphix(false);
        mProvider = null;
    }

    @Override
    public void weatherUpdated() {
        queryAndUpdateWeather();
    }

    @Override
    public void weatherError(int errorReason) {
        Log.d(TAG, "weatherError " + errorReason);
        if (errorReason == OmniJawsClient.EXTRA_ERROR_DISABLED) {
            mWeatherInfo = null;
            notifyListeners();
        }
    }

    @Override
    public void updateSettings() {
        Log.i(TAG, "updateSettings");
        queryAndUpdateWeather();
    }

    private void updatePSAevent() {
        mHandler.removeCallbacks(mPsaRunnable);
        mHandler.post(mPsaRunnable);
    }

    private void queryAndUpdateWeather() {
        if (mWeatherClient == null) return;
        mBgHandler.removeCallbacks(mWeatherRunnable);
        mBgHandler.post(mWeatherRunnable);
    }

    public void notifyListeners() {
        mHandler.removeCallbacks(mOnDataUpdatedRunnable);
        mHandler.post(mOnDataUpdatedRunnable);
    }

    private void registerMediaController() {
        if (mMediaRegistered) return;
        mMediaSessionHelper.addMediaMetadataListener(this);
        mMediaRegistered = true;
    }

    private void unregisterMediaController() {
        if (!mMediaRegistered) return;
        mMediaSessionHelper.removeMediaMetadataListener(this);
        mMediaRegistered = false;
    }

    private boolean updateMediaController() {
        if (!LauncherPrefs.SHOW_QUICKSPACE_NOWPLAYING.get(mContext)) {
            return false;
        }
        MediaMetadata mediaMetadata = mMediaSessionHelper.getCurrentMediaMetadata();
        boolean isPlaying = mMediaSessionHelper.isMediaPlaying();
        String trackArtist = isPlaying && mediaMetadata != null ?
                mediaMetadata.getString(MediaMetadata.METADATA_KEY_ARTIST) : "";
        String trackTitle = isPlaying && mediaMetadata != null ?
                mediaMetadata.getString(MediaMetadata.METADATA_KEY_TITLE) : "";
        Drawable mediaIcon = isPlaying ? mMediaSessionHelper.getMediaAppIcon() : null;
        if (!mEventsController.setMediaInfo(trackTitle, trackArtist, isPlaying,
                mediaIcon, mLaunchMediaApp)) {
            return false;
        }
        mEventsController.updateQuickEvents();
        return true;
    }

    @Override
    public void onMediaMetadataChanged() {
        if (updateMediaController()) notifyListeners();
    }

    @Override
    public void onPlaybackStateChanged() {
        if (updateMediaController()) notifyListeners();
    }
}
