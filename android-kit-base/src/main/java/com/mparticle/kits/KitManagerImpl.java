package com.mparticle.kits;

import static kotlinx.coroutines.flow.FlowKt.flowOf;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.location.Location;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;

import androidx.annotation.MainThread;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RestrictTo;

import com.mparticle.AttributionError;
import com.mparticle.AttributionListener;
import com.mparticle.TypedUserAttributeListener;
import com.mparticle.AttributionResult;
import com.mparticle.BaseEvent;
import com.mparticle.Configuration;
import com.mparticle.MPEvent;
import com.mparticle.MParticle;
import com.mparticle.MParticleOptions;
import com.mparticle.WrapperSdkVersion;
import com.mparticle.commerce.CommerceEvent;
import com.mparticle.consent.ConsentState;
import com.mparticle.consent.GDPRConsent;
import com.mparticle.identity.IdentityApiRequest;
import com.mparticle.identity.IdentityStateListener;
import com.mparticle.identity.MParticleUser;
import com.mparticle.internal.CoreCallbacks;
import com.mparticle.internal.KitManager;
import com.mparticle.internal.KitsLoadedCallback;
import com.mparticle.internal.Logger;
import com.mparticle.internal.MPUtility;
import com.mparticle.internal.ReportingManager;
import com.mparticle.kits.KitIntegration.LogoutListener;
import com.mparticle.kits.mappings.CustomMapping;
import com.mparticle.rokt.RoktOptions;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.lang.ref.WeakReference;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

public class KitManagerImpl implements KitManager, AttributionListener, IdentityStateListener {

    private static HandlerThread kitHandlerThread;

    static {
        kitHandlerThread = new HandlerThread("mParticle_kit_thread");
        kitHandlerThread.start();
    }

    private final ReportingManager mReportingManager;
    protected final CoreCallbacks mCoreCallbacks;
    private Handler mKitHandler;
    KitIntegrationFactory mKitIntegrationFactory;
    private DataplanFilter mDataplanFilter = DataplanFilterImpl.EMPTY;
    private KitOptions mKitOptions;
    private RoktOptions mRoktOptions;
    private volatile List<KitConfiguration> kitConfigurations = new ArrayList<>();

    private static final String RESERVED_KEY_LTV = "$Amount";
    private static final String METHOD_NAME = "$MethodName";
    private static final String LOG_LTV = "LogLTVIncrease";
    private static final String REMOVED_CONSENT_PREFS_NAME = "mp_kit_removed_consent_purposes";
    private static final String REMOVED_CONSENT_KEY_PREFIX = "mpid::";
    private static final String REMOVED_DEVICE_CONSENT_KEY = "device";
    private static final ThreadLocal<Long> sDispatchingMpid = new ThreadLocal<>();
    private static final ThreadLocal<Boolean> sDispatchingDeviceConsent = new ThreadLocal<>();
    private static final Object sRemovedConsentLock = new Object();
    private static final ConcurrentHashMap<Long, Set<String>> sRemovedConsentPurposesByMpid = new ConcurrentHashMap<>();
    private static final Set<String> sRemovedDeviceConsentPurposes = new HashSet<>();

    @Nullable
    static Long getDispatchingMpid() {
        return sDispatchingMpid.get();
    }

    static boolean isDispatchingDeviceConsent() {
        return Boolean.TRUE.equals(sDispatchingDeviceConsent.get());
    }

    @Nullable
    private static SharedPreferences getRemovedConsentPreferences(@Nullable Context context) {
        if (context == null) {
            return null;
        }
        return context.getSharedPreferences(REMOVED_CONSENT_PREFS_NAME, Context.MODE_PRIVATE);
    }

    @NonNull
    private static Set<String> loadRemovedConsentPurposesLocked(@Nullable Context context, long mpid) {
        Set<String> merged = new HashSet<>();
        Set<String> inMemory = sRemovedConsentPurposesByMpid.get(mpid);
        if (inMemory != null) {
            merged.addAll(inMemory);
        }
        SharedPreferences prefs = getRemovedConsentPreferences(context);
        if (prefs != null) {
            String raw = prefs.getString(REMOVED_CONSENT_KEY_PREFIX + mpid, null);
            if (raw != null && !raw.isEmpty()) {
                try {
                    JSONArray array = new JSONArray(raw);
                    for (int i = 0; i < array.length(); i++) {
                        String purpose = array.optString(i, null);
                        if (purpose != null && !purpose.isEmpty()) {
                            merged.add(purpose.toLowerCase(Locale.US));
                        }
                    }
                } catch (JSONException ignored) {
                    // Ignore malformed stored entries.
                }
            }
        }
        return merged;
    }

    private static void saveRemovedConsentPurposesLocked(@Nullable Context context, long mpid, @NonNull Set<String> purposes) {
        SharedPreferences prefs = getRemovedConsentPreferences(context);
        String key = REMOVED_CONSENT_KEY_PREFIX + mpid;
        if (purposes.isEmpty()) {
            sRemovedConsentPurposesByMpid.remove(mpid);
            if (prefs != null) {
                SharedPreferences.Editor editor = prefs.edit();
                if (editor != null) {
                    editor.remove(key).apply();
                }
            }
            return;
        }
        sRemovedConsentPurposesByMpid.put(mpid, new HashSet<>(purposes));
        if (prefs != null) {
            SharedPreferences.Editor editor = prefs.edit();
            if (editor != null) {
                editor.putString(key, new JSONArray(purposes).toString()).apply();
            }
        }
    }

    private static void updatePendingRemovedConsentPurposes(
            @Nullable Context context,
            long mpid,
            @Nullable ConsentState oldState,
            @Nullable ConsentState newState
    ) {
        Set<String> newPurposes = new HashSet<>();
        if (newState != null) {
            Map<String, GDPRConsent> newGdpr = newState.getGDPRConsentState();
            if (newGdpr != null) {
                for (String key : newGdpr.keySet()) {
                    if (key != null) {
                        newPurposes.add(key.toLowerCase(Locale.US));
                    }
                }
            }
        }
        Set<String> removedPurposes = new HashSet<>();
        if (oldState != null) {
            Map<String, GDPRConsent> oldGdpr = oldState.getGDPRConsentState();
            if (oldGdpr != null) {
                for (String key : oldGdpr.keySet()) {
                    if (key != null) {
                        String normalized = key.toLowerCase(Locale.US);
                        if (!newPurposes.contains(normalized)) {
                            removedPurposes.add(normalized);
                        }
                    }
                }
            }
        }
        synchronized (sRemovedConsentLock) {
            Set<String> merged = loadRemovedConsentPurposesLocked(context, mpid);
            boolean changed = merged.removeAll(newPurposes);
            if (merged.addAll(removedPurposes)) {
                changed = true;
            }
            if (changed || !merged.isEmpty()) {
                saveRemovedConsentPurposesLocked(context, mpid, merged);
            }
        }
    }

    @NonNull
    static Set<String> getPendingRemovedConsentPurposes(@Nullable Context context, long mpid) {
        synchronized (sRemovedConsentLock) {
            Set<String> merged = loadRemovedConsentPurposesLocked(context, mpid);
            return Collections.unmodifiableSet(merged);
        }
    }

    static void clearPendingRemovedConsentPurposes(
            @Nullable Context context,
            long mpid,
            @Nullable Collection<String> purposes
    ) {
        if (purposes == null || purposes.isEmpty()) {
            return;
        }
        synchronized (sRemovedConsentLock) {
            Set<String> merged = loadRemovedConsentPurposesLocked(context, mpid);
            boolean changed = false;
            for (String purpose : purposes) {
                if (purpose != null && merged.remove(purpose.toLowerCase(Locale.US))) {
                    changed = true;
                }
            }
            if (changed) {
                saveRemovedConsentPurposesLocked(context, mpid, merged);
            }
        }
    }

    @NonNull
    private static Set<String> loadRemovedDeviceConsentPurposesLocked(@Nullable Context context) {
        Set<String> merged = new HashSet<>(sRemovedDeviceConsentPurposes);
        SharedPreferences prefs = getRemovedConsentPreferences(context);
        if (prefs != null) {
            String raw = prefs.getString(REMOVED_DEVICE_CONSENT_KEY, null);
            if (raw != null && !raw.isEmpty()) {
                try {
                    JSONArray array = new JSONArray(raw);
                    for (int i = 0; i < array.length(); i++) {
                        String purpose = array.optString(i, null);
                        if (purpose != null && !purpose.isEmpty()) {
                            merged.add(purpose.toLowerCase(Locale.US));
                        }
                    }
                } catch (JSONException ignored) {
                    // Ignore malformed stored entries.
                }
            }
        }
        return merged;
    }

