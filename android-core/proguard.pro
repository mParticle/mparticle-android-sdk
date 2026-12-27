#these are the rules that mParticle used when compiling the core library
# This is a configuration file for ProGuard.
# http://proguard.sourceforge.net/index.html#manual/usage.html

-dontusemixedcaseclassnames
-dontskipnonpubliclibraryclasses
-verbose

# Optimization is turned off by default. Dex does not like code run
# through the ProGuard optimize and preverify steps (and performs some
# of these optimizations on its own).
-dontoptimize
#-dontpreverify

# Note that if you want to enable optimization, you cannot just
# include optimization flags in your own project configuration file;
# instead you will need to point to the
# "proguard-android-optimize.txt" file instead of this one from your
# project.properties file.

-keepattributes *Annotation*
-keep public class com.google.vending.licensing.ILicensingService
-keep public class com.android.vending.licensing.ILicensingService

# For native methods, see http://proguard.sourceforge.net/manual/examples.html#native
-keepclasseswithmembernames class * {
    native <methods>;
}

# keep setters in Views so that animations can still work.
# see http://proguard.sourceforge.net/manual/examples.html#beans
-keepclassmembers public class * extends android.view.View {
   void set*(***);
   *** get*();
}

# We want to keep methods in Activity that could be used in the XML attribute onClick
-keepclassmembers class * extends android.app.Activity {
   public void *(android.view.View);
}

