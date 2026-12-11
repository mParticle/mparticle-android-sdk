package com.mparticle;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.mparticle.identity.BaseIdentityTask;
import com.mparticle.identity.IdentityApiRequest;
import com.mparticle.identity.IdentityStateListener;
import com.mparticle.internal.ConfigManager;
import com.mparticle.internal.Constants;
import com.mparticle.internal.Logger;
import com.mparticle.internal.MPUtility;
import com.mparticle.internal.PushRegistrationHelper;
import com.mparticle.internal.SideloadedKit;
import com.mparticle.networking.NetworkOptions;
import com.mparticle.networking.NetworkOptionsManager;
import com.mparticle.rokt.RoktOptions;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * class used for passing optional settings to the SDK when it is started.
 */
public class MParticleOptions {
    private BaseIdentityTask mIdentityTask;

    private Context mContext;
    private MParticle.InstallType mInstallType = MParticle.InstallType.AutoDetect;
    private MParticle.Environment mEnvironment = MParticle.Environment.AutoDetect;
    private String mApiKey;
    private String mApiSecret;
    private IdentityApiRequest mIdentifyRequest;
    private Boolean mDevicePerformanceMetricsDisabled = false;
    private Boolean mDeviceBasedConsentEnabled = false;
    private Boolean mAndroidIdEnabled = false;
    private Integer mUploadInterval = ConfigManager.DEFAULT_UPLOAD_INTERVAL;  //seconds
    private Integer mSessionTimeout = ConfigManager.DEFAULT_SESSION_TIMEOUT_SECONDS; //seconds
    private Integer mConfigMaxAge = null;
    private Integer mPersistenceMaxAgeSeconds = null;
    private Boolean mUnCaughtExceptionLogging = false;
    private MParticle.LogLevel mLogLevel = MParticle.LogLevel.DEBUG;
    private AttributionListener mAttributionListener;
    private BatchCreationListener batchCreationListener = null;
    private LocationTracking mLocationTracking;
    private PushRegistrationHelper.PushRegistration mPushRegistration;
    private Integer mIdentityConnectionTimeout = ConfigManager.DEFAULT_CONNECTION_TIMEOUT_SECONDS;
    private NetworkOptions mNetworkOptions;
    private String mDataplanId;
    private Integer mDataplanVersion;
    private RoktOptions mRoktOptions;
    private MParticle.OperatingSystem mOperatingSystem = MParticle.OperatingSystem.ANDROID;
    private DataplanOptions mDataplanOptions;
    private Map<Class, List<Configuration>> mConfigurations = new HashMap();
    private List<SideloadedKit> sideloadedKits = new ArrayList<>();
    private List<Integer> disabledKits = new ArrayList<>();
    private boolean collectCustomModulePreferences = true;
    private List<String> customModulePreferenceKeys = new ArrayList<>();
    private boolean internalRestart = false;

    private MParticleOptions() {
    }

