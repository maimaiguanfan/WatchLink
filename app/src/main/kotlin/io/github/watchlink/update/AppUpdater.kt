package io.github.watchlink.update

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import io.github.watchlink.BuildConfig
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * On-demand GitHub Releases update checker, China-mainland CDN downloader,
 * cryptographic package/signature verifier, and system APK installer launcher.
 * Runs strictly on user action in the UI process (zero background services or auto-start).
 */
internal object AppUpdater {
    private const val UPDATES_SUBDIR = "updates"
    private const val MAX_METADATA_BYTES = 262_144
    private const val MAX_SHA256_BYTES = 16_384
    private const val MAX_REDIRECTS = 5
    private const val PROGRESS_INTERVAL_MS = 120L
    private const val APK_MIME = "application/vnd.android.package-archive"

    sealed interface CheckOutcome {
        data class UpdateAvailable(val release: ReleaseUpdateModel.ReleaseInfo) : CheckOutcome
        data class UpToDate(val latest: ReleaseUpdateModel.ReleaseInfo) : CheckOutcome
        data class Failed(val message: String) : CheckOutcome
    }

    sealed interface InstallOutcome {
        data object Launched : InstallOutcome
        data object NeedsUnknownSourcesPermission : InstallOutcome
        data class Failed(val message: String) : InstallOutcome
    }

    suspend fun checkLatestRelease(currentVersion: String = BuildConfig.VERSION_NAME): CheckOutcome {
        val endpoints = ReleaseUpdateModel.buildMetadataEndpoints()
        var lastError = ""
        for (endpoint in endpoints) {
            currentCoroutineContext().ensureActive()
            try {
                val accept = if (endpoint.format() == ReleaseUpdateModel.MetadataFormat.GITHUB_API) {
                    "application/vnd.github+json"
                } else {
                    "application/json"
                }
                val body = fetchSmallText(endpoint.url(), accept, connectMs = 6_000, readMs = 8_000, maxBytes = MAX_METADATA_BYTES)
                    ?: continue
                val parsed = when (endpoint.format()) {
                    ReleaseUpdateModel.MetadataFormat.GITHUB_API ->
                        ReleaseUpdateModel.parseGitHubApiRelease(body, endpoint.label())
                    ReleaseUpdateModel.MetadataFormat.GITHUB_WEB_JSON ->
                        ReleaseUpdateModel.parseLatestWebJson(body, endpoint.label())
                } ?: continue

                val resolved = if (endpoint.format() == ReleaseUpdateModel.MetadataFormat.GITHUB_WEB_JSON) {
                    resolveFallbackApkAsset(parsed)
                } else {
                    parsed
                }
                return if (ReleaseUpdateModel.isNewer(resolved.versionName(), currentVersion)) {
                    CheckOutcome.UpdateAvailable(resolved)
                } else {
                    CheckOutcome.UpToDate(resolved)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e.message.orEmpty()
            }
        }
        val detail = if (lastError.isNotBlank()) "（$lastError）" else ""
        return CheckOutcome.Failed("无法连接更新节点，请检查网络或前往 GitHub 手动查看$detail")
    }

    suspend fun downloadReleaseApk(
        context: Context,
        release: ReleaseUpdateModel.ReleaseInfo,
        onProgress: (downloadedBytes: Long, totalBytes: Long, mirrorLabel: String) -> Unit,
    ): File {
        val candidates = ReleaseUpdateModel.buildDownloadCandidates(release.apkUrl())
        if (candidates.isEmpty()) {
            throw IOException("当前版本未提供可信的 APK 下载地址")
        }

        val dir = File(context.cacheDir, UPDATES_SUBDIR).apply { mkdirs() }
        pruneOldFiles(dir)

        val expectedSha256 = fetchExpectedSha256(release)
        val safeFileName = "WatchLink-${release.versionName().replace(Regex("[^A-Za-z0-9._-]"), "_")}.apk"
        val finalFile = File(dir, safeFileName)
        val partFile = File(dir, "$safeFileName.part")

        var lastFailure = "所有下载节点均不可用"
        for (candidate in candidates) {
            currentCoroutineContext().ensureActive()
            partFile.delete()
            var conn: HttpURLConnection? = null
            try {
                onProgress(0L, release.apkSizeBytes(), candidate.label())
                conn = openHttpsWithRedirects(
                    url = candidate.url(),
                    method = "GET",
                    accept = "*/*",
                    connectMs = 10_000,
                    readMs = 20_000,
                )
                val code = conn.responseCode
                if (code != HttpURLConnection.HTTP_OK) {
                    lastFailure = "${candidate.label()} 返回 HTTP $code"
                    continue
                }
                val contentLength = conn.contentLengthLong.takeIf { it > 0L } ?: release.apkSizeBytes()
                val digest = MessageDigest.getInstance("SHA-256")
                var downloaded = 0L
                var checkedMagic = false
                var lastEmit = 0L

                conn.inputStream.use { input ->
                    FileOutputStream(partFile).use { output ->
                        val buffer = ByteArray(32 * 1024)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val n = input.read(buffer)
                            if (n < 0) break
                            if (n == 0) continue
                            if (!checkedMagic) {
                                checkedMagic = true
                                if (n < 4 || buffer[0] != 0x50.toByte() || buffer[1] != 0x4B.toByte()
                                    || buffer[2] != 0x03.toByte() || buffer[3] != 0x04.toByte()
                                ) {
                                    throw IOException("节点返回非 APK 文件")
                                }
                            }
                            output.write(buffer, 0, n)
                            digest.update(buffer, 0, n)
                            downloaded += n
                            val now = SystemClock.elapsedRealtime()
                            if (now - lastEmit >= PROGRESS_INTERVAL_MS) {
                                lastEmit = now
                                onProgress(downloaded, contentLength, candidate.label())
                            }
                        }
                        output.flush()
                    }
                }

                if (downloaded <= 0L) {
                    throw IOException("下载内容为空")
                }
                if (conn.contentLengthLong > 0L && downloaded != conn.contentLengthLong) {
                    throw IOException("文件下载不完整")
                }
                if (expectedSha256 != null) {
                    val actualSha256 = toHexLower(digest.digest())
                    if (!actualSha256.equals(expectedSha256, ignoreCase = true)) {
                        throw IOException("SHA-256 校验未通过")
                    }
                }
                verifyDownloadedApkSignature(context, partFile)

                onProgress(downloaded, downloaded, candidate.label())
                if (finalFile.exists()) finalFile.delete()
                if (!partFile.renameTo(finalFile)) {
                    partFile.copyTo(finalFile, overwrite = true)
                    partFile.delete()
                }
                return finalFile
            } catch (e: CancellationException) {
                partFile.delete()
                throw e
            } catch (e: Exception) {
                partFile.delete()
                lastFailure = "${candidate.label()}：${e.message ?: "下载失败"}"
            } finally {
                try { conn?.disconnect() } catch (_: Exception) {}
            }
        }
        throw IOException("下载失败（$lastFailure）")
    }

