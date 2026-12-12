package com.spireadvisor.companion

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.system.Os
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPInputStream
import java.util.zip.ZipInputStream

object RuntimeManager {
    private const val RUNTIME_VERSION = "v4"
    private const val PREFS_NAME = "spire_advisor_versions"

    /**
     * SHA-256 of the runtime-v4 py_runtime.tgz release asset (Python 3.14 + PyTorch 2.15.0 + NumPy 2.5.5,
     * 88,123,437 bytes). The archive is native code that this app executes, so a download from the pinned
     * runtime release that does not match is rejected instead of extracted. Update together with
     * RUNTIME_VERSION whenever a new runtime is published.
     */
    private const val RUNTIME_SHA256 = "1ac066865b025666a2080863da5308af5eb1819549c1d2c8d39456c921d26ca3"

    private const val KEY_MANAGED_MODELS = "managed_models"

    data class AppUpdateInfo(
        val versionTag: String,
        val apkUrl: String,
        val apkName: String,
        val isPreRelease: Boolean = false
    )

    data class UpdateStatus(
        val modelsLocal: String?,
        val modelsRemote: String?,
        val modLocal: String?,
        val modRemote: String?,
        val serverLocal: String?,
        val serverRemote: String?
    ) {
        val modelsUpdateAvailable: Boolean
            get() = modelsRemote != null && modelsRemote != modelsLocal
        val modUpdateAvailable: Boolean
            get() = modRemote != null && modRemote != modLocal
        val serverUpdateAvailable: Boolean
            get() = serverRemote != null && serverRemote != serverLocal
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getLocalModelsTag(context: Context): String? =
        prefs(context).getString("models_tag", null)

    fun getLocalModTag(context: Context): String? =
        prefs(context).getString("mod_tag", null)

    fun getLocalServerSha(context: Context): String? =
        prefs(context).getString("server_sha", null)

    fun checkUpdates(context: Context): UpdateStatus {
        val modelsRemote = runCatching {
            fetchLatestReleaseTag("YuuLuo/spirenet")
        }.getOrNull()

        val modRemote = runCatching {
            fetchLatestReleaseTag("YuuLuo/spire-advisor")
        }.getOrNull()

        // Server resources follow the SpireAdvisor release tag directly.
        val serverRemote = modRemote

        val modelsLocal = if (installedModels(context).isEmpty()) null else getLocalModelsTag(context)
        val serverLocal = if (serverScript(context).exists()) getLocalServerSha(context) else null
        return UpdateStatus(
            modelsLocal = modelsLocal,
            modelsRemote = modelsRemote,
            modLocal = getLocalModTag(context),
            modRemote = modRemote,
            serverLocal = serverLocal,
            serverRemote = serverRemote
        )
    }

    fun pyRoot(context: Context): File = File(context.filesDir, "py_runtime")
    fun advisorRoot(context: Context): File = File(context.filesDir, "spire_advisor")
    fun modelsDir(context: Context): File = File(advisorRoot(context), "models")
    fun vocabDir(context: Context): File = File(advisorRoot(context), "vocab")
    fun serverScript(context: Context): File = File(advisorRoot(context), "server/advisor_server.py")
    fun pythonBin(context: Context): File = File(pyRoot(context), "bin/python3")

    /** Name of the runtime's standard-library folder (for example "python3.14"), found rather than assumed. */
    fun pythonLibDirName(context: Context): String =
        File(pyRoot(context), "lib").listFiles { f -> f.isDirectory && f.name.startsWith("python3.") }
            ?.maxByOrNull { it.name }?.name ?: "python3.14"


    fun isRuntimeReady(context: Context): Boolean {
        val marker = File(pyRoot(context), ".ready_$RUNTIME_VERSION")
        return marker.isFile && pythonBin(context).exists() && serverScript(context).exists()
    }

    fun installedModels(context: Context): List<File> {
        val dir = modelsDir(context)
        if (!dir.isDirectory) return emptyList()
        return dir.listFiles { f -> f.isFile && f.name.endsWith(".pt") }
            ?.sortedBy { it.name } ?: emptyList()
    }

    fun missingPrerequisites(context: Context): List<String> {
        val missing = mutableListOf<String>()
        if (!isRuntimeReady(context)) missing.add("Python 런타임")
        if (installedModels(context).isEmpty()) missing.add("AI 모델(.pt)")
        // The mod is installed through the launcher, which this app cannot observe (it may have been
        // installed by other means), so saving the zip from here is not a gate for starting the server.
        if (!serverScript(context).exists() || !vocabDir(context).isDirectory) missing.add("서버 리소스")
        return missing
    }

    fun ensureExtracted(context: Context, onProgress: (String) -> Unit) {
        val pyDir = pyRoot(context)
        val advDir = advisorRoot(context)
        val marker = File(pyDir, ".ready_$RUNTIME_VERSION")

        advDir.mkdirs()
        modelsDir(context).mkdirs()

        if (!marker.isFile || !pythonBin(context).exists()) {
            if (pyDir.exists()) pyDir.deleteRecursively()
            pyDir.mkdirs()

            val hasBundledRuntime = runCatching {
                context.assets.list("")?.contains("py_runtime.tgz") == true
            }.getOrDefault(false)

            if (hasBundledRuntime) {
                onProgress("Python + PyTorch 런타임 압축 해제 중...")
                context.assets.open("py_runtime.tgz").use { raw ->
                    extractTarGz(raw, pyDir)
                }
            } else {
                onProgress("Python + PyTorch 런타임 다운로드 준비 중...")
                val repo = "tasty-armystew/SpireAdvisorCompanion"
                var pinnedRuntime = false
                val rtUrl = run {
                    val dedicatedUrl = "https://github.com/$repo/releases/download/runtime-$RUNTIME_VERSION/py_runtime.tgz"
                    val ok = runCatching {
                        val c = (URL(dedicatedUrl).openConnection() as HttpURLConnection).apply {
                            instanceFollowRedirects = true
                            requestMethod = "HEAD"
                            connectTimeout = 10000
                            readTimeout = 10000
                        }
                        try {
                            c.responseCode in 200..299
                        } finally {
                            c.disconnect()
                        }
                    }.getOrDefault(false)
                    if (ok) {
                        pinnedRuntime = true
                        dedicatedUrl
                    } else {
                        val tag = fetchLatestReleaseTag(repo)
                        val assets = fetchReleaseAssetUrls(repo, tag)
                        assets.firstOrNull { (name, _) ->
                            name.startsWith("py_runtime") && name.endsWith(".tgz")
                        }?.second ?: error("릴리스($tag)에서 런타임(py_runtime.tgz)을 찾지 못했습니다.")
                    }
                }

                val tmpTgz = File(context.cacheDir, "py_runtime.tgz")
                var lastReportedPct = -10
                downloadFile(rtUrl, tmpTgz) { pct ->
                    if (pct - lastReportedPct >= 10 || pct == 100) {
                        lastReportedPct = pct
                        onProgress("Python + PyTorch 런타임 다운로드 중... $pct%")
                    }
                }
                if (pinnedRuntime) {
                    onProgress("Python + PyTorch 런타임 무결성 확인 중...")
                    val actual = sha256Of(tmpTgz)
                    if (!actual.equals(RUNTIME_SHA256, ignoreCase = true)) {
                        tmpTgz.delete()
                        error("런타임 파일이 검증된 빌드와 다릅니다 (sha256 ${actual.take(12)}…). 설치를 중단했습니다.")
                    }
                }
                onProgress("Python + PyTorch 런타임 압축 해제 중...")
                tmpTgz.inputStream().use { raw ->
                    extractTarGz(raw, pyDir)
                }
                tmpTgz.delete()
            }

            // Ensure executables in bin/ and .so files have execute permission
            File(pyDir, "bin").listFiles()?.forEach { f ->
                runCatching { Os.chmod(f.absolutePath, 0b111_101_101) } // 0755
            }
            // Avoid shadowing /system/lib64/liblzma.so (needed by Android libunwindstack.so)
            runCatching { File(pyDir, "lib/liblzma.so").delete() }
            marker.writeText("ok")
        }
    }

    private fun extractTarGz(input: InputStream, destDir: File) {
        val links = mutableListOf<Pair<File, String>>()
        val gzip = GZIPInputStream(BufferedInputStream(input, 65536), 65536)
        val header = ByteArray(512)
        val buf = ByteArray(32768)
        var pendingLongName: String? = null
        var pendingLongLink: String? = null

        gzip.use { gis ->
            while (true) {
                if (!readFully(gis, header, 512)) break
                if (header.all { it == 0.toByte() }) break

                val rawName = parseTarString(header, 0, 100)
                val prefix = parseTarString(header, 345, 155)
                val fullName = pendingLongName ?: if (prefix.isNotEmpty()) "$prefix/$rawName" else rawName
                pendingLongName = null

                val mode = parseOctal(header, 100, 8)
                val size = parseOctal(header, 124, 12)
                val typeFlag = header[156].toInt().toChar()
                val linkName = pendingLongLink ?: parseTarString(header, 157, 100)
                pendingLongLink = null

                when (typeFlag) {
                    'L' -> {
                        val nameBytes = ByteArray(size.toInt())
                        readFully(gis, nameBytes, nameBytes.size)
                        skipTarPadding(gis, size)
                        pendingLongName = String(nameBytes, Charsets.UTF_8).trimEnd('\u0000')
                    }
                    'K' -> {
                        val linkBytes = ByteArray(size.toInt())
                        readFully(gis, linkBytes, linkBytes.size)
                        skipTarPadding(gis, size)
                        pendingLongLink = String(linkBytes, Charsets.UTF_8).trimEnd('\u0000')
                    }
                    'x', 'g' -> {
                        val paxBytes = ByteArray(size.toInt())
                        readFully(gis, paxBytes, paxBytes.size)
                        skipTarPadding(gis, size)
                        if (typeFlag == 'x') {
                            val pax = String(paxBytes, Charsets.UTF_8)
                            for (line in pax.lines()) {
                                val eq = line.indexOf('=')
                                if (eq > 0) {
                                    val sp = line.indexOf(' ')
                                    if (sp in 1 until eq) {
                                        val key = line.substring(sp + 1, eq)
                                        val value = line.substring(eq + 1)
                                        if (key == "path") pendingLongName = value
                                        else if (key == "linkpath") pendingLongLink = value
                                    }
                                }
                            }
                        }
                    }
                    '5' -> {
                        skipTarPadding(gis, size)
                        val outFile = safeTarget(destDir, fullName)
                        outFile?.mkdirs()
                    }
                    '2' -> {
                        skipTarPadding(gis, size)
                        val outFile = safeTarget(destDir, fullName)
                        if (outFile != null) {
                            outFile.parentFile?.mkdirs()
                            links.add(outFile to linkName)
                        }
                    }
                    else -> {
                        val outFile = safeTarget(destDir, fullName)
                        if (outFile != null) {
                            outFile.parentFile?.mkdirs()
                            FileOutputStream(outFile).use { fos ->
                                var remaining = size
                                while (remaining > 0) {
                                    val toRead = minOf(remaining, buf.size.toLong()).toInt()
                                    val n = gis.read(buf, 0, toRead)
                                    if (n <= 0) break
                                    fos.write(buf, 0, n)
                                    remaining -= n
                                }
                            }
                            if ((mode and 0b001_000_000L) != 0L) {
                                runCatching { Os.chmod(outFile.absolutePath, 0b111_101_101) }
                            }
                        } else {
                            skipExact(gis, size)
                        }
                        skipTarPadding(gis, size)
                    }
                }
            }
        }
        for ((linkFile, target) in links) {
            if (linkFile.exists()) linkFile.delete()
            runCatching { Os.symlink(target, linkFile.absolutePath) }
        }
    }

    private fun safeTarget(destDir: File, name: String): File? {
        val clean = name.removePrefix("./").trimStart('/')
        if (clean.isEmpty() || clean == ".") return null
        val outFile = File(destDir, clean)
        val destCanonical = destDir.canonicalPath
        val outCanonical = outFile.canonicalPath
        if (outCanonical != destCanonical && !outCanonical.startsWith("$destCanonical/")) return null
        return outFile
    }

    private fun readFully(stream: InputStream, buf: ByteArray, len: Int): Boolean {
        var offset = 0
        while (offset < len) {
            val n = stream.read(buf, offset, len - offset)
            if (n < 0) return false
            offset += n
        }
        return true
    }

    private fun skipExact(stream: InputStream, bytes: Long) {
        var rem = bytes
        val dump = ByteArray(4096)
        while (rem > 0) {
            val n = stream.read(dump, 0, minOf(rem, dump.size.toLong()).toInt())
            if (n <= 0) break
            rem -= n
        }
    }

    private fun skipTarPadding(stream: InputStream, size: Long) {
        val rem = (512 - (size % 512)) % 512
        if (rem > 0) skipExact(stream, rem)
    }

    private fun parseTarString(buf: ByteArray, offset: Int, len: Int): String {
        var end = offset
        val limit = offset + len
        while (end < limit && buf[end] != 0.toByte()) end++
        return String(buf, offset, end - offset, Charsets.UTF_8)
    }

    private fun parseOctal(buf: ByteArray, offset: Int, len: Int): Long {
        var result = 0L
        val limit = offset + len
        for (i in offset until limit) {
            val b = buf[i].toInt().toChar()
            if (b == '\u0000' || b == ' ') {
                if (result > 0L) break
                continue
            }
            if (b in '0'..'7') {
                result = (result shl 3) + (b - '0')
            }
        }
        return result
    }

    fun downloadLatestModels(
        context: Context,
        targetTag: String? = null,
        onProgress: (Int, String) -> Unit
    ): Int {
        onProgress(0, if (targetTag == null) "SpireNet 최신 릴리스 확인 중..." else "SpireNet $targetTag 확인 중...")
        val tag = targetTag ?: fetchLatestReleaseTag("YuuLuo/spirenet")
        val assetList = fetchReleaseAssetUrls("YuuLuo/spirenet", tag)

        val zipAssets = assetList.filter { it.first.endsWith(".zip", ignoreCase = true) }
        val ptUrls = assetList.filter { it.first.endsWith(".pt", ignoreCase = true) }
        val selectedZip = selectBestModelZip(zipAssets)

        val models = modelsDir(context).apply { mkdirs() }
        val staging = File(context.cacheDir, "models_staging").apply {
            deleteRecursively()
            mkdirs()
        }
        val canonicalStaging = staging.canonicalPath + File.separator

        var count = 0
        try {
            if (selectedZip != null) {
                val (zipName, zipUrl) = selectedZip
                val tmpZip = File(context.cacheDir, zipName)
                try {
                    downloadFile(zipUrl, tmpZip) { pct ->
                        onProgress(pct, "모델 묶음($tag) 다운로드 중... $pct%")
                    }
                    onProgress(100, "모델 압축 해제 중...")
                    ZipInputStream(BufferedInputStream(tmpZip.inputStream())).use { zis ->
                        var entry = zis.nextEntry
                        while (entry != null) {
                            if (!entry.isDirectory && entry.name.endsWith(".pt", ignoreCase = true)) {
                                val fileName = File(entry.name).name
                                val outFile = File(staging, fileName)
                                require(outFile.canonicalPath.startsWith(canonicalStaging)) {
                                    "잘못된 모델 경로: $fileName"
                                }
                                FileOutputStream(outFile).use { fos ->
                                    zis.copyTo(fos)
                                }
                                count++
                            }
                            entry = zis.nextEntry
                        }
                    }
                } finally {
                    tmpZip.delete()
                }
            }

            // Fallback to individual .pt assets if no zip was available or zip contained no .pt files
            if (count == 0 && ptUrls.isNotEmpty()) {
                staging.deleteRecursively()
                staging.mkdirs()
                ptUrls.forEachIndexed { idx, (name, url) ->
                    val safeName = File(name).name
                    val target = File(staging, safeName)
                    require(target.canonicalPath.startsWith(canonicalStaging)) {
                        "잘못된 모델 파일명: $name"
                    }
                    downloadFile(url, target) { pct ->
                        val overall = ((idx * 100 + pct) / ptUrls.size)
                        onProgress(overall, "$safeName 다운로드 중... ($pct%)")
                    }
                    count++
                }
            }

            if (count == 0) {
                error("릴리스($tag)에서 모델 파일(.pt)을 찾지 못했습니다.")
            }

            // Replace the previous release's models only after the new ones are complete in staging. Models
            // the user imported or fetched separately (Dread checkpoints, experiments) are left alone.
            val previouslyManaged = managedModelNames(context)
            val newNames = mutableSetOf<String>()
            models.listFiles { f -> f.name.endsWith(".pt", ignoreCase = true) && f.name in previouslyManaged }
                ?.forEach { it.delete() }
            staging.listFiles { f -> f.isFile && f.name.endsWith(".pt", ignoreCase = true) }?.forEach { staged ->
                val dest = File(models, staged.name)
                if (!staged.renameTo(dest)) {
                    staged.copyTo(dest, overwrite = true)
                    staged.delete()
                }
                newNames.add(dest.name)
            }
            prefs(context).edit().putStringSet(KEY_MANAGED_MODELS, newNames).apply()
        } finally {
            staging.deleteRecursively()
        }
        prefs(context).edit().putString("models_tag", tag).apply()
        return count
    }

    /** Names of the model files installed from a SpireNet release (as opposed to added by the user). */
    fun managedModelNames(context: Context): Set<String> =
        prefs(context).getStringSet(KEY_MANAGED_MODELS, null)?.toSet() ?: emptySet()

    /**
     * Copies a model file the user picked (for example a Dread checkpoint downloaded in the browser) into the
     * app-private models folder, which no file manager can reach.
     */
    fun findConflictingModels(context: Context, newFileName: String): List<File> {
        val newName = File(newFileName).name
        val isDread = newName.contains("dread", ignoreCase = true)
        val role = if (newName.contains('-')) newName.substringBefore('-').uppercase() else ""
        return installedModels(context).filter { existing ->
            if (existing.name == newName) return@filter false
            val fDread = existing.name.contains("dread", ignoreCase = true)
            val fRole = if (existing.name.contains('-')) existing.name.substringBefore('-').uppercase() else ""
            if (isDread && fDread) {
                role.isEmpty() || fRole.isEmpty() || role == fRole
            } else if (!isDread && !fDread) {
                role.isNotEmpty() && role == fRole
            } else {
                false
            }
        }
    }

    fun importModel(
        context: Context,
        uri: android.net.Uri,
        displayName: String?,
        replaceConflicts: Boolean = false
    ): String {
        val name = File(displayName ?: "imported-${System.currentTimeMillis()}.pt").name
        require(name.endsWith(".pt", ignoreCase = true)) { "모델 파일(.pt)이 아닙니다: $name" }
        val models = modelsDir(context).apply { mkdirs() }
        val tmp = File(models, "$name.part")
        try {
            (context.contentResolver.openInputStream(uri) ?: error("파일을 열 수 없습니다")).use { input ->
                FileOutputStream(tmp).use { output -> input.copyTo(output, 1 shl 16) }
            }
            require(tmp.length() > 1024 * 1024) { "파일이 너무 작습니다. 모델 파일이 맞는지 확인해 주세요." }
            if (replaceConflicts) {
                val managed = managedModelNames(context).toMutableSet()
                findConflictingModels(context, name).forEach { old ->
                    if (old.delete()) managed.remove(old.name)
                }
                prefs(context).edit().putStringSet(KEY_MANAGED_MODELS, managed).apply()
            }
            val dest = File(models, name)
            if (dest.exists()) dest.delete()
            if (!tmp.renameTo(dest)) error("모델 파일을 저장하지 못했습니다")
        } finally {
            tmp.delete()
        }
        return name
    }

    fun deleteModel(context: Context, name: String): Boolean {
        val file = File(modelsDir(context), File(name).name)
        val deleted = file.isFile && file.delete()
        if (deleted) {
            val remaining = managedModelNames(context) - file.name
            prefs(context).edit().putStringSet(KEY_MANAGED_MODELS, remaining).apply()
        }
        return deleted
    }

    data class ExtraModel(val name: String, val url: String, val tag: String)

    /**
     * Model checkpoints that upstream attached to SpireAdvisor mod releases instead of a SpireNet release
     * (this is where the Dread-mode checkpoint lives). Newest release first, one entry per file name.
     */
    fun fetchExtraModels(limit: Int = 12): List<ExtraModel> {
        val out = LinkedHashMap<String, ExtraModel>()
        for (tag in fetchRepoReleaseTags("YuuLuo/spire-advisor", limit)) {
            val assets = runCatching { fetchReleaseAssetUrls("YuuLuo/spire-advisor", tag) }.getOrDefault(emptyList())
            for ((name, url) in assets) {
                if (name.endsWith(".pt", ignoreCase = true) && name !in out) {
                    out[name] = ExtraModel(name, url, tag)
                }
            }
        }
        return out.values.toList()
    }

    fun downloadExtraModel(
        context: Context,
        model: ExtraModel,
        replaceConflicts: Boolean = false,
        onProgress: (Int) -> Unit
    ): String {
        val name = File(model.name).name
        val models = modelsDir(context).apply { mkdirs() }
        val tmp = File(models, "$name.part")
        try {
            downloadFile(model.url, tmp, onProgress)
            if (replaceConflicts) {
                val managed = managedModelNames(context).toMutableSet()
                findConflictingModels(context, name).forEach { old ->
                    if (old.delete()) managed.remove(old.name)
                }
                prefs(context).edit().putStringSet(KEY_MANAGED_MODELS, managed).apply()
            }
            val dest = File(models, name)
            if (dest.exists()) dest.delete()
            if (!tmp.renameTo(dest)) error("모델 파일을 저장하지 못했습니다")
        } finally {
            tmp.delete()
        }
        return name
    }

    private fun sha256Of(file: File): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun selectBestModelZip(zipAssets: List<Pair<String, String>>): Pair<String, String>? {
        if (zipAssets.isEmpty()) return null
        if (zipAssets.size == 1) return zipAssets.first()

        val rolePackRegex = Regex("""(?i)(?:^|[-_])(?:all|full|six|seven|eight|nine|ten|\d+)-?roles?(?:$|[-_.])""")
        val bundleRegex = Regex("""(?i)(?:^|[-_])(?:models?|bundle|pack|aggregate)(?:$|[-_.])""")
        val excludeRegex = Regex("""(?i)(?:^|[-_])(?:src|source|vocab|sample|test|debug|doc|docs)(?:$|[-_.])""")

        return zipAssets.map { pair ->
            val (name, url) = pair
            var score = 0
            if (rolePackRegex.containsMatchIn(name)) score += 100
            if (bundleRegex.containsMatchIn(name)) score += 50
            if (excludeRegex.containsMatchIn(name)) score -= 100
            val size = if (score >= 0) fetchContentLength(url) else -1L
            Triple(pair, score, size)
        }.sortedWith(
            compareByDescending<Triple<Pair<String, String>, Int, Long>> { it.second }
                .thenByDescending { it.third }
        ).first().first
    }

    private fun fetchContentLength(urlStr: String): Long = runCatching {
        var currentUrl = urlStr
        var redirects = 0
        while (true) {
            if (!currentUrl.startsWith("https://")) return@runCatching -1L
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                requestMethod = "HEAD"
                connectTimeout = 5000
                readTimeout = 5000
                setRequestProperty("User-Agent", "SpireAdvisorCompanion/1.0")
            }
            val code = conn.responseCode
            if (code in 300..399 && redirects < 5) {
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                if (loc.isNullOrBlank()) return@runCatching -1L
                currentUrl = URL(URL(currentUrl), loc).toString()
                redirects++
                continue
            }
            val len = if (code in 200..299) conn.contentLengthLong else -1L
            conn.disconnect()
            return@runCatching len
        }
        -1L
    }.getOrDefault(-1L)