    public MParticleOptions(@NonNull Builder builder) {
        this.mContext = builder.context;
        if (builder.apiKey != null) {
            this.mApiKey = builder.apiKey;
        }
        if (builder.apiSecret != null) {
            this.mApiSecret = builder.apiSecret;
        }
        if (builder.installType != null) {
            this.mInstallType = builder.installType;
        }
        if (builder.environment != null) {
            this.mEnvironment = builder.environment;
        }
        if (mEnvironment == null || mEnvironment == MParticle.Environment.AutoDetect) {
            if (builder.isAppDebuggable) {
                this.mEnvironment = MParticle.Environment.Development;
            } else {
                this.mEnvironment = MParticle.Environment.Production;
            }
        }
        if (builder.identifyRequest != null) {
            this.mIdentifyRequest = builder.identifyRequest;
        }
        if (builder.identityTask != null) {
            this.mIdentityTask = builder.identityTask;
        }
        if (builder.devicePerformanceMetricsDisabled != null) {
            this.mDevicePerformanceMetricsDisabled = builder.devicePerformanceMetricsDisabled;
        }
        if (builder.deviceBasedConsentEnabled != null) {
            this.mDeviceBasedConsentEnabled = builder.deviceBasedConsentEnabled;
        }
        if (builder.androidIdEnabled != null) {
            this.mAndroidIdEnabled = builder.androidIdEnabled;
        }
        Logger.info(String.format("ANDROID_ID will%s be collected based on %s settings", mAndroidIdEnabled ? "" : " not", builder.androidIdEnabled != null ? "MParticleOptions" : "default"));

        if (builder.uploadInterval != null) {
            if (builder.uploadInterval <= 0) {
                Logger.warning("Upload Interval must be a positive number, disregarding value.");
            } else {
                this.mUploadInterval = builder.uploadInterval;
            }
        }
        if (builder.sessionTimeout != null) {
            if (builder.sessionTimeout <= 0) {
                Logger.warning("Session Timeout must be a positive number, disregarding value.");
            } else {
                this.mSessionTimeout = builder.sessionTimeout;
            }
        }
        if (builder.configMaxAge != null) {
            if (builder.configMaxAge < 0) {
                Logger.warning("Config Max Age must be a positive number, disregarding value.");
            } else {
                this.mConfigMaxAge = builder.configMaxAge;
            }
        }
        if (builder.persistenceMaxAgeSeconds != null) {
            if (builder.persistenceMaxAgeSeconds <= 0) {
                Logger.warning("Persistence Max Age must be a positive number, disregarding value.");
            } else {
                this.mPersistenceMaxAgeSeconds = builder.persistenceMaxAgeSeconds;
            }
        }
        if (builder.unCaughtExceptionLogging != null) {
            this.mUnCaughtExceptionLogging = builder.unCaughtExceptionLogging;
        }
        if (builder.logLevel != null) {
            this.mLogLevel = builder.logLevel;
        }
        if (builder.attributionListener != null) {
            this.mAttributionListener = builder.attributionListener;
        }
        if (builder.batchCreationListener != null) {
            this.batchCreationListener = builder.batchCreationListener;
        }
        if (builder.locationTracking != null) {
            this.mLocationTracking = builder.locationTracking;
        }
        if (builder.pushRegistration != null) {
            this.mPushRegistration = builder.pushRegistration;
        }
        if (builder.identityConnectionTimeout != null && builder.identityConnectionTimeout >= ConfigManager.MINIMUM_CONNECTION_TIMEOUT_SECONDS) {
            this.mIdentityConnectionTimeout = builder.identityConnectionTimeout;
        } else if (builder.identityConnectionTimeout != null) {
            Logger.warning(String.format("Connection Timeout milliseconds must be a positive number, greater than %s second. Defaulting to %s seconds", String.valueOf(ConfigManager.MINIMUM_CONNECTION_TIMEOUT_SECONDS), String.valueOf(ConfigManager.DEFAULT_CONNECTION_TIMEOUT_SECONDS)));
        }
        if (builder.operatingSystem != null) {
            this.mOperatingSystem = builder.operatingSystem;
        }
        this.mNetworkOptions = NetworkOptionsManager.validateAndResolve(builder.networkOptions);
        this.mRoktOptions = builder.roktOptions;
        this.mDataplanId = builder.dataplanId;
        this.mDataplanVersion = builder.dataplanVersion;
        this.mDataplanOptions = builder.dataplanOptions;
        this.mConfigurations = builder.configurations;
        this.sideloadedKits = builder.sideloadedKits;
        this.disabledKits = builder.disabledKits;
        this.collectCustomModulePreferences = builder.collectCustomModulePreferences;
        this.customModulePreferenceKeys = builder.customModulePreferenceKeys;
        this.internalRestart = builder.internalRestart;
    }

    /**
     * @param context
     * @return
     */
    @NonNull
    public static MParticleOptions.Builder builder(@NonNull Context context) {
        return new Builder(context);
    }

    @NonNull
    public Context getContext() {
        return mContext;
    }

    /**
     * Query the InstallType.
     */
    @NonNull
    public MParticle.InstallType getInstallType() {
        return mInstallType;
    }

    /**
     * Query the Environment.
     *
     * @return
     */
    @NonNull
    public MParticle.Environment getEnvironment() {
        return mEnvironment;
    }

    /**
     * Get list of sideloadedKits kits
     *
     * @return
     */
    @NonNull
    public List<SideloadedKit> getSideloadedKits() {
        return sideloadedKits;
    }

    /**
     * Get list of disabled kits
     *
     * @return
     * */
    @NonNull
    public List<Integer> getDisabledKits() {
        return disabledKits;
    }

    /**
     * Whether the SDK may read custom module preferences out of the host app's SharedPreferences.
     *
     * @see Builder#collectCustomModulePreferences(boolean)
     */
    public boolean getCollectCustomModulePreferences() {
        return collectCustomModulePreferences;
    }

    /**
     * The SharedPreferences keys the SDK may read for custom modules in addition to its default set.
     *
     * @see Builder#customModulePreferenceKeys(List)
     */
    @NonNull
    public List<String> getCustomModulePreferenceKeys() {
        return customModulePreferenceKeys;
    }

    /**
     * Query the API Key.
     *
     * @return
     */
    @NonNull
    public String getApiKey() {
        return mApiKey;
    }

    /**
     * Query the API Secret.
     *
     * @return
     */
    @NonNull
    public String getApiSecret() {
        return mApiSecret;
    }

    /**
     * Query the Identify Request.
     *
     * @return
     */
    @Nullable
    public IdentityApiRequest getIdentifyRequest() {
        return mIdentifyRequest;
    }

