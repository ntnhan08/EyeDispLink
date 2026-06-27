package com.eyelink.presentation

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.eyelink.features.filetransfer.FileTransferScreen
import com.eyelink.features.pairing.PairingScreen
import com.eyelink.features.settings.SettingsScreen
import com.eyelink.features.streaming.StreamingScreen
import com.eyelink.presentation.theme.EyeLinkTheme
import dagger.hilt.android.AndroidEntryPoint

sealed class NavRoute(val route: String) {
    data object Pairing : NavRoute("pairing")
    data object Streaming : NavRoute("streaming")
    data object FileTransfer : NavRoute("file_transfer")
    data object Settings : NavRoute("settings")
}

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { /* Handled per-screen */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        requestRuntimePermissions()

        setContent {
            EyeLinkTheme {
                EyeLinkApp()
            }
        }
    }

    private fun requestRuntimePermissions() {
        val needed = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                if (!hasPermission(Manifest.permission.POST_NOTIFICATIONS)) {
                    add(Manifest.permission.POST_NOTIFICATIONS)
                }
                if (!hasPermission(Manifest.permission.READ_MEDIA_IMAGES)) {
                    add(Manifest.permission.READ_MEDIA_IMAGES)
                }
                if (!hasPermission(Manifest.permission.READ_MEDIA_VIDEO)) {
                    add(Manifest.permission.READ_MEDIA_VIDEO)
                }
            } else {
                if (!hasPermission(Manifest.permission.READ_EXTERNAL_STORAGE)) {
                    add(Manifest.permission.READ_EXTERNAL_STORAGE)
                }
            }
            if (!hasPermission(Manifest.permission.CAMERA)) {
                add(Manifest.permission.CAMERA)
            }
        }

        if (needed.isNotEmpty()) {
            permissionLauncher.launch(needed.toTypedArray())
        }
    }

    private fun hasPermission(permission: String) =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EyeLinkApp() {
    val navController = rememberNavController()
    var selectedTab by remember { mutableIntStateOf(0) }

    val tabs = listOf(
        Triple("Devices", Icons.Default.PhoneAndroid, NavRoute.Pairing.route),
        Triple("Stream", Icons.Default.ScreenShare, NavRoute.Streaming.route),
        Triple("Files", Icons.Default.FolderOpen, NavRoute.FileTransfer.route),
        Triple("Settings", Icons.Default.Settings, NavRoute.Settings.route),
    )

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("EyeDispLink") },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    titleContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                ),
            )
        },
        bottomBar = {
            NavigationBar {
                tabs.forEachIndexed { index, (label, icon, route) ->
                    NavigationBarItem(
                        selected = selectedTab == index,
                        onClick = {
                            selectedTab = index
                            navController.navigate(route) {
                                popUpTo(navController.graph.startDestinationId) {
                                    saveState = true
                                }
                                launchSingleTop = true
                                restoreState = true
                            }
                        },
                        icon = { Icon(icon, contentDescription = label) },
                        label = { Text(label) },
                    )
                }
            }
        },
    ) { innerPadding ->
        EyeLinkNavHost(
            navController = navController,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        )
    }
}

@Composable
private fun EyeLinkNavHost(
    navController: NavHostController,
    modifier: Modifier = Modifier,
) {
    NavHost(
        navController = navController,
        startDestination = NavRoute.Pairing.route,
        modifier = modifier,
    ) {
        composable(NavRoute.Pairing.route) {
            PairingScreen()
        }
        composable(NavRoute.Streaming.route) {
            StreamingScreen()
        }
        composable(NavRoute.FileTransfer.route) {
            FileTransferScreen()
        }
        composable(NavRoute.Settings.route) {
            SettingsScreen()
        }
    }
}
