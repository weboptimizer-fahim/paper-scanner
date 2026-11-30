package com.paperscanner.app

import android.graphics.Color as AndroidColor
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.paperscanner.app.data.ScanRepository
import com.paperscanner.app.ui.HomeScreen
import com.paperscanner.app.ui.ScannerScreen
import com.paperscanner.app.ui.ViewScreen
import com.paperscanner.app.ui.theme.PaperScannerTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Always use light status & navigation bars regardless of system dark mode
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(AndroidColor.WHITE, AndroidColor.WHITE),
            navigationBarStyle = SystemBarStyle.light(AndroidColor.WHITE, AndroidColor.WHITE)
        )
        setContent {
            PaperScannerTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    PaperScannerNavHost()
                }
            }
        }
    }
}

@Composable
fun PaperScannerNavHost() {
    val navController = rememberNavController()
    val context = LocalContext.current
    val repository = remember(context) { ScanRepository(context.applicationContext) }

    NavHost(
        navController = navController,
        startDestination = "home"
    ) {
        composable("home") {
            HomeScreen(
                repository = repository,
                onStartScan = { navController.navigate("scanner") },
                onOpenScan = { serialNumber ->
                    navController.navigate("view/${Uri.encode(serialNumber)}")
                }
            )
        }

        composable("scanner") {
            ScannerScreen(
                repository = repository,
                onBack = { navController.popBackStack() },
                onScanSaved = {
                    navController.popBackStack("home", inclusive = false)
                }
            )
        }

        composable(
            route = "view/{serialNumber}",
            arguments = listOf(navArgument("serialNumber") { type = NavType.StringType })
        ) { backStackEntry ->
            val encoded = backStackEntry.arguments?.getString("serialNumber").orEmpty()
            val serialNumber = Uri.decode(encoded)
            ViewScreen(
                serialNumber = serialNumber,
                repository = repository,
                onBack = { navController.popBackStack() }
            )
        }
    }
}
