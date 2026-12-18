package com.mparticle.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.navigation.NavDestination
import androidx.navigation.NavHostController
import androidx.navigation.Navigator
import androidx.navigation.compose.rememberNavController
import com.mparticle.MParticle

/**
 * Creates and remembers a [NavHostController] registered with [MParticle.Navigation.track] for
 * automatic screen tracking, and unregisters it via [MParticle.Navigation.untrack] when this
 * composable leaves composition.
 *
 * This helper lives in its own source file so Compose apps that use [TrackScreen] without
 * `androidx.navigation:navigation-compose` never load Navigation classes.
 *
 * @param navigators optional additional [Navigator] instances forwarded to [rememberNavController]
 */
@Composable
fun rememberTrackedNavController(vararg navigators: Navigator<out NavDestination>): NavHostController {
    val navController = rememberNavController(*navigators)
    DisposableEffect(navController) {
        MParticle.Navigation.track(navController)
        onDispose {
            MParticle.Navigation.untrack(navController)
        }
    }
    return navController
}
