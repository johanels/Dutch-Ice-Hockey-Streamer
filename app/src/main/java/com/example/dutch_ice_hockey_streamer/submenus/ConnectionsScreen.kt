package com.example.dutch_ice_hockey_streamer.submenus

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.example.dutch_ice_hockey_streamer.RtmpConnection
import com.example.dutch_ice_hockey_streamer.StreamingViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConnectionsScreen(
    viewModel: StreamingViewModel,
    onBack: () -> Unit,
    useYouTube: Boolean = false,
    onSelectManual: () -> Unit = {}
) {
    val settings by viewModel.settings.collectAsState()
    var connections by remember(settings.connections) { mutableStateOf(settings.connections) }
    val selectedConnectionId = connections.firstOrNull { it.id == settings.activeConnectionId }?.id
        ?: connections.firstOrNull()?.id

    var showDialog by remember { mutableStateOf(false) }
    var editingId by remember { mutableStateOf<String?>(null) }
    var editTitle by remember { mutableStateOf("") }
    var editUrl by remember { mutableStateOf("") }
    var editStreamKey by remember { mutableStateOf("") }
    var showStreamKey by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("RTMP Connections") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(onClick = {
                        editingId = null
                        editTitle = "Server ${connections.size + 1}"
                        editUrl = "rtmp://"
                        editStreamKey = ""
                        showStreamKey = false
                        showDialog = true
                    }) {
                        Icon(Icons.Default.Add, contentDescription = "Add Connection")
                    }
                }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (useYouTube) {
                item { Text("YouTube is the current destination. Select a connection below to switch to manual RTMP.") }
            }
            if (connections.isEmpty()) {
                item { Text("No RTMP connections configured. Use + to add one.") }
            }
            items(connections) { conn ->
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = if (!useYouTube && conn.id == selectedConnectionId)
                            MaterialTheme.colorScheme.primaryContainer
                        else
                            MaterialTheme.colorScheme.surfaceVariant
                    )
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(text = conn.title, style = MaterialTheme.typography.titleMedium)
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                RadioButton(
                                    selected = !useYouTube && conn.id == selectedConnectionId,
                                    onClick = {
                                        viewModel.saveActiveConnectionId(conn.id)
                                        onSelectManual()
                                    }
                                )
                                IconButton(onClick = {
                                    editingId = conn.id
                                    editTitle = conn.title
                                    editUrl = conn.url
                                    editStreamKey = conn.streamKey
                                    showStreamKey = false
                                    showDialog = true
                                }) {
                                    Icon(Icons.Default.Edit, contentDescription = "Edit", tint = MaterialTheme.colorScheme.primary)
                                }
                                IconButton(onClick = {
                                    connections = connections.filter { it.id != conn.id }
                                    viewModel.saveConnections(connections)
                                }) {
                                    Icon(Icons.Default.Delete, contentDescription = "Delete", tint = MaterialTheme.colorScheme.error)
                                }
                            }
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(text = "URL: ${conn.url}", style = MaterialTheme.typography.bodySmall)
                        Text(
                            text = "Stream key: " + if (conn.streamKey.isBlank()) "not set" else "••••" + conn.streamKey.takeLast(4),
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }
        }

        if (showDialog) {
            com.example.dutch_ice_hockey_streamer.ui.StudioConfirmationDialog(
                onDismissRequest = { showDialog = false },
                title = { Text(if (editingId == null) "Add RTMP Connection" else "Edit RTMP Connection") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = editTitle,
                            onValueChange = { editTitle = it },
                            label = { Text("Title") },
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = editUrl,
                            onValueChange = { editUrl = it },
                            label = { Text("RTMP URL") },
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = editStreamKey,
                            onValueChange = { editStreamKey = it },
                            label = { Text("Stream key") },
                            singleLine = true,
                            visualTransformation = if (showStreamKey) VisualTransformation.None else PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                            trailingIcon = {
                                IconButton(onClick = { showStreamKey = !showStreamKey }) {
                                    Icon(
                                        if (showStreamKey) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                        contentDescription = if (showStreamKey) "Hide stream key" else "Show stream key"
                                    )
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                },
                confirmButton = {
                    Button(onClick = {
                        if (editingId == null) {
                            val newConn = RtmpConnection(
                                id = System.currentTimeMillis().toString(),
                                title = editTitle,
                                url = editUrl.trim(),
                                streamKey = editStreamKey.trim()
                            )
                            connections = connections + newConn
                        } else {
                            connections = connections.map {
                                if (it.id == editingId) {
                                    it.copy(title = editTitle, url = editUrl.trim(), streamKey = editStreamKey.trim())
                                } else {
                                    it
                                }
                            }
                        }
                        viewModel.saveConnections(connections)
                        showDialog = false
                    }) {
                        Text(if (editingId == null) "Add" else "Save")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showDialog = false }) {
                        Text("Cancel")
                    }
                }
            )
        }
    }
}
