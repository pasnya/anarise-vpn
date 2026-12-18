package io.github.pasnya.anarise

import androidx.activity.compose.BackHandler
import io.github.pasnya.anarise.ui.screens.DiagnosticsDialog
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.*
import io.github.pasnya.anarise.ui.screens.DashboardScreen
import io.github.pasnya.anarise.ui.screens.SettingsScreen
import io.github.pasnya.anarise.ui.screens.SplitTunnelingScreen
import io.github.pasnya.anarise.ui.screens.GeoRoutingScreen

enum class AppScreen {
    MAIN,
    SETTINGS,
    SPLIT_TUNNELING,
    GEO_ROUTING
}

@Composable
fun MainScreen(viewModel: MainViewModel) {
    var currentScreen by rememberSaveable { mutableStateOf(AppScreen.MAIN) }
    var advanced by rememberSaveable { mutableStateOf(false) }
    var diagnostics by rememberSaveable { mutableStateOf(false) }

    if (diagnostics) DiagnosticsDialog(viewModel) { diagnostics = false }

    BackHandler(enabled = currentScreen != AppScreen.MAIN) {
        currentScreen = when (currentScreen) {
            AppScreen.SPLIT_TUNNELING -> AppScreen.SETTINGS
            AppScreen.GEO_ROUTING -> AppScreen.SETTINGS
            AppScreen.SETTINGS -> AppScreen.MAIN
            AppScreen.MAIN -> AppScreen.MAIN
        }
    }

    when (currentScreen) {
        AppScreen.MAIN -> DashboardScreen(
            viewModel = viewModel,
            onDiagnostics = { diagnostics = true },
            onNavigateToSettings = {
                advanced = false
                currentScreen = AppScreen.SETTINGS
            }
        )
        AppScreen.SETTINGS -> SettingsScreen(
            viewModel = viewModel,
            advanced = advanced,
            onSectionChange = { advanced = it },
            onDiagnostics = { diagnostics = true },
            onNavigateToSplitTunneling = { currentScreen = AppScreen.SPLIT_TUNNELING },
            onNavigateToGeoRouting = { currentScreen = AppScreen.GEO_ROUTING },
            onBack = { currentScreen = AppScreen.MAIN }
        )
        AppScreen.SPLIT_TUNNELING -> SplitTunnelingScreen(
            viewModel = viewModel,
            onBack = { currentScreen = AppScreen.SETTINGS }
        )
        AppScreen.GEO_ROUTING -> GeoRoutingScreen(
            viewModel = viewModel,
            onBack = { currentScreen = AppScreen.SETTINGS }
        )
    }
}
