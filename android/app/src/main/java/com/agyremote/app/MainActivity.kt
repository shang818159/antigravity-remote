package com.agyremote.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.ContextCompat
import com.agyremote.app.core.storage.SecurePrefs
import com.agyremote.app.data.repository.SessionRepository
import com.agyremote.app.ui.navigation.AppNavigation
import com.agyremote.app.ui.theme.AntigravityRemoteTheme
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject
    lateinit var securePrefs: SecurePrefs

    @Inject
    lateinit var sessionRepository: SessionRepository

    private val deepLinkSessionId = mutableStateOf<String?>(null)

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* Granted or declined; in-app UI continues working either way */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        )
        requestNotificationsPermissionIfNeeded()

        deepLinkSessionId.value = intent?.getStringExtra(EXTRA_OPEN_SESSION_ID)
        val isPaired = securePrefs.isPaired()
        if (isPaired) {
            sessionRepository.ensureConnected()
        }

        setContent {
            AntigravityRemoteTheme {
                AppNavigation(
                    isInitiallyPaired = isPaired,
                    initialDeepLinkSessionId = deepLinkSessionId.value
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val targetSession = intent.getStringExtra(EXTRA_OPEN_SESSION_ID)
        if (!targetSession.isNullOrBlank()) {
            deepLinkSessionId.value = targetSession
        }
    }

    private fun requestNotificationsPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val granted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    companion object {
        const val EXTRA_OPEN_SESSION_ID = "extra_open_session_id"
    }
}
