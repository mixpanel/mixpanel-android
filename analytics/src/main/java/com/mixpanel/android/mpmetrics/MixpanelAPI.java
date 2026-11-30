package com.mixpanel.android.mpmetrics;

import android.annotation.TargetApi;
import android.app.Activity;
import android.app.Application;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleOwner;
import androidx.lifecycle.ProcessLifecycleOwner;

import com.mixpanel.android.autocapture.AutocaptureManager;
import com.mixpanel.android.autocapture.ClickEvent;
import com.mixpanel.android.identity.MixpanelIdentity;
import com.mixpanel.android.util.HttpService;
import com.mixpanel.android.util.MPLog;
import com.mixpanel.android.util.MixpanelNetworkErrorListener;
import com.mixpanel.android.util.ProxyServerInteractor;
import com.mixpanel.android.util.RemoteService;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.text.DateFormat;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Set;
import java.util.TimeZone;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Core class for interacting with Mixpanel Analytics.
 *
 * <p>Call {@link #getInstance(Context, String, boolean)} with your main application activity and
 * your Mixpanel API token as arguments an to get an instance you can use to report how users are
 * using your application.
 *
 * <p>Once you have an instance, you can send events to Mixpanel using {@link #track(String,
 * JSONObject)}, and update People Analytics records with {@link #getPeople()}
 *
 * <p>The Mixpanel library will periodically send information to Mixpanel servers, so your
 * application will need to have <code>android.permission.INTERNET</code>. In addition, to preserve
 * battery life, messages to Mixpanel servers may not be sent immediately when you call {@link
 * #track(String)}or {@link People#set(String, Object)}. The library will send messages periodically
 * throughout the lifetime of your application, but you will need to call {@link #flush()} before
 * your application is completely shutdown to ensure all of your events are sent.
 *
 * <p>A typical use-case for the library might look like this:
 *
 * <pre>{@code
 * public class MainActivity extends Activity {
 *      MixpanelAPI mMixpanel;
 *
 *      public void onCreate(Bundle saved) {
 *          mMixpanel = MixpanelAPI.getInstance(this, "YOUR MIXPANEL API TOKEN");
 *          ...
 *      }
 *
 *      public void whenSomethingInterestingHappens(int flavor) {
 *          JSONObject properties = new JSONObject();
 *          properties.put("flavor", flavor);
 *          mMixpanel.track("Something Interesting Happened", properties);
 *          ...
 *      }
 *
 *      public void onDestroy() {
 *          mMixpanel.flush();
 *          super.onDestroy();
 *      }
 * }
 * }</pre>
 *
 * <p>In addition to this documentation, you may wish to take a look at <a
 * href="https://github.com/mixpanel/sample-android-mixpanel-integration">the Mixpanel sample
 * Android application</a>. It demonstrates a variety of techniques, including updating People
 * Analytics records with {@link People} and others.
 *
 * <p>There are also <a href="https://mixpanel.com/docs/">step-by-step getting started documents</a>
 * available at mixpanel.com
 *
 * @see <a href="https://mixpanel.com/docs/integration-libraries/android">getting started
 *     documentation for tracking events</a>
 * @see <a href="https://mixpanel.com/docs/people-analytics/android">getting started documentation
 *     for People Analytics</a>
 * @see <a href="https://github.com/mixpanel/sample-android-mixpanel-integration">The Mixpanel
 *     Android sample application</a>
 */
public class MixpanelAPI implements FeatureFlagDelegate {
    /** String version of the library. */
    public static final String VERSION = MPConfig.VERSION;

    /**
     * You shouldn't instantiate MixpanelAPI objects directly. Use MixpanelAPI.getInstance to get an
     * instance.
     */
    MixpanelAPI(
            Context context,
            Future<SharedPreferences> referrerPreferences,
            String token,
            boolean optOutTrackingDefault,
            JSONObject superProperties,
            boolean trackAutomaticEvents) {
        this(
                context,
                referrerPreferences,
                token,
                MPConfig.getInstance(context, null),
                optOutTrackingDefault,
                superProperties,
                null,
                trackAutomaticEvents);
    }

    /**
     * You shouldn't instantiate MixpanelAPI objects directly. Use MixpanelAPI.getInstance to get an
     * instance.
     */
    MixpanelAPI(
            Context context,
            Future<SharedPreferences> referrerPreferences,
            String token,
            boolean optOutTrackingDefault,
            JSONObject superProperties,
            String instanceName,
            boolean trackAutomaticEvents) {
        this(
                context,
                referrerPreferences,
                token,
                MPConfig.getInstance(context, instanceName),
                optOutTrackingDefault,
                superProperties,
                instanceName,
                trackAutomaticEvents);
    }

    /**
     * You shouldn't instantiate MixpanelAPI objects directly. Use MixpanelAPI.getInstance to get an
     * instance.
     */
    MixpanelAPI(
            Context context,
            Future<SharedPreferences> referrerPreferences,
            String token,
            MPConfig config,
            boolean optOutTrackingDefault,
            JSONObject superProperties,
            String instanceName,
            boolean trackAutomaticEvents) {
        this(
                context,
                referrerPreferences,
                token,
                config,
                new MixpanelOptions.Builder()
                        .optOutTrackingDefault(optOutTrackingDefault)
                        .superProperties(superProperties)
                        .instanceName(instanceName)
                        .build(),
                trackAutomaticEvents);
    }

    /**
     * You shouldn't instantiate MixpanelAPI objects directly. Use MixpanelAPI.getInstance to get an
     * instance.
     */
    MixpanelAPI(
            Context context,
            Future<SharedPreferences> referrerPreferences,
            String token,
            MPConfig config,
            MixpanelOptions options,
            boolean trackAutomaticEvents) {
        mContext = context;
        mToken = token;
        mInstanceName = options.getInstanceName();
        mPeople = new PeopleImpl();
        mAutocapture = new Autocapture();
        mGroups = new HashMap<String, GroupImpl>();
        mConfig = config;
        // Set before the stored preferences load, whose listener sends people updates queued
        // before identify to the endpoint this flag picks
        mHierarchicalGroups = options.isHierarchicalGroups();

        // Apply custom server URL before AnalyticsMessages is created so that early network
        // requests (e.g., ad-blocker checks) use the correct host. ProxyServerInteractor, if
        // provided, is also configured here for custom header injection and response handling.
        if (options.getServerURL() != null) {
            mConfig.setServerURL(options.getServerURL(), options.getProxyServerInteractor());
        }

        mTrackAutomaticEvents = trackAutomaticEvents;

        final Map<String, String> deviceInfo = new HashMap<String, String>();
        deviceInfo.put("$android_lib_version", MPConfig.VERSION);
        deviceInfo.put("$android_os", "Android");
        deviceInfo.put(
                "$android_os_version", Build.VERSION.RELEASE == null ? "UNKNOWN" : Build.VERSION.RELEASE);
        deviceInfo.put(
                "$android_manufacturer", Build.MANUFACTURER == null ? "UNKNOWN" : Build.MANUFACTURER);
        deviceInfo.put("$android_brand", Build.BRAND == null ? "UNKNOWN" : Build.BRAND);
        deviceInfo.put("$android_model", Build.MODEL == null ? "UNKNOWN" : Build.MODEL);
        try {
            final PackageManager manager = mContext.getPackageManager();
            final PackageInfo info = manager.getPackageInfo(mContext.getPackageName(), 0);
            deviceInfo.put("$android_app_version", info.versionName);
            deviceInfo.put("$android_app_version_code", Integer.toString(info.versionCode));
        } catch (final PackageManager.NameNotFoundException e) {
            MPLog.e(LOGTAG, "Exception getting app version name", e);
        }
        mDeviceInfo = Collections.unmodifiableMap(deviceInfo);

        mSessionMetadata = new SessionMetadata();
        mMessages = getAnalyticsMessages();
        mPersistentIdentity =
                getPersistentIdentity(context, referrerPreferences, token, options.getInstanceName(), options.getDeviceIdProvider());
        mEventTimings = mPersistentIdentity.getTimeEvents();

        mFeatureFlagOptions = options.getFeatureFlagOptions();
        mExcludeProperties = mHierarchicalGroups
                ? withoutCompanyId(options.getExcludeProperties())
                : options.getExcludeProperties();
        warnIfStrippingLibProperties(mExcludeProperties);
        // Resolve the effective policy once at init: a persisting policy with non-positive TTL
        // is collapsed to NetworkOnly, since "persist on every fetch but the TTL makes nothing
        // ever serve" does no useful work. Logs a warning when the substitution happens.
        final VariantLookupPolicy variantLookupPolicy =
                VariantLookupPolicy.effective(mFeatureFlagOptions.getVariantLookupPolicy());
        // Always hand the persistence prefs to FeatureFlagManager: non-NetworkOnly policies use
        // it to read/write, and NetworkOnly uses it on init to wipe any stale blob left over
        // from a prior config. The blob lives in the existing stored prefs file so reset() —
        // PersistentIdentity.clearPreferences() — also wipes it for free.
        final Future<SharedPreferences> flagsCachePrefs = sPrefsLoader.loadPreferences(
                context,
                storedPrefsName(token, options.getInstanceName()),
                null);
        mFeatureFlagManager =
                new FeatureFlagManager(
                        mFlagsDelegate,
                        getHttpService(),
                        new FlagsConfig(
                                mFeatureFlagOptions.isEnabled(),
                                mFeatureFlagOptions.getContext(),
                                variantLookupPolicy,
                                mHierarchicalGroups),
                        flagsCachePrefs);

        if (options.isOptOutTrackingDefault()
                && (hasOptedOutTracking() || !mPersistentIdentity.hasOptOutFlag(token))) {
            optOutTracking();
        }

        if (options.getSuperProperties() != null) {
            registerSuperProperties(options.getSuperProperties());
        }

        registerMixpanelActivityLifecycleCallbacks();
        registerForegroundTracking();

        // Enqueue async check to determine if this is the first launch
        // If it is the first launch, the queue job sends FIRST_OPEN event and sets hasLaunched flag
        if (mTrackAutomaticEvents) {
            enqueueFirstLaunchCheck();
        }

        if (sendAppOpen() && mTrackAutomaticEvents) {
            track("$app_open", null);
        }

        if (mPersistentIdentity.isNewVersion(deviceInfo.get("$android_app_version_code"))
                && mTrackAutomaticEvents) {
            try {
                final JSONObject messageProps = new JSONObject();
                messageProps.put(AutomaticEvents.VERSION_UPDATED, deviceInfo.get("$android_app_version"));
                track(AutomaticEvents.APP_UPDATED, messageProps, true);
            } catch (JSONException e) {
            }
        }

        if (!mConfig.getDisableExceptionHandler()) {
            ExceptionHandler.init();
        }

        if (mConfig.getRemoveLegacyResidualFiles()) {
            mMessages.removeResidualImageFiles(new File(mContext.getApplicationInfo().dataDir));
        }

        // Event tracking integration w/ Session Replay SDK requires Android 13 or higher.
        // It is also NOT supported in "Instant" apps
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && !context.getPackageManager().isInstantApp()) {
            BroadcastReceiver sessionReplayReceiver = new SessionReplayBroadcastReceiver(this);
            ContextCompat.registerReceiver(
                    mContext.getApplicationContext(),
                    sessionReplayReceiver,
                    SessionReplayBroadcastReceiver.INTENT_FILTER,
                    ContextCompat.RECEIVER_NOT_EXPORTED);
        }

        // Initialize autocapture if enabled and tracking is not opted out.
        // Null check is the primary gate — null means the caller never opted in.
        // isEnabled() is a secondary check to avoid initializing the machinery
        // when all sub-options (click, rage, dead) are individually disabled.
        AutocaptureOptions autocaptureOptions = options.getAutocaptureOptions();
        if (autocaptureOptions != null && autocaptureOptions.isEnabled()) {
            mAutocaptureOptions = autocaptureOptions;
            if (hasOptedOutTracking()) {
                MPLog.i(LOGTAG, "Autocapture disabled: tracking is opted out");
            } else {
                initializeAutocapture(autocaptureOptions);
            }
        }
    }

    /**
     * Get the instance of MixpanelAPI associated with your Mixpanel project token.
     *
     * <p>Use getInstance to get a reference to a shared instance of MixpanelAPI you can use to send
     * events and People Analytics updates to Mixpanel.
     *
     * <p>getInstance is thread safe, but the returned instance is not, and may be shared with other
     * callers of getInstance. The best practice is to call getInstance, and use the returned
     * MixpanelAPI, object from a single thread (probably the main UI thread of your application).
     *
     * <p>If you do choose to track events from multiple threads in your application, you should
     * synchronize your calls on the instance itself, like so:
     *
     * <pre>{@code
     * MixpanelAPI instance = MixpanelAPI.getInstance(context, token);
     * synchronized(instance) { // Only necessary if the instance will be used in multiple threads.
     *     instance.track(...)
     * }
     * }</pre>
     *
     * @param context The application context you are tracking
     * @param token Your Mixpanel project token. You can get your project token on the Mixpanel web
     *     site, in the settings dialog.
     * @param trackAutomaticEvents Whether or not to collect common mobile events include app
     *     sessions, first app opens, app updated, etc.
     * @return an instance of MixpanelAPI associated with your project
     */
    public static MixpanelAPI getInstance(
            Context context, String token, boolean trackAutomaticEvents) {
        return getInstance(context, token, false, null, null, trackAutomaticEvents);
    }

    /**
     * Get the instance of MixpanelAPI associated with your Mixpanel project token.
     *
     * <p>Use getInstance to get a reference to a shared instance of MixpanelAPI you can use to send
     * events and People Analytics updates to Mixpanel.
     *
     * <p>getInstance is thread safe, but the returned instance is not, and may be shared with other
     * callers of getInstance. The best practice is to call getInstance, and use the returned
     * MixpanelAPI, object from a single thread (probably the main UI thread of your application).
     *
     * <p>If you do choose to track events from multiple threads in your application, you should
     * synchronize your calls on the instance itself, like so:
     *
     * <pre>{@code
     * MixpanelAPI instance = MixpanelAPI.getInstance(context, token);
     * synchronized(instance) { // Only necessary if the instance will be used in multiple threads.
     *     instance.track(...)
     * }
     * }</pre>
     *
     * @param context The application context you are tracking
     * @param token Your Mixpanel project token. You can get your project token on the Mixpanel web
     *     site, in the settings dialog.
     * @param instanceName The name you want to uniquely identify the Mixpanel Instance. It is useful
     *     when you want more than one Mixpanel instance under the same project token
     * @param trackAutomaticEvents Whether or not to collect common mobile events include app
     *     sessions, first app opens, app updated, etc.
     * @return an instance of MixpanelAPI associated with your project
     */
    public static MixpanelAPI getInstance(
            Context context, String token, String instanceName, boolean trackAutomaticEvents) {
        return getInstance(context, token, false, null, instanceName, trackAutomaticEvents);
    }

    /**
     * Get the instance of MixpanelAPI associated with your Mixpanel project token.
     *
     * <p>Use getInstance to get a reference to a shared instance of MixpanelAPI you can use to send
     * events and People Analytics updates to Mixpanel.
     *
     * <p>getInstance is thread safe, but the returned instance is not, and may be shared with other
     * callers of getInstance. The best practice is to call getInstance, and use the returned
     * MixpanelAPI, object from a single thread (probably the main UI thread of your application).
     *
     * <p>If you do choose to track events from multiple threads in your application, you should
     * synchronize your calls on the instance itself, like so:
     *
     * <pre>{@code
     * MixpanelAPI instance = MixpanelAPI.getInstance(context, token);
     * synchronized(instance) { // Only necessary if the instance will be used in multiple threads.
     *     instance.track(...)
     * }
     * }</pre>
     *
     * @param context The application context you are tracking
     * @param token Your Mixpanel project token. You can get your project token on the Mixpanel web
     *     site, in the settings dialog.
     * @param optOutTrackingDefault Whether or not Mixpanel can start tracking by default. See {@link
     *     #optOutTracking()}.
     * @param trackAutomaticEvents Whether or not to collect common mobile events include app
     *     sessions, first app opens, app updated, etc.
     * @return an instance of MixpanelAPI associated with your project
     */
    public static MixpanelAPI getInstance(
            Context context, String token, boolean optOutTrackingDefault, boolean trackAutomaticEvents) {
        return getInstance(context, token, optOutTrackingDefault, null, null, trackAutomaticEvents);
    }

    /**
     * Get the instance of MixpanelAPI associated with your Mixpanel project token.
     *
     * <p>Use getInstance to get a reference to a shared instance of MixpanelAPI you can use to send
     * events and People Analytics updates to Mixpanel.
     *
     * <p>getInstance is thread safe, but the returned instance is not, and may be shared with other
     * callers of getInstance. The best practice is to call getInstance, and use the returned
     * MixpanelAPI, object from a single thread (probably the main UI thread of your application).
     *
     * <p>If you do choose to track events from multiple threads in your application, you should
     * synchronize your calls on the instance itself, like so:
     *
     * <pre>{@code
     * MixpanelAPI instance = MixpanelAPI.getInstance(context, token);
     * synchronized(instance) { // Only necessary if the instance will be used in multiple threads.
     *     instance.track(...)
     * }
     * }</pre>
     *
     * @param context The application context you are tracking
     * @param token Your Mixpanel project token. You can get your project token on the Mixpanel web
     *     site, in the settings dialog.
     * @param optOutTrackingDefault Whether or not Mixpanel can start tracking by default. See {@link
     *     #optOutTracking()}.
     * @param instanceName The name you want to uniquely identify the Mixpanel Instance. It is useful
     *     when you want more than one Mixpanel instance under the same project token.
     * @param trackAutomaticEvents Whether or not to collect common mobile events include app
     *     sessions, first app opens, app updated, etc.
     * @return an instance of MixpanelAPI associated with your project
     */
    public static MixpanelAPI getInstance(
            Context context,
            String token,
            boolean optOutTrackingDefault,
            String instanceName,
            boolean trackAutomaticEvents) {
        return getInstance(
                context, token, optOutTrackingDefault, null, instanceName, trackAutomaticEvents);
    }

    /**
     * Get the instance of MixpanelAPI associated with your Mixpanel project token.
     *
     * <p>Use getInstance to get a reference to a shared instance of MixpanelAPI you can use to send
     * events and People Analytics updates to Mixpanel.
     *
     * <p>getInstance is thread safe, but the returned instance is not, and may be shared with other
     * callers of getInstance. The best practice is to call getInstance, and use the returned
     * MixpanelAPI, object from a single thread (probably the main UI thread of your application).
     *
     * <p>If you do choose to track events from multiple threads in your application, you should
     * synchronize your calls on the instance itself, like so:
     *
     * <pre>{@code
     * MixpanelAPI instance = MixpanelAPI.getInstance(context, token);
     * synchronized(instance) { // Only necessary if the instance will be used in multiple threads.
     *     instance.track(...)
     * }
     * }</pre>
     *
     * @param context The application context you are tracking
     * @param token Your Mixpanel project token. You can get your project token on the Mixpanel web
     *     site, in the settings dialog.
     * @param superProperties A JSONObject containing super properties to register.
     * @param trackAutomaticEvents Whether or not to collect common mobile events include app
     *     sessions, first app opens, app updated, etc.
     * @return an instance of MixpanelAPI associated with your project
     */
    public static MixpanelAPI getInstance(
            Context context, String token, JSONObject superProperties, boolean trackAutomaticEvents) {
        return getInstance(context, token, false, superProperties, null, trackAutomaticEvents);
    }

    /**
     * Get the instance of MixpanelAPI associated with your Mixpanel project token.
     *
     * <p>Use getInstance to get a reference to a shared instance of MixpanelAPI you can use to send
     * events and People Analytics updates to Mixpanel.
     *
     * <p>getInstance is thread safe, but the returned instance is not, and may be shared with other
     * callers of getInstance. The best practice is to call getInstance, and use the returned
     * MixpanelAPI, object from a single thread (probably the main UI thread of your application).
     *
     * <p>If you do choose to track events from multiple threads in your application, you should
     * synchronize your calls on the instance itself, like so:
     *
     * <pre>{@code
     * MixpanelAPI instance = MixpanelAPI.getInstance(context, token);
     * synchronized(instance) { // Only necessary if the instance will be used in multiple threads.
     *     instance.track(...)
     * }
     * }</pre>
     *
     * @param context The application context you are tracking
     * @param token Your Mixpanel project token. You can get your project token on the Mixpanel web
     *     site, in the settings dialog.
     * @param superProperties A JSONObject containing super properties to register.
     * @param instanceName The name you want to uniquely identify the Mixpanel Instance. It is useful
     *     when you want more than one Mixpanel instance under the same project token
     * @param trackAutomaticEvents Whether or not to collect common mobile events include app
     *     sessions, first app opens, app updated, etc.
     * @return an instance of MixpanelAPI associated with your project
     */
    public static MixpanelAPI getInstance(
            Context context,
            String token,
            JSONObject superProperties,
            String instanceName,
            boolean trackAutomaticEvents) {
        return getInstance(context, token, false, superProperties, instanceName, trackAutomaticEvents);
    }

    /**
     * Get the instance of MixpanelAPI associated with your Mixpanel project token.
     *
     * <p>Use getInstance to get a reference to a shared instance of MixpanelAPI you can use to send
     * events and People Analytics updates to Mixpanel.
     *
     * <p>getInstance is thread safe, but the returned instance is not, and may be shared with other
     * callers of getInstance. The best practice is to call getInstance, and use the returned
     * MixpanelAPI, object from a single thread (probably the main UI thread of your application).
     *
     * <p>If you do choose to track events from multiple threads in your application, you should
     * synchronize your calls on the instance itself, like so:
     *
     * <pre>{@code
     * MixpanelAPI instance = MixpanelAPI.getInstance(context, token);
     * synchronized(instance) { // Only necessary if the instance will be used in multiple threads.
     *     instance.track(...)
     * }
     * }</pre>
     *
     * @param context The application context you are tracking
     * @param token Your Mixpanel project token. You can get your project token on the Mixpanel web
     *     site, in the settings dialog.
     * @param optOutTrackingDefault Whether or not Mixpanel can start tracking by default. See {@link
     *     #optOutTracking()}.
     * @param superProperties A JSONObject containing super properties to register.
     * @param instanceName The name you want to uniquely identify the Mixpanel Instance. It is useful
     *     when you want more than one Mixpanel instance under the same project token
     * @param trackAutomaticEvents Whether or not to collect common mobile events include app
     *     sessions, first app opens, app updated, etc.
     * @return an instance of MixpanelAPI associated with your project
     */
    public static MixpanelAPI getInstance(
            Context context,
            String token,
            boolean optOutTrackingDefault,
            JSONObject superProperties,
            String instanceName,
            boolean trackAutomaticEvents) {
        MixpanelOptions options =
                new MixpanelOptions.Builder()
                        .instanceName(instanceName)
                        .optOutTrackingDefault(optOutTrackingDefault)
                        .superProperties(superProperties)
                        .build();
        return getInstance(context, token, trackAutomaticEvents, options);
    }

    /**
     * Get the instance of MixpanelAPI associated with your Mixpanel project token and configured with
     * the provided options.
     *
     * <p>Use getInstance to get a reference to a shared instance of MixpanelAPI you can use to send
     * events and People Analytics updates to Mixpanel. This overload allows for more detailed
     * configuration via the {@link MixpanelOptions} parameter.
     *
     * <p>getInstance is thread safe, but the returned instance is not, and may be shared with other
     * callers of getInstance. The best practice is to call getInstance, and use the returned
     * MixpanelAPI, object from a single thread (probably the main UI thread of your application).
     *
     * <p>If you do choose to track events from multiple threads in your application, you should
     * synchronize your calls on the instance itself, like so:
     *
     * <pre>{@code
     * MixpanelAPI instance = MixpanelAPI.getInstance(context, token, true, options);
     * synchronized(instance) { // Only necessary if the instance will be used in multiple threads.
     * instance.track(...)
     * }
     * }</pre>
     *
     * @param context The application context you are tracking.
     * @param token Your Mixpanel project token. You can get your project token on the Mixpanel web
     *     site, in the settings dialog.
     * @param trackAutomaticEvents Whether or not to collect common mobile events such as app
     *     sessions, first app opens, app updates, etc.
     * @param options An instance of {@link MixpanelOptions} to configure the MixpanelAPI instance.
     *     This allows setting options like {@code optOutTrackingDefault}, {@code superProperties},
     *     and {@code instanceName}. Other options within MixpanelOptions may be used by other SDK
     *     features if applicable.
     * @return an instance of MixpanelAPI associated with your project and configured with the
     *     specified options.
     */
    public static MixpanelAPI getInstance(
            Context context, String token, boolean trackAutomaticEvents, MixpanelOptions options) {
        if (null == token || null == context) {
            return null;
        }
        synchronized (sInstanceMap) {
            final Context appContext = context.getApplicationContext();

            if (null == sReferrerPrefs) {
                sReferrerPrefs = sPrefsLoader.loadPreferences(context, MPConfig.REFERRER_PREFS_NAME, null);
            }
            String instanceKey = MPConfig.resolveInstanceKey(options.getInstanceName(), token);
            Map<Context, MixpanelAPI> instances = sInstanceMap.get(instanceKey);
            if (null == instances) {
                instances = new HashMap<Context, MixpanelAPI>();
                sInstanceMap.put(instanceKey, instances);
            }

            MixpanelAPI instance = instances.get(appContext);
            if (null == instance && ConfigurationChecker.checkBasicConfiguration(appContext)) {
                instance =
                        new MixpanelAPI(
                                appContext,
                                sReferrerPrefs,
                                token,
                                MPConfig.getInstance(context, options.getInstanceName()),
                                options,
                                trackAutomaticEvents);
                registerAppLinksListeners(context, instance);
                instances.put(appContext, instance);
            }

            checkIntentForInboundAppLink(context);

            return instance;
        }
    }

    /**
     * Controls whether to automatically send the client IP Address as part of event tracking.
     *
     * <p>With an IP address, geo-location is possible down to neighborhoods within a city, although
     * the Mixpanel Dashboard will just show you city level location specificity.
     *
     * @param useIpAddressForGeolocation If true, automatically send the client IP Address. Defaults
     *     to true.
     */
    public void setUseIpAddressForGeolocation(boolean useIpAddressForGeolocation) {
        mConfig.setUseIpAddressForGeolocation(useIpAddressForGeolocation);
    }

    /**
     * Set a backup host for failover when the primary Mixpanel API is unreachable. This allows the
     * SDK to automatically retry failed requests to an alternative endpoint.
     *
     * <p>When a request to the primary Mixpanel API fails, the SDK will automatically attempt to send
     * the same request to the backup host. This improves data collection reliability in environments
     * where the primary API may be blocked or unreachable.
     *
     * @param backupHost The backup host URL (e.g., "backup.mixpanel.com"). Pass null to disable
     *     backup host failover.
     */
    public void setBackupHost(String backupHost) {
        mConfig.setBackupHost(backupHost);
    }

    /**
     * Controls whether to enable the run time debug logging
     *
     * @param enableLogging If true, emit more detailed log messages. Defaults to false
     */
    public void setEnableLogging(boolean enableLogging) {
        mConfig.setEnableLogging(enableLogging);
    }

    /**
     * Set maximum number of events/updates to send in a single network request
     *
     * @param flushBatchSize int, the number of events to be flushed at a time, defaults to 50
     */
    public void setFlushBatchSize(int flushBatchSize) {
        mConfig.setFlushBatchSize(flushBatchSize);
    }

    /**
     * Get maximum number of events/updates to send in a single network request
     *
     * @return the integer number of events to be flushed at a time
     */
    public int getFlushBatchSize() {
        return mConfig.getFlushBatchSize();
    }

    /**
     * Set whether the request payload should be GZIP-compressed before being sent.
     *
     * @param shouldGzipRequestPayload boolean, true to enable GZIP compression, false otherwise.
     */
    public void setShouldGzipRequestPayload(boolean shouldGzipRequestPayload) {
        mConfig.setShouldGzipRequestPayload(shouldGzipRequestPayload);
    }

    /**
     * Get whether the request payload is currently set to be GZIP-compressed.
     *
     * @return boolean, whether GZIP compression is enabled
     */
    public boolean shouldGzipRequestPayload() {
        return mConfig.shouldGzipRequestPayload();
    }

    /**
     * Set an integer number of bytes, the maximum size limit to the Mixpanel database.
     *
     * @param maximumDatabaseLimit an integer number of bytes, the maximum size limit to the Mixpanel
     *     database.
     */
    public void setMaximumDatabaseLimit(int maximumDatabaseLimit) {
        mConfig.setMaximumDatabaseLimit(maximumDatabaseLimit);
    }

    /**
     * Get the maximum size limit to the Mixpanel database.
     *
     * @return an integer number of bytes, the maximum size limit to the Mixpanel database.
     */
    public int getMaximumDatabaseLimit() {
        return mConfig.getMaximumDatabaseLimit();
    }

    /**
     * Set the base URL used for Mixpanel API requests. Useful if you need to proxy Mixpanel requests.
     * Defaults to https://api.mixpanel.com. To route data to Mixpanel's EU servers, set to
     * https://api-eu.mixpanel.com
     *
     * @param serverURL the base URL used for Mixpanel API requests
     */
    public void setServerURL(String serverURL) {
        mConfig.setServerURL(serverURL);
    }

    /**
     * Set the base URL used for Mixpanel API requests. Useful if you need to proxy Mixpanel requests.
     * Defaults to https://api.mixpanel.com. To route data to Mixpanel's EU servers, set to
     * https://api-eu.mixpanel.com
     *
     * @param serverURL the base URL used for Mixpanel API requests
     * @param callback the callback for mixpanel proxy server api headers and status
     */
    public void setServerURL(String serverURL, ProxyServerInteractor callback) {
        mConfig.setServerURL(serverURL, callback);
    }

    /**
     * Set the listener for network errors.
     *
     * @param listener
     */
    public void setNetworkErrorListener(MixpanelNetworkErrorListener listener) {
        AnalyticsMessages.getInstance(mContext, mConfig, mToken).setNetworkErrorListener(listener);
    }

    public Boolean getTrackAutomaticEvents() {
        return mTrackAutomaticEvents;
    }

    /**
     * This function creates a distinct_id alias from alias to distinct_id. If distinct_id is null,
     * then it will create an alias to the current events distinct_id, which may be the distinct_id
     * randomly generated by the Mixpanel library before {@link #identify(String)} is called.
     *
     * <p>This call does not identify the user after. You must still call {@link #identify(String)} if
     * you wish the new alias to be used for Events and People.
     *
     * <p>A hierarchical groups project identifies a user by their company and user id, which an
     * alias of one distinct id to another can't express, so this is dropped with an error log there.
     * Use {@link #identify(MixpanelIdentity)} instead.
     *
     * @param alias the new value that should represent distinct_id.
     * @param distinct_id the old distinct_id that alias will be mapped to.
     */
    public void alias(String alias, String distinct_id) {
        if (hasOptedOutTracking()) return;
        if (mHierarchicalGroups) {
            MPLog.e(
                    LOGTAG,
                    "alias is not supported for hierarchical groups projects, which identify a user by "
                            + "company and user id. Use identify(new MixpanelIdentity(userId, companyId)). "
                            + "The alias was dropped.");
            return;
        }
        if (distinct_id == null) {
            distinct_id = getDistinctId();
        }
        if (alias.equals(distinct_id)) {
            MPLog.w(
                    LOGTAG,
                    "Attempted to alias identical distinct_ids "
                            + alias
                            + ". Alias message will not be sent.");
            return;
        }
        try {
            final JSONObject j = new JSONObject();
            j.put("alias", alias);
            j.put("distinct_id", distinct_id);
            track("$create_alias", j);
        } catch (final JSONException e) {
            MPLog.e(LOGTAG, "Failed to alias", e);
        }
        flush();
    }

    /**
     * Equivalent to {@link #identify(String, boolean)} with a true argument for usePeople.
     *
     * <p>By default, this method will also associate future calls to {@link People#set(JSONObject)},
     * {@link People#increment(Map)}, {@link People#append(String, Object)}, etc... with a particular
     * People Analytics user with the distinct id. If you do not want to do that, you must call {@link
     * #identify(String, boolean)} with false for second argument. NOTE: This behavior changed in
     * version 6.2.0, previously {@link People#identify(String)} had to be called separately.
     *
     * <p>Not supported on a hierarchical groups project, where it is logged and ignored. Use {@link
     * #identify(MixpanelIdentity)} with the user's company instead.
     *
     * @param distinctId a string uniquely identifying this user. Events sent to Mixpanel or Users
     *     identified using the same distinct id will be considered associated with the same
     *     visitor/customer for retention and funnel reporting, so be sure that the given value is
     *     globally unique for each individual user you intend to track.
     */
    public void identify(String distinctId) {
        identify(distinctId, true);
    }

    /**
     * Associate all future calls to {@link #track(String, JSONObject)} with the user identified by
     * the given distinct id.
     *
     * <p>Calls to {@link #track(String, JSONObject)} made before corresponding calls to identify will
     * use an anonymous locally generated distinct id, which means it is best to call identify early
     * to ensure that your Mixpanel funnels and retention analytics can continue to track the user
     * throughout their lifetime. We recommend calling identify when the user authenticates.
     *
     * <p>Once identify is called, the local distinct id persists across restarts of your application.
     *
     * <p>Not supported on a hierarchical groups project, which identifies a user by company and user
     * id, so it is logged and ignored there. Use {@link #identify(MixpanelIdentity)} instead.
     *
     * @param distinctId a string uniquely identifying this user. Events sent to Mixpanel using the
     *     same disinct id will be considered associated with the same visitor/customer for retention
     *     and funnel reporting, so be sure that the given value is globally unique for each
     *     individual user you intend to track.
     * @param usePeople boolean indicating whether or not to also call {@link People#identify(String)}
     */
    public void identify(String distinctId, boolean usePeople) {
        if (mHierarchicalGroups) {
            MPLog.e(
                    LOGTAG,
                    "identify(String) is not supported for hierarchical groups projects, which identify a "
                            + "user by company and user id. Use identify(new MixpanelIdentity(userId, companyId)). "
                            + "Nothing was identified.");
            return;
        }
        identify(distinctId, null, usePeople);
    }

    /**
     * Associates all future events and {@link People} updates with the given identity.
     *
     * <p>On a project that uses hierarchical groups, enabled with {@link
     * MixpanelOptions.Builder#hierarchicalGroups(boolean)}, identify with both a user and a company.
     * Mixpanel builds the user's distinct id from {@code $company_id} and {@code $user_id}, so the
     * company is part of the user's identity: the same user id in two companies is two users. Every
     * later event carries {@code $company_id} beside {@code $user_id} and {@code $device_id}, and
     * {@link People} updates go to that company's {@code $user_id} group profile. Both ids persist
     * across restarts until the next identify or {@link #reset()}.
     *
     * <pre>{@code
     * mixpanel.identify(new MixpanelIdentity("user_123", "acme"));
     * }</pre>
     *
     * <p>Calling this with the current user and a different company is an identity change, as
     * switching users is. No {@code $identify} event is tracked: Mixpanel ties the device to the
     * user from the {@code $device_id}, {@code $user_id} and {@code $company_id} on later events.
     * An identity without both a user id and a company id is logged and ignored.
     *
     * <p>On any other project Mixpanel ignores {@code $company_id}, so an identity that names a
     * company is logged and ignored rather than attributed without it. An identity with a null or
     * empty user id is also logged and ignored.
     *
     * <p>The SDK owns the device id, which stays the same across identifies so earlier anonymous
     * activity follows the user. A {@code deviceId} on the identity is ignored, with a warning when
     * it differs from {@link #getAnonymousId()}; set the device id with {@link
     * MixpanelOptions.Builder#deviceIdProvider(DeviceIdProvider)}.
     *
     * @param identity the user, and on a hierarchical groups project their company
     */
    public void identify(@NonNull MixpanelIdentity identity) {
        if (hasOptedOutTracking()) return;
        if (identity == null) {
            MPLog.e(LOGTAG, "Can't identify with a null MixpanelIdentity.");
            return;
        }
        final String identityError = identityError(identity);
        if (identityError != null) {
            MPLog.e(LOGTAG, identityError + " Nothing was identified.");
            return;
        }
        final String userId = identity.getUserId();
        final String companyId = identity.getCompanyId();
        final String deviceId = identity.getDeviceId();
        if (deviceId != null && !deviceId.equals(getAnonymousId())) {
            MPLog.w(
                    LOGTAG,
                    "Ignoring deviceId " + deviceId + " on " + identity + ". The SDK owns the device id ("
                            + getAnonymousId() + ") so earlier anonymous events follow the user; set it "
                            + "with MixpanelOptions.Builder.deviceIdProvider().");
        }
        identify(userId, companyId, true);
    }

    // Why an identity can't be used on this project, or null when it can. Callers add what was dropped.
    @Nullable
    private String identityError(@NonNull MixpanelIdentity identity) {
        final String userId = identity.getUserId();
        final String companyId = identity.getCompanyId();
        if (mHierarchicalGroups) {
            if (isBlankId(userId) || isBlankId(companyId)) {
                return "Can't identify " + identity + ": hierarchical groups projects identify a user by "
                        + "company and user id, so both are required.";
            }
            if (userId.contains("|") || companyId.contains("|")) {
                return "Can't identify " + identity + ": hierarchical groups projects reserve '|', so a user "
                        + "or company id can't contain it.";
            }
        } else {
            if (isBlankId(userId)) {
                return "Can't identify " + identity + " without a user id.";
            }
            if (companyId != null) {
                return "Can't identify " + identity + ": a company requires hierarchicalGroups(true) in "
                        + "MixpanelOptions. Mixpanel ignores $company_id on other projects.";
            }
        }
        if (userId.startsWith("$device:")) {
            return "Can't identify " + identity + ": a user id can't start with '$device:'.";
        }
        return null;
    }

    // A whitespace-only id is as missing as an empty one
    private static boolean isBlankId(@Nullable String id) {
        return id == null || id.trim().isEmpty();
    }

    private void identify(String distinctId, String companyId, boolean usePeople) {
        if (hasOptedOutTracking()) return;
        if (distinctId == null) {
            MPLog.e(LOGTAG, "Can't identify with null distinct_id.");
            return;
        }
        synchronized (mPersistentIdentity) {
            String currentEventsDistinctId = mPersistentIdentity.getEventsDistinctId();
            boolean userChanged = !distinctId.equals(currentEventsDistinctId);
            // A user in another company is another user, so a new company is an identity change.
            boolean companyChanged = mHierarchicalGroups && companyId != null
                    && !companyId.equals(mPersistentIdentity.getEventsCompanyId());
            if (userChanged || companyChanged) {
                if (distinctId.startsWith("$device:")) {
                    MPLog.e(LOGTAG, "Can't identify with '$device:' distinct_id.");
                    return;
                }

                if (mHierarchicalGroups) {
                    mPersistentIdentity.setEventsCompanyId(companyId);
                }
                mPersistentIdentity.setEventsDistinctId(distinctId);
                mPersistentIdentity.setAnonymousIdIfAbsent(currentEventsDistinctId);
                mPersistentIdentity.markEventsUserIdPresent();
                // Ensure app has previously launched in foreground before network call.
                if (mHasAppForegrounded.get()) {
                    // Distinct ID just changed — clear in-memory feature-flag state from the
                    // prior identity (and bump the fetch generation so any in-flight fetch is
                    // discarded) before loading flags under the new identity.
                    mFeatureFlagManager.reset();
                    mFeatureFlagManager.loadFlags();
                }
                // A hierarchical groups project ties the device to the user from the identity keys
                // on later events, so it has no $identify
                if (!mHierarchicalGroups) {
                    try {
                        JSONObject identifyPayload = new JSONObject();
                        identifyPayload.put("$anon_distinct_id", currentEventsDistinctId);
                        track("$identify", identifyPayload);
                    } catch (JSONException e) {
                        MPLog.e(LOGTAG, "Could not track $identify event");
                    }
                }
            }

            if (usePeople) {
                mPeople.identify_people(distinctId);
            }
        }
    }

    /**
     * Begin timing of an event. Calling timeEvent("Thing") will not send an event, but when you
     * eventually call track("Thing"), your tracked event will be sent with a "$duration" property,
     * representing the number of seconds between your calls.
     *
     * @param eventName the name of the event to track with timing.
     */
    public void timeEvent(final String eventName) {
        if (hasOptedOutTracking()) return;
        final long writeTime = System.currentTimeMillis();
        synchronized (mEventTimings) {
            mEventTimings.put(eventName, writeTime);
            mPersistentIdentity.addTimeEvent(eventName, writeTime);
        }
    }

    /** Clears all current event timings. */
    public void clearTimedEvents() {
        synchronized (mEventTimings) {
            mEventTimings.clear();
            mPersistentIdentity.clearTimedEvents();
        }
    }

    /**
     * Clears the event timing for an event.
     *
     * @param eventName the name of the timed event to clear.
     */
    public void clearTimedEvent(final String eventName) {
        synchronized (mEventTimings) {
            mEventTimings.remove(eventName);
            mPersistentIdentity.removeTimedEvent(eventName);
        }
    }

    /**
     * Retrieves the time elapsed for the named event since timeEvent() was called.
     *
     * @param eventName the name of the event to be tracked that was previously called with
     *     timeEvent()
     * @return Time elapsed since {@link #timeEvent(String)} was called for the given eventName.
     */
    public double eventElapsedTime(final String eventName) {
        final long currentTime = System.currentTimeMillis();
        Long startTime;
        synchronized (mEventTimings) {
            startTime = mEventTimings.get(eventName);
        }
        return startTime == null ? 0 : (double) ((currentTime - startTime) / 1000);
    }

    /**
     * Track an event.
     *
     * <p>Every call to track eventually results in a data point sent to Mixpanel. These data points
     * are what are measured, counted, and broken down to create your Mixpanel reports. Events have a
     * string name, and an optional set of name/value pairs that describe the properties of that
     * event.
     *
     * @param eventName The name of the event to send
     * @param properties A Map containing the key value pairs of the properties to include in this
     *     event. Pass null if no extra properties exist.
     *     <p>See also {@link #track(String, org.json.JSONObject)}
     */
    public void trackMap(String eventName, Map<String, Object> properties) {
        if (hasOptedOutTracking()) return;
        if (null == properties) {
            track(eventName, null);
        } else {
            try {
                track(eventName, new JSONObject(properties));
            } catch (NullPointerException e) {
                MPLog.w(LOGTAG, "Can't have null keys in the properties of trackMap!");
            }
        }
    }

    /**
     * Track an event with specific groups.
     *
     * <p>Every call to track eventually results in a data point sent to Mixpanel. These data points
     * are what are measured, counted, and broken down to create your Mixpanel reports. Events have a
     * string name, and an optional set of name/value pairs that describe the properties of that
     * event. Group key/value pairs are upserted into the property map before tracking.
     *
     * @param eventName The name of the event to send
     * @param properties A Map containing the key value pairs of the properties to include in this
     *     event. Pass null if no extra properties exist.
     * @param groups A Map containing the group key value pairs for this event.
     *     <p>See also {@link #track(String, org.json.JSONObject)}, {@link #trackMap(String, Map)}
     */
    public void trackWithGroups(
            String eventName, Map<String, Object> properties, Map<String, Object> groups) {
        if (hasOptedOutTracking()) return;

        if (mHierarchicalGroups && null != groups) {
            for (Entry<String, Object> e : groups.entrySet()) {
                if (isGroupList(e.getValue())) {
                    MPLog.e(
                            LOGTAG,
                            "trackWithGroups with a list is not supported for hierarchical groups projects, which "
                                    + "allow one " + e.getKey() + " per user. Use one group id per key. The event "
                                    + "was dropped.");
                    return;
                }
            }
        }

        if (null == groups) {
            trackMap(eventName, properties);
        } else if (null == properties) {
            trackMap(eventName, groups);
        } else {
            for (Entry<String, Object> e : groups.entrySet()) {
                if (e.getValue() != null) {
                    properties.put(e.getKey(), e.getValue());
                }
            }

            trackMap(eventName, properties);
        }
    }

    /**
     * Track an event.
     *
     * <p>Every call to track eventually results in a data point sent to Mixpanel. These data points
     * are what are measured, counted, and broken down to create your Mixpanel reports. Events have a
     * string name, and an optional set of name/value pairs that describe the properties of that
     * event.
     *
     * @param eventName The name of the event to send
     * @param properties A JSONObject containing the key value pairs of the properties to include in
     *     this event. Pass null if no extra properties exist.
     */
    public void track(String eventName, JSONObject properties) {
        if (hasOptedOutTracking()) return;
        track(eventName, properties, false);
    }

    /**
     * Equivalent to {@link #track(String, JSONObject)} with a null argument for properties. Consider
     * adding properties to your tracking to get the best insights and experience from Mixpanel.
     *
     * @param eventName the name of the event to send
     */
    public void track(String eventName) {
        if (hasOptedOutTracking()) return;
        track(eventName, null);
    }

    /**
     * Return the Autocapture instance associated with this MixpanelAPI instance.
     * Use this to track autocapture events such as screen views and screen leaves.
     *
     * @return an instance of {@link Autocapture}
     */
    public Autocapture getAutocapture() {
        return mAutocapture;
    }

    /**
     * Returns the AutocaptureManager instance, or null if autocapture is not configured.
     * Package-private for testing.
     */
    AutocaptureManager getAutocaptureManager() {
        return mAutocaptureManager;
    }

    /**
     * Initializes the autocapture functionality with the provided options.
     *
     * <p>Autocapture automatically tracks user interactions (clicks, rage clicks, dead clicks)
     * without requiring manual instrumentation.
     *
     * @param options The autocapture configuration options.
     */
    private void initializeAutocapture(AutocaptureOptions options) {
        try {
            mAutocaptureManager = new AutocaptureManager(
                mContext,
                options,
                mAutocapture
            );
            mAutocaptureManager.start();
            MPLog.d(LOGTAG, "Autocapture initialized");
        } catch (Exception e) {
            MPLog.e(LOGTAG, "Failed to initialize autocapture", e);
        }
    }

     /**
     * Push all queued Mixpanel events and People Analytics changes to Mixpanel servers.
     *
     * <p>Events and People messages are pushed gradually throughout the lifetime of your application.
     * This means that to ensure that all messages are sent to Mixpanel when your application is shut
     * down, you will need to call flush() to let the Mixpanel library know it should send all
     * remaining messages to the server. We strongly recommend placing a call to flush() in the
     * onDestroy() method of your main application activity.
     */
    public void flush() {
        if (hasOptedOutTracking()) return;
        mMessages.postToServer(new AnalyticsMessages.MixpanelDescription(mToken));
    }

    /**
     * Returns a json object of the user's current super properties
     *
     * <p>SuperProperties are a collection of properties that will be sent with every event to
     * Mixpanel, and persist beyond the lifetime of your application.
     *
     * @return Super properties for this Mixpanel instance.
     */
    public JSONObject getSuperProperties() {
        JSONObject ret = new JSONObject();
        mPersistentIdentity.addSuperPropertiesToObject(ret);
        return ret;
    }

    /**
     * Returns the distinct id Mixpanel resolves the current user to. Before any calls to
     * {@link #identify(String)} or {@link #identify(MixpanelIdentity)}, this is {@code $device:}
     * followed by the device id.
     *
     * <p>This should not be used on a hierarchical groups project, where a user is identified by
     * their company and user id: use {@link #getIdentity()} instead. It logs a warning there, and
     * returns Mixpanel's best match for the current user.
     *
     * @return The distinct id that uniquely identifies the current user.
     * @see #identify(String)
     */
    public String getDistinctId() {
        if (mHierarchicalGroups) {
            MPLog.w(
                    LOGTAG,
                    "getDistinctId() should not be used on a hierarchical groups project, which "
                            + "identifies a user by company and user id. Use getIdentity() instead.");
        }
        return resolveDistinctId();
    }

    // getDistinctId() without the hierarchical groups warning, for the SDK's own use
    private String resolveDistinctId() {
        final String eventsDistinctId = mPersistentIdentity.getEventsDistinctId();
        if (!mHierarchicalGroups) {
            return eventsDistinctId;
        }
        synchronized (mPersistentIdentity) {
            final String userId = getUserId();
            if (userId == null) {
                // Anonymous, so already $device:{deviceId}
                return eventsDistinctId;
            }
            final String companyId = mPersistentIdentity.getEventsCompanyId();
            if (companyId != null) {
                return "$company:" + companyId + "|$user:" + userId;
            }
            // Mixpanel ignores a user id without a company while the event carries a device id
            final String anonymousId = getAnonymousId();
            return anonymousId != null ? "$device:" + anonymousId : eventsDistinctId;
        }
    }

    /**
     * Returns the anonymoous id currently being used to uniquely identify the device and all with
     * events sent using {@link #track(String, JSONObject)} will have this id as a device id
     *
     * @return The device id associated with event tracking
     */
    public String getAnonymousId() {
        return mPersistentIdentity.getAnonymousId();
    }

    /**
     * Returns the user id with which identify is called and all the with events sent using {@link
     * #track(String, JSONObject)} will have this id as a user id
     *
     * @return The user id associated with event tracking
     */
    protected String getUserId() {
        return mPersistentIdentity.getEventsUserId();
    }

    /**
     * Returns who events are currently attributed to: the identified user, their company on a
     * hierarchical groups project, and the device id. Pass it to other Mixpanel SDKs, such as
     * Session Replay, so their data resolves to the same user:
     *
     * <pre>{@code
     * MPSessionReplay.getInstance().identify(mixpanel.getIdentity());
     * }</pre>
     *
     * <p>Before {@link #identify(MixpanelIdentity)} the user id is null and only the device id is
     * set. The returned identity is a snapshot and does not change after a later identify or {@link
     * #reset()}.
     *
     * @return the current identity
     */
    @NonNull
    public MixpanelIdentity getIdentity() {
        synchronized (mPersistentIdentity) {
            return new MixpanelIdentity(
                    getUserId(), mPersistentIdentity.getEventsCompanyId(), getAnonymousId());
        }
    }

    /**
     * Retrieves the Mixpanel project token.
     *
     * @return The Mixpanel project token currently being used.
     */
    public String getToken() {
        return mToken;
    }

    /**
     * Retrieves the Mixpanel configuration object.
     *
     * @return The current {@link MPConfig} object containing Mixpanel settings.
     */
    public MPConfig getMPConfig() {
        return mConfig;
    }

    /**
     * Register properties that will be sent with every subsequent call to {@link #track(String,
     * JSONObject)}.
     *
     * <p>SuperProperties are a collection of properties that will be sent with every event to
     * Mixpanel, and persist beyond the lifetime of your application.
     *
     * <p>Setting a superProperty with registerSuperProperties will store a new superProperty,
     * possibly overwriting any existing superProperty with the same name (to set a superProperty only
     * if it is currently unset, use {@link #registerSuperPropertiesOnce(JSONObject)})
     *
     * <p>SuperProperties will persist even if your application is taken completely out of memory. to
     * remove a superProperty, call {@link #unregisterSuperProperty(String)} or {@link
     * #clearSuperProperties()}
     *
     * @param superProperties A Map containing super properties to register
     *     <p>See also {@link #registerSuperProperties(org.json.JSONObject)}
     */
    public void registerSuperPropertiesMap(Map<String, Object> superProperties) {
        if (hasOptedOutTracking()) return;
        if (null == superProperties) {
            MPLog.e(LOGTAG, "registerSuperPropertiesMap does not accept null properties");
            return;
        }

        try {
            registerSuperProperties(new JSONObject(superProperties));
        } catch (NullPointerException e) {
            MPLog.w(LOGTAG, "Can't have null keys in the properties of registerSuperPropertiesMap");
        }
    }

    /**
     * Register properties that will be sent with every subsequent call to {@link #track(String,
     * JSONObject)}.
     *
     * <p>SuperProperties are a collection of properties that will be sent with every event to
     * Mixpanel, and persist beyond the lifetime of your application.
     *
     * <p>Setting a superProperty with registerSuperProperties will store a new superProperty,
     * possibly overwriting any existing superProperty with the same name (to set a superProperty only
     * if it is currently unset, use {@link #registerSuperPropertiesOnce(JSONObject)})
     *
     * <p>SuperProperties will persist even if your application is taken completely out of memory. to
     * remove a superProperty, call {@link #unregisterSuperProperty(String)} or {@link
     * #clearSuperProperties()}
     *
     * @param superProperties A JSONObject containing super properties to register
     * @see #registerSuperPropertiesOnce(JSONObject)
     * @see #unregisterSuperProperty(String)
     * @see #clearSuperProperties()
     */
    public void registerSuperProperties(JSONObject superProperties) {
        if (hasOptedOutTracking()) return;
        if (refuseCompanyIdKey("registerSuperProperties", namesCompanyId(superProperties))) return;
        mPersistentIdentity.registerSuperProperties(superProperties);
    }

    /**
     * Remove a single superProperty, so that it will not be sent with future calls to {@link
     * #track(String, JSONObject)}.
     *
     * <p>If there is a superProperty registered with the given name, it will be permanently removed
     * from the existing superProperties. To clear all superProperties, use {@link
     * #clearSuperProperties()}
     *
     * @param superPropertyName name of the property to unregister
     * @see #registerSuperProperties(JSONObject)
     */
    public void unregisterSuperProperty(String superPropertyName) {
        if (hasOptedOutTracking()) return;
        if (refuseCompanyIdKey("unregisterSuperProperty", COMPANY_ID_GROUP_KEY.equals(superPropertyName))) {
            return;
        }
        mPersistentIdentity.unregisterSuperProperty(superPropertyName);
    }

    /**
     * Register super properties for events, only if no other super property with the same names has
     * already been registered.
     *
     * <p>Calling registerSuperPropertiesOnce will never overwrite existing properties.
     *
     * @param superProperties A Map containing the super properties to register.
     *     <p>See also {@link #registerSuperPropertiesOnce(org.json.JSONObject)}
     */
    public void registerSuperPropertiesOnceMap(Map<String, Object> superProperties) {
        if (hasOptedOutTracking()) return;
        if (null == superProperties) {
            MPLog.e(LOGTAG, "registerSuperPropertiesOnceMap does not accept null properties");
            return;
        }

        try {
            registerSuperPropertiesOnce(new JSONObject(superProperties));
        } catch (NullPointerException e) {
            MPLog.w(LOGTAG, "Can't have null keys in the properties of registerSuperPropertiesOnce!");
        }
    }

    /**
     * Register super properties for events, only if no other super property with the same names has
     * already been registered.
     *
     * <p>Calling registerSuperPropertiesOnce will never overwrite existing properties.
     *
     * @param superProperties A JSONObject containing the super properties to register.
     * @see #registerSuperProperties(JSONObject)
     */
    public void registerSuperPropertiesOnce(JSONObject superProperties) {
        if (hasOptedOutTracking()) return;
        if (refuseCompanyIdKey("registerSuperPropertiesOnce", namesCompanyId(superProperties))) return;
        mPersistentIdentity.registerSuperPropertiesOnce(superProperties);
    }

    /**
     * Erase all currently registered superProperties.
     *
     * <p>Future tracking calls to Mixpanel will not contain the specific superProperties registered
     * before the clearSuperProperties method was called.
     *
     * <p>To remove a single superProperty, use {@link #unregisterSuperProperty(String)}
     *
     * @see #registerSuperProperties(JSONObject)
     */
    public void clearSuperProperties() {
        mPersistentIdentity.clearSuperProperties();
    }

    /**
     * Updates super properties in place. Given a SuperPropertyUpdate object, will pass the current
     * values of SuperProperties to that update and replace all results with the return value of the
     * update. Updates are synchronized on the underlying super properties store, so they are
     * guaranteed to be thread safe (but long running updates may slow down your tracking.)
     *
     * @param update A function from one set of super properties to another. The update should not
     *     return null.
     */
    public void updateSuperProperties(SuperPropertyUpdate update) {
        if (hasOptedOutTracking()) return;
        if (mHierarchicalGroups && update != null) {
            update = keepingCompanyId(update);
        }
        mPersistentIdentity.updateSuperProperties(update);
    }

    // On a hierarchical groups project $company_id is the identified company, set only with
    // identify(MixpanelIdentity), so a public call that names it is refused whole.
    private static boolean namesCompanyId(@Nullable JSONObject properties) {
        return properties != null && properties.has(COMPANY_ID_GROUP_KEY);
    }

    private boolean refuseCompanyIdKey(String operation, boolean namesCompanyId) {
        if (!mHierarchicalGroups || !namesCompanyId) {
            return false;
        }
        logCompanyIdReserved(operation);
        return true;
    }

    private void logCompanyIdReserved(String operation) {
        MPLog.e(
                LOGTAG,
                operation + " can't set $company_id on a hierarchical groups project, where it is the "
                        + "identified company. Use identify(new MixpanelIdentity(userId, companyId)). "
                        + "Nothing was changed.");
    }

    // Applies the update unless it adds, changes or removes $company_id, which leaves every super
    // property as it was.
    private SuperPropertyUpdate keepingCompanyId(final SuperPropertyUpdate update) {
        return new SuperPropertyUpdate() {
            public JSONObject update(JSONObject in) {
                final Object companyBefore = in.opt(COMPANY_ID_GROUP_KEY);
                final JSONObject original = new JSONObject();
                try {
                    final Iterator<String> keys = in.keys();
                    while (keys.hasNext()) {
                        final String key = keys.next();
                        original.put(key, in.get(key));
                    }
                } catch (JSONException e) {
                    MPLog.e(LOGTAG, "Can't copy super properties", e);
                    return null;
                }
                final JSONObject updated = update.update(in);
                if (updated == null) {
                    return null;
                }
                final Object companyAfter = updated.opt(COMPANY_ID_GROUP_KEY);
                if (companyBefore == null ? companyAfter != null : !companyBefore.equals(companyAfter)) {
                    logCompanyIdReserved("updateSuperProperties");
                    return original;
                }
                return updated;
            }
        };
    }

    /**
     * Set the group this user belongs to.
     *
     * <p>On a hierarchical groups project a user belongs to one group per group key, so the group is
     * stored as a single value rather than a list, and a list or array {@code groupID} is dropped
     * with an error log. A null {@code groupID} sets the group to null. {@code $company_id} is the
     * identified company there, so setting it is dropped with an error log.
     *
     * @param groupKey The property name associated with this group type (must already have been set
     *     up).
     * @param groupID The group the user belongs to.
     */
    public void setGroup(String groupKey, Object groupID) {
        if (hasOptedOutTracking()) return;

        if (mHierarchicalGroups) {
            if (refuseCompanyIdKey("setGroup", COMPANY_ID_GROUP_KEY.equals(groupKey))) return;
            setHierarchicalGroup(groupKey, groupID);
            return;
        }

        List<Object> groupIDs = new ArrayList<>(1);
        groupIDs.add(groupID);
        setGroup(groupKey, groupIDs);
    }

    /**
     * Set the groups this user belongs to.
     *
     * <p>A hierarchical groups project allows one group per group key, so this is dropped with an
     * error log there. Use {@link #setGroup(String, Object)} instead.
     *
     * @param groupKey The property name associated with this group type (must already have been set
     *     up).
     * @param groupIDs The list of groups the user belongs to.
     */
    public void setGroup(String groupKey, List<Object> groupIDs) {
        if (hasOptedOutTracking()) return;

        if (mHierarchicalGroups) {
            if (refuseCompanyIdKey("setGroup", COMPANY_ID_GROUP_KEY.equals(groupKey))) return;
            logSingleGroupOnly("setGroup with a list", groupKey);
            return;
        }

        JSONArray vals = new JSONArray();

        for (Object s : groupIDs) {
            if (s == null) {
                MPLog.w(LOGTAG, "groupID must be non-null");
            } else {
                vals.put(s);
            }
        }

        try {
            registerSuperProperties((new JSONObject()).put(groupKey, vals));
            mPeople.set(groupKey, vals);
        } catch (JSONException e) {
            MPLog.w(LOGTAG, "groupKey must be non-null");
        }
    }

    /**
     * Add a group to this user's membership for a particular group key
     *
     * <p>A hierarchical groups project allows one group per group key, so this is dropped with an
     * error log there. Use {@link #setGroup(String, Object)} instead.
     *
     * @param groupKey The property name associated with this group type (must already have been set
     *     up).
     * @param groupID The new group the user belongs to.
     */
    public void addGroup(final String groupKey, final Object groupID) {
        if (hasOptedOutTracking()) return;

        if (mHierarchicalGroups) {
            logSingleGroupOnly("addGroup", groupKey);
            return;
        }

        updateSuperProperties(
                new SuperPropertyUpdate() {
                    public JSONObject update(JSONObject in) {
                        try {
                            in.accumulate(groupKey, groupID);
                        } catch (JSONException e) {
                            MPLog.e(LOGTAG, "Failed to add groups superProperty", e);
                        }

                        return in;
                    }
                });

        // This is a best effort--if the people property is not already a list, this call does nothing.
        mPeople.union(groupKey, (new JSONArray()).put(groupID));
    }

    /**
     * Remove a group from this user's membership for a particular group key
     *
     * <p>On a hierarchical groups project this clears the group key when the user belongs to
     * {@code groupID}, and does nothing otherwise. Numeric groups match by value, so 5 matches 5.0,
     * and a null {@code groupID} matches a group set to null. {@code $company_id} can't be removed
     * there.
     *
     * @param groupKey The property name associated with this group type (must already have been set
     *     up).
     * @param groupID The group value to remove.
     */
    public void removeGroup(final String groupKey, final Object groupID) {
        if (hasOptedOutTracking()) return;

        if (mHierarchicalGroups) {
            if (refuseCompanyIdKey("removeGroup", COMPANY_ID_GROUP_KEY.equals(groupKey))) return;
            removeHierarchicalGroup(groupKey, groupID);
            return;
        }

        updateSuperProperties(
                new SuperPropertyUpdate() {
                    public JSONObject update(JSONObject in) {
                        try {
                            JSONArray vals = in.getJSONArray(groupKey);
                            JSONArray newVals = new JSONArray();

                            if (vals.length() <= 1) {
                                in.remove(groupKey);

                                // This is a best effort--we can't guarantee people and super properties match
                                mPeople.unset(groupKey);
                            } else {

                                for (int i = 0; i < vals.length(); i++) {
                                    if (!vals.get(i).equals(groupID)) {
                                        newVals.put(vals.get(i));
                                    }
                                }

                                in.put(groupKey, newVals);

                                // This is a best effort--we can't guarantee people and super properties match
                                // If people property is not a list, this call does nothing.
                                mPeople.remove(groupKey, groupID);
                            }
                        } catch (JSONException e) {
                            in.remove(groupKey);

                            // This is a best effort--we can't guarantee people and super properties match
                            mPeople.unset(groupKey);
                        }

                        return in;
                    }
                });
    }

    private void setHierarchicalGroup(String groupKey, Object groupID) {
        if (groupKey == null) {
            MPLog.w(LOGTAG, "groupKey must be non-null");
            return;
        }
        // Hierarchical groups read a list as the name of one group, not as membership in each
        if (isGroupList(groupID)) {
            logSingleGroupOnly("setGroup with a list", groupKey);
            return;
        }
        // A null group is set as null, the single value of the one-item list setGroup sends without
        // hierarchical groups
        final Object value = groupID == null ? JSONObject.NULL : groupID;
        try {
            registerSuperProperties((new JSONObject()).put(groupKey, value));
            mPeople.set(groupKey, value);
        } catch (JSONException e) {
            MPLog.w(LOGTAG, "groupKey must be non-null");
        }
    }

    private static boolean isGroupList(Object groupID) {
        return groupID instanceof JSONArray || groupID instanceof Collection
                || (groupID != null && groupID.getClass().isArray());
    }

    private void logSingleGroupOnly(String operation, String groupKey) {
        MPLog.e(
                LOGTAG,
                operation + " is not supported for hierarchical groups projects, which allow one " + groupKey
                        + " per user. Use setGroup(groupKey, groupID). The update was dropped.");
    }

    private void removeHierarchicalGroup(final String groupKey, final Object groupID) {
        if (groupKey == null) {
            MPLog.w(LOGTAG, "groupKey must be non-null");
            return;
        }
        updateSuperProperties(
                new SuperPropertyUpdate() {
                    public JSONObject update(JSONObject in) {
                        if (in.has(groupKey) && isSameGroup(in.opt(groupKey), groupID)) {
                            in.remove(groupKey);
                            // Unset under the same lock, so a concurrent setGroup can't land
                            // between the removal and the profile update
                            mPeople.unset(groupKey);
                        }
                        return in;
                    }
                });
    }

    // Whether a stored group is groupID. Numbers match by value, since a stored group reloads from
    // JSON as whichever number type parses (5 and 5.0 and 5L are one group), and null matches a
    // group set to null.
    private static boolean isSameGroup(Object stored, Object groupID) {
        if (groupID == null || groupID == JSONObject.NULL) {
            return stored == null || stored == JSONObject.NULL;
        }
        if (stored instanceof Number && groupID instanceof Number) {
            try {
                return new BigDecimal(stored.toString()).compareTo(new BigDecimal(groupID.toString())) == 0;
            } catch (NumberFormatException e) {
                // NaN or infinity, which only equal themselves
            }
        }
        return groupID.equals(stored);
    }

    /**
     * Returns a Mixpanel.People object that can be used to set and increment People Analytics
     * properties.
     *
     * @return an instance of {@link People} that you can use to update records in Mixpanel People
     *     Analytics.
     */
    public People getPeople() {
        return mPeople;
    }

    /**
     * Returns a Mixpanel.Group object that can be used to set and increment Group Analytics
     * properties.
     *
     * @param groupKey String identifying the type of group (must be already in use as a group key)
     * @param groupID Object identifying the specific group
     * @return an instance of {@link Group} that you can use to update records in Mixpanel Group
     *     Analytics
     */
    public Group getGroup(String groupKey, Object groupID) {
        String mapKey = makeMapKey(groupKey, groupID);
        GroupImpl group = mGroups.get(mapKey);

        if (group == null) {
            group = new GroupImpl(groupKey, groupID);
            mGroups.put(mapKey, group);
        }

        if (!(group.mGroupKey.equals(groupKey) && group.mGroupID.equals(groupID))) {
            // we hit a map key collision, return a new group with the correct key and ID
            MPLog.i(LOGTAG, "groups map key collision " + mapKey);
            group = new GroupImpl(groupKey, groupID);
            mGroups.put(mapKey, group);
        }

        return group;
    }

    /**
     * Returns the identified user's company profile on a hierarchical groups project, as a {@link
     * Group} to set properties on. This is {@code getGroup("$company_id", companyId)} with the
     * company from the last {@link #identify(MixpanelIdentity)}.
     *
     * <pre>{@code
     * mixpanel.identify(new MixpanelIdentity("user_123", "acme"));
     * mixpanel.getCompany().set("tier", "enterprise");
     * }</pre>
     *
     * <p>Only for projects that use hierarchical groups, enabled with {@link
     * MixpanelOptions.Builder#hierarchicalGroups(boolean)}. On any other project, or before a company
     * is identified, this returns null and logs an error.
     *
     * <p>The company is fixed when this is called, so a group kept across {@link #reset()} or a new
     * identify still updates the earlier company.
     *
     * @return the identified company's {@link Group}, or null if hierarchical groups are not enabled
     *     or no company is identified
     */
    @Nullable
    public Group getCompany() {
        if (!mHierarchicalGroups) {
            MPLog.e(LOGTAG, "getCompany() is only for hierarchical groups projects, enabled with "
                    + "hierarchicalGroups(true) in MixpanelOptions.");
            return null;
        }
        final String companyId = mPersistentIdentity.getEventsCompanyId();
        if (companyId == null) {
            MPLog.e(LOGTAG, "getCompany() needs a company. Call identify(new MixpanelIdentity(userId, "
                    + "companyId)) first.");
            return null;
        }
        return getGroup(COMPANY_ID_GROUP_KEY, companyId);
    }

    private String makeMapKey(String groupKey, Object groupID) {
        return groupKey + '_' + groupID;
    }

    /**
     * Returns a {@link Flags} object that can be used to retrieve and manage feature flags from
     * Mixpanel.
     *
     * @return an instance of {@link Flags} that allows you to access feature flag configurations for
     *     your project.
     */
    public Flags getFlags() {
        return mFeatureFlagManager;
    }

    /**
     * Clears tweaks and all distinct_ids, superProperties, and push registrations from persistent
     * storage. Will not clear referrer information.
     */
    public void reset() {
        // Will clear distinct_ids, superProperties,
        // and waiting People Analytics properties. Will have no effect
        // on messages already queued to send with AnalyticsMessages.
        mPersistentIdentity.clearPreferences();
        getAnalyticsMessages()
                .clearAnonymousUpdatesMessage(new AnalyticsMessages.MixpanelDescription(mToken));
        if (mHierarchicalGroups) {
            identify(mPersistentIdentity.getEventsDistinctId(), null, false);
        } else {
            identify(getDistinctId(), false);
        }
        flush();

        // identify() above no-ops its loadFlags() branch because reset has already overwritten
        // the stored distinct id, so the new id matches the "current" id and the diff check
        // short-circuits. Clear feature-flag state explicitly (including any persisted variants
        // from the prior identity) and refetch under the new identity.
        mFeatureFlagManager.reset();
        mInitialFeatureFlagLoad.set(false);
        prefetchInitialFeatureFlagsIfNeeded();
    }

    /**
     * Returns an unmodifiable map that contains the device description properties that will be sent
     * to Mixpanel. These are not all of the default properties, but are a subset that are dependant
     * on the user's device or installed version of the host application, and are guaranteed not to
     * change while the app is running.
     *
     * @return Map containing the device description properties that are sent to Mixpanel.
     */
    public Map<String, String> getDeviceInfo() {
        return mDeviceInfo;
    }

    /**
     * Use this method to opt-out a user from tracking. Events and people updates that haven't been
     * flushed yet will be deleted. Use {@link #flush()} before calling this method if you want to
     * send all the queues to Mixpanel before.
     *
     * <p>This method will also remove any user-related information from the device.
     */
    public void optOutTracking() {
        getAnalyticsMessages().emptyTrackingQueues(new AnalyticsMessages.MixpanelDescription(mToken));
        if (getPeople().isIdentified()) {
            getPeople().deleteUser();
            if (!mHierarchicalGroups) {
                getPeople().clearCharges();
            }
        }
        mPersistentIdentity.clearPreferences();
        synchronized (mEventTimings) {
            mEventTimings.clear();
            mPersistentIdentity.clearTimedEvents();
        }
        mPersistentIdentity.clearReferrerProperties();
        mPersistentIdentity.setOptOutTracking(true, mToken);
        // Drop in-memory feature flag state (and any persisted variants) so the prior user's
        // variants can't be served via getVariant after they've opted out.
        mFeatureFlagManager.reset();

        if (mAutocaptureManager != null) {
            mAutocaptureManager.stop();
        }
    }

    /**
     * Use this method to opt-in an already opted-out user from tracking. People updates and track
     * calls will be sent to Mixpanel after using this method. This method will internally track an
     * opt-in event to your project. If you want to identify the opt-in event and/or pass properties
     * to the event, see {@link #optInTracking(String)} and {@link #optInTracking(String, JSONObject)}
     *
     * <p>See also {@link #optOutTracking()}.
     */
    public void optInTracking() {
        if (mHierarchicalGroups) {
            optInTrackingWithIdentity(null, null);
        } else {
            optInTracking(null, null);
        }
    }

    /**
     * Use this method to opt-in an already opted-out user from tracking. People updates and track
     * calls will be sent to Mixpanel after using this method. This method will internally track an
     * opt-in event to your project.
     *
     * @param distinctId Optional string to use as the distinct ID for events. This will call {@link
     *     #identify(String)}.
     *     <p>See also {@link #optInTracking(String)}, {@link #optInTracking(String, JSONObject)} and
     *     {@link #optOutTracking()}.
     *     <p>Not supported with a distinct id on a hierarchical groups project, where it is logged
     *     and ignored and the user stays opted out. Use {@link
     *     #optInTrackingWithIdentity(MixpanelIdentity)} instead. A null distinct id opts in without
     *     identifying, as {@link #optInTracking()} does.
     */
    public void optInTracking(String distinctId) {
        optInTracking(distinctId, null);
    }

    /**
     * Use this method to opt-in an already opted-out user from tracking. People updates and track
     * calls will be sent to Mixpanel after using this method. This method will internally track an
     * opt-in event to your project.
     *
     * @param distinctId Optional string to use as the distinct ID for events. This will call {@link
     *     #identify(String)}.
     * @param properties Optional JSONObject that could be passed to add properties to the opt-in
     *     event that is sent to Mixpanel.
     *     <p>See also {@link #optInTracking()} and {@link #optOutTracking()}.
     *     <p>Not supported with a distinct id on a hierarchical groups project, where it is logged
     *     and ignored and the user stays opted out. Use {@link
     *     #optInTrackingWithIdentity(MixpanelIdentity, JSONObject)} instead. A null distinct id opts
     *     in without identifying, and tracks the opt-in event with the given properties.
     */
    public void optInTracking(String distinctId, JSONObject properties) {
        if (mHierarchicalGroups && distinctId != null) {
            MPLog.e(
                    LOGTAG,
                    "optInTracking(String) is not supported for hierarchical groups projects, which identify "
                            + "a user by company and user id. Use optInTrackingWithIdentity(new "
                            + "MixpanelIdentity(userId, companyId)). The user is still opted out.");
            return;
        }
        mPersistentIdentity.setOptOutTracking(false, mToken);
        if (distinctId != null) {
            identify(distinctId);
        }
        track("$opt_in", properties);
        restartAutocaptureAfterOptIn();
    }

    /**
     * Use this method to opt-in an already opted-out user from tracking and identify them. People
     * updates and track calls will be sent to Mixpanel after using this method. This method will
     * internally track an opt-in event to your project.
     *
     * <p>Opting out clears the user's identity, so on a hierarchical groups project use this to opt
     * back in with the user's company: the opt-in event and every event after it carry the user and
     * company, which {@link #optInTracking(String)} can't express.
     *
     * @param identity Optional user, and on a hierarchical groups project their company. This will
     *     call {@link #identify(MixpanelIdentity)}.
     *     <p>See also {@link #optInTrackingWithIdentity(MixpanelIdentity, JSONObject)} and {@link
     *     #optOutTracking()}.
     */
    public void optInTrackingWithIdentity(@Nullable MixpanelIdentity identity) {
        optInTrackingWithIdentity(identity, null);
    }

    /**
     * Use this method to opt-in an already opted-out user from tracking and identify them. People
     * updates and track calls will be sent to Mixpanel after using this method. This method will
     * internally track an opt-in event to your project.
     *
     * @param identity Optional user, and on a hierarchical groups project their company. This will
     *     call {@link #identify(MixpanelIdentity)}. An identity it would refuse is logged, and the
     *     user stays opted out.
     * @param properties Optional JSONObject that could be passed to add properties to the opt-in
     *     event that is sent to Mixpanel.
     *     <p>See also {@link #optInTrackingWithIdentity(MixpanelIdentity)} and {@link
     *     #optOutTracking()}.
     */
    public void optInTrackingWithIdentity(@Nullable MixpanelIdentity identity, JSONObject properties) {
        final String identityError = identity == null ? null : identityError(identity);
        if (identityError != null) {
            MPLog.e(LOGTAG, identityError + " The user is still opted out.");
            return;
        }
        mPersistentIdentity.setOptOutTracking(false, mToken);
        if (identity != null) {
            identify(identity);
        }
        track("$opt_in", properties);
        restartAutocaptureAfterOptIn();
    }

    // Restart autocapture if it was configured but stopped due to opt-out
    private void restartAutocaptureAfterOptIn() {
        if (mAutocaptureOptions != null && mAutocaptureOptions.isEnabled()) {
            if (mAutocaptureManager == null) {
                initializeAutocapture(mAutocaptureOptions);
            } else {
                mAutocaptureManager.start();
            }
        }
    }

    /**
     * Will return true if the user has opted out from tracking. See {@link #optOutTracking()} and
     * {@link MixpanelAPI#getInstance(Context, String, boolean, JSONObject, String, boolean)} for more
     * information.
     *
     * @return true if user has opted out from tracking. Defaults to false.
     */
    public boolean hasOptedOutTracking() {
        return mPersistentIdentity.getOptOutTracking(mToken);
    }

    /**
     * Core interface for using Mixpanel People Analytics features. You can get an instance by calling
     * {@link MixpanelAPI#getPeople()}
     *
     * <p>The People object is used to update properties in a user's People Analytics record. For this
     * reason, it's important to call {@link #identify(String)} on the People object before you work
     * with it. Once you call identify, the user identity will persist across stops and starts of your
     * application, until you make another call to identify using a different id.
     *
     * <p>A typical use case for the People object might look like this:
     *
     * <pre>{@code
     * public class MainActivity extends Activity {
     *      MixpanelAPI mMixpanel;
     *
     *      public void onCreate(Bundle saved) {
     *          mMixpanel = MixpanelAPI.getInstance(this, "YOUR MIXPANEL API TOKEN");
     *          mMixpanel.identify("A UNIQUE ID FOR THIS USER");
     *          ...
     *      }
     *
     *      public void userUpdatedJobTitle(String newTitle) {
     *          mMixpanel.getPeople().set("Job Title", newTitle);
     *          ...
     *      }
     *
     *      public void onDestroy() {
     *          mMixpanel.flush();
     *          super.onDestroy();
     *      }
     * }
     *
     * }</pre>
     *
     * @see MixpanelAPI
     */
    public interface People {
        /**
         * @deprecated in 6.2.0 NOTE: This method is deprecated. Please use {@link
         *     MixpanelAPI#identify(String)} instead.
         * @param distinctId a String that uniquely identifies the user. Users identified with the same
         *     distinct id will be considered to be the same user in Mixpanel, across all platforms and
         *     devices. We recommend choosing a distinct id that is meaningful to your other systems
         *     (for example, a server-side account identifier)
         * @see MixpanelAPI#identify(String)
         */
        @Deprecated
        void identify(String distinctId);

        /**
         * Sets a single property with the given name and value for this user. The given name and value
         * will be assigned to the user in Mixpanel People Analytics, possibly overwriting an existing
         * property with the same name.
         *
         * @param propertyName The name of the Mixpanel property. This must be a String, for example
         *     "Zip Code"
         * @param value The value of the Mixpanel property. For "Zip Code", this value might be the
         *     String "90210"
         */
        void set(String propertyName, Object value);

        /**
         * Set a collection of properties on the identified user all at once.
         *
         * @param properties a Map containing the collection of properties you wish to apply to the
         *     identified user. Each key in the Map will be associated with a property name, and the
         *     value of that key will be assigned to the property.
         *     <p>See also {@link #set(org.json.JSONObject)}
         */
        void setMap(Map<String, Object> properties);

        /**
         * Set a collection of properties on the identified user all at once.
         *
         * @param properties a JSONObject containing the collection of properties you wish to apply to
         *     the identified user. Each key in the JSONObject will be associated with a property name,
         *     and the value of that key will be assigned to the property.
         */
        void set(JSONObject properties);

        /**
         * Works just like {@link People#set(String, Object)}, except it will not overwrite existing
         * property values. This is useful for properties like "First login date".
         *
         * @param propertyName The name of the Mixpanel property. This must be a String, for example
         *     "Zip Code"
         * @param value The value of the Mixpanel property. For "Zip Code", this value might be the
         *     String "90210"
         */
        void setOnce(String propertyName, Object value);

        /**
         * Like {@link People#set(String, Object)}, but will not set properties that already exist on a
         * record.
         *
         * @param properties a Map containing the collection of properties you wish to apply to the
         *     identified user. Each key in the Map will be associated with a property name, and the
         *     value of that key will be assigned to the property.
         *     <p>See also {@link #setOnce(org.json.JSONObject)}
         */
        void setOnceMap(Map<String, Object> properties);

        /**
         * Like {@link People#set(String, Object)}, but will not set properties that already exist on a
         * record.
         *
         * @param properties a JSONObject containing the collection of properties you wish to apply to
         *     the identified user. Each key in the JSONObject will be associated with a property name,
         *     and the value of that key will be assigned to the property.
         */
        void setOnce(JSONObject properties);

        /**
         * Add the given amount to an existing property on the identified user. If the user does not
         * already have the associated property, the amount will be added to zero. To reduce a property,
         * provide a negative number for the value.
         *
         * @param name the People Analytics property that should have its value changed
         * @param increment the amount to be added to the current value of the named property
         * @see #increment(Map)
         */
        void increment(String name, double increment);

        /**
         * Merge a given JSONObject into the object-valued property named name. If the user does not
         * already have the associated property, an new property will be created with the value of the
         * given updates. If the user already has a value for the given property, the updates will be
         * merged into the existing value, with key/value pairs in updates taking precedence over
         * existing key/value pairs where the keys are the same.
         *
         * @param name the People Analytics property that should have the update merged into it
         * @param updates a JSONObject with keys and values that will be merged into the property
         */
        void merge(String name, JSONObject updates);

        /**
         * Change the existing values of multiple People Analytics properties at once.
         *
         * <p>If the user does not already have the associated property, the amount will be added to
         * zero. To reduce a property, provide a negative number for the value.
         *
         * @param properties A map of String properties names to Long amounts. Each property associated
         *     with a name in the map will have its value changed by the given amount
         * @see #increment(String, double)
         */
        void increment(Map<String, ? extends Number> properties);

        /**
         * Appends a value to a list-valued property. If the property does not currently exist, it will
         * be created as a list of one element. If the property does exist and doesn't currently have a
         * list value, the append will be ignored.
         *
         * @param name the People Analytics property that should have it's value appended to
         * @param value the new value that will appear at the end of the property's list
         */
        void append(String name, Object value);

        /**
         * Adds values to a list-valued property only if they are not already present in the list. If
         * the property does not currently exist, it will be created with the given list as it's value.
         * If the property exists and is not list-valued, the union will be ignored.
         *
         * @param name name of the list-valued property to set or modify
         * @param value an array of values to add to the property value if not already present
         */
        void union(String name, JSONArray value);

        /**
         * Remove value from a list-valued property only if they are already present in the list. If the
         * property does not currently exist, the remove will be ignored. If the property exists and is
         * not list-valued, the remove will be ignored.
         *
         * @param name the People Analytics property that should have it's value removed from
         * @param value the value that will be removed from the property's list
         */
        void remove(String name, Object value);

        /**
         * permanently removes the property with the given name from the user's profile
         *
         * @param name name of a property to unset
         */
        void unset(String name);

        /**
         * Track a revenue transaction for the identified people profile.
         *
         * @param amount the amount of money exchanged. Positive amounts represent purchases or income
         *     from the customer, negative amounts represent refunds or payments to the customer.
         * @param properties an optional collection of properties to associate with this transaction.
         */
        void trackCharge(double amount, JSONObject properties);

        /** Permanently clear the whole transaction history for the identified people profile. */
        void clearCharges();

        /**
         * Permanently deletes the identified user's record from People Analytics.
         *
         * <p>Calling deleteUser deletes an entire record completely. Any future calls to People
         * Analytics using the same distinct id will create and store new values.
         */
        void deleteUser();

        /**
         * Checks if the people profile is identified or not.
         *
         * @return Whether the current user is identified or not.
         */
        boolean isIdentified();

        /**
         * Returns the string id currently being used to uniquely identify the user associated with
         * events sent using {@link People#set(String, Object)} and {@link People#increment(String,
         * double)}. If no calls to {@link MixpanelAPI#identify(String)} have been made, this method
         * will return null.
         *
         * @deprecated in 6.2.0 NOTE: This method is deprecated. Please use {@link
         *     MixpanelAPI#getDistinctId()} instead.
         * @return The distinct id associated with updates to People Analytics
         * @see People#identify(String)
         * @see MixpanelAPI#getDistinctId()
         */
        @Deprecated
        String getDistinctId();

        /**
         * Return an instance of Mixpanel people with a temporary distinct id.
         *
         * @param distinctId Unique identifier (distinct_id) that the people object will have
         * @return An instance of {@link MixpanelAPI.People} with the specified distinct_id
         */
        People withIdentity(String distinctId);
    }

    /**
     * Core interface for using Mixpanel Group Analytics features. You can get an instance by calling
     * {@link MixpanelAPI#getGroup(String, Object)}
     *
     * <p>The Group object is used to update properties in a group's Group Analytics record.
     *
     * <p>A typical use case for the Group object might look like this:
     *
     * <pre>{@code
     * public class MainActivity extends Activity {
     *      MixpanelAPI mMixpanel;
     *
     *      public void onCreate(Bundle saved) {
     *          mMixpanel = MixpanelAPI.getInstance(this, "YOUR MIXPANEL API TOKEN");
     *          ...
     *      }
     *
     *      public void companyPlanTypeChanged(string company, String newPlan) {
     *          mMixpanel.getGroup("Company", company).set("Plan Type", newPlan);
     *          ...
     *      }
     *
     *      public void onDestroy() {
     *          mMixpanel.flush();
     *          super.onDestroy();
     *      }
     * }
     *
     * }</pre>
     *
     * @see MixpanelAPI
     */
    public interface Group {
        /**
         * Sets a single property with the given name and value for this group. The given name and value
         * will be assigned to the user in Mixpanel Group Analytics, possibly overwriting an existing
         * property with the same name.
         *
         * @param propertyName The name of the Mixpanel property. This must be a String, for example
         *     "Zip Code"
         * @param value The value of the Mixpanel property. For "Zip Code", this value might be the
         *     String "90210"
         */
        void set(String propertyName, Object value);

        /**
         * Set a collection of properties on the identified group all at once.
         *
         * @param properties a Map containing the collection of properties you wish to apply to the
         *     identified group. Each key in the Map will be associated with a property name, and the
         *     value of that key will be assigned to the property.
         *     <p>See also {@link #set(org.json.JSONObject)}
         */
        void setMap(Map<String, Object> properties);

        /**
         * Set a collection of properties on the identified group all at once.
         *
         * @param properties a JSONObject containing the collection of properties you wish to apply to
         *     the identified group. Each key in the JSONObject will be associated with a property name,
         *     and the value of that key will be assigned to the property.
         */
        void set(JSONObject properties);

        /**
         * Works just like {@link Group#set(String, Object)}, except it will not overwrite existing
         * property values. This is useful for properties like "First login date".
         *
         * @param propertyName The name of the Mixpanel property. This must be a String, for example
         *     "Zip Code"
         * @param value The value of the Mixpanel property. For "Zip Code", this value might be the
         *     String "90210"
         */
        void setOnce(String propertyName, Object value);

        /**
         * Like {@link Group#set(String, Object)}, but will not set properties that already exist on a
         * record.
         *
         * @param properties a Map containing the collection of properties you wish to apply to the
         *     identified group. Each key in the Map will be associated with a property name, and the
         *     value of that key will be assigned to the property.
         *     <p>See also {@link #setOnce(org.json.JSONObject)}
         */
        void setOnceMap(Map<String, Object> properties);

        /**
         * Like {@link Group#set(String, Object)}, but will not set properties that already exist on a
         * record.
         *
         * @param properties a JSONObject containing the collection of properties you wish to apply to
         *     this group. Each key in the JSONObject will be associated with a property name, and the
         *     value of that key will be assigned to the property.
         */
        void setOnce(JSONObject properties);

        /**
         * Adds values to a list-valued property only if they are not already present in the list. If
         * the property does not currently exist, it will be created with the given list as its value.
         * If the property exists and is not list-valued, the union will be ignored.
         *
         * @param name name of the list-valued property to set or modify
         * @param value an array of values to add to the property value if not already present
         */
        void union(String name, JSONArray value);

        /**
         * Remove value from a list-valued property only if it is already present in the list. If the
         * property does not currently exist, the remove will be ignored. If the property exists and is
         * not list-valued, the remove will be ignored.
         *
         * @param name the Group Analytics list-valued property that should have a value removed
         * @param value the value that will be removed from the list
         */
        void remove(String name, Object value);

        /**
         * Permanently removes the property with the given name from the group's profile
         *
         * @param name name of a property to unset
         */
        void unset(String name);

        /**
         * Permanently deletes this group's record from Group Analytics.
         *
         * <p>Calling deleteGroup deletes an entire record completely. Any future calls to Group
         * Analytics using the same group value will create and store new values.
         */
        void deleteGroup();
    }

    /**
     * Core interface for using Mixpanel Feature Flags. You can get an instance by calling {@link
     * MixpanelAPI#getFlags()} (assuming such a method exists).
     *
     * <p>The Flags interface allows you to manage and retrieve feature flags defined in your Mixpanel
     * project. Feature flags can be used to remotely configure your application's behavior, roll out
     * new features gradually, or run A/B tests.
     *
     * <p>It's recommended to load flags early in your application's lifecycle, for example, in your
     * main Application class or main Activity's {@code onCreate} method.
     *
     * <p>A typical use case for the Flags interface might look like this:
     *
     * <pre>{@code
     * public class MainActivity extends Activity {
     * MixpanelAPI mMixpanel;
     * Flags mFlags;
     *
     * public void onCreate(Bundle saved) {
     * super.onCreate(saved);
     * MixanelOptions mpOptions = new MixpanelOptions.Builder().featureFlagsEnabled(true).build();
     * mMixpanel = MixpanelAPI.getInstance(this, "YOUR MIXPANEL TOKEN", true, mpOptions);
     * mFlags = mMixpanel.getFlags();
     *
     * // Asynchronously load flags
     * mFlags.loadFlags();
     *
     * // Example of checking a flag asynchronously
     * mFlags.isFlagEnabled("new-checkout-flow", false, isEnabled -> {
     * if (isEnabled) {
     * // Show new checkout flow
     * } else {
     * // Show old checkout flow
     * }
     * });
     *
     * // Example of getting a flag value synchronously after ensuring flags are ready
     * if (mFlags.areFlagsReady()) {
     * String buttonLabel = (String) mFlags.getVariantValueSync("home-button-label", "Default Label");
     * // Use buttonLabel
     * }
     * }
     * }
     *
     * }</pre>
     *
     * @see MixpanelAPI
     */
    public interface Flags {

        // --- Public Methods ---

        /**
         * Asynchronously loads flags from the Mixpanel server if they haven't been loaded yet or if
         * the persisted flags have expired. This method will initiate a network request if necessary.
         * Subsequent calls to get flag values (especially asynchronous ones) may trigger this load if
         * flags are not yet available.
         */
        void loadFlags();

        /**
         * Asynchronously loads flags from the Mixpanel server with a completion callback.
         * The callback is invoked on the main thread with {@code true} on success
         * and {@code false} on failure.
         *
         * @param callback The {@link FlagCompletionCallback} that will be invoked on the main thread
         *     with the result of the load operation.
         */
        void loadFlags(@Nullable FlagCompletionCallback<Boolean> callback);

        /**
         * Returns {@code true} if flag variants are currently in memory and available for
         * synchronous access. Useful to check before calling synchronous methods like
         * {@link #getVariantSync(String, MixpanelFlagVariant)} to avoid them returning the
         * fallback value immediately.
         *
         * <p><b>Note:</b> "in memory" includes variants restored from the on-disk persistence
         * layer, not just freshly fetched ones. When
         * {@link FeatureFlagOptions.Builder#variantLookupPolicy(VariantLookupPolicy)} is set to
         * a persistence policy ({@link VariantLookupPolicy#persistenceUntilNetworkSuccess()} or
         * {@link VariantLookupPolicy#networkFirst()}), this method may return {@code true}
         * before the SDK has spoken to the network this session — the returned variants could
         * be stale data from a previous session. Use the {@code source} field on the served
         * {@link MixpanelFlagVariant} to distinguish:
         * {@link MixpanelFlagVariant.Source.Network} for fresh values,
         * {@link MixpanelFlagVariant.Source.Persistence} for on-disk values (with the persisted
         * timestamp on the {@code Persistence} instance).
         *
         * @return true if flags are available in memory (from network or persistence), false otherwise.
         */
        boolean areFlagsReady();

        /**
         * Releases resources held by this flags instance. Intended to be
         * invoked from lifecycle hooks that own the flag instance — most
         * notably an OpenFeature {@code FeatureProvider.shutdown()} hook.
         * The SDK-provided implementation stops its dedicated worker
         * thread and network executor; both are non-daemon and would
         * otherwise keep a long-lived process from exiting cleanly.
         *
         * <p>Idempotent. Calling any flag method after {@code shutdown()}
         * is undefined and may silently no-op.
         */
        void shutdown();

        // --- Sync Flag Retrieval ---

        /**
         * Gets the complete feature flag data (key and value) synchronously.
         *
         * <p><b>IMPORTANT:</b> This method can block the calling thread if it needs to wait for flags
         * to be loaded (though the provided implementation detail suggests it returns fallback
         * immediately if not ready). It is strongly recommended NOT to call this from the main UI
         * thread if {@link #areFlagsReady()} is false, as it could lead to ANR (Application Not
         * Responding) issues if blocking were to occur.
         *
         * <p>If flags are not ready (i.e., {@link #areFlagsReady()} returns false), this method will
         * return the provided {@code fallback} value immediately without attempting to fetch flags or
         * block.
         *
         * @param featureName The unique name (key) of the feature flag to retrieve.
         * @param fallback The {@link MixpanelFlagVariant} instance to return if the specified flag is
         *     not found in the loaded set, or if flags are not ready. This must not be null.
         * @return The {@link MixpanelFlagVariant} for the found feature flag, or the {@code fallback}
         *     if the flag is not found or flags are not ready.
         */
        @NonNull
        MixpanelFlagVariant getVariantSync(
                @NonNull String featureName, @NonNull MixpanelFlagVariant fallback);

        /**
         * Gets the value of a specific feature flag synchronously.
         *
         * <p><b>IMPORTANT:</b> Similar to {@link #getVariantSync(String, MixpanelFlagVariant)}, this
         * method may involve blocking behavior if flags are being loaded. It's advised to check {@link
         * #areFlagsReady()} first and avoid calling this on the main UI thread if flags might not be
         * ready.
         *
         * <p>If flags are not ready, or if the specified {@code featureName} is not found, this method
         * returns the {@code fallbackValue} immediately.
         *
         * @param featureName The unique name (key) of the feature flag.
         * @param fallbackValue The default value to return if the flag is not found, its value is null,
         *     or if flags are not ready. Can be null.
         * @return The value of the feature flag (which could be a String, Boolean, Number, etc.), or
         *     the {@code fallbackValue}.
         */
        @Nullable
        Object getVariantValueSync(@NonNull String featureName, @Nullable Object fallbackValue);

        /**
         * Checks if a specific feature flag is enabled synchronously. A flag is considered enabled if
         * its value evaluates to {@code true}.
         *
         * <ul>
         *   <li>If the flag's value is a Boolean, it's returned directly.
         *   <li>If the flag's value is a String, it's considered {@code true} if it equals
         *       (case-insensitive) "true" or "1".
         *   <li>If the flag's value is a Number, it's considered {@code true} if it's non-zero.
         *   <li>For other types, or if the flag is not found, it relies on the {@code fallbackValue}.
         * </ul>
         *
         * <p><b>IMPORTANT:</b> See warnings on {@link #getVariantSync(String, MixpanelFlagVariant)}
         * regarding potential blocking and the recommendation to check {@link #areFlagsReady()} first,
         * especially when calling from the main UI thread.
         *
         * <p>Returns {@code fallbackValue} immediately if flags are not ready or the flag is not found.
         *
         * @param featureName The unique name (key) of the feature flag.
         * @param fallbackValue The default boolean value to return if the flag is not found, cannot be
         *     evaluated as a boolean, or if flags are not ready.
         * @return {@code true} if the flag is present and evaluates to true, otherwise {@code false}
         *     (or the {@code fallbackValue}).
         */
        boolean isEnabledSync(@NonNull String featureName, boolean fallbackValue);

        // --- Async Flag Retrieval ---

        /**
         * Asynchronously gets the complete feature flag data (key and value).
         *
         * <p>If flags are not currently loaded, this method will trigger a fetch from the Mixpanel
         * server. The provided {@code completion} callback will be invoked on the main UI thread once
         * the operation is complete.
         *
         * <p>If the fetch fails or the specific flag is not found after a successful fetch, the {@code
         * fallback} data will be provided to the completion callback.
         *
         * @param featureName The unique name (key) of the feature flag to retrieve.
         * @param fallback The {@link MixpanelFlagVariant} instance to return via the callback if the
         *     flag is not found or if the fetch operation fails. This must not be null.
         * @param completion The {@link FlagCompletionCallback} that will be invoked on the main thread
         *     with the result (either the found {@link MixpanelFlagVariant} or the {@code fallback}).
         *     This must not be null.
         */
        void getVariant(
                @NonNull String featureName,
                @NonNull MixpanelFlagVariant fallback,
                @NonNull FlagCompletionCallback<MixpanelFlagVariant> completion);

        /**
         * Asynchronously gets the value of a specific feature flag.
         *
         * <p>If flags are not currently loaded, this method will trigger a fetch. The {@code
         * completion} callback is invoked on the main UI thread with the flag's value or the {@code
         * fallbackValue}.
         *
         * @param featureName The unique name (key) of the feature flag.
         * @param fallbackValue The default value to return via the callback if the flag is not found,
         *     its value is null, or if the fetch operation fails. Can be null.
         * @param completion The {@link FlagCompletionCallback} that will be invoked on the main thread
         *     with the result (the flag's value or the {@code fallbackValue}). This must not be null.
         */
        void getVariantValue(
                @NonNull String featureName,
                @Nullable Object fallbackValue,
                @NonNull FlagCompletionCallback<Object> completion);

        /**
         * Asynchronously checks if a specific feature flag is enabled. The evaluation of "enabled"
         * follows the same rules as {@link #isEnabledSync(String, boolean)}.
         *
         * <p>If flags are not currently loaded, this method will trigger a fetch. The {@code
         * completion} callback is invoked on the main UI thread with the boolean result.
         *
         * @param featureName The unique name (key) of the feature flag.
         * @param fallbackValue The default boolean value to return via the callback if the flag is not
         *     found, cannot be evaluated as a boolean, or if the fetch operation fails.
         * @param completion The {@link FlagCompletionCallback} that will be invoked on the main thread
         *     with the boolean result. This must not be null.
         */
        void isEnabled(
                @NonNull String featureName,
                boolean fallbackValue,
                @NonNull FlagCompletionCallback<Boolean> completion);

        /**
         * Synchronously retrieves all currently fetched feature flag variants.
         * Returns an empty map if flags have not been loaded yet.
         * This method does not trigger tracking for any flags.
         *
         * @return A map of flag names to their {@link MixpanelFlagVariant} values,
         *         or an empty map if flags are not ready.
         */
        @NonNull
        Map<String, MixpanelFlagVariant> getAllVariantsSync();

        /**
         * Asynchronously retrieves all feature flag variants.
         * If flags are not ready, an attempt will be made to load them first.
         * This method does not trigger tracking for any flags.
         * The completion handler is invoked on the main thread.
         *
         * @param completion A callback that receives a map of flag names to their
         *                   {@link MixpanelFlagVariant} values. Returns an empty map
         *                   if fetching fails.
         */
        void getAllVariants(@NonNull FlagCompletionCallback<Map<String, MixpanelFlagVariant>> completion);

        /**
         * Replaces the current custom flag evaluation context and triggers a flag re-fetch.
         *
         * <p>The provided context map entirely replaces any previously set custom context.
         * After updating the context, a new flag fetch is initiated. The completion callback
         * is invoked on the main thread once the fetch completes.
         *
         * @param context A map of context key-value pairs to send with flag evaluation requests.
         *                This must not be null.
         * @param completion A callback invoked on the main thread when the fetch completes.
         *                   This must not be null.
         */
        void setContext(@NonNull Map<String, Object> context, @NonNull FlagCompletionCallback<Boolean> completion);
    }

    /**
     * Attempt to register MixpanelActivityLifecycleCallbacks to the application's event lifecycle.
     * Once registered, we can automatically flush on an app background.
     *
     * <p>This is only available if the android version is >= 16.
     *
     * <p>This function is automatically called when the library is initialized unless you explicitly
     * set com.mixpanel.android.MPConfig.AutoShowMixpanelUpdates to false in your AndroidManifest.xml
     */
    @TargetApi(Build.VERSION_CODES.ICE_CREAM_SANDWICH)
    /* package */ void registerMixpanelActivityLifecycleCallbacks() {
        if (android.os.Build.VERSION.SDK_INT >= Build.VERSION_CODES.ICE_CREAM_SANDWICH) {
            if (mContext.getApplicationContext() instanceof Application) {
                final Application app = (Application) mContext.getApplicationContext();
                mMixpanelActivityLifecycleCallbacks = new MixpanelActivityLifecycleCallbacks(this, mConfig);
                app.registerActivityLifecycleCallbacks(mMixpanelActivityLifecycleCallbacks);
                registerProcessLifecycleObserver(mMixpanelActivityLifecycleCallbacks);
            } else {
                MPLog.i(
                        LOGTAG,
                        "Context is not an Application, Mixpanel won't be able to automatically flush on an app"
                                + " background.");
            }
        }
    }

    /**
     * Activities that resumed before the lifecycle callbacks were registered are not replayed,
     * so the process lifecycle tells the callbacks the app is already in the foreground.
     */
    private void registerProcessLifecycleObserver(final MixpanelActivityLifecycleCallbacks callbacks) {
        new Handler(Looper.getMainLooper()).post(() -> {
            Lifecycle lifecycle = getProcessLifecycle();
            if (lifecycle.getCurrentState().isAtLeast(Lifecycle.State.RESUMED)) {
                callbacks.onProcessResumed();
                lifecycle.addObserver(new DefaultLifecycleObserver() {
                    @Override
                    public void onPause(@NonNull LifecycleOwner owner) {
                        lifecycle.removeObserver(this);
                        callbacks.onProcessPaused();
                    }
                });
            }
        });
    }

    /**
     * Provides methods for tracking autocapture events. Events tracked through this class
     * are automatically tagged with the {@code $mp_autocapture} property, which causes them
     * to appear with an "[Auto]" prefix in the Mixpanel web app.
     *
     * <p>Access this via {@link MixpanelAPI#getAutocapture()}.
     */
    public class Autocapture {

        /**
         * Track a screen view event. This is a convenience method for tracking when users view
         * a screen/page in your application.
         *
         * @param screenName The name of the screen/page being viewed. Must be non-empty;
         *                   if an empty or whitespace-only string is passed, the event is silently dropped.
         * @param properties A JSONObject containing additional properties to include with this event.
         *                   Pass null if no extra properties exist.
         */
        public void trackScreenView(@NonNull String screenName, @Nullable JSONObject properties) {
            if (screenName == null || screenName.trim().isEmpty()) {
                MPLog.w(LOGTAG, "trackScreenView called with null or empty screenName, ignoring event");
                return;
            }
            JSONObject mergedProperties = new JSONObject();
            try {
                mergeProperties(mergedProperties, properties);
                // SDK properties set after caller properties to prevent overrides
                mergedProperties.put("current_page_title", screenName);
            } catch (JSONException e) {
                MPLog.e(LOGTAG, "Exception merging properties for trackScreenView", e);
            }

            trackAutocaptureEvent("$mp_page_view", mergedProperties);
        }

        /**
         * Track a screen view event without additional properties.
         *
         * @param screenName The name of the screen/page being viewed. Must be non-empty;
         *                   if an empty or whitespace-only string is passed, the event is silently dropped.
         */
        public void trackScreenView(@NonNull String screenName) {
            trackScreenView(screenName, null);
        }

        /**
         * Track a screen leave event. This is a convenience method for tracking when users leave
         * a screen/page in your application.
         *
         * @param screenName The name of the screen/page being left. Must be non-empty;
         *                   if an empty or whitespace-only string is passed, the event is silently dropped.
         * @param properties A JSONObject containing additional properties to include with this event.
         *                   Pass null if no extra properties exist.
         */
        public void trackScreenLeave(@NonNull String screenName, @Nullable JSONObject properties) {
            if (screenName == null || screenName.trim().isEmpty()) {
                MPLog.w(LOGTAG, "trackScreenLeave called with null or empty screenName, ignoring event");
                return;
            }
            JSONObject mergedProperties = new JSONObject();
            try {
                mergeProperties(mergedProperties, properties);
                // SDK properties set after caller properties to prevent overrides
                mergedProperties.put("current_page_title", screenName);
            } catch (JSONException e) {
                MPLog.e(LOGTAG, "Exception merging properties for trackScreenLeave", e);
            }

            trackAutocaptureEvent("$mp_page_leave", mergedProperties);
        }

        /**
         * Track a screen leave event without additional properties.
         *
         * @param screenName The name of the screen/page being left. Must be non-empty;
         *                   if an empty or whitespace-only string is passed, the event is silently dropped.
         */
        public void trackScreenLeave(@NonNull String screenName) {
            trackScreenLeave(screenName, null);
        }

        // ==================== Click Tracking ====================

        /**
         * Track a click event from a ClickEvent object. Use this for full control over
         * click metadata when your app handles its own click detection.
         *
         * @param clickEvent The click event containing element metadata.
         */
        public void trackClick(@NonNull ClickEvent clickEvent) {
            trackClick(clickEvent, null);
        }

        /**
         * Track a click event from a ClickEvent object with additional properties.
         *
         * @param clickEvent The click event containing element metadata.
         * @param properties Additional properties to include with this event. Pass null if none.
         */
        public void trackClick(@NonNull ClickEvent clickEvent,
                               @Nullable JSONObject properties) {
            if (clickEvent == null) {
                MPLog.w(LOGTAG, "trackClick called with null clickEvent, ignoring event");
                return;
            }
            JSONObject clickProperties = clickEvent.toProperties();
            mergeProperties(clickProperties, properties);
            trackAutocaptureEvent("$mp_click", clickProperties);
        }

        // ==================== Rage Click Tracking ====================

        /**
         * Track a rage click event from a ClickEvent object. Use this for full control over
         * click metadata when your app handles its own rage click detection.
         *
         * @param clickEvent The click event containing element metadata.
         */
        public void trackRageClick(@NonNull ClickEvent clickEvent) {
            trackRageClick(clickEvent, null);
        }

        /**
         * Track a rage click event from a ClickEvent object with additional properties.
         *
         * @param clickEvent The click event containing element metadata.
         * @param properties Additional properties to include with this event. Pass null if none.
         */
        public void trackRageClick(@NonNull ClickEvent clickEvent,
                                   @Nullable JSONObject properties) {
            if (clickEvent == null) {
                MPLog.w(LOGTAG, "trackRageClick called with null clickEvent, ignoring event");
                return;
            }
            JSONObject clickProperties = clickEvent.toProperties();
            mergeProperties(clickProperties, properties);
            trackAutocaptureEvent("$mp_rage_click", clickProperties);
        }

        // ==================== Dead Click Tracking ====================

        /**
         * Track a dead click event from a ClickEvent object. Use this for full control over
         * click metadata when your app handles its own dead click detection.
         *
         * @param clickEvent The click event containing element metadata.
         */
        public void trackDeadClick(@NonNull ClickEvent clickEvent) {
            trackDeadClick(clickEvent, null);
        }

        /**
         * Track a dead click event from a ClickEvent object with additional properties.
         *
         * @param clickEvent The click event containing element metadata.
         * @param properties Additional properties to include with this event. Pass null if none.
         */
        public void trackDeadClick(@NonNull ClickEvent clickEvent,
                                   @Nullable JSONObject properties) {
            if (clickEvent == null) {
                MPLog.w(LOGTAG, "trackDeadClick called with null clickEvent, ignoring event");
                return;
            }
            JSONObject clickProperties = clickEvent.toProperties();
            mergeProperties(clickProperties, properties);
            trackAutocaptureEvent("$mp_dead_click", clickProperties);
        }

        // ==================== Private Helpers ====================

        /**
         * Copies all key-value pairs from source into target.
         * If source is null, this is a no-op.
         */
        private void mergeProperties(@NonNull JSONObject target,
                                     @Nullable JSONObject source) {
            if (source != null) {
                try {
                    Iterator<String> keys = source.keys();
                    while (keys.hasNext()) {
                        String key = keys.next();
                        target.put(key, source.get(key));
                    }
                } catch (JSONException e) {
                    // Should not happen with get/put of existing keys
                }
            }
        }

        /**
         * Adds the $mp_autocapture flag and tracks the event.
         * All autocapture events (screen view, screen leave, click, rage click, dead click)
         * are routed through this method.
         */
        private void trackAutocaptureEvent(@NonNull String eventName,
                                           @NonNull JSONObject properties) {
            try {
                properties.put("$mp_autocapture", true);
            } catch (JSONException e) {
                MPLog.e(LOGTAG, "Exception setting autocapture flag for " + eventName, e);
            }
            track(eventName, properties);
        }
    }

    /**
     * Based on the application's event lifecycle this method will determine whether the app is
     * running in the foreground or not.
     *
     * <p>If your build version is below 14 this method will always return false.
     *
     * @return True if the app is running in the foreground.
     */
    public boolean isAppInForeground() {
        if (android.os.Build.VERSION.SDK_INT >= Build.VERSION_CODES.ICE_CREAM_SANDWICH) {
            if (mMixpanelActivityLifecycleCallbacks != null) {
                return mMixpanelActivityLifecycleCallbacks.isInForeground();
            }
        } else {
            MPLog.e(LOGTAG, "Your build version is below 14. This method will always return false.");
        }
        return false;
    }

    /* package */ Lifecycle getProcessLifecycle() {
        return ProcessLifecycleOwner.get().getLifecycle();
    }

    /* package */ void onBackground() {
        if (mConfig.getFlushOnBackground()) {
            flush();
        }
    }

    /* package */ void onForeground() {
        mSessionMetadata.initSession();
    }

    /**
     * Adds a finished session to the user profile's session totals. Hierarchical groups user
     * profiles have no $add, so they're skipped there rather than logging an error at the end of
     * every session.
     */
    /* package */ void trackSessionTotals(double sessionLengthSeconds) {
        if (mHierarchicalGroups) {
            return;
        }
        getPeople().increment(AutomaticEvents.TOTAL_SESSIONS, 1);
        getPeople().increment(AutomaticEvents.TOTAL_SESSIONS_LENGTH, sessionLengthSeconds);
    }

    /**
     * Uses ProcessLifecycleOwner to track when the app first enters the foreground.
     * Sets mHasAppForegrounded (used to guard network calls from background wakes),
     * and prefetches feature flags if enabled.
     */
    private void registerForegroundTracking() {
        new Handler(Looper.getMainLooper()).post(() -> {
            Lifecycle lifecycle = ProcessLifecycleOwner.get().getLifecycle();
            if (lifecycle.getCurrentState().isAtLeast(Lifecycle.State.STARTED)) {
                onFirstForeground();
            } else {
                lifecycle.addObserver(new DefaultLifecycleObserver() {
                    @Override
                    public void onStart(@NonNull LifecycleOwner owner) {
                        lifecycle.removeObserver(this);
                        onFirstForeground();
                    }
                });
            }
        });
    }

    private void onFirstForeground() {
        mHasAppForegrounded.set(true);
        prefetchInitialFeatureFlagsIfNeeded();
    }

    /**
     * Kicks off the initial feature-flag prefetch if it hasn't run since the last reset
     * (or app start) and we're configured to prefetch. Idempotent.
     */
    private void prefetchInitialFeatureFlagsIfNeeded() {
        if (mFeatureFlagOptions.isEnabled()
                && mFeatureFlagOptions.shouldPrefetchFlags()
                && mHasAppForegrounded.get()
                && mInitialFeatureFlagLoad.compareAndSet(false, true)) {
            mFeatureFlagManager.loadFlags();
        }
    }

    // Package-level access. Used (at least) by MixpanelFCMMessagingService
    // when OS-level events occur.
    /* package */ interface InstanceProcessor {
        void process(MixpanelAPI m);
    }

    /* package */ static void allInstances(InstanceProcessor processor) {
        synchronized (sInstanceMap) {
            for (final Map<Context, MixpanelAPI> contextInstances : sInstanceMap.values()) {
                for (final MixpanelAPI instance : contextInstances.values()) {
                    processor.process(instance);
                }
            }
        }
    }

    ////////////////////////////////////////////////////////////////////
    // Conveniences for testing. These methods should not be called by
    // non-test client code.

    /* package */ AnalyticsMessages getAnalyticsMessages() {
        return AnalyticsMessages.getInstance(mContext, mConfig, mToken);
    }

    /* package */ PersistentIdentity getPersistentIdentity(
            final Context context, Future<SharedPreferences> referrerPreferences, final String token) {
        return getPersistentIdentity(context, referrerPreferences, token, null, null);
    }

    /* package */ PersistentIdentity getPersistentIdentity(
            final Context context,
            Future<SharedPreferences> referrerPreferences,
            final String token,
            final String instanceName) {
        return getPersistentIdentity(context, referrerPreferences, token, instanceName, null);
    }

    /* package */ PersistentIdentity getPersistentIdentity(
            final Context context,
            Future<SharedPreferences> referrerPreferences,
            final String token,
            final String instanceName,
            final DeviceIdProvider deviceIdProvider) {
        final SharedPreferencesLoader.OnPrefsLoadedListener listener =
                new SharedPreferencesLoader.OnPrefsLoadedListener() {
                    @Override
                    public void onPrefsLoaded(SharedPreferences preferences) {
                        final String distinctId = PersistentIdentity.getPeopleDistinctId(preferences);
                        if (mHierarchicalGroups) {
                            pushWaitingUserProfileRecord(
                                    distinctId, PersistentIdentity.getEventsCompanyId(preferences));
                        } else if (null != distinctId) {
                            pushWaitingPeopleRecord(distinctId);
                        }
                    }
                };

        String instanceKey = MPConfig.resolveInstanceKey(instanceName, token);
        final Future<SharedPreferences> storedPreferences =
                sPrefsLoader.loadPreferences(context, storedPrefsName(token, instanceName), listener);

        final String timeEventsPrefsName =
                "com.mixpanel.android.mpmetrics.MixpanelAPI.TimeEvents_" + instanceKey;
        final Future<SharedPreferences> timeEventsPrefs =
                sPrefsLoader.loadPreferences(context, timeEventsPrefsName, null);

        final String mixpanelPrefsName = "com.mixpanel.android.mpmetrics.Mixpanel";
        final Future<SharedPreferences> mixpanelPrefs =
                sPrefsLoader.loadPreferences(context, mixpanelPrefsName, null);

        return new PersistentIdentity(
                referrerPreferences, storedPreferences, timeEventsPrefs, mixpanelPrefs, deviceIdProvider);
    }

    private static String storedPrefsName(String token, String instanceName) {
        return "com.mixpanel.android.mpmetrics.MixpanelAPI_"
                + MPConfig.resolveInstanceKey(instanceName, token);
    }

    // Hierarchical groups ingestion requires $company_id, so it is never stripped there
    private static Set<String> withoutCompanyId(Set<String> excludeProperties) {
        if (!excludeProperties.contains(COMPANY_ID_GROUP_KEY)) {
            return excludeProperties;
        }
        MPLog.w(
                LOGTAG,
                "MixpanelOptions.excludeProperties contains $company_id, which hierarchical groups "
                        + "projects require on every event, so it is kept.");
        Set<String> kept = new LinkedHashSet<>(excludeProperties);
        kept.remove(COMPANY_ID_GROUP_KEY);
        return Collections.unmodifiableSet(kept);
    }

    private static void warnIfStrippingLibProperties(Set<String> excludeProperties) {
        if (excludeProperties.contains("mp_lib") || excludeProperties.contains("$lib_version")) {
            MPLog.w(
                    LOGTAG,
                    "MixpanelOptions.excludeProperties is stripping 'mp_lib' and/or"
                            + " '$lib_version'. These are not required for ingestion or identity,"
                            + " but Mixpanel uses them to identify the SDK source and version of"
                            + " each event — stripping them is not recommended.");
        }
    }

    /* package */ boolean sendAppOpen() {
        return !mConfig.getDisableAppOpenEvent();
    }

    ///////////////////////

    private class PeopleImpl implements People {
        @Override
        public void identify(String distinctId) {
            if (hasOptedOutTracking()) return;
            MPLog.w(
                    LOGTAG,
                    "People.identify() is deprecated and calling it is no longer necessary, "
                            + "please use MixpanelAPI.identify() and set 'usePeople' to true instead");
            if (distinctId == null) {
                MPLog.e(LOGTAG, "Can't identify with null distinct_id.");
                return;
            }
            if (!distinctId.equals(mPersistentIdentity.getEventsDistinctId())) {
                MPLog.w(
                        LOGTAG,
                        "Identifying with a distinct_id different from the one being set by"
                                + " MixpanelAPI.identify() is not supported.");
                return;
            }
            identify_people(distinctId);
        }

        private void identify_people(String distinctId) {
            if (mHierarchicalGroups) {
                // Queues the move under the lock that profile updates hold while they choose where
                // to queue, so no update lands in the anonymous queue after this move
                synchronized (mPersistentIdentity) {
                    mPersistentIdentity.setPeopleDistinctId(distinctId);
                    pushWaitingUserProfileRecord(distinctId, mPersistentIdentity.getEventsCompanyId());
                }
                return;
            }
            synchronized (mPersistentIdentity) {
                mPersistentIdentity.setPeopleDistinctId(distinctId);
            }
            pushWaitingPeopleRecord(distinctId);
        }

        @Override
        public void setMap(Map<String, Object> properties) {
            if (hasOptedOutTracking()) return;
            if (null == properties) {
                MPLog.e(LOGTAG, "setMap does not accept null properties");
                return;
            }

            try {
                set(new JSONObject(properties));
            } catch (NullPointerException e) {
                MPLog.w(LOGTAG, "Can't have null keys in the properties of setMap!");
            }
        }

        @Override
        public void set(JSONObject properties) {
            if (hasOptedOutTracking()) return;
            try {
                final JSONObject sendProperties = new JSONObject(mDeviceInfo);
                for (final Iterator<?> iter = properties.keys(); iter.hasNext(); ) {
                    final String key = (String) iter.next();
                    sendProperties.put(key, properties.get(key));
                }
                AnalyticsMessages.applyExcludeProperties(sendProperties, mExcludeProperties);

                recordPeopleUpdate("$set", sendProperties);
            } catch (final JSONException e) {
                MPLog.e(LOGTAG, "Exception setting people properties", e);
            }
        }

        @Override
        public void set(String property, Object value) {
            if (hasOptedOutTracking()) return;
            try {
                set(new JSONObject().put(property, value));
            } catch (final JSONException e) {
                MPLog.e(LOGTAG, "set", e);
            }
        }

        @Override
        public void setOnceMap(Map<String, Object> properties) {
            if (hasOptedOutTracking()) return;
            if (null == properties) {
                MPLog.e(LOGTAG, "setOnceMap does not accept null properties");
                return;
            }
            try {
                setOnce(new JSONObject(properties));
            } catch (NullPointerException e) {
                MPLog.w(LOGTAG, "Can't have null keys in the properties setOnceMap!");
            }
        }

        @Override
        public void setOnce(JSONObject properties) {
            if (hasOptedOutTracking()) return;
            try {
                recordPeopleUpdate("$set_once", properties);
            } catch (final JSONException e) {
                MPLog.e(LOGTAG, "Exception setting people properties");
            }
        }

        @Override
        public void setOnce(String property, Object value) {
            if (hasOptedOutTracking()) return;
            try {
                setOnce(new JSONObject().put(property, value));
            } catch (final JSONException e) {
                MPLog.e(LOGTAG, "set", e);
            }
        }

        @Override
        public void increment(Map<String, ? extends Number> properties) {
            if (hasOptedOutTracking()) return;
            final JSONObject json = new JSONObject(properties);
            try {
                recordPeopleUpdate("$add", json);
            } catch (final JSONException e) {
                MPLog.e(LOGTAG, "Exception incrementing properties", e);
            }
        }

        @Override
        // Must be thread safe
        public void merge(String property, JSONObject updates) {
            if (hasOptedOutTracking()) return;
            final JSONObject mergeMessage = new JSONObject();
            try {
                mergeMessage.put(property, updates);
                recordPeopleUpdate("$merge", mergeMessage);
            } catch (final JSONException e) {
                MPLog.e(LOGTAG, "Exception merging a property", e);
            }
        }

        @Override
        public void increment(String property, double value) {
            if (hasOptedOutTracking()) return;
            final Map<String, Double> map = new HashMap<String, Double>();
            map.put(property, value);
            increment(map);
        }

        @Override
        public void append(String name, Object value) {
            if (hasOptedOutTracking()) return;
            try {
                final JSONObject properties = new JSONObject();
                properties.put(name, value);
                recordPeopleUpdate("$append", properties);
            } catch (final JSONException e) {
                MPLog.e(LOGTAG, "Exception appending a property", e);
            }
        }

        @Override
        public void union(String name, JSONArray value) {
            if (hasOptedOutTracking()) return;
            try {
                final JSONObject properties = new JSONObject();
                properties.put(name, value);
                recordPeopleUpdate("$union", properties);
            } catch (final JSONException e) {
                MPLog.e(LOGTAG, "Exception unioning a property");
            }
        }

        @Override
        public void remove(String name, Object value) {
            if (hasOptedOutTracking()) return;
            try {
                final JSONObject properties = new JSONObject();
                properties.put(name, value);
                recordPeopleUpdate("$remove", properties);
            } catch (final JSONException e) {
                MPLog.e(LOGTAG, "Exception appending a property", e);
            }
        }

        @Override
        public void unset(String name) {
            if (hasOptedOutTracking()) return;
            try {
                final JSONArray names = new JSONArray();
                names.put(name);
                recordPeopleUpdate("$unset", names);
            } catch (final JSONException e) {
                MPLog.e(LOGTAG, "Exception unsetting a property", e);
            }
        }

        @Override
        public void trackCharge(double amount, JSONObject properties) {
            if (hasOptedOutTracking()) return;
            final Date now = new Date();
            final DateFormat dateFormat = new SimpleDateFormat(ENGAGE_DATE_FORMAT_STRING, Locale.US);
            dateFormat.setTimeZone(TimeZone.getTimeZone("UTC"));

            try {
                final JSONObject transactionValue = new JSONObject();
                transactionValue.put("$amount", amount);
                transactionValue.put("$time", dateFormat.format(now));

                if (null != properties) {
                    for (final Iterator<?> iter = properties.keys(); iter.hasNext(); ) {
                        final String key = (String) iter.next();
                        transactionValue.put(key, properties.get(key));
                    }
                }

                this.append("$transactions", transactionValue);
            } catch (final JSONException e) {
                MPLog.e(LOGTAG, "Exception creating new charge", e);
            }
        }

        /** Permanently clear the whole transaction history for the identified people profile. */
        @Override
        public void clearCharges() {
            // trackCharge has no hierarchical groups equivalent, so there are no charges to clear
            if (mHierarchicalGroups) {
                MPLog.e(
                        LOGTAG,
                        "clearCharges is not supported for hierarchical groups projects, which can't "
                                + "trackCharge. The update was dropped.");
                return;
            }
            this.unset("$transactions");
        }

        @Override
        public void deleteUser() {
            try {
                recordPeopleUpdate("$delete", JSONObject.NULL);
            } catch (final JSONException e) {
                MPLog.e(LOGTAG, "Exception deleting a user");
            }
        }

        @Override
        public String getDistinctId() {
            return mPersistentIdentity.getPeopleDistinctId();
        }

        @Override
        public People withIdentity(final String distinctId) {
            if (null == distinctId) {
                return null;
            }
            return new PeopleImpl() {
                @Override
                public String getDistinctId() {
                    return distinctId;
                }

                @Override
                public void identify(String distinctId) {
                    throw new RuntimeException("This MixpanelPeople object has a fixed, constant distinctId");
                }

                @Override
                String hierarchicalGroupsUnsupportedReason() {
                    return "withIdentity(String) is not supported for hierarchical groups projects, which "
                            + "identify a user by company and user id. Use identify(new MixpanelIdentity(userId, "
                            + "companyId)) and getPeople().";
                }
            };
        }

        // Why this People can't update a hierarchical groups user profile, or null when it can
        String hierarchicalGroupsUnsupportedReason() {
            return null;
        }

        private void recordPeopleUpdate(String actionType, Object properties) throws JSONException {
            if (!mHierarchicalGroups) {
                recordPeopleMessage(stdPeopleMessage(actionType, properties));
                return;
            }
            final String unsupportedReason = hierarchicalGroupsUnsupportedReason();
            if (unsupportedReason != null) {
                MPLog.e(LOGTAG, unsupportedReason + " The " + actionType + " update was dropped.");
                return;
            }
            // A hierarchical groups user profile is a group profile keyed by $user_id, so it
            // supports only what /groups supports.
            if (!GROUP_OPERATIONS.contains(actionType)) {
                MPLog.e(
                        LOGTAG,
                        actionType + " is not supported for hierarchical groups projects, whose user "
                                + "profiles are group profiles keyed by $user_id. Supported operations are "
                                + GROUP_OPERATIONS + ", so increment, append, merge and trackCharge have no "
                                + "hierarchical groups equivalent. The update was dropped.");
                return;
            }
            // Read the identity and queue the update under the lock identify holds while it changes
            // the identity and queues the move of updates waiting for it. The worker handles messages
            // in order, so an update is either queued anonymously before the move and moved with the
            // others, or sent to the identified user's profile after it, and none waits for a later
            // identify. One snapshot also keeps a concurrent identify from updating one user's
            // profile in another company.
            synchronized (mPersistentIdentity) {
                final String userId = getDistinctId();
                final String companyId = mPersistentIdentity.getEventsCompanyId();
                if (userId == null || companyId == null) {
                    // Queued like an anonymous people update, and sent to the $user_id profile at
                    // identify(MixpanelIdentity)
                    recordPeopleMessage(anonymousUserProfileMessage(actionType, properties));
                    return;
                }
                recordGroupMessage(
                        stdGroupMessage(USER_ID_GROUP_KEY, userId, companyId, actionType, properties));
            }
        }

        // A user profile update with no profile yet. Without $distinct_id it is queued with the
        // anonymous people updates, and identify adds the $user_id profile's group keys.
        private JSONObject anonymousUserProfileMessage(String actionType, Object properties)
                throws JSONException {
            final JSONObject dataObj = new JSONObject();
            dataObj.put(actionType, properties);
            dataObj.put("$token", mToken);
            dataObj.put("$time", System.currentTimeMillis());
            dataObj.put("$mp_metadata", mSessionMetadata.getMetadataForPeople());
            return dataObj;
        }

        private JSONObject stdPeopleMessage(String actionType, Object properties) throws JSONException {
            final JSONObject dataObj = new JSONObject();
            final String distinctId = getDistinctId(); // TODO ensure getDistinctId is thread safe
            final String anonymousId = getAnonymousId();
            dataObj.put(actionType, properties);
            dataObj.put("$token", mToken);
            dataObj.put("$time", System.currentTimeMillis());
            dataObj.put("$had_persisted_distinct_id", mPersistentIdentity.getHadPersistedDistinctId());
            if (null != anonymousId) {
                dataObj.put("$device_id", anonymousId);
            }
            if (null != distinctId) {
                dataObj.put("$distinct_id", distinctId);
                dataObj.put("$user_id", distinctId);
            }
            dataObj.put("$mp_metadata", mSessionMetadata.getMetadataForPeople());
            return dataObj;
        }

        @Override
        public boolean isIdentified() {
            return getDistinctId() != null;
        }
    } // PeopleImpl

    private class GroupImpl implements Group {
        private final String mGroupKey;
        private final Object mGroupID;

        public GroupImpl(String groupKey, Object groupID) {
            mGroupKey = groupKey;
            mGroupID = groupID;
        }

        @Override
        public void setMap(Map<String, Object> properties) {
            if (hasOptedOutTracking()) return;
            if (null == properties) {
                MPLog.e(LOGTAG, "setMap does not accept null properties");
                return;
            }

            set(new JSONObject(properties));
        }

        @Override
        public void set(JSONObject properties) {
            if (hasOptedOutTracking()) return;
            try {
                final JSONObject sendProperties = new JSONObject();
                for (final Iterator<?> iter = properties.keys(); iter.hasNext(); ) {
                    final String key = (String) iter.next();
                    sendProperties.put(key, properties.get(key));
                }

                final JSONObject message = stdGroupMessage("$set", sendProperties);
                recordGroupMessage(message);
            } catch (final JSONException e) {
                MPLog.e(LOGTAG, "Exception setting group properties", e);
            }
        }

        @Override
        public void set(String property, Object value) {
            if (hasOptedOutTracking()) return;
            try {
                set(new JSONObject().put(property, value));
            } catch (final JSONException e) {
                MPLog.e(LOGTAG, "set", e);
            }
        }

        @Override
        public void setOnceMap(Map<String, Object> properties) {
            if (hasOptedOutTracking()) return;
            if (null == properties) {
                MPLog.e(LOGTAG, "setOnceMap does not accept null properties");
                return;
            }
            try {
                setOnce(new JSONObject(properties));
            } catch (NullPointerException e) {
                MPLog.w(LOGTAG, "Can't have null keys in the properties for setOnceMap!");
            }
        }

        @Override
        public void setOnce(JSONObject properties) {
            if (hasOptedOutTracking()) return;
            try {
                final JSONObject message = stdGroupMessage("$set_once", properties);
                recordGroupMessage(message);
            } catch (final JSONException e) {
                MPLog.e(LOGTAG, "Exception setting group properties");
            }
        }

        @Override
        public void setOnce(String property, Object value) {
            if (hasOptedOutTracking()) return;
            try {
                setOnce(new JSONObject().put(property, value));
            } catch (final JSONException e) {
                MPLog.e(LOGTAG, "Property name cannot be null", e);
            }
        }

        @Override
        public void union(String name, JSONArray value) {
            if (hasOptedOutTracking()) return;
            try {
                final JSONObject properties = new JSONObject();
                properties.put(name, value);
                final JSONObject message = stdGroupMessage("$union", properties);
                recordGroupMessage(message);
            } catch (final JSONException e) {
                MPLog.e(LOGTAG, "Exception unioning a property", e);
            }
        }

        @Override
        public void remove(String name, Object value) {
            if (hasOptedOutTracking()) return;
            try {
                final JSONObject properties = new JSONObject();
                properties.put(name, value);
                final JSONObject message = stdGroupMessage("$remove", properties);
                recordGroupMessage(message);
            } catch (final JSONException e) {
                MPLog.e(LOGTAG, "Exception removing a property", e);
            }
        }

        @Override
        public void unset(String name) {
            if (hasOptedOutTracking()) return;
            try {
                final JSONArray names = new JSONArray();
                names.put(name);
                final JSONObject message = stdGroupMessage("$unset", names);
                recordGroupMessage(message);
            } catch (final JSONException e) {
                MPLog.e(LOGTAG, "Exception unsetting a property", e);
            }
        }

        @Override
        public void deleteGroup() {
            try {
                final JSONObject message = stdGroupMessage("$delete", JSONObject.NULL);
                recordGroupMessage(message);
                mGroups.remove(makeMapKey(mGroupKey, mGroupID));
            } catch (final JSONException e) {
                MPLog.e(LOGTAG, "Exception deleting a group", e);
            }
        }

        private JSONObject stdGroupMessage(String actionType, Object properties) throws JSONException {
            String companyId = null;
            if (mHierarchicalGroups) {
                // A company handle stays bound to its own company across identify() and reset()
                companyId = COMPANY_ID_GROUP_KEY.equals(mGroupKey)
                        ? String.valueOf(mGroupID)
                        : mPersistentIdentity.getEventsCompanyId();
            }
            return MixpanelAPI.this.stdGroupMessage(mGroupKey, mGroupID, companyId, actionType, properties);
        }
    } // GroupImpl

    private JSONObject stdGroupMessage(
            String groupKey, Object groupID, String companyId, String actionType, Object properties)
            throws JSONException {
        final JSONObject dataObj = new JSONObject();

        dataObj.put(actionType, properties);
        dataObj.put("$token", mToken);
        dataObj.put("$time", System.currentTimeMillis());
        dataObj.put("$group_key", groupKey);
        dataObj.put("$group_id", groupID);
        // Hierarchical groups require $company_id at the top level of every /groups write
        if (companyId != null) {
            dataObj.put("$company_id", companyId);
        }
        dataObj.put("$mp_metadata", mSessionMetadata.getMetadataForPeople());

        return dataObj;
    }

    protected void track(String eventName, JSONObject properties, boolean isAutomaticEvent) {
        if (hasOptedOutTracking() || (isAutomaticEvent && !mTrackAutomaticEvents)) {
            return;
        }

        final Long eventBegin;
        synchronized (mEventTimings) {
            eventBegin = mEventTimings.get(eventName);
            mEventTimings.remove(eventName);
            mPersistentIdentity.removeTimedEvent(eventName);
        }

        try {
            final AnalyticsMessages.EventDescription eventDescription =
                    buildEventDescription(eventName, properties, isAutomaticEvent, eventBegin);
            mMessages.eventsMessage(eventDescription);
            // Post first-time event check directly to the FeatureFlagManager handler
            // thread from the calling thread, rather than routing through the
            // AnalyticsMessages worker. This ensures that when track() and getVariant()
            // are called sequentially on the same thread, the check is queued on the
            // handler before getVariant's lookup.
            if (mFeatureFlagManager != null) {
                mFeatureFlagManager.checkFirstTimeEvent(
                        eventName, eventDescription.getProperties());
            }
        } catch (final JSONException e) {
            MPLog.e(LOGTAG, "Exception tracking event " + eventName, e);
        }
    }

    /**
     * Builds a complete EventDescription with all properties.
     * Used by track() and enqueueFirstLaunchCheck().
     */
    private AnalyticsMessages.EventDescription buildEventDescription(
            String eventName,
            JSONObject properties,
            boolean isAutomaticEvent,
            Long eventBegin) throws JSONException {
        final JSONObject messageProps = new JSONObject();

        final Map<String, String> referrerProperties = mPersistentIdentity.getReferrerProperties();
        for (final Map.Entry<String, String> entry : referrerProperties.entrySet()) {
            final String key = entry.getKey();
            final String value = entry.getValue();
            messageProps.put(key, value);
        }

        mPersistentIdentity.addSuperPropertiesToObject(messageProps);

        // Don't allow super properties or referral properties to override these fields,
        // but DO allow the caller to override them in their given properties.
        final double timeSecondsDouble = System.currentTimeMillis() / 1000.0;
        // The stored id, not getDistinctId(): it is sent only before a hierarchical user is
        // identified, and ingestion resolves an identified one from the identity keys below
        final String distinctId;
        final String anonymousId;
        final String userId;
        String companyId = null;
        // One snapshot, so a concurrent identify can't pair one user with another company
        synchronized (mPersistentIdentity) {
            distinctId = mPersistentIdentity.getEventsDistinctId();
            anonymousId = getAnonymousId();
            userId = getUserId();
            if (mHierarchicalGroups) {
                companyId = mPersistentIdentity.getEventsCompanyId();
            }
        }
        messageProps.put("time", System.currentTimeMillis());
        // On a hierarchical groups project the user is $user_id and $company_id, so no distinct_id
        if (userId == null || companyId == null) {
            messageProps.put("distinct_id", distinctId);
        } else {
            // Not one inherited from super properties either; the caller's properties may still set it
            messageProps.remove("distinct_id");
        }
        messageProps.put(
                "$had_persisted_distinct_id", mPersistentIdentity.getHadPersistedDistinctId());
        if (anonymousId != null) {
            messageProps.put("$device_id", anonymousId);
        }
        if (userId != null) {
            messageProps.put("$user_id", userId);
        }
        if (companyId != null) {
            messageProps.put("$company_id", companyId);
        }

        if (null != eventBegin) {
            final double eventBeginDouble = ((double) eventBegin) / 1000.0;
            final double secondsElapsed = timeSecondsDouble - eventBeginDouble;
            messageProps.put("$duration", secondsElapsed);
        }

        if (null != properties) {
            final Iterator<?> propIter = properties.keys();
            while (propIter.hasNext()) {
                final String key = (String) propIter.next();
                messageProps.put(key, properties.opt(key));
            }
            // On a hierarchical groups project $company_id is the identified company
            if (mHierarchicalGroups && properties.has(COMPANY_ID_GROUP_KEY)) {
                final Object callerCompanyId = properties.opt(COMPANY_ID_GROUP_KEY);
                if (companyId != null) {
                    messageProps.put(COMPANY_ID_GROUP_KEY, companyId);
                    if (!companyId.equals(callerCompanyId)) {
                        MPLog.w(
                                LOGTAG,
                                "Replaced $company_id " + callerCompanyId + " on " + eventName + " with the "
                                        + "identified company " + companyId + ". Set the company with "
                                        + "identify(new MixpanelIdentity(userId, companyId)).");
                    }
                } else {
                    messageProps.remove(COMPANY_ID_GROUP_KEY);
                    MPLog.w(
                            LOGTAG,
                            "Removed $company_id " + callerCompanyId + " from " + eventName + ": no company "
                                    + "is identified. Set the company with identify(new "
                                    + "MixpanelIdentity(userId, companyId)).");
                }
            }
        }

        return new AnalyticsMessages.EventDescription(
                eventName,
                messageProps,
                mToken,
                isAutomaticEvent,
                mSessionMetadata.getMetadataForEvent(),
                mExcludeProperties);
    }

    private void recordPeopleMessage(JSONObject message) {
        if (hasOptedOutTracking()) return;
        mMessages.peopleMessage(new AnalyticsMessages.PeopleDescription(message, mToken));
    }

    private void recordGroupMessage(JSONObject message) {
        if (hasOptedOutTracking()) return;
        if (mHierarchicalGroups && !message.has("$company_id")) {
            MPLog.e(
                    LOGTAG,
                    "Group profile updates for hierarchical groups projects require a company. Call "
                            + "identify(new MixpanelIdentity(userId, companyId)) first. The update to "
                            + message.opt("$group_key") + "=" + message.opt("$group_id") + " was dropped.");
            return;
        }
        if (message.has("$group_key") && message.has("$group_id")) {
            mMessages.groupMessage(new AnalyticsMessages.GroupDescription(message, mToken));
        } else {
            MPLog.e(LOGTAG, "Attempt to update group without key and value--this should not happen.");
        }
    }

    /**
     * Queues a first-launch check to be performed on the worker thread, avoiding disk I/O
     * on the main thread. If it's the first launch, the FIRST_OPEN event will be tracked.
     */
    private void enqueueFirstLaunchCheck() {
        try {
            final AnalyticsMessages.EventDescription eventDescription =
                    buildEventDescription(AutomaticEvents.FIRST_OPEN, null, true, null);

            final AnalyticsMessages.FirstLaunchDescription firstLaunchDescription =
                    new AnalyticsMessages.FirstLaunchDescription(
                            mToken,
                            eventDescription,
                            mPersistentIdentity,
                            mFeatureFlagManager::checkFirstTimeEvent);
            mMessages.checkFirstLaunchMessage(firstLaunchDescription);
        } catch (final JSONException e) {
            MPLog.e(LOGTAG, "Exception preparing first launch check", e);
        }
    }

    // What feature flags read from this instance. It reads the distinct id without the warning
    // getDistinctId() logs on a hierarchical groups project, since the app didn't ask for it.
    private class FlagsDelegate implements FeatureFlagDelegate {
        @Override
        public MPConfig getMPConfig() {
            return MixpanelAPI.this.getMPConfig();
        }

        @Override
        public String getDistinctId() {
            return resolveDistinctId();
        }

        @Override
        public String getAnonymousId() {
            return MixpanelAPI.this.getAnonymousId();
        }

        @Override
        public MixpanelIdentity getIdentity() {
            return MixpanelAPI.this.getIdentity();
        }

        @Override
        public void track(String eventName, JSONObject properties) {
            MixpanelAPI.this.track(eventName, properties);
        }

        @Override
        public String getToken() {
            return MixpanelAPI.this.getToken();
        }
    }

    private void pushWaitingPeopleRecord(String distinctId) {
        mMessages.pushAnonymousPeopleMessage(
                new AnalyticsMessages.PushAnonymousPeopleDescription(distinctId, mToken));
    }

    // Like pushWaitingPeopleRecord, sends the profile updates queued before identify, here to the
    // user's $user_id group profile in their company on a hierarchical groups project.
    private void pushWaitingUserProfileRecord(@Nullable String userId, @Nullable String companyId) {
        if (userId == null || companyId == null) {
            return;
        }
        mMessages.pushAnonymousPeopleMessage(
                new AnalyticsMessages.PushAnonymousPeopleDescription(userId, companyId, mToken));
    }

    private static void registerAppLinksListeners(Context context, final MixpanelAPI mixpanel) {
        // Register a BroadcastReceiver to receive com.parse.bolts.measurement_event and track a call to
        // mixpanel
        try {
            final Class<?> clazz =
                    Class.forName("androidx.localbroadcastmanager.content.LocalBroadcastManager");
            final Method methodGetInstance = clazz.getMethod("getInstance", Context.class);
            final Method methodRegisterReceiver =
                    clazz.getMethod("registerReceiver", BroadcastReceiver.class, IntentFilter.class);
            final Object localBroadcastManager = methodGetInstance.invoke(null, context);
            methodRegisterReceiver.invoke(
                    localBroadcastManager,
                    new BroadcastReceiver() {
                        @Override
                        public void onReceive(Context context, Intent intent) {
                            final JSONObject properties = new JSONObject();
                            final Bundle args = intent.getBundleExtra("event_args");
                            if (args != null) {
                                for (final String key : args.keySet()) {
                                    try {
                                        properties.put(key, args.get(key));
                                    } catch (final JSONException e) {
                                        MPLog.e(
                                                APP_LINKS_LOGTAG,
                                                "failed to add key \"" + key + "\" to properties for tracking bolts event",
                                                e);
                                    }
                                }
                            }
                            mixpanel.track("$" + intent.getStringExtra("event_name"), properties);
                        }
                    },
                    new IntentFilter("com.parse.bolts.measurement_event"));
        } catch (final InvocationTargetException e) {
            MPLog.d(
                    APP_LINKS_LOGTAG,
                    "Failed to invoke LocalBroadcastManager.registerReceiver() -- App Links tracking will not"
                            + " be enabled due to this exception",
                    e);
        } catch (final ClassNotFoundException e) {
            MPLog.d(
                    APP_LINKS_LOGTAG,
                    "To enable App Links tracking, add implementation"
                            + " 'androidx.localbroadcastmanager:localbroadcastmanager:1.0.0': "
                            + e.getMessage());
        } catch (final NoSuchMethodException e) {
            MPLog.d(
                    APP_LINKS_LOGTAG,
                    "To enable App Links tracking, add implementation"
                            + " 'androidx.localbroadcastmanager:localbroadcastmanager:1.0.0': "
                            + e.getMessage());
        } catch (final IllegalAccessException e) {
            MPLog.d(
                    APP_LINKS_LOGTAG,
                    "App Links tracking will not be enabled due to this exception: " + e.getMessage());
        }
    }

    private static void checkIntentForInboundAppLink(Context context) {
        // call the Bolts getTargetUrlFromInboundIntent method simply for a side effect
        // if the intent is the result of an App Link, it'll trigger al_nav_in
        // https://github.com/BoltsFramework/Bolts-Android/blob/1.1.2/Bolts/src/bolts/AppLinks.java#L86
        if (context instanceof Activity) {
            try {
                final Class<?> clazz = Class.forName("bolts.AppLinks");
                final Intent intent = ((Activity) context).getIntent();
                final Method getTargetUrlFromInboundIntent =
                        clazz.getMethod("getTargetUrlFromInboundIntent", Context.class, Intent.class);
                getTargetUrlFromInboundIntent.invoke(null, context, intent);
            } catch (final InvocationTargetException e) {
                MPLog.d(
                        APP_LINKS_LOGTAG,
                        "Failed to invoke bolts.AppLinks.getTargetUrlFromInboundIntent() -- Unable to detect"
                                + " inbound App Links",
                        e);
            } catch (final ClassNotFoundException e) {
                MPLog.d(
                        APP_LINKS_LOGTAG,
                        "Please install the Bolts library >= 1.1.2 to track App Links: " + e.getMessage());
            } catch (final NoSuchMethodException e) {
                MPLog.d(
                        APP_LINKS_LOGTAG,
                        "Please install the Bolts library >= 1.1.2 to track App Links: " + e.getMessage());
            } catch (final IllegalAccessException e) {
                MPLog.d(APP_LINKS_LOGTAG, "Unable to detect inbound App Links: " + e.getMessage());
            }
        } else {
            MPLog.d(
                    APP_LINKS_LOGTAG,
                    "Context is not an instance of Activity. To detect inbound App Links, pass an instance of"
                            + " an Activity to getInstance.");
        }
    }

    /* package */ Context getContext() {
        return mContext;
    }

    RemoteService getHttpService() {
        if (this.mHttpService == null) {
            this.mHttpService = new HttpService(false, null);
        }
        return this.mHttpService;
    }

    private final Context mContext;
    private final AnalyticsMessages mMessages;
    private final MPConfig mConfig;
    private final Boolean mTrackAutomaticEvents;
    private final String mToken;
    private final String mInstanceName;
    private final PeopleImpl mPeople;
    private final Autocapture mAutocapture;
    private final Map<String, GroupImpl> mGroups;
    private final PersistentIdentity mPersistentIdentity;
    private final Map<String, String> mDeviceInfo;
    private final Map<String, Long> mEventTimings;
    private MixpanelActivityLifecycleCallbacks mMixpanelActivityLifecycleCallbacks;
    private final SessionMetadata mSessionMetadata;
    private final FeatureFlagOptions mFeatureFlagOptions;
    private final Set<String> mExcludeProperties;
    private final boolean mHierarchicalGroups;
    // Held here because FeatureFlagManager keeps only a weak reference to its delegate
    private final FeatureFlagDelegate mFlagsDelegate = new FlagsDelegate();
    private FeatureFlagManager mFeatureFlagManager;
    private AutocaptureManager mAutocaptureManager;
    private AutocaptureOptions mAutocaptureOptions;
    private RemoteService mHttpService;
    // Flag to track if app has entered foreground
    private final AtomicBoolean mHasAppForegrounded = new AtomicBoolean(false);
    // Flag to track if initial feature flags load has been initiated
    private final AtomicBoolean mInitialFeatureFlagLoad = new AtomicBoolean(false);

    // Maps each token to a singleton MixpanelAPI instance
    private static final Map<String, Map<Context, MixpanelAPI>> sInstanceMap =
            new HashMap<String, Map<Context, MixpanelAPI>>();
    private static final SharedPreferencesLoader sPrefsLoader = new SharedPreferencesLoader();
    private static Future<SharedPreferences> sReferrerPrefs;

    private static final String LOGTAG = "MixpanelAPI.API";
    private static final String APP_LINKS_LOGTAG = "MixpanelAPI.AL";
    private static final String ENGAGE_DATE_FORMAT_STRING = "yyyy-MM-dd'T'HH:mm:ss";
    private static final String USER_ID_GROUP_KEY = "$user_id";
    private static final String COMPANY_ID_GROUP_KEY = "$company_id";
    // /groups has no $add, $append or $merge
    private static final Set<String> GROUP_OPERATIONS = Collections.unmodifiableSet(new LinkedHashSet<>(
            Arrays.asList("$set", "$set_once", "$unset", "$union", "$remove", "$delete")));
}
