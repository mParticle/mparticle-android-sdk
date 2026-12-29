# SDK-owned runtime entry points. Ordinary JSON models use explicit org.json keys.
-keepattributes RuntimeVisibleAnnotations
-keepclassmembers,allowoptimization class com.mparticle.internal.MParticleJSInterface {
    @android.webkit.JavascriptInterface <methods>;
}
-keepclassmembers,allowoptimization class com.mparticle.messaging.ProviderCloudMessage {
    public static final android.os.Parcelable$Creator CREATOR;
}

# Optional advertising-ID and legacy Firebase methods invoked reflectively.
-keep,allowoptimization class com.google.android.gms.ads.identifier.AdvertisingIdClient {
    public static com.google.android.gms.ads.identifier.AdvertisingIdClient$Info getAdvertisingIdInfo(android.content.Context);
}
-keep,allowoptimization class com.google.android.gms.ads.identifier.AdvertisingIdClient$Info {
    public java.lang.String getId();
    public boolean isLimitAdTrackingEnabled();
}
-keep,allowoptimization class com.google.firebase.iid.FirebaseInstanceId {
    public static com.google.firebase.iid.FirebaseInstanceId getInstance();
    public java.lang.String getToken(java.lang.String, java.lang.String);
}

# Exact presence probes; method calls on these optional libraries are direct.
-keep,allowoptimization class com.google.firebase.messaging.FirebaseMessaging
-keep,allowoptimization class com.android.installreferrer.api.InstallReferrerClient
-keep,allowoptimization interface com.android.installreferrer.api.InstallReferrerStateListener
-keep,allowoptimization class com.android.installreferrer.api.ReferrerDetails
-keep,allowoptimization class com.google.android.instantapps.InstantApps
-keep,allowoptimization class com.google.android.instantapps.supervisor.InstantAppsRuntime
-keep,allowoptimization class android.support.v4.app.FragmentActivity
-keepclassmembers,allowoptimization class androidx.core.app.NotificationCompat$Builder {
    public androidx.core.app.NotificationCompat$Builder setChannelId(java.lang.String);
}

# Compatibility with published kit-base versions that shipped no consumer rules.
# Names and constructors discovered by core/KitIntegrationFactory at runtime.
-keep,allowoptimization class com.mparticle.kits.KitManagerImpl {
    public <init>(android.content.Context, com.mparticle.internal.ReportingManager, com.mparticle.internal.CoreCallbacks, com.mparticle.MParticleOptions);
}
-keep,allowoptimization class com.mparticle.kits.* extends com.mparticle.kits.KitIntegration {
    public <init>();
}
# A Class token registers custom kits, so unused implementations can still shrink.
-keep,allowobfuscation,allowshrinking class * extends com.mparticle.kits.KitIntegration
-keepclassmembers class * extends com.mparticle.kits.KitIntegration {
    public <init>();
}

# InternalListenerManager identifies SDK frames by package and reads API names
# from the live stack. Preserve those names/frames without retaining unused APIs.
-keeppackagenames com.mparticle,com.mparticle.**
-keep,allowshrinking class com.mparticle.MParticle {
    public <methods>;
}
# Wrapper-module internal SPI entry points on MParticle$Internal.
-keep,allowshrinking class com.mparticle.MParticle$Internal {
    public void reportWrapperRoute(java.lang.String, java.lang.String, java.util.Map, android.app.Activity);
    public java.lang.String resolveWrapperRouteScreenViewId(java.lang.String);
    public com.mparticle.internal.AutoScreenTracker$WrapperRouteScreenViewIdResult resolveWrapperRouteScreenViewIdResult(java.lang.String);
    public boolean isAutoScreenTrackingActive();
    public void addAutoScreenEnabledListener(com.mparticle.MParticle$AutoScreenEnabledListener);
    public void removeAutoScreenEnabledListener(com.mparticle.MParticle$AutoScreenEnabledListener);
}
# Invoked reflectively by wrapper SDKs during runtime invalidation.
-keep class com.mparticle.MParticle$Internal {
    public void clearWrapperRouteState(android.app.Activity);
}
-keep,allowshrinking class com.mparticle.internal.AutoScreenTracker$WrapperRouteScreenViewIdResult {
    public com.mparticle.internal.AutoScreenTracker$WrapperRouteScreenViewIdResult$Status getStatus();
    public java.lang.String getScreenViewId();
}
-keep,allowshrinking enum com.mparticle.internal.AutoScreenTracker$WrapperRouteScreenViewIdResult$Status {
    *;
}
-keep,allowshrinking interface com.mparticle.MParticle$AutoScreenEnabledListener {
    public void onAutoScreenEnabledChanged(boolean);
}
-keep,allowshrinking class com.mparticle.internal.listeners.InternalListenerManager {
    *** onKitApiCalled(...);
}
# Allow shrinking and obfuscation of AppStateManager screen_view_id entry points when unused.
-keep,allowoptimization,allowshrinking,allowobfuscation class com.mparticle.internal.AppStateManager {
    public java.lang.String getCurrentScreenViewId();
    public java.lang.String reservePendingScreenViewId();
    public java.lang.String mintOrAdoptScreenViewId();
    public java.lang.String mintOrAdoptScreenViewId(java.lang.String);
    public java.lang.String getOrCreateScreenViewIdForPlacement();
}
# The stack-name fallback reflects on this interface and its reporting methods.
-keep interface com.mparticle.internal.KitManager {
    *** setLocation(...);
    *** logNetworkPerformance(...);
    *** setOptOut(...);
    *** logEvent(...);
    *** onMessageReceived(...);
    *** onPushRegistration(...);
    *** leaveBreadcrumb(...);
    *** logError(...);
    *** logException(...);
    *** logScreen(...);
}
# Match the stable interface because core obfuscates KitFrameworkWrapper before
# publishing. Both wrapper and kit-manager reporting frames must survive inlining.
-keep,allowshrinking class * implements com.mparticle.internal.KitManager {
    *** setLocation(...);
    *** logNetworkPerformance(...);
    *** setOptOut(...);
    *** logEvent(...);
    *** logCommerceEvent(...);
    *** onMessageReceived(...);
    *** onPushRegistration(...);
    *** logMPEvent(...);
    *** leaveBreadcrumb(...);
    *** logError(...);
    *** logException(...);
    *** logScreen(...);
}

