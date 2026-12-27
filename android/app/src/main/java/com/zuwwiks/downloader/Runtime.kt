package com.zuwwiks.downloader

import android.content.Context
import android.system.Os
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.util.zip.ZipInputStream

object Runtime {
    fun prepare(context: Context): JSONObject {
        val runtime = File(context.noBackupFilesDir, "runtime")
        runtime.mkdirs()
        val nativeDir = File(context.applicationInfo.nativeLibraryDir)
        val digests = JSONObject(context.assets.open("runtime/digests.json").bufferedReader().use { it.readText() })
        for (name in listOf("python", "ffmpeg", "modules")) {
            val directory = File(runtime, name)
            val stamp = File(directory, ".digest")
            val digest = digests.getString("$name.zip") + ":" + digests.optString("$name.links.json")
            if (stamp.isFile && stamp.readText() == digest) continue
            val temporary = File(runtime, "$name.new")
            temporary.deleteRecursively()
            temporary.mkdirs()
            val links = if (name == "modules") JSONObject() else
                JSONObject(context.assets.open("runtime/$name.links.json").bufferedReader().use { it.readText() })
            context.assets.open("runtime/$name.zip").use { extract(it, temporary, links) }
            File(temporary, ".digest").writeText(digest)
            directory.deleteRecursively()
            check(temporary.renameTo(directory)) { "Unable to install $name runtime" }
        }
        val script = File(runtime, "worker.py")
        val scriptStamp = File(runtime, "worker.py.digest")
        val scriptDigest = digests.getString("worker.py")
        if (!script.isFile || !scriptStamp.isFile || scriptStamp.readText() != scriptDigest) {
            val temporary = File(runtime, "worker.py.new")
            context.assets.open("runtime/worker.py").use { input ->
                temporary.outputStream().use { input.copyTo(it) }
            }
            check(temporary.renameTo(script)) { "Unable to install extractor runtime" }
            scriptStamp.writeText(scriptDigest)
        }
        val bin = File(runtime, "bin").apply { mkdirs() }
        for ((name, target) in mapOf("ffmpeg" to "libffmpeg.so", "ffprobe" to "libffprobe.so")) {
            val link = File(bin, name)
            val executable = File(nativeDir, target).absolutePath
            if (runCatching { Os.readlink(link.absolutePath) }.getOrNull() == executable) continue
            link.delete()
            Os.symlink(executable, link.absolutePath)
        }
        val pythonHome = File(runtime, "python/usr")
        val ffmpegHome = File(runtime, "ffmpeg/usr")
        val modules = File(runtime, "modules")
        val environment = JSONObject()
            .put("PYTHONHOME", pythonHome.absolutePath)
            .put("LD_LIBRARY_PATH", "${pythonHome.absolutePath}/lib:${ffmpegHome.absolutePath}/lib:${nativeDir.absolutePath}")
            .put("SSL_CERT_FILE", File(modules, "certifi/cacert.pem").absolutePath)
            .put("REQUESTS_CA_BUNDLE", File(modules, "certifi/cacert.pem").absolutePath)
            .put("HOME", context.filesDir.absolutePath)
            .put("TMPDIR", context.cacheDir.absolutePath)
            .put("PATH", "${bin.absolutePath}:/system/bin:${nativeDir.absolutePath}")
        return JSONObject()
            .put("network", false)
            .put("data", File(context.filesDir, "core").absolutePath)
            .put("output", File(context.filesDir, "downloads").absolutePath)
            .put("python", File(nativeDir, "libpython.so").absolutePath)
            .put("script", script.absolutePath)
            .put("modules", modules.absolutePath)
            .put("environment", environment)
            .put("ffmpeg", bin.absolutePath)
            .put("ffmpeg_bin", File(bin, "ffmpeg").absolutePath)
            .put("js_runtime", JSONObject().put("name", "quickjs").put("path", File(nativeDir, "libqjs.so").absolutePath))
    }

    private fun extract(input: InputStream, destination: File, links: JSONObject) {
        val base = destination.canonicalFile
        val buffer = ByteArray(64 * 1024)
        ZipInputStream(input.buffered(buffer.size)).use { stream ->
            while (true) {
                val entry = stream.nextEntry ?: break
                val target = File(destination, entry.name).canonicalFile
                check(target.path.startsWith(base.path + "/")) { "Invalid package path" }
                if (!links.has(entry.name)) {
                    if (entry.isDirectory) {
                        target.mkdirs()
                    } else {
                        target.parentFile?.mkdirs()
                        target.outputStream().use { output ->
                            while (true) {
                                val count = stream.read(buffer)
                                if (count == -1) break
                                output.write(buffer, 0, count)
                            }
                        }
                    }
                }
                stream.closeEntry()
            }
        }
        for (name in links.keys()) {
            val link = File(destination, name)
            val target = links.getString(name)
            // Termux archives contain relative links within their own library directory.
            val resolved = File(link.parentFile, target).canonicalFile
            check(!target.startsWith("/") && resolved.path.startsWith(base.path + "/")) { "Invalid library link" }
            link.parentFile?.mkdirs()
            Os.symlink(target, link.absolutePath)
        }
    }
}