    private static void saveRemovedDeviceConsentPurposesLocked(@Nullable Context context, @NonNull Set<String> purposes) {
        SharedPreferences prefs = getRemovedConsentPreferences(context);
        sRemovedDeviceConsentPurposes.clear();
        if (purposes.isEmpty()) {
            if (prefs != null) {
                SharedPreferences.Editor editor = prefs.edit();
                if (editor != null) {
                    editor.remove(REMOVED_DEVICE_CONSENT_KEY).apply();
                }
            }
            return;
        }
        sRemovedDeviceConsentPurposes.addAll(purposes);
        if (prefs != null) {
            SharedPreferences.Editor editor = prefs.edit();
            if (editor != null) {
                editor.putString(REMOVED_DEVICE_CONSENT_KEY, new JSONArray(purposes).toString()).apply();
            }
        }
    }

    private static void updatePendingRemovedDeviceConsentPurposes(
            @Nullable Context context,
            @Nullable ConsentState oldState,
            @Nullable ConsentState newState
    ) {
        Set<String> newPurposes = new HashSet<>();
        if (newState != null) {
            Map<String, GDPRConsent> newGdpr = newState.getGDPRConsentState();
            if (newGdpr != null) {
                for (String key : newGdpr.keySet()) {
                    if (key != null) {
                        newPurposes.add(key.toLowerCase(Locale.US));
                    }
                }
            }
        }
        Set<String> removedPurposes = new HashSet<>();
        if (oldState != null) {
            Map<String, GDPRConsent> oldGdpr = oldState.getGDPRConsentState();
            if (oldGdpr != null) {
                for (String key : oldGdpr.keySet()) {
                    if (key != null) {
                        String normalized = key.toLowerCase(Locale.US);
                        if (!newPurposes.contains(normalized)) {
                            removedPurposes.add(normalized);
                        }
                    }
                }
            }
        }
        synchronized (sRemovedConsentLock) {
            Set<String> merged = loadRemovedDeviceConsentPurposesLocked(context);
            boolean changed = merged.removeAll(newPurposes);
            if (merged.addAll(removedPurposes)) {
                changed = true;
            }
            if (changed || !merged.isEmpty()) {
                saveRemovedDeviceConsentPurposesLocked(context, merged);
            }
        }
    }

    @NonNull
    static Set<String> getPendingRemovedDeviceConsentPurposes(@Nullable Context context) {
        synchronized (sRemovedConsentLock) {
            Set<String> merged = loadRemovedDeviceConsentPurposesLocked(context);
            return Collections.unmodifiableSet(merged);
        }
    }

    static void clearPendingRemovedDeviceConsentPurposes(
            @Nullable Context context,
            @Nullable Collection<String> purposes
    ) {
        if (purposes == null || purposes.isEmpty()) {
            return;
        }
        synchronized (sRemovedConsentLock) {
            Set<String> merged = loadRemovedDeviceConsentPurposesLocked(context);
            boolean changed = false;
            for (String purpose : purposes) {
                if (purpose != null && merged.remove(purpose.toLowerCase(Locale.US))) {
                    changed = true;
                }
            }
            if (changed) {
                saveRemovedDeviceConsentPurposesLocked(context, merged);
            }
        }
    }

    private static void clearRestoredPendingRemovedDeviceConsentPurposes(
            @Nullable Context context,
            @Nullable ConsentState newState
    ) {
        if (newState == null) {
            return;
        }
        Map<String, GDPRConsent> newGdpr = newState.getGDPRConsentState();
        if (newGdpr == null || newGdpr.isEmpty()) {
            return;
        }
        clearPendingRemovedDeviceConsentPurposes(context, newGdpr.keySet());
    }

    private boolean isCurrentUserMpid(long mpid) {
        MParticle instance = MParticle.getInstance();
        if (instance == null || instance.Identity() == null) {
            return true;
        }
        MParticleUser currentUser = instance.Identity().getCurrentUser();
        return currentUser == null || currentUser.getId() == mpid;
    }

    private boolean isDeviceBasedConsentEnabled() {
        MParticle instance = MParticle.getInstance();
        return instance != null && Boolean.TRUE.equals(instance.isDeviceBasedConsentEnabled());
    }

    private boolean hasDeviceConsentOverride() {
        MParticle instance = MParticle.getInstance();
        return instance != null
                && instance.Internal() != null
                && instance.Internal().getConfigManager() != null
                && instance.Internal().getConfigManager().hasDeviceConsentOverride();
    }

    private Map<Integer, AttributionResult> mAttributionResultsMap = new TreeMap<>();
    private ArrayList<KitsLoadedListener> kitsLoadedListeners = new ArrayList<>();


    ConcurrentHashMap<Integer, KitIntegration> providers = new ConcurrentHashMap<Integer, KitIntegration>();

    List<KitIntegration> activeKits() {
        List<KitIntegration> activeKits = new ArrayList<>();
        for (KitIntegration kit : providers.values()) {
            if (!kit.isDisabled()) {
                activeKits.add(kit);
            }
        }
        return activeKits;
    }

    private List<KitIntegration.UserAttributeListener> userAttributeListeners() {
        List<KitIntegration.UserAttributeListener> listeners = new ArrayList<>();
        for (KitIntegration kit : activeKits()) {
            if (kit instanceof KitIntegration.UserAttributeListener listener) {
                listeners.add(listener);
            }
        }
        return listeners;
    }

    private final Context mContext;

    public KitManagerImpl(Context context, ReportingManager reportingManager, CoreCallbacks coreCallbacks, MParticleOptions options) {
        mContext = context;
        mReportingManager = reportingManager;
        mCoreCallbacks = coreCallbacks;
        mKitIntegrationFactory = new KitIntegrationFactory(options);
        if (options != null) {
            mRoktOptions = options.getRoktOptions();
        }
        MParticle instance = MParticle.getInstance();
        if (instance != null) {
            instance.Identity().addIdentityStateListener(this);
        }
        if (options != null) {
            for (Configuration configuration : options.getConfigurationsForTarget(this.getClass())) {
                configuration.apply(this);
            }
        }
        initializeKitIntegrationFactory();
    }

    public void setKitOptions(KitOptions kitOptions) {
        mKitOptions = kitOptions;
    }

    /**
     * Need this method so that we can override it during unit tests.
     */
    protected KitConfiguration createKitConfiguration(JSONObject configuration) throws JSONException {
        return KitConfiguration.createKitConfiguration(configuration);
    }

    public void setKitFactory(KitIntegrationFactory kitIntegrationFactory) {
        mKitIntegrationFactory = kitIntegrationFactory;
    }

    private ReportingManager getReportingManager() {
        return mReportingManager;
    }

    public boolean isBackgrounded() {
        return mCoreCallbacks.isBackgrounded();
    }

    public int getUserBucket() {
        return mCoreCallbacks.getUserBucket();
    }

    @Override
    public boolean isEnabled() {
        return mCoreCallbacks.isEnabled();
    }

    public boolean isOptedOut() {
        return !mCoreCallbacks.isEnabled();
    }

    public Uri getLaunchUri() {
        return mCoreCallbacks.getLaunchUri();
    }

    public String getLaunchAction() {
        return mCoreCallbacks.getLaunchAction();
    }

    void setIntegrationAttributes(KitIntegration kitIntegration, Map<String, String> integrationAttributes) {
        mCoreCallbacks.setIntegrationAttributes(kitIntegration.getConfiguration().getKitId(), integrationAttributes);
    }

    Map<String, String> getIntegrationAttributes(KitIntegration kitIntegration) {
        return mCoreCallbacks.getIntegrationAttributes(kitIntegration.getConfiguration().getKitId());
    }

    void clearIntegrationAttributes(KitIntegration kitIntegration) {
        setIntegrationAttributes(kitIntegration, null);
    }

    @Override
    public KitsLoadedCallback updateKits(final JSONArray kitConfigs) {
        KitsLoadedCallback callback = new KitsLoadedCallback();
        runOnKitThread(() -> {
                    kitConfigurations = parseKitConfigurations(kitConfigs);
                    runOnMainThread(() -> {
                        updateDataplan(mCoreCallbacks.getDataplanOptions());
                        configureKits(kitConfigurations);
                        callback.setKitsLoaded();
                    });
                }
        );
        return callback;
    }

    @MainThread
    public void reloadKits() {
        configureKits(kitConfigurations);
    }

    @Override
    public void updateDataplan(@Nullable MParticleOptions.DataplanOptions dataplanOptions) {
        if (dataplanOptions != null) {
            try {
                Logger.info("Updating Data Plan");
                Logger.debug(dataplanOptions.toString());
                mDataplanFilter = new DataplanFilterImpl(dataplanOptions);
            } catch (Exception ex) {
                Logger.warning(ex, "Failed to parse DataplanOptions, Dataplan filtering for Kits will not be applied");
                mDataplanFilter = DataplanFilterImpl.EMPTY;
            }
        } else {
            mDataplanFilter = DataplanFilterImpl.EMPTY;
            Logger.info("Clearing Data Plan");
        }
    }

