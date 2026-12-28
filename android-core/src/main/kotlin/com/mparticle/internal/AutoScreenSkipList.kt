package com.mparticle.internal

import android.app.Activity
import android.content.ComponentName
import android.content.pm.PackageManager
import com.mparticle.MParticle
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

internal object AutoScreenSkipList {
    internal const val META_DATA_NO_TRACK: String = "com.mparticle.NO_TRACK"

    private val excludedActivities: MutableSet<Class<out Activity>> =
        Collections.newSetFromMap(ConcurrentHashMap())
    private val excludedRoutes: MutableSet<String> =
        Collections.newSetFromMap(ConcurrentHashMap())
    private val wrapperHostCache: ConcurrentHashMap<Class<*>, Boolean> = ConcurrentHashMap()
    private val manifestNoTrackCache: ConcurrentHashMap<ComponentName, Boolean> = ConcurrentHashMap()

    private val skippedExactClasses: Set<String> = setOf(
        "com.rokt.roktsdk.ui.overlay.RoktModalActivity",
        "com.rokt.roktsdk.payment.paypal.PayPalRedirectActivity",
        "com.rokt.payment.extension.RoktStripePaymentActivity",
        "com.facebook.FacebookActivity",
        "com.facebook.CustomTabMainActivity",
    )

    private val skippedPackagePrefixes: List<String> = listOf(
        "com.rokt.roktsdk.",
        "com.rokt.payment.",
        "com.stripe.android.",
        "com.google.android.gms.wallet.",
        "com.android.billingclient.",
        "com.google.android.play.core.",
        "com.paypal.",
        "com.braintreepayments.",
        "com.adyen.",
        "com.klarna.",
        "androidx.browser.customtabs.",
        "com.proyecto26.inappbrowser.",
        "com.google.android.gms.auth.",
        "net.openid.appauth.",
        "com.auth0.android.",
        "com.onetrust.",
        "com.usercentrics.",
        "com.sourcepoint.",
        "com.didomi.",
        "com.quantcast.",
    )

    private val wrapperExactClasses: Set<String> = setOf(
        "com.facebook.react.ReactActivity",
        "io.flutter.embedding.android.FlutterActivity",
        "io.flutter.embedding.android.FlutterFragmentActivity",
        "io.flutter.app.FlutterActivity",
        "com.unity3d.player.UnityPlayerActivity",
        "com.unity3d.player.UnityPlayerGameActivity",
        "org.apache.cordova.CordovaActivity",
        "com.getcapacitor.BridgeActivity",
    )

    private val wrapperPackagePrefixes: List<String> = listOf(
        "com.facebook.react.",
        "io.flutter.",
        "com.unity3d.player.",
        "org.apache.cordova.",
        "com.getcapacitor.",
        "microsoft.maui.",
    )

    @JvmStatic
    fun excludeActivities(vararg activities: Class<out Activity>?) {
        var added = false
        for (activityClass in activities) {
            if (activityClass != null && excludedActivities.add(activityClass)) {
                added = true
            }
        }
        if (added) {
            MParticle.getInstance()?.Internal()?.autoScreenTracker?.onExclusionsUpdated()
        }
    }

    @JvmStatic
    fun excludeRoutes(vararg routes: String?) {
        var added = false
        for (route in routes) {
            val trimmed = route?.trim()
            if (!trimmed.isNullOrEmpty() && excludedRoutes.add(trimmed)) {
                added = true
            }
        }
        if (added) {
            MParticle.getInstance()?.Internal()?.autoScreenTracker?.onExclusionsUpdated()
        }
    }

    @JvmStatic
    fun isRouteExcluded(route: String?): Boolean {
        val trimmed = route?.trim() ?: return false
        return excludedRoutes.contains(trimmed)
    }

    internal enum class ActivitySkipReason {
        NONE,
        SDK_OR_SYSTEM_INTERSTITIAL,
        PARTNER_EXCLUSION_OR_WRAPPER,
    }

    private enum class ManifestNoTrackState {
        NONE,
        EXPLICIT_NO_TRACK,
        LOOKUP_FAILED,
    }

    @JvmStatic
    fun shouldSkipActivity(activity: Activity?): Boolean = classifyActivitySkip(activity) != ActivitySkipReason.NONE

    internal fun isExplicitlyExcludedActivity(activity: Activity?): Boolean {
        if (activity == null) {
            return false
        }
        return excludedActivities.contains(activity.javaClass) ||
            manifestNoTrackState(activity) == ManifestNoTrackState.EXPLICIT_NO_TRACK
    }

