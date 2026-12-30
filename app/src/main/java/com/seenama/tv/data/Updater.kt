package com.seenama.tv.data

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import androidx.core.content.IntentCompat
import androidx.core.content.pm.PackageInfoCompat
import com.seenama.tv.App
import com.seenama.tv.BuildConfig
import com.seenama.tv.app
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.CacheControl
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest

data class AppRelease(val version: String, val url: String, val sizeBytes: Long, val sha256: String?)

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object UpToDate : UpdateState
    data object CheckFailed : UpdateState
    /** [downloaded]: the file is already here, so updating only has to install it. */
    data class Available(val release: AppRelease, val downloaded: Boolean = false) : UpdateState
    data class Downloading(val release: AppRelease, val fraction: Float) : UpdateState
    /** Handed to Android, which may ask the user to confirm and closes the app to replace it. */
    data class Installing(val release: AppRelease) : UpdateState
    data class Failed(val release: AppRelease, val message: String) : UpdateState
}

/**
 * Updates the app from its public GitHub releases: finds the latest one, downloads its APK and
 * hands it to Android's installer. Android only accepts an APK signed with the key of the
 * installed app, so a tampered file can't replace it.
 */
class Updater(private val app: App) {
    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state

    private val _prompt = MutableStateFlow(false)
    /** True while the update dialog should be on screen. */
    val prompt: StateFlow<Boolean> = _prompt

    private var job: Job? = null
    private val file get() = File(app.cacheDir, "update.apk")

    /**
     * Quiet daily check. A new version is downloaded in the background first and only then offered.
     * Failed checks are ignored and retried next time.
     */
    suspend fun autoCheck() {
        if (busy() || System.currentTimeMillis() - app.prefs.updateCheckedAt in 0 until CHECK_INTERVAL_MS) return
        find()
        when (val s = _state.value) {
            is UpdateState.CheckFailed -> _state.value = UpdateState.Idle
            is UpdateState.Available -> downloadThenOffer(s.release)
            else -> app.prefs.updateCheckedAt = System.currentTimeMillis()
        }
    }

    /** Runs in the app's scope: opening a title or the player doesn't interrupt it. */
    private fun downloadThenOffer(release: AppRelease) {
        if (job?.isActive == true) return
        job = app.scope.launch {
            val ok = try {
                fetch(release)
                true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w(TAG, "background download failed: $e")
                false // still offered; "Update now" downloads it again
            }
            _state.value = UpdateState.Available(release, downloaded = ok)
            _prompt.value = true
            // Only now: if the app is closed before the offer, the next start tries again.
            app.prefs.updateCheckedAt = System.currentTimeMillis()
        }
    }

    /** Looks for a newer release and opens the dialog if there is one. */
    suspend fun check() {
        if (busy()) return
        find()
        if (_state.value is UpdateState.Available) _prompt.value = true
    }

    private suspend fun find() {
        _state.value = UpdateState.Checking
        _state.value = try {
            val release = latest()
            if (release != null && isNewer(release.version, BuildConfig.VERSION_NAME)) {
                UpdateState.Available(release, isDownloaded(release))
            } else {
                file.delete() // left over from the update that got us here
                UpdateState.UpToDate
            }
        } catch (e: CancellationException) {
            _state.value = UpdateState.Idle
            throw e
        } catch (e: Exception) {
            android.util.Log.w(TAG, "check failed: $e")
            UpdateState.CheckFailed
        }
    }

    fun openPrompt() { _prompt.value = true }

    /** "Later", Back or Cancel: also stops a running download. */
    fun dismiss() {
        _prompt.value = false
        job?.cancel()
        when (val s = _state.value) {
            is UpdateState.Downloading -> _state.value = UpdateState.Available(s.release)
            is UpdateState.Failed -> _state.value = UpdateState.Available(s.release)
            // Android may never report back if its screen is abandoned; don't stay stuck here.
            is UpdateState.Installing -> _state.value = UpdateState.Available(s.release)
            else -> Unit
        }
    }

    fun install(release: AppRelease) {
        if (job?.isActive == true) return
        if ((_state.value as? UpdateState.Available)?.downloaded != true) _state.value = UpdateState.Downloading(release, 0f)
        job = app.scope.launch {
            try {
                fetch(release)
                _state.value = UpdateState.Installing(release)
                commit()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w(TAG, "update failed: $e")
                _state.value = UpdateState.Failed(release, if (e is BadUpdate) e.message!! else "The update couldn't be downloaded. Check your connection and try again.")
            }
        }
    }

    /** Result from Android's installer (see [UpdateReceiver]). On success the app has already been replaced. */
    internal fun onInstallResult(status: Int, message: String?) {
        val release = (_state.value as? UpdateState.Installing)?.release ?: return
        android.util.Log.i(TAG, "installer: $status $message")
        val declined = status == PackageInstaller.STATUS_FAILURE_ABORTED
        if (!declined) file.delete()
        _state.value = when (status) {
            PackageInstaller.STATUS_SUCCESS -> UpdateState.UpToDate
            PackageInstaller.STATUS_FAILURE_ABORTED -> UpdateState.Available(release, downloaded = true) // still here for the next try
            PackageInstaller.STATUS_FAILURE_STORAGE -> UpdateState.Failed(release, "There isn't enough free space to install the update.")
            else -> UpdateState.Failed(release, "Android couldn't install the update.")
        }
    }

