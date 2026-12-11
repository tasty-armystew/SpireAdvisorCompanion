package com.spireadvisor.companion

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.BufferedReader
import java.io.InputStreamReader
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class AdvisorServerService : Service() {

    companion object {
        const val ACTION_START = "com.spireadvisor.companion.START"
        const val ACTION_STOP = "com.spireadvisor.companion.STOP"
        const val ACTION_STOP_CLEAR = "com.spireadvisor.companion.STOP_CLEAR"
        const val ACTION_REFRESH_NOTIF = "com.spireadvisor.companion.REFRESH_NOTIF"
        private const val CHANNEL_ID = "spire_advisor_server"
        private const val NOTIF_ID = 47800

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning

        private val _logLines = MutableStateFlow(listOf("서버 대기 중...\n"))
        val logLines: StateFlow<List<String>> = _logLines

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
                val ch = NotificationChannel(
                    CHANNEL_ID,
                    "SpireAdvisor AI 서버",
                    NotificationManager.IMPORTANCE_LOW
                )
                nm.createNotificationChannel(ch)
            }
        }
    }

    private var serverProcess: Process? = null
    private var readerThread: Thread? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP, ACTION_STOP_CLEAR -> {
                val clear = intent?.action == ACTION_STOP_CLEAR
                stopServer()
                stopSelf()
                if (clear) {
                    resetLogs()
                }
                return START_NOT_STICKY
            }
            ACTION_REFRESH_NOTIF -> {
                startForegroundCompat()
                val nm = getSystemService(NotificationManager::class.java)
                nm.notify(NOTIF_ID, buildNotification("AI 추론 서버 실행 중 (127.0.0.1:47800)"))
            }
            ACTION_START, null -> {
                startForegroundCompat()
                startServer()
            }
        }
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        stopServer()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    private fun startForegroundCompat() {
        val notif = buildNotification("AI 추론 서버 실행 중 (127.0.0.1:47800)")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun startServer() {
        if (serverProcess != null) {
            appendLog("이미 서버가 실행 중입니다.")
            return
        }
        Thread {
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

                if (!pythonBin.exists()) {
                    appendLog("오류: Python 실행 파일이 없습니다 (${pythonBin.absolutePath})")
                    stopSelf()
                    return@Thread
                }

                val models = RuntimeManager.installedModels(this)
                appendLog("서버 시작 중... (설치된 모델 ${models.size}개)")
                if (models.isEmpty()) {
                    appendLog("경고: models 폴더에 .pt 파일이 없습니다. 먼저 [최신 AI 모델 다운로드]를 눌러주세요.")
                }

                val pb = ProcessBuilder(
                    pythonBin.absolutePath,
                    script.absolutePath,
                    "--models-dir", modelsDir.absolutePath,
                    "--vocab-dir", vocabDir.absolutePath,
                    "--port", "47800",
                    "--host", "127.0.0.1"
                )
                pb.directory(advRoot)
                pb.redirectErrorStream(true)

                val env = pb.environment()
                val libDir = "${pyRoot.absolutePath}/lib"
                env["LD_LIBRARY_PATH"] = libDir
                env["PYTHONHOME"] = pyRoot.absolutePath
                env["PYTHONPATH"] = "$libDir/python3.14:$libDir/python3.14/site-packages:${advRoot.absolutePath}/server"
                env["TMPDIR"] = cacheDir.absolutePath
                env["HOME"] = filesDir.absolutePath
                env["PYTHONUNBUFFERED"] = "1"
                env["OMP_NUM_THREADS"] = "4"

                val proc = pb.start()
                serverProcess = proc
                _isRunning.value = true
                val nm = getSystemService(NotificationManager::class.java)
                nm.notify(NOTIF_ID, buildNotification("AI 추론 서버 실행 중 (127.0.0.1:47800)"))

                val reader = BufferedReader(InputStreamReader(proc.inputStream))
                var line: String?
                while (reader.readLine().also { line = it } != null) {
                    line?.let { appendLog(it) }
                }

                val exitCode = proc.waitFor()
                appendLog("서버 종료됨 (exit code: $exitCode)")
            } catch (e: Exception) {
                appendLog("서버 실행 오류: ${e.message}")
            } finally {
                serverProcess = null
                _isRunning.value = false
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }.also {
            readerThread = it
            it.start()
        }
    }

    private fun stopServer() {
        appendLog("AI 서버 종료 요청...")
        serverProcess?.let { proc ->
            proc.destroy()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && proc.isAlive) {
                proc.destroyForcibly()
            }
        }
        serverProcess = null
        _isRunning.value = false
    }

    override fun onDestroy() {
        stopServer()
        super.onDestroy()
    }

    private fun buildNotification(content: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val openPending = PendingIntent.getActivity(
            this, 0, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, AdvisorServerService::class.java).setAction(ACTION_STOP)
        val stopPending = PendingIntent.getService(
            this, 1, stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("SpireAdvisor 도우미")
            .setContentText(content)
            .setContentIntent(openPending)
            .setOngoing(true)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "서버 끄기", stopPending)
            .build()
    }
}
