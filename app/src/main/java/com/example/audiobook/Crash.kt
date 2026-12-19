package com.example.audiobook

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File

/** Если прошлый запуск закончился ошибкой, показывает её текст, чтобы его можно было скопировать. */
@Composable
fun CrashGate(content: @Composable () -> Unit) {
    val ctx = LocalContext.current
    val file = remember { File(ctx.filesDir, "crash.txt") }
    var text by remember { mutableStateOf(if (file.exists()) runCatching { file.readText() }.getOrNull() else null) }
    val clipboard = LocalClipboardManager.current
    val t = text
    if (t != null) {
        Scaffold { pad ->
            Column(Modifier.padding(pad).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("В прошлый раз приложение закрылось с ошибкой", style = MaterialTheme.typography.titleMedium)
                Text("Нажмите «Копировать» и отправьте текст разработчику.", style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button({ clipboard.setText(AnnotatedString(t)) }) { Text("Копировать") }
                    TextButton({ file.delete(); text = null }) { Text("Продолжить") }
                }
                Text(t.take(4000), Modifier.weight(1f).verticalScroll(rememberScrollState()), fontSize = 11.sp)
            }
        }
    } else content()
}
