package com.example.dutch_ice_hockey_streamer.logging

import android.app.Application
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import java.io.IOException

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LogsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val application = context.applicationContext as Application
    val scope = rememberCoroutineScope()
    var files by remember { mutableStateOf(emptyList<LogFileInfo>()) }
    var error by remember { mutableStateOf<String?>(null) }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val warning by AppLog.warning.collectAsState()

    suspend fun refresh() {
        try {
            files = AppLog.files()
            error = null
        } catch (e: IOException) {
            AppLog.e("Logs", "Could not list logs", e)
            error = "Could not read logs. Check device storage."
        } catch (e: SecurityException) {
            AppLog.e("Logs", "Log access denied", e)
            error = "Access to log storage was denied."
        }
    }

    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        val name = selected
        selected = null
        if (uri != null && name != null) {
            busy = true
            scope.launch {
                try {
                    AppLog.export(application, name, uri)
                    AppLog.i("Logs", "Exported log $name")
                    Toast.makeText(context, "Log exported", Toast.LENGTH_SHORT).show()
                } catch (e: IOException) {
                    AppLog.e("Logs", "Log export failed", e)
                    error = "Could not export log. Choose another destination and retry."
                } catch (e: SecurityException) {
                    AppLog.e("Logs", "Log export access denied", e)
                    error = "Access to the export destination was denied."
                } finally {
                    busy = false
                }
            }
        }
    }
    LaunchedEffect(Unit) { refresh() }
    Scaffold(topBar = {
        TopAppBar(title = { Text("Game logs") }, navigationIcon = {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
            }
        })
    }) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Text("The latest 10 games are kept, including the active game. Logs continue after restarting the app.")
                Text("Each entry has real date/time and timezone. Stream elapsed time starts when connected; align it with your YouTube video before creating chapters.")
                warning?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                OutlinedButton(enabled = !busy, onClick = { scope.launch { refresh() } }) { Text("Refresh logs") }
            }
            items(files, key = { it.name }) { file ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        Text(file.title, style = MaterialTheme.typography.titleSmall)
                        if (file.name.startsWith("game-")) {
                            Text("${file.name.substringBeforeLast("-")} (UTC filename)",
                                style = MaterialTheme.typography.bodySmall)
                        }
                        if (file.active) Text("Active game", color = MaterialTheme.colorScheme.primary)
                        Text("${file.bytes / 1024} KiB", style = MaterialTheme.typography.bodySmall)
                        OutlinedButton(enabled = !busy && selected == null, onClick = {
                            selected = file.name
                            exporter.launch(file.name)
                        }) { Text("Export log") }
                    }
                }
            }
            if (files.isEmpty()) item { Text("No logs available yet.") }
        }
    }
}
