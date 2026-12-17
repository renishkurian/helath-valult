package com.rklab.healthvault.ui.screens.todo

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rklab.healthvault.data.model.TodoTaskCreate
import com.rklab.healthvault.data.model.TodoTaskOut
import com.rklab.healthvault.data.model.TodoTaskUpdate
import com.rklab.healthvault.data.repository.HealthVaultRepository
import com.rklab.healthvault.ui.theme.*
import kotlinx.coroutines.launch

private val CardShape = RoundedCornerShape(16.dp)
private val ChipShape = RoundedCornerShape(20.dp)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TodoScreen(
    repository: HealthVaultRepository,
    onOpenModules: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    var tasks by remember { mutableStateOf<List<TodoTaskOut>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var filterStatus by remember { mutableStateOf<String?>(null) }
    var filterQa by remember { mutableStateOf<Boolean?>(null) }

    var showAdd by remember { mutableStateOf(false) }
    var editTask by remember { mutableStateOf<TodoTaskOut?>(null) }

    fun reload() {
        scope.launch {
            loading = true
            runCatching {
                tasks = repository.listTodoTasks(filterStatus, filterQa)
            }.onFailure {
                Toast.makeText(context, it.message ?: "Could not load tasks", Toast.LENGTH_SHORT).show()
            }
            loading = false
        }
    }

    LaunchedEffect(filterStatus, filterQa) { reload() }

    Scaffold(
        containerColor = HubBg,
        topBar = {
            TopAppBar(
                title = { Text("To Do", color = HubText, fontWeight = FontWeight.SemiBold) },
                navigationIcon = {
                    IconButton(onClick = onOpenModules) {
                        Icon(Icons.Filled.Apps, contentDescription = "Modules", tint = VaultGold)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = HubBg)
            )
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = { showAdd = true },
                containerColor = VaultGold,
                contentColor = TextDark
            ) {
                Icon(Icons.Filled.Add, contentDescription = "Add task")
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            // Filter chips
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                StatusChip("All", filterStatus == null && filterQa == null) {
                    filterStatus = null; filterQa = null
                }
                StatusChip("Pending", filterStatus == "pending") { filterStatus = "pending"; filterQa = null }
                StatusChip("QA Ready", filterQa == true) { filterQa = true; filterStatus = null }
                StatusChip("Done", filterStatus == "done") { filterStatus = "done"; filterQa = null }
            }

            if (loading) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = VaultGold)
                }
            } else if (tasks.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("No tasks yet", color = HubTextDim, fontSize = 14.sp)
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(tasks, key = { it.id }) { task ->
                        TodoTaskCard(
                            task = task,
                            onEdit = { editTask = task },
                            onToggleDone = {
                                scope.launch {
                                    val newStatus = if (task.status == "done") "pending" else "done"
                                    runCatching {
                                        repository.updateTodoTask(task.id, TodoTaskUpdate(status = newStatus))
                                        reload()
                                    }.onFailure {
                                        Toast.makeText(context, it.message ?: "Update failed", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            },
                            onDelete = {
                                scope.launch {
                                    runCatching {
                                        repository.deleteTodoTask(task.id)
                                        reload()
                                    }.onFailure {
                                        Toast.makeText(context, it.message ?: "Delete failed", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            }
                        )
                    }
                    item { Spacer(Modifier.height(80.dp)) }
                }
            }
        }
    }

    if (showAdd) {
        TodoTaskDialog(
            task = null,
            onDismiss = { showAdd = false },
            onSave = { create ->
                scope.launch {
                    runCatching {
                        repository.createTodoTask(create)
                        showAdd = false
                        reload()
                        Toast.makeText(context, "Task added", Toast.LENGTH_SHORT).show()
                    }.onFailure {
                        Toast.makeText(context, it.message ?: "Could not add task", Toast.LENGTH_LONG).show()
                    }
                }
            }
        )
    }

    editTask?.let { task ->
        TodoTaskDialog(
            task = task,
            onDismiss = { editTask = null },
            onSave = { create ->
                scope.launch {
                    runCatching {
                        repository.updateTodoTask(
                            task.id,
                            TodoTaskUpdate(
                                description = create.description,
                                final_eta = create.final_eta,
                                ready_for_qa = create.ready_for_qa,
                                notes = create.notes
                            )
                        )
                        editTask = null
                        reload()
                        Toast.makeText(context, "Task updated", Toast.LENGTH_SHORT).show()
                    }.onFailure {
                        Toast.makeText(context, it.message ?: "Could not update task", Toast.LENGTH_LONG).show()
                    }
                }
            }
        )
    }
}

@Composable
private fun StatusChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val bg = if (selected) VaultGold else HubGlass
    val fg = if (selected) TextDark else HubTextDim
    Text(
        label,
        color = fg,
        fontSize = 12.sp,
        modifier = Modifier
            .clip(ChipShape)
            .background(bg)
            .clickable { onClick() }
            .padding(horizontal = 12.dp, vertical = 6.dp)
    )
}

@Composable
private fun TodoTaskCard(
    task: TodoTaskOut,
    onEdit: () -> Unit,
    onToggleDone: () -> Unit,
    onDelete: () -> Unit
) {
    val isDone = task.status == "done"
    val statusColor = when (task.status) {
        "done" -> HubMint
        "ready_for_qa" -> HubSky
        else -> HubAmber
    }
    val statusLabel = when (task.status) {
        "done" -> "Done"
        "ready_for_qa" -> "QA Ready"
        else -> "Pending"
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = CardShape,
        color = HubGlass,
        tonalElevation = 0.dp
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        task.description,
                        color = if (isDone) HubTextDim else HubText,
                        fontWeight = FontWeight.Medium,
                        fontSize = 14.sp,
                        textDecoration = if (isDone) TextDecoration.LineThrough else TextDecoration.None,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        // Status chip
                        Text(
                            statusLabel,
                            color = statusColor,
                            fontSize = 10.sp,
                            modifier = Modifier
                                .clip(ChipShape)
                                .background(statusColor.copy(alpha = 0.15f))
                                .padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                        if (task.ready_for_qa && task.status != "ready_for_qa") {
                            Text(
                                "QA Ready",
                                color = HubSky,
                                fontSize = 10.sp,
                                modifier = Modifier
                                    .clip(ChipShape)
                                    .background(HubSky.copy(alpha = 0.15f))
                                    .padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                        Text(
                            "ETA ${task.final_eta}",
                            color = HubTextFaint,
                            fontSize = 10.sp
                        )
                    }
                }
                Row {
                    IconButton(onClick = onToggleDone, modifier = Modifier.size(36.dp)) {
                        Icon(
                            Icons.Filled.Check,
                            contentDescription = if (isDone) "Mark pending" else "Mark done",
                            tint = if (isDone) HubMint else HubTextDim,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    IconButton(onClick = onEdit, modifier = Modifier.size(36.dp)) {
                        Icon(Icons.Filled.Edit, contentDescription = "Edit", tint = HubTextDim, modifier = Modifier.size(18.dp))
                    }
                    IconButton(onClick = onDelete, modifier = Modifier.size(36.dp)) {
                        Icon(Icons.Filled.Delete, contentDescription = "Delete", tint = HubRose, modifier = Modifier.size(18.dp))
                    }
                }
            }
            if (!task.notes.isNullOrBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(task.notes, color = HubTextDim, fontSize = 12.sp, lineHeight = 17.sp)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TodoTaskDialog(
    task: TodoTaskOut?,
    onDismiss: () -> Unit,
    onSave: (TodoTaskCreate) -> Unit
) {
    var description by remember { mutableStateOf(task?.description ?: "") }
    var finalEta by remember { mutableStateOf(task?.final_eta ?: "") }
    var readyForQa by remember { mutableStateOf(task?.ready_for_qa ?: false) }
    var notes by remember { mutableStateOf(task?.notes ?: "") }
    var saving by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        containerColor = HubGlass,
        title = { Text(if (task == null) "Add Task" else "Edit Task", color = HubText, fontWeight = FontWeight.SemiBold) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    label = { Text("Description *") },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 2,
                    maxLines = 5,
                    colors = outlinedTextFieldColors()
                )
                OutlinedTextField(
                    value = finalEta,
                    onValueChange = { finalEta = it },
                    label = { Text("Final ETA * (YYYY-MM-DD)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("2026-12-31") },
                    colors = outlinedTextFieldColors()
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { readyForQa = !readyForQa }
                ) {
                    Checkbox(
                        checked = readyForQa,
                        onCheckedChange = { readyForQa = it },
                        colors = CheckboxDefaults.colors(checkedColor = VaultGold)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text("Ready for QA", color = HubText, fontSize = 14.sp)
                }
                OutlinedTextField(
                    value = notes,
                    onValueChange = { notes = it },
                    label = { Text("Notes") },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 1,
                    maxLines = 3,
                    colors = outlinedTextFieldColors()
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = description.isNotBlank() && finalEta.isNotBlank() && !saving,
                onClick = {
                    saving = true
                    onSave(
                        TodoTaskCreate(
                            description = description.trim(),
                            final_eta = finalEta.trim(),
                            ready_for_qa = readyForQa,
                            notes = notes.trim().ifBlank { null }
                        )
                    )
                }
            ) {
                Text(if (task == null) "Add" else "Save", color = VaultGold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !saving) {
                Text("Cancel", color = HubTextDim)
            }
        }
    )
}

@Composable
private fun outlinedTextFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = VaultGold,
    unfocusedBorderColor = HubStroke,
    focusedLabelColor = VaultGold,
    unfocusedLabelColor = HubTextDim,
    focusedTextColor = HubText,
    unfocusedTextColor = HubText,
    cursorColor = VaultGold
)
