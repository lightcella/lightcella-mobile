package com.lightcella.app.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/** After connecting, while the phone's photos are listed for the first time; [onReady] once they are. */
@Composable
fun SetupScreen(
    model: HomeViewModel,
    onReady: () -> Unit,
) {
    Page("Getting ready") {
        Muted("Listing the photos on this phone. This can take a minute.")
        LinearProgressIndicator(Modifier.fillMaxWidth())
    }
    // Kept in the view model, which outlives a rotation; the screen of the moment moves on.
    val ready by model.ready.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { model.firstSetup() }
    LaunchedEffect(ready) { if (ready) onReady() }
}