    @Override
    @NonNull
    public RoktOptions getRoktOptions() {
        return mRoktOptions != null ? mRoktOptions : new RoktOptions();
    }

    /**
     * Update the current list of active kits based on server (or cached) configuration.
     * <p>
     * Note: This method is meant to always be run on the main thread.
     */
    protected synchronized void configureKits(@NonNull List<KitConfiguration> kitConfigurations) {
        if (kitConfigurations == null) {
            kitConfigurations = new ArrayList<>();
        }
        MParticle instance = MParticle.getInstance();
        if (instance == null) {
            //if MParticle has been dereferenced, abandon ship. This will run again when it is restarted
            return;
        }
        MParticleUser user = instance.Identity().getCurrentUser();
        HashSet<Integer> activeIds = new HashSet<Integer>();
        HashMap<Integer, KitIntegration> previousKits = new HashMap<>(providers);

        if (kitConfigurations != null) {
            for (KitConfiguration configuration : kitConfigurations) {
                try {
                    int currentModuleID = configuration.getKitId();
                    if (configuration.shouldExcludeUser(user)) {
                        mCoreCallbacks.getKitListener().kitExcluded(currentModuleID, "User was required to be known, but was not.");
                        continue;
                    }
                    if (!mKitIntegrationFactory.isSupported(configuration.getKitId())) {
                        continue;
                    }
                    KitIntegration activeKit = providers.get(currentModuleID);
                    if (activeKit == null) {
                        boolean activeKitInstanceCreated = false;
                        try {
                            if (getSupportedKits().contains(configuration.getKitId())) {
                                activeKit = mKitIntegrationFactory.createInstance(KitManagerImpl.this, configuration);
                                activeKitInstanceCreated = activeKit != null;
                            }
                        } catch (Exception npe) {
                        }
                        if (!activeKitInstanceCreated && configuration.getKitId() >= MPSideloadedKit.MIN_SIDELOADED_KIT) {
                            Logger.verbose("De-initializing sideloaded kit with id: " + configuration.getKitId());
                            continue;
                        }
                        if (!activeKitInstanceCreated || activeKit.isDisabled() || !configuration.shouldIncludeFromConsentRules(user)) {
                            continue;
                        }
                        activeIds.add(currentModuleID);
                        initializeKit(activeKit);
                        providers.put(currentModuleID, activeKit);
                        mCoreCallbacks.getKitListener().kitStarted(currentModuleID);
                    } else {
                        activeKit.setConfiguration(configuration);
                        if (activeKit.isDisabled() ||
                                !configuration.shouldIncludeFromConsentRules(user)) {
                            continue;
                        }
                        activeIds.add(currentModuleID);
                        activeKit.onSettingsUpdated(configuration.getSettings());
                    }
                } catch (Exception e) {
                    mCoreCallbacks.getKitListener().kitExcluded(configuration.getKitId(), "exception while starting. Exception: " + e.getMessage());
                    Logger.error("Exception while starting kit " + configuration.getKitId() + ": " + e.getMessage());
                }
            }
        }

        Iterator<Integer> ids = providers.keySet().iterator();
        while (ids.hasNext()) {
            Integer id = ids.next();
            if (!activeIds.contains(id)) {
                KitIntegration integration = providers.get(id);
                if (integration != null) {
                    Logger.debug("De-initializing kit: " + integration.getName());
                    clearIntegrationAttributes(integration);
                    integration.onKitDestroy();
                    integration.onKitCleanup();
                }
                ids.remove();
                Intent intent = new Intent(MParticle.ServiceProviders.BROADCAST_DISABLED + id);
                intent.setPackage(getContext().getPackageName());
                getContext().sendBroadcast(intent);
            }
        }
        onKitsLoaded(new HashMap<>(providers), previousKits, new ArrayList<>(kitConfigurations));
    }

    private void initializeKit(KitIntegration activeKit) {
        Logger.debug("Initializing kit: " + activeKit.getName());
        activeKit.onKitCreate(activeKit.getConfiguration().getSettings(), getContext());
        if (activeKit instanceof KitIntegration.ActivityListener) {
            WeakReference<Activity> activityWeakReference = getCurrentActivity();
            if (activityWeakReference != null) {
                Activity activity = activityWeakReference.get();
                if (activity != null) {
                    KitIntegration.ActivityListener listener = (KitIntegration.ActivityListener) activeKit;
                    getReportingManager().logAll(
                            listener.onActivityCreated(activity, null)
                    );
                    getReportingManager().logAll(
                            listener.onActivityStarted(activity)
                    );
                    getReportingManager().logAll(
                            listener.onActivityResumed(activity)
                    );
                }
            }
        }

        if (activeKit instanceof KitIntegration.ModifyIdentityListener) {
            syncUserIdentities((KitIntegration.ModifyIdentityListener) activeKit, activeKit.getConfiguration());
        }

        MParticle instance = MParticle.getInstance();
        if (instance != null) {
            Intent mockInstallReferrer = getMockInstallReferrerIntent(instance.getInstallReferrer());
            if (mockInstallReferrer != null) {
                activeKit.setInstallReferrer(mockInstallReferrer);
            }
        }

        if (activeKit instanceof KitIntegration.PushListener) {
            String senderId = mCoreCallbacks.getPushSenderId();
            String instanceId = mCoreCallbacks.getPushInstanceId();
            if (!MPUtility.isEmpty(instanceId)) {
                if (((KitIntegration.PushListener) activeKit).onPushRegistration(instanceId, senderId)) {
                    ReportingMessage message = ReportingMessage.fromPushRegistrationMessage(activeKit);
                    getReportingManager().log(message);
                }
            }
        }

        Intent intent = new Intent(MParticle.ServiceProviders.BROADCAST_ACTIVE + activeKit.getConfiguration().getKitId());
        intent.setPackage(getContext().getPackageName());
        getContext().sendBroadcast(intent);
    }

    @NonNull
    @Override
    public Map<Integer, KitStatus> getKitStatus() {
        Map<Integer, KitStatus> kitStatusMap = new HashMap<>();
        for (Integer kitId : mKitIntegrationFactory.getSupportedKits()) {
            kitStatusMap.put(kitId, KitStatus.NOT_CONFIGURED);
        }
        for (KitConfiguration kitConfiguration : kitConfigurations) {
            kitStatusMap.put(kitConfiguration.getKitId(), KitStatus.STOPPED);
        }
        for (Map.Entry<Integer, KitIntegration> activeKit : providers.entrySet()) {
            if (!activeKit.getValue().isDisabled()) {
                kitStatusMap.put(activeKit.getKey(), KitStatus.ACTIVE);
            }
        }
        return kitStatusMap;
    }

    @Override
    public boolean isKitActive(int serviceProviderId) {
        KitIntegration provider = providers.get(serviceProviderId);
        return provider != null && !provider.isDisabled();
    }

    @Override
    public Object getKitInstance(int kitId) {
        KitIntegration kit = providers.get(kitId);
        return kit == null ? null : kit.getInstance();
    }

    //================================================================================
    // General KitIntegration forwarding
    //================================================================================

    @Override
    public void setLocation(Location location) {
        for (KitIntegration provider : activeKits()) {
            try {
                provider.setLocation(location);
                mCoreCallbacks.getKitListener().onKitApiCalled(provider.getConfiguration().getKitId(), true, location);
            } catch (Exception e) {
                Logger.warning("Failed to call setLocation for kit: " + provider.getName() + ": " + e.getMessage());
            }
        }
    }

    @Override
    public void logNetworkPerformance(String url, long startTime, String method, long length, long bytesSent, long bytesReceived, String requestString, int responseCode) {
        for (KitIntegration provider : activeKits()) {
            try {
                List<ReportingMessage> report = provider.logNetworkPerformance(url, startTime, method, length, bytesSent, bytesReceived, requestString, responseCode);
                getReportingManager().logAll(report);
                mCoreCallbacks.getKitListener().onKitApiCalled(provider.getConfiguration().getKitId(), !MPUtility.isEmpty(report), url, startTime, method, length, bytesSent, bytesReceived, requestString, responseCode);
            } catch (Exception e) {
                Logger.warning("Failed to call logNetworkPerformance for kit: " + provider.getName() + ": " + e.getMessage());
            }
        }
    }

    @Override
    public Uri getSurveyUrl(int serviceId, Map<String, String> userAttributes, Map<String, List<String>> userAttributeLists) {
        userAttributes = mDataplanFilter.transformUserAttributes(userAttributes);
        userAttributeLists = mDataplanFilter.transformUserAttributes(userAttributeLists);
        KitIntegration provider = providers.get(serviceId);
        if (provider != null) {
            return provider.getSurveyUrl((Map<String, String>) provider.getConfiguration().filterAttributes(provider.getConfiguration().getUserAttributeFilters(), userAttributes),
                    (Map<String, List<String>>) provider.getConfiguration().filterAttributes(provider.getConfiguration().getUserAttributeFilters(), userAttributeLists));
        } else {
            return null;
        }
    }