    private fun busy() = _state.value.let { it is UpdateState.Checking || it is UpdateState.Downloading || it is UpdateState.Installing }

    private suspend fun latest(): AppRelease? = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(LATEST_URL).header("Accept", "application/vnd.github+json").build()
        val j = app.http.newCall(request).await().use { r ->
            if (r.code == 404) return@withContext null // no release yet
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            AppJson.parseToJsonElement(r.body!!.string())
        }
        val version = j["tag_name"].str()?.removePrefix("v") ?: return@withContext null
        val apk = j["assets"].arr().firstOrNull { it["name"].str()?.endsWith(".apk") == true } ?: return@withContext null
        AppRelease(
            version = version,
            url = apk["browser_download_url"].str()?.takeIf { it.startsWith(DOWNLOAD_PREFIX) } ?: return@withContext null,
            sizeBytes = apk["size"].long() ?: 0,
            sha256 = apk["digest"].str()?.substringAfter("sha256:", "")?.ifEmpty { null },
        )
    }

    /** Makes sure [file] is the complete, valid APK of [release], downloading it unless it's already here. */
    private suspend fun fetch(release: AppRelease) {
        if (!isDownloaded(release)) {
            _state.value = UpdateState.Downloading(release, 0f)
            download(release)
        }
        verify()
    }

    private suspend fun isDownloaded(release: AppRelease): Boolean = withContext(Dispatchers.IO) {
        if (release.sha256 == null || !file.exists() || file.length() != release.sizeBytes) return@withContext false
        runCatching {
            val sha = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) { val n = input.read(buffer); if (n < 0) break; sha.update(buffer, 0, n) }
            }
            sha.digest().hex().equals(release.sha256, ignoreCase = true)
        }.getOrDefault(false)
    }

    private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

    private suspend fun download(release: AppRelease) = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(release.url).cacheControl(CacheControl.Builder().noStore().build()).build()
        val sha = MessageDigest.getInstance("SHA-256")
        app.http.newCall(request).await().use { r ->
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            val total = r.body!!.contentLength().takeIf { it > 0 } ?: release.sizeBytes
            file.outputStream().use { out ->
                val input = r.body!!.byteStream()
                val buffer = ByteArray(64 * 1024)
                var done = 0L
                while (true) {
                    ensureActive()
                    val n = input.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    sha.update(buffer, 0, n)
                    done += n
                    val fraction = if (total > 0) (done.toFloat() / total).coerceAtMost(1f) else 0f
                    ensureActive() // a cancelled download must not overwrite the state set by dismiss()
                    _state.value = UpdateState.Downloading(release, fraction)
                }
            }
        }
        val actual = sha.digest().hex()
        if (release.sha256 != null && !release.sha256.equals(actual, ignoreCase = true)) throw BadUpdate("The download was damaged. Please try again.")
    }

    /** Catches a wrong or older file early, with a clearer message than the installer's. */
    private fun verify() {
        val pm = app.packageManager
        val apk = pm.getPackageArchiveInfo(file.path, 0) ?: throw BadUpdate("The download was damaged. Please try again.")
        val installed = pm.getPackageInfo(app.packageName, 0)
        if (apk.packageName != app.packageName || PackageInfoCompat.getLongVersionCode(apk) <= PackageInfoCompat.getLongVersionCode(installed)) {
            throw BadUpdate("This release can't update the installed app.")
        }
    }

    private fun commit() {
        val installer = app.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(app.packageName)
            // Android 12+: no confirmation needed once the app has installed itself before.
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        try {
            installer.openSession(id).use { session ->
                session.openWrite("update", 0, file.length()).use { out ->
                    file.inputStream().use { it.copyTo(out) }
                    session.fsync(out)
                }
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                session.commit(PendingIntent.getBroadcast(app, id, Intent(app, UpdateReceiver::class.java), flags).intentSender)
            }
        } catch (e: Exception) {
            runCatching { installer.abandonSession(id) }
            throw BadUpdate("Android couldn't install the update.")
        }
    }

    private class BadUpdate(message: String) : Exception(message)

    companion object {
        private const val TAG = "Updater"
        private const val REPO = "my-aggs/see-nama-android"
        private const val LATEST_URL = "https://api.github.com/repos/$REPO/releases/latest"
        private const val DOWNLOAD_PREFIX = "https://github.com/$REPO/releases/download/"
        private const val CHECK_INTERVAL_MS = 24 * 60 * 60_000L

        /** Compares "1.0.10" and "1.0.9" number by number. */
        internal fun isNewer(candidate: String, installed: String): Boolean {
            fun parts(v: String) = v.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
            val a = parts(candidate)
            val b = parts(installed)
            for (i in 0 until maxOf(a.size, b.size)) {
                val d = a.getOrElse(i) { 0 } - b.getOrElse(i) { 0 }
                if (d != 0) return d > 0
            }
            return false
        }
    }
}

/** Android's installer reports here: first to have the user confirm, then with the outcome. */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            val confirm = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
            val shown = confirm != null && runCatching { context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
            if (!shown) context.app.updater.onInstallResult(PackageInstaller.STATUS_FAILURE, "no confirmation screen")
        } else {
            context.app.updater.onInstallResult(status, intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE))
        }
    }
}
