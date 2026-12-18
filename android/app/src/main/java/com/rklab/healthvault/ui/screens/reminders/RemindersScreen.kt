package com.rklab.healthvault.ui.screens.reminders

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.rklab.healthvault.data.model.RepeatRule
import com.rklab.healthvault.data.model.ReminderOut
import com.rklab.healthvault.data.model.ReminderUpdate
import com.rklab.healthvault.data.repository.HealthVaultRepository
import com.rklab.healthvault.ui.theme.*
import com.rklab.healthvault.util.ReminderScheduler
import com.rklab.healthvault.util.ViewModelFactory
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

@Composable
fun RemindersScreen(repository: HealthVaultRepository, activePersonId: String?) {
    val viewModel: RemindersViewModel = viewModel(factory = ViewModelFactory(repository))
    val state by viewModel.state.collectAsState()
    val context = LocalContext.current
    var showAddDialog by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<ReminderOut?>(null) }
    var confirmDelete by remember { mutableStateOf<ReminderOut?>(null) }

    LaunchedEffect(Unit) {
        viewModel.loadAndReschedule {
            ReminderScheduler.rescheduleAll(context)
        }
    }

    Box(modifier = Modifier.fillMaxSize().background(HubBg)) {
        Column(modifier = Modifier.fillMaxSize().padding(20.dp)) {
            Text("REMINDERS", style = MaterialTheme.typography.labelMedium, color = VaultGold)
            Spacer(Modifier.height(4.dp))
            Text("Medicines & appointments", style = MaterialTheme.typography.headlineMedium, color = Ink)
            state.error?.let {
                Spacer(Modifier.height(8.dp))
                Text(it, color = StampRed)
            }
            Spacer(Modifier.height(18.dp))

            if (state.loading) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Navy) }
            } else if (state.reminders.isEmpty()) {
                Text("No reminders yet. Tap + to add a medicine or appointment reminder.", color = InkSoft)
            } else {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 90.dp)) {
                    items(state.reminders, key = { it.id }) { reminder ->
                        ReminderRow(
                            title = reminder.title,
                            description = reminder.description,
                            remindAt = reminder.remind_at,
                            repeatRule = reminder.repeat_rule,
                            canEdit = !repository.isViewer,
                            onClick = { if (!repository.isViewer) editing = reminder },
                            onDelete = { confirmDelete = reminder },
                            onComplete = {
                                viewModel.completeReminder(reminder.id) { updated ->
                                    ReminderScheduler.cancel(context, reminder.id)
                                    if (updated.is_active) {
                                        ReminderScheduler.schedule(context, updated.id, updated.title, updated.description, updated.remind_at, updated.repeat_rule)
                                    }
                                }
                            }
                        )
                    }
                }
            }
        }

        if (!repository.isViewer) {
        FloatingActionButton(
            onClick = { showAddDialog = true },
            containerColor = Navy, contentColor = TextDark,
            modifier = Modifier.align(Alignment.BottomEnd).padding(20.dp)
        ) { Icon(Icons.Filled.Add, contentDescription = "Add reminder") }
        }
    }

    editing?.let { r ->
        AddReminderDialog(
            existing = r,
            saving = state.saving,
            onDismiss = { editing = null },
            onConfirm = { title, description, remindAtIso, repeat ->
                viewModel.updateReminder(
                    r.id,
                    ReminderUpdate(title = title.trim(), description = description ?: "", remind_at = remindAtIso, repeat_rule = repeat, is_active = true)
                ) { updated ->
                    ReminderScheduler.cancel(context, updated.id)
                    if (updated.is_active) {
                        ReminderScheduler.schedule(context, updated.id, updated.title, updated.description, updated.remind_at, updated.repeat_rule)
                    }
                    editing = null
                }
            }
        )
    }

    confirmDelete?.let { r ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("Delete reminder?") },
            text = { Text("“${r.title}” will stop notifying you.") },
            confirmButton = {
                TextButton(onClick = {
                    ReminderScheduler.cancel(context, r.id)
                    viewModel.deleteReminder(r.id)
                    confirmDelete = null
                }) { Text("Delete", color = StampRed) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Cancel") } }
        )
    }

    if (showAddDialog && activePersonId != null) {
        AddReminderDialog(
            saving = state.saving,
            onDismiss = { showAddDialog = false },
            onConfirm = { title, description, remindAtIso, repeat ->
                viewModel.addReminder(activePersonId, title, description, remindAtIso, repeat) { created ->
                    ReminderScheduler.schedule(context, created.id, created.title, created.description, created.remind_at, created.repeat_rule)
                    showAddDialog = false
                }
            }
        )
    }
}