    @Override
    public void setOptOut(boolean optOutStatus) {
        for (KitIntegration provider : providers.values()) {
            try {
                if (!provider.isDisabled(true)) {
                    List<ReportingMessage> messages = provider.setOptOut(optOutStatus);
                    getReportingManager().logAll(messages);
                    mCoreCallbacks.getKitListener().onKitApiCalled(provider.getConfiguration().getKitId(), !MPUtility.isEmpty(messages), optOutStatus);
                }
            } catch (Exception e) {
                Logger.warning("Failed to call setOptOut for kit: " + provider.getName() + ": " + e.getMessage());
            }
        }
        reloadKits();
    }

    @Override
    public Set<Integer> getSupportedKits() {
        return mKitIntegrationFactory.getSupportedKits();
    }

    @Override
    public void logEvent(BaseEvent event) {
        if (mDataplanFilter != null) {
            event = mDataplanFilter.transformEventForEvent(event);
            if (event == null) {
                return;
            }
        }
        for (KitIntegration provider : providers.values()) {
            try {
                List<ReportingMessage> messages = provider.logBaseEvent(event);
                mCoreCallbacks.getKitListener().onKitApiCalled(provider.getConfiguration().getKitId(), !MPUtility.isEmpty(messages), event);
                mReportingManager.logAll(messages);
            } catch (Exception e) {
                Logger.warning("Failed to call logMPEvent for kit: " + provider.getName() + ": " + e.getMessage());
                mCoreCallbacks.getKitListener().onKitApiCalled(provider.getConfiguration().getKitId(), false, event, e);
            }
        }
        if (event instanceof MPEvent) {
            logMPEvent((MPEvent) event);
        } else if (event instanceof CommerceEvent) {
            logCommerceEvent((CommerceEvent) event);
        }
    }

    //================================================================================
    // KitIntegration.CommerceListener forwarding
    //================================================================================

    protected void logCommerceEvent(CommerceEvent event) {
        for (KitIntegration provider : activeKits()) {
            try {
                CommerceEvent filteredEvent = provider.getConfiguration().filterCommerceEvent(event);
                if (filteredEvent != null) {
                    if (provider instanceof KitIntegration.CommerceListener) {
                        List<CustomMapping.ProjectionResult> projectedEvents = CustomMapping.projectEvents(
                                filteredEvent,
                                provider.getConfiguration().getCustomMappingList(),
                                provider.getConfiguration().getDefaultCommerceCustomMapping()
                        );
                        if (projectedEvents != null && projectedEvents.size() > 0) {
                            ReportingMessage masterMessage = ReportingMessage.fromEvent(provider, filteredEvent);
                            boolean forwarded = false;
                            for (int i = 0; i < projectedEvents.size(); i++) {
                                CustomMapping.ProjectionResult result = projectedEvents.get(i);
                                List<ReportingMessage> report = null;
                                String messageType = null;
                                if (result.getMPEvent() != null) {
                                    MPEvent projectedEvent = projectedEvents.get(i).getMPEvent();
                                    report = ((KitIntegration.EventListener) provider).logEvent(projectedEvent);
                                    mCoreCallbacks.getKitListener().onKitApiCalled("logMPEvent()", provider.getConfiguration().getKitId(), !MPUtility.isEmpty(report), projectedEvent);
                                    messageType = ReportingMessage.MessageType.EVENT;
                                } else {
                                    CommerceEvent projectedEvent = projectedEvents.get(i).getCommerceEvent();
                                    report = ((KitIntegration.CommerceListener) provider).logEvent(projectedEvent);
                                    mCoreCallbacks.getKitListener().onKitApiCalled("logMPEvent()", provider.getConfiguration().getKitId(), !MPUtility.isEmpty(report), projectedEvent);
                                    messageType = ReportingMessage.MessageType.COMMERCE_EVENT;
                                }
                                if (report != null && report.size() > 0) {
                                    forwarded = true;
                                    for (ReportingMessage message : report) {
                                        masterMessage.addProjectionReport(
                                                new ReportingMessage.ProjectionReport(projectedEvents.get(i).getProjectionId(),
                                                        messageType,
                                                        message.getEventName(),
                                                        message.getEventTypeString())
                                        );
                                    }
                                }
                            }
                            if (forwarded) {
                                getReportingManager().log(
                                        masterMessage
                                );
                            }
                        } else {
                            List<ReportingMessage> reporting = ((KitIntegration.CommerceListener) provider).logEvent(filteredEvent);
                            mCoreCallbacks.getKitListener().onKitApiCalled("logMPEvent()", provider.getConfiguration().getKitId(), !MPUtility.isEmpty(reporting), filteredEvent);
                            if (reporting != null && reporting.size() > 0) {
                                getReportingManager().log(
                                        ReportingMessage.fromEvent(provider, filteredEvent)
                                );
                            }
                        }
                    } else if (provider instanceof KitIntegration.EventListener) {
                        List<MPEvent> events = CommerceEventUtils.expand(filteredEvent);
                        boolean forwarded = false;
                        if (events != null) {
                            for (MPEvent expandedEvent : events) {
                                List<ReportingMessage> reporting = ((KitIntegration.EventListener) provider).logEvent(expandedEvent);
                                mCoreCallbacks.getKitListener().onKitApiCalled("logMPEvent()", provider.getConfiguration().getKitId(), !MPUtility.isEmpty(reporting), expandedEvent);
                                forwarded = forwarded || (reporting != null && reporting.size() > 0);
                            }
                        }
                        if (forwarded) {
                            getReportingManager().log(
                                    ReportingMessage.fromEvent(provider, filteredEvent)
                            );
                        }
                    }
                }
            } catch (Exception e) {
                Logger.warning("Failed to call logCommerceEvent for kit: " + provider.getName() + ": " + e.getMessage());
            }
        }
    }

    //================================================================================
    // KitIntegration.PushListener forwarding
    //================================================================================

    @Override
    public boolean onMessageReceived(Context context, Intent intent) {
        for (KitIntegration provider : activeKits()) {
            if (provider instanceof KitIntegration.PushListener) {
                try {
                    boolean willHandlePush = ((KitIntegration.PushListener) provider).willHandlePushMessage(intent);
                    mCoreCallbacks.getKitListener().onKitApiCalled("willHandlePushMessage()", provider.getConfiguration().getKitId(), willHandlePush, intent);
                    if (willHandlePush) {
                        ((KitIntegration.PushListener) provider).onPushMessageReceived(context, intent);
                        mCoreCallbacks.getKitListener().onKitApiCalled("onPushMessageReceived()", provider.getConfiguration().getKitId(), null, context, intent);
                        ReportingMessage message = ReportingMessage.fromPushMessage(provider, intent);
                        getReportingManager().log(message);
                        return true;
                    }
                } catch (Exception e) {
                    Logger.warning("Failed to call onPushMessageReceived for kit: " + provider.getName() + ": " + e.getMessage());
                }
            }
        }
        return false;
    }

    @Override
    public boolean onPushRegistration(String token, String senderId) {
        for (KitIntegration provider : activeKits()) {
            if (provider instanceof KitIntegration.PushListener) {
                try {
                    boolean onPushRegistration = ((KitIntegration.PushListener) provider).onPushRegistration(token, senderId);
                    mCoreCallbacks.getKitListener().onKitApiCalled(provider.getConfiguration().getKitId(), onPushRegistration, token, senderId);
                    if (onPushRegistration) {
                        ReportingMessage message = ReportingMessage.fromPushRegistrationMessage(provider);
                        getReportingManager().log(message);
                    }
                    return true;
                } catch (Exception e) {
                    Logger.warning("Failed to call onPushRegistration for kit: " + provider.getName() + ": " + e.getMessage());
                }
            }
        }
        return false;
    }

