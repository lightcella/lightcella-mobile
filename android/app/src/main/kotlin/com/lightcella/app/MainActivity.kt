package com.lightcella.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.lightcella.app.data.Folder
import com.lightcella.app.ui.common.LightcellaTheme
import com.lightcella.app.ui.connect.ConnectFlow
import com.lightcella.app.ui.connect.ConnectViewModel
import com.lightcella.app.ui.folders.FolderScreen
import com.lightcella.app.ui.folders.FolderViewModel
import com.lightcella.app.ui.folders.FoldersScreen
import com.lightcella.app.ui.folders.FoldersViewModel
import com.lightcella.app.ui.home.HomeScreen
import com.lightcella.app.ui.home.HomeViewModel
import com.lightcella.app.ui.notbackedup.NotBackedUpScreen
import com.lightcella.app.ui.notbackedup.NotBackedUpViewModel
import com.lightcella.app.ui.settings.SettingsScreen
import com.lightcella.app.ui.settings.SettingsViewModel
import com.lightcella.app.ui.setup.SetupScreen
import com.lightcella.app.ui.setup.SetupViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.Serializable

/** Where the app can be. */
internal object Route {
    @Serializable
    object Connect

    /** The first listing of the phone's photos, after connecting. */
    @Serializable
    object Setup

    @Serializable
    object Home

    @Serializable
    object Folders

    @Serializable
    data class Folder(
        val id: Long,
    )

    @Serializable
    object NotBackedUp

    @Serializable
    object Settings
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val app = application as LightcellaApp
        setContent {
            LightcellaTheme {
                val nav = rememberNavController()
                // Read once, from preferences, not the Keystore or the database: this is the main thread. Later moves
                // between connect and home are navigations, which a changed start would undo.
                val connected = rememberSaveable { app.credentials.exists() && app.status.setupDone }
                NavHost(nav, startDestination = if (connected) Route.Home else Route.Connect) {
                    composable<Route.Connect> {
                        val model = viewModel { ConnectViewModel(app, createSavedStateHandle(), Dispatchers.IO) }
                        ConnectFlow(model) { nav.navigate(Route.Setup) { popUpTo<Route.Connect> { inclusive = true } } }
                    }
                    composable<Route.Setup> {
                        SetupScreen(viewModel { SetupViewModel(app, app.repository, Dispatchers.IO) }) {
                            nav.navigate(Route.Home) {
                                popUpTo<Route.Setup> {
                                    inclusive =
                                        true
                                }
                            }
                        }
                    }
                    composable<Route.Home> {
                        val home = viewModel { HomeViewModel(app.repository) }
                        HomeScreen(
                            home,
                            onFolders = { nav.navigate(Route.Folders) },
                            onSettings = { nav.navigate(Route.Settings) },
                            onNotBackedUp = { nav.navigate(Route.NotBackedUp) },
                            onReconnect = {
                                home.reconnect {
                                    nav.navigate(
                                        Route.Connect,
                                    ) { popUpTo<Route.Home> { inclusive = true } }
                                }
                            },
                        )
                    }
                    composable<Route.Folders> {
                        FoldersScreen(
                            viewModel {
                                FoldersViewModel(app.repository)
                            },
                            onBack = { nav.popBackStack() },
                        ) { nav.navigate(Route.Folder(it)) }
                    }
                    composable<Route.Folder> { entry ->
                        val id = entry.toRoute<Route.Folder>().id
                        FolderScreen(viewModel { FolderViewModel(app.repository, app.store, id, Dispatchers.IO) }) {
                            nav.popBackStack()
                        }
                    }
                    composable<Route.NotBackedUp> {
                        NotBackedUpScreen(viewModel { NotBackedUpViewModel(app.repository) }) { nav.popBackStack() }
                    }
                    composable<Route.Settings> {
                        SettingsScreen(
                            viewModel { SettingsViewModel(app.repository) },
                            onBack = { nav.popBackStack() },
                        ) {
                            nav.navigate(Route.Connect) { popUpTo<Route.Home> { inclusive = true } }
                        }
                    }
                }
            }
        }
    }
}
