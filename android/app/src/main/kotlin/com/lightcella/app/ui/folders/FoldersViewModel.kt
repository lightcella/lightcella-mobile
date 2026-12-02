package com.lightcella.app.ui.folders

import androidx.lifecycle.ViewModel
import com.lightcella.app.BackupRepository
import com.lightcella.core.FolderRule

/** The list of the phone's folders, and the rule for folders made later. */
class FoldersViewModel(
    private val repository: BackupRepository,
) : ViewModel() {
    val state = repository.state

    fun refresh() = repository.refresh(scan = true)

    fun setDefaultRule(rule: FolderRule) = repository.setRule(null, rule)
}