    //================================================================================
    // UserAttributeListener user-attribute forwarding
    //================================================================================
    public void onUserAttributesReceived(Map<String, String> userAttributes, Map<String, List<String>> userAttributeLists, Long mpid) {
        if (mpid != null && !isCurrentUserMpid(mpid)) {
            return;
        }
        userAttributes = mDataplanFilter.transformUserAttributes(userAttributes);
        userAttributeLists = mDataplanFilter.transformUserAttributes(userAttributeLists);
        Long previousMpid = sDispatchingMpid.get();
        sDispatchingMpid.set(mpid);
        try {
            for (KitIntegration.UserAttributeListener listener : userAttributeListeners()) {
                try {
                    Map<String, String> filteredAttributeSingles = (Map<String, String>) KitConfiguration.filterAttributes(listener.getConfiguration().getUserAttributeFilters(),
                        userAttributes);
                    Map<String, List<String>> filteredAttributeLists = (Map<String, List<String>>) KitConfiguration.filterAttributes(listener.getConfiguration().getUserAttributeFilters(),
                        userAttributeLists);
                    boolean supportsAttributeLists = listener.supportsAttributeLists();
                    if (supportsAttributeLists) {
                        listener.onSetAllUserAttributes(filteredAttributeSingles, filteredAttributeLists);
                    } else {
                        Map<String, String> singlesCopy = new HashMap<>(filteredAttributeSingles);
                        for (Map.Entry<String, List<String>> entry : filteredAttributeLists.entrySet()) {
                            singlesCopy.put(entry.getKey(), KitUtils.join(entry.getValue()));
                        }
                        listener.onSetAllUserAttributes(singlesCopy, new HashMap<String, List<String>>());
                    }
                } catch (Exception e) {
                    Logger.warning("Failed to call setUserAttributes for kit: " + listener.getName() + ": " + e.getMessage());
                }
            }
        } finally {
            if (previousMpid == null) {
                sDispatchingMpid.remove();
            } else {
                sDispatchingMpid.set(previousMpid);
            }
        }
    }

    private void syncUserIdentities(KitIntegration.ModifyIdentityListener listener, KitConfiguration configuration) {
        MParticle instance = MParticle.getInstance();
        if (instance == null) {
            return;
        }

        MParticleUser user = instance.Identity().getCurrentUser();
        if (user == null) {
            return;
        }

        Map<MParticle.IdentityType, String> identities = user.getUserIdentities();

        for (Map.Entry<MParticle.IdentityType, String> entry : identities.entrySet()) {
            if (mDataplanFilter.isUserIdentityBlocked(entry.getKey())) {
                continue;
            }
            if (configuration.shouldSetIdentity(entry.getKey())) {
                listener.setUserIdentity(entry.getKey(), entry.getValue());
            }
        }
    }

    @Override
    public void setUserAttribute(String attributeKey, String attributeValue, long mpid) {
        if (mDataplanFilter.isUserAttributeBlocked(attributeKey)) {
            return;
        }
        for (KitIntegration.UserAttributeListener listener : userAttributeListeners()) {
            try {
                if (KitConfiguration.shouldForwardAttribute(listener.getConfiguration().getUserAttributeFilters(),
                    attributeKey)) {
                    listener.onSetUserAttribute(attributeKey, attributeValue);
                }
            } catch (Exception e) {
                Logger.warning("Failed to call setUserAttributes/onSetUserAttribute for kit: " + listener.getName() + ": " + e.getMessage());
            }
        }
    }

    @Override
    public void setUserAttributeList(String attributeKey, List<String> valuesList, long mpid) {
        if (mDataplanFilter.isUserAttributeBlocked(attributeKey)) {
            return;
        }
        for (KitIntegration.UserAttributeListener listener : userAttributeListeners()) {
            try {
                if (KitConfiguration.shouldForwardAttribute(listener.getConfiguration().getUserAttributeFilters(), attributeKey)) {
                    boolean supportsAttributeLists = listener.supportsAttributeLists();
                    if (supportsAttributeLists) {
                        listener.onSetUserAttributeList(attributeKey, valuesList);
                    } else {
                        listener.onSetUserAttribute(attributeKey, KitUtils.join(valuesList));
                    }
                }
            } catch (Exception e) {
                Logger.warning("Failed to call setUserAttributes/onSetUserAttribute for kit: " + listener.getName() + ": " + e.getMessage());
            }
        }
    }

    @Override
    public void removeUserAttribute(String key, long mpid) {
        if (mDataplanFilter.isUserAttributeBlocked(key)) {
            return;
        }
        for (KitIntegration.UserAttributeListener listener : userAttributeListeners()) {
            try {
                if (KitConfiguration.shouldForwardAttribute(listener.getConfiguration().getUserAttributeFilters(), key)) {
                    listener.onRemoveUserAttribute(key);
                }
            } catch (Exception e) {
                Logger.warning("Failed to call removeUserAttribute/onRemoveUserAttribute for kit: " + listener.getName() + ": " + e.getMessage());
            }
        }
    }

    @Override
    public void incrementUserAttribute(String key, Number incrementedBy, String newValue, long mpid) {
        if (mDataplanFilter.isUserAttributeBlocked(key)) {
            return;
        }
        for (KitIntegration.UserAttributeListener listener : userAttributeListeners()) {
            try {
                if (KitConfiguration.shouldForwardAttribute(listener.getConfiguration().getUserAttributeFilters(), key)) {
                    listener.onIncrementUserAttribute(key, incrementedBy, newValue);
                    listener.onSetUserAttribute(key, newValue);
                }
            } catch (Exception e) {
                Logger.warning("Failed to call onIncrementUserAttribute for kit: " + listener.getName() + ": " + e.getMessage());
            }
        }
    }

    @Override
    public void setUserTag(String tag, long mpid) {
        if (mDataplanFilter.isUserAttributeBlocked(tag)) {
            return;
        }
        for (KitIntegration.UserAttributeListener listener : userAttributeListeners()) {
            try {
                if (KitConfiguration.shouldForwardAttribute(listener.getConfiguration().getUserAttributeFilters(), tag)) {
                    listener.onSetUserTag(tag);
                }
            } catch (Exception e) {
                Logger.warning("Failed to call onSetUserTag for kit: " + listener.getName() + ": " + e.getMessage());
            }
        }
    }

    @Override
    public void setUserIdentity(String id, MParticle.IdentityType identityType) {
        if (mDataplanFilter.isUserIdentityBlocked(identityType)) {
            return;
        }
        for (KitIntegration kit : activeKits()) {
            try {
                if (kit instanceof KitIntegration.ModifyIdentityListener listener && kit.getConfiguration().shouldSetIdentity(identityType)) {
                    listener.setUserIdentity(identityType, id);
                }
            } catch (Exception e) {
                Logger.warning("Failed to call setUserIdentity for kit: " + kit.getName() + ": " + e.getMessage());
            }
        }
    }

    @Override
    public void removeUserIdentity(MParticle.IdentityType identityType) {
        if (mDataplanFilter.isUserIdentityBlocked(identityType)) {
            return;
        }
        for (KitIntegration kit : activeKits()) {
            try {
                if (kit instanceof KitIntegration.ModifyIdentityListener listener) {
                    listener.removeUserIdentity(identityType);
                }
            } catch (Exception e) {
                Logger.warning("Failed to call removeUserIdentity for kit: " + kit.getName() + ": " + e.getMessage());
            }
        }
    }

    @Override
    @RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
    public boolean skipsLegacyBranchLogout() {
        return true;
    }

    @Override
    public void logout() {
        for (KitIntegration kit : activeKits()) {
            try {
                KitConfiguration configuration = kit.getConfiguration();
                if (configuration != null && configuration.getKitId() == MParticle.ServiceProviders.BRANCH_METRICS) {
                    continue;
                }
                if (kit instanceof LogoutListener listener) {
                    getReportingManager().logAll(listener.logout());
                }
            } catch (Exception e) {
                Logger.warning("Failed to call logout for kit: " + kit.getName() + ": " + e.getMessage());
            }
        }
    }

    //================================================================================
    // KitIntegration.EventListener forwarding
    //================================================================================

    public Context getContext() {
        return this.mContext;
    }

    @Override
    public WeakReference<Activity> getCurrentActivity() {
        return mCoreCallbacks.getCurrentActivity();
    }