    fun installApk(activity: Activity, apkFile: File): InstallOutcome {
        if (!apkFile.isFile || apkFile.length() <= 0L) {
            return InstallOutcome.Failed("安装包文件不存在，请重新下载。")
        }
        if (!activity.packageManager.canRequestPackageInstalls()) {
            val settingsIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                "package:${activity.packageName}".toUri(),
            )
            return try {
                activity.startActivity(settingsIntent)
                InstallOutcome.NeedsUnknownSourcesPermission
            } catch (_: ActivityNotFoundException) {
                InstallOutcome.Failed("无法打开「安装未知应用」设置，请手动授权后重试。")
            } catch (_: SecurityException) {
                InstallOutcome.Failed("无法打开「安装未知应用」设置，请手动授权后重试。")
            }
        }
        return try {
            val uri = FileProvider.getUriForFile(
                activity,
                "${BuildConfig.APPLICATION_ID}.diagnostics.files",
                apkFile,
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, APK_MIME)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            activity.startActivity(intent)
            InstallOutcome.Launched
        } catch (_: ActivityNotFoundException) {
            InstallOutcome.Failed("未找到系统应用安装器。")
        } catch (e: Exception) {
            InstallOutcome.Failed("无法调起系统安装器（${e.message ?: "未知错误"}）。")
        }
    }

    private suspend fun resolveFallbackApkAsset(
        base: ReleaseUpdateModel.ReleaseInfo,
    ): ReleaseUpdateModel.ReleaseInfo {
        val names = ReleaseUpdateModel.fallbackApkNamesForTag(base.tagName(), base.versionName())
        for (name in names) {
            val rawUrl = ReleaseUpdateModel.buildRawReleaseAssetUrl(base.tagName(), name)
            if (rawUrl.isEmpty()) continue
            val candidates = ReleaseUpdateModel.buildDownloadCandidates(rawUrl).take(2)
            for (candidate in candidates) {
                currentCoroutineContext().ensureActive()
                var conn: HttpURLConnection? = null
                try {
                    conn = openHttpsWithRedirects(candidate.url(), "HEAD", "*/*", connectMs = 4_000, readMs = 5_000)
                    if (conn.responseCode == HttpURLConnection.HTTP_OK) {
                        val size = conn.contentLengthLong
                        return base.withApkAsset(name, rawUrl, size)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Try next candidate
                } finally {
                    try { conn?.disconnect() } catch (_: Exception) {}
                }
            }
        }
        return base
    }

    private suspend fun fetchExpectedSha256(release: ReleaseUpdateModel.ReleaseInfo): String? {
        val shaUrl = release.sha256Url()
        if (shaUrl.isNullOrEmpty() || release.apkName().isNullOrEmpty()) return null
        val candidates = ReleaseUpdateModel.buildDownloadCandidates(shaUrl).take(3)
        for (candidate in candidates) {
            currentCoroutineContext().ensureActive()
            try {
                val text = fetchSmallText(candidate.url(), "text/plain", connectMs = 4_000, readMs = 5_000, maxBytes = MAX_SHA256_BYTES)
                    ?: continue
                val parsed = ReleaseUpdateModel.parseSha256ForFile(text, release.apkName())
                if (parsed != null) return parsed
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Best-effort checksum lookup; APK signing-cert check still enforces authenticity.
            }
        }
        return null
    }

    private suspend fun fetchSmallText(
        url: String,
        accept: String,
        connectMs: Int,
        readMs: Int,
        maxBytes: Int,
    ): String? {
        var conn: HttpURLConnection? = null
        try {
            conn = openHttpsWithRedirects(url, "GET", accept, connectMs, readMs)
            if (conn.responseCode != HttpURLConnection.HTTP_OK) return null
            val out = ByteArrayOutputStream()
            conn.inputStream.use { input ->
                val buf = ByteArray(8 * 1024)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = input.read(buf)
                    if (n < 0) break
                    if (out.size() + n > maxBytes) {
                        throw IOException("响应体积超限")
                    }
                    out.write(buf, 0, n)
                }
            }
            return out.toString(StandardCharsets.UTF_8.name())
        } finally {
            try { conn?.disconnect() } catch (_: Exception) {}
        }
    }

    private fun openHttpsWithRedirects(
        url: String,
        method: String,
        accept: String,
        connectMs: Int,
        readMs: Int,
    ): HttpURLConnection {
        var currentUrl = url
        repeat(MAX_REDIRECTS + 1) {
            if (!currentUrl.startsWith("https://", ignoreCase = true)) {
                throw IOException("仅允许 HTTPS 连接")
            }
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = connectMs
                readTimeout = readMs
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "WatchLink/${BuildConfig.VERSION_NAME}")
                setRequestProperty("Accept", accept)
            }
            val code = conn.responseCode
            if (code == HttpURLConnection.HTTP_MOVED_PERM
                || code == HttpURLConnection.HTTP_MOVED_TEMP
                || code == HttpURLConnection.HTTP_SEE_OTHER
                || code == 307
                || code == 308
            ) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank()) {
                    throw IOException("重定向目标为空")
                }
                currentUrl = URL(URL(currentUrl), location).toString()
            } else {
                return conn
            }
        }
        throw IOException("重定向次数过多")
    }

    private fun verifyDownloadedApkSignature(context: Context, apkFile: File) {
        val pm = context.packageManager
        val archiveInfo = readPackageArchiveInfo(pm, apkFile.absolutePath)
            ?: throw IOException("安装包解析失败或已损坏")
        if (archiveInfo.packageName != BuildConfig.APPLICATION_ID) {
            throw IOException("安装包包名不匹配")
        }
        val installedInfo = readInstalledPackageInfo(pm, context.packageName)
            ?: throw IOException("无法读取当前应用签名")
        val installedDigests = extractSigningDigests(installedInfo)
        val archiveDigests = extractSigningDigests(archiveInfo)
        if (installedDigests.isEmpty() || archiveDigests.isEmpty() || installedDigests != archiveDigests) {
            throw IOException("安装包签名与当前版本不一致")
        }
    }

    @Suppress("DEPRECATION")
    private fun readPackageArchiveInfo(pm: PackageManager, path: String): PackageInfo? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageArchiveInfo(path, PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()))
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pm.getPackageArchiveInfo(path, PackageManager.GET_SIGNING_CERTIFICATES)
        } else {
            pm.getPackageArchiveInfo(path, PackageManager.GET_SIGNATURES)
        }
    }

    @Suppress("DEPRECATION")
    private fun readInstalledPackageInfo(pm: PackageManager, pkg: String): PackageInfo? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()))
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES)
            } else {
                pm.getPackageInfo(pkg, PackageManager.GET_SIGNATURES)
            }
        } catch (_: Exception) {
            null
        }
    }

    @Suppress("DEPRECATION")
    private fun extractSigningDigests(info: PackageInfo): Set<String> {
        val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signing = info.signingInfo ?: return emptySet()
            if (signing.hasMultipleSigners()) signing.apkContentsSigners else signing.signingCertificateHistory
        } else {
            info.signatures
        } ?: return emptySet()
        return signatures.mapNotNull { sig ->
            try {
                toHexLower(MessageDigest.getInstance("SHA-256").digest(sig.toByteArray()))
            } catch (_: Exception) {
                null
            }
        }.toSet()
    }

    private fun pruneOldFiles(dir: File) {
        dir.listFiles()?.forEach { file ->
            try { file.delete() } catch (_: Exception) {}
        }
    }

    private fun toHexLower(bytes: ByteArray): String {
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            sb.append(String.format(Locale.US, "%02x", b))
        }
        return sb.toString()
    }
}
