package ai.opencode.app

import ai.opencode.core.dependencies.AppContext
import ai.opencode.core.dependencies.DependencyKey
import ai.opencode.core.dependencies.dependency
import ai.opencode.core.log.AppLog
import ai.opencode.core.sharing.SharedKey
import ai.opencode.core.sharing.shared
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.zip.ZipFile

/**
 * The OpenCode server running on this phone itself: an Ubuntu userland entered
 * with proot, running the linux-arm64 server. It listens only on [URL],
 * loopback, so no other machine can reach it.
 *
 * The userland and server are downloaded once from this fork's releases (each
 * file checked against a pinned SHA-256) unless the APK was built with them
 * embedded under `assets/standalone/`.
 */
object StandaloneServer {
    const val URL = "http://127.0.0.1:4096"
    const val USERNAME = "opencode"

    internal const val ASSETS = "standalone"
    internal const val ASSETS_BASE = "https://github.com/bnbcast/opencode-mobile/releases/download/standalone-assets"
    internal const val CLI_ZIP = "https://github.com/bnbcast/opencode/releases/download/selfhost-v0.1.0/cli-linux-arm64.zip"

    /** File name -> pinned SHA-256, for everything the server needs. */
    internal val FILES = linkedMapOf(
        "proot" to "cc40ca2e090178eee6a5a2fa59105cf394e8c83230315abc8aa2aacc56136826",
        "libtalloc.so.2" to "742b438c4d09e276985a61d44164c9de207b6d8cc268f3018cb3001961bcb309",
        "libandroid-shmem.so" to "84475798e07c8174dbbfaec70a827fdb02f19ffa69a589380c13e7507fd0e731",
        "rootfs.tar.gz" to "a91d5a93010193712d346d761372b7c9db6dfcf093893161c64ca107f05914f2",
    )
    internal const val OPENCODE_SHA256 = "56c8b65cd20e548cdf14a5b1048568af5d93aa27351f78e92f458dec3ca41f3a"

    private val passwordKey = SharedKey.keychain<String?>("standalone-server-password", null)

    /** The server's password: 32 random bytes, made once and kept in the Keystore. */
    fun password(): String {
        val stored = shared(passwordKey)
        stored.value?.takeIf { it.length == 64 }?.let { return it }
        val made = ByteArray(32).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
        stored.set(made)
        return made
    }

    fun start(context: Context) {
        context.startForegroundService(Intent(context, StandaloneServerService::class.java))
    }

    fun stop(context: Context) {
        context.stopService(Intent(context, StandaloneServerService::class.java))
    }
}

/** What the app may do with the on-phone server; tests get it off. */
class StandaloneServerClient(
    val isEnabled: Boolean,
    val start: () -> Unit = {},
    val password: () -> String = { "" },
) {
    companion object Key : DependencyKey<StandaloneServerClient> {
        override val liveValue: StandaloneServerClient by lazy {
            StandaloneServerClient(
                isEnabled = true,
                start = { StandaloneServer.start(dependency(AppContext)) },
                password = { StandaloneServer.password() },
            )
        }
        override val testValue = StandaloneServerClient(isEnabled = false)
    }
}