    internal fun isActivityExcludedOrManifestUnverified(activity: Activity?): Boolean {
        if (activity == null) {
            return false
        }
        return excludedActivities.contains(activity.javaClass) ||
            manifestNoTrackState(activity) != ManifestNoTrackState.NONE
    }

    internal fun classifyActivitySkip(activity: Activity?): ActivitySkipReason {
        if (activity == null) {
            return ActivitySkipReason.PARTNER_EXCLUSION_OR_WRAPPER
        }
        val activityClass = activity.javaClass
        if (excludedActivities.contains(activityClass)) {
            return ActivitySkipReason.PARTNER_EXCLUSION_OR_WRAPPER
        }
        val manifestState = manifestNoTrackState(activity)
        if (manifestState == ManifestNoTrackState.EXPLICIT_NO_TRACK) {
            return ActivitySkipReason.PARTNER_EXCLUSION_OR_WRAPPER
        }
        val className = activityClass.name
        if (isSkippedByClassName(className)) {
            return ActivitySkipReason.SDK_OR_SYSTEM_INTERSTITIAL
        }
        val componentClassName = activity.componentName?.className?.takeIf { it.isNotBlank() }
        if (componentClassName != null && isSkippedByClassName(componentClassName)) {
            return ActivitySkipReason.SDK_OR_SYSTEM_INTERSTITIAL
        }
        if (isWrapperHostActivity(activity)) {
            return ActivitySkipReason.PARTNER_EXCLUSION_OR_WRAPPER
        }
        if (manifestState == ManifestNoTrackState.LOOKUP_FAILED) {
            return ActivitySkipReason.SDK_OR_SYSTEM_INTERSTITIAL
        }
        return ActivitySkipReason.NONE
    }

    @JvmStatic
    fun isWrapperHostActivity(activity: Activity): Boolean {
        val activityClass = activity.javaClass
        wrapperHostCache[activityClass]?.let { return it }
        val result = checkWrapperHierarchy(activityClass)
        wrapperHostCache[activityClass] = result
        return result
    }

    internal fun isSkippedByClassName(className: String): Boolean {
        if (skippedExactClasses.contains(className)) {
            return true
        }
        for (prefix in skippedPackagePrefixes) {
            if (className.startsWith(prefix)) {
                return true
            }
        }
        return false
    }

    internal fun isWrapperClassName(className: String): Boolean {
        if (wrapperExactClasses.contains(className)) {
            return true
        }
        for (prefix in wrapperPackagePrefixes) {
            if (className.startsWith(prefix)) {
                return true
            }
        }
        val lastDot = className.lastIndexOf('.')
        val simpleName = if (lastDot >= 0) className.substring(lastDot + 1) else className
        val packageFirstSegment = if (lastDot > 0) className.substring(0, className.indexOf('.')) else ""
        if (
            simpleName.startsWith("crc64") ||
            simpleName.startsWith("md5") ||
            packageFirstSegment.startsWith("crc64") ||
            packageFirstSegment.startsWith("md5")
        ) {
            return true
        }
        return false
    }

    private fun checkWrapperHierarchy(startClass: Class<*>): Boolean {
        var current: Class<*>? = startClass
        while (current != null && current != Activity::class.java && current != Any::class.java) {
            if (isWrapperClassName(current.name)) {
                return true
            }
            current = current.superclass
        }
        return false
    }

    private fun manifestNoTrackState(activity: Activity): ManifestNoTrackState {
        val componentName = activity.componentName ?: return ManifestNoTrackState.NONE
        manifestNoTrackCache[componentName]?.let {
            return if (it) ManifestNoTrackState.EXPLICIT_NO_TRACK else ManifestNoTrackState.NONE
        }
        val packageManager = activity.packageManager ?: return ManifestNoTrackState.NONE
        val noTrack = try {
            @Suppress("DEPRECATION")
            val info = packageManager.getActivityInfo(componentName, PackageManager.GET_META_DATA)
            info.metaData?.getBoolean(META_DATA_NO_TRACK, false) == true
        } catch (_: PackageManager.NameNotFoundException) {
            return ManifestNoTrackState.LOOKUP_FAILED
        } catch (_: RuntimeException) {
            return ManifestNoTrackState.LOOKUP_FAILED
        }
        manifestNoTrackCache[componentName] = noTrack
        return if (noTrack) ManifestNoTrackState.EXPLICIT_NO_TRACK else ManifestNoTrackState.NONE
    }

    @JvmStatic
    fun reset() {
        excludedActivities.clear()
        excludedRoutes.clear()
        wrapperHostCache.clear()
        manifestNoTrackCache.clear()
    }
}
