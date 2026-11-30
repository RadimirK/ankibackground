package com.ankibackground.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.foundation.background
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.ankibackground.ui.theme.AnkiBackgroundTheme

class MainActivity : ComponentActivity() {
    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            AnkiBackgroundTheme {
                AppRoot(onFirstStudy = ::requestSessionNotifications)
            }
        }
    }

    private fun requestSessionNotifications() {
        if (Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(
                this, Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        ) return
        val preferences = getPreferences(MODE_PRIVATE)
        if (!preferences.getBoolean("askedForSessionNotifications", false)) {
            preferences.edit().putBoolean("askedForSessionNotifications", true).apply()
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}

@Composable
private fun AppRoot(onFirstStudy: () -> Unit) {
    val viewModel: AppViewModel = viewModel()
    val navController = rememberNavController()
    val forward = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 1 else -1

    NavHost(
        navController = navController,
        startDestination = "library",
        modifier = Modifier.background(MaterialTheme.colorScheme.background),
        enterTransition = {
            fadeIn(tween(160)) + slideInHorizontally(tween(200)) { width -> forward * width / 16 }
        },
        exitTransition = { fadeOut(tween(140)) },
        popEnterTransition = {
            fadeIn(tween(160)) + slideInHorizontally(tween(200)) { width -> -forward * width / 16 }
        }
    ) {
        composable("library") {
            LibraryScreen(
                viewModel = viewModel,
                onStartSession = {
                    onFirstStudy()
                    viewModel.startSession()
                    navController.navigate("session") { launchSingleTop = true }
                },
                onOpenSettings = { navController.navigate("settings") { launchSingleTop = true } },
                onOpenSessionResult = {
                    viewModel.restoreResult()
                    navController.navigate("session") { launchSingleTop = true }
                }
            )
        }
        composable("session") {
            SessionScreen(
                viewModel = viewModel,
                onBack = { navController.popBackStack() }
            )
        }
        composable("settings") {
            SettingsScreen(
                viewModel = viewModel,
                onBack = { navController.popBackStack() }
            )
        }
    }
}
