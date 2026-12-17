package com.rklab.healthvault.ui.screens.trash

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.rklab.healthvault.data.repository.HealthVaultRepository
import com.rklab.healthvault.ui.components.VaultBackLink
import com.rklab.healthvault.ui.components.VaultCardShape
import com.rklab.healthvault.ui.components.VaultPageHeader
import com.rklab.healthvault.ui.theme.HubBg
import com.rklab.healthvault.ui.theme.HubGlass
import com.rklab.healthvault.ui.theme.HubStroke
import com.rklab.healthvault.ui.theme.HubText
import com.rklab.healthvault.ui.theme.HubTextDim
import com.rklab.healthvault.ui.theme.HubViolet
import com.rklab.healthvault.ui.theme.StampRed
import com.rklab.healthvault.ui.theme.VaultGold
import kotlinx.coroutines.launch

/** Which module's trash to show. Value is the nav-route argument. */
enum class TrashKind(val route: String, val eyebrow: String, val title: String, val back: String) {
    DOCUMENTS("documents", "HEALTH · TRASH", "Deleted documents", "← Back"),
    DIARY("diary", "DIARY · TRASH", "Deleted entries", "← Diary"),
    LOCKER("locker", "LOCKER · TRASH", "Deleted documents", "← Locker"),
    URLS("urls", "LINKS · TRASH", "Deleted links", "← Links");

    companion object {
        fun from(route: String?): TrashKind = values().firstOrNull { it.route == route } ?: DOCUMENTS
    }
}

private data class TrashRow(val id: String, val title: String, val subtitle: String)

private suspend fun HealthVaultRepository.loadTrash(kind: TrashKind): List<TrashRow> = when (kind) {
    TrashKind.DOCUMENTS -> listDocumentTrash().map {
        TrashRow(it.id, it.title, listOfNotNull(it.custom_category ?: it.category.name.lowercase().replace('_', ' '), it.doc_date).joinToString(" · "))
    }
    TrashKind.DIARY -> listDiaryTrash().map {
        TrashRow(it.id, it.title.ifBlank { "Untitled" }, listOfNotNull(it.entry_date.ifBlank { null }, it.category_name).joinToString(" · "))
    }
    TrashKind.LOCKER -> listLockerTrash().map { TrashRow(it.id, it.title, it.type_label) }
    TrashKind.URLS -> listUrlTrash().map { TrashRow(it.id, it.title.ifBlank { it.url }, it.url) }
}

private suspend fun HealthVaultRepository.restoreFromTrash(kind: TrashKind, id: String) {
    when (kind) {
        TrashKind.DOCUMENTS -> restoreDocument(id)
        TrashKind.DIARY -> restoreDiary(id)
        TrashKind.LOCKER -> restoreLocker(id)
        TrashKind.URLS -> restoreUrl(id)
    }
}

private suspend fun HealthVaultRepository.deleteFromTrash(kind: TrashKind, id: String) = when (kind) {
    TrashKind.DOCUMENTS -> deleteDocumentForever(id)
    TrashKind.DIARY -> deleteDiaryForever(id)
    TrashKind.LOCKER -> deleteLockerForever(id)
    TrashKind.URLS -> deleteUrlForever(id)
}

private suspend fun HealthVaultRepository.emptyTrash(kind: TrashKind) = when (kind) {
    TrashKind.DOCUMENTS -> emptyDocumentTrash()
    TrashKind.DIARY -> emptyDiaryTrash()
    TrashKind.LOCKER -> emptyLockerTrash()
    TrashKind.URLS -> emptyUrlTrash()
}

@Composable
fun ModuleTrashScreen(repository: HealthVaultRepository, kind: TrashKind, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var rows by remember { mutableStateOf<List<TrashRow>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var confirmEmpty by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf<TrashRow?>(null) }

    fun toast(msg: String) = Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()

    fun reload() {
        scope.launch {
            loading = true
            runCatching { repository.loadTrash(kind) }
                .onSuccess { rows = it }
                .onFailure { toast(it.message ?: "Could not load trash") }
            loading = false
        }
    }

    fun act(label: String, block: suspend () -> Unit) {
        scope.launch {
            runCatching { block() }
                .onSuccess { toast(label); reload() }
                .onFailure { toast(it.message ?: "Action failed") }
        }
    }

    LaunchedEffect(kind) { reload() }

    Column(
        Modifier
            .fillMaxSize()
            .background(HubBg)
            .padding(20.dp)
    ) {
        VaultBackLink(kind.back, onBack)
        VaultPageHeader(eyebrow = kind.eyebrow, title = kind.title)
        Text(
            "Restore items or delete them for good.",
            color = HubTextDim,
            style = MaterialTheme.typography.bodySmall
        )
        if (rows.isNotEmpty()) {
            TextButton(onClick = { confirmEmpty = true }) { Text("Empty trash", color = StampRed) }
        }
        when {
            loading && rows.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = VaultGold)
            }
            rows.isEmpty() -> Text("Trash is empty.", color = HubTextDim, modifier = Modifier.padding(top = 12.dp))
            else -> LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(rows, key = { it.id }) { row ->
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clip(VaultCardShape)
                            .background(HubGlass)
                            .border(1.dp, HubStroke, VaultCardShape)
                            .padding(14.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                Modifier
                                    .size(42.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(HubViolet.copy(alpha = 0.18f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(row.title.take(1).uppercase(), color = HubViolet, fontWeight = FontWeight.Bold)
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(row.title, color = HubText, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (row.subtitle.isNotBlank()) {
                                    Text(row.subtitle, color = HubTextDim, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                        Row {
                            TextButton(onClick = { act("Restored") { repository.restoreFromTrash(kind, row.id) } }) {
                                Text("Restore", color = VaultGold)
                            }
                            TextButton(onClick = { confirmDelete = row }) {
                                Text("Delete forever", color = StampRed)
                            }
                        }
                    }
                }
            }
        }
    }

    if (confirmEmpty) {
        AlertDialog(
            onDismissRequest = { confirmEmpty = false },
            title = { Text("Empty trash?") },
            text = { Text("${rows.size} item(s) will be deleted permanently, including their files. This cannot be undone.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmEmpty = false
                    act("Trash emptied") { repository.emptyTrash(kind) }
                }) { Text("Delete all", color = StampRed) }
            },
            dismissButton = { TextButton(onClick = { confirmEmpty = false }) { Text("Cancel") } }
        )
    }
    confirmDelete?.let { row ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("Delete forever?") },
            text = { Text("“${row.title}” will be removed permanently. This cannot be undone.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = null
                    act("Deleted") { repository.deleteFromTrash(kind, row.id) }
                }) { Text("Delete", color = StampRed) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Cancel") } }
        )
    }
}
