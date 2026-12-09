package cheese.nia.player.data

import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.FileProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import cheese.nia.player.App
import cheese.nia.player.BuildConfig
import cheese.nia.player.i18n.tr
import cheese.nia.player.i18n.trf
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** Checks GitHub releases for a newer APK and installs it through the system installer. */
object Updates {
    const val RELEASES_PAGE = "https://github.com/cheesefucker/nia-player/releases"
    private const val RELEASES_API = "https://api.github.com/repos/cheesefucker/nia-player/releases?per_page=20"
    private const val CHECK_INTERVAL_MS = 6 * 60 * 60 * 1000L

    class Release(val version: String, val apkUrl: String, val apkName: String, val size: Long, val page: String)

    sealed interface Phase {
        data object Idle : Phase
        data object Checking : Phase
        data class Downloading(val fraction: Double) : Phase
        data class Failed(val message: String) : Phase
        data object NeedsPermission : Phase
        data object Installing : Phase
    }

    val available = mutableStateOf<Release?>(null)
    val phase = mutableStateOf<Phase>(Phase.Idle)
    val lastChecked = mutableStateOf(0L)

    val currentVersion: String
        get() = BuildConfig.VERSION_NAME

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val json = Json { ignoreUnknownKeys = true }
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()
    private var loop: Job? = null
    private var installing: Job? = null

    @Serializable
    private class GhAsset(val name: String, val browser_download_url: String, val size: Long = 0)

    @Serializable
    private class GhRelease(
        val tag_name: String,
        val html_url: String = RELEASES_PAGE,
        val draft: Boolean = false,
        val prerelease: Boolean = false,
        val assets: List<GhAsset> = emptyList(),
    )

    fun start() {
        if (loop != null) {
            return
        }
        loop = scope.launch {
            delay(4000)
            while (true) {
                if (AppSettings.checkUpdates) {
                    check()
                }
                delay(CHECK_INTERVAL_MS)
            }
        }
    }

    fun checkNow() {
        scope.launch { check() }
    }

    /** The banner is shown for a newer version until the user dismisses that version. */
    fun bannerVisible(): Boolean {
        val release = available.value ?: return false
        return release.version != AppSettings.skippedUpdate || phase.value != Phase.Idle
    }

    fun dismiss() {
        available.value?.let { AppSettings.skippedUpdate = it.version }
        if (phase.value is Phase.Failed) {
            phase.value = Phase.Idle
        }
    }