    /**
     * Query whether device performance metrics are enabled or disabled.
     *
     * @return true if the are disabled, false if they are enabled
     */
    @NonNull
    public Boolean isDevicePerformanceMetricsDisabled() {
        return mDevicePerformanceMetricsDisabled;
    }

    /**
     * Query whether device-based consent is enabled.
     * <p>
     * When enabled, {@link com.mparticle.identity.MParticleUser#setConsentState(ConsentState)}
     * will persist consent at the device level in addition to the current MPID. Device-level
     * consent overrides MPID-based consent when applying consent forwarding rules and uploading events.
     *
     * @return true if device-based consent is enabled
     */
    @NonNull
    public Boolean isDeviceBasedConsentEnabled() {
        return mDeviceBasedConsentEnabled;
    }

    /**
     * Query whether Android Id collection is enabled or disabled.
     *
     * @return true if collection is enabled, false if it is disabled
     */
    @NonNull
    public Boolean isAndroidIdEnabled() {
        return mAndroidIdEnabled;
    }

    /**
     * Query the uploadInterval.
     *
     * @return the upload interval, in seconds
     * @return the upload interval, in seconds
     */
    @NonNull
    public Integer getUploadInterval() {
        return mUploadInterval;
    }

    @NonNull
    public Integer getSessionTimeout() {
        return mSessionTimeout;
    }

    @NonNull
    public Integer getConfigMaxAge() {
        return mConfigMaxAge;
    }

    /**
     * The maximum threshold (in seconds) for locally persisted events, batches, and sessions.
     * <p>
     * When {@code null} (the default), records are retained for 90 days before being deleted.
     * Values less than or equal to zero are rejected at build time and result in the default
     * being used.
     *
     * @return the configured maximum persistence age in seconds, or {@code null} when the default
     *         (90 days) applies
     * @see Builder#persistenceMaxAgeSeconds(int)
     */
    @Nullable
    public Integer getPersistenceMaxAgeSeconds() {
        return mPersistenceMaxAgeSeconds;
    }

    @NonNull
    public Boolean isUncaughtExceptionLoggingEnabled() {
        return mUnCaughtExceptionLogging;
    }

    @NonNull
    public MParticle.LogLevel getLogLevel() {
        return mLogLevel;
    }

    @Nullable
    public BaseIdentityTask getIdentityTask() {
        return mIdentityTask;
    }

    @Nullable
    public AttributionListener getAttributionListener() {
        return mAttributionListener;
    }

    @Nullable
    public BatchCreationListener getBatchCreationListener() {
        return batchCreationListener;
    }

    public boolean hasLocationTracking() {
        return mLocationTracking != null;
    }

    @Nullable
    public LocationTracking getLocationTracking() {
        return mLocationTracking;
    }

    @Nullable
    public PushRegistrationHelper.PushRegistration getPushRegistration() {
        return mPushRegistration;
    }

    public int getConnectionTimeout() {
        return mIdentityConnectionTimeout;
    }

    @NonNull
    public NetworkOptions getNetworkOptions() {
        return mNetworkOptions;
    }

    @NonNull
    public RoktOptions getRoktOptions() {
        return mRoktOptions;
    }

    @Nullable
    public String getDataplanId() {
        return mDataplanId;
    }

    @Nullable
    public Integer getDataplanVersion() {
        return mDataplanVersion;
    }

    @NonNull
    public MParticle.OperatingSystem getOperatingSystem() {
        return mOperatingSystem;
    }

    @Nullable
    public DataplanOptions getDataplanOptions() {
        return mDataplanOptions;
    }

    @NonNull
    public List<Configuration> getConfigurations() {
        return new ArrayList(mConfigurations.values());
    }

    @Nullable
    public <T extends Configuration> T getConfiguration(Class<T> clazz) {
        for (List<? extends Configuration> configurations : mConfigurations.values()) {
            for (Configuration configuration : configurations) {
                if (configuration.getClass() == clazz) {
                    return (T) configuration;
                }
            }
        }
        return null;
    }


    @NonNull
    public <T> List<Configuration<T>> getConfigurationsForTarget(Class<T> clazz) {
        List list = mConfigurations.get(clazz);
        if (list == null) {
            return new ArrayList<Configuration<T>>();
        } else {
            return new ArrayList<Configuration<T>>(list);
        }
    }

