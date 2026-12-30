package com.seenama.tv.ui.splash

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.seenama.tv.app
import com.seenama.tv.ui.Nav
import com.seenama.tv.ui.components.ErrorState
import com.seenama.tv.ui.components.LoadingDots
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

@Composable
fun SplashScreen(nav: Nav) {
    val app = LocalContext.current.app
    val repo = app.repo
    var failed by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    val time = remember { Animatable(0f) }
    val exit = remember { Animatable(0f) }
    var slow by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        time.animateTo(INTRO_MS.toFloat(), tween(INTRO_MS, easing = LinearEasing))
        delay(300)
        slow = true
    }
    LaunchedEffect(attempt) {
        failed = false
        /** Lets the intro finish (loading usually takes less), then moves on. */
        suspend fun leave(go: () -> Unit) {
            snapshotFlow { time.value }.first { it >= INTRO_MS }
            // Navigate first: the logo stays up while the next screen is built, then the two cross-fade.
            go()
            exit.animateTo(1f, tween(220))
        }
        val signedInOrGuest = repo.isLoggedIn || app.prefs.guest
        // Warm start: show the last good home and refresh it in the background.
        if (attempt == 0 && signedInOrGuest && repo.restoreFromDisk()) {
            repo.refreshAllInBackground()
            leave(nav::toMain)
            return@LaunchedEffect
        }
        val ok = runCatching { repo.bootstrap() }.isSuccess
        if (!ok) { failed = true; return@LaunchedEffect }
        leave(if (signedInOrGuest) nav::toMain else nav::toLogin)
    }

    if (failed) {
        ErrorState("Can't reach the server", autoRetry = true) { attempt++ }
        return
    }
    Box(Modifier.fillMaxSize()) {
        LogoIntro({ time.value }, { exit.value })
        if (slow && exit.value == 0f) LoadingDots(Modifier.align(Alignment.BottomCenter).padding(bottom = 72.dp))
    }
}
