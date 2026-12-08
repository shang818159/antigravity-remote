package com.agyremote.app.ui.main

import android.content.Intent
import androidx.lifecycle.ViewModel
import com.agyremote.app.core.update.OtaState
import com.agyremote.app.core.update.ReleaseInfo
import com.agyremote.app.core.update.UpdateManager
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import javax.inject.Inject

@HiltViewModel
class MainUpdateViewModel @Inject constructor(
    private val updateManager: UpdateManager
) : ViewModel() {

    val otaState: StateFlow<OtaState> = updateManager.state

    init {
        updateManager.checkForUpdateSilentlyOnce()
    }

    fun startDownload(release: ReleaseInfo) {
        updateManager.startDownload(release)
    }

    fun dismissBanner() {
        updateManager.dismissBanner()
    }

    fun refreshInstallPermission() {
        updateManager.refreshInstallPermission()
    }

    fun buildInstallIntent(apkFile: File): Intent =
        updateManager.buildInstallIntent(apkFile)

    fun buildUnknownSourcesSettingsIntent(): Intent =
        updateManager.buildUnknownSourcesSettingsIntent()
}