    public static class Builder {
        private Context context;
        String apiKey;
        String apiSecret;
        private MParticle.InstallType installType;
        private MParticle.Environment environment;
        private IdentityApiRequest identifyRequest;
        private Boolean devicePerformanceMetricsDisabled = null;
        private Boolean deviceBasedConsentEnabled = null;
        private Boolean androidIdEnabled = null;
        private Integer uploadInterval = null;
        private Integer sessionTimeout = null;
        private Integer configMaxAge = null;
        private Integer persistenceMaxAgeSeconds = null;
        private Boolean unCaughtExceptionLogging = null;
        MParticle.LogLevel logLevel = null;
        BaseIdentityTask identityTask;
        private AttributionListener attributionListener;
        private BatchCreationListener batchCreationListener;
        private ConfigManager configManager;
        private LocationTracking locationTracking;
        private PushRegistrationHelper.PushRegistration pushRegistration;
        private Integer identityConnectionTimeout = null;
        private NetworkOptions networkOptions;
        private String dataplanId;
        private Integer dataplanVersion;
        private MParticle.OperatingSystem operatingSystem;
        private DataplanOptions dataplanOptions;
        private RoktOptions roktOptions;
        private Map<Class, List<Configuration>> configurations = new HashMap();
        private boolean isAppDebuggable;
        private List<SideloadedKit> sideloadedKits = new ArrayList<>();
        private List<Integer> disabledKits = new ArrayList<>();
        private boolean collectCustomModulePreferences = true;
        private List<String> customModulePreferenceKeys = new ArrayList<>();
        private boolean internalRestart = false;

        private Builder(Context context) {
            this.context = context;
        }

        /**
         * Register an Api Key and Secret to be used for the SDK. This is a required field, and your
         * app will not function properly if you do not provide a valid Key and Secret.
         *
         * @param apiKey    the Api Key
         * @param apiSecret the Api Secret
         * @return the instance of the builder, for chaining calls
         */
        @NonNull
        public Builder credentials(@NonNull String apiKey, @NonNull String apiSecret) {
            this.apiKey = apiKey;
            this.apiSecret = apiSecret;
            return this;
        }

        /**
         * Indicate a known {@link com.mparticle.MParticle.InstallType}. If this method is not used,
         * a default type of MParticle.InstallType.AutoDetect will be used.
         *
         * @param installType
         * @return the instance of the builder, for chaining calls
         * @see com.mparticle.MParticle.InstallType
         */
        @NonNull
        public Builder installType(@NonNull MParticle.InstallType installType) {
            this.installType = installType;
            return this;
        }

        /**
         * Add sideloaded kits
         *
         * @param kits
         * @return
         */
        @NonNull
        public Builder sideloadedKits(@NonNull List<SideloadedKit> kits) {
            List<SideloadedKit> _kits = new ArrayList<>();
            for (SideloadedKit kit : kits) {
                if (kit.kitId() < 1000000) {
                    Logger.error("Sideloaded kit " + kit.getName() + " must have a kitId greater or equal than 1000000, current one is " + kit.kitId() + " and will not be included.");
                } else {
                    _kits.add(kit);
                }
            }
            this.sideloadedKits = _kits;
            return this;
        }

        /**
         * Indicate a known {@link com.mparticle.MParticle.Environment} the Application will be running in. If this method is not used.
         * a default Environment of MParticle.Environment.AutoDetect will be used.
         *
         * @param environment
         * @return
         */
        @NonNull
        public Builder environment(@NonNull MParticle.Environment environment) {
            this.environment = environment;
            return this;
        }

        /**
         * Add disable kits option
         *
         * @param kits
         * @return
         */
        @NonNull
        public Builder disabledKits(@NonNull List<Integer> kits) {
            disabledKits.addAll(kits);
            return this;
        }

        /**
         * Whether the SDK may read custom module preferences out of the host app's SharedPreferences.
         *
         * Custom modules let the configuration forward a small, fixed set of Adobe Mobile Services
         * values the Adobe SDK stores in SharedPreferences. Set this to false to stop the SDK
         * reading SharedPreferences for custom modules entirely, whatever the configuration asks for.
         *
         * Defaults to true.
         *
         * @param collect whether custom module preferences may be read
         * @return the instance of the builder, for chaining calls
         * @see #customModulePreferenceKeys(List)
         */
        @NonNull
        public Builder collectCustomModulePreferences(boolean collect) {
            this.collectCustomModulePreferences = collect;
            return this;
        }

        /**
         * Additional SharedPreferences keys the SDK may read for custom modules.
         *
         * The SDK reads only the Adobe Mobile Services values custom modules were built to carry,
         * and ignores any other key the configuration names. List a key here to allow it as well; keys
         * outside the default set and this list are never read, and each one ignored is logged. The
         * configuration still chooses which SharedPreferences file a listed key is read from.
         *
         * Has no effect when {@link #collectCustomModulePreferences(boolean)} is false.
         *
         * @param keys the additional keys the SDK may read
         * @return the instance of the builder, for chaining calls
         * @see #collectCustomModulePreferences(boolean)
         */
        @NonNull
        public Builder customModulePreferenceKeys(@NonNull List<String> keys) {
            this.customModulePreferenceKeys = new ArrayList<>(keys);
            return this;
        }