    fun downloadLatestModToDownloads(
        context: Context,
        targetTag: String? = null,
        onProgress: (Int, String) -> Unit
    ): String {
        val resolvedTag = targetTag ?: getLocalServerSha(context)?.takeIf { it.startsWith("v") }
        onProgress(0, if (resolvedTag == null) "SpireAdvisor 최신 릴리스 확인 중..." else "SpireAdvisor $resolvedTag 확인 중...")
        val tag = resolvedTag ?: fetchLatestReleaseTag("YuuLuo/spire-advisor")
        val assetList = fetchReleaseAssetUrls("YuuLuo/spire-advisor", tag)
        val modPair = assetList.firstOrNull { (name, _) ->
            name.startsWith("SpireAdvisor-") && name.endsWith(".zip")
        } ?: error("최신 SpireAdvisor 모드(.zip)를 찾지 못했습니다.")
        val (modName, modUrl) = modPair

        val tmpFile = File(context.cacheDir, modName)
        downloadFile(modUrl, tmpFile) { pct ->
            onProgress(pct, "$modName 다운로드 중... $pct%")
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, modName)
                put(MediaStore.Downloads.MIME_TYPE, "application/zip")
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: error("Download 폴더 저장 실패")
            resolver.openOutputStream(uri)?.use { out ->
                tmpFile.inputStream().use { it.copyTo(out) }
            }
        } else {
            val dlDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            dlDir.mkdirs()
            tmpFile.copyTo(File(dlDir, modName), overwrite = true)
        }
        tmpFile.delete()
        prefs(context).edit().putString("mod_tag", tag).apply()
        return modName
    }

    fun updateServerCode(
        context: Context,
        targetTag: String? = null,
        onProgress: (Int, String) -> Unit
    ) {
        val releaseTag = targetTag ?: fetchLatestReleaseTag("YuuLuo/spire-advisor")
        onProgress(10, "SpireAdvisor 서버 코드($releaseTag) 받는 중...")
        val resolvedSha = releaseTag
        val zipUrl = "https://github.com/YuuLuo/spire-advisor/archive/refs/tags/$releaseTag.zip"
        val tmpZip = File(context.cacheDir, "spire-advisor-src.zip")
        downloadFile(zipUrl, tmpZip) { pct ->
            onProgress(pct, "서버 소스($releaseTag) 다운로드 중... $pct%")
        }
        onProgress(100, "서버 코드 및 vocab 반영 중...")
        val advDir = advisorRoot(context).apply { mkdirs() }
        File(advDir, "server").deleteRecursively()
        File(advDir, "vocab").deleteRecursively()
        val canonicalAdv = advDir.canonicalPath + File.separator
        ZipInputStream(BufferedInputStream(tmpZip.inputStream())).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                val name = entry.name
                val slashIdx = name.indexOf('/')
                if (slashIdx > 0) {
                    val rel = name.substring(slashIdx + 1)
                    if (!entry.isDirectory && (rel.startsWith("server/") || rel.startsWith("vocab/"))) {
                        val outFile = File(advDir, rel)
                        if (!outFile.canonicalPath.startsWith(canonicalAdv)) {
                            error("잘못된 압축 경로(Zip Slip 차단): $name")
                        }
                        outFile.parentFile?.mkdirs()
                        FileOutputStream(outFile).use { fos ->
                            zis.copyTo(fos)
                        }
                    }
                }
                entry = zis.nextEntry
            }
        }
        tmpZip.delete()
        prefs(context).edit().putString("server_sha", resolvedSha).apply()
    }

    fun fetchRepoReleaseTags(repo: String, limit: Int = 15): List<String> {
        val html = runCatching { fetchText("https://github.com/$repo/releases") }.getOrNull()
        if (!html.isNullOrEmpty()) {
            val regex = Regex("""href="/$repo/releases/tag/([^"?#]+)"""")
            val tags = regex.findAll(html)
                .map { it.groupValues[1] }
                .distinct()
                .take(limit)
                .toList()
            if (tags.isNotEmpty()) return tags
        }
        val conn = (URL("https://api.github.com/repos/$repo/releases?per_page=$limit").openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15000
            readTimeout = 15000
            setRequestProperty("User-Agent", "SpireAdvisorCompanion/1.0")
            setRequestProperty("Accept", "application/vnd.github+json")
        }
        try {
            if (conn.responseCode !in 200..299) error("릴리스 목록 조회 실패: HTTP ${conn.responseCode}")
            val arr = org.json.JSONArray(conn.inputStream.bufferedReader().readText())
            return (0 until arr.length()).mapNotNull { i ->
                arr.getJSONObject(i).optString("tag_name").takeIf { it.isNotEmpty() }
            }
        } finally {
            conn.disconnect()
        }
    }

    fun fetchRecentServerCommits(limit: Int = 10): List<Pair<String, String>> {
        val repo = "YuuLuo/spire-advisor"
        val atom = runCatching { fetchText("https://github.com/$repo/commits/main.atom") }.getOrNull()
        if (!atom.isNullOrEmpty()) {
            val entryRegex = Regex("""<entry>.*?</entry>""", setOf(RegexOption.DOT_MATCHES_ALL))
            val idRegex = Regex("""Commit/([0-9a-f]{40})""")
            val titleRegex = Regex("""<title[^>]*>\s*(.*?)\s*</title>""", setOf(RegexOption.DOT_MATCHES_ALL))
            val list = entryRegex.findAll(atom).mapNotNull { m ->
                val block = m.value
                val sha = idRegex.find(block)?.groupValues?.get(1)?.substring(0, 7) ?: return@mapNotNull null
                val rawTitle = titleRegex.find(block)?.groupValues?.get(1)?.replace(Regex("""\s+"""), " ")?.trim().orEmpty()
                val title = rawTitle
                    .replace("&amp;", "&")
                    .replace("&lt;", "<")
                    .replace("&gt;", ">")
                    .replace("&quot;", "\"")
                    .replace("&#39;", "'")
                    .replace("&apos;", "'")
                sha to title.take(80)
            }.take(limit).toList()
            if (list.isNotEmpty()) return list
        }
        val conn = (URL("https://api.github.com/repos/$repo/commits?per_page=$limit").openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15000
            readTimeout = 15000
            setRequestProperty("User-Agent", "SpireAdvisorCompanion/1.0")
            setRequestProperty("Accept", "application/vnd.github+json")
        }
        try {
            if (conn.responseCode !in 200..299) error("커밋 목록 조회 실패: HTTP ${conn.responseCode}")
            val arr = org.json.JSONArray(conn.inputStream.bufferedReader().readText())
            return (0 until arr.length()).mapNotNull { i ->
                val obj = arr.getJSONObject(i)
                val sha = obj.optString("sha").takeIf { it.length >= 7 }?.substring(0, 7) ?: return@mapNotNull null
                val msg = obj.optJSONObject("commit")?.optString("message")?.lineSequence()?.firstOrNull().orEmpty()
                sha to msg.take(80)
            }
        } finally {
            conn.disconnect()
        }
    }

    fun fetchAppReleases(): List<Pair<String, Boolean>> {
        val repo = "tasty-armystew/SpireAdvisorCompanion"
        val html = runCatching { fetchText("https://github.com/$repo/releases") }.getOrNull()
        if (!html.isNullOrEmpty()) {
            val regex = Regex("""href="/$repo/releases/tag/(v[^"?#]+)"""")
            val tags = regex.findAll(html)
                .map { it.groupValues[1] }
                .distinct()
                .take(15)
                .map { tag -> tag to (tag.contains("-beta") || tag.contains("-rc")) }
                .toList()
            if (tags.isNotEmpty()) return tags
        }
        // Fallback to GitHub API
        val conn = (URL("https://api.github.com/repos/$repo/releases?per_page=15").openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15000
            readTimeout = 15000
            setRequestProperty("User-Agent", "SpireAdvisorCompanion/1.0")
            setRequestProperty("Accept", "application/vnd.github+json")
        }
        try {
            if (conn.responseCode !in 200..299) error("릴리스 목록 조회 실패: HTTP ${conn.responseCode}")
            val arr = org.json.JSONArray(conn.inputStream.bufferedReader().readText())
            val out = mutableListOf<Pair<String, Boolean>>()
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val tag = obj.optString("tag_name")
                if (tag.startsWith("v")) {
                    out.add(tag to obj.optBoolean("prerelease", false))
                }
            }
            return out
        } finally {
            conn.disconnect()
        }
    }

    fun fetchApkForTag(tag: String): AppUpdateInfo? {
        val repo = "tasty-armystew/SpireAdvisorCompanion"
        val assets = fetchReleaseAssetUrls(repo, tag)
        val apk = assets.firstOrNull { (name, _) -> name.endsWith(".apk") } ?: return null
        return AppUpdateInfo(
            versionTag = tag,
            apkUrl = apk.second,
            apkName = apk.first,
            isPreRelease = tag.contains("-beta") || tag.contains("-rc")
        )
    }

    fun checkAppUpdate(currentVersion: String): AppUpdateInfo? {
        val repo = "tasty-armystew/SpireAdvisorCompanion"
        val latestTag = fetchLatestReleaseTag(repo)
        if (!latestTag.startsWith("v") || !isNewerVersion(latestTag, currentVersion)) {
            return null
        }
        return fetchApkForTag(latestTag)
    }

    fun downloadApkUpdate(
        context: Context,
        apkUrl: String,
        apkName: String,
        onProgress: (Int) -> Unit
    ): File {
        val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
        updatesDir.listFiles()?.forEach { it.delete() }
        val dest = File(updatesDir, apkName)
        downloadFile(apkUrl, dest, onProgress)
        return dest
    }

    fun isNewerVersion(remote: String, current: String): Boolean {
        fun parse(v: String): Triple<List<Int>, Boolean, Int> {
            val clean = v.trim().removePrefix("v")
            val isPre = clean.contains("-")
            val nums = clean.substringBefore("-").split(".").map { it.toIntOrNull() ?: 0 }
            val preNum = if (isPre) {
                Regex("""(\d+)$""").find(clean.substringAfter("-"))?.groupValues?.get(1)?.toIntOrNull() ?: 0
            } else 0
            return Triple(nums, isPre, preNum)
        }
        val (rNums, rPre, rPreNum) = parse(remote)
        val (cNums, cPre, cPreNum) = parse(current)
        val len = maxOf(rNums.size, cNums.size)
        for (i in 0 until len) {
            val r = rNums.getOrElse(i) { 0 }
            val c = cNums.getOrElse(i) { 0 }
            if (r != c) return r > c
        }
        if (rPre != cPre) return !rPre && cPre
        return rPre && cPre && rPreNum > cPreNum
    }

    private fun fetchLatestReleaseTag(repo: String): String {
        val conn = (URL("https://github.com/$repo/releases/latest").openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = false
            requestMethod = "GET"
            connectTimeout = 15000
            readTimeout = 15000
            setRequestProperty("User-Agent", "SpireAdvisorCompanion/1.0")
        }
        try {
            val code = conn.responseCode
            val location = conn.getHeaderField("Location")
            if (code in 300..399 && location != null && location.contains("/releases/tag/")) {
                return location.substringAfterLast("/releases/tag/").substringBefore('?').substringBefore('#')
            }
        } finally {
            conn.disconnect()
        }
        // Fallback to GitHub API if redirect is unavailable
        return fetchJson("https://api.github.com/repos/$repo/releases/latest")
            .optString("tag_name")
            .takeIf { it.isNotEmpty() }
            ?: error("최신 릴리스 태그 조회 실패 ($repo)")
    }

    private fun fetchReleaseAssetUrls(repo: String, tag: String): List<Pair<String, String>> {
        val html = runCatching { fetchText("https://github.com/$repo/releases/expanded_assets/$tag") }.getOrNull()
        if (!html.isNullOrEmpty()) {
            val regex = Regex("""href="(/$repo/releases/download/[^"]+)"""")
            val assets = regex.findAll(html)
                .map { m ->
                    val path = m.groupValues[1]
                    val name = path.substringAfterLast('/').substringBefore('?')
                    name to "https://github.com$path"
                }
                .distinctBy { it.first }
                .toList()
            if (assets.isNotEmpty()) return assets
        }
        // Fallback to GitHub API for that specific tag
        val json = fetchJson("https://api.github.com/repos/$repo/releases/tags/$tag")
        val arr = json.getJSONArray("assets")
        return (0 until arr.length()).map { i ->
            val a = arr.getJSONObject(i)
            a.getString("name") to a.getString("browser_download_url")
        }
    }

    private fun fetchText(urlStr: String): String {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15000
            readTimeout = 15000
            setRequestProperty("User-Agent", "SpireAdvisorCompanion/1.0")
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) error("HTTP $code")
            return conn.inputStream.bufferedReader().readText()
        } finally {
            conn.disconnect()
        }
    }

    private fun fetchJson(urlStr: String): JSONObject {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15000
            readTimeout = 15000
            setRequestProperty("User-Agent", "SpireAdvisorCompanion/1.0")
            setRequestProperty("Accept", "application/vnd.github+json")
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) error("GitHub API 오류: HTTP $code")
            val text = conn.inputStream.bufferedReader().readText()
            return JSONObject(text)
        } finally {
            conn.disconnect()
        }
    }

    private fun downloadFile(urlStr: String, dest: File, onPct: (Int) -> Unit) {
        var currentUrl = urlStr
        var conn: HttpURLConnection
        var redirects = 0
        while (true) {
            require(currentUrl.startsWith("https://")) { "안전하지 않은 다운로드 URL 차단: $currentUrl" }
            conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 20000
                readTimeout = 30000
                setRequestProperty("User-Agent", "SpireAdvisorCompanion/1.0")
            }
            val code = conn.responseCode
            if (code in 300..399 && redirects < 5) {
                val loc = conn.getHeaderField("Location") ?: error("리다이렉트 URL 누락")
                currentUrl = URL(URL(currentUrl), loc).toString()
                conn.disconnect()
                redirects++
                continue
            }
            if (code !in 200..299) {
                conn.disconnect()
                error("다운로드 실패: HTTP $code")
            }
            break
        }

        val total = conn.contentLengthLong
        var downloaded = 0L
        var lastPct = -1
        conn.inputStream.use { input ->
            FileOutputStream(dest).use { output ->
                val buf = ByteArray(16384)
                while (true) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    output.write(buf, 0, read)
                    downloaded += read
                    if (total > 0) {
                        val pct = ((downloaded * 100) / total).toInt().coerceIn(0, 100)
                        if (pct != lastPct) {
                            lastPct = pct
                            onPct(pct)
                        }
                    }
                }
            }
        }
        conn.disconnect()
    }
}
