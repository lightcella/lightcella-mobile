package com.lightcella.app.ui.setup

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lightcella.app.R
import com.lightcella.app.ui.common.Muted
import com.lightcella.app.ui.common.Page

/** After connecting, while the phone's photos are listed for the first time; [onReady] once they are. */
@Composable
fun SetupScreen(
    model: SetupViewModel,
    onReady: () -> Unit,
) {
    Page(stringResource(R.string.setup_title)) {
        Muted(stringResource(R.string.setup_text))
        LinearProgressIndicator(Modifier.fillMaxWidth())
    }
    // Kept in the view model, which outlives a rotation; the screen of the moment moves on.
    val ready by model.ready.collectAsStateWithLifecycle()
    LaunchedEffect(ready) { if (ready) onReady() }
}