        /**
         * Register an IdentityApiRequest which will be passed to an {@link com.mparticle.identity.IdentityApi#identify(IdentityApiRequest)}
         * request when the SDK starts in order to interact with the results of this call, without registering
         * a global listener in {@link com.mparticle.identity.IdentityApi#addIdentityStateListener(IdentityStateListener)}, register
         * a BaseIdentityTask with {@link #identifyTask(BaseIdentityTask)}. If this method is not called,
         * an Identify request using the most recent current user will be used, or if this is a first-run,
         * and empty request will be used.
         *
         * @param identifyRequest
         * @return the instance of the builder, for chaining calls
         * @see IdentityApiRequest
         */
        @NonNull
        public Builder identify(@NonNull IdentityApiRequest identifyRequest) {
            this.identifyRequest = identifyRequest;
            return this;
        }

        /**
         * Register an BaseIdentityTask, which can be used to interact with the asynchronous results
         * of an {@link #identify(IdentityApiRequest)} request.
         *
         * @param task
         * @return the instance of the builder, for chaining calls
         * @see BaseIdentityTask
         */
        @NonNull
        public Builder identifyTask(@NonNull BaseIdentityTask task) {
            this.identityTask = task;
            return this;
        }

        /**
         * Disable CPU and memory usage collection.
         *
         * @param disabled
         * @return the instance of the builder, for chaining calls
         */
        @NonNull
        public Builder devicePerformanceMetricsDisabled(boolean disabled) {
            this.devicePerformanceMetricsDisabled = disabled;
            return this;
        }

        /**
         * Enable device-based consent.
         * <p>
         * When enabled, consent set via {@link com.mparticle.identity.MParticleUser#setConsentState(ConsentState)}
         * is stored at the device level and overrides MPID-based consent when applying consent forwarding
         * rules and uploading events. This is useful when consent is collected before the user's MPID is known
         * or when the MPID changes during a flow such as checkout.
         *
         * @param enabled true to enable device-based consent
         * @return the instance of the builder, for chaining calls
         */
        @NonNull
        public Builder deviceBasedConsentEnabled(boolean enabled) {
            this.deviceBasedConsentEnabled = enabled;
            return this;
        }

        /**
         * By default, the SDK will NOT collect <a href="http://developer.android.com/reference/android/provider/Settings.Secure.html#ANDROID_ID">Android Id</a> for the purpose
         * of anonymous analytics. If you're not using an mParticle integration that consumes Android ID and you would like to collect it, use this API to enable collection
         *
         * @param enabled true to enable collection (false by default)
         * @return the instance of the builder, for chaining calls
         */
        @NonNull
        public Builder androidIdEnabled(boolean enabled) {
            this.androidIdEnabled = enabled;
            return this;
        }

        /**
         * Set the upload interval period to control how frequently uploads occur.
         *
         * @param uploadInterval the number of seconds between uploads
         * @return the instance of the builder, for chaining calls
         */
        @NonNull
        public Builder uploadInterval(int uploadInterval) {
            this.uploadInterval = uploadInterval;
            return this;
        }

        /**
         * Set the user session timeout interval.
         * <p></p>
         * A session has ended once the application has been in the background for more than this timeout.
         *
         * @param sessionTimeout Session timeout in seconds
         * @return the instance of the builder, for chaining calls
         */
        @NonNull
        public Builder sessionTimeout(int sessionTimeout) {
            this.sessionTimeout = sessionTimeout;
            return this;
        }

        /**
         * Set a maximum threshold for stored configuration age.
         * <p>
         * When the SDK starts, before we attempt to fetch a fresh config from the server, we
         * will load the most recent previous config from disk. when configMaxAge is set, we will
         * check the timestamp on that config and, if it's age is greater than the threshold, instead
         * of loading it we will delete it and wait for the fresh config to arrive.
         * <p>
         * This field is especially useful if your application often updates the kit/forwarding logic and
         * has a portion of user's who experience prolonged network interruptions. In these cases, a reasonable
         * configMaxAge will prevent those users from potentially using very forwarding logic
         *
         * @param configMaxAge the upper limit for config age, in seconds
         * @return the instance of the builder, for chaining calls
         */
        @NonNull
        public Builder configMaxAgeSeconds(int configMaxAge) {
            this.configMaxAge = configMaxAge;
            return this;
        }

        /**
         * Set a maximum threshold for locally persisted events, batches, and sessions, in seconds.
         * <p>
         * By default, data is persisted for 90 days before being deleted to minimize data loss;
         * however, this can lead to excessive storage usage on some users' devices. This is
         * exacerbated if your app logs a large number of events, or events carrying a lot of data
         * (attributes, etc.).
         * <p>
         * Set a lower value (for example, 48 hours or 1 week) if you have storage usage concerns.
         * Alternatively, if you have data loss concerns, set a longer value than the default.
         * <p>
         * This is the Android equivalent of the iOS SDK's
         * {@code MParticleOptions.persistenceMaxAgeSeconds} option.
         *
         * @param persistenceMaxAgeSeconds the upper limit, in seconds, for how long persisted
         *                                 data may live on disk. Must be greater than zero;
         *                                 non-positive values are rejected and the default
         *                                 (90 days) is used instead
         * @return the instance of the builder, for chaining calls
         */
        @NonNull
        public Builder persistenceMaxAgeSeconds(int persistenceMaxAgeSeconds) {
            this.persistenceMaxAgeSeconds = persistenceMaxAgeSeconds;
            return this;
        }

