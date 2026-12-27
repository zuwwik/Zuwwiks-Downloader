package com.zuwwiks.downloader

import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

fun JSONArray.objects(): List<JSONObject> = (0 until length()).mapNotNull { optJSONObject(it) }
fun JSONObject.objects(key: String): List<JSONObject> = optJSONArray(key)?.objects().orEmpty()
fun JSONObject.obj(key: String): JSONObject = optJSONObject(key) ?: JSONObject()
fun JSONObject.text(key: String): String = optString(key, "").takeUnless { it == "null" }.orEmpty()

class DownloaderApplication : Application() {
    lateinit var core: CoreRepository
        private set

    override fun onCreate() {
        super.onCreate()
        core = CoreRepository(this)
    }
}

class CoreRepository(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private val exportLock = Mutex()
    internal val outputStorage = OutputStorage(context)
    private var handle = 0L
    private val mutableState = MutableStateFlow(JSONObject())
    val state = mutableState.asStateFlow()
    private val mutableError = MutableStateFlow("")
    val error = mutableError.asStateFlow()
    private val mutableReady = MutableStateFlow(false)
    private val mutableStartupError = MutableStateFlow("")
    val startupError = mutableStartupError.asStateFlow()
    @Volatile private var suspendedBySystem = false
    val ready = mutableReady.asStateFlow()
    private var watch: Job? = null

    init {
        scope.launch {
            try {
                val config = Runtime.prepare(context)
                lock.withLock { handle = NativeCore.open(config.toString()) }
                refresh()
                mutableReady.value = true
                updateNetwork()
                ensureWatcher()
            } catch (error: Exception) {
                mutableStartupError.value = translated(error.message ?: "Ошибка запуска")
            }
        }
        val manager = context.getSystemService(ConnectivityManager::class.java)
        manager.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { scope.launch { updateNetwork() } }
            override fun onLost(network: Network) { scope.launch { updateNetwork() } }
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                scope.launch { updateNetwork() }
            }
        })
    }

    suspend fun command(op: String, vararg values: Pair<String, Any?>): JSONObject =
        withContext(Dispatchers.IO) {
            val request = JSONObject().put("op", op)
            for ((key, value) in values) request.put(key, value)
            val result = lock.withLock {
                if (handle == 0L) JSONObject().put("ok", false).put("error", "Ядро ещё загружается")
                else JSONObject(NativeCore.request(handle, request.toString()))
            }
            if (!result.optBoolean("ok")) mutableError.value = result.text("error")
            refresh()
            if (op == "settings") updateNetwork()
            ensureWatcher()
            result
        }

    suspend fun refresh(): JSONObject = withContext(Dispatchers.IO) {
        lock.withLock {
            if (handle != 0L) {
                val previous = mutableState.value
                val request = JSONObject().put("op", "snapshot").put("since", previous.optLong("revision"))
                    .put("incremental", true)
                val response = JSONObject(NativeCore.request(handle, request.toString()))
                response.optJSONObject("value")?.let { snapshot ->
                    snapshot.put("jobs", mergeJobs(previous, snapshot))
                    if (!snapshot.has("probe")) snapshot.put("probe", previous.obj("probe"))
                    if (!snapshot.has("settings")) snapshot.put("settings", previous.obj("settings"))
                    previous.optJSONArray("sources")?.let { snapshot.put("sources", it) }
                    previous.optJSONArray("accounts")?.let { accounts ->
                        if (accounts.toString() == snapshot.optJSONArray("accounts")?.toString()) snapshot.put("accounts", accounts)
                    }
                    if (snapshot.text("error").isNotBlank() && snapshot.text("error") != previous.text("error"))
                        mutableError.value = snapshot.text("error")
                    mutableState.value = snapshot
                }
            }
            mutableState.value
        }
    }

    private fun mergeJobs(previous: JSONObject, snapshot: JSONObject): JSONArray {
        val updates = snapshot.objects("jobs")
        if (snapshot.optBoolean("partial_jobs")) {
            if (updates.isEmpty()) return previous.optJSONArray("jobs") ?: JSONArray()
            val byId = updates.associateBy { it.optLong("id") }
            return JSONArray(previous.objects("jobs").map { job -> byId[job.optLong("id")] ?: job })
        }

        val byId = previous.objects("jobs").associateBy { it.optLong("id") }
        return JSONArray(updates.map { job ->
            val prior = byId[job.optLong("id")]
            if (prior != null && prior.optLong("version") == job.optLong("version")) prior else job
        })
    }

    private fun ensureWatcher() {
        synchronized(this) {
            if (watch?.isActive == true || !mutableState.value.optBoolean("busy")) return
            watch = scope.launch {
                while (isActive) {
                    delay(250)
                    if (!refresh().optBoolean("busy")) break
                }
            }
        }
    }

    suspend fun updateNetwork() {
        if (!ready.value) return
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val capabilities = manager.getNetworkCapabilities(manager.activeNetwork)
        val wifi = capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        val allowed = !suspendedBySystem && capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true &&
            (!state.value.obj("settings").optBoolean("wifi_only") || wifi)
        val request = JSONObject().put("op", "network").put("allowed", allowed)
        lock.withLock { if (handle != 0L) NativeCore.request(handle, request.toString()) }
        refresh()
        ensureWatcher()
    }

    private fun translated(source: String, vararg arguments: Any): String =
        localize(context, state.value.obj("settings").text("language"), source, *arguments)

    fun clearError() { mutableError.value = "" }

    suspend fun chooseFolder(rule: String, uri: Uri) = withContext(Dispatchers.IO) {
        try {
            context.contentResolver.takePersistableUriPermission(uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            command("folder", "key" to rule, "path" to uri.toString())
        } catch (error: SecurityException) {
            mutableError.value = translated("Не удалось получить доступ к папке")
        }
    }

    suspend fun importCookies(uri: Uri, source: String = "youtube") = withContext(Dispatchers.IO) {
        val temporary = File.createTempFile("session", ".txt", context.cacheDir)
        try {
            context.contentResolver.openInputStream(uri)?.use { source ->
                temporary.outputStream().use { output ->
                    val buffer = ByteArray(8192)
                    var total = 0
                    while (true) {
                        val count = source.read(buffer)
                        if (count < 0) break
                        total += count
                        check(total <= 8 * 1024 * 1024) { "Файл cookies слишком большой" }
                        output.write(buffer, 0, count)
                    }
                }
            } ?: error("Не удалось открыть файл")
            command("import_cookies", "source" to source, "path" to temporary.absolutePath)
        } catch (error: Exception) {
            mutableError.value = translated(error.message.orEmpty())
        } finally {
            temporary.delete()
        }
    }

    fun startBackground() {
        suspendedBySystem = false
        scope.launch { updateNetwork() }
        val scheduler = context.getSystemService(JobScheduler::class.java)
        if (Build.VERSION.SDK_INT >= 34) {
            val job = JobInfo.Builder(JOB_ID, ComponentName(context, DownloadJobService::class.java))
                .setUserInitiated(true)
                .setRequiredNetworkType(if (state.value.obj("settings").optBoolean("wifi_only"))
                    JobInfo.NETWORK_TYPE_UNMETERED else JobInfo.NETWORK_TYPE_ANY)
                .build()
            if (scheduler.getPendingJob(JOB_ID) != null) return
            try {
                if (scheduler.schedule(job) == JobScheduler.RESULT_SUCCESS) return
            } catch (_: IllegalStateException) {
                // The activity may have lost visibility between accepting and scheduling the request.
            }
        }
        try {
            context.startForegroundService(Intent(context, DownloadService::class.java))
        } catch (error: Exception) {
            mutableError.value = translated(error.message ?: "Не удалось запустить фоновую загрузку")
        }
    }

    suspend fun exportCompleted(attempted: MutableSet<String> = mutableSetOf()) = withContext(Dispatchers.IO) {
        exportLock.withLock {
            for (job in refresh().objects("jobs").filter { it.text("status") == "completed" }) {
                for (file in job.objects("files").filter { it.text("uri").isBlank() }) {
                    if (!attempted.add(file.text("path"))) continue
                    try {
                        export(job, file)
                    } catch (error: Exception) {
                        mutableError.value = translated("Не удалось сохранить файл: %1", translated(error.message.orEmpty()))
                    }
                }
            }
        }
    }

    suspend fun exportFile(id: Long, path: String) = withContext(Dispatchers.IO) {
        exportLock.withLock {
            val job = refresh().objects("jobs").firstOrNull {
                it.optLong("id") == id && it.text("status") == "completed"
            } ?: return@withLock
            val record = job.objects("files").firstOrNull {
                it.text("path") == path && it.text("uri").isBlank()
            } ?: return@withLock
            try {
                export(job, record)
            } catch (failure: Exception) {
                mutableError.value = translated("Не удалось сохранить файл: %1", translated(failure.message.orEmpty()))
            }
        }
    }

    private suspend fun export(job: JSONObject, record: JSONObject) {
        val destination = outputStorage.allocate(job, record)
        val path = record.text("path")
        val id = job.optLong("id")
        if (record.text("pending_uri") != destination.file.toString()) {
            check(command("export_pending", "id" to id, "path" to path,
                "uri" to destination.file.toString(), "container_uri" to destination.folder.toString()).optBoolean("ok"))
        }
        val name = outputStorage.write(record, destination)
        val recorded = command("exported", "id" to id, "path" to path,
            "uri" to destination.file.toString(), "container_uri" to destination.folder.toString(), "name" to name)
        if (recorded.optBoolean("ok")) {
            val source = File(path)
            source.delete()
            val root = File(context.filesDir, "downloads")
            var folder = source.parentFile
            while (folder != null && folder != root && folder.delete()) folder = folder.parentFile
        }
    }

    suspend fun deleteFile(id: Long, path: String) = withContext(Dispatchers.IO) {
        exportLock.withLock {
            val job = refresh().objects("jobs").firstOrNull { it.optLong("id") == id && it.text("status") == "completed" }
                ?: return@withLock
            val file = job.objects("files").firstOrNull { it.text("path") == path } ?: return@withLock
            try {
                outputStorage.delete(file)
                command("forget_file", "id" to id, "path" to path)
            } catch (failure: Exception) {
                mutableError.value = translated(failure.message.orEmpty())
            }
        }
    }

    fun notification(snapshot: JSONObject = state.value): Notification {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, translated("Загрузки"), NotificationManager.IMPORTANCE_LOW))
        val jobs = snapshot.objects("jobs").filter {
            it.text("status") in listOf("queued", "downloading", "processing", "pausing", "cancelling")
        }
        val first = jobs.firstOrNull()
        val progress = first?.obj("progress") ?: JSONObject()
        val total = progress.optLong("total")
        val percentage = if (total > 0) (progress.optLong("bytes").toDouble() / total * 100).toInt().coerceIn(0, 100) else 0
        val launch = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(context, CHANNEL)
            .setContentTitle(first?.obj("media")?.text("title")?.ifBlank { "Zuwwiks Downloader" } ?: "Zuwwiks Downloader")
            .setContentText(if (jobs.isEmpty()) translated("Сохранение файлов") else translated("Загрузки · %1", jobs.size))
            .setSmallIcon(R.drawable.ic_downloader_mono)
            .setProgress(100, percentage, total <= 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(launch)
            .build()
    }

    suspend fun suspendTransfers(userInitiated: Boolean) {
        suspendedBySystem = true
        if (userInitiated) {
            for (job in refresh().objects("jobs").filter {
                it.text("status") in listOf("queued", "downloading", "processing")
            }) command("control", "id" to job.optLong("id"), "action" to "pause")
        }
        updateNetwork()
    }

    suspend fun monitor(update: (Notification) -> Unit) {
        suspendedBySystem = false
        while (!ready.value) {
            if (startupError.value.isNotBlank()) return
            delay(250)
        }
        var idle = 0
        val attemptedExports = mutableSetOf<String>()
        while (currentCoroutineContext().isActive) {
            updateNetwork()
            val snapshot = refresh()
            update(notification(snapshot))
            exportCompleted(attemptedExports)
            val jobs = snapshot.objects("jobs")
            val pending = jobs.any { it.text("status") in listOf("queued", "downloading", "processing", "pausing", "cancelling") }
            if (pending) idle = 0 else idle++
            if (idle >= 3) return
            delay(1000)
        }
    }

    companion object {
        const val JOB_ID = 44201
        const val NOTIFICATION_ID = 44202
        const val CHANNEL = "downloads"
    }
}