@Composable
private fun ReminderRow(
    title: String, description: String?, remindAt: String, repeatRule: RepeatRule,
    canEdit: Boolean, onClick: () -> Unit, onDelete: () -> Unit, onComplete: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(HubGlass)
            .border(1.dp, HubStroke, RoundedCornerShape(14.dp))
            .clickable(enabled = canEdit, onClick = onClick)
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Filled.Notifications, contentDescription = null, tint = Mustard)
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = Ink)
            Spacer(Modifier.height(2.dp))
            Text(
                buildString {
                    append(formatRemindAt(remindAt))
                    if (repeatRule != RepeatRule.NONE) append(" · ${repeatRule.name.lowercase()}")
                },
                style = MaterialTheme.typography.labelMedium,
                color = InkSoft
            )
            if (!description.isNullOrBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(description, style = MaterialTheme.typography.bodySmall, color = InkSoft)
            }
        }
        if (canEdit) {
            IconButton(onClick = onComplete) {
                Icon(Icons.Filled.Check, contentDescription = "Mark done", tint = Sage)
            }
            IconButton(onClick = onDelete) {
                Icon(Icons.Filled.Delete, contentDescription = "Delete reminder", tint = StampRed)
            }
        }
    }
}

private fun formatRemindAt(iso: String): String = try {
    LocalDateTime.parse(iso, DateTimeFormatter.ISO_DATE_TIME)
        .format(DateTimeFormatter.ofPattern("dd MMM, h:mm a"))
} catch (e: Exception) {
    iso
}

@Composable
private fun AddReminderDialog(
    existing: ReminderOut? = null,
    saving: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (String, String?, String, RepeatRule) -> Unit
) {
    val start = remember(existing) {
        existing?.let { runCatching { LocalDateTime.parse(it.remind_at, DateTimeFormatter.ISO_DATE_TIME) }.getOrNull() }
    }
    var title by remember { mutableStateOf(existing?.title.orEmpty()) }
    var description by remember { mutableStateOf(existing?.description.orEmpty()) }
    var date by remember { mutableStateOf(start?.toLocalDate()?.toString().orEmpty()) } // YYYY-MM-DD
    var time by remember { mutableStateOf(start?.format(DateTimeFormatter.ofPattern("HH:mm")).orEmpty()) } // HH:MM (24h)
    var repeatRule by remember { mutableStateOf(existing?.repeat_rule ?: RepeatRule.NONE) }
    val parsed = remember(date, time) {
        runCatching { LocalDateTime.parse("${date.trim()}T${time.trim()}", DateTimeFormatter.ISO_LOCAL_DATE_TIME) }.getOrNull()
    }
    val formatError = date.isNotBlank() && time.isNotBlank() && parsed == null
    var repeatMenuOpen by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (existing == null) "Add reminder" else "Edit reminder") },
        text = {
            Column {
                OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("Title, e.g. Take BP medicine") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(value = date, onValueChange = { date = it }, label = { Text("Date") }, placeholder = { Text("YYYY-MM-DD") }, singleLine = true, modifier = Modifier.weight(1f))
                    OutlinedTextField(value = time, onValueChange = { time = it }, label = { Text("Time") }, placeholder = { Text("HH:MM") }, singleLine = true, modifier = Modifier.weight(1f))
                }
                Spacer(Modifier.height(10.dp))
                Box {
                    OutlinedTextField(
                        value = repeatRule.name.lowercase().replaceFirstChar { it.uppercase() },
                        onValueChange = {}, readOnly = true, label = { Text("Repeat") },
                        modifier = Modifier.fillMaxWidth().clickable { repeatMenuOpen = true }
                    )
                    DropdownMenu(expanded = repeatMenuOpen, onDismissRequest = { repeatMenuOpen = false }) {
                        RepeatRule.entries.forEach { r ->
                            DropdownMenuItem(text = { Text(r.name.lowercase().replaceFirstChar { it.uppercase() }) }, onClick = { repeatRule = r; repeatMenuOpen = false })
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(value = description, onValueChange = { description = it }, label = { Text("Notes (optional)") }, modifier = Modifier.fillMaxWidth())
                if (formatError) {
                    Spacer(Modifier.height(6.dp))
                    Text("Use a date like 2026-04-30 and a 24-hour time like 08:30", color = StampRed, style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val iso = parsed!!.format(DateTimeFormatter.ISO_LOCAL_DATE_TIME)
                    onConfirm(title, description.ifBlank { null }, iso, repeatRule)
                },
                enabled = title.isNotBlank() && parsed != null && !saving
            ) { Text(if (saving) "Saving…" else "Save", color = Navy) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = InkSoft) } }
    )
}