        /**
         * Enable or disable mParticle exception handling to automatically log events on uncaught exceptions.
         *
         * @return the instance of the builder, for chaining calls
         */
        @NonNull
        public Builder enableUncaughtExceptionLogging(boolean enable) {
            this.unCaughtExceptionLogging = enable;
            return this;
        }

        /**
         * Set the minimum log level for the SDK. The log level
         * is used to moderate the amount of messages that are printed by the SDK
         * to the console. Note that while the SDK is in the Production,
         * <i>log messages at or above this level will be printed</i>.
         *
         * @param logLevel the preferred level of logging
         * @return the instance of the builder, for chaining calls
         * @see MParticle.LogLevel
         */
        @NonNull
        public Builder logLevel(@NonNull MParticle.LogLevel logLevel) {
            this.logLevel = logLevel;
            return this;
        }

        /**
         * Register a callback for when an attribution is received.
         *
         * @param attributionListener an instance of the AttributionListener callback
         * @return the instance of the builder, for chaining calls
         * @see AttributionListener
         */
        @NonNull
        public Builder attributionListener(@Nullable AttributionListener attributionListener) {
            this.attributionListener = attributionListener;
            return this;
        }

        @NonNull
        public Builder batchCreationListener(@Nullable BatchCreationListener batchCreationListener) {
            this.batchCreationListener = batchCreationListener;
            return this;
        }

        /**
         * Disables Location tracking.
         *
         * @return the instance of the builder, for chaining calls
         */
        @NonNull
        public Builder locationTrackingDisabled() {
            this.locationTracking = new LocationTracking(false);
            return this;
        }

        /**
         * Enables location tracking given a provider and update frequency criteria. The provider must
         * be available and the correct permissions must have been requested within your application's manifest XML file.
         *
         * @param provider    the provider key
         * @param minTime     the minimum time (in milliseconds) to trigger an update
         * @param minDistance the minimum distance (in meters) to trigger an update
         * @return the instance of the builder, for chaining calls
         */
        @NonNull
        public Builder locationTrackingEnabled(@NonNull String provider, long minTime, long minDistance) {
            this.locationTracking = new LocationTracking(provider, minTime, minDistance);
            return this;
        }

        /**
         * Manually log a push registration.
         *
         * @param instanceId the Instance Id of the push token
         * @param senderId   the Sender Id of the push token
         * @return the instance of the builder, for chaining calls
         */
        @NonNull
        public Builder pushRegistration(@NonNull String instanceId, @NonNull String senderId) {
            this.pushRegistration = new PushRegistrationHelper.PushRegistration(instanceId, senderId);
            return this;
        }

        /**
         * Set the user connection timeout interval.
         * <p></p>
         * A connection to the server closes after this timeout expires, for each call.
         *
         * @param identityConnectionTimeout the connection timeout for Identity server calls, in seconds
         * @return the instance of the builder, for chaining calls
         */
        @NonNull
        public Builder identityConnectionTimeout(int identityConnectionTimeout) {
            this.identityConnectionTimeout = identityConnectionTimeout;
            return this;
        }

        @NonNull
        public Builder networkOptions(@Nullable NetworkOptions networkOptions) {
            this.networkOptions = networkOptions;
            return this;
        }

        @NonNull
        public Builder dataplan(@Nullable String dataplanId, @Nullable Integer dataplanVersion) {
            this.dataplanId = dataplanId;
            this.dataplanVersion = dataplanVersion;
            return this;
        }

        /**
         * Set the Operating System. Defaults to {@link MParticle.OperatingSystem#ANDROID}
         *
         * @param operatingSystem
         * @return
         */
        @NonNull
        public Builder operatingSystem(MParticle.OperatingSystem operatingSystem) {
            this.operatingSystem = operatingSystem;
            return this;
        }

        /**
         * Set the {@link com.mparticle.MParticleOptions.DataplanOptions}. This object is used to
         * load a dataplan for the purpose of blocking unplanned attributes and/or events from being forwarded to kit integrations.
         * When set, this will override any block settings that have been configured in the mParticle dashboard.
         *
         * @param dataplanOptions
         * @return
         */
        @NonNull
        public Builder dataplanOptions(DataplanOptions dataplanOptions) {
            this.dataplanOptions = dataplanOptions;
            return this;
        }

