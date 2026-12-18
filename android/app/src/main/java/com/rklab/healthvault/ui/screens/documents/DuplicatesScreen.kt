package com.rklab.healthvault.ui.screens.documents

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.rklab.healthvault.data.model.DocumentOut
import com.rklab.healthvault.data.model.DuplicateGroup
import com.rklab.healthvault.data.repository.HealthVaultRepository
import com.rklab.healthvault.ui.theme.*
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/** Health documents whose files have identical content. */
@Composable
fun DuplicatesScreen(
    repository: HealthVaultRepository,
    onBack: () -> Unit,
    onOpenDocument: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var groups by remember { mutableStateOf<List<DuplicateGroup>>(emptyList()) }
    var docs by remember { mutableStateOf<Map<String, DocumentOut>>(emptyMap()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirmTrash by remember { mutableStateOf<DocumentOut?>(null) }

    fun reload() {
        scope.launch {
            loading = true
            runCatching {
                val g = repository.documentDuplicates()
                val ids = g.flatMap { it.document_ids }.distinct()
                val fetched = coroutineScope {
                    ids.map { id -> async { runCatching { repository.getDocument(id) }.getOrNull() } }.awaitAll()
                }.filterNotNull().associateBy { it.id }
                groups = g
                docs = fetched
                error = null
            }.onFailure { error = it.message ?: "Couldn't check for duplicates" }
            loading = false
        }
    }
    LaunchedEffect(Unit) { reload() }

    Column(Modifier.fillMaxSize().background(HubBg)) {
        Row(Modifier.fillMaxWidth().padding(4.dp, 4.dp, 16.dp, 0.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Ink) }
            Text("Duplicate documents", style = MaterialTheme.typography.titleLarge, color = Ink, fontWeight = FontWeight.Bold)
        }
        Text(
            "Files with exactly the same content saved more than once. Keep one and move the extras to Trash.",
            color = InkSoft, style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(horizontal = 20.dp)
        )
        error?.let { Text(it, color = StampRed, modifier = Modifier.padding(20.dp, 8.dp)) }
        when {
            loading && groups.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = Navy)
            }
            groups.isEmpty() -> Column(
                Modifier.fillMaxWidth().padding(top = 60.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Icon(Icons.Outlined.ContentCopy, null, tint = Sage, modifier = Modifier.size(40.dp))
                Spacer(Modifier.height(10.dp))
                Text("No duplicates", color = Ink, fontWeight = FontWeight.SemiBold)
                Text("Every file in your health vault is unique.", color = InkSoft)
            }
            else -> LazyColumn(
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                items(groups, key = { it.content_hash }) { g ->
                    Column(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(HubGlass)
                            .border(1.dp, HubStroke, RoundedCornerShape(16.dp)).padding(14.dp)
                    ) {
                        Text(
                            g.filenames.distinct().joinToString(", "),
                            color = Ink, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis
                        )
                        Text("${g.document_ids.size} documents hold this file", color = Mustard, style = MaterialTheme.typography.labelMedium)
                        Spacer(Modifier.height(8.dp))
                        g.document_ids.forEach { id ->
                            val d = docs[id]
                            Row(
                                Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { onOpenDocument(id) }
                                    .padding(vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(d?.title ?: "Document", color = Ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(
                                        listOfNotNull(d?.hospital_name, d?.doc_date, d?.custom_category ?: d?.category?.name?.lowercase()?.replace('_', ' '))
                                            .joinToString(" · ").ifBlank { "Tap to open" },
                                        color = InkSoft, style = MaterialTheme.typography.bodySmall
                                    )
                                }
                                if (d != null && !repository.isViewer) {
                                    IconButton(onClick = { confirmTrash = d }) {
                                        Icon(Icons.Outlined.Delete, "Move to Trash", tint = InkSoft)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    confirmTrash?.let { d ->
        AlertDialog(
            onDismissRequest = { confirmTrash = null },
            title = { Text("Move to Trash?") },
            text = { Text("“${d.title}” goes to Trash. You can restore it from Settings → Deleted health documents.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmTrash = null
                    scope.launch {
                        runCatching { repository.deleteDocument(d.id) }
                            .onFailure { error = it.message ?: "Couldn't move it to Trash" }
                        reload()
                    }
                }) { Text("Move to Trash", color = StampRed) }
            },
            dismissButton = { TextButton(onClick = { confirmTrash = null }) { Text("Cancel") } }
        )
    }
}
