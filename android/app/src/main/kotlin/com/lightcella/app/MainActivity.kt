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
                val start =
                    rememberSaveable {
                        if (app.credentials.exists() &&
                            app.status.setupDone
                        ) {
                            "home"
                        } else {
                            "connect"
                        }
                    }
                val home: HomeViewModel = viewModel()
                NavHost(nav, startDestination = start) {
                    composable("connect") {
                        val model: ConnectViewModel = viewModel()
                        ConnectFlow(model) { nav.navigate("setup") { popUpTo("connect") { inclusive = true } } }
                    }
                    composable("setup") {
                        SetupScreen(home) { nav.navigate("home") { popUpTo("setup") { inclusive = true } } }
                    }
                    composable("home") {
                        HomeScreen(
                            home,
                            onFolders = { nav.navigate("folders") },
                            onSettings = { nav.navigate("settings") },
                            onNotBackedUp = { nav.navigate("not-backed-up") },
                            onReconnect = {
                                home.disconnect { nav.navigate("connect") { popUpTo("home") { inclusive = true } } }
                            },
                        )
                    }
                    composable("folders") {
                        FoldersScreen(home, onBack = { nav.popBackStack() }) { nav.navigate("folder/$it") }
                    }
                    composable("folder/{id}") { entry ->
                        val id = entry.arguments?.getString("id")?.toLongOrNull() ?: return@composable
                        FolderScreen(home, id) { nav.popBackStack() }
                    }
                    composable("not-backed-up") { NotBackedUpScreen(home) { nav.popBackStack() } }
                    composable("settings") {
                        SettingsScreen(home, onBack = { nav.popBackStack() }) {
                            nav.navigate("connect") { popUpTo("home") { inclusive = true } }
                        }
                    }
                }
            }
        }
    }
}
