package com.lightcella.app.ui.notbackedup

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lightcella.app.AppState
import com.lightcella.app.WaitingFor
import com.lightcella.app.ui.common.EmptyLine
import com.lightcella.app.ui.common.InfoTip
import com.lightcella.app.ui.common.ListRow
import com.lightcella.app.ui.common.Muted
import com.lightcella.app.ui.common.Page
import com.lightcella.app.ui.common.PrimaryButton
import com.lightcella.app.ui.common.Rows
import com.lightcella.app.ui.common.Words
import com.lightcella.core.BackupRecord
import com.lightcella.core.BackupRunner
import com.lightcella.core.BackupState
import com.lightcella.core.FailReason

@Composable
fun NotBackedUpScreen(
    model: NotBackedUpViewModel,
    onBack: () -> Unit,
) {
    val state by model.state.collectAsStateWithLifecycle()
    NotBackedUpContent(state, onBack, onTryAgain = model::tryAgain)
}

@Composable
fun NotBackedUpContent(
    state: AppState,
    onBack: () -> Unit,
    onTryAgain: () -> Unit,
) {
    // Not while Back up now waits for Wi-Fi, say, which may take hours.
    val busy = state.running || (state.starting && state.waitingFor == WaitingFor.NOTHING)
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
            val more = state.notBackedUpTotal - state.notBackedUp.size
            if (more > 0) Muted("And ${Words.count(more)} more.")
        }
    }
}

/** The app's own words: what the server said is not shown. */
private fun reason(record: BackupRecord): String =
    when {
        record.state == BackupState.BLOCKED -> "Deleted in the web app"
        record.error == FailReason.TYPE -> "The server does not take this type"
        record.error == FailReason.TOO_LARGE -> "Larger than the server accepts"
        record.error == FailReason.EMPTY -> "Empty file"
        record.error == FailReason.HASH_MISMATCH -> "Arrived damaged twice"
        record.state == BackupState.FAILED -> "Failed ${BackupRunner.MAX_ATTEMPTS} times · retries in a week"
        else -> "Not sent yet · retries next backup"
    }
