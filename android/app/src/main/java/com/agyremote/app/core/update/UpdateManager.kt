package com.agyremote.app.core.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.agyremote.app.BuildConfig
import com.agyremote.app.di.ApplicationScope
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton

@Serializable
data class GitHubReleaseDto(
    @SerialName("tag_name") val tagName: String = "",
    @SerialName("name") val name: String = "",
    @SerialName("body") val body: String = "",
    @SerialName("html_url") val htmlUrl: String = "",
    @SerialName("draft") val draft: Boolean = false,
    @SerialName("prerelease") val prerelease: Boolean = false,
    @SerialName("assets") val assets: List<GitHubAssetDto> = emptyList()
)

@Serializable
data class GitHubAssetDto(
    @SerialName("name") val name: String = "",
    @SerialName("browser_download_url") val browserDownloadUrl: String = "",
    @SerialName("size") val size: Long = 0L,
    @SerialName("content_type") val contentType: String = ""
)

data class ReleaseInfo(
    val tagName: String,
    val version: String,
    val title: String,
    val releaseNotes: String,
    val htmlUrl: String,
    val apkAssetName: String,
    val apkDownloadUrl: String,
    val apkSizeBytes: Long,
    val sha256AssetUrl: String?
)

data class DownloadProgress(
    val bytesRead: Long,
    val totalBytes: Long,
    val fraction: Float
)

sealed interface UpdateCheckResult {
    data class UpdateAvailable(val release: ReleaseInfo) : UpdateCheckResult
    data class UpToDate(val currentVersion: String, val latestVersion: String?) : UpdateCheckResult
    data class Error(val message: String) : UpdateCheckResult
}

sealed interface OtaPhase {
    data object Idle : OtaPhase
    data object Checking : OtaPhase
    data class UpToDate(val latestVersion: String?) : OtaPhase
    data class Available(val release: ReleaseInfo) : OtaPhase
    data class Downloading(
        val release: ReleaseInfo,
        val progress: DownloadProgress
    ) : OtaPhase

    data class Verifying(val release: ReleaseInfo) : OtaPhase
    data class ReadyToInstall(
        val release: ReleaseInfo,
        val apkFile: File
    ) : OtaPhase

    data class Error(
        val message: String,
        val release: ReleaseInfo? = null
    ) : OtaPhase
}

data class OtaState(
    val currentVersion: String = BuildConfig.VERSION_NAME,
    val phase: OtaPhase = OtaPhase.Idle,
    val canInstallPackages: Boolean = true,
    val bannerDismissed: Boolean = false
)

