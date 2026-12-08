package com.agyremote.app.core.update

import android.content.Context
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest

class UpdateManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @OptIn(ExperimentalSerializationApi::class)
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
        isLenient = true
    }

    @Test
    fun `compareSemVer handles leading v, multi-digit minor versions, and equality`() {
        assertTrue(UpdateManager.compareSemVer("v0.2.0", "0.1.0") > 0)
        assertTrue(UpdateManager.compareSemVer("0.1.0", "v0.2.0") < 0)
        assertTrue(UpdateManager.compareSemVer("0.10.0", "0.2.0") > 0)
        assertTrue(UpdateManager.compareSemVer("v0.10.0", "v0.2.9") > 0)
        assertEquals(0, UpdateManager.compareSemVer("0.1.0", "0.1.0"))
        assertEquals(0, UpdateManager.compareSemVer("v0.1.0", "0.1.0"))
        assertEquals(0, UpdateManager.compareSemVer("V1.2", "1.2.0"))
    }

    @Test
    fun `compareSemVer handles pre-release and build metadata per SemVer 2_0_0`() {
        assertTrue(UpdateManager.compareSemVer("1.0.0", "1.0.0-rc.1") > 0)
        assertTrue(UpdateManager.compareSemVer("1.0.0-rc.1", "1.0.0") < 0)
        assertTrue(UpdateManager.compareSemVer("1.0.0-rc.1", "1.0.0-beta.2") > 0)
        assertTrue(UpdateManager.compareSemVer("1.0.0-beta.10", "1.0.0-beta.2") > 0)
        assertEquals(0, UpdateManager.compareSemVer("1.0.0+build.12", "v1.0.0+build.99"))
    }

    @Test
    fun `parseSha256Sums parses standard, binary-asterisk, and prefixed filenames`() {
        val hashA = "a".repeat(64)
        val hashB = "B".repeat(64)
        val content = """
            # Release checksums
            $hashA  antigravity-remote-v0.2.0-release.apk
            $hashB *./dist/app-release.apk
            not-a-valid-hash  broken.apk
        """.trimIndent()

        assertEquals(
            hashA,
            UpdateManager.parseSha256Sums(content, "antigravity-remote-v0.2.0-release.apk")
        )
        assertEquals(
            hashB.lowercase(),
            UpdateManager.parseSha256Sums(content, "app-release.apk")
        )
        assertNull(UpdateManager.parseSha256Sums(content, "missing.apk"))
        assertNull(UpdateManager.parseSha256Sums(content, "broken.apk"))
    }

    @Test
    fun `selectApkAsset prefers release apk and falls back to any apk`() {
        val debugApk = GitHubAssetDto(
            name = "app-debug.apk",
            browserDownloadUrl = "https://github.com/org/repo/releases/download/v0.2.0/app-debug.apk",
            size = 10_000L
        )
        val releaseApk = GitHubAssetDto(
            name = "AntigravityRemote-v0.2.0-release.apk",
            browserDownloadUrl = "https://github.com/org/repo/releases/download/v0.2.0/AntigravityRemote-v0.2.0-release.apk",
            size = 20_000L
        )
        val checksums = GitHubAssetDto(
            name = "sha256sums.txt",
            browserDownloadUrl = "https://github.com/org/repo/releases/download/v0.2.0/sha256sums.txt",
            size = 128L
        )

        val preferred = UpdateManager.selectApkAsset(listOf(checksums, debugApk, releaseApk))
        assertEquals(releaseApk.name, preferred?.name)

        val fallback = UpdateManager.selectApkAsset(listOf(checksums, debugApk))
        assertEquals(debugApk.name, fallback?.name)

        assertNull(UpdateManager.selectApkAsset(listOf(checksums)))
        assertEquals(checksums.name, UpdateManager.selectChecksumAsset(listOf(releaseApk, checksums))?.name)
    }

    @Test
    fun `checkForUpdate parses GitHub latest release and detects newer version`() = runTest {
        val releaseJson = """
            {
              "tag_name": "v0.2.0",
              "name": "Antigravity Remote v0.2.0",
              "body": "- 新增应用内 OTA 更新\n- 修复若干体验问题",
              "html_url": "https://github.com/shang818159/antigravity-remote/releases/tag/v0.2.0",
              "assets": [
                {
                  "name": "antigravity-remote-v0.2.0-release.apk",
                  "browser_download_url": "https://github.com/shang818159/antigravity-remote/releases/download/v0.2.0/antigravity-remote-v0.2.0-release.apk",
                  "size": 12345678
                },
                {
                  "name": "sha256sums.txt",
                  "browser_download_url": "https://github.com/shang818159/antigravity-remote/releases/download/v0.2.0/sha256sums.txt",
                  "size": 110
                }
              ]
            }
        """.trimIndent()

        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(releaseJson.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val manager = createManager(client)

        val newerResult = manager.checkForUpdate(currentVersion = "0.1.0")
        assertTrue(newerResult is UpdateCheckResult.UpdateAvailable)
        val release = (newerResult as UpdateCheckResult.UpdateAvailable).release
        assertEquals("0.2.0", release.version)
        assertEquals("antigravity-remote-v0.2.0-release.apk", release.apkAssetName)
        assertTrue(release.sha256AssetUrl?.endsWith("sha256sums.txt") == true)

        val upToDateResult = manager.checkForUpdate(currentVersion = "0.2.0")
        assertTrue(upToDateResult is UpdateCheckResult.UpToDate)
    }

    @Test
    fun `downloadAndVerify succeeds on matching sha256 and cleans stale cached apks`() = runTest {
        val apkBytes = "fake-signed-apk-binary-payload-v0.2.0".toByteArray(Charsets.UTF_8)
        val expectedHash = sha256Hex(apkBytes)
        val sumsText = "$expectedHash  antigravity-remote-v0.2.0-release.apk\n"

        val cacheDir = tempFolder.newFolder("cache-pass")
        val staleFile = File(File(cacheDir, "updates").apply { mkdirs() }, "old-v0.1.0.apk")
        staleFile.writeText("stale")

        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                val body = if (url.endsWith(".apk")) {
                    apkBytes.toResponseBody("application/vnd.android.package-archive".toMediaType())
                } else {
                    sumsText.toResponseBody("text/plain".toMediaType())
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body)
                    .build()
            }
            .build()

        val manager = createManager(client, cacheDir)
        val release = ReleaseInfo(
            tagName = "v0.2.0",
            version = "0.2.0",
            title = "v0.2.0",
            releaseNotes = "notes",
            htmlUrl = "https://github.com/shang818159/antigravity-remote/releases/tag/v0.2.0",
            apkAssetName = "antigravity-remote-v0.2.0-release.apk",
            apkDownloadUrl = "https://example.test/antigravity-remote-v0.2.0-release.apk",
            apkSizeBytes = apkBytes.size.toLong(),
            sha256AssetUrl = "https://example.test/sha256sums.txt"
        )

        var lastProgress: DownloadProgress? = null
        val result = manager.downloadAndVerify(release, onProgress = { lastProgress = it })

        assertTrue(result.isSuccess)
        val downloaded = result.getOrThrow()
        assertTrue(downloaded.isFile)
        assertEquals(apkBytes.size.toLong(), downloaded.length())
        assertFalse(staleFile.exists())
        assertEquals(1f, lastProgress?.fraction ?: 0f, 0.001f)
    }

    @Test
    fun `downloadAndVerify fails and removes temp file on sha256 mismatch`() = runTest {
        val apkBytes = "tampered-apk-payload".toByteArray(Charsets.UTF_8)
        val wrongHash = "0".repeat(64)
        val sumsText = "$wrongHash  app-release.apk\n"
        val cacheDir = tempFolder.newFolder("cache-fail")

        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                val body = if (url.endsWith(".apk")) {
                    apkBytes.toResponseBody("application/vnd.android.package-archive".toMediaType())
                } else {
                    sumsText.toResponseBody("text/plain".toMediaType())
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body)
                    .build()
            }
            .build()

        val manager = createManager(client, cacheDir)
        val release = ReleaseInfo(
            tagName = "v0.2.0",
            version = "0.2.0",
            title = "v0.2.0",
            releaseNotes = "",
            htmlUrl = "https://github.com/shang818159/antigravity-remote/releases/tag/v0.2.0",
            apkAssetName = "app-release.apk",
            apkDownloadUrl = "https://example.test/app-release.apk",
            apkSizeBytes = apkBytes.size.toLong(),
            sha256AssetUrl = "https://example.test/sha256sums.txt"
        )

        val result = manager.downloadAndVerify(release)
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is SecurityException)
        val remainingFiles = File(cacheDir, "updates").listFiles().orEmpty()
        assertTrue(remainingFiles.isEmpty())
    }

    private fun createManager(
        client: OkHttpClient,
        cacheDir: File = tempFolder.newFolder()
    ): UpdateManager {
        val context = mockk<Context>(relaxed = true)
        every { context.cacheDir } returns cacheDir
        every { context.packageName } returns "com.agyremote.app"
        return UpdateManager(
            context = context,
            httpClient = client,
            json = json,
            appScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        )
    }

    private fun sha256Hex(bytes: ByteArray): String {
        return MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it) }
    }
}