/** Runs [StandaloneServer] in the foreground so Android keeps it alive. */
class StandaloneServerService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private var process: Process? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java)
            ?.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.standalone_server_channel), NotificationManager.IMPORTANCE_LOW))
        startForeground(NOTIFICATION_ID, notification(getString(R.string.standalone_server_starting)))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (job == null) job = scope.launch { run() }
        return START_STICKY
    }

    override fun onDestroy() {
        process?.destroy()
        process = null
        scope.cancel()
        super.onDestroy()
    }

    private suspend fun run() {
        val root = try {
            prepare()
        } catch (error: Exception) {
            AppLog.app.error { "Standalone server setup failed: ${error::class.java.simpleName} ${error.message?.take(200).orEmpty()}" }
            null
        }
        if (root == null) {
            stopSelf()
            return
        }
        try {
            startServer(root)
        } catch (error: Exception) {
            AppLog.app.error { "Standalone server failed: ${error::class.java.simpleName} ${error.message?.take(200).orEmpty()}" }
            stopSelf()
        }
    }

    /** Makes the userland and server available, downloading each missing file once. */
    private fun prepare(): File? {
        val root = File(filesDir, "standalone")
        val rootfs = File(root, "rootfs")
        root.mkdirs()

        for ((name, sha) in StandaloneServer.FILES) {
            val file = File(root, name)
            if (!file.isUsable(sha)) {
                if (!copyEmbedded(name, file)) download("${StandaloneServer.ASSETS_BASE}/$name", file, name)
                if (!file.isUsable(sha)) {
                    AppLog.app.error { "Standalone asset $name failed its checksum" }
                    file.delete()
                    return null
                }
            }
        }

        val server = File(rootfs, "root/opencode")
        if (!server.isUsable(StandaloneServer.OPENCODE_SHA256)) {
            if (!copyEmbedded("opencode", server)) installServer(server)
            if (!server.isUsable(StandaloneServer.OPENCODE_SHA256)) {
                AppLog.app.error { "Standalone server binary failed its checksum" }
                server.delete()
                return null
            }
        }
        server.setExecutable(true)

        val marker = File(root, "rootfs.ready")
        if (!marker.exists()) {
            val archive = File(root, "rootfs.tar.gz")
            rootfs.mkdirs()
            val gzip = archive.name.endsWith(".gz")
            val extract = ProcessBuilder(
                "/system/bin/tar", if (gzip) "-xzf" else "-xf", archive.absolutePath, "-C", rootfs.absolutePath,
            ).redirectErrorStream(true).start()
            val output = extract.inputStream.bufferedReader().readText()
            if (extract.waitFor() != 0) {
                AppLog.app.error { "Rootfs extract failed: ${output.take(300)}" }
                return null
            }
            archive.delete()
            marker.createNewFile()
        }
        return root
    }

    /** Extracts `opencode` from the linux-arm64 CLI archive. */
    private fun installServer(server: File) {
        val archive = File(filesDir, "standalone/cli-linux-arm64.zip")
        if (!archive.exists()) download(StandaloneServer.CLI_ZIP, archive, "server")
        ZipFile(archive).use { zip ->
            val entry = zip.entries().asSequence().firstOrNull { it.name.substringAfterLast('/') == "opencode" }
                ?: throw IllegalStateException("The CLI archive has no opencode binary")
            zip.getInputStream(entry).use { input -> server.outputStream().use { output -> input.copyTo(output) } }
        }
        archive.delete()
    }

    private fun File.isUsable(sha256: String): Boolean = isFile && length() > 0 && sha256(this) == sha256

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1 shl 20)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** Copies an asset embedded by an embedded-assets build; false when this APK has none. */
    private fun copyEmbedded(name: String, to: File): Boolean = try {
        assets.open("${StandaloneServer.ASSETS}/$name").use { input ->
            to.outputStream().use { output -> input.copyTo(output) }
        }
        true
    } catch (_: Exception) {
        false
    }

    /** Downloads with retries; a retry resumes from the bytes already on disk. */
    private fun download(url: String, to: File, label: String) {
        var lastError: Exception? = null
        for (attempt in 1..8) {
            try {
                transfer(url, to, label)
                return
            } catch (error: Exception) {
                lastError = error
                AppLog.app.info { "Standalone download $label attempt $attempt failed: ${error::class.java.simpleName}" }
                Thread.sleep((attempt * 2_000).toLong())
            }
        }
        throw lastError ?: IllegalStateException("Download failed")
    }

    private fun transfer(url: String, to: File, label: String) {
        val have = if (to.exists()) to.length() else 0L
        AppLog.app.info { "Standalone download starting: $label at $have" }
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = true
            connectTimeout = 30_000
            readTimeout = 60_000
            setRequestProperty("User-Agent", "opencode-android")
            if (have > 0) setRequestProperty("Range", "bytes=$have-")
        }
        try {
            val code = connection.responseCode
            if (code !in 200..299) throw IllegalStateException("HTTP $code")
            val resumed = code == 206 && have > 0
            val total = if (resumed) have + connection.contentLengthLong else connection.contentLengthLong
            connection.inputStream.use { input ->
                FileOutputStream(to, resumed).use { output ->
                    val buffer = ByteArray(1 shl 20)
                    var written = if (resumed) have else 0L
                    var lastNotice = written
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        written += read
                        if (written - lastNotice >= 8L shl 20) {
                            lastNotice = written
                            updateNotification(progress(label, written, total))
                        }
                    }
                }
            }
            if (total > 0 && to.length() != total) throw IllegalStateException("Short download")
        } finally {
            connection.disconnect()
        }
    }

    private fun progress(label: String, written: Long, total: Long): String =
        if (total > 0) "$label ${written / (1 shl 20)}/${total / (1 shl 20)} MB" else "$label ${written / (1 shl 20)} MB"

    private fun startServer(root: File) {
        val rootfs = File(root, "rootfs")
        val password = StandaloneServer.password()
        val command = mutableListOf(File(root, "proot").absolutePath, "-r", rootfs.absolutePath, "-0", "-w", "/root")
        for (path in listOf("/dev", "/proc", "/sys", "/system", "/apex")) {
            if (File(path).exists()) command += listOf("-b", path)
        }
        command += listOf(
            "/usr/bin/env", "-i", "HOME=/root", "TERM=xterm-256color",
            "PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
            "OPENCODE_PASSWORD=$password",
            "/root/opencode", "serve", "--hostname", "127.0.0.1", "--port", "4096",
        )
        val builder = ProcessBuilder(command).redirectErrorStream(true)
        builder.environment()["LD_LIBRARY_PATH"] = root.absolutePath
        builder.environment()["PROOT_TMP_DIR"] = File(root, "tmp").apply { mkdirs() }.absolutePath
        AppLog.app.info { "Standalone server starting" }
        val started = builder.start()
        process = started
        updateNotification(getString(R.string.standalone_server_running))
        started.inputStream.bufferedReader().useLines { lines ->
            for (line in lines) {
                if (line.contains(password)) continue
                AppLog.app.debug { "standalone: ${line.take(200)}" }
            }
        }
        val code = started.waitFor()
        AppLog.app.info { "Standalone server exited $code" }
        process = null
        stopSelf()
    }

    private fun notification(text: String) =
        NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle(getString(R.string.standalone_server_title))
            .setContentText(text)
            .setOngoing(true)
            .setSilent(true)
            .build()

    private fun updateNotification(text: String) {
        getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, notification(text))
    }

    private companion object {
        const val CHANNEL = "standalone-server"
        const val NOTIFICATION_ID = 4096
    }
}