    protected void logMPEvent(MPEvent event) {
        if (event.isScreenEvent()) {
            logScreen(event);
            return;
        }
        for (KitIntegration provider : providers.values()) {
            try {
                if (provider instanceof KitIntegration.EventListener && !provider.isDisabled() && provider.getConfiguration().shouldLogEvent(event)) {
                    MPEvent eventCopy = new MPEvent(event);
                    eventCopy.setCustomAttributes(
                            provider.getConfiguration().filterEventAttributes(eventCopy)
                    );
                    List<CustomMapping.ProjectionResult> projectedEvents = CustomMapping.projectEvents(
                            eventCopy,
                            provider.getConfiguration().getCustomMappingList(),
                            provider.getConfiguration().getDefaultEventProjection()
                    );
                    List<ReportingMessage> reportingMessages = new LinkedList<ReportingMessage>();
                    if (projectedEvents == null) {
                        List<ReportingMessage> messages = null;
                        if (eventCopy.getCustomAttributeStrings() != null
                                && eventCopy.getCustomAttributeStrings().containsKey(METHOD_NAME)
                                && eventCopy.getCustomAttributeStrings().get(METHOD_NAME).equals(LOG_LTV)) {
                            messages = ((KitIntegration.CommerceListener) provider).logLtvIncrease(
                                    new BigDecimal(eventCopy.getCustomAttributeStrings().get(RESERVED_KEY_LTV)),
                                    new BigDecimal(eventCopy.getCustomAttributeStrings().get(RESERVED_KEY_LTV)),
                                    eventCopy.getEventName(),
                                    eventCopy.getCustomAttributeStrings());
                        } else {
                            messages = ((KitIntegration.EventListener) provider).logEvent(eventCopy);
                            mCoreCallbacks.getKitListener().onKitApiCalled(provider.getConfiguration().getKitId(), !MPUtility.isEmpty(messages), eventCopy);
                        }
                        if (messages != null && messages.size() > 0) {
                            reportingMessages.addAll(messages);
                        }
                    } else {
                        ReportingMessage masterMessage = ReportingMessage.fromEvent(provider, eventCopy);
                        boolean forwarded = false;
                        for (int i = 0; i < projectedEvents.size(); i++) {
                            MPEvent projectedEvent = projectedEvents.get(i).getMPEvent();
                            List<ReportingMessage> messages = ((KitIntegration.EventListener) provider).logEvent(projectedEvent);
                            mCoreCallbacks.getKitListener().onKitApiCalled(provider.getConfiguration().getKitId(), !MPUtility.isEmpty(messages), projectedEvent);

                            if (messages != null && messages.size() > 0) {
                                forwarded = true;
                                for (ReportingMessage message : messages) {
                                    ReportingMessage.ProjectionReport report = new ReportingMessage.ProjectionReport(
                                            projectedEvents.get(i).getProjectionId(),
                                            ReportingMessage.MessageType.EVENT,
                                            message.getEventName(),
                                            message.getEventTypeString()
                                    );
                                    masterMessage.addProjectionReport(report);
                                }
                            }
                        }
                        if (forwarded) {
                            reportingMessages.add(masterMessage);
                        }
                    }
                    getReportingManager().logAll(reportingMessages);
                }
            } catch (Exception e) {
                Logger.warning("Failed to call logMPEvent for kit: " + provider.getName() + ": " + e.getMessage());
            }
        }
    }

    @Override
    public void logBatch(String batch) {
        for (KitIntegration provider : providers.values()) {
            try {
                if (provider instanceof KitIntegration.BatchListener) {
                    JSONObject jsonObject = new JSONObject(batch);
                    List<ReportingMessage> reportingMessages = ((KitIntegration.BatchListener) provider).logBatch(jsonObject);
                    getReportingManager().logAll(reportingMessages);
                }
            } catch (JSONException jse) {
                Logger.error(jse, "Failed to call logBatch (unable to deserialize Batch) for kit" + provider.getName() + ": " + jse.getMessage());
            } catch (Exception e) {
                Logger.warning("Failed to call logBatch for kit: " + provider.getName() + ": " + e.getMessage());
            }
        }
    }

    @Override
    public void leaveBreadcrumb(String breadcrumb) {
        for (KitIntegration provider : activeKits()) {
            try {
                if (provider instanceof KitIntegration.EventListener listener) {
                    List<ReportingMessage> report = listener.leaveBreadcrumb(breadcrumb);
                    getReportingManager().logAll(report);
                    mCoreCallbacks.getKitListener().onKitApiCalled(provider.getConfiguration().getKitId(), !MPUtility.isEmpty(report), breadcrumb);
                }
            } catch (Exception e) {
                Logger.warning("Failed to call leaveBreadcrumb for kit: " + provider.getName() + ": " + e.getMessage());
            }
        }
    }

    @Override
    public void logError(String message, Map<String, String> eventData) {
        for (KitIntegration provider : activeKits()) {
            try {
                if (provider instanceof KitIntegration.EventListener listener) {
                    List<ReportingMessage> report = listener.logError(message, eventData);
                    getReportingManager().logAll(report);
                    mCoreCallbacks.getKitListener().onKitApiCalled(provider.getConfiguration().getKitId(), !MPUtility.isEmpty(report), message, eventData);
                }
            } catch (Exception e) {
                Logger.warning("Failed to call logError for kit: " + provider.getName() + ": " + e.getMessage());
            }
        }
    }

    @Override
    public void logException(Exception exception, Map<String, String> eventData, String message) {
        for (KitIntegration provider : activeKits()) {
            try {
                if (provider instanceof KitIntegration.EventListener listener) {
                    List<ReportingMessage> report = listener.logException(exception, eventData, message);
                    getReportingManager().logAll(report);
                    mCoreCallbacks.getKitListener().onKitApiCalled(provider.getConfiguration().getKitId(), !MPUtility.isEmpty(report), exception, message, eventData);
                }
            } catch (Exception e) {
                Logger.warning("Failed to call logException for kit: " + provider.getName() + ": " + e.getMessage());
            }
        }
    }

    @Override
    public void logScreen(MPEvent screenEvent) {
        if (mDataplanFilter != null) {
            screenEvent = mDataplanFilter.transformEventForEvent(screenEvent);
            if (screenEvent == null) {
                return;
            }
        }
        for (KitIntegration provider : providers.values()) {
            try {
                if (provider instanceof KitIntegration.EventListener && !provider.isDisabled() && provider.getConfiguration().shouldLogScreen(screenEvent.getEventName())) {
                    MPEvent filteredEvent = new MPEvent.Builder(screenEvent)
                            .customAttributes(provider.getConfiguration().filterScreenAttributes(null, screenEvent.getEventName(), screenEvent.getCustomAttributes()))
                            .build();

                    List<CustomMapping.ProjectionResult> projectedEvents = CustomMapping.projectEvents(
                            filteredEvent,
                            true,
                            provider.getConfiguration().getCustomMappingList(),
                            provider.getConfiguration().getDefaultEventProjection(),
                            provider.getConfiguration().getDefaultScreenCustomMapping());
                    if (projectedEvents == null) {
                        String eventName = filteredEvent.getEventName();
                        Map<String, String> eventInfo = filteredEvent.getCustomAttributeStrings();
                        List<ReportingMessage> report = ((KitIntegration.EventListener) provider).logScreen(eventName, eventInfo);
                        mCoreCallbacks.getKitListener().onKitApiCalled(provider.getConfiguration().getKitId(), !MPUtility.isEmpty(report), eventName, eventInfo);
                        if (report != null && report.size() > 0) {
                            for (ReportingMessage message : report) {
                                message.setMessageType(ReportingMessage.MessageType.SCREEN_VIEW);
                                message.setScreenName(filteredEvent.getEventName());
                            }
                        }
                        getReportingManager().logAll(report);
                    } else {
                        ReportingMessage masterMessage = new ReportingMessage(provider,
                                ReportingMessage.MessageType.SCREEN_VIEW,
                                System.currentTimeMillis(),
                                filteredEvent.getCustomAttributeStrings());
                        boolean forwarded = false;
                        for (CustomMapping.ProjectionResult projectedEvent : projectedEvents) {
                            List<ReportingMessage> report = ((KitIntegration.EventListener) provider).logEvent(projectedEvent.getMPEvent());
                            mCoreCallbacks.getKitListener().onKitApiCalled("logMPEvent()", provider.getConfiguration().getKitId(), !MPUtility.isEmpty(report), projectedEvent);
                            if (report != null && report.size() > 0) {
                                forwarded = true;
                                for (ReportingMessage message : report) {
                                    ReportingMessage.ProjectionReport projectionReport = new ReportingMessage.ProjectionReport(
                                            projectedEvent.getProjectionId(),
                                            ReportingMessage.MessageType.EVENT,
                                            message.getEventName(),
                                            message.getEventTypeString()
                                    );
                                    masterMessage.setMessageType(ReportingMessage.MessageType.SCREEN_VIEW);
                                    masterMessage.setScreenName(message.getEventName());
                                    masterMessage.addProjectionReport(projectionReport);
                                }
                            }
                        }
                        if (forwarded) {
                            getReportingManager().log(masterMessage);
                        }
                    }
                }
            } catch (Exception e) {
                Logger.warning("Failed to call logScreen for kit: " + provider.getName() + ": " + e.getMessage());
            }
        }
    }

    //================================================================================
    // KitIntegration.ActivityListener forwarding
    //================================================================================

    @Override
    public void onActivityCreated(Activity activity, Bundle savedInstanceState) {
        for (KitIntegration provider : activeKits()) {
            try {
                if (provider instanceof KitIntegration.ActivityListener listener) {
                    List<ReportingMessage> reportingMessages = listener.onActivityCreated(activity, savedInstanceState);
                    getReportingManager().logAll(reportingMessages);
                }
            } catch (Exception e) {
                Logger.warning("Failed to call onActivityCreated for kit: " + provider.getName() + ": " + e.getMessage());
            }
        }
    }