        @NonNull
        public Builder roktOptions(@NonNull RoktOptions roktOptions) {
            this.roktOptions = roktOptions;
            return this;
        }

        /**
         * Register a {@link com.mparticle.Configuration}n. Various implementations of Configuration can modify the behavior of
         * the SDK at runtime.
         *
         * @param configuration
         */
        public Builder configuration(Configuration configuration) {
            List<Configuration> configurationList = this.configurations.get(configuration.configures());
            if (configurationList == null) {
                configurationList = new ArrayList<Configuration>();
            }
            configurationList.add(configuration);
            this.configurations.put(configuration.configures(), configurationList);
            return this;
        }

        /**
         * Builds this Builder into an MParticleOptions object which can be used to start the SDK.
         *
         * @return MParticleOptions instance
         */
        @NonNull
        public MParticleOptions build() {
            String message;
            if (context == null) {
                throw new IllegalArgumentException("mParticle failed to start: context is required.");
            }
            isAppDebuggable = MPUtility.isAppDebuggable(context);
            boolean devMode = MParticle.Environment.Development.equals(environment) || isAppDebuggable;

            if (MPUtility.isEmpty(apiKey)) {
                message = "Configuration issue: No API key passed to start()!";
                if (devMode) {
                    throw new IllegalArgumentException(message);
                } else {
                    Logger.error(message);
                }
            }
            if (MPUtility.isEmpty(apiSecret)) {
                message = "Configuration issue: No API secret passed to start()!";
                if (devMode) {
                    throw new IllegalArgumentException(message);
                } else {
                    Logger.error(message);
                }
            }
            return new MParticleOptions(this);
        }

        MParticleOptions buildForInternalRestart() {
            // The host's own options are unknown here, so fail closed rather than read its preferences.
            collectCustomModulePreferences = false;
            internalRestart = true;
            return new MParticleOptions(this);
        }
    }

    boolean isInternalRestart() {
        return internalRestart;
    }

    boolean hasExplicitCredentials() {
        return !MPUtility.isEmpty(getApiKey()) && !MPUtility.isEmpty(getApiSecret());
    }

    boolean hasResolvedCredentials(@Nullable Context context) {
        String apiKey = getApiKey();
        String apiSecret = getApiSecret();
        if (apiKey != null || apiSecret != null) {
            return !MPUtility.isEmpty(apiKey) && !MPUtility.isEmpty(apiSecret);
        }
        Context target = context != null ? context : getContext();
        if (target == null) {
            return false;
        }
        Context appContext = target.getApplicationContext();
        if (appContext == null) {
            return false;
        }
        SharedPreferences prefs = appContext.getSharedPreferences(ConfigManager.PREFERENCES_FILE, Context.MODE_PRIVATE);
        if (prefs == null) {
            return false;
        }
        return !MPUtility.isEmpty(prefs.getString(Constants.PrefKeys.API_KEY, null))
                && !MPUtility.isEmpty(prefs.getString(Constants.PrefKeys.API_SECRET, null));
    }

    static class LocationTracking {
        boolean enabled = true;
        String provider;
        long minTime;
        long minDistance;

        protected LocationTracking(boolean enabled) {
            this.enabled = enabled;
        }

        protected LocationTracking(String provider, long minTime, long minDistance) {
            this.provider = provider;
            this.minTime = minTime;
            this.minDistance = minDistance;
        }
    }

    public static class DataplanOptions {
        private JSONObject dataplan;
        private boolean blockUserAttributes;
        private boolean blockUserIdentities;
        private boolean blockEventAttributes;
        private boolean blockEvents;

        private DataplanOptions(@NonNull Builder builder) {
            dataplan = builder.dataplanVersion;
            blockUserAttributes = builder.blockUserAttributes;
            blockUserIdentities = builder.blockUserIdentities;
            blockEventAttributes = builder.blockEventAttributes;
            blockEvents = builder.blockEvents;
        }

        /**
         * Query the dataplan version document
         *
         * @return the dataplan version as a JSONObject
         */
        @NonNull
        public JSONObject getDataplan() {
            return dataplan;
        }

        /**
         * Query whether unplanned user attributes should be blocked
         *
         * @return boolean where true indicates blocking should occur
         */
        public boolean isBlockUserAttributes() {
            return blockUserAttributes;
        }

        /**
         * Query whether unplanned user identities should be blocked
         *
         * @return boolean where true indicates blocking should occur
         */
        public boolean isBlockUserIdentities() {
            return blockUserIdentities;
        }

        /**
         * Query whether unplanned event attributes should be blocked
         *
         * @return boolean where true indicates blocking should occur
         */
        public boolean isBlockEventAttributes() {
            return blockEventAttributes;
        }

        /**
         * Query whether unplanned events should be blocked
         *
         * @return boolean where true indicates blocking should occur
         */
        public boolean isBlockEvents() {
            return blockEvents;
        }

