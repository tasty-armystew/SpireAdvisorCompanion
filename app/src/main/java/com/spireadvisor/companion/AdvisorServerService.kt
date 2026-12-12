package com.spireadvisor.companion

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.Socket
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Runs the Python inference server as a foreground service.
 *
 * Mobile fork behaviour (modelled on always-on helper apps such as Shizuku):
 *  - While the server process is alive a persistent notification shows its state (starting / running with
 *    uptime) and carries a "stop server" action. If the notification is swiped away it is posted again.
 *  - The server keeps running when the app is swiped out of the recent-apps list; it stops only from the
 *    notification action, the in-app button, or when the process is killed.
 *  - If the server process dies on its own, the notification turns into a "server stopped" alert with the
 *    exit code and a "restart" action, so a dead server is never mistaken for a live one.
 */
class AdvisorServerService : Service() {

    enum class ServerState { STOPPED, STARTING, READY, DEAD }

    companion object {
        const val ACTION_START = "com.spireadvisor.companion.START"
        const val ACTION_STOP = "com.spireadvisor.companion.STOP"
        const val ACTION_STOP_CLEAR = "com.spireadvisor.companion.STOP_CLEAR"
        const val ACTION_REFRESH_NOTIF = "com.spireadvisor.companion.REFRESH_NOTIF"
        const val SERVER_HOST = "127.0.0.1"
        const val SERVER_PORT = 47800
        private const val CHANNEL_ID = "spire_advisor_server"
        private const val ALERT_CHANNEL_ID = "spire_advisor_server_alert"
        private const val NOTIF_ID = 47800

        private val _state = MutableStateFlow(ServerState.STOPPED)
        val state: StateFlow<ServerState> = _state

        /** True while the server process exists (starting or serving). */
        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning

        private val _logLines = MutableStateFlow(listOf("서버 대기 중...\n"))
        val logLines: StateFlow<List<String>> = _logLines

        private fun setState(newState: ServerState) {
            _state.value = newState
            _isRunning.value = newState == ServerState.STARTING || newState == ServerState.READY
        }

        fun appendLog(msg: String) {
            val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
            val line = "[$time] $msg"
            synchronized(_logLines) {
                val cur = _logLines.value.toMutableList()
                cur.add(line)
                if (cur.size > 200) {
                    _logLines.value = cur.takeLast(150)
                } else {
                    _logLines.value = cur
                }
            }
        }

        fun clearStaleNotification(context: Context) {
            if (!isRunning.value) {
                (context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager)
                    ?.cancel(NOTIF_ID)
            }
        }

        fun start(context: Context) {
            val intent = Intent(context, AdvisorServerService::class.java).setAction(ACTION_START)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun resetLogs() {
            synchronized(_logLines) {
                _logLines.value = listOf("서버 대기 중...\n")
            }
        }

        fun stop(context: Context, clearLogs: Boolean = false) {
            val action = if (clearLogs) ACTION_STOP_CLEAR else ACTION_STOP
            val intent = Intent(context, AdvisorServerService::class.java).setAction(action)
            context.startService(intent)
        }

        fun refreshNotification(context: Context) {
            if (_isRunning.value) {
                val intent = Intent(context, AdvisorServerService::class.java).setAction(ACTION_REFRESH_NOTIF)
                context.startService(intent)
            }
        }

        fun ensureChannel(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val nm = context.getSystemService(NotificationManager::class.java)
                nm.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        "AI 서버 상태 (실행 중 상시 표시)",
                        NotificationManager.IMPORTANCE_LOW
                    ).apply {
                        description = "AI 추론 서버가 실행되는 동안 항상 표시되며, 여기서 서버를 끌 수 있습니다."
                        setShowBadge(false)
                    }
                )
                nm.createNotificationChannel(
                    NotificationChannel(
                        ALERT_CHANNEL_ID,
                        "AI 서버 비정상 종료 알림",
                        NotificationManager.IMPORTANCE_DEFAULT
                    ).apply {
                        description = "AI 추론 서버가 스스로 꺼졌을 때 알려 줍니다."
                    }
                )
            }
        }
    }

    private var serverProcess: Process? = null
    private var readerThread: Thread? = null

    /** Set when the stop came from the user, so the exit is not reported as a crash. */
    @Volatile
    private var stopRequested = false

    @Volatile
    private var readyAtMs = 0L

    @Volatile
    private var modelCount = 0

    override fun onBind(intent: Intent?): IBinder? = null

    /**
     * Keeps [PriorityAnchorService] created for as long as this service lives, so a launcher's
     * pending binding to it attaches exactly while the server is meant to be running.
     */
    private val anchorConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) = Unit
        override fun onServiceDisconnected(name: ComponentName?) = Unit
    }
    private var anchorBound = false

    override fun onCreate() {
        super.onCreate()
        ensureChannel(this)
        anchorBound = try {
            bindService(
                Intent(this, PriorityAnchorService::class.java),
                anchorConnection,
                Context.BIND_AUTO_CREATE
            )
        } catch (e: Exception) {
            false
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP, ACTION_STOP_CLEAR -> {
                val clear = intent.action == ACTION_STOP_CLEAR
                val wasRunning = serverProcess != null
                stopServer()
                if (!wasRunning) {
                    // Nothing to wait for: also clears a leftover "server stopped" alert.
                    setState(ServerState.STOPPED)
                    removeNotification()
                    stopSelf()
                }
                if (clear) {
                    resetLogs()
                }
                return START_NOT_STICKY
            }
            ACTION_REFRESH_NOTIF -> {
                if (_isRunning.value) {
                    startForegroundCompat(buildStatusNotification())
                } else if (serverProcess == null) {
                    stopSelf()
                }
            }
            // A null intent means the system re-created the service after killing the app process.
            ACTION_START, null -> {
                startForegroundCompat(buildStatusNotification(starting = true))
                startServer()
            }
        }
        // Sticky: if the system kills the app under memory pressure, bring the server back.
        return START_STICKY
    }

    // No onTaskRemoved override on purpose: swiping the app out of recents must not stop the server.

    private fun startForegroundCompat(notif: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun postStatus() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIF_ID, buildStatusNotification())
    }

    private fun removeNotification() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        getSystemService(NotificationManager::class.java).cancel(NOTIF_ID)
    }

    private fun startServer() {
        if (serverProcess != null || _state.value == ServerState.STARTING) {
            appendLog("이미 서버가 실행 중입니다.")
            return
        }
        stopRequested = false
        readyAtMs = 0L
        setState(ServerState.STARTING)
        Thread {
            var exitCode: Int? = null
            var failure: String? = null
            try {
                if (!RuntimeManager.isRuntimeReady(this)) {
                    RuntimeManager.ensureExtracted(this) { msg -> appendLog(msg) }
                }

                val pyRoot = RuntimeManager.pyRoot(this)
                // Remove unversioned liblzma.so so /system/lib64/libunwindstack.so resolves Android's system liblzma.so
                runCatching { java.io.File(pyRoot, "lib/liblzma.so").delete() }
                val advRoot = RuntimeManager.advisorRoot(this)
                val pythonBin = RuntimeManager.pythonBin(this)
                val script = RuntimeManager.serverScript(this)
                val modelsDir = RuntimeManager.modelsDir(this)
                val vocabDir = RuntimeManager.vocabDir(this)

                if (!pythonBin.exists() || !script.exists()) {
                    failure = "Python 런타임 또는 서버 리소스가 없습니다"
                    appendLog("오류: $failure (${pythonBin.absolutePath})")
                    return@Thread
                }

                val models = RuntimeManager.installedModels(this)
                modelCount = models.size
                appendLog("서버 시작 중... (설치된 모델 ${models.size}개)")
                if (models.isEmpty()) {
                    appendLog("경고: models 폴더에 .pt 파일이 없습니다. 먼저 [최신 AI 모델 다운로드]를 눌러주세요.")
                }

                waitForPortFree()
                if (stopRequested) {
                    return@Thread
                }

                val pb = ProcessBuilder(
                    pythonBin.absolutePath,
                    script.absolutePath,
                    "--models-dir", modelsDir.absolutePath,
                    "--vocab-dir", vocabDir.absolutePath,
                    "--port", SERVER_PORT.toString(),
                    "--host", SERVER_HOST,
                    // The server exits by itself if this app process disappears, so it can never be orphaned
                    // holding the port without a notification.
                    "--parent-pid", android.os.Process.myPid().toString()
                )
                pb.directory(advRoot)
                pb.redirectErrorStream(true)

                val env = pb.environment()
                val libDir = "${pyRoot.absolutePath}/lib"
                val pyLib = "$libDir/${RuntimeManager.pythonLibDirName(this)}"
                env["LD_LIBRARY_PATH"] = libDir
                env["PYTHONHOME"] = pyRoot.absolutePath
                env["PYTHONPATH"] = "$pyLib:$pyLib/site-packages:${advRoot.absolutePath}/server"
                env["TMPDIR"] = cacheDir.absolutePath
                env["HOME"] = filesDir.absolutePath
                env["PYTHONUNBUFFERED"] = "1"
                val ompThreads = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 6)
                env["OMP_NUM_THREADS"] = ompThreads.toString()

                val proc = pb.start()
                serverProcess = proc
                if (stopRequested) {
                    // Stop arrived while the process was being created.
                    proc.destroy()
                }
                postStatus()

                val reader = BufferedReader(InputStreamReader(proc.inputStream))
                var line: String?
                while (reader.readLine().also { line = it } != null) {
                    val text = line ?: continue
                    appendLog(text)
                    if (readyAtMs == 0L && text.contains("listening on")) {
                        readyAtMs = System.currentTimeMillis()
                        setState(ServerState.READY)
                        postStatus()
                    }
                }

                exitCode = proc.waitFor()
                appendLog("서버 종료됨 (exit code: $exitCode)")
            } catch (e: Exception) {
                failure = e.message ?: e.javaClass.simpleName
                appendLog("서버 실행 오류: $failure")
            } finally {
                serverProcess = null
                if (stopRequested) {
                    setState(ServerState.STOPPED)
                    removeNotification()
                } else {
                    // Died without being asked to: keep a visible record instead of silently vanishing.
                    setState(ServerState.DEAD)
                    val reason = failure ?: "exit code ${exitCode ?: "?"}"
                    ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_DETACH)
                    getSystemService(NotificationManager::class.java)
                        .notify(NOTIF_ID, buildDeadNotification(reason))
                }
                stopSelf()
            }
        }.also {
            readerThread = it
            it.start()
        }
    }

    /**
     * After the app process was killed and restarted, the previous server may still be shutting down.
     * Give it a moment to release the port instead of failing to bind.
     */
    private fun waitForPortFree() {
        repeat(10) {
            val busy = runCatching {
                Socket().use { s -> s.connect(InetSocketAddress(SERVER_HOST, SERVER_PORT), 300) }
                true
            }.getOrDefault(false)
            if (!busy || stopRequested) return
            if (it == 0) appendLog("포트 $SERVER_PORT 사용 중 — 이전 서버가 정리되기를 기다립니다...")
            Thread.sleep(500)
        }
    }

    private fun stopServer() {
        appendLog("AI 서버 종료 요청...")
        stopRequested = true
        serverProcess?.let { proc ->
            proc.destroy()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && proc.isAlive) {
                proc.destroyForcibly()
            }
        }
    }

    override fun onDestroy() {
        if (serverProcess != null) {
            stopServer()
        }
        if (anchorBound) {
            anchorBound = false
            try {
                unbindService(anchorConnection)
            } catch (e: Exception) {
                // Already gone with the process; nothing to release.
            }
        }
        super.onDestroy()
    }

    private fun openAppIntent(): PendingIntent = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private fun serviceIntent(action: String, requestCode: Int, foreground: Boolean = false): PendingIntent {
        val intent = Intent(this, AdvisorServerService::class.java).setAction(action)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        return if (foreground && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            PendingIntent.getForegroundService(this, requestCode, intent, flags)
        } else {
            PendingIntent.getService(this, requestCode, intent, flags)
        }
    }

    /** Persistent notification shown for as long as the server process exists. */
    private fun buildStatusNotification(starting: Boolean = false): Notification {
        val ready = !starting && readyAtMs > 0L
        val title = if (ready) "AI 서버 실행 중" else "AI 서버 시작 중…"
        val text = if (ready) {
            "$SERVER_HOST:$SERVER_PORT · 모델 ${modelCount}개 · 게임에서 사용 가능"
        } else {
            "모델을 불러오는 중입니다. 잠시만 기다려 주세요."
        }
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(openAppIntent())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            // Newer Android versions let the user swipe away even an ongoing notification; post it again.
            .setDeleteIntent(serviceIntent(ACTION_REFRESH_NOTIF, 2))
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "서버 끄기", serviceIntent(ACTION_STOP, 1))
        if (ready) {
            // Uptime counter: a frozen or missing timer is an immediate sign that something is wrong.
            builder.setWhen(readyAtMs).setShowWhen(true).setUsesChronometer(true)
        } else {
            builder.setShowWhen(false)
        }
        return builder.build()
    }

    /** One-shot alert left behind when the server exits without a stop request. */
    private fun buildDeadNotification(reason: String): Notification =
        NotificationCompat.Builder(this, ALERT_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("AI 서버가 꺼졌습니다")
            .setContentText("비정상 종료 ($reason) · 눌러서 로그 확인")
            .setContentIntent(openAppIntent())
            .setOngoing(false)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_ERROR)
            .addAction(
                android.R.drawable.ic_menu_rotate,
                "다시 시작",
                serviceIntent(ACTION_START, 3, foreground = true)
            )
            .build()
}
