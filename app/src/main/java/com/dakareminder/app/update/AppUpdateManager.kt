package com.dakareminder.app.update

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.dakareminder.app.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.CacheControl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

@Serializable
internal data class UpdateManifestDto(
    @SerialName("version_name") val versionName: String = "",
    @SerialName("version_code") val versionCode: Long = 0L,
    @SerialName("apk_url") val apkUrl: String = "",
    @SerialName("sha256") val sha256: String = "",
    @SerialName("size_bytes") val sizeBytes: Long = 0L,
    @SerialName("notes") val notes: String = "",
    @SerialName("mandatory") val mandatory: Boolean = false
)

data class AppUpdateInfo(
    val versionName: String,
    val versionCode: Long,
    val apkUrl: String,
    val sha256: String,
    val sizeBytes: Long,
    val notes: String,
    val mandatory: Boolean
)

enum class UpdatePhase {
    IDLE,
    CHECKING,
    UP_TO_DATE,
    AVAILABLE,
    DOWNLOADING,
    VERIFYING,
    READY_TO_INSTALL,
    ERROR
}

data class UpdateUiState(
    val phase: UpdatePhase = UpdatePhase.IDLE,
    val availableUpdate: AppUpdateInfo? = null,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val statusMessage: String = "",
    val errorMessage: String? = null,
    val verifiedVersionCode: Long = 0L,
    val showStartupPrompt: Boolean = false
) {
    val progress: Float?
        get() = if (totalBytes > 0L) {
            (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
        } else {
            null
        }
}

class AppUpdateException(message: String) : Exception(message)

/**
 * 应用内在线更新管理器（对齐 SnapMind / 笔记 App 方案）：
 * - 拉取 HTTPS version.json 清单
 * - 流式下载 APK 并实时汇报字节进度
 * - 校验文件大小、SHA-256、包名、versionCode 递增及发布签名证书一致性
 * - 引导未知来源权限并通过 FileProvider 调起系统安装器
 */
class AppUpdateManager(
    private val appContext: Context,
    private val manifestUrl: String = BuildConfig.UPDATE_MANIFEST_URL
) {
    sealed class InstallLaunchResult {
        data object Started : InstallLaunchResult()
        data object PermissionRequired : InstallLaunchResult()
        data class Failed(val message: String) : InstallLaunchResult()
    }

    companion object {
        const val MAX_MANIFEST_BYTES = 64 * 1024L
        const val MAX_UPDATE_BYTES = 120L * 1024L * 1024L
        private val SHA256_REGEX = Regex("^[a-f0-9]{64}$")
        private val jsonParser = Json {
            ignoreUnknownKeys = true
            isLenient = true
        }

        internal fun parseManifestJson(
            jsonText: String,
            manifestUrl: String,
            currentVersionCode: Long
        ): AppUpdateInfo? {
            val dto = try {
                jsonParser.decodeFromString<UpdateManifestDto>(jsonText)
            } catch (_: Exception) {
                throw AppUpdateException("更新信息解析失败")
            }
            if (dto.versionCode <= 0L) {
                throw AppUpdateException("更新信息缺少有效版本号")
            }
            if (dto.versionCode <= currentVersionCode) {
                return null
            }
            val versionName = dto.versionName.trim()
            val sha256 = dto.sha256.trim().lowercase()
            val rawUrl = dto.apkUrl.trim()
            if (versionName.isEmpty() || !SHA256_REGEX.matches(sha256) || rawUrl.isEmpty()) {
                throw AppUpdateException("更新信息校验失败")
            }
            if (dto.sizeBytes < 0L || dto.sizeBytes > MAX_UPDATE_BYTES) {
                throw AppUpdateException("更新包体积异常")
            }
            val resolvedUri = try {
                URI(manifestUrl).resolve(rawUrl)
            } catch (_: Exception) {
                throw AppUpdateException("更新包下载地址无效")
            }
            if (!resolvedUri.scheme.equals("https", ignoreCase = true) || resolvedUri.host.isNullOrBlank()) {
                throw AppUpdateException("更新包地址必须使用 HTTPS")
            }
            return AppUpdateInfo(
                versionName = versionName,
                versionCode = dto.versionCode,
                apkUrl = resolvedUri.toString(),
                sha256 = sha256,
                sizeBytes = dto.sizeBytes,
                notes = dto.notes.trim(),
                mandatory = dto.mandatory
            )
        }

        fun formatBytes(bytes: Long): String {
            if (bytes <= 0L) return "0 MB"
            val mb = bytes / (1024.0 * 1024.0)
            return if (mb >= 1.0) {
                String.format("%.1f MB", mb)
            } else {
                String.format("%.0f KB", bytes / 1024.0)
            }
        }
    }

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val downloadMutex = Mutex()
    private val _state = MutableStateFlow(UpdateUiState())
    val state: StateFlow<UpdateUiState> = _state.asStateFlow()

    @Volatile
    private var verifiedVersionCode: Long = 0L

    fun markStartupPromptDismissed() {
        _state.update { it.copy(showStartupPrompt = false) }
    }

    fun canInstallPackages(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
            appContext.packageManager.canRequestPackageInstalls()

    fun openInstallPermissionSettings() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val intent = Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${appContext.packageName}")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        appContext.startActivity(intent)
    }

    suspend fun checkForUpdate(silent: Boolean = false) {
        val currentPhase = _state.value.phase
        if (currentPhase == UpdatePhase.CHECKING ||
            currentPhase == UpdatePhase.DOWNLOADING ||
            currentPhase == UpdatePhase.VERIFYING
        ) {
            return
        }
        val baseUri = runCatching { URI(manifestUrl) }.getOrNull()
        if (baseUri == null || !baseUri.scheme.equals("https", ignoreCase = true) || baseUri.host.isNullOrBlank()) {
            if (!silent) {
                _state.update {
                    it.copy(
                        phase = UpdatePhase.ERROR,
                        errorMessage = "更新服务地址无效",
                        statusMessage = "更新服务地址无效"
                    )
                }
            }
            return
        }

        if (!silent) {
            _state.update {
                it.copy(
                    phase = UpdatePhase.CHECKING,
                    errorMessage = null,
                    statusMessage = "正在检查更新…"
                )
            }
        }

        val currentVersionCode = installedVersionCode()
        val currentVersionName = installedVersionName()

        try {
            val update = withContext(Dispatchers.IO) {
                val request = Request.Builder()
                    .url(manifestUrl)
                    .cacheControl(CacheControl.FORCE_NETWORK)
                    .header("Accept", "application/json")
                    .header("User-Agent", "DakaReminder/${BuildConfig.VERSION_NAME} (Android)")
                    .build()

                client.newCall(request).execute().use { response ->
                    if (response.code == 404 || response.code == 503) {
                        throw AppUpdateException("更新服务暂未发布新版本")
                    }
                    if (!response.isSuccessful) {
                        throw AppUpdateException("检查更新失败（HTTP ${response.code}）")
                    }
                    val body = response.body ?: throw AppUpdateException("更新信息响应为空")
                    val contentLength = body.contentLength()
                    if (contentLength > MAX_MANIFEST_BYTES) {
                        throw AppUpdateException("更新信息响应过大")
                    }
                    val rawBytes = body.bytes()
                    if (rawBytes.size > MAX_MANIFEST_BYTES) {
                        throw AppUpdateException("更新信息响应过大")
                    }
                    parseManifestJson(
                        jsonText = rawBytes.toString(Charsets.UTF_8),
                        manifestUrl = manifestUrl,
                        currentVersionCode = currentVersionCode
                    )
                }
            }

            if (update == null) {
                if (!silent) {
                    _state.update {
                        it.copy(
                            phase = UpdatePhase.UP_TO_DATE,
                            availableUpdate = null,
                            errorMessage = null,
                            statusMessage = "已是最新版本 · v$currentVersionName (Build $currentVersionCode)"
                        )
                    }
                }
                return
            }

            val apkFile = updateApkFile(update.versionCode)
            val alreadyReady = verifiedVersionCode == update.versionCode && apkFile.isFile
            _state.update {
                it.copy(
                    phase = if (alreadyReady) UpdatePhase.READY_TO_INSTALL else UpdatePhase.AVAILABLE,
                    availableUpdate = update,
                    downloadedBytes = if (alreadyReady) update.sizeBytes else 0L,
                    totalBytes = update.sizeBytes,
                    verifiedVersionCode = if (alreadyReady) update.versionCode else 0L,
                    errorMessage = null,
                    statusMessage = if (alreadyReady) {
                        "v${update.versionName} 已下载并校验完成 · 等待安装"
                    } else {
                        "发现新版本 v${update.versionName} (Build ${update.versionCode})"
                    },
                    showStartupPrompt = if (silent) true else it.showStartupPrompt
                )
            }
        } catch (e: AppUpdateException) {
            if (!silent) {
                _state.update {
                    it.copy(
                        phase = UpdatePhase.ERROR,
                        errorMessage = e.message,
                        statusMessage = e.message ?: "检查更新失败"
                    )
                }
            }
        } catch (e: Exception) {
            if (!silent) {
                val msg = when (e) {
                    is java.net.SocketTimeoutException -> "检查更新超时，请稍后重试"
                    is javax.net.ssl.SSLException -> "更新服务器安全连接失败"
                    is java.io.IOException -> "无法连接更新服务器，请检查网络"
                    else -> "检查更新失败：${e.message ?: e.javaClass.simpleName}"
                }
                _state.update {
                    it.copy(
                        phase = UpdatePhase.ERROR,
                        errorMessage = msg,
                        statusMessage = msg
                    )
                }
            }
        }
    }

    suspend fun downloadUpdate(update: AppUpdateInfo) {
        if (!downloadMutex.tryLock()) return
        try {
            verifiedVersionCode = 0L
            _state.update {
                it.copy(
                    phase = UpdatePhase.DOWNLOADING,
                    availableUpdate = update,
                    downloadedBytes = 0L,
                    totalBytes = update.sizeBytes.coerceAtLeast(0L),
                    verifiedVersionCode = 0L,
                    errorMessage = null,
                    statusMessage = "正在下载 v${update.versionName}…"
                )
            }

            withContext(Dispatchers.IO) {
                val updateDir = File(appContext.cacheDir, "updates").apply { mkdirs() }
                val apkFile = updateApkFile(update.versionCode)
                val tempFile = File(updateDir, "daka-${update.versionCode}.apk.part")
                if (tempFile.exists()) tempFile.delete()

                val request = Request.Builder()
                    .url(update.apkUrl)
                    .cacheControl(CacheControl.FORCE_NETWORK)
                    .header("User-Agent", "DakaReminder/${BuildConfig.VERSION_NAME} (Android)")
                    .build()

                val digest = MessageDigest.getInstance("SHA-256")
                var totalRead = 0L
                var expectedTotal = update.sizeBytes.coerceAtLeast(0L)

                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        throw AppUpdateException("下载失败（HTTP ${response.code}）")
                    }
                    val body = response.body ?: throw AppUpdateException("安装包响应为空")
                    val contentLen = body.contentLength()
                    if (contentLen > 0L) expectedTotal = contentLen
                    if (expectedTotal > MAX_UPDATE_BYTES) {
                        throw AppUpdateException("安装包体积超出安全限制")
                    }

                    var lastEmitTime = 0L
                    body.byteStream().use { input ->
                        FileOutputStream(tempFile).use { output ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                val read = input.read(buffer)
                                if (read < 0) break
                                totalRead += read
                                if (totalRead > MAX_UPDATE_BYTES) {
                                    throw AppUpdateException("安装包体积超出安全限制")
                                }
                                digest.update(buffer, 0, read)
                                output.write(buffer, 0, read)

                                val now = System.currentTimeMillis()
                                if (now - lastEmitTime >= 150L) {
                                    lastEmitTime = now
                                    val pct = if (expectedTotal > 0L) {
                                        ((totalRead * 100L) / expectedTotal).coerceIn(0L, 100L)
                                    } else {
                                        -1L
                                    }
                                    _state.update {
                                        it.copy(
                                            downloadedBytes = totalRead,
                                            totalBytes = expectedTotal,
                                            statusMessage = if (pct >= 0L) {
                                                "正在下载 · $pct%（${formatBytes(totalRead)} / ${formatBytes(expectedTotal)}）"
                                            } else {
                                                "正在下载 · ${formatBytes(totalRead)}"
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                _state.update {
                    it.copy(
                        phase = UpdatePhase.VERIFYING,
                        downloadedBytes = totalRead,
                        totalBytes = if (expectedTotal > 0L) expectedTotal else totalRead,
                        statusMessage = "下载完成 · 正在校验完整性与签名…"
                    )
                }

                val actualSha = digest.digest().joinToString("") { b -> "%02x".format(b) }
                if (actualSha != update.sha256) {
                    tempFile.delete()
                    throw AppUpdateException("安装包 SHA-256 校验失败，已丢弃")
                }
                if (update.sizeBytes > 0L && totalRead != update.sizeBytes) {
                    tempFile.delete()
                    throw AppUpdateException("安装包大小与清单不一致，已丢弃")
                }

                if (apkFile.exists()) apkFile.delete()
                if (!tempFile.renameTo(apkFile)) {
                    tempFile.copyTo(apkFile, overwrite = true)
                    tempFile.delete()
                }

                verifyApkArchive(apkFile, update.versionCode)
                cleanupOldApks(updateDir, keepFileName = apkFile.name)

                verifiedVersionCode = update.versionCode
                _state.update {
                    it.copy(
                        phase = UpdatePhase.READY_TO_INSTALL,
                        downloadedBytes = totalRead,
                        totalBytes = if (update.sizeBytes > 0L) update.sizeBytes else totalRead,
                        verifiedVersionCode = update.versionCode,
                        errorMessage = null,
                        statusMessage = "下载并校验完成 · 点击“安装更新”继续"
                    )
                }
            }
        } catch (e: AppUpdateException) {
            _state.update {
                it.copy(
                    phase = UpdatePhase.ERROR,
                    errorMessage = e.message,
                    statusMessage = e.message ?: "更新下载失败"
                )
            }
        } catch (e: Exception) {
            val msg = when (e) {
                is java.net.SocketTimeoutException -> "下载超时，请重试"
                is java.io.IOException -> "网络中断，请重试下载"
                else -> "更新失败：${e.message ?: e.javaClass.simpleName}"
            }
            _state.update {
                it.copy(
                    phase = UpdatePhase.ERROR,
                    errorMessage = msg,
                    statusMessage = msg
                )
            }
        } finally {
            downloadMutex.unlock()
        }
    }

    fun installDownloadedUpdate(update: AppUpdateInfo): InstallLaunchResult {
        if (!canInstallPackages()) {
            return InstallLaunchResult.PermissionRequired
        }
        val apkFile = updateApkFile(update.versionCode)
        if (verifiedVersionCode != update.versionCode || !apkFile.isFile) {
            verifiedVersionCode = 0L
            _state.update {
                it.copy(
                    phase = UpdatePhase.AVAILABLE,
                    verifiedVersionCode = 0L,
                    statusMessage = "更新包未就绪，请重新下载"
                )
            }
            return InstallLaunchResult.Failed("已下载的更新包不存在或未完成校验")
        }

        val apkUri = FileProvider.getUriForFile(
            appContext,
            "${appContext.packageName}.fileprovider",
            apkFile
        )
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(apkUri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            appContext.startActivity(installIntent)
            InstallLaunchResult.Started
        } catch (e: Exception) {
            InstallLaunchResult.Failed("无法打开系统安装器：${e.message}")
        }
    }

    private fun verifyApkArchive(apkFile: File, expectedVersionCode: Long) {
        @Suppress("DEPRECATION")
        val signingFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            PackageManager.GET_SIGNATURES
        }

        val archive = appContext.packageManager.getPackageArchiveInfo(apkFile.absolutePath, signingFlags)
            ?: run {
                apkFile.delete()
                throw AppUpdateException("下载的文件不是有效的 Android 安装包")
            }
        if (archive.packageName != appContext.packageName) {
            apkFile.delete()
            throw AppUpdateException("安装包应用包名不匹配")
        }
        @Suppress("DEPRECATION")
        val archiveVersion = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            archive.longVersionCode
        } else {
            archive.versionCode.toLong()
        }
        if (archiveVersion != expectedVersionCode) {
            apkFile.delete()
            throw AppUpdateException("安装包版本号与更新清单不一致")
        }
        val currentInfo = currentPackageInfo(signingFlags)
        @Suppress("DEPRECATION")
        val currentVersion = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            currentInfo.longVersionCode
        } else {
            currentInfo.versionCode.toLong()
        }
        if (archiveVersion <= currentVersion) {
            apkFile.delete()
            throw AppUpdateException("下载的安装包不高于当前已安装版本")
        }

        val currentSigners = signingCertificateDigests(currentInfo, includeHistory = false)
        val archiveSigners = signingCertificateDigests(archive, includeHistory = false)
        val archiveHistory = signingCertificateDigests(archive, includeHistory = true)
        val signerMatches = when {
            currentSigners.isEmpty() || archiveSigners.isEmpty() -> false
            currentSigners.size > 1 -> archiveSigners == currentSigners
            else -> archiveHistory.containsAll(currentSigners)
        }
        if (!signerMatches) {
            apkFile.delete()
            throw AppUpdateException("安装包签名证书不一致（测试包无法直接覆盖正式签名版）")
        }
    }

    private fun cleanupOldApks(updateDir: File, keepFileName: String) {
        updateDir.listFiles()?.forEach { file ->
            if (file.isFile && file.name != keepFileName) {
                file.delete()
            }
        }
    }

    private fun updateApkFile(versionCode: Long): File =
        File(File(appContext.cacheDir, "updates"), "daka-$versionCode.apk")

    private fun currentPackageInfo(flags: Int): PackageInfo {
        @Suppress("DEPRECATION")
        return appContext.packageManager.getPackageInfo(appContext.packageName, flags)
    }

    private fun installedVersionCode(): Long {
        val info = currentPackageInfo(0)
        @Suppress("DEPRECATION")
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.longVersionCode
        } else {
            info.versionCode.toLong()
        }
    }

    private fun installedVersionName(): String {
        return currentPackageInfo(0).versionName ?: BuildConfig.VERSION_NAME
    }

    @Suppress("DEPRECATION")
    private fun signingCertificateDigests(
        packageInfo: PackageInfo,
        includeHistory: Boolean
    ): Set<String> {
        val signatures: Array<Signature> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo = packageInfo.signingInfo ?: return emptySet()
            if (includeHistory && !signingInfo.hasMultipleSigners()) {
                signingInfo.signingCertificateHistory ?: emptyArray()
            } else {
                signingInfo.apkContentsSigners ?: emptyArray()
            }
        } else {
            packageInfo.signatures ?: emptyArray()
        }
        return signatures.mapTo(linkedSetOf()) { signature ->
            MessageDigest.getInstance("SHA-256")
                .digest(signature.toByteArray())
                .joinToString("") { byte -> "%02x".format(byte) }
        }
    }
}
