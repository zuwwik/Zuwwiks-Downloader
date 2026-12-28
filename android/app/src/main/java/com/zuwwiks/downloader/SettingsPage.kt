package com.zuwwiks.downloader

import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

internal enum class SettingsSection(val title: String, val subtitle: String?, val icon: Int) {
    Appearance("Внешний вид", "Тема, язык и цвета", R.drawable.ic_settings),
    Downloads("Загрузки", "Сеть, скорость и очередь", R.drawable.ic_downloads),
    Folders("Папки сохранения", "Общая папка и правила", R.drawable.ic_folder),
    Accounts("Аккаунты", "Импорт cookies", R.drawable.ic_person),
    Sources("Поддерживаемые источники", null, R.drawable.ic_link)
}

@Composable
internal fun SettingsPage(
    core: CoreRepository, settings: JSONObject, sourceArray: JSONArray?, accountArray: JSONArray?,
    section: SettingsSection?, onSection: (SettingsSection) -> Unit
) {
    val sectionStates = rememberSaveableStateHolder()
    val colors = MaterialTheme.colorScheme
    if (section == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 600.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Surface(shape = RoundedCornerShape(28.dp), color = colors.surfaceContainerLow) {
                    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                        SettingsSection.entries.forEachIndexed { index, item ->
                            if (index > 0) HorizontalDivider(Modifier.padding(start = 56.dp, end = 16.dp),
                                color = colors.outlineVariant)
                            ListItem(
                                supportingContent = item.subtitle?.let { subtitle -> { Text(tr(subtitle)) } },
                                leadingContent = { Icon(painterResource(item.icon), null, tint = colors.primary) },
                                trailingContent = { Icon(painterResource(R.drawable.ic_chevron), null, tint = colors.onSurfaceVariant) },
                                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                                modifier = Modifier.clickable(role = Role.Button) { onSection(item) }
                            ) { Text(tr(item.title)) }
                        }
                    }
                }
                Text("Zuwwiks Downloader  •  ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant, modifier = Modifier.padding(horizontal = 14.dp))
            }
        }
        return
    }

    val scope = rememberCoroutineScope()
    val update: (String, Any) -> Unit = { key, value ->
        scope.launch { core.command("settings", "values" to JSONObject().put(key, value)) }
    }
    sectionStates.SaveableStateProvider(section.name) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 600.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)) {
                when (section) {
                    SettingsSection.Appearance -> AppearanceSettings(settings, update)
                    SettingsSection.Downloads -> DownloadSettings(settings, update)
                    SettingsSection.Folders -> FolderSettings(core, settings, sourceArray)
                    SettingsSection.Accounts -> AccountSettings(core, accountArray)
                    SettingsSection.Sources -> SettingsCard {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            for ((_, name) in sourceArray.entries()) {
                                Surface(color = colors.surfaceContainerHigh, shape = RoundedCornerShape(16.dp)) {
                                    Text(name, Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsCard(content: @Composable ColumnScope.() -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
    }
}

@Composable
private fun AppearanceSettings(settings: JSONObject, update: (String, Any) -> Unit) {
    val colors = MaterialTheme.colorScheme
    SettingsCard {
        Text(tr("Тема"), style = MaterialTheme.typography.titleMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            listOf("system" to tr("Система"), "light" to tr("Светлая"), "dark" to tr("Тёмная")).forEach { (key, value) ->
                FilterChip(settings.text("theme") == key, { update("theme", key) }, { Text(value) })
            }
        }
        val languages = listOf("system", "en", "ru", "uk")
        Choice(tr("Язык приложения"), listOf(tr("Системный"), "English", "Русский", "Українська"),
            languages.indexOf(settings.text("language")).coerceAtLeast(0), Modifier.fillMaxWidth()) {
            update("language", languages[it])
        }
    }
    SettingsCard {
        Text(tr("Monet · цветовая палитра"), style = MaterialTheme.typography.titleMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            listOf("system" to tr("Обои"), "#6556a6" to tr("Лаванда"), "#386a58" to tr("Мята"),
                "#a55732" to tr("Персик"), "#3f6590" to tr("Океан")).forEach { (key, label) ->
                FilterChip(settings.text("accent") == key, { update("accent", key) }, { Text(label) })
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(colors.primary, colors.secondary, colors.tertiary, colors.primaryContainer, colors.surfaceContainerHighest).forEach {
                Box(Modifier.size(36.dp).clip(RoundedCornerShape(14.dp)).background(it))
            }
        }
    }
}

@Composable
private fun DownloadSettings(settings: JSONObject, update: (String, Any) -> Unit) {
    SettingsCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(tr("Только Wi-Fi"), style = MaterialTheme.typography.titleMedium)
                Text(tr("Ожидать беспроводную сеть"), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(settings.optBoolean("wifi_only"), { update("wifi_only", it) })
        }
        Choice(tr("Параллельные загрузки"), listOf("1", "2", "3"), settings.optInt("parallel", 2) - 1,
            Modifier.fillMaxWidth()) { update("parallel", it + 1) }
        val rates = listOf(0, 512, 1024, 2048, 5120, 10240)
        Choice(tr("Ограничение скорости"), rates.map { if (it == 0) tr("Без ограничения") else tr("%1 КБ/с", it) },
            rates.indexOf(settings.optInt("rate")).coerceAtLeast(0), Modifier.fillMaxWidth()) { update("rate", rates[it]) }
    }
}

private fun JSONArray?.entries(): List<Pair<String, String>> =
    (0 until (this?.length() ?: 0)).mapNotNull { index ->
        this?.optJSONArray(index)?.let { it.optString(0) to it.optString(1) }
    }

@Composable
private fun FolderSettings(core: CoreRepository, settings: JSONObject, sourceArray: JSONArray?) {
    val scope = rememberCoroutineScope()
    val sources = remember(sourceArray) { sourceArray.entries() }
    var sourceIndex by rememberSaveable { mutableIntStateOf(0) }
    var kindIndex by rememberSaveable { mutableIntStateOf(0) }
    val source = sources.getOrNull(sourceIndex - 1)?.first
    val kind = listOf("", "video", "audio", "image")[kindIndex]
    val folderKey = when {
        source != null -> "source/$source" + if (kind.isNotEmpty()) "/$kind" else ""
        kind.isNotEmpty() -> "kind/$kind"
        else -> "default"
    }
    var pendingRule by rememberSaveable { mutableStateOf("") }
    val treePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val rule = pendingRule
        pendingRule = ""
        if (uri != null && rule.isNotBlank()) scope.launch { core.chooseFolder(rule, uri) }
    }
    SettingsCard {
        ChoiceGroup {
            Choice(tr("Источник"), listOf(tr("Все источники")) + sources.map { it.second },
                sourceIndex, Modifier.weight(1f)) { sourceIndex = it }
            Choice(tr("Тип"), listOf(tr("Все типы"), tr("Видео"), tr("Аудио"), tr("Фото")),
                kindIndex, Modifier.weight(1f)) { kindIndex = it }
        }
        val folder = settings.obj("folders").text(folderKey)
        val folderLabel = if (folder.isBlank()) {
            if (folderKey == "default") "Downloads/Zuwwiks Downloader" else tr("По общему правилу")
        } else runCatching { DocumentsContract.getTreeDocumentId(Uri.parse(folder)) }.getOrDefault(folder)
        Text(folderLabel, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(onClick = { pendingRule = folderKey; treePicker.launch(null) }) { Text(tr("Выбрать папку")) }
            if (folder.isNotBlank()) TextButton(onClick = {
                scope.launch { core.command("folder", "key" to folderKey, "path" to "") }
            }) { Text(tr("Сбросить")) }
        }
        Text(tr("Приоритет папок: источник и тип, источник, тип, общая папка."),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun AccountSettings(core: CoreRepository, accountArray: JSONArray?) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val accounts = remember(accountArray) { accountArray?.objects().orEmpty() }
    var accountIndex by rememberSaveable { mutableIntStateOf(0) }
    val account = accounts.getOrNull(accountIndex)
    var pendingAccount by rememberSaveable { mutableStateOf("") }
    val cookiePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val source = pendingAccount
        pendingAccount = ""
        if (uri != null && source.isNotEmpty()) scope.launch { core.importCookies(uri, source) }
    }
    SettingsCard {
        Choice(tr("Источник"), accounts.map { it.text("label") }, accountIndex, Modifier.fillMaxWidth()) { accountIndex = it }
        val connected = account?.optBoolean("connected") == true
        Text(if (connected) tr("Сессия добавлена") else tr("Без аккаунта"), style = MaterialTheme.typography.titleMedium)
        Text(tr("Войдите на сайте и импортируйте cookies.txt выбранного сервиса."),
            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { account?.let { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(it.text("url")))) } },
                enabled = account != null) { Text(tr("Открыть сайт")) }
            FilledTonalButton(onClick = {
                pendingAccount = account?.text("id").orEmpty()
                cookiePicker.launch(arrayOf("text/plain", "application/octet-stream", "*/*"))
            }, enabled = account != null) { Text(tr("Импорт cookies")) }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { context.startActivity(Intent(Intent.ACTION_VIEW,
                Uri.parse("https://github.com/yt-dlp/yt-dlp/wiki/Extractors#exporting-youtube-cookies"))) }) {
                Text(tr("Как экспортировать cookies"))
            }
            if (connected) TextButton(onClick = {
                scope.launch { core.command("remove_cookies", "source" to account.text("id")) }
            }) { Text(tr("Отключить")) }
        }
    }
}
