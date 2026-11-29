package com.example.dutch_ice_hockey_streamer.submenus

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.example.dutch_ice_hockey_streamer.OVERLAY_TYPE_SOCIAL_STREAM_NINJA
import com.example.dutch_ice_hockey_streamer.OVERLAY_TYPE_URL
import com.example.dutch_ice_hockey_streamer.OVERLAY_TYPE_BUILT_IN
import com.example.dutch_ice_hockey_streamer.StreamingViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OverlaysSettingsScreen(
    viewModel: StreamingViewModel,
    onBack: () -> Unit
) {
    val settings by viewModel.settings.collectAsState()
    var overlays by remember(settings.overlayItems) { mutableStateOf(settings.overlayItems.sortedBy { it.level }) }

    fun saveChanges() {
        viewModel.saveOverlays(overlays)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Overlays") },
                navigationIcon = {
                    IconButton(onClick = {
                        saveChanges()
                        onBack()
                    }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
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
            item {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Overlay refresh rate", style = MaterialTheme.typography.titleMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        (1..4).forEach { divisor ->
                            FilterChip(
                                selected = settings.overlayFpsDivisor == divisor,
                                onClick = { viewModel.updateOverlayFpsDivisor(divisor) },
                                label = { Text("÷$divisor") }
                            )
                        }
                    }
                    Text(
                        "Overlays update at ${settings.framerate / settings.overlayFpsDivisor.coerceAtLeast(1)} fps " +
                            "(video ${settings.framerate} fps ÷ ${settings.overlayFpsDivisor}). Lower saves CPU.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            item {
                Text(
                    "Layer levels determine what is placed on top of what (Higher level = on top).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            itemsIndexed(overlays) { index, item ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Overlay: ${when (item.type) {
                                    OVERLAY_TYPE_URL -> "External URL"
                                    OVERLAY_TYPE_BUILT_IN -> "Built-in Hockey Graphics"
                                    else -> item.type
                                }}",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("Level ${item.level}", style = MaterialTheme.typography.bodySmall)
                                Spacer(modifier = Modifier.width(8.dp))
                                Switch(
                                    checked = item.enabled,
                                    onCheckedChange = { enabled ->
                                        overlays = overlays.toMutableList().also {
                                            it[index] = item.copy(enabled = enabled)
                                        }
                                        saveChanges()
                                    }
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        if (item.type == OVERLAY_TYPE_URL) {
                            OutlinedTextField(
                                value = item.content,
                                onValueChange = { newContent ->
                                    overlays = overlays.toMutableList().also {
                                        it[index] = item.copy(content = newContent)
                                    }
                                },
                                label = { Text("Overlay URL") },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                                keyboardActions = KeyboardActions(onDone = { saveChanges() }),
                                modifier = Modifier.fillMaxWidth()
                            )
                            Button(onClick = { saveChanges() }) { Text("Apply URL") }
                            Spacer(modifier = Modifier.height(8.dp))
                        } else if (item.type == OVERLAY_TYPE_SOCIAL_STREAM_NINJA) {
                            OutlinedTextField(
                                value = item.content,
                                onValueChange = { newContent ->
                                    overlays = overlays.toMutableList().also {
                                        it[index] = item.copy(content = newContent)
                                    }
                                    saveChanges()
                                },
                                label = { Text("Social ID") },
                                supportingText = {
                                    Text(
                                        "Only enter the Social Stream Ninja Session ID into the box which you can " +
                                            "find in the BackGround Service Dashboard running on another device. " +
                                            "For details please visit the https://socialstream.ninja/ pages for details."
                                    )
                                },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End
                        ) {
                            IconButton(
                                onClick = {
                                    if (index > 0) {
                                        val list = overlays.toMutableList()
                                        val tempLevel = list[index].level
                                        list[index] = list[index].copy(level = list[index - 1].level)
                                        list[index - 1] = list[index - 1].copy(level = tempLevel)
                                        list.sortBy { it.level }
                                        overlays = list
                                        saveChanges()
                                    }
                                },
                                enabled = index > 0
                            ) {
                                Icon(Icons.Default.ArrowUpward, contentDescription = "Move Up")
                            }
                            IconButton(
                                onClick = {
                                    if (index < overlays.size - 1) {
                                        val list = overlays.toMutableList()
                                        val tempLevel = list[index].level
                                        list[index] = list[index].copy(level = list[index + 1].level)
                                        list[index + 1] = list[index + 1].copy(level = tempLevel)
                                        list.sortBy { it.level }
                                        overlays = list
                                        saveChanges()
                                    }
                                },
                                enabled = index < overlays.size - 1
                            ) {
                                Icon(Icons.Default.ArrowDownward, contentDescription = "Move Down")
                            }
                        }
                    }
                }
            }
        }
    }
}
