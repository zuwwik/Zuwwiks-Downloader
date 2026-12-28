package com.zuwwiks.downloader

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date
import java.util.Locale

@Composable
internal fun LogsPage(core: CoreRepository, revision: Long, language: String) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    val systemLocale = LocalConfiguration.current.locales[0]
    val locale = if (language.isBlank() || language == "system") systemLocale else Locale.forLanguageTag(language)
    val dateFormat = remember(locale) { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, locale) }
    val records by produceState(emptyList<JSONObject>(), revision) {
        value = core.command("logs").optJSONArray("value")?.objects().orEmpty()
    }
    val info = tr("Информация")
    val warning = tr("Предупреждение")
    val error = tr("Ошибка")
    val messages = mapOf(
        "Analyzing link" to tr("Анализ ссылки"),
        "Link analyzed" to tr("Ссылка обработана"),
        "Starting" to tr("Запуск загрузки"),
        "Completed" to tr("Завершено"),
        "Paused" to tr("На паузе"),
        "Cancelled" to tr("Отменено"),
        "Interrupted" to tr("Загрузка прервана"),
        "SoundCloud only offers a preview for this track." to tr("SoundCloud предоставляет только отрывок этого трека.")
    )
    fun summary(record: JSONObject): String = listOfNotNull(
        dateFormat.format(Date(record.optLong("time"))),
        when (record.text("level")) { "error" -> error; "warning" -> warning; else -> info },
        record.text("source").takeIf { it.isNotBlank() },
        record.optLong("job").takeIf { it > 0 }?.let { "#$it" }
    ).joinToString(" · ")
    fun details(record: JSONObject): String = record.text("message").let { messages[it] ?: it }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val title = tr("Скопировать логи")
                FilledTonalButton(enabled = records.isNotEmpty(), onClick = {
                    val text = records.joinToString("\n\n") { summary(it) + "\n" + details(it) }
                    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(title, text))
                }) { Text(title) }
                TextButton(enabled = records.isNotEmpty(), onClick = { scope.launch { core.command("clear_logs") } }) {
                    Text(tr("Очистить"))
                }
            }
        }
        if (records.isEmpty()) item {
            Text(tr("Пока нет записей за этот сеанс"), color = colors.onSurfaceVariant)
        }
        items(records) { record ->
            Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp), color = colors.surfaceContainerLow) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(summary(record), style = MaterialTheme.typography.labelMedium,
                        color = if (record.text("level") == "error") colors.error else colors.onSurfaceVariant)
                    Text(details(record), style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}
