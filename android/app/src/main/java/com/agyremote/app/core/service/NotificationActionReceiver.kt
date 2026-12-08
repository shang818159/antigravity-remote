package com.agyremote.app.core.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationManagerCompat
import com.agyremote.app.data.dto.ApprovalDecision
import com.agyremote.app.data.repository.SessionRepository
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Handles inline "Allow Once" / "Deny" actions from high-priority tool approval notifications
 * by invoking REST `POST /api/v1/approvals/{approval_id}/resolve` with `scope = "once"`.
 */
@AndroidEntryPoint
class NotificationActionReceiver : BroadcastReceiver() {

    @Inject
    lateinit var sessionRepository: SessionRepository

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_RESOLVE_APPROVAL) return

        val approvalId = intent.getStringExtra(EXTRA_APPROVAL_ID)?.takeIf { it.isNotBlank() } ?: return
        val decision = intent.getStringExtra(EXTRA_DECISION)?.takeIf {
            it == ApprovalDecision.ALLOW || it == ApprovalDecision.DENY
        } ?: return
        val notificationId = intent.getIntExtra(EXTRA_NOTIFICATION_ID, -1)

        if (notificationId >= 0) {
            NotificationManagerCompat.from(context).cancel(notificationId)
        }

        val pendingResult = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                sessionRepository.resolveApprovalViaRest(
                    approvalId = approvalId,
                    decision = decision
                )
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        const val ACTION_RESOLVE_APPROVAL = "com.agyremote.app.action.RESOLVE_APPROVAL"
        const val EXTRA_APPROVAL_ID = "extra_approval_id"
        const val EXTRA_DECISION = "extra_decision"
        const val EXTRA_NOTIFICATION_ID = "extra_notification_id"

        fun createIntent(
            context: Context,
            approvalId: String,
            decision: String,
            notificationId: Int
        ): Intent = Intent(context, NotificationActionReceiver::class.java).apply {
            action = ACTION_RESOLVE_APPROVAL
            putExtra(EXTRA_APPROVAL_ID, approvalId)
            putExtra(EXTRA_DECISION, decision)
            putExtra(EXTRA_NOTIFICATION_ID, notificationId)
        }
    }
}