# These compileOnly APIs are guarded by the presence checks above.
-dontwarn com.android.installreferrer.api.InstallReferrerClient
-dontwarn com.android.installreferrer.api.InstallReferrerClient$Builder
-dontwarn com.android.installreferrer.api.InstallReferrerStateListener
-dontwarn com.android.installreferrer.api.ReferrerDetails
-dontwarn com.google.android.gms.tasks.OnFailureListener
-dontwarn com.google.android.gms.tasks.OnSuccessListener
-dontwarn com.google.android.gms.tasks.Task
-dontwarn com.google.android.instantapps.InstantApps
-dontwarn com.google.firebase.messaging.FirebaseMessaging
-dontwarn com.google.firebase.messaging.FirebaseMessagingService

# Optional compileOnly androidx.fragment:fragment (guarded by FragmentScreenBridge).
-dontwarn androidx.fragment.app.DialogFragment
-dontwarn androidx.fragment.app.Fragment
-dontwarn androidx.fragment.app.FragmentActivity
-dontwarn androidx.fragment.app.FragmentManager
-dontwarn androidx.fragment.app.FragmentManager$FragmentLifecycleCallbacks
-keepnames class * extends androidx.fragment.app.Fragment

# Optional compileOnly androidx.navigation:navigation-runtime (guarded by MParticle.Navigation).
-dontwarn androidx.lifecycle.Lifecycle
-dontwarn androidx.lifecycle.Lifecycle$Event
-dontwarn androidx.lifecycle.Lifecycle$State
-dontwarn androidx.lifecycle.LifecycleObserver
-dontwarn androidx.lifecycle.LifecycleEventObserver
-dontwarn androidx.lifecycle.LifecycleOwner
-dontwarn androidx.navigation.NavController
-dontwarn androidx.navigation.NavController$OnDestinationChangedListener
-dontwarn androidx.navigation.NavDestination
-dontwarn androidx.navigation.NavBackStackEntry
-dontwarn androidx.navigation.NavGraph
-keep,allowshrinking class com.mparticle.MParticle$Navigation {
    public <methods>;
}
-keepnames class androidx.navigation.fragment.FragmentNavigator$Destination
-keepnames class androidx.navigation.fragment.DialogFragmentNavigator$Destination
-keepclassmembers,allowoptimization class androidx.fragment.app.FragmentActivity {
    public androidx.fragment.app.FragmentManager getSupportFragmentManager();
}
-keepclassmembers,allowoptimization class androidx.fragment.app.FragmentManager {
    public java.util.List getFragments();
    public androidx.fragment.app.Fragment getPrimaryNavigationFragment();
}
-keepclassmembers,allowoptimization class androidx.fragment.app.Fragment {
    public java.lang.String getTag();
    public androidx.lifecycle.LifecycleOwner getViewLifecycleOwner();
    public androidx.fragment.app.FragmentManager getChildFragmentManager();
    public boolean isAdded();
    public boolean isRemoving();
    public boolean isDetached();
    public boolean isHidden();
}
-keepclassmembers,allowoptimization class androidx.navigation.NavHost {
    public androidx.navigation.NavController getNavController();
}
-keepclassmembers,allowoptimization class androidx.navigation.fragment.NavHostFragment {
    public androidx.navigation.NavController getNavController();
}
-keepclassmembers,allowoptimization class androidx.navigation.fragment.FragmentNavigator$Destination {
    public java.lang.String getClassName();
}
-keepclassmembers,allowoptimization class androidx.navigation.fragment.DialogFragmentNavigator$Destination {
    public java.lang.String getClassName();
}

# Wrapper host Activity base classes matched by name in AutoScreenSkipList.
# -keepnames implies allowshrinking, so apps without a wrapper drop them.
-keepnames class com.facebook.react.ReactActivity
-keepnames class io.flutter.embedding.android.FlutterActivity
-keepnames class io.flutter.embedding.android.FlutterFragmentActivity
-keepnames class io.flutter.app.FlutterActivity
-keepnames class com.unity3d.player.UnityPlayerActivity
-keepnames class com.unity3d.player.UnityPlayerGameActivity
-keepnames class org.apache.cordova.CordovaActivity
-keepnames class com.getcapacitor.BridgeActivity
-keepnames class microsoft.maui.** extends android.app.Activity
-keepnames class crc64*.** extends android.app.Activity
-keepnames class md5*.** extends android.app.Activity
-keepnames class **.crc64* extends android.app.Activity
-keepnames class **.md5* extends android.app.Activity
