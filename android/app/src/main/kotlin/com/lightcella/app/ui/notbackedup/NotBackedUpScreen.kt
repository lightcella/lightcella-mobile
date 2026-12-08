package com.lightcella.app.ui.notbackedup

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lightcella.app.AppState
import com.lightcella.app.R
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
    modifier: Modifier = Modifier,
) {
    // Not while Back up now waits for Wi-Fi, say, which may take hours.
    val busy = state.running || (state.starting && state.waitingFor == WaitingFor.NOTHING)
    Page(
        stringResource(R.string.common_not_backed_up),
        modifier = modifier,
        onBack = onBack,
        bottom = {
            if (state.notBackedUp.isNotEmpty()) {
                PrimaryButton(
                    stringResource(R.string.common_try_again),
                    onTryAgain,
                    busy = busy,
                )
            }
        },
    ) {
        if (state.notBackedUp.isEmpty()) {
            EmptyLine(stringResource(R.string.not_backed_up_none))
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Muted(stringResource(R.string.not_backed_up_intro), Modifier.weight(1f))
                InfoTip(stringResource(R.string.not_backed_up_intro_details))
            }
            Rows(
                *state.notBackedUp
                    .map<BackupRecord, @Composable () -> Unit> { record ->
                        {
                            ListRow(
                                record.media.name,
                                line = reason(record) + (record.media.folderName?.let { " · $it" } ?: ""),
                            )
                        }
                    }.toTypedArray(),
            )
            val more = state.notBackedUpTotal - state.notBackedUp.size
            if (more > 0) Muted(stringResource(R.string.not_backed_up_more, Words.count(more)))
        }
    }
}

/** The app's own words: what the server said is not shown. */
@Composable
private fun reason(record: BackupRecord): String =
    when {
        record.state == BackupState.BLOCKED -> {
            stringResource(R.string.not_backed_up_deleted)
        }

        record.error == FailReason.TYPE -> {
            stringResource(R.string.not_backed_up_type)
        }

        record.error == FailReason.TOO_LARGE -> {
            stringResource(R.string.not_backed_up_too_large)
        }

        record.error == FailReason.EMPTY -> {
            stringResource(R.string.not_backed_up_empty)
        }

        record.error == FailReason.HASH_MISMATCH -> {
            stringResource(R.string.not_backed_up_damaged)
        }

        record.state == BackupState.FAILED -> {
            pluralStringResource(
                R.plurals.not_backed_up_failed,
                BackupRunner.MAX_ATTEMPTS,
                BackupRunner.MAX_ATTEMPTS,
            )
        }

        else -> {
            stringResource(R.string.not_backed_up_not_sent)
        }
    }
