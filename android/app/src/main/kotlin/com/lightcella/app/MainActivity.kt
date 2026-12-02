package com.lightcella.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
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
import com.lightcella.app.ui.Muted
import com.lightcella.app.ui.NotBackedUpScreen
import com.lightcella.app.ui.Page
import com.lightcella.app.ui.SettingsScreen

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val app = application as LightcellaApp
        setContent {
            LightcellaTheme {
                val nav = rememberNavController()
                // Read from preferences, not the Keystore or the database: this is the main thread.
                var connected by rememberSaveable { mutableStateOf(app.credentials.exists() && app.status.setupDone) }
                val home: HomeViewModel = viewModel()
                NavHost(nav, startDestination = if (connected) "home" else "connect") {
                    composable("connect") {
                        val model: ConnectViewModel = viewModel()
                        ConnectFlow(model) { nav.navigate("setup") { popUpTo("connect") { inclusive = true } } }
                    }
                    composable("setup") {
                        Page("Getting ready") {
                            Muted("Listing the photos on this phone. This can take a minute.")
                            androidx.compose.material3.LinearProgressIndicator(
                                androidx.compose.ui.Modifier
                                    .fillMaxWidth(),
                            )
                        }
                        // Kept in the view model, which outlives a rotation; the screen of the moment moves on.
                        val ready by home.ready.collectAsState()
                        androidx.compose.runtime.LaunchedEffect(Unit) { home.firstSetup() }
                        androidx.compose.runtime.LaunchedEffect(ready) {
                            if (ready) {
                                connected = true
                                nav.navigate("home") { popUpTo("setup") { inclusive = true } }
                            }
                        }
                    }
                    composable("home") {
                        HomeScreen(
                            home,
                            onFolders = { nav.navigate("folders") },
                            onSettings = { nav.navigate("settings") },
                            onNotBackedUp = { nav.navigate("not-backed-up") },
                            onReconnect = {
                                home.disconnect {
                                    connected = false
                                    nav.navigate("connect") { popUpTo("home") { inclusive = true } }
                                }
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
                            connected = false
                            nav.navigate("connect") { popUpTo("home") { inclusive = true } }
                        }
                    }
                }
            }
        }
    }
}
