package com.seenama.tv.ui.main

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.seenama.tv.BuildConfig
import com.seenama.tv.data.UpdateState
import com.seenama.tv.data.Updater
import com.seenama.tv.ui.components.ActionButton
import com.seenama.tv.ui.components.requestWhenReady
import com.seenama.tv.ui.theme.Palette

/** Offers, downloads and installs a new version. Back means "later". */
@Composable
fun UpdateDialog(updater: Updater) {
    val open by updater.prompt.collectAsStateWithLifecycle()
    val state by updater.state.collectAsStateWithLifecycle()
    val s = state
    if (!open || (s !is UpdateState.Available && s !is UpdateState.Downloading && s !is UpdateState.Installing && s !is UpdateState.Failed)) return

    Dialog(onDismissRequest = updater::dismiss, properties = DialogProperties(dismissOnClickOutside = false, usePlatformDefaultWidth = false)) {
        val first = remember { FocusRequester() }
        // The buttons differ per step, so focus has to be placed again on each one.
        LaunchedEffect(s::class) { first.requestWhenReady() }
        Column(
            Modifier.width(560.dp).clip(RoundedCornerShape(14.dp)).background(Color(0xFF232323)).padding(32.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            when (s) {
                is UpdateState.Available -> {
                    Title("Update available")
                    Body("See-Nama ${s.release.version} ${if (s.downloaded) "is downloaded and ready to install" else "is available (${"%.1f".format(s.release.sizeBytes / 1e6)} MB)"}. You have ${BuildConfig.VERSION_NAME}. The app closes when it's done; just open it again.")
                    Buttons {
                        ActionButton("Update now", null, { updater.install(s.release) }, Modifier.focusRequester(first))
                        ActionButton("Later", null, updater::dismiss)
                    }
                }
                is UpdateState.Downloading -> {
                    Title("Downloading ${s.release.version}…")
                    Box(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)).background(Color.White.copy(alpha = 0.2f))) {
                        Box(Modifier.fillMaxWidth(s.fraction).height(6.dp).background(Palette.Red))
                    }
                    Body("${(s.fraction * 100).toInt()}%")
                    Buttons { ActionButton("Cancel", null, updater::dismiss, Modifier.focusRequester(first)) }
                }
                is UpdateState.Installing -> {
                    Title("Installing ${s.release.version}…")
                    Body("If Android asks, allow See-Nama to install apps, then confirm the update.")
                    Buttons { ActionButton("Close", null, updater::dismiss, Modifier.focusRequester(first)) }
                }
                is UpdateState.Failed -> {
                    Title("Update failed")
                    Body(s.message)
                    Buttons {
                        ActionButton("Try again", null, { updater.install(s.release) }, Modifier.focusRequester(first))
                        ActionButton("Close", null, updater::dismiss)
                    }
                }
                else -> Unit
            }
        }
    }
}

@Composable
private fun Title(text: String) = Text(text, style = MaterialTheme.typography.headlineSmall, color = Color.White)

@Composable
private fun Body(text: String) = Text(text, style = MaterialTheme.typography.bodyLarge, color = Palette.TextSecondary)

@Composable
private fun Buttons(content: @Composable () -> Unit) =
    Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) { content() }
