package com.example.dutch_ice_hockey_streamer.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

@Composable
fun StudioDialog(
    onDismissRequest: () -> Unit,
    busy: Boolean = false,
    heading: @Composable RowScope.() -> Unit = {},
    actions: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    Dialog(
        onDismissRequest = { if (!busy) onDismissRequest() },
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false,
            decorFitsSystemWindows = false)
    ) {
        BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding().imePadding(),
            contentAlignment = Alignment.Center) {
            val compact = maxHeight < 320.dp
            val inlineActions = maxHeight < 200.dp && actions != null
            val actionWidth = minOf(maxWidth * 0.45f, 320.dp)
            Surface(
                Modifier.width(minOf(maxWidth * 0.9f, 720.dp)).height(maxHeight * 0.9f),
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surface
            ) {
                Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = if (compact) 4.dp else 16.dp),
                    verticalArrangement = Arrangement.spacedBy(if (compact) 2.dp else 8.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically,
                            content = heading)
                        if (inlineActions) {
                            Box(Modifier.widthIn(max = actionWidth)) { actions?.invoke() }
                        }
                        IconButton(onClick = onDismissRequest, enabled = !busy) {
                            Icon(Icons.Default.Close, contentDescription = "Close")
                        }
                    }
                    Column(Modifier.weight(1f).fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
                    if (!inlineActions) actions?.invoke()
                }
            }
        }
    }
}

@Composable
fun StudioConfirmationDialog(
    onDismissRequest: () -> Unit,
    title: @Composable () -> Unit,
    text: @Composable () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: (@Composable () -> Unit)? = null
) {
    StudioDialog(
        onDismissRequest = onDismissRequest,
        heading = {
            ProvideTextStyle(MaterialTheme.typography.titleMedium) {
                Box(Modifier.semantics { heading() }) { title() }
            }
        },
        actions = {
            FlowRow(Modifier.fillMaxWidth(),
                horizontalArrangement = if (dismissButton == null) Arrangement.End else Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                dismissButton?.invoke()
                confirmButton()
            }
        }
    ) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            text()
        }
    }
}
