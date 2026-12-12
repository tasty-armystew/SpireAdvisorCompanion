package com.spireadvisor.companion

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.provider.Settings
import android.view.View
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    private val scope = CoroutineScope(Dispatchers.Main + Job())

    private lateinit var tvAppVersion: TextView
    private lateinit var tvRuntimeStatus: TextView
    private lateinit var tvServerStatus: TextView
    private lateinit var tvServerPrereq: TextView
    private lateinit var tvModelsVersion: TextView
    private lateinit var tvModelsInfo: TextView
    private lateinit var tvModVersion: TextView
    private lateinit var tvServerVersion: TextView
    private lateinit var tvModelsHistory: TextView
    private lateinit var tvModHistory: TextView
    private lateinit var tvServerHistory: TextView
    private lateinit var tvModInfo: TextView
    private lateinit var tvLog: TextView
    private lateinit var tvCopyLog: TextView
    private lateinit var scrollLog: ScrollView
    private lateinit var progressModels: ProgressBar

    private lateinit var btnToggleServer: MaterialButton
    private lateinit var btnLaunchGame: MaterialButton
    private lateinit var btnDownloadModels: MaterialButton
    private lateinit var btnDownloadMod: MaterialButton
    private lateinit var btnUpdateServer: MaterialButton
    private lateinit var btnImportModel: MaterialButton
    private lateinit var btnExtraModels: MaterialButton

    private var canUpdateModels = false
    private var canUpdateMod = false
    private var canUpdateServer = false
    private var pendingStartServerAfterPermission = false
    private var cachedAppUpdate: RuntimeManager.AppUpdateInfo? = null
    private var lastAppUpdateCheckMs = 0L

    /** Launchers this app can start, in order of preference. */
    private val launcherPackages = listOf(
        "com.megacrit.sts2re",
        "com.droiddeck.launcher",
        "com.game.sts2launcher.modmanager"
    )

    /** System file picker for model files the user downloaded themselves (for example Dread checkpoints). */
    private val pickModelFiles =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (uris.isNotEmpty()) importPickedModels(uris)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            setContentView(R.layout.activity_main)

            tvAppVersion = findViewById(R.id.tvAppVersion)
            tvRuntimeStatus = findViewById(R.id.tvRuntimeStatus)
            tvServerStatus = findViewById(R.id.tvServerStatus)
            tvServerPrereq = findViewById(R.id.tvServerPrereq)
            tvModelsVersion = findViewById(R.id.tvModelsVersion)
            tvModelsInfo = findViewById(R.id.tvModelsInfo)
            tvModVersion = findViewById(R.id.tvModVersion)
            tvServerVersion = findViewById(R.id.tvServerVersion)
            tvModelsHistory = findViewById(R.id.tvModelsHistory)
            tvModHistory = findViewById(R.id.tvModHistory)
            tvServerHistory = findViewById(R.id.tvServerHistory)
            tvModInfo = findViewById(R.id.tvModInfo)
            tvLog = findViewById(R.id.tvLog)
            tvCopyLog = findViewById(R.id.tvCopyLog)
            scrollLog = findViewById(R.id.scrollLog)
            progressModels = findViewById(R.id.progressModels)

            btnToggleServer = findViewById(R.id.btnToggleServer)
            btnLaunchGame = findViewById(R.id.btnLaunchGame)
            btnDownloadModels = findViewById(R.id.btnDownloadModels)
            btnDownloadMod = findViewById(R.id.btnDownloadMod)
            btnUpdateServer = findViewById(R.id.btnUpdateServer)
            btnImportModel = findViewById(R.id.btnImportModel)
            btnExtraModels = findViewById(R.id.btnExtraModels)

            tvAppVersion.text = "앱 업데이트 확인"
            AdvisorServerService.ensureChannel(this)
            requestPermissionsIfNeeded()
            setupClicks()
            setupBackExitHandler()
            if (savedInstanceState == null && !AdvisorServerService.isRunning.value) {
                AdvisorServerService.resetLogs()
            }
            refreshLocalLabels()
            initRuntime()
            observeState()
            checkAppUpdate(manual = false)
        } catch (t: Throwable) {
            val tv = TextView(this).apply {
                text = "앱 시작 오류:\n${t.stackTraceToString()}"
                setTextColor(Color.RED)
                setBackgroundColor(Color.BLACK)
                setPadding(32, 64, 32, 32)
            }
            setContentView(tv)
        }
    }

    private fun requestPermissionsIfNeeded() {
        val perms = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        ) {
            perms.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
        if (perms.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, perms.toTypedArray(), 100)
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 100 && AdvisorServerService.isRunning.value) {
            AdvisorServerService.refreshNotification(this)
        }
        if (requestCode == 101 && pendingStartServerAfterPermission) {
            pendingStartServerAfterPermission = false
            AdvisorServerService.start(this)
        }
    }

    private fun initRuntime() {
        updateServerButtonState(AdvisorServerService.isRunning.value)
        scope.launch {
            try {
                tvRuntimeStatus.text = "런타임 준비 중..."
                tvRuntimeStatus.setTextColor(Color.parseColor("#F9E2AF"))
                withContext(Dispatchers.IO) {
                    RuntimeManager.ensureExtracted(this@MainActivity) { msg ->
                        AdvisorServerService.appendLog(msg)
                        runOnUiThread {
                            if (msg.contains("%")) {
                                tvRuntimeStatus.text = msg.substringAfter("런타임 ").trim()
                            }
                        }
                    }
                }
                tvRuntimeStatus.text = "런타임 준비됨"
                tvRuntimeStatus.setTextColor(Color.parseColor("#A6E3A1"))
                refreshLocalLabels()
            } catch (t: Throwable) {
                tvRuntimeStatus.text = "런타임 오류 (터치해 재시도)"
                tvRuntimeStatus.setTextColor(Color.parseColor("#F38BA8"))
                AdvisorServerService.appendLog("초기화 실패: ${t.javaClass.simpleName}: ${t.message}")
                Toast.makeText(this@MainActivity, "런타임 준비 오류: ${t.message}", Toast.LENGTH_LONG).show()
                refreshLocalLabels()
            }
        }
    }

    private fun refreshLocalLabels() {
        val models = RuntimeManager.installedModels(this)
        if (models.isEmpty()) {
            tvModelsInfo.text = "설치된 모델: 없음"
            tvModelsInfo.setTextColor(Color.parseColor("#F38BA8"))
            canUpdateModels = true
            applyButtonState(btnDownloadModels, "최신 AI 모델 다운로드", "#CBA6F7", "#11111B")
        } else {
            val names = models.joinToString(", ") { it.name.substringBefore("-") }
            tvModelsInfo.text = "설치된 모델 (${models.size}개): $names"
            tvModelsInfo.setTextColor(Color.parseColor("#A6E3A1"))
            if (!canUpdateModels) {
                applyButtonState(btnDownloadModels, "업데이트 여부 확인", "#45475A", "#CDD6F4")
            }
        }
        val mTag = RuntimeManager.getLocalModelsTag(this)
        tvModelsVersion.text = if (mTag != null && models.isNotEmpty()) "설치됨 ($mTag)" else "미설치"
        tvModelsVersion.setTextColor(Color.parseColor("#A6ADC8"))

        val modTag = RuntimeManager.getLocalModTag(this)
        tvModVersion.text = if (modTag != null) "모드(.zip): 설치됨 ($modTag)" else "모드(.zip): 미설치"
        tvModVersion.setTextColor(Color.parseColor("#A6ADC8"))
        if (modTag == null) {
            canUpdateMod = true
            applyButtonState(btnDownloadMod, "최신 모드 받기", "#FAB387", "#11111B")
        } else if (!canUpdateMod) {
            applyButtonState(btnDownloadMod, "모드 업데이트 확인", "#45475A", "#CDD6F4")
        }

        val srvSha = RuntimeManager.getLocalServerSha(this)
        val serverInstalled = srvSha != null && RuntimeManager.serverScript(this).exists()
        if (!serverInstalled) {
            tvServerVersion.text = "서버 리소스: 미설치"
            tvServerVersion.setTextColor(Color.parseColor("#A6ADC8"))
            canUpdateServer = true
            applyButtonState(btnUpdateServer, "최신 서버 코드 받기", "#94E2D5", "#11111B")
        } else {
            tvServerVersion.text = "서버 리소스: 설치됨 ($srvSha)"
            tvServerVersion.setTextColor(Color.parseColor("#A6ADC8"))
            if (!canUpdateServer) {
                applyButtonState(btnUpdateServer, "서버 업데이트 확인", "#45475A", "#CDD6F4")
            }
        }
        updateServerButtonState(AdvisorServerService.isRunning.value)
    }

    private fun updateServerButtonState(running: Boolean) {
        if (running) {
            btnToggleServer.text = "AI 서버 끄기"
            btnToggleServer.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#F38BA8"))
            btnToggleServer.setTextColor(Color.parseColor("#11111B"))
            tvServerPrereq.text = "AI 추론 서버가 실행 중입니다. 앱을 닫아도 계속 돌며, 알림창에서 끌 수 있습니다."
            tvServerPrereq.setTextColor(Color.parseColor("#A6E3A1"))
            return
        }
        val missing = RuntimeManager.missingPrerequisites(this)
        btnToggleServer.text = "AI 서버 켜기"
        if (missing.isEmpty()) {
            btnToggleServer.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#89B4FA"))
            btnToggleServer.setTextColor(Color.parseColor("#11111B"))
            tvServerPrereq.text = "모든 준비 완료! AI 서버를 켤 수 있습니다."
            tvServerPrereq.setTextColor(Color.parseColor("#A6E3A1"))
        } else {
            btnToggleServer.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#45475A"))
            btnToggleServer.setTextColor(Color.parseColor("#7F849C"))
            tvServerPrereq.text = "비활성화 사유 — 미준비: ${missing.joinToString(", ")}"
            tvServerPrereq.setTextColor(Color.parseColor("#F9E2AF"))
        }
    }

    private fun applyButtonState(btn: MaterialButton, text: String, bgHex: String, fgHex: String) {
        btn.text = text
        btn.backgroundTintList = ColorStateList.valueOf(Color.parseColor(bgHex))
        btn.setTextColor(Color.parseColor(fgHex))
    }

    private fun checkUpdateFor(target: String) {
        setActionsEnabled(false)
        when (target) {
            "models" -> btnDownloadModels.text = "확인 중..."
            "mod" -> btnDownloadMod.text = "확인 중..."
            "server" -> btnUpdateServer.text = "확인 중..."
        }

        scope.launch {
            try {
                val status = withContext(Dispatchers.IO) {
                    RuntimeManager.checkUpdates(this@MainActivity)
                }

                when (target) {
                    "models" -> {
                        when {
                            status.modelsRemote == null -> {
                                tvModelsVersion.text = "조회 실패"
                                Toast.makeText(this@MainActivity, "모델 버전 조회 실패", Toast.LENGTH_SHORT).show()
                                applyButtonState(btnDownloadModels, "업데이트 여부 확인", "#45475A", "#CDD6F4")
                            }
                            status.modelsLocal == null || status.modelsUpdateAvailable -> {
                                canUpdateModels = true
                                val actionLabel = if (status.modelsLocal == null) "최신 AI 모델 다운로드" else "모델 업데이트"
                                tvModelsVersion.text = if (status.modelsLocal == null) {
                                    "미설치 → ${status.modelsRemote}"
                                } else {
                                    "업데이트 가능 (${status.modelsLocal} → ${status.modelsRemote})"
                                }
                                tvModelsVersion.setTextColor(Color.parseColor("#F9E2AF"))
                                applyButtonState(btnDownloadModels, actionLabel, "#CBA6F7", "#11111B")
                            }
                            else -> {
                                canUpdateModels = false
                                tvModelsVersion.text = "최신 (${status.modelsLocal})"
                                tvModelsVersion.setTextColor(Color.parseColor("#A6E3A1"))
                                applyButtonState(btnDownloadModels, "업데이트 여부 확인", "#45475A", "#CDD6F4")
                                Toast.makeText(this@MainActivity, "AI 모델이 이미 최신입니다 (${status.modelsLocal})", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                    "mod" -> {
                        when {
                            status.modRemote == null -> {
                                tvModVersion.text = "모드(.zip): 조회 실패"
                                Toast.makeText(this@MainActivity, "모드 버전 조회 실패", Toast.LENGTH_SHORT).show()
                                applyButtonState(btnDownloadMod, "모드 업데이트 확인", "#45475A", "#CDD6F4")
                            }
                            status.modLocal == null || status.modUpdateAvailable -> {
                                canUpdateMod = true
                                val actionLabel = if (status.modLocal == null) "최신 모드 받기" else "모드 업데이트"
                                tvModVersion.text = if (status.modLocal == null) {
                                    "모드(.zip): 미설치 → ${status.modRemote}"
                                } else {
                                    "모드(.zip): 업데이트 가능 (${status.modLocal} → ${status.modRemote})"
                                }
                                tvModVersion.setTextColor(Color.parseColor("#F9E2AF"))
                                applyButtonState(btnDownloadMod, actionLabel, "#FAB387", "#11111B")
                            }
                            else -> {
                                canUpdateMod = false
                                tvModVersion.text = "모드(.zip): 최신 (${status.modLocal})"
                                tvModVersion.setTextColor(Color.parseColor("#A6E3A1"))
                                applyButtonState(btnDownloadMod, "모드 업데이트 확인", "#45475A", "#CDD6F4")
                                Toast.makeText(this@MainActivity, "모드가 이미 최신입니다 (${status.modLocal})", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                    "server" -> {
                        when {
                            status.serverRemote == null -> {
                                tvServerVersion.text = "서버 리소스: 조회 실패"
                                Toast.makeText(this@MainActivity, "서버 버전 조회 실패", Toast.LENGTH_SHORT).show()
                                applyButtonState(btnUpdateServer, "서버 업데이트 확인", "#45475A", "#CDD6F4")
                            }
                            status.serverLocal == null || status.serverUpdateAvailable -> {
                                canUpdateServer = true
                                val actionLabel = if (status.serverLocal == null) "최신 서버 코드 받기" else "서버 업데이트"
                                tvServerVersion.text = if (status.serverLocal == null) {
                                    "서버 리소스: 미설치 → ${status.serverRemote}"
                                } else {
                                    "서버 리소스: 업데이트 가능 (${status.serverLocal} → ${status.serverRemote})"
                                }
                                tvServerVersion.setTextColor(Color.parseColor("#F9E2AF"))
                                applyButtonState(btnUpdateServer, actionLabel, "#94E2D5", "#11111B")
                            }
                            else -> {
                                canUpdateServer = false
                                tvServerVersion.text = "서버 리소스: 최신 (${status.serverLocal})"
                                tvServerVersion.setTextColor(Color.parseColor("#A6E3A1"))
                                applyButtonState(btnUpdateServer, "서버 업데이트 확인", "#45475A", "#CDD6F4")
                                Toast.makeText(this@MainActivity, "서버 리소스가 이미 최신입니다 (${status.serverLocal})", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                AdvisorServerService.appendLog("업데이트 확인 오류: ${e.message}")
                Toast.makeText(this@MainActivity, "확인 실패: ${e.message}", Toast.LENGTH_SHORT).show()
            } finally {
                setActionsEnabled(true)
            }
        }
    }

    private fun observeState() {
        scope.launch {
            AdvisorServerService.state.collectLatest { state ->
                val (label, color) = when (state) {
                    AdvisorServerService.ServerState.READY -> "● 실행 중" to "#A6E3A1"
                    AdvisorServerService.ServerState.STARTING -> "● 시작 중…" to "#F9E2AF"
                    AdvisorServerService.ServerState.DEAD -> "● 비정상 종료" to "#F38BA8"
                    AdvisorServerService.ServerState.STOPPED -> "● 정지됨" to "#A6ADC8"
                }
                tvServerStatus.text = label
                tvServerStatus.setTextColor(Color.parseColor(color))
                updateServerButtonState(
                    state == AdvisorServerService.ServerState.STARTING ||
                        state == AdvisorServerService.ServerState.READY
                )
            }
        }
        scope.launch {
            AdvisorServerService.logLines.collectLatest { lines ->
                tvLog.text = lines.joinToString("\n")
                scrollLog.post { scrollLog.fullScroll(View.FOCUS_DOWN) }
            }
        }
    }

    private fun setupClicks() {
        tvAppVersion.setOnClickListener {
            val cached = cachedAppUpdate
            if (cached != null) {
                showUpdatePrompt(cached)
            } else {
                openReleasePicker()
            }
        }

        tvCopyLog.setOnClickListener {
            val text = tvLog.text?.toString().orEmpty()
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("SpireAdvisorLog", text))
            Toast.makeText(this, "서버 로그를 클립보드에 복사했습니다.", Toast.LENGTH_SHORT).show()
        }

        tvRuntimeStatus.setOnClickListener {
            if (!RuntimeManager.isRuntimeReady(this)) {
                initRuntime()
            }
        }

        btnToggleServer.setOnClickListener {
            if (AdvisorServerService.isRunning.value) {
                AdvisorServerService.stop(this)
            } else {
                val missing = RuntimeManager.missingPrerequisites(this)
                if (missing.isNotEmpty()) {
                    Toast.makeText(
                        this,
                        "먼저 준비가 필요합니다: ${missing.joinToString(", ")}",
                        Toast.LENGTH_LONG
                    ).show()
                    if (!RuntimeManager.isRuntimeReady(this)) {
                        initRuntime()
                    }
                    return@setOnClickListener
                }
                if (Build.VERSION.SDK_INT >= 33 &&
                    ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                ) {
                    pendingStartServerAfterPermission = true
                    ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 101)
                    return@setOnClickListener
                }
                AdvisorServerService.start(this)
            }
        }

        btnLaunchGame.setOnClickListener {
            if (!AdvisorServerService.isRunning.value && RuntimeManager.missingPrerequisites(this).isEmpty()) {
                AdvisorServerService.start(this)
            }
            var launched = false
            for (pkg in launcherPackages) {
                val intent = packageManager.getLaunchIntentForPackage(pkg)
                if (intent != null) {
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    startActivity(intent)
                    launched = true
                    break
                }
            }
            if (!launched) {
                Toast.makeText(this, "설치된 STS2 런처를 찾을 수 없습니다. 런처를 직접 실행해 주세요.", Toast.LENGTH_LONG).show()
            }
        }

        btnDownloadModels.setOnClickListener {
            if (!canUpdateModels) {
                checkUpdateFor("models")
                return@setOnClickListener
            }
            performModelsDownload(null)
        }

        btnDownloadMod.setOnClickListener {
            if (!canUpdateMod) {
                checkUpdateFor("mod")
                return@setOnClickListener
            }
            performModDownload(null)
        }

        btnUpdateServer.setOnClickListener {
            if (!canUpdateServer) {
                checkUpdateFor("server")
                return@setOnClickListener
            }
            performServerUpdate(null)
        }

        btnImportModel.setOnClickListener { pickModelFiles.launch(arrayOf("*/*")) }
        btnExtraModels.setOnClickListener { openExtraModelsPicker() }
        tvModelsInfo.setOnClickListener { openModelManager() }

        tvModelsHistory.setOnClickListener { openModelsHistoryPicker() }
        tvModHistory.setOnClickListener { openModHistoryPicker() }
        tvServerHistory.setOnClickListener { openServerHistoryPicker() }
    }

    private fun ensureServerStoppedThen(action: () -> Unit) {
        if (!AdvisorServerService.isRunning.value) {
            action()
            return
        }
        if (isFinishing || isDestroyed) return
        AlertDialog.Builder(this)
            .setTitle("AI 서버 실행 중")
            .setMessage("계속 진행하려면 실행 중인 AI 서버를 꺼야 합니다.\n서버를 끄고 계속 진행할까요?")
            .setNegativeButton("취소", null)
            .setPositiveButton("서버 끄고 진행") { _, _ ->
                AdvisorServerService.stop(this)
                scope.launch {
                    kotlinx.coroutines.delay(500)
                    action()
                }
            }
            .show()
    }

    private fun performModelsDownload(targetTag: String?) {
        ensureServerStoppedThen {
            setActionsEnabled(false)
            progressModels.visibility = View.VISIBLE
            progressModels.progress = 0
            scope.launch {
                try {
                    val count = withContext(Dispatchers.IO) {
                        RuntimeManager.downloadLatestModels(this@MainActivity, targetTag) { pct, msg ->
                            runOnUiThread {
                                progressModels.progress = pct
                                tvModelsInfo.text = msg
                            }
                        }
                    }
                    canUpdateModels = false
                    applyButtonState(btnDownloadModels, "업데이트 여부 확인", "#45475A", "#CDD6F4")
                    AdvisorServerService.appendLog("AI 모델 ${count}개 설치 완료! (${targetTag ?: "최신"})")
                    Toast.makeText(this@MainActivity, "모델 ${count}개 다운로드 완료!", Toast.LENGTH_SHORT).show()
                } catch (e: Exception) {
                    AdvisorServerService.appendLog("모델 다운로드 오류: ${e.message}")
                    Toast.makeText(this@MainActivity, "오류: ${e.message}", Toast.LENGTH_LONG).show()
                } finally {
                    progressModels.visibility = View.GONE
                    setActionsEnabled(true)
                    refreshLocalLabels()
                }
            }
        }
    }

    private fun performModDownload(targetTag: String?) {
        ensureServerStoppedThen {
            setActionsEnabled(false)
            scope.launch {
                try {
                    val fileName = withContext(Dispatchers.IO) {
                        RuntimeManager.downloadLatestModToDownloads(this@MainActivity, targetTag) { _, msg ->
                            runOnUiThread { tvModInfo.text = msg }
                        }
                    }
                    canUpdateMod = false
                    applyButtonState(btnDownloadMod, "모드 업데이트 확인", "#45475A", "#CDD6F4")
                    tvModInfo.text = "Download 폴더에 저장됨: $fileName (STS2 런처에서 추가)"
                    AdvisorServerService.appendLog("모드 다운로드 완료: Download/$fileName")
                    Toast.makeText(this@MainActivity, "Download/$fileName 저장 완료!", Toast.LENGTH_LONG).show()
                    refreshLocalLabels()
                } catch (e: Exception) {
                    AdvisorServerService.appendLog("모드 다운로드 오류: ${e.message}")
                    Toast.makeText(this@MainActivity, "오류: ${e.message}", Toast.LENGTH_LONG).show()
                } finally {
                    setActionsEnabled(true)
                }
            }
        }
    }

    private fun displayNameOf(uri: Uri): String? = runCatching {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()

    private fun importPickedModels(uris: List<Uri>) {
        setActionsEnabled(false)
        tvModelsInfo.text = "모델 파일 가져오는 중..."
        scope.launch {
            var imported = 0
            for (uri in uris) {
                val name = displayNameOf(uri)
                try {
                    val saved = withContext(Dispatchers.IO) {
                        RuntimeManager.importModel(this@MainActivity, uri, name)
                    }
                    imported++
                    AdvisorServerService.appendLog("모델 가져오기 완료: $saved")
                } catch (e: Exception) {
                    AdvisorServerService.appendLog("모델 가져오기 실패 (${name ?: uri}): ${e.message}")
                    Toast.makeText(this@MainActivity, "가져오기 실패: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
            setActionsEnabled(true)
            refreshLocalLabels()
            if (imported > 0) {
                Toast.makeText(this@MainActivity, "모델 ${imported}개를 가져왔습니다. 서버는 실행 중에도 새 모델을 인식합니다.", Toast.LENGTH_LONG).show()
            }
        }
    }

    /** Checkpoints upstream attached to mod releases rather than a SpireNet release (Dread mode lives here). */
    private fun openExtraModelsPicker() {
        Toast.makeText(this, "추가 모델 목록 조회 중...", Toast.LENGTH_SHORT).show()
        setActionsEnabled(false)
        scope.launch {
            try {
                val installed = RuntimeManager.installedModels(this@MainActivity).map { it.name }.toSet()
                val extras = withContext(Dispatchers.IO) { RuntimeManager.fetchExtraModels() }
                if (extras.isEmpty()) {
                    Toast.makeText(this@MainActivity, "추가로 받을 수 있는 모델이 없습니다.", Toast.LENGTH_SHORT).show()
                    return@launch
                }
                val labels = extras.map { m ->
                    val mark = if (m.name in installed) " (설치됨)" else ""
                    "${m.name}$mark · ${m.tag}"
                }.toTypedArray()
                if (!isFinishing && !isDestroyed) {
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("추가 모델 받기 (Dread 등)")
                        .setItems(labels) { _, which -> downloadExtraModel(extras[which]) }
                        .setNegativeButton("닫기", null)
                        .show()
                }
            } catch (e: Exception) {
                Toast.makeText(this@MainActivity, "조회 실패: ${e.message}", Toast.LENGTH_SHORT).show()
            } finally {
                setActionsEnabled(true)
            }
        }
    }

    private fun downloadExtraModel(model: RuntimeManager.ExtraModel) {
        setActionsEnabled(false)
        progressModels.visibility = View.VISIBLE
        progressModels.progress = 0
        scope.launch {
            try {
                val saved = withContext(Dispatchers.IO) {
                    RuntimeManager.downloadExtraModel(this@MainActivity, model) { pct ->
                        runOnUiThread {
                            progressModels.progress = pct
                            tvModelsInfo.text = "${model.name} 다운로드 중... $pct%"
                        }
                    }
                }
                AdvisorServerService.appendLog("추가 모델 설치 완료: $saved (${model.tag})")
                Toast.makeText(this@MainActivity, "$saved 설치 완료!", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                AdvisorServerService.appendLog("추가 모델 다운로드 오류: ${e.message}")
                Toast.makeText(this@MainActivity, "오류: ${e.message}", Toast.LENGTH_LONG).show()
            } finally {
                progressModels.visibility = View.GONE
                setActionsEnabled(true)
                refreshLocalLabels()
            }
        }
    }

    /** Lists every installed model file and lets the user delete one. */
    private fun openModelManager() {
        val models = RuntimeManager.installedModels(this)
        if (models.isEmpty() || isFinishing || isDestroyed) return
        val managed = RuntimeManager.managedModelNames(this)
        val labels = models.map { f ->
            val origin = if (f.name in managed) "릴리스" else "직접 추가"
            "${f.name} · ${f.length() / (1024 * 1024)}MB · $origin"
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("설치된 모델 (눌러서 삭제)")
            .setItems(labels) { _, which ->
                val target = models[which]
                AlertDialog.Builder(this)
                    .setTitle("모델 삭제")
                    .setMessage("${target.name} 을(를) 삭제할까요?")
                    .setNegativeButton("취소", null)
                    .setPositiveButton("삭제") { _, _ ->
                        RuntimeManager.deleteModel(this, target.name)
                        AdvisorServerService.appendLog("모델 삭제: ${target.name}")
                        refreshLocalLabels()
                    }
                    .show()
            }
            .setNegativeButton("닫기", null)
            .show()
    }

    private fun performServerUpdate(targetSha: String?) {
        ensureServerStoppedThen {
            setActionsEnabled(false)
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        RuntimeManager.updateServerCode(this@MainActivity, targetSha) { _, msg ->
                            runOnUiThread { tvModInfo.text = msg }
                        }
                    }
                    canUpdateServer = false
                    applyButtonState(btnUpdateServer, "서버 업데이트 확인", "#45475A", "#CDD6F4")
                    val installedLabel = RuntimeManager.getLocalServerSha(this@MainActivity) ?: (targetSha ?: "최신")
                    tvModInfo.text = "서버 리소스 반영 완료! ($installedLabel)"
                    AdvisorServerService.appendLog("SpireAdvisor 서버 리소스 반영 완료! ($installedLabel)")
                    Toast.makeText(this@MainActivity, "서버 리소스 업데이트 완료!", Toast.LENGTH_SHORT).show()
                    refreshLocalLabels()
                } catch (e: Exception) {
                    AdvisorServerService.appendLog("서버 업데이트 오류: ${e.message}")
                    Toast.makeText(this@MainActivity, "오류: ${e.message}", Toast.LENGTH_LONG).show()
                } finally {
                    setActionsEnabled(true)
                }
            }
        }
    }

    private fun openModelsHistoryPicker() {
        val current = RuntimeManager.getLocalModelsTag(this)
        Toast.makeText(this, "모델 버전 목록 조회 중...", Toast.LENGTH_SHORT).show()
        scope.launch {
            try {
                val tags = withContext(Dispatchers.IO) {
                    RuntimeManager.fetchRepoReleaseTags("YuuLuo/spirenet")
                }
                if (tags.isEmpty()) {
                    Toast.makeText(this@MainActivity, "버전 목록이 비어 있습니다.", Toast.LENGTH_SHORT).show()
                    return@launch
                }
                val labels = tags.map { t -> if (t == current) "$t (현재)" else t }.toTypedArray()
                if (!isFinishing && !isDestroyed) {
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("AI 모델 버전 선택")
                        .setItems(labels) { _, which -> performModelsDownload(tags[which]) }
                        .setNegativeButton("닫기", null)
                        .show()
                }
            } catch (e: Exception) {
                Toast.makeText(this@MainActivity, "조회 실패: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun openModHistoryPicker() {
        val current = RuntimeManager.getLocalModTag(this)
        Toast.makeText(this, "모드 버전 목록 조회 중...", Toast.LENGTH_SHORT).show()
        scope.launch {
            try {
                val tags = withContext(Dispatchers.IO) {
                    RuntimeManager.fetchRepoReleaseTags("YuuLuo/spire-advisor")
                }
                if (tags.isEmpty()) {
                    Toast.makeText(this@MainActivity, "버전 목록이 비어 있습니다.", Toast.LENGTH_SHORT).show()
                    return@launch
                }
                val labels = tags.map { t -> if (t == current) "$t (현재)" else t }.toTypedArray()
                if (!isFinishing && !isDestroyed) {
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("SpireAdvisor 모드 버전 선택")
                        .setItems(labels) { _, which -> performModDownload(tags[which]) }
                        .setNegativeButton("닫기", null)
                        .show()
                }
            } catch (e: Exception) {
                Toast.makeText(this@MainActivity, "조회 실패: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun openServerHistoryPicker() {
        val current = RuntimeManager.getLocalServerSha(this)
        Toast.makeText(this, "서버 커밋 목록 조회 중...", Toast.LENGTH_SHORT).show()
        scope.launch {
            try {
                val commits = withContext(Dispatchers.IO) {
                    RuntimeManager.fetchRecentServerCommits()
                }
                if (commits.isEmpty()) {
                    Toast.makeText(this@MainActivity, "커밋 목록이 비어 있습니다.", Toast.LENGTH_SHORT).show()
                    return@launch
                }
                val labels = commits.map { (sha, title) ->
                    val mark = if (sha == current) " (현재)" else ""
                    "$sha$mark · $title"
                }.toTypedArray()
                if (!isFinishing && !isDestroyed) {
                    val adapter = object : android.widget.ArrayAdapter<String>(
                        this@MainActivity,
                        android.R.layout.select_dialog_item,
                        labels
                    ) {
                        override fun getView(
                            position: Int,
                            convertView: android.view.View?,
                            parent: android.view.ViewGroup
                        ): android.view.View {
                            val v = super.getView(position, convertView, parent)
                            (v as? TextView)?.apply {
                                isSingleLine = true
                                ellipsize = android.text.TextUtils.TruncateAt.END
                                textSize = 15f
                            }
                            return v
                        }
                    }
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("서버 리소스 버전 선택")
                        .setAdapter(adapter) { _, which -> performServerUpdate(commits[which].first) }
                        .setNegativeButton("닫기", null)
                        .show()
                }
            } catch (e: Exception) {
                Toast.makeText(this@MainActivity, "조회 실패: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun setActionsEnabled(enabled: Boolean) {
        btnDownloadModels.isEnabled = enabled
        btnDownloadMod.isEnabled = enabled
        btnUpdateServer.isEnabled = enabled
        btnImportModel.isEnabled = enabled
        btnExtraModels.isEnabled = enabled
        val chipAlpha = if (enabled) 1.0f else 0.45f
        tvModelsHistory.isEnabled = enabled
        tvModHistory.isEnabled = enabled
        tvServerHistory.isEnabled = enabled
        tvModelsHistory.alpha = chipAlpha
        tvModHistory.alpha = chipAlpha
        tvServerHistory.alpha = chipAlpha
    }

    private fun getCurrentAppVersion(): String {
        return runCatching {
            packageManager.getPackageInfo(packageName, 0).versionName ?: "0.0.0"
        }.getOrDefault("0.0.0")
    }

    private fun setupBackExitHandler() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (isFinishing || isDestroyed) return
                if (!AdvisorServerService.isRunning.value) {
                    AdvisorServerService.resetLogs()
                    finishAndRemoveTask()
                    return
                }
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("AI 서버 실행 중")
                    .setMessage("앱을 닫아도 서버는 계속 실행됩니다.\n상단 알림창의 [서버 끄기]로 언제든 끌 수 있습니다.")
                    .setNeutralButton("취소", null)
                    .setNegativeButton("서버 끄고 종료") { _, _ ->
                        AdvisorServerService.stop(this@MainActivity, clearLogs = true)
                        finishAndRemoveTask()
                    }
                    .setPositiveButton("앱만 닫기") { _, _ -> moveTaskToBack(true) }
                    .show()
            }
        })
    }

    override fun onResume() {
        super.onResume()
        val now = System.currentTimeMillis()
        if (now - lastAppUpdateCheckMs > 10 * 60 * 1000L) {
            checkAppUpdate(manual = false)
        }
    }

    private fun checkAppUpdate(manual: Boolean) {
        lastAppUpdateCheckMs = System.currentTimeMillis()
        val currentVer = getCurrentAppVersion()
        if (manual) {
            tvAppVersion.text = "확인 중..."
            Toast.makeText(this, "앱 업데이트 확인 중...", Toast.LENGTH_SHORT).show()
        }
        scope.launch {
            val info = runCatching {
                withContext(Dispatchers.IO) {
                    RuntimeManager.checkAppUpdate(currentVer)
                }
            }.getOrNull()

            if (info == null) {
                cachedAppUpdate = null
                tvAppVersion.text = "앱 업데이트 확인"
                tvAppVersion.setBackgroundResource(R.drawable.bg_chip_button)
                tvAppVersion.setTextColor(Color.parseColor("#89B4FA"))
                if (manual) {
                    Toast.makeText(this@MainActivity, "최신 버전입니다 (v$currentVer)", Toast.LENGTH_SHORT).show()
                }
                return@launch
            }

            cachedAppUpdate = info
            tvAppVersion.text = "앱 업데이트 있음"
            tvAppVersion.setBackgroundResource(R.drawable.bg_chip_button_highlight)
            tvAppVersion.setTextColor(Color.parseColor("#11111B"))
            if (manual) {
                showUpdatePrompt(info)
            }
        }
    }

    private fun openReleasePicker() {
        val currentVer = getCurrentAppVersion()
        tvAppVersion.text = "목록 조회 중..."
        scope.launch {
            try {
                val allReleases = withContext(Dispatchers.IO) {
                    RuntimeManager.fetchAppReleases()
                }
                val upgradable = allReleases.filter { (tag, _) ->
                    RuntimeManager.isNewerVersion(tag, currentVer)
                }
                tvAppVersion.text = "앱 업데이트 확인"
                tvAppVersion.setBackgroundResource(R.drawable.bg_chip_button)
                tvAppVersion.setTextColor(Color.parseColor("#89B4FA"))
                if (upgradable.isEmpty()) {
                    Toast.makeText(this@MainActivity, "현재 최신 버전입니다 (v$currentVer)", Toast.LENGTH_SHORT).show()
                    return@launch
                }
                val labels = upgradable.map { (tag, isBeta) ->
                    val kind = if (isBeta) "베타" else "정식"
                    "$tag [$kind]"
                }.toTypedArray()

                if (!isFinishing && !isDestroyed) {
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("업데이트 가능한 버전 (현재: v$currentVer)")
                        .setItems(labels) { _, which ->
                            val (selectedTag, _) = upgradable[which]
                            installSelectedTag(selectedTag)
                        }
                        .setNegativeButton("닫기", null)
                        .show()
                }
            } catch (e: Exception) {
                tvAppVersion.text = "앱 업데이트 확인"
                Toast.makeText(this@MainActivity, "목록 조회 실패: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun installSelectedTag(tag: String) {
        tvAppVersion.text = "링크 확인 중..."
        scope.launch {
            try {
                val info = withContext(Dispatchers.IO) {
                    RuntimeManager.fetchApkForTag(tag)
                }
                if (info == null) {
                    tvAppVersion.text = "앱 업데이트 확인"
                    Toast.makeText(this@MainActivity, "$tag 에서 APK 파일을 찾지 못했습니다.", Toast.LENGTH_SHORT).show()
                    return@launch
                }
                downloadAndInstallApk(info)
            } catch (e: Exception) {
                tvAppVersion.text = "앱 업데이트 확인"
                Toast.makeText(this@MainActivity, "오류: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun showUpdatePrompt(info: RuntimeManager.AppUpdateInfo) {
        val currentVer = getCurrentAppVersion()
        if (!isFinishing && !isDestroyed) {
            AlertDialog.Builder(this@MainActivity)
                .setTitle("새 버전 업데이트 (${info.versionTag})")
                .setMessage("현재 버전: v$currentVer\n새 버전(${info.versionTag})이 있습니다. 지금 다운로드하여 설치할까요?")
                .setNegativeButton("나중에", null)
                .setPositiveButton("업데이트") { _, _ ->
                    downloadAndInstallApk(info)
                }
                .show()
        }
    }

    private fun downloadAndInstallApk(info: RuntimeManager.AppUpdateInfo) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !packageManager.canRequestPackageInstalls()) {
            Toast.makeText(this, "앱 설치 권한을 허용한 뒤 다시 시도해 주세요.", Toast.LENGTH_LONG).show()
            startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                    data = Uri.parse("package:$packageName")
                }
            )
            return
        }

        tvAppVersion.text = "다운로드 중..."
        AdvisorServerService.appendLog("앱 업데이트 다운로드 중 (${info.versionTag})...")
        scope.launch {
            try {
                var lastPct = -10
                val apkFile = withContext(Dispatchers.IO) {
                    RuntimeManager.downloadApkUpdate(this@MainActivity, info.apkUrl, info.apkName) { pct ->
                        if (pct - lastPct >= 20 || pct == 100) {
                            lastPct = pct
                            runOnUiThread { tvAppVersion.text = "받기 $pct%" }
                        }
                    }
                }
                tvAppVersion.text = "업데이트: ${info.versionTag}"
                val uri = FileProvider.getUriForFile(
                    this@MainActivity,
                    "$packageName.fileprovider",
                    apkFile
                )
                val installIntent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                startActivity(installIntent)
            } catch (e: Exception) {
                tvAppVersion.text = "앱 업데이트 확인"
                AdvisorServerService.appendLog("앱 업데이트 실패: ${e.message}")
                Toast.makeText(this@MainActivity, "업데이트 실패: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        scope.cancel()
    }
}
