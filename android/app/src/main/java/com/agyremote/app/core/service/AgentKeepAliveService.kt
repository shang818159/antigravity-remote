package com.agyremote.app.core.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.agyremote.app.AgyRemoteApp
import com.agyremote.app.MainActivity
import com.agyremote.app.R
import com.agyremote.app.core.network.StreamWsClient
import com.agyremote.app.data.dto.ApprovalDecision
import com.agyremote.app.data.repository.PendingApprovalItem
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * Android 15 (targetSdk = 35) on-demand Foreground Service using `remoteMessaging` type
 * (strictly NOT `dataSync`).
 *
 * Started ONLY while at least one session is actively running or awaiting tool approval,
 * and stopped immediately once all sessions return to idle and pending approvals reach zero.
 */
@AndroidEntryPoint
class AgentKeepAliveService : Service() {

    @Inject
    lateinit var streamWsClient: StreamWsClient

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val activeRuns = intent?.getIntExtra(EXTRA_ACTIVE_RUNS, 0) ?: 0
        val pendingApprovals = intent?.getIntExtra(EXTRA_PENDING_APPROVALS, 0) ?: 0

        // Always satisfy startForegroundService() -> startForeground() contract before stopping,
        // preventing ForegroundServiceDidNotStartInTimeException on rapid start/stop transitions.
        val notification = buildKeepAliveNotification(activeRuns, pendingApprovals)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                KEEP_ALIVE_NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING
            )
        } else {
            startForeground(KEEP_ALIVE_NOTIFICATION_ID, notification)
        }

        if (intent?.action == ACTION_STOP || (activeRuns <= 0 && pendingApprovals <= 0)) {
            isServiceRequested = false
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf(startId)
            return START_NOT_STICKY
        }

        streamWsClient.connect()
        return START_STICKY
    }

    override fun onDestroy() {
        isServiceRequested = false
        super.onDestroy()
    }

    private fun buildKeepAliveNotification(activeRuns: Int, pendingApprovals: Int): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val statusText = buildString {
            if (pendingApprovals > 0) {
                append("$pendingApprovals approval(s) waiting")
                if (activeRuns > 0) append(" · ")
            }
            if (activeRuns > 0) {
                append("$activeRuns agent run(s) active")
            }
        }.ifBlank { "Connected to Antigravity Bridge" }

        return NotificationCompat.Builder(this, AgyRemoteApp.CHANNEL_KEEP_ALIVE)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Antigravity Remote Active")
            .setContentText(statusText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openAppIntent)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
    }

    companion object {
        private const val ACTION_SYNC = "com.agyremote.app.action.KEEP_ALIVE_SYNC"
        private const val ACTION_STOP = "com.agyremote.app.action.KEEP_ALIVE_STOP"
        private const val EXTRA_ACTIVE_RUNS = "extra_active_runs"
        private const val EXTRA_PENDING_APPROVALS = "extra_pending_approvals"
        private const val KEEP_ALIVE_NOTIFICATION_ID = 1001
        private const val APPROVAL_NOTIFICATION_BASE_ID = 2000
        private const val COMPLETION_NOTIFICATION_BASE_ID = 3000

        @Volatile
        private var isServiceRequested: Boolean = false

        fun syncServiceState(
            context: Context,
            activeRunsCount: Int,
            pendingApprovalsCount: Int
        ) {
            val shouldRun = activeRunsCount > 0 || pendingApprovalsCount > 0
            if (shouldRun) {
                isServiceRequested = true
                val intent = Intent(context, AgentKeepAliveService::class.java).apply {
                    action = ACTION_SYNC
                    putExtra(EXTRA_ACTIVE_RUNS, activeRunsCount)
                    putExtra(EXTRA_PENDING_APPROVALS, pendingApprovalsCount)
                }
                runCatching {
                    ContextCompat.startForegroundService(context, intent)
                }
            } else if (isServiceRequested) {
                isServiceRequested = false
                val intent = Intent(context, AgentKeepAliveService::class.java).apply {
                    action = ACTION_STOP
                }
                // Queue ACTION_STOP behind any pending startForegroundService() intent so
                // onStartCommand() completes startForeground() before stopping cleanly.
                runCatching {
                    context.startService(intent)
                }.onFailure {
                    runCatching { context.stopService(intent) }
                }
            }
        }

        @SuppressLint("MissingPermission")
        fun showApprovalNotification(context: Context, approval: PendingApprovalItem) {
            if (!canPostNotifications(context)) return

            val notificationId = approvalNotificationId(approval.approvalId)

            val openIntent = PendingIntent.getActivity(
                context,
                notificationId,
                Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                    putExtra(MainActivity.EXTRA_OPEN_SESSION_ID, approval.sessionId)
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val allowPendingIntent = PendingIntent.getBroadcast(
                context,
                notificationId + 1,
                NotificationActionReceiver.createIntent(
                    context = context,
                    approvalId = approval.approvalId,
                    decision = ApprovalDecision.ALLOW,
                    notificationId = notificationId
                ),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val denyPendingIntent = PendingIntent.getBroadcast(
                context,
                notificationId + 2,
                NotificationActionReceiver.createIntent(
                    context = context,
                    approvalId = approval.approvalId,
                    decision = ApprovalDecision.DENY,
                    notificationId = notificationId
                ),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val body = approval.summary.ifBlank { approval.argsPreview.take(160) }
            val notification = NotificationCompat.Builder(context, AgyRemoteApp.CHANNEL_APPROVALS)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle("Approve ${approval.tool} (${approval.risk.uppercase()})")
                .setContentText(body)
                .setStyle(
                    NotificationCompat.BigTextStyle().bigText(
                        buildString {
                            append(body)
                            if (approval.argsPreview.isNotBlank() && approval.argsPreview != body) {
                                append("\n")
                                append(approval.argsPreview.take(300))
                            }
                        }
                    )
                )
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .setAutoCancel(true)
                .setContentIntent(openIntent)
                .addAction(0, "Allow Once", allowPendingIntent)
                .addAction(0, "Deny", denyPendingIntent)
                .build()

            NotificationManagerCompat.from(context).notify(notificationId, notification)
        }

        fun cancelApprovalNotification(context: Context, approvalId: String) {
            NotificationManagerCompat.from(context).cancel(approvalNotificationId(approvalId))
        }

        @SuppressLint("MissingPermission")
        fun showCompletionNotification(
            context: Context,
            sessionId: String,
            sessionTitle: String,
            status: String,
            changedFilesCount: Int
        ) {
            if (!canPostNotifications(context)) return

            val notificationId = COMPLETION_NOTIFICATION_BASE_ID + (sessionId.hashCode() and 0x0FFF)
            val openIntent = PendingIntent.getActivity(
                context,
                notificationId,
                Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                    putExtra(MainActivity.EXTRA_OPEN_SESSION_ID, sessionId)
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val detail = when (status) {
                "completed" -> if (changedFilesCount > 0) {
                    "Completed · $changedFilesCount file(s) changed"
                } else {
                    "Completed"
                }
                "cancelled" -> "Run cancelled"
                else -> "Run failed"
            }

            val notification = NotificationCompat.Builder(context, AgyRemoteApp.CHANNEL_COMPLETIONS)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(sessionTitle)
                .setContentText(detail)
                .setAutoCancel(true)
                .setContentIntent(openIntent)
                .build()

            NotificationManagerCompat.from(context).notify(notificationId, notification)
        }

        fun approvalNotificationId(approvalId: String): Int =
            APPROVAL_NOTIFICATION_BASE_ID + ((approvalId.hashCode() and 0x03FF) * 4)

        private fun canPostNotifications(context: Context): Boolean {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
            return ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        }
    }
}
