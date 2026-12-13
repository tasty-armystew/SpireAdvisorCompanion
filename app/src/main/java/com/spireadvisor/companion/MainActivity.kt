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
    private lateinit var tvLauncherManager: TextView
    private lateinit var tvModelsVersion: TextView
    private lateinit var tvModelsInfo: TextView
    private lateinit var tvModelManager: TextView
    private lateinit var tvServerVersion: TextView
    private lateinit var tvModelsHistory: TextView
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

    private var canUpdateModels = false
    private var canUpdateServer = false
    private var pendingStartServerAfterPermission = false
    private var cachedAppUpdate: RuntimeManager.AppUpdateInfo? = null
    private var lastAppUpdateCheckMs = 0L

    /** Launchers this app can start, in order of preference. */
    private val launcherPackages = listOf(
        "com.megacrit.sts2re",
        "com.game.sts2launcher.modmanager",
        "com.droiddeck.launcher"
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
            tvLauncherManager = findViewById(R.id.tvLauncherManager)
            tvModelsVersion = findViewById(R.id.tvModelsVersion)
            tvModelsInfo = findViewById(R.id.tvModelsInfo)
            tvModelManager = findViewById(R.id.tvModelManager)
            tvServerVersion = findViewById(R.id.tvServerVersion)
            tvModelsHistory = findViewById(R.id.tvModelsHistory)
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

            tvAppVersion.text = "앱 업데이트 확인"
            AdvisorServerService.ensureChannel(this)
            requestPermissionsIfNeeded()
            setupClicks()
            setupBackExitHandler()
            if (savedInstanceState == null && !AdvisorServerService.isRunning.value) {
                AdvisorServerService.resetLogs()
                AdvisorServerService.clearStaleNotification(this)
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
        val mTag = RuntimeManager.getLocalModelsTag(this)
        tvModelsInfo.visibility = View.GONE
        if (models.isEmpty()) {
            tvModelsVersion.text = "미설치"
            tvModelsVersion.setTextColor(Color.parseColor("#A6ADC8"))
            canUpdateModels = true
            applyButtonState(btnDownloadModels, "최신 모델 받기", "#CBA6F7", "#11111B")
        } else {
            tvModelsVersion.text = if (mTag != null) "설치됨 ($mTag)" else "설치됨 (${models.size}개)"
            tvModelsVersion.setTextColor(Color.parseColor("#A6ADC8"))
            if (!canUpdateModels) {
                applyButtonState(btnDownloadModels, "업데이트 확인", "#45475A", "#CDD6F4")
            }
        }

        val srvSha = RuntimeManager.getLocalServerSha(this)
        val serverInstalled = srvSha != null && RuntimeManager.serverScript(this).exists()
        if (!canUpdateServer) {
            tvModInfo.visibility = View.GONE
        }
        if (!serverInstalled) {
            tvServerVersion.text = "미설치"
            tvServerVersion.setTextColor(Color.parseColor("#A6ADC8"))
            canUpdateServer = true
            applyButtonState(btnUpdateServer, "최신 서버 받기", "#94E2D5", "#11111B")
        } else {
            tvServerVersion.text = "설치됨 ($srvSha)"
            tvServerVersion.setTextColor(Color.parseColor("#A6ADC8"))
            if (!canUpdateServer) {
                applyButtonState(btnUpdateServer, "업데이트 확인", "#45475A", "#CDD6F4")
            }
        }
        applyButtonState(btnDownloadMod, "모드 내보내기", "#45475A", "#CDD6F4")
        updateServerButtonState(AdvisorServerService.isRunning.value)
    }

    private fun customLauncherPackages(): Set<String> =
        getSharedPreferences("spire_companion_prefs", Context.MODE_PRIVATE)
            .getStringSet("custom_launcher_pkgs", null)?.toSet() ?: emptySet()

    private fun installedLaunchers(): List<Pair<String, String>> {
        val candidates = (launcherPackages + customLauncherPackages().sorted()).distinct()
        return candidates.mapNotNull { pkg ->
            if (packageManager.getLaunchIntentForPackage(pkg) == null) {
                null
            } else {
                val label = runCatching {
                    val info = packageManager.getApplicationInfo(pkg, 0)
                    packageManager.getApplicationLabel(info).toString()
                }.getOrDefault(pkg)
                pkg to label
            }
        }
    }

    private fun refreshLauncherHint() = Unit

    private fun updateServerButtonState(running: Boolean) {
        if (running) {
            btnToggleServer.text = "AI 서버 끄기"
            btnToggleServer.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#F38BA8"))
            btnToggleServer.setTextColor(Color.parseColor("#11111B"))
            tvServerPrereq.text = "AI 추론 서버가 동작 중입니다."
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
            tvServerPrereq.text = "미준비: ${missing.joinToString(", ")}"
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
                                tvModelsInfo.visibility = View.GONE
                                Toast.makeText(this@MainActivity, "모델 버전 조회 실패", Toast.LENGTH_SHORT).show()
                                applyButtonState(btnDownloadModels, "업데이트 확인", "#45475A", "#CDD6F4")
                            }
                            status.modelsLocal == null || status.modelsUpdateAvailable -> {
                                canUpdateModels = true
                                val actionLabel = if (status.modelsLocal == null) "최신 모델 받기" else "모델 업데이트"
                                tvModelsVersion.text = if (status.modelsLocal == null) "미설치" else "설치됨 (${status.modelsLocal})"
                                tvModelsVersion.setTextColor(Color.parseColor("#F9E2AF"))
                                tvModelsInfo.text = if (status.modelsLocal == null) {
                                    "최신 버전(${status.modelsRemote})을 받을 수 있습니다."
                                } else {
                                    "업데이트 가능: ${status.modelsLocal} → ${status.modelsRemote}"
                                }
                                tvModelsInfo.setTextColor(Color.parseColor("#F9E2AF"))
                                tvModelsInfo.visibility = View.VISIBLE
                                applyButtonState(btnDownloadModels, actionLabel, "#CBA6F7", "#11111B")
                            }
                            else -> {
                                canUpdateModels = false
                                tvModelsVersion.text = "최신 (${status.modelsLocal})"
                                tvModelsVersion.setTextColor(Color.parseColor("#A6E3A1"))
                                tvModelsInfo.visibility = View.GONE
                                applyButtonState(btnDownloadModels, "업데이트 확인", "#45475A", "#CDD6F4")
                                Toast.makeText(this@MainActivity, "AI 모델이 이미 최신입니다 (${status.modelsLocal})", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                    "server" -> {
                        when {
                            status.serverRemote == null -> {
                                tvServerVersion.text = "조회 실패"
                                tvModInfo.visibility = View.GONE
                                Toast.makeText(this@MainActivity, "리소스 버전 조회 실패", Toast.LENGTH_SHORT).show()
                                applyButtonState(btnUpdateServer, "업데이트 확인", "#45475A", "#CDD6F4")
                            }
                            status.serverLocal == null || status.serverUpdateAvailable -> {
                                canUpdateServer = true
                                val actionLabel = if (status.serverLocal == null) "최신 서버 받기" else "서버 업데이트"
                                tvServerVersion.text = if (status.serverLocal == null) "미설치" else "설치됨 (${status.serverLocal})"
                                tvServerVersion.setTextColor(Color.parseColor("#F9E2AF"))
                                tvModInfo.text = if (status.serverLocal == null) {
                                    "최신 버전(${status.serverRemote})을 받을 수 있습니다."
                                } else {
                                    "업데이트 가능: ${status.serverLocal} → ${status.serverRemote}"
                                }
                                tvModInfo.setTextColor(Color.parseColor("#F9E2AF"))
                                tvModInfo.visibility = View.VISIBLE
                                applyButtonState(btnUpdateServer, actionLabel, "#94E2D5", "#11111B")
                            }
                            else -> {
                                canUpdateServer = false
                                tvServerVersion.text = "최신 (${status.serverLocal})"
                                tvServerVersion.setTextColor(Color.parseColor("#A6E3A1"))
                                tvModInfo.visibility = View.GONE
                                applyButtonState(btnUpdateServer, "업데이트 확인", "#45475A", "#CDD6F4")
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
                maybePromptBatteryOptimization()
            }
        }

        btnLaunchGame.setOnClickListener {
            if (!AdvisorServerService.isRunning.value && RuntimeManager.missingPrerequisites(this).isEmpty()) {
                AdvisorServerService.start(this)
                maybePromptBatteryOptimization()
            }
            val installed = installedLaunchers()
            when {
                installed.isEmpty() -> {
                    Toast.makeText(this, "설치된 STS2 런처를 찾을 수 없습니다. 런처를 직접 실행해 주세요.", Toast.LENGTH_LONG).show()
                }
                installed.size == 1 -> {
                    launchPackage(installed.first().first)
                }
                else -> {
                    val savedPkg = getSharedPreferences("spire_companion_prefs", Context.MODE_PRIVATE)
                        .getString("preferred_launcher_pkg", null)
                    val matched = installed.firstOrNull { it.first == savedPkg }
                    if (matched != null) {
                        launchPackage(matched.first)
                    } else {
                        showLauncherManager(launchAfterPick = true)
                    }
                }
            }
        }

        btnLaunchGame.setOnLongClickListener {
            showLauncherManager(launchAfterPick = false)
            true
        }

        tvLauncherManager.setOnClickListener {
            showLauncherManager(launchAfterPick = false)
        }

        btnDownloadModels.setOnClickListener {
            if (!canUpdateModels) {
                checkUpdateFor("models")
                return@setOnClickListener
            }
            performModelsDownload(null)
        }

        btnDownloadMod.setOnClickListener {
            val tagHint = RuntimeManager.getLocalServerSha(this)?.takeIf { it.startsWith("v") }
            val msg = if (tagHint != null) {
                "SpireAdvisor ($tagHint) 모드(.zip) 파일을 스마트폰 Download 폴더로 저장할까요?"
            } else {
                "최신 SpireAdvisor 모드(.zip) 파일을 스마트폰 Download 폴더로 저장할까요?"
            }
            AlertDialog.Builder(this)
                .setTitle("모드 내보내기")
                .setMessage(msg)
                .setPositiveButton("확인") { _, _ -> performModDownload(null) }
                .setNegativeButton("취소", null)
                .show()
        }

        btnUpdateServer.setOnClickListener {
            if (!canUpdateServer) {
                checkUpdateFor("server")
                return@setOnClickListener
            }
            performServerUpdate(null)
        }

        btnImportModel.setOnClickListener { pickModelFiles.launch(arrayOf("*/*")) }
        tvModelManager.setOnClickListener { openModelManager() }

        tvModelsHistory.setOnClickListener { openModelsHistoryPicker() }
        tvServerHistory.setOnClickListener { openServerHistoryPicker() }
    }

    private fun launchPackage(pkg: String) {
        val intent = packageManager.getLaunchIntentForPackage(pkg)
        if (intent != null) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(intent)
        } else {
            Toast.makeText(this, "선택한 런처를 실행할 수 없습니다.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showLauncherManager(launchAfterPick: Boolean) {
        if (isFinishing || isDestroyed) return
        val items = installedLaunchers().toMutableList()
        val prefs = getSharedPreferences("spire_companion_prefs", Context.MODE_PRIVATE)

        if (items.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("런처 관리")
                .setMessage("감지된 STS2 런처가 없습니다.\n설치된 앱에서 런처를 직접 추가할까요?")
                .setPositiveButton("런처 추가") { _, _ -> showAddLauncherPicker(launchAfterPick) }
                .setNegativeButton("닫기", null)
                .show()
            return
        }

        val dp = resources.displayMetrics.density
        var dialog: AlertDialog? = null
        val adapter = object : android.widget.ArrayAdapter<Pair<String, String>>(this, 0, items) {
            override fun getView(
                position: Int,
                convertView: View?,
                parent: android.view.ViewGroup
            ): View {
                val row = (convertView as? android.widget.LinearLayout)
                    ?: android.widget.LinearLayout(this@MainActivity).apply {
                        orientation = android.widget.LinearLayout.HORIZONTAL
                        gravity = android.view.Gravity.CENTER_VERTICAL
                        setPadding((20 * dp).toInt(), (10 * dp).toInt(), (16 * dp).toInt(), (10 * dp).toInt())
                        addView(TextView(this@MainActivity).apply {
                            layoutParams = android.widget.LinearLayout.LayoutParams(
                                0,
                                android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                                1f
                            )
                            textSize = 15f
                            setTextColor(Color.parseColor("#CDD6F4"))
                        })
                        addView(TextView(this@MainActivity).apply {
                            setBackgroundResource(R.drawable.bg_chip_button)
                            setPadding((10 * dp).toInt(), (4 * dp).toInt(), (10 * dp).toInt(), (4 * dp).toInt())
                            text = "삭제"
                            textSize = 11f
                            setTypeface(null, android.graphics.Typeface.BOLD)
                            setTextColor(Color.parseColor("#F38BA8"))
                        })
                    }
                val (pkg, name) = items[position]
                val savedPkg = prefs.getString("preferred_launcher_pkg", null)
                val customSet = customLauncherPackages()
                val titleView = row.getChildAt(0) as TextView
                val deleteBtn = row.getChildAt(1) as TextView

                titleView.text = if (pkg == savedPkg) "$name (현재 기본)" else name
                row.setOnClickListener {
                    prefs.edit().putString("preferred_launcher_pkg", pkg).apply()
                    dialog?.dismiss()
                    if (launchAfterPick) {
                        launchPackage(pkg)
                    } else {
                        Toast.makeText(this@MainActivity, "기본 런처가 '$name'(으)로 변경되었습니다.", Toast.LENGTH_SHORT).show()
                    }
                }
                if (pkg in customSet) {
                    deleteBtn.visibility = View.VISIBLE
                    deleteBtn.setOnClickListener {
                        val updated = customSet - pkg
                        val editor = prefs.edit().putStringSet("custom_launcher_pkgs", updated)
                        if (savedPkg == pkg) editor.remove("preferred_launcher_pkg")
                        editor.apply()
                        items.clear()
                        items.addAll(installedLaunchers())
                        notifyDataSetChanged()
                        Toast.makeText(this@MainActivity, "'$name' 런처를 삭제했습니다.", Toast.LENGTH_SHORT).show()
                        if (items.isEmpty()) dialog?.dismiss()
                    }
                } else {
                    deleteBtn.visibility = View.GONE
                    deleteBtn.setOnClickListener(null)
                }
                return row
            }
        }

        dialog = AlertDialog.Builder(this)
            .setTitle(if (launchAfterPick) "실행할 런처 선택" else "런처 관리")
            .setAdapter(adapter, null)
            .setNeutralButton("런처 추가") { _, _ -> showAddLauncherPicker(launchAfterPick) }
            .setNegativeButton("닫기", null)
            .create()
        dialog.show()
    }

    private fun showAddLauncherPicker(launchAfterPick: Boolean) {
        if (isFinishing || isDestroyed) return
        val existing = (launcherPackages + customLauncherPackages()).toSet()
        val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val allApps = packageManager.queryIntentActivities(mainIntent, 0)
            .mapNotNull { it.activityInfo?.packageName }
            .distinct()
            .filter { it != packageName && it !in existing }
            .map { pkg ->
                val label = runCatching {
                    val info = packageManager.getApplicationInfo(pkg, 0)
                    packageManager.getApplicationLabel(info).toString()
                }.getOrDefault(pkg)
                pkg to label
            }
            .sortedBy { it.second.lowercase() }

        if (allApps.isEmpty()) {
            Toast.makeText(this, "추가할 수 있는 앱이 없습니다.", Toast.LENGTH_SHORT).show()
            return
        }

        val dp = resources.displayMetrics.density
        val root = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding((16 * dp).toInt(), (10 * dp).toInt(), (16 * dp).toInt(), 0)
        }
        val searchInput = android.widget.EditText(this).apply {
            hint = "앱 이름 또는 패키지 검색..."
            isSingleLine = true
        }
        val listView = android.widget.ListView(this)
        val filtered = allApps.toMutableList()
        val adapter = object : android.widget.ArrayAdapter<Pair<String, String>>(this, 0, filtered) {
            override fun getView(
                position: Int,
                convertView: View?,
                parent: android.view.ViewGroup
            ): View {
                val container = (convertView as? android.widget.LinearLayout)
                    ?: android.widget.LinearLayout(this@MainActivity).apply {
                        orientation = android.widget.LinearLayout.VERTICAL
                        setPadding((8 * dp).toInt(), (8 * dp).toInt(), (8 * dp).toInt(), (8 * dp).toInt())
                        addView(TextView(this@MainActivity).apply {
                            textSize = 14f
                            setTypeface(null, android.graphics.Typeface.BOLD)
                            setTextColor(Color.parseColor("#CDD6F4"))
                        })
                        addView(TextView(this@MainActivity).apply {
                            textSize = 11f
                            setTextColor(Color.parseColor("#9399B2"))
                            isSingleLine = true
                            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
                        })
                    }
                val (pkg, name) = filtered[position]
                (container.getChildAt(0) as TextView).text = name
                (container.getChildAt(1) as TextView).text = pkg
                return container
            }
        }
        listView.adapter = adapter
        root.addView(searchInput)
        root.addView(
            listView,
            android.widget.LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                (340 * dp).toInt()
            )
        )

        searchInput.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: android.text.Editable?) {
                val q = s?.toString()?.trim()?.lowercase().orEmpty()
                filtered.clear()
                if (q.isEmpty()) {
                    filtered.addAll(allApps)
                } else {
                    filtered.addAll(allApps.filter { (pkg, name) ->
                        name.lowercase().contains(q) || pkg.lowercase().contains(q)
                    })
                }
                adapter.notifyDataSetChanged()
            }
        })

        val dialog = AlertDialog.Builder(this)
            .setTitle("런처 앱 추가")
            .setView(root)
            .setNegativeButton("취소", null)
            .create()

        listView.setOnItemClickListener { _, _, position, _ ->
            val (pkg, name) = filtered[position]
            val prefs = getSharedPreferences("spire_companion_prefs", Context.MODE_PRIVATE)
            val updated = customLauncherPackages() + pkg
            prefs.edit()
                .putStringSet("custom_launcher_pkgs", updated)
                .putString("preferred_launcher_pkg", pkg)
                .apply()
            refreshLauncherHint()
            dialog.dismiss()
            if (launchAfterPick) {
                launchPackage(pkg)
            } else {
                Toast.makeText(this, "'$name' 런처를 추가하고 기본으로 설정했습니다.", Toast.LENGTH_SHORT).show()
            }
        }
        dialog.show()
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
            tvModelsInfo.visibility = View.VISIBLE
            tvModelsInfo.text = "모델 다운로드 준비 중..."
            scope.launch {
                var finished = false
                try {
                    val count = withContext(Dispatchers.IO) {
                        RuntimeManager.downloadLatestModels(this@MainActivity, targetTag) { pct, msg ->
                            runOnUiThread {
                                if (!finished) {
                                    progressModels.progress = pct
                                    tvModelsInfo.text = msg
                                }
                            }
                        }
                    }
                    finished = true
                    canUpdateModels = false
                    applyButtonState(btnDownloadModels, "업데이트 확인", "#45475A", "#CDD6F4")
                    AdvisorServerService.appendLog("AI 모델 ${count}개 설치 완료! (${targetTag ?: "최신"})")
                    Toast.makeText(this@MainActivity, "모델 ${count}개 다운로드 완료!", Toast.LENGTH_SHORT).show()
                } catch (e: Exception) {
                    finished = true
                    AdvisorServerService.appendLog("모델 다운로드 오류: ${e.message}")
                    Toast.makeText(this@MainActivity, "오류: ${e.message}", Toast.LENGTH_LONG).show()
                } finally {
                    finished = true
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
            tvModInfo.setTextColor(Color.parseColor("#A6ADC8"))
            tvModInfo.visibility = View.VISIBLE
            tvModInfo.text = "모드 내보내기 준비 중..."
            scope.launch {
                var finished = false
                try {
                    val fileName = withContext(Dispatchers.IO) {
                        RuntimeManager.downloadLatestModToDownloads(this@MainActivity, targetTag) { _, msg ->
                            runOnUiThread {
                                if (!finished) tvModInfo.text = msg
                            }
                        }
                    }
                    finished = true
                    AdvisorServerService.appendLog("모드 내보내기 완료: Download/$fileName")
                    Toast.makeText(this@MainActivity, "Download/$fileName 저장 완료!", Toast.LENGTH_LONG).show()
                    refreshLocalLabels()
                } catch (e: Exception) {
                    finished = true
                    AdvisorServerService.appendLog("모드 내보내기 오류: ${e.message}")
                    Toast.makeText(this@MainActivity, "오류: ${e.message}", Toast.LENGTH_LONG).show()
                } finally {
                    finished = true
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
        val namedUris = uris.map { it to displayNameOf(it) }
        val conflicts = namedUris.mapNotNull { it.second }
            .flatMap { RuntimeManager.findConflictingModels(this, it) }
            .distinctBy { it.name }

        if (conflicts.isEmpty() || isFinishing || isDestroyed) {
            executeImportPickedModels(namedUris, replaceConflicts = false)
            return
        }

        val listText = conflicts.joinToString("\n") { "• ${it.name}" }
        AlertDialog.Builder(this)
            .setTitle("기존 모델 교체 확인")
            .setMessage("이미 같은 종류의 모델이 있습니다:\n$listText\n\n기존 파일을 지우고 새 파일로 교체할까요?")
            .setPositiveButton("교체") { _, _ -> executeImportPickedModels(namedUris, replaceConflicts = true) }
            .setNeutralButton("유지") { _, _ -> executeImportPickedModels(namedUris, replaceConflicts = false) }
            .setNegativeButton("취소", null)
            .show()
    }

    private fun executeImportPickedModels(namedUris: List<Pair<Uri, String?>>, replaceConflicts: Boolean) {
        setActionsEnabled(false)
        tvModelsInfo.visibility = View.VISIBLE
        tvModelsInfo.text = "모델 파일 가져오는 중..."
        scope.launch {
            var imported = 0
            for ((uri, name) in namedUris) {
                try {
                    val saved = withContext(Dispatchers.IO) {
                        RuntimeManager.importModel(this@MainActivity, uri, name, replaceConflicts)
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

    /** Lists every installed model file and lets the user delete one. */
    private fun openModelManager() {
        val models = RuntimeManager.installedModels(this)
        if (isFinishing || isDestroyed) return
        if (models.isEmpty()) {
            Toast.makeText(this, "설치된 모델이 없습니다.", Toast.LENGTH_SHORT).show()
            return
        }
        val managed = RuntimeManager.managedModelNames(this)
        val adapter = object : android.widget.ArrayAdapter<java.io.File>(this, 0, models) {
            override fun getView(
                position: Int,
                convertView: View?,
                parent: android.view.ViewGroup
            ): View {
                val dp = resources.displayMetrics.density
                val container = (convertView as? android.widget.LinearLayout)
                    ?: android.widget.LinearLayout(this@MainActivity).apply {
                        orientation = android.widget.LinearLayout.VERTICAL
                        setPadding((24 * dp).toInt(), (10 * dp).toInt(), (24 * dp).toInt(), (10 * dp).toInt())
                    addView(TextView(this@MainActivity).apply {
                        textSize = 14f
                        setTypeface(null, android.graphics.Typeface.BOLD)
                        setTextColor(Color.parseColor("#CDD6F4"))
                    })
                    addView(TextView(this@MainActivity).apply {
                        textSize = 11f
                        setTextColor(Color.parseColor("#9399B2"))
                        isSingleLine = true
                        ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
                    })
                }
                val f = models[position]
                val titleView = container.getChildAt(0) as TextView
                val subView = container.getChildAt(1) as TextView
                val origin = if (f.name in managed) "릴리스" else "직접 추가"
                val baseRole = if (f.name.contains('-')) f.name.substringBefore('-') else f.name.substringBeforeLast('.')
                val roleLabel = if (f.name.contains("dread", ignoreCase = true) && !baseRole.contains("dread", ignoreCase = true)) {
                    "$baseRole (Dread)"
                } else {
                    baseRole
                }
                titleView.text = "$roleLabel · $origin"
                subView.text = f.name
                return container
            }
        }
        AlertDialog.Builder(this)
            .setTitle("설치된 모델 (눌러서 삭제)")
            .setAdapter(adapter) { _, which ->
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
            .setNeutralButton("기본 모델 다시 받기") { _, _ ->
                performModelsDownload(RuntimeManager.getLocalModelsTag(this))
            }
            .setNegativeButton("닫기", null)
            .show()
    }

    private fun performServerUpdate(targetTag: String?) {
        ensureServerStoppedThen {
            setActionsEnabled(false)
            tvModInfo.setTextColor(Color.parseColor("#A6ADC8"))
            tvModInfo.visibility = View.VISIBLE
            tvModInfo.text = "서버 리소스 준비 중..."
            scope.launch {
                var finished = false
                try {
                    withContext(Dispatchers.IO) {
                        RuntimeManager.updateServerCode(this@MainActivity, targetTag) { _, msg ->
                            runOnUiThread {
                                if (!finished) tvModInfo.text = msg
                            }
                        }
                    }
                    finished = true
                    canUpdateServer = false
                    applyButtonState(btnUpdateServer, "업데이트 확인", "#45475A", "#CDD6F4")
                    val installedLabel = RuntimeManager.getLocalServerSha(this@MainActivity) ?: (targetTag ?: "최신")
                    AdvisorServerService.appendLog("SpireAdvisor 서버 리소스 반영 완료! ($installedLabel)")
                    Toast.makeText(this@MainActivity, "서버 리소스 업데이트 완료!", Toast.LENGTH_SHORT).show()
                    refreshLocalLabels()
                    tvModInfo.visibility = View.GONE
                } catch (e: Exception) {
                    finished = true
                    AdvisorServerService.appendLog("서버 업데이트 오류: ${e.message}")
                    Toast.makeText(this@MainActivity, "오류: ${e.message}", Toast.LENGTH_LONG).show()
                } finally {
                    finished = true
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
                        .setTitle("SpireAdvisor 모델 버전 선택")
                        .setItems(labels) { _, which -> performModelsDownload(tags[which]) }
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
        Toast.makeText(this, "리소스 버전 목록 조회 중...", Toast.LENGTH_SHORT).show()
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
                        .setTitle("SpireAdvisor 리소스 버전 선택")
                        .setItems(labels) { _, which -> performServerUpdate(tags[which]) }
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
        val chipAlpha = if (enabled) 1.0f else 0.45f
        tvModelsHistory.isEnabled = enabled
        tvModelManager.isEnabled = enabled
        tvServerHistory.isEnabled = enabled
        tvModelsHistory.alpha = chipAlpha
        tvModelManager.alpha = chipAlpha
        tvServerHistory.alpha = chipAlpha
    }

    private fun maybePromptBatteryOptimization() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M || isFinishing || isDestroyed) return
        val pm = getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager ?: return
        if (pm.isIgnoringBatteryOptimizations(packageName)) return
        val prefs = getSharedPreferences("spire_companion_prefs", Context.MODE_PRIVATE)
        if (prefs.getBoolean("battery_opt_prompted", false)) return
        prefs.edit().putBoolean("battery_opt_prompted", true).apply()

        AlertDialog.Builder(this)
            .setTitle("배터리 최적화 예외 안내")
            .setMessage("게임 중 백그라운드 AI 서버가 시스템에 의해 종료되는 것을 줄이려면 배터리 최적화에서 제외해 두는 것이 좋습니다.")
            .setPositiveButton("설정하기") { _, _ ->
                val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                    data = Uri.parse("package:$packageName")
                }
                val fallback = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                runCatching { startActivity(intent) }
                    .onFailure { runCatching { startActivity(fallback) } }
            }
            .setNegativeButton("나중에", null)
            .show()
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
