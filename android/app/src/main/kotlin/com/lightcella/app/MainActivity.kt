package com.lightcella.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.lightcella.app.ui.ConnectFlow
import com.lightcella.app.ui.ConnectViewModel
import com.lightcella.app.ui.FolderScreen
import com.lightcella.app.ui.FoldersScreen
import com.lightcella.app.ui.HomeScreen
import com.lightcella.app.ui.HomeViewModel
import com.lightcella.app.ui.LightcellaTheme
import com.lightcella.app.ui.NotBackedUpScreen
import com.lightcella.app.ui.SettingsScreen
import com.lightcella.app.ui.SetupScreen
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
                val home: HomeViewModel = viewModel()
                NavHost(nav, startDestination = if (connected) Route.Home else Route.Connect) {
                    composable<Route.Connect> {
                        val model: ConnectViewModel = viewModel()
                        ConnectFlow(model) { nav.navigate(Route.Setup) { popUpTo<Route.Connect> { inclusive = true } } }
                    }
                    composable<Route.Setup> {
                        SetupScreen(home) { nav.navigate(Route.Home) { popUpTo<Route.Setup> { inclusive = true } } }
                    }
                    composable<Route.Home> {
                        HomeScreen(
                            home,
                            onFolders = { nav.navigate(Route.Folders) },
                            onSettings = { nav.navigate(Route.Settings) },
                            onNotBackedUp = { nav.navigate(Route.NotBackedUp) },
                            onReconnect = {
                                home.disconnect {
                                    nav.navigate(
                                        Route.Connect,
                                    ) { popUpTo<Route.Home> { inclusive = true } }
                                }
                            },
                        )
                    }
                    composable<Route.Folders> {
                        FoldersScreen(home, onBack = { nav.popBackStack() }) { nav.navigate(Route.Folder(it)) }
                    }
                    composable<Route.Folder> { entry ->
                        FolderScreen(home, entry.toRoute<Route.Folder>().id) { nav.popBackStack() }
                    }
                    composable<Route.NotBackedUp> { NotBackedUpScreen(home) { nav.popBackStack() } }
                    composable<Route.Settings> {
                        SettingsScreen(home, onBack = { nav.popBackStack() }) {
                            nav.navigate(Route.Connect) { popUpTo<Route.Home> { inclusive = true } }
                        }
                    }
                }
            }
        }
    }
}