    private fun check() {
        if (phase.value is Phase.Downloading || phase.value == Phase.Installing) {
            return
        }
        phase.value = Phase.Checking
        try {
            val request = Request.Builder()
                .url(RELEASES_API)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "nia-player/$currentVersion")
                .build()
            val body = http.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IllegalStateException("GitHub: HTTP ${response.code}")
                }
                response.body?.string().orEmpty()
            }
            val releases = json.decodeFromString<List<GhRelease>>(body)
            var best: Release? = null
            for (release in releases) {
                if (release.draft || release.prerelease) {
                    continue
                }
                val asset = release.assets.firstOrNull { it.name.endsWith("-android.apk") } ?: continue
                val version = asset.name.removePrefix("nia-").removeSuffix("-android.apk")
                if (best == null || compareVersions(version, best.version) > 0) {
                    best = Release(version, asset.browser_download_url, asset.name, asset.size, release.html_url)
                }
            }
            available.value = best?.takeIf { compareVersions(it.version, currentVersion) > 0 }
            lastChecked.value = System.currentTimeMillis()
            phase.value = Phase.Idle
        } catch (e: Exception) {
            phase.value = Phase.Failed(trf("Не удалось проверить обновления: {}", e.message))
        }
    }

    fun install() {
        val release = available.value ?: return
        if (installing?.isActive == true) {
            return
        }
        installing = scope.launch {
            try {
                val folder = File(App.context.cacheDir, "updates").also { it.mkdirs() }
                folder.listFiles()?.filter { it.name != release.apkName }?.forEach { it.delete() }
                val target = File(folder, release.apkName)
                if (!target.exists() || (release.size > 0 && target.length() != release.size)) {
                    phase.value = Phase.Downloading(0.0)
                    val partial = File(folder, release.apkName + ".part")
                    download(release.apkUrl, partial)
                    partial.renameTo(target)
                }
                if (!sameSigner(target)) {
                    phase.value = Phase.Failed(tr("Новая версия подписана другим ключом: Android не даст поставить её поверх. Удалите приложение и установите APK со страницы релиза."))
                    return@launch
                }
                launchInstaller(target)
            } catch (e: Exception) {
                phase.value = Phase.Failed(trf("Не удалось скачать обновление: {}", e.message))
            }
        }
    }

    fun openReleasePage() {
        val page = available.value?.page ?: RELEASES_PAGE
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(page)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { App.context.startActivity(intent) }
    }

    /** Called when the app returns to the foreground: continues after the user allowed installs from nia. */
    fun resume() {
        if (phase.value == Phase.NeedsPermission && canInstall()) {
            install()
        } else if (phase.value == Phase.Installing) {
            phase.value = Phase.Idle
        }
    }

    private fun canInstall(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || App.context.packageManager.canRequestPackageInstalls()

    private fun launchInstaller(apk: File) {
        val context = App.context
        if (!canInstall()) {
            phase.value = Phase.NeedsPermission
            val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + context.packageName))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(intent) }
            return
        }
        val uri = FileProvider.getUriForFile(context, context.packageName + ".updates", apk)
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        phase.value = Phase.Installing
        context.startActivity(intent)
    }

    private fun download(url: String, target: File) {
        val request = Request.Builder().url(url).header("User-Agent", "nia-player/$currentVersion").build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IllegalStateException("HTTP ${response.code}")
            }
            val body = response.body ?: throw IllegalStateException("empty response")
            val total = body.contentLength()
            val buffer = ByteArray(64 * 1024)
            var written = 0L
            var shown = 0L
            target.outputStream().use { out ->
                val input = body.byteStream()
                while (true) {
                    val read = input.read(buffer)
                    if (read == -1) {
                        break
                    }
                    out.write(buffer, 0, read)
                    written += read
                    if (total > 0 && written - shown > 256 * 1024) {
                        shown = written
                        phase.value = Phase.Downloading(written.toDouble() / total)
                    }
                }
            }
            if (total > 0 && written != total) {
                target.delete()
                throw IllegalStateException(tr("загрузка прервалась"))
            }
        }
    }

    private fun sameSigner(apk: File): Boolean {
        val manager = App.context.packageManager
        val archive = packageInfo { flags -> manager.getPackageArchiveInfo(apk.absolutePath, flags) } ?: return false
        val installed = packageInfo { flags -> manager.getPackageInfo(App.context.packageName, flags) } ?: return false
        val wanted = signerDigests(installed)
        val found = signerDigests(archive)
        if (wanted.isEmpty() || found.isEmpty()) {
            return true
        }
        return found == wanted
    }

    @Suppress("DEPRECATION")
    private fun packageInfo(read: (Int) -> PackageInfo?): PackageInfo? {
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        return runCatching { read(flags) }.getOrNull()
    }

    @Suppress("DEPRECATION")
    private fun signerDigests(info: PackageInfo): Set<String> {
        val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.signingInfo?.apkContentsSigners
        } else {
            info.signatures
        }
        val digest = MessageDigest.getInstance("SHA-256")
        return signatures.orEmpty().map { signature -> digest.digest(signature.toByteArray()).joinToString("") { "%02x".format(it) } }.toSet()
    }

    /** Compares dotted versions numerically; a suffix like "-beta" makes a version older than the plain one. */
    fun compareVersions(left: String, right: String): Int {
        val a = left.removePrefix("v")
        val b = right.removePrefix("v")
        val partsA = a.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
        val partsB = b.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
        for (index in 0 until maxOf(partsA.size, partsB.size)) {
            val diff = partsA.getOrElse(index) { 0 }.compareTo(partsB.getOrElse(index) { 0 })
            if (diff != 0) {
                return diff
            }
        }
        val suffixA = a.contains('-')
        val suffixB = b.contains('-')
        return when {
            suffixA == suffixB -> 0
            suffixA -> -1
            else -> 1
        }
    }
}
