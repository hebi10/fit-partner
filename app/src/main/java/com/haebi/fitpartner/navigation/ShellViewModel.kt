package com.haebi.fitpartner.navigation

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import kotlinx.coroutines.flow.StateFlow

class ShellViewModel(private val savedState: SavedStateHandle) : ViewModel() {
    val selectedKey: StateFlow<String> = savedState.getStateFlow(KEY, AppTab.default.key)

    fun select(tab: AppTab) {
        savedState[KEY] = tab.key
    }

    fun backToDefault() {
        select(AppTab.default)
    }

    private companion object {
        const val KEY = "shell.selectedTab"
    }
}