# For enumeration classes, see http://proguard.sourceforge.net/manual/examples.html#enumerations
-keepclassmembers enum * {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

-keepclassmembers class * implements android.os.Parcelable {
  public static final android.os.Parcelable$Creator CREATOR;
}

-keepclassmembers class **.R$* {
    public static <fields>;
}

# The support library contains references to newer platform versions.
# Don't warn about those in case this app is linking against an older
# platform version.  We know about them, and they are safe.
-dontwarn android.support.**

# Understand the @Keep support annotation.
-keep class android.support.annotation.Keep

-keep @android.support.annotation.Keep class * {*;}

-keepclasseswithmembers class * {
    @android.support.annotation.Keep <methods>;
}

-keepclasseswithmembers class * {
    @android.support.annotation.Keep <fields>;
}

-keepclasseswithmembers class * {
    @android.support.annotation.Keep <init>(...);
}

-optimizations !code/allocation/variable

-keepparameternames
-renamesourcefileattribute SourceFile
-keepattributes Exceptions,InnerClasses,Signature,Deprecated,SourceFile,LineNumberTable,*Annotation*,EnclosingMethod
-repackageclasses com.mparticle

-keep class com.mparticle.MPEvent$* { *; }
-keep class com.mparticle.MParticle { *; }
-keep class com.mparticle.MParticle$Internal { *; }
-keep class com.mparticle.internal.AutoScreenTracker$WrapperRouteScreenViewIdResult { *; }
-keep enum com.mparticle.internal.AutoScreenTracker$WrapperRouteScreenViewIdResult$Status { *; }
-keep class com.mparticle.internal.ConfigManager {
    public com.mparticle.networking.NetworkOptions getNetworkOptions();
    public boolean hasDeviceConsentOverride();
}
-keep class com.mparticle.MParticle$EventType { *; }
-keep class com.mparticle.MParticle$InstallType { *; }
-keep class com.mparticle.MParticle$IdentityType { *; }
-keep class com.mparticle.MParticle$Environment { *; }
-keep class com.mparticle.MParticle$LogLevel { *; }
-keep class com.mparticle.MParticle$Builder { *; }
-keep class com.mparticle.MParticle$ServiceProviders { *; }
-keep class com.mparticle.MParticle$UserAttributes { *; }
-keep class com.mparticle.MParticle$ResetListener { *; }
-keep interface com.mparticle.MParticle$AutoScreenEnabledListener { *; }
-keep class com.mparticle.MParticle$OperatingSystem { *; }
-keep class com.mparticle.MParticle$MpRoktEventCallback { *; }
-keep class com.mparticle.MParticle$UnloadReasons { *; }
-keep class com.mparticle.MParticle$Rokt { *; }
-keep class com.mparticle.MParticle$Navigation { *; }
-keep class com.mparticle.WrapperSdk { *; }
-keep class com.mparticle.WrapperSdkVersion { *; }

-keep class com.mparticle.Session { *; }
-keep class com.mparticle.MPEvent { *; }
-keep class com.mparticle.BuildConfig { *; }
-keep class com.mparticle.MPReceiver { *; }
-keep class com.mparticle.MPService { *; }
-keep class com.mparticle.MParticleOptions { *;}
-keep class com.mparticle.MParticleOptions$* { *; }
-keep class com.mparticle.AttributionError { *; }
-keep class com.mparticle.AttributionListener { *; }
-keep class com.mparticle.AttributionResult { *; }
-keep class com.mparticle.MParticleTask { *; }
-keep class com.mparticle.UserAttributeListener { *; }
-keep class com.mparticle.TypedUserAttributeListener { *; }
-keep class com.mparticle.UserAttributeListenerType { *; }
-keep class com.mparticle.BaseEvent { *; }
-keep class com.mparticle.BaseEvent$Type { *; }
-keep class com.mparticle.BaseEvent$MessageType { *; }
-keep class com.mparticle.Configuration { *; }

-keep class com.mparticle.consent.ConsentState { *; }
-keep class com.mparticle.consent.ConsentState$Builder { *; }
-keep class com.mparticle.consent.GDPRConsent { *; }
-keep class com.mparticle.consent.GDPRConsent$Builder { *; }
-keep class com.mparticle.consent.CCPAConsent { *; }
-keep class com.mparticle.consent.CCPAConsent$Builder {*;}


-keep class com.mparticle.internal.SideloadedKit { *; }

-keep class com.mparticle.internal.KitManager { *; }
-keep class com.mparticle.internal.KitManager$* { *; }
# MParticle.Internal.getKitManager() returns KitFrameworkWrapper across the published AAR boundary.
-keepnames class com.mparticle.internal.KitFrameworkWrapper
# Rokt kit checks load state and registers a kits-loaded listener across the published AAR boundary.
-keep class com.mparticle.internal.KitFrameworkWrapper {
    public boolean getKitsLoaded();
    public void addKitsLoadedListener(com.mparticle.internal.KitsLoadedListener);
}
-keep class com.mparticle.internal.CoreCallbacks { *; }
-keep class com.mparticle.internal.CoreCallbacks$KitListener { *; }
-keep class com.mparticle.internal.ReportingManager { *; }
-keep class com.mparticle.internal.JsonReportingMessage { *; }
-keep class com.mparticle.internal.MPUtility { *; }
-keep class com.mparticle.internal.MPUtility$* { *; }
-keep class com.mparticle.UserAttributeListener { *; }
-keep class com.mparticle.internal.PushRegistrationHelper { *; }
-keep class com.mparticle.internal.PushRegistrationHelper$PushRegistration { *; }
-keep class com.mparticle.internal.PushRegistrationHelper$Companion { *; }
-keep class com.mparticle.internal.AutoScreenTracker {
    public static final com.mparticle.internal.AutoScreenTracker$Companion Companion;
    public static void registerComposeScreenClaim(...);
    public static void unregisterComposeScreenClaim(...);
    public static void registerComposeScreenExclusion(...);
    public static void unregisterComposeScreenExclusion(...);
}
-keep class com.mparticle.internal.AutoScreenTracker$Companion {
    public void registerComposeScreenClaim(...);
    public void registerComposeScreenClaim$default(...);
    public void unregisterComposeScreenClaim(...);
    public void registerComposeScreenExclusion(...);
    public void registerComposeScreenExclusion$default(...);
    public void unregisterComposeScreenExclusion(...);
}
-keep class com.mparticle.internal.MParticleJSInterface { *; }
-keep class com.mparticle.internal.Logger { *; }
-keep class com.mparticle.internal.Logger$* { *; }
-keep class com.mparticle.internal.KitsLoadedCallback { *; }
-keep class com.mparticle.internal.KitsLoadedListener { *; }
-keep class com.mparticle.internal.listeners.InternalListenerManager { *; }
-keep class com.mparticle.internal.RoktKitApi { *; }

-keep class com.mparticle.identity.IdentityApi { *; }
# Kit-base calls this method across the published AAR boundary.
-keep class com.mparticle.identity.MParticleIdentityClientImpl {
    public static java.lang.String getStringValue(com.mparticle.MParticle$IdentityType);
}
# Rokt kit calls these AppStateManager screen_view_id helpers across the published AAR boundary.
-keep class com.mparticle.internal.AppStateManager {
    public java.lang.String getCurrentScreenViewId();
    public java.lang.String reservePendingScreenViewId();
    public java.lang.String mintOrAdoptScreenViewId();
    public java.lang.String mintOrAdoptScreenViewId(java.lang.String);
    public java.lang.String getOrCreateScreenViewIdForPlacement();
}
-keep class com.mparticle.identity.IdentityApiRequest { *; }
-keep class com.mparticle.identity.IdentityApiRequest$* { *; }
-keep class com.mparticle.identity.IdentityApiResult { *; }
-keep class com.mparticle.identity.MParticleUser { *; }
-keep class com.mparticle.identity.IdentityStateListener { *; }
-keep class com.mparticle.identity.UserAliasHandler { *; }
-keep class com.mparticle.identity.IdentityHttpResponse { *; }
-keep class com.mparticle.identity.IdentityHttpResponse$Error { *; }
-keep class com.mparticle.identity.TaskSuccessListener { *; }
-keep class com.mparticle.identity.TaskFailureListener { *; }
-keep class com.mparticle.identity.BaseIdentityTask { *; }
-keep class com.mparticle.identity.AliasRequest { *; }
-keep class com.mparticle.identity.AliasRequest$Builder { *; }
-keep class com.mparticle.identity.AliasResponse { *; }

-keep class com.mparticle.messaging.InstanceIdService { *; }

-keep class com.mparticle.networking.NetworkOptions { *;}
-keep class com.mparticle.networking.NetworkOptions$Builder { *; }
-keep class com.mparticle.networking.DomainMapping { *; }
-keep class com.mparticle.networking.DomainMapping$Builder { *; }
-keep class com.mparticle.networking.Certificate { *; }
-keep class com.mparticle.SdkListener { *; }
-keep class com.mparticle.SdkListener$* { *; }
-keep class com.mparticle.internal.listeners.GraphListener { *; }

-keep class com.mparticle.internal.InternalSession { *; }

-keep public class com.mparticle.messaging.* {
     *;
}

-keep public class com.mparticle.segmentation.* {
    *;
}

-keep public class com.mparticle.media.* {
    *;
}

-keep public class com.mparticle.commerce.* {
    *;
}

-keep public class com.mparticle.kits.* {
    *;
}

-keep public class com.mparticle.rokt.* {
    *;
}

# Additional Rokt-specific rules to preserve all classes and method signatures
-keep class com.mparticle.rokt.RoktConfig { *; }
-keep class com.mparticle.rokt.RoktConfig$Builder { *; }
-keep class com.mparticle.rokt.RoktConfig$ColorMode { *; }
-keep class com.mparticle.rokt.CacheConfig { *; }
-keep class com.mparticle.rokt.RoktEmbeddedView { *; }
-keep class com.mparticle.rokt.RoktLayoutDimensionCallBack { *; }
-keep class com.mparticle.rokt.RoktOptions { *; }

# Preserve annotation classes
-keep class androidx.annotation.NonNull { *; }
-keep class androidx.annotation.Nullable { *; }
-keepclassmembers class com.mparticle.** {
    @androidx.annotation.NonNull *;
    @androidx.annotation.Nullable *;
}

# Prevent the Rokt class from being obfuscated - needed to allow binding generation in Maui
-keep class com.mparticle.Rokt { *; }
# Preserve all method signatures in the Rokt class to prevent overload resolution issues
-keepclassmembers class com.mparticle.Rokt {
    *;
}
-keepclassmembers class com.mparticle.KitIntegration$RoktListener* {
     *;
 }
-keep public class com.mparticle.audience.* {
    *;
}

-keepclassmembernames class * {
    java.lang.Class class$(java.lang.String);
    java.lang.Class class$(java.lang.String, boolean);
}

-keepclassmembers enum * {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

-keepclassmembers class * implements java.io.Serializable {
    static final long serialVersionUID;
    private static final java.io.ObjectStreamField[] serialPersistentFields;
    private void writeObject(java.io.ObjectOutputStream);
    private void readObject(java.io.ObjectInputStream);
    java.lang.Object writeReplace();
    java.lang.Object readResolve();
}

-keepnames class * implements android.os.Parcelable {
    public static final ** CREATOR;
}

# Firebase and GMS CloudMessaging
-dontwarn com.google.android.gms.cloudmessaging.**
-dontwarn com.google.firebase.messaging.**
-keep class com.google.firebase.messaging.** { *; }

# Optional compileOnly AndroidX Fragment
-dontwarn androidx.fragment.app.DialogFragment
-dontwarn androidx.fragment.app.Fragment
-dontwarn androidx.fragment.app.FragmentActivity
-dontwarn androidx.fragment.app.FragmentManager
-dontwarn androidx.fragment.app.FragmentManager$FragmentLifecycleCallbacks

# Optional compileOnly AndroidX Navigation runtime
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

# Java 9+ StringConcatFactory
-dontwarn java.lang.invoke.StringConcatFactory
-keep class java.lang.invoke.StringConcatFactory { *; }

# Keep lambdas
-keepclassmembers class * {
    private static synthetic *** lambda$*(...);
}
# Additional rules to prevent minification errors with Kotlin
-keepattributes *Annotation*, InnerClasses, Signature, EnclosingMethod
-keepclassmembers class kotlin.Metadata {
    public <methods>;
}
-keepclassmembers class * {
    @kotlin.Metadata <methods>;
}

-keep public class com.mparticle.Rokt {
    public <init>(...);
    public void *(...);
    public void *$default(...);
    public <fields>;
}

-keep interface com.mparticle.MpRoktEventCallback { *; }
-keep interface com.mparticle.UnloadReasons { *; }
-keep class com.mparticle.UnloadReasons { *; }
-keep class com.mparticle.RoktEvent { *; }
-keepclassmembers class com.mparticle.RoktEvent { *; }
-keepclasseswithmembers class com.mparticle.RoktEvent$* { *; }