    @Override
    public void onActivityStarted(Activity activity) {
        for (KitIntegration provider : activeKits()) {
            try {
                if (provider instanceof KitIntegration.ActivityListener listener) {
                    List<ReportingMessage> reportingMessages = listener.onActivityStarted(activity);
                    getReportingManager().logAll(reportingMessages);
                }
            } catch (Exception e) {
                Logger.warning("Failed to call onActivityStarted for kit: " + provider.getName() + ": " + e.getMessage());
            }
        }
    }

    @Override
    public void onActivityResumed(Activity activity) {
        for (KitIntegration provider : activeKits()) {
            try {
                if (provider instanceof KitIntegration.ActivityListener listener) {
                    List<ReportingMessage> reportingMessages = listener.onActivityResumed(activity);
                    getReportingManager().logAll(reportingMessages);
                }
            } catch (Exception e) {
                Logger.warning("Failed to call onActivityResumed for kit: " + provider.getName() + ": " + e.getMessage());
            }
        }
    }

    @Override
    public void onActivityPaused(Activity activity) {
        for (KitIntegration provider : activeKits()) {
            try {
                if (provider instanceof KitIntegration.ActivityListener listener) {
                    List<ReportingMessage> reportingMessages = listener.onActivityPaused(activity);
                    getReportingManager().logAll(reportingMessages);
                }
            } catch (Exception e) {
                Logger.warning("Failed to call onResume for kit: " + provider.getName() + ": " + e.getMessage());
            }
        }
    }

    @Override
    public void onActivityStopped(Activity activity) {
        for (KitIntegration provider : activeKits()) {
            try {
                if (provider instanceof KitIntegration.ActivityListener listener) {
                    List<ReportingMessage> reportingMessages = listener.onActivityStopped(activity);
                    getReportingManager().logAll(reportingMessages);
                }
            } catch (Exception e) {
                Logger.warning("Failed to call onActivityStopped for kit: " + provider.getName() + ": " + e.getMessage());
            }
        }
    }

    @Override
    public void onActivitySaveInstanceState(Activity activity, Bundle outState) {
        for (KitIntegration provider : activeKits()) {
            try {
                if (provider instanceof KitIntegration.ActivityListener listener) {
                    List<ReportingMessage> reportingMessages = listener.onActivitySaveInstanceState(activity, outState);
                    getReportingManager().logAll(reportingMessages);
                }
            } catch (Exception e) {
                Logger.warning("Failed to call onActivitySaveInstanceState for kit: " + provider.getName() + ": " + e.getMessage());
            }
        }
    }

    @Override
    public void onActivityDestroyed(Activity activity) {
        for (KitIntegration provider : activeKits()) {
            try {
                if (provider instanceof KitIntegration.ActivityListener listener) {
                    List<ReportingMessage> reportingMessages = listener.onActivityDestroyed(activity);
                    getReportingManager().logAll(reportingMessages);
                }
            } catch (Exception e) {
                Logger.warning("Failed to call onActivityDestroyed for kit: " + provider.getName() + ": " + e.getMessage());
            }
        }
    }

    @Override
    public void onSessionEnd() {
        for (KitIntegration provider : activeKits()) {
            try {
                if (provider instanceof KitIntegration.SessionListener listener) {
                    List<ReportingMessage> reportingMessages = listener.onSessionEnd();
                    getReportingManager().logAll(reportingMessages);
                }
            } catch (Exception e) {
                Logger.warning("Failed to call onSessionEnd for kit: " + provider.getName() + ": " + e.getMessage());
            }
        }
    }

    @Override
    public void onSessionStart() {
        for (KitIntegration provider : activeKits()) {
            try {
                if (provider instanceof KitIntegration.SessionListener) {
                    List<ReportingMessage> reportingMessages = ((KitIntegration.SessionListener) provider).onSessionStart();
                    getReportingManager().logAll(reportingMessages);
                }
            } catch (Exception e) {
                Logger.warning("Failed to call onSessionStart for kit: " + provider.getName() + ": " + e.getMessage());
            }
        }
    }

    @Override
    public void onApplicationForeground() {
        for (KitIntegration provider : providers.values()) {
            try {
                if (provider instanceof KitIntegration.ApplicationStateListener) {
                    ((KitIntegration.ApplicationStateListener) provider).onApplicationForeground();
                }
            } catch (Exception e) {
                Logger.warning("Failed to call onApplicationForeground for kit: " + provider.getName() + ": " + e.getMessage());
            }
        }
    }

    @Override
    public void onApplicationBackground() {
        for (KitIntegration provider : providers.values()) {
            try {
                if (provider instanceof KitIntegration.ApplicationStateListener) {
                    ((KitIntegration.ApplicationStateListener) provider).onApplicationBackground();
                }
            } catch (Exception e) {
                Logger.warning("Failed to call onApplicationBackground for kit: " + provider.getName() + ": " + e.getMessage());
            }
        }
    }

    @Override
    public Map<Integer, AttributionResult> getAttributionResults() {
        return mAttributionResultsMap;
    }

    //================================================================================
    // AttributionListener forwarding
    //================================================================================
    @Override
    public void onResult(AttributionResult result) {
        mAttributionResultsMap.put(result.getServiceProviderId(), result);
        MParticle instance = MParticle.getInstance();
        if (instance != null) {
            AttributionListener listener = instance.getAttributionListener();
            if (listener != null && result != null) {
                Logger.debug("Attribution result returned: \n" + result.toString());
                listener.onResult(result);
            }
        }
    }

    @Override
    public void onError(AttributionError error) {
        MParticle instance = MParticle.getInstance();
        if (instance != null) {
            AttributionListener listener = instance.getAttributionListener();
            if (listener != null && error != null) {
                Logger.debug("Attribution error returned: \n" + error.toString());
                listener.onError(error);
            }
        }
    }

    @Override
    public void installReferrerUpdated() {
        MParticle instance = MParticle.getInstance();
        if (instance != null) {
            Intent mockIntent = getMockInstallReferrerIntent(instance.getInstallReferrer());
            for (KitIntegration provider : activeKits()) {
                try {
                    provider.setInstallReferrer(mockIntent);
                } catch (Exception e) {
                    Logger.warning("Failed to update Install Referrer for kit: " + provider.getName() + ": " + e.getMessage());
                }
            }
        }
    }

    //================================================================================
    // IdentityListener forwarding
    //================================================================================
    @Override
    public void onUserIdentified(MParticleUser mParticleUser, MParticleUser previousUser) {
        //due to consent forwarding rules we need to re-verify kits whenever the user changes
        reloadKits();
        for (KitIntegration provider : activeKits()) {
            try {
                if (provider instanceof KitIntegration.IdentityListener listener) {
                    listener.onUserIdentified(FilteredMParticleUser.getInstance(mParticleUser, provider));
                }
            } catch (Exception e) {
                Logger.warning("Failed to call onUserIdentified for kit: " + provider.getName() + ": " + e.getMessage());
            }
        }

        mParticleUser.getUserAttributes(new TypedUserAttributeListener() {
            @Override
            public void onUserAttributesReceived(@NonNull Map<String, ?> userAttributes, @NonNull Map<String, ? extends List<String>> userAttributeLists, long mpid) {
                Map<String, String> stringAttributes = new HashMap<>();
                for (Map.Entry<String, ?> entry : userAttributes.entrySet()) {
                    if (entry.getValue() != null) {
                        stringAttributes.put(entry.getKey(), entry.getValue().toString());
                    } else {
                        stringAttributes.put(entry.getKey(), null);
                    }
                }
                KitManagerImpl.this.onUserAttributesReceived(stringAttributes, (Map<String, List<String>>) userAttributeLists, mpid);
            }
        });
    }

    @Override
    public void onIdentifyCompleted(MParticleUser mParticleUser, IdentityApiRequest identityApiRequest) {
        for (KitIntegration provider : activeKits()) {
            try {
                if (provider instanceof KitIntegration.IdentityListener listener) {
                    listener.onIdentifyCompleted(FilteredMParticleUser.getInstance(mParticleUser, provider), new FilteredIdentityApiRequest(identityApiRequest, provider));
                }
            } catch (Exception e) {
                Logger.warning("Failed to call onIdentifyCompleted for kit: " + provider.getName() + ": " + e.getMessage());
            }
        }
    }

    @Override
    public void onLoginCompleted(MParticleUser mParticleUser, IdentityApiRequest identityApiRequest) {
        for (KitIntegration provider : activeKits()) {
            try {
                if (provider instanceof KitIntegration.IdentityListener listener) {
                    listener.onLoginCompleted(FilteredMParticleUser.getInstance(mParticleUser, provider), new FilteredIdentityApiRequest(identityApiRequest, provider));
                }
            } catch (Exception e) {
                Logger.warning("Failed to call onLoginCompleted for kit: " + provider.getName() + ": " + e.getMessage());
            }
        }
    }

