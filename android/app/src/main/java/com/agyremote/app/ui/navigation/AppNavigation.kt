package com.agyremote.app.ui.navigation

import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.agyremote.app.ui.chat.ChatScreen
import com.agyremote.app.ui.diff.DiffScreen
import com.agyremote.app.ui.main.MainShellScreen
import com.agyremote.app.ui.pairing.PairingScreen

object AppRoute {
    const val PAIRING = "pairing"
    const val MAIN = "main"
    const val CHAT = "chat/{sessionId}?workspaceId={workspaceId}"
    const val DIFF = "diff/{workspaceId}"

    fun chat(sessionId: String, workspaceId: String = ""): String =
        "chat/${Uri.encode(sessionId)}?workspaceId=${Uri.encode(workspaceId)}"

    fun diff(workspaceId: String): String =
        "diff/${Uri.encode(workspaceId)}"
}

@Composable
fun AppNavigation(
    isInitiallyPaired: Boolean,
    initialDeepLinkSessionId: String? = null
) {
    val navController = rememberNavController()
    val startDestination = if (isInitiallyPaired) AppRoute.MAIN else AppRoute.PAIRING

    LaunchedEffect(initialDeepLinkSessionId, isInitiallyPaired) {
        if (isInitiallyPaired && !initialDeepLinkSessionId.isNullOrBlank()) {
            navController.navigate(AppRoute.chat(initialDeepLinkSessionId)) {
                launchSingleTop = true
            }
        }
    }

    NavHost(
        navController = navController,
        startDestination = startDestination
    ) {
        composable(AppRoute.PAIRING) {
            PairingScreen(
                onPaired = {
                    navController.navigate(AppRoute.MAIN) {
                        popUpTo(AppRoute.PAIRING) { inclusive = true }
                    }
                }
            )
        }

        composable(AppRoute.MAIN) {
            MainShellScreen(
                onOpenSession = { sessionId, workspaceId ->
                    navController.navigate(AppRoute.chat(sessionId, workspaceId))
                },
                onOpenDiff = { workspaceId ->
                    navController.navigate(AppRoute.diff(workspaceId))
                },
                onUnpaired = {
                    navController.navigate(AppRoute.PAIRING) {
                        popUpTo(AppRoute.MAIN) { inclusive = true }
                    }
                }
            )
        }

        composable(
            route = AppRoute.CHAT,
            arguments = listOf(
                navArgument("sessionId") { type = NavType.StringType },
                navArgument("workspaceId") {
                    type = NavType.StringType
                    defaultValue = ""
                }
            )
        ) { backStackEntry ->
            val sessionId = backStackEntry.arguments?.getString("sessionId").orEmpty()
            val workspaceId = backStackEntry.arguments?.getString("workspaceId").orEmpty()
            ChatScreen(
                sessionId = sessionId,
                workspaceId = workspaceId,
                onBack = { navController.popBackStack() },
                onOpenDiff = { wsId ->
                    if (wsId.isNotBlank()) {
                        navController.navigate(AppRoute.diff(wsId))
                    }
                },
                onSwitchToSession = { newSessionId, newWsId ->
                    navController.navigate(AppRoute.chat(newSessionId, newWsId)) {
                        popUpTo(AppRoute.MAIN) { inclusive = false }
                    }
                }
            )
        }

        composable(
            route = AppRoute.DIFF,
            arguments = listOf(
                navArgument("workspaceId") { type = NavType.StringType }
            )
        ) { backStackEntry ->
            val workspaceId = backStackEntry.arguments?.getString("workspaceId").orEmpty()
            DiffScreen(
                workspaceId = workspaceId,
                onBack = { navController.popBackStack() }
            )
        }
    }
}
