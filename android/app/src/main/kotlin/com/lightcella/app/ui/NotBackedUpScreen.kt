package com.lightcella.app.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.lightcella.core.BackupRecord
import com.lightcella.core.BackupState

/** The most records the not-backed-up list reads. */
const val NOT_BACKED_UP_SHOWN = 200

@Composable
fun NotBackedUpScreen(
    model: HomeViewModel,
    onBack: () -> Unit,
) {
    val state by model.state.collectAsState()
    NotBackedUpContent(state, onBack, onTryAgain = model::backUpNow)
}

@Composable
fun NotBackedUpContent(
    state: HomeState,
    onBack: () -> Unit,
    onTryAgain: () -> Unit,
) {
    val busy = state.running || state.starting
    Page(
        "Not backed up",
        onBack = onBack,
        bottom = { if (state.notBackedUp.isNotEmpty()) PrimaryButton("Try again", onTryAgain, busy = busy) },
    ) {
        if (state.notBackedUp.isEmpty()) {
            EmptyLine("Everything is backed up.")
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Muted("These files were not backed up.", Modifier.weight(1f))
                InfoTip("Try again sends them again, and asks the server whether the deleted ones may come back.")
            }
            Rows(
                *state.notBackedUp
                    .map<BackupRecord, @Composable () -> Unit> { record ->
                        {
                            ListRow(
                                record.media.name,
                                reason(record) + (record.media.folderName?.let { " · $it" } ?: ""),
                            )
                        }
                    }.toTypedArray(),
            )
            val more =
                (state.counts[BackupState.FAILED] ?: 0) + (state.counts[BackupState.BLOCKED] ?: 0) - NOT_BACKED_UP_SHOWN
            if (state.notBackedUp.size >= NOT_BACKED_UP_SHOWN && more > 0) Muted("And ${Words.count(more)} more.")
        }
    }
}

/** The app's own words: what the server said is not shown. */
private fun reason(record: BackupRecord): String =
    when {
        record.state == BackupState.BLOCKED -> "Deleted in the web app"
        record.error == "The server does not take this file type" -> "The server does not take this type"
        record.error == "Larger than the server accepts" -> "Larger than the server accepts"
        record.error == "Empty file" -> "Empty file"
        record.error?.startsWith("The server computed another hash") == true -> "Arrived damaged twice"
        record.state == BackupState.FAILED -> "Failed 5 times · retries in a week"
        else -> "Not sent yet · retries next backup"
    }
