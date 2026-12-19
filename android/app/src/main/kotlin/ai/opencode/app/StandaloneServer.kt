package ai.opencode.app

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
import java.security.SecureRandom

/**
 * The OpenCode server running on this phone itself: an Ubuntu userland unpacked from
 * the APK's assets, entered with proot, running the bundled linux-arm64 server.
 * It listens only on [URL], loopback, so no other machine can reach it.
 */
object StandaloneServer {
    const val URL = "http://127.0.0.1:4096"
    const val USERNAME = "opencode"

    internal const val ASSETS = "standalone"
    private val passwordKey = SharedKey.keychain<String?>("standalone-server-password", null)

    /** Whether this APK carries the server (the build fetched the standalone assets). */
    fun isBundled(context: Context): Boolean =
        runCatching { context.assets.list(ASSETS)?.contains("rootfs.tar.gz") == true }.getOrDefault(false)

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

    private fun run() {
        val root = try {
            prepare()
        } catch (error: Exception) {
            AppLog.app.error { "Standalone server setup failed: ${error::class.java.simpleName}" }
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

    /** Unpacks proot and the rootfs once, and the server binary for this app version. */
    private fun prepare(): File? {
        val root = File(filesDir, "standalone")
        val rootfs = File(root, "rootfs")
        root.mkdirs()

        copyAsset("proot", File(root, "proot"))
        copyAsset("libtalloc.so.2", File(root, "libtalloc.so.2"))
        copyAsset("libandroid-shmem.so", File(root, "libandroid-shmem.so"))
        File(root, "proot").setExecutable(true)

        val rootfsMarker = File(root, "rootfs.ready")
        if (!rootfsMarker.exists()) {
            val archive = File(root, "rootfs.tar.gz")
            copyAsset("rootfs.tar.gz", archive)
            rootfs.mkdirs()
            val extract = ProcessBuilder("/system/bin/tar", "-xzf", archive.absolutePath, "-C", rootfs.absolutePath)
                .redirectErrorStream(true)
                .start()
            val output = extract.inputStream.bufferedReader().readText()
            if (extract.waitFor() != 0) {
                AppLog.app.error { "Rootfs extract failed: ${output.take(300)}" }
                return null
            }
            archive.delete()
            rootfsMarker.createNewFile()
        }

        val server = File(rootfs, "root/opencode")
        val versionMarker = File(root, "server.version")
        val version = "${BuildConfig.VERSION_CODE}"
        if (!server.exists() || versionMarker.takeIf { it.exists() }?.readText() != version) {
            copyAsset("opencode", server)
            server.setExecutable(true)
            versionMarker.writeText(version)
        }
        return root
    }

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

    private fun copyAsset(name: String, to: File) {
        if (to.exists() && to.length() > 0) return
        assets.open("${StandaloneServer.ASSETS}/$name").use { input -> to.outputStream().use { output -> input.copyTo(output) } }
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