        @Override
        public String toString() {
            String dataplanString = null;
            try {
                dataplanString = dataplan.toString(4);
            } catch (JSONException e) {
                dataplanString = "Unable to print Dataplan";
            }
            return "DataplanOptions {" +
                    "\n\tblockUserAttributes=" + blockUserAttributes +
                    ", \n\tblockUserIdentities=" + blockUserIdentities +
                    ", \n\tblockEventAttributes=" + blockEventAttributes +
                    ", \n\tblockEvents=" + blockEvents +
                    ",\n\tdataplan=" + dataplanString +
                    "\n}";
        }

        public static Builder builder() {
            return new Builder();
        }

        public static class Builder {
            private JSONObject dataplanVersion;
            private boolean blockUserAttributes;
            private boolean blockUserIdentities;
            private boolean blockEventAttributes;
            private boolean blockEvents;

            private Builder() {
            }

            /**
             * Sets/Gets the Data Plan Version to use when evaluating block and transformation settings
             *
             * @param dataplanVersion
             * @return the Builder instance
             */
            public Builder dataplanVersion(String dataplanVersion) {
                try {
                    this.dataplanVersion = new JSONObject(dataplanVersion);
                } catch (JSONException e) {
                    Logger.error("Unable to parse dataplan json. Dataplan will not be applied");
                }
                return this;
            }

            /**
             * Sets/Gets the Data Plan Version to use when evaluating block and transformation settings
             *
             * @param dataplanVersion
             * @return the Builder instance
             */
            public Builder dataplanVersion(JSONObject dataplanVersion) {
                this.dataplanVersion = dataplanVersion;
                return this;
            }

            /**
             * Sets/Gets the Data Plan Version to use when evaluating block and transformation settings
             *
             * @param dataplanVersion
             * @return the Builder instance
             */
            public Builder dataplanVersion(Map<String, Object> dataplanVersion) {
                try {
                    this.dataplanVersion = new JSONObject(dataplanVersion);
                } catch (Exception e) {
                    Logger.error("Unable to parse dataplan json. Dataplan will not be applied");
                }
                return this;
            }

            /**
             * This flag determines if unplanned user attributes should be blocked
             *
             * @param blockUserAttributes
             * @return the Builder instance
             */
            public Builder blockUserAttributes(boolean blockUserAttributes) {
                this.blockUserAttributes = blockUserAttributes;
                return this;
            }

            /**
             * This flag determines if unplanned user identities should be blocked
             *
             * @param blockUserIdentities
             * @return the Builder instance
             */
            public Builder blockUserIdentities(boolean blockUserIdentities) {
                this.blockUserIdentities = blockUserIdentities;
                return this;
            }

            /**
             * This flag determines if unplanned event attributes should be blocked
             *
             * @param blockEventAttributes
             * @return the Builder instance
             */
            public Builder blockEventAttributes(boolean blockEventAttributes) {
                this.blockEventAttributes = blockEventAttributes;
                return this;
            }

            /**
             * This flag determines if unplanned events should be blocked
             *
             * @param blockEvents
             * @return the Builder instance
             */
            public Builder blockEvents(boolean blockEvents) {
                this.blockEvents = blockEvents;
                return this;
            }

            /**
             * Transform the Builder instance into an immutable {@link DataplanOptions} instance.
             * This step will check that a valid dataplan verion has been set and will return null if
             * it has not
             *
             * @return the DataplanOptions instance, or null if a valid dataplan version was not present
             */
            @Nullable
            public DataplanOptions build() {
                if (MPUtility.isEmpty(dataplanVersion)) {
                    String message = "Configuration issue: dataplan is not required, but it may not be empty. Ignoring Dataplan";
                    if (MPUtility.isDevEnv()) {
                        throw new IllegalArgumentException(message);
                    } else {
                        Logger.error(message);
                    }
                    return null;
                }
                return new DataplanOptions(this);
            }
        }
    }

    /**
     * Custom handler to modify or block batch data before upload.
     * If set, this will be called when a new batch of data is created. By returning a different value, you can change the batch contents, or by returning 'null' you can block the batch from being uploaded.
     * Use with care. This feature was initially added to allow the value of existing fields to be modified. If you add new data in a format that the platform is not expecting, it may be dropped or not parsed correctly.
     * Note: Use of this handler will also cause the field 'mb' (modified batch) to appear in the batch so we can distinguish for troubleshooting purposes whether data was changed.
     * Also note: Unlike other callbacks, this block will be called on the SDK queue to prevent batches from being processed out of order. Please avoid excessively blocking in this handler as this will prevent the SDK from doing other tasks.
     */
    public interface BatchCreationListener {
        @Nullable
        JSONObject onBatchCreated(@NonNull JSONObject batch);
    }
}