@Singleton
class UpdateManager @Inject constructor(
    @ApplicationContext private val context: Context,
    @Named("publicOkHttpClient") private val httpClient: OkHttpClient,
    private val json: Json,
    @ApplicationScope private val appScope: CoroutineScope
) {
    private val launchCheckTriggered = AtomicBoolean(false)
    private var activeJob: Job? = null

    private val _state = MutableStateFlow(
        OtaState(
            currentVersion = BuildConfig.VERSION_NAME,
            phase = OtaPhase.Idle,
            canInstallPackages = canInstallPackages()
        )
    )
    val state: StateFlow<OtaState> = _state.asStateFlow()

    fun refreshInstallPermission() {
        _state.update { it.copy(canInstallPackages = canInstallPackages()) }
    }

    fun dismissBanner() {
        _state.update { it.copy(bannerDismissed = true) }
    }

    /**
     * Runs at most once per app process launch. Network or API errors are silently ignored
     * so offline / LAN-only users are never interrupted.
     */
    fun checkForUpdateSilentlyOnce() {
        if (!launchCheckTriggered.compareAndSet(false, true)) return
        appScope.launch {
            val currentPhase = _state.value.phase
            if (currentPhase is OtaPhase.Downloading || currentPhase is OtaPhase.ReadyToInstall) {
                return@launch
            }
            when (val result = checkForUpdate()) {
                is UpdateCheckResult.UpdateAvailable -> {
                    _state.update {
                        it.copy(
                            phase = OtaPhase.Available(result.release),
                            canInstallPackages = canInstallPackages(),
                            bannerDismissed = false
                        )
                    }
                }
                is UpdateCheckResult.UpToDate -> {
                    if (_state.value.phase is OtaPhase.Idle) {
                        _state.update {
                            it.copy(
                                phase = OtaPhase.UpToDate(result.latestVersion),
                                canInstallPackages = canInstallPackages()
                            )
                        }
                    }
                }
                is UpdateCheckResult.Error -> {
                    // Silent check intentionally ignores failures
                }
            }
        }
    }

    fun checkForUpdateInteractive() {
        val currentPhase = _state.value.phase
        if (currentPhase is OtaPhase.Checking || currentPhase is OtaPhase.Downloading) return
        activeJob?.cancel()
        activeJob = appScope.launch {
            _state.update {
                it.copy(
                    phase = OtaPhase.Checking,
                    canInstallPackages = canInstallPackages()
                )
            }
            when (val result = checkForUpdate()) {
                is UpdateCheckResult.UpdateAvailable -> {
                    _state.update {
                        it.copy(
                            phase = OtaPhase.Available(result.release),
                            canInstallPackages = canInstallPackages(),
                            bannerDismissed = false
                        )
                    }
                }
                is UpdateCheckResult.UpToDate -> {
                    _state.update {
                        it.copy(
                            phase = OtaPhase.UpToDate(result.latestVersion),
                            canInstallPackages = canInstallPackages()
                        )
                    }
                }
                is UpdateCheckResult.Error -> {
                    _state.update {
                        it.copy(
                            phase = OtaPhase.Error(result.message),
                            canInstallPackages = canInstallPackages()
                        )
                    }
                }
            }
        }
    }

    fun startDownload(release: ReleaseInfo) {
        val currentPhase = _state.value.phase
        if (currentPhase is OtaPhase.Downloading || currentPhase is OtaPhase.Verifying) return
        activeJob?.cancel()
        activeJob = appScope.launch {
            _state.update {
                it.copy(
                    phase = OtaPhase.Downloading(
                        release = release,
                        progress = DownloadProgress(
                            bytesRead = 0L,
                            totalBytes = release.apkSizeBytes.coerceAtLeast(0L),
                            fraction = 0f
                        )
                    ),
                    canInstallPackages = canInstallPackages()
                )
            }
            val result = downloadAndVerify(
                release = release,
                onProgress = { progress ->
                    _state.update { current ->
                        if (current.phase is OtaPhase.Downloading) {
                            current.copy(phase = OtaPhase.Downloading(release, progress))
                        } else {
                            current
                        }
                    }
                },
                onVerifying = {
                    _state.update { it.copy(phase = OtaPhase.Verifying(release)) }
                }
            )
            result.fold(
                onSuccess = { apkFile ->
                    _state.update {
                        it.copy(
                            phase = OtaPhase.ReadyToInstall(release = release, apkFile = apkFile),
                            canInstallPackages = canInstallPackages()
                        )
                    }
                },
                onFailure = { err ->
                    if (err is CancellationException) throw err
                    _state.update {
                        it.copy(
                            phase = OtaPhase.Error(
                                message = err.message ?: "下载或校验更新包失败",
                                release = release
                            ),
                            canInstallPackages = canInstallPackages()
                        )
                    }
                }
            )
        }
    }

    suspend fun checkForUpdate(
        currentVersion: String = BuildConfig.VERSION_NAME,
        githubRepo: String = BuildConfig.GITHUB_REPO
    ): UpdateCheckResult = withContext(Dispatchers.IO) {
        val url = "https://api.github.com/repos/$githubRepo/releases/latest"
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "AntigravityRemote/$currentVersion")
            .get()
            .build()

        try {
            httpClient.newCall(request).execute().use { response ->
                when (response.code) {
                    404 -> return@withContext UpdateCheckResult.UpToDate(
                        currentVersion = normalizeVersion(currentVersion),
                        latestVersion = null
                    )
                    403, 429 -> return@withContext UpdateCheckResult.Error("GitHub 请求受限，请稍后再试")
                }
                if (!response.isSuccessful) {
                    return@withContext UpdateCheckResult.Error("检查更新失败（HTTP ${response.code}）")
                }
                val body = response.body?.string().orEmpty()
                if (body.isBlank()) {
                    return@withContext UpdateCheckResult.Error("版本响应为空")
                }

                val dto = json.decodeFromString(GitHubReleaseDto.serializer(), body)
                if (dto.tagName.isBlank()) {
                    return@withContext UpdateCheckResult.Error("未解析到有效版本号")
                }

                val remoteVersion = normalizeVersion(dto.tagName)
                if (compareSemVer(dto.tagName, currentVersion) <= 0) {
                    return@withContext UpdateCheckResult.UpToDate(
                        currentVersion = normalizeVersion(currentVersion),
                        latestVersion = remoteVersion
                    )
                }

                val apkAsset = selectApkAsset(dto.assets)
                    ?: return@withContext UpdateCheckResult.Error("发现新版本 v$remoteVersion，但尚未上传 APK 安装包")

                val checksumAsset = selectChecksumAsset(dto.assets)
                val releaseInfo = ReleaseInfo(
                    tagName = dto.tagName.trim(),
                    version = remoteVersion,
                    title = dto.name.ifBlank { dto.tagName.trim() },
                    releaseNotes = dto.body.trim(),
                    htmlUrl = dto.htmlUrl.trim(),
                    apkAssetName = apkAsset.name.trim(),
                    apkDownloadUrl = apkAsset.browserDownloadUrl.trim(),
                    apkSizeBytes = apkAsset.size,
                    sha256AssetUrl = checksumAsset?.browserDownloadUrl?.trim()?.takeIf { it.isNotBlank() }
                )
                UpdateCheckResult.UpdateAvailable(releaseInfo)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (ioe: IOException) {
            UpdateCheckResult.Error("网络不可用，无法连接 GitHub：${ioe.localizedMessage ?: "连接失败"}")
        } catch (e: Exception) {
            UpdateCheckResult.Error("检查更新异常：${e.localizedMessage ?: e.javaClass.simpleName}")
        }
    }

    suspend fun downloadAndVerify(
        release: ReleaseInfo,
        onProgress: (DownloadProgress) -> Unit = {},
        onVerifying: () -> Unit = {}
    ): Result<File> = withContext(Dispatchers.IO) {
        val updatesDir = File(context.cacheDir, UPDATES_DIR_NAME).apply { mkdirs() }
        // Clean previously cached APKs and partial downloads before writing a new one
        updatesDir.listFiles()?.forEach { existing ->
            if (existing.isFile) {
                existing.delete()
            }
        }

        val safeFileName = File(release.apkAssetName).name
            .ifBlank { "antigravity-remote-${release.version}.apk" }
        val tempFile = File(updatesDir, "$safeFileName.tmp")
        val targetFile = File(updatesDir, safeFileName)

        try {
            val request = Request.Builder()
                .url(release.apkDownloadUrl)
                .header("User-Agent", "AntigravityRemote/${BuildConfig.VERSION_NAME}")
                .get()
                .build()

            val digest = MessageDigest.getInstance("SHA-256")

            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return@withContext Result.failure(
                        IOException("下载安装包失败（HTTP ${response.code}）")
                    )
                }
                val body = response.body
                    ?: return@withContext Result.failure(IOException("安装包响应为空"))

                val totalBytes = body.contentLength().takeIf { it > 0L }
                    ?: release.apkSizeBytes.coerceAtLeast(0L)

                var bytesReadTotal = 0L
                var lastReportedBytes = 0L
                val buffer = ByteArray(16 * 1024)

                body.byteStream().use { input ->
                    FileOutputStream(tempFile).use { output ->
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            if (read == 0) continue
                            output.write(buffer, 0, read)
                            digest.update(buffer, 0, read)
                            bytesReadTotal += read

                            if (bytesReadTotal - lastReportedBytes >= PROGRESS_REPORT_STEP_BYTES) {
                                lastReportedBytes = bytesReadTotal
                                val fraction = if (totalBytes > 0L) {
                                    (bytesReadTotal.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                                } else {
                                    0f
                                }
                                onProgress(DownloadProgress(bytesReadTotal, totalBytes, fraction))
                            }
                        }
                        output.flush()
                    }
                }

                if (bytesReadTotal <= 0L) {
                    tempFile.delete()
                    return@withContext Result.failure(IOException("下载的安装包为空"))
                }

                onProgress(
                    DownloadProgress(
                        bytesRead = bytesReadTotal,
                        totalBytes = totalBytes.coerceAtLeast(bytesReadTotal),
                        fraction = 1f
                    )
                )
            }

            if (!release.sha256AssetUrl.isNullOrBlank()) {
                onVerifying()
                val actualSha256 = bytesToHex(digest.digest())
                val sumsContent = fetchText(release.sha256AssetUrl)
                    ?: run {
                        tempFile.delete()
                        return@withContext Result.failure(IOException("无法下载 SHA-256 校验文件"))
                    }
                val expectedSha256 = parseSha256Sums(sumsContent, safeFileName)
                    ?: run {
                        tempFile.delete()
                        return@withContext Result.failure(
                            SecurityException("校验文件中未找到 $safeFileName 对应的 SHA-256 摘要")
                        )
                    }
                if (!expectedSha256.equals(actualSha256, ignoreCase = true)) {
                    tempFile.delete()
                    return@withContext Result.failure(
                        SecurityException("安装包 SHA-256 校验不匹配，已拦截安装")
                    )
                }
            }

            if (targetFile.exists()) {
                targetFile.delete()
            }
            if (!tempFile.renameTo(targetFile)) {
                tempFile.copyTo(targetFile, overwrite = true)
                tempFile.delete()
            }

            Result.success(targetFile)
        } catch (ce: CancellationException) {
            tempFile.delete()
            throw ce
        } catch (e: Exception) {
            tempFile.delete()
            Result.failure(e)
        }
    }

    private fun fetchText(url: String): String? {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "AntigravityRemote/${BuildConfig.VERSION_NAME}")
            .get()
            .build()
        httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            return response.body?.string()
        }
    }

    fun canInstallPackages(): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
            context.packageManager.canRequestPackageInstalls()
    }

    fun buildUnknownSourcesSettingsIntent(): Intent {
        return Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
            data = Uri.parse("package:${context.packageName}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    fun buildInstallIntent(apkFile: File): Intent {
        val apkUri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(apkUri, APK_MIME_TYPE)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    companion object {
        private const val UPDATES_DIR_NAME = "updates"
        private const val APK_MIME_TYPE = "application/vnd.android.package-archive"
        private const val PROGRESS_REPORT_STEP_BYTES = 64L * 1024L

        private val SHA256_LINE_REGEX = Regex("""^([0-9a-fA-F]{64})\s+\*?(.+)$""")

        fun normalizeVersion(raw: String): String {
            return raw.trim().removePrefix("v").removePrefix("V")
        }

        /**
         * SemVer 2.0.0 comparator handling leading `v`/`V`, build metadata (`+...`),
         * multi-digit numeric segments (`0.10.0` > `0.2.0`), and pre-release tags
         * (`1.0.0` > `1.0.0-rc.1` > `1.0.0-beta.2` > `1.0.0-beta.1`).
         *
         * Returns > 0 if [remote] is newer than [current], 0 if equal, < 0 if older.
         */
        fun compareSemVer(remote: String, current: String): Int {
            val a = parseSemVer(remote)
            val b = parseSemVer(current)

            val maxLen = maxOf(a.core.size, b.core.size)
            for (i in 0 until maxLen) {
                val ai = a.core.getOrElse(i) { 0L }
                val bi = b.core.getOrElse(i) { 0L }
                if (ai != bi) return ai.compareTo(bi)
            }

            // Equal core versions: stable release takes precedence over pre-release
            val aPre = a.preRelease
            val bPre = b.preRelease
            if (aPre.isEmpty() && bPre.isEmpty()) return 0
            if (aPre.isEmpty()) return 1
            if (bPre.isEmpty()) return -1

            val preMax = maxOf(aPre.size, bPre.size)
            for (i in 0 until preMax) {
                if (i >= aPre.size) return -1
                if (i >= bPre.size) return 1
                val partA = aPre[i]
                val partB = bPre[i]
                val numA = partA.toLongOrNull()
                val numB = partB.toLongOrNull()
                val cmp = when {
                    numA != null && numB != null -> numA.compareTo(numB)
                    numA != null && numB == null -> -1 // Numeric < non-numeric per SemVer 2.0.0
                    numA == null && numB != null -> 1
                    else -> partA.compareTo(partB)
                }
                if (cmp != 0) return cmp
            }
            return 0
        }

        /**
         * Selects the best APK asset from a GitHub Release:
         * prefers `*release*.apk` (case-insensitive), falling back to any `*.apk`.
         */
        fun selectApkAsset(assets: List<GitHubAssetDto>): GitHubAssetDto? {
            val apkAssets = assets.filter {
                it.name.endsWith(".apk", ignoreCase = true) && it.browserDownloadUrl.isNotBlank()
            }
            if (apkAssets.isEmpty()) return null
            return apkAssets.firstOrNull {
                it.name.contains("release", ignoreCase = true)
            } ?: apkAssets.first()
        }

        /**
         * Selects the optional `sha256sums.txt` checksum asset if published alongside the APK.
         */
        fun selectChecksumAsset(assets: List<GitHubAssetDto>): GitHubAssetDto? {
            return assets.firstOrNull {
                it.browserDownloadUrl.isNotBlank() &&
                    it.name.equals("sha256sums.txt", ignoreCase = true)
            } ?: assets.firstOrNull {
                val lower = it.name.lowercase(Locale.ROOT)
                it.browserDownloadUrl.isNotBlank() &&
                    lower.contains("sha256") &&
                    lower.endsWith(".txt")
            }
        }

        /**
         * Parses standard `sha256sum` output (`<64-hex>  <filename>` or `<64-hex> *<filename>`)
         * and returns the lowercase 64-char SHA-256 hex for [targetFileName], or null if absent.
         */
        fun parseSha256Sums(content: String, targetFileName: String): String? {
            val expectedBase = extractBaseName(targetFileName)
            if (expectedBase.isBlank()) return null

            content.lineSequence().forEach { rawLine ->
                val line = rawLine.trim()
                if (line.isEmpty() || line.startsWith("#")) return@forEach
                val match = SHA256_LINE_REGEX.matchEntire(line) ?: return@forEach
                val hash = match.groupValues[1].lowercase(Locale.ROOT)
                val entryName = extractBaseName(match.groupValues[2].trim())
                if (entryName.equals(expectedBase, ignoreCase = true)) {
                    return hash
                }
            }
            return null
        }

        fun formatBytesMb(bytes: Long): String {
            if (bytes <= 0L) return "0.0 MB"
            return String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
        }

        private fun extractBaseName(path: String): String {
            val trimmed = path.trim().removePrefix("*").trim()
            val lastSlash = maxOf(trimmed.lastIndexOf('/'), trimmed.lastIndexOf('\\'))
            return if (lastSlash >= 0) trimmed.substring(lastSlash + 1) else trimmed
        }

        private fun parseSemVer(raw: String): ParsedSemVer {
            val cleaned = normalizeVersion(raw).substringBefore('+')
            val dashIndex = cleaned.indexOf('-')
            val coreStr = if (dashIndex >= 0) cleaned.substring(0, dashIndex) else cleaned
            val preStr = if (dashIndex >= 0) cleaned.substring(dashIndex + 1) else ""

            val core = coreStr
                .split('.')
                .map { segment ->
                    val digits = segment.takeWhile { it.isDigit() }
                    digits.toLongOrNull() ?: 0L
                }
                .ifEmpty { listOf(0L) }

            val preRelease = if (preStr.isBlank()) {
                emptyList()
            } else {
                preStr.split('.').filter { it.isNotEmpty() }
            }

            return ParsedSemVer(core = core, preRelease = preRelease)
        }

        private fun bytesToHex(bytes: ByteArray): String {
            val sb = StringBuilder(bytes.size * 2)
            for (b in bytes) {
                sb.append(String.format(Locale.ROOT, "%02x", b))
            }
            return sb.toString()
        }

        private data class ParsedSemVer(
            val core: List<Long>,
            val preRelease: List<String>
        )
    }
}
