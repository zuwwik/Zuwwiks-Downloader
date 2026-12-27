package com.zuwwiks.downloader

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

private val catalogCache = ConcurrentHashMap<String, Map<String, String>>()
private val LocalCatalog = staticCompositionLocalOf<Map<String, String>> { emptyMap() }

private fun catalog(context: Context, language: String): Map<String, String> {
    if (language == "ru") return emptyMap()
    val code = if (language == "uk") "uk" else "en"
    return catalogCache.computeIfAbsent(code) {
        val data = JSONObject(context.assets.open("locales/$code.json").bufferedReader().use { it.readText() })
        data.keys().asSequence().associateWith(data::getString)
    }
}

private fun interpolate(value: String, arguments: Array<out Any>): String =
    arguments.foldIndexed(value) { index, text, argument -> text.replace("%${index + 1}", argument.toString()) }

internal fun localize(context: Context, preference: String, source: String, vararg arguments: Any): String {
    val language = preference.takeUnless { it.isBlank() || it == "system" }
        ?: context.resources.configuration.locales[0].language
    return interpolate(catalog(context, language)[source] ?: source, arguments)
}

@Composable
internal fun AppLanguage(preference: String, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val system = LocalConfiguration.current.locales[0].language
    val language = preference.takeUnless { it.isBlank() || it == "system" } ?: system
    val strings = remember(language) { catalog(context, language) }
    CompositionLocalProvider(LocalCatalog provides strings, content = content)
}

@Composable
internal fun tr(source: String, vararg arguments: Any): String =
    interpolate(LocalCatalog.current[source] ?: source, arguments)