    @Override
    public void onLogoutCompleted(MParticleUser mParticleUser, IdentityApiRequest identityApiRequest) {
        for (KitIntegration provider : activeKits()) {
            try {
                if (provider instanceof KitIntegration.IdentityListener listener) {
                    listener.onLogoutCompleted(FilteredMParticleUser.getInstance(mParticleUser, provider), new FilteredIdentityApiRequest(identityApiRequest, provider));
                }
            } catch (Exception e) {
                Logger.warning("Failed to call onLogoutCompleted for kit: " + provider.getName() + ": " + e.getMessage());
            }
        }
    }

    @Override
    public void onModifyCompleted(MParticleUser mParticleUser, IdentityApiRequest identityApiRequest) {
        for (KitIntegration provider : activeKits()) {
            try {
                if (provider instanceof KitIntegration.IdentityListener listener) {
                    listener.onModifyCompleted(FilteredMParticleUser.getInstance(mParticleUser, provider), new FilteredIdentityApiRequest(identityApiRequest, provider));
                }
            } catch (Exception e) {
                Logger.warning("Failed to call onModifyCompleted for kit: " + provider.getName() + ": " + e.getMessage());
            }
        }
    }

    @Override
    public void onConsentStateUpdated(final ConsentState oldState, final ConsentState newState, final long mpid) {
        updatePendingRemovedConsentPurposes(mContext, mpid, oldState, newState);
        boolean deviceScopedConsent = isDeviceBasedConsentEnabled() || hasDeviceConsentOverride();
        if (deviceScopedConsent) {
            updatePendingRemovedDeviceConsentPurposes(mContext, oldState, newState);
            MParticle instance = MParticle.getInstance();
            MParticleUser currentUser = instance != null && instance.Identity() != null
                    ? instance.Identity().getCurrentUser()
                    : null;
            if (currentUser != null && currentUser.getId() != mpid) {
                updatePendingRemovedConsentPurposes(mContext, currentUser.getId(), oldState, newState);
            }
        } else if (isCurrentUserMpid(mpid)) {
            clearRestoredPendingRemovedDeviceConsentPurposes(mContext, newState);
        }
        //Due to consent forwarding rules we need to re-initialize kits whenever the user changes.
        reloadKits();
        if (!deviceScopedConsent && !isCurrentUserMpid(mpid)) {
            return;
        }
        Long previousMpid = sDispatchingMpid.get();
        Boolean previousDeviceConsent = sDispatchingDeviceConsent.get();
        sDispatchingMpid.set(deviceScopedConsent ? null : mpid);
        sDispatchingDeviceConsent.set(deviceScopedConsent);
        try {
            for (KitIntegration.UserAttributeListener listener : userAttributeListeners()) {
                try {
                    listener.onConsentStateUpdated(oldState, newState);
                } catch (Exception e) {
                    Logger.warning("Failed to call onConsentStateUpdated for kit: " + listener.getName() + ": " + e.getMessage());
                }
            }
        } finally {
            if (previousMpid == null) {
                sDispatchingMpid.remove();
            } else {
                sDispatchingMpid.set(previousMpid);
            }
            if (previousDeviceConsent == null) {
                sDispatchingDeviceConsent.remove();
            } else {
                sDispatchingDeviceConsent.set(previousDeviceConsent);
            }
        }
    }

    /**
     * Shuts down every kit when the SDK is reset or switches workspace. Uses onKitDestroy rather than
     * KitIntegration.reset, which some kits implement as a persistent opt-out.
     */
    @Override
    public void reset() {
        for (KitIntegration provider : providers.values()) {
            try {
                provider.onKitDestroy();
            } catch (Exception e) {
                Logger.warning("Failed to call onKitDestroy for kit: " + provider.getName() + ": " + e.getMessage());
            }
        }
        providers.clear();
        synchronized (sRemovedConsentLock) {
            sRemovedConsentPurposesByMpid.clear();
            sRemovedDeviceConsentPurposes.clear();
            SharedPreferences prefs = getRemovedConsentPreferences(mContext);
            if (prefs != null) {
                SharedPreferences.Editor editor = prefs.edit();
                if (editor != null) {
                    editor.clear().apply();
                }
            }
        }
    }

    @Override
    public void setWrapperSdkVersion(@NonNull WrapperSdkVersion wrapperSdkVersion) {
        for (KitIntegration provider : activeKits()) {
            try {
                if (provider instanceof KitIntegration.RoktListener listener) {
                    listener.setWrapperSdkVersion(wrapperSdkVersion);
                }
            } catch (Exception e) {
                Logger.warning("Failed to call setWrapperSdkVersion for kit: " + provider.getName() + ": " + e.getMessage());
            }
        }
    }

    public void runOnKitThread(Runnable runnable) {
        if (mKitHandler == null) {
            mKitHandler = new Handler(kitHandlerThread.getLooper());
        }
        mKitHandler.post(runnable);
    }

    public void runOnMainThread(Runnable runnable) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            runnable.run();
        } else {
            new Handler(Looper.getMainLooper()).post(runnable);
        }
    }

    public boolean isPushEnabled() {
        return mCoreCallbacks.isPushEnabled();
    }

    public String getPushSenderId() {
        return mCoreCallbacks.getPushSenderId();
    }

    public String getPushInstanceId() {
        return mCoreCallbacks.getPushInstanceId();
    }

    @Nullable
    private static Intent getMockInstallReferrerIntent(@NonNull String referrer) {
        if (!MPUtility.isEmpty(referrer)) {
            Intent fakeReferralIntent = new Intent("com.android.vending.INSTALL_REFERRER");
            fakeReferralIntent.putExtra(com.mparticle.internal.Constants.REFERRER, referrer);
            return fakeReferralIntent;
        } else {
            return null;
        }
    }

    @NonNull
    DataplanFilter getDataplanFilter() {
        if (mDataplanFilter == null) {
            Logger.warning("DataplanFilter could not be found");
            return DataplanFilterImpl.EMPTY;
        } else {
            return mDataplanFilter;
        }
    }

    void setDataplanFilter(@Nullable DataplanFilter dataplanFilter) {
        if (dataplanFilter != null) {
            mDataplanFilter = dataplanFilter;
        } else {
            mDataplanFilter = DataplanFilterImpl.EMPTY;
        }
    }

    private void initializeKitIntegrationFactory() {
        if (mKitIntegrationFactory != null) {
            if (mKitOptions != null) {
                for (Map.Entry<Integer, Class<? extends KitIntegration>> kitEntry : mKitOptions.getKits().entrySet()) {
                    Logger.info("Kit registered: " + kitEntry.getValue().getSimpleName() + "(" + kitEntry.getKey() + ")");
                    mKitIntegrationFactory.addSupportedKit(kitEntry.getKey(), kitEntry.getValue());
                }
            }
            if (mKitIntegrationFactory.supportedKits != null) {
                for (Integer kitId : mKitIntegrationFactory.supportedKits.keySet()) {
                    if (mCoreCallbacks.getKitListener() != null) {
                        mCoreCallbacks.getKitListener().kitFound(kitId);
                    }
                }
            }
        }
    }

    private List<KitConfiguration> parseKitConfigurations(JSONArray kitConfigs) {
        List<KitConfiguration> configurations = new ArrayList<>();
        if (kitConfigs == null) {
            kitConfigs = new JSONArray();
        }
        for (int i = 0; i < kitConfigs.length(); i++) {
            JSONObject kitConfig = null;
            try {
                kitConfig = kitConfigs.getJSONObject(i);
            } catch (JSONException e) {
                Logger.error(e, "Malformed Kit configuration");
            }
            if (kitConfig != null) {
                try {
                    configurations.add(createKitConfiguration(kitConfig));
                } catch (Exception e) {
                    int kitId = kitConfig.optInt("id", -1);
                    mCoreCallbacks.getKitListener().kitExcluded(kitId, "exception while starting. Exception: " + e.getMessage());
                    Logger.error(e, "Exception while starting kit: " + kitId);
                }
            }
        }
        return configurations;
    }

    public void addKitsLoadedListener(KitsLoadedListener kitsLoadedListener) {
        kitsLoadedListeners.add((KitsLoadedListener) kitsLoadedListener);
    }

    private void onKitsLoaded(Map<Integer, KitIntegration> kits, Map<Integer, KitIntegration> previousKits, List<KitConfiguration> kitConfigs) {
        for (KitsLoadedListener listener : kitsLoadedListeners) {
            listener.onKitsLoaded(kits, previousKits, kitConfigs);
        }
    }

    interface KitsLoadedListener {
        void onKitsLoaded(Map<Integer, KitIntegration> kits, Map<Integer, KitIntegration> previousKits, List<KitConfiguration> kitConfigs);
    }
}
