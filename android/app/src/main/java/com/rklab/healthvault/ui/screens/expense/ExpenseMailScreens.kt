package com.rklab.healthvault.ui.screens.expense

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.rklab.healthvault.data.model.MailDetailOut
import com.rklab.healthvault.data.model.MailItemOut
import com.rklab.healthvault.data.repository.HealthVaultRepository
import com.rklab.healthvault.ui.theme.*
import kotlinx.coroutines.launch
import retrofit2.HttpException
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private fun mailError(t: Throwable): String = when (t) {
    is HttpException -> {
        val body = runCatching { t.response()?.errorBody()?.string() }.getOrNull().orEmpty()
        Regex("\"detail\"\\s*:\\s*\"([^\"]+)\"").find(body)?.groupValues?.getOrNull(1) ?: t.message() ?: "Request failed"
    }
    else -> t.message ?: "Something went wrong"
}

private fun mailDate(iso: String?): String {
    if (iso.isNullOrBlank()) return ""
    return runCatching {
        val local = OffsetDateTime.parse(iso).atZoneSameInstant(ZoneId.systemDefault())
        val today = java.time.LocalDate.now()
        if (local.toLocalDate() == today) local.format(DateTimeFormatter.ofPattern("h:mm a"))
        else local.format(DateTimeFormatter.ofPattern("dd MMM"))
    }.getOrElse { iso.take(10) }
}

/** "Name <a@b.com>" -> "Name". */
private fun senderName(from: String?): String =
    from.orEmpty().substringBefore('<').trim().trim('"').ifBlank { from.orEmpty() }.ifBlank { "Unknown sender" }

/** Browse the Gmail inbox connected to Expense Analyser, search in plain words. */
@Composable
fun ExpenseMailScreen(
    repository: HealthVaultRepository,
    onBack: () -> Unit,
    onOpenMail: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var mails by remember { mutableStateOf<List<MailItemOut>>(emptyList()) }
    var nextToken by remember { mutableStateOf<String?>(null) }
    var activeQuery by remember { mutableStateOf<String?>(null) }
    var input by remember { mutableStateOf("") }
    var aiSearch by remember { mutableStateOf(true) }
    var loading by remember { mutableStateOf(true) }
    var loadingMore by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var queryNote by remember { mutableStateOf<String?>(null) }

    fun load(query: String?) {
        scope.launch {
            loading = true
            error = null
            runCatching { repository.listMail(query) }
                .onSuccess { out ->
                    mails = out.items.distinctBy { it.id }; nextToken = out.next_page_token; activeQuery = out.query
                    queryNote = query?.let { "Gmail search: ${out.query}" }
                }
                .onFailure { error = mailError(it) }
            loading = false
        }
    }

    fun search() {
        val text = input.trim()
        if (text.isEmpty()) { load(null); return }
        if (!aiSearch) { load(text); return }
        scope.launch {
            loading = true
            error = null
            runCatching { repository.searchMail(text) }
                .onSuccess { out ->
                    mails = out.items.distinctBy { it.id }; nextToken = out.next_page_token; activeQuery = out.query
                    queryNote = "AI searched Gmail for: ${out.query}"
                }
                .onFailure { error = mailError(it) }
            loading = false
        }
    }

    LaunchedEffect(Unit) { load(null) }

    Column(Modifier.fillMaxSize().background(HubBg)) {
        Row(Modifier.fillMaxWidth().padding(4.dp, 4.dp, 16.dp, 0.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Ink) }
            Text("Mail", style = MaterialTheme.typography.titleLarge, color = Ink, fontWeight = FontWeight.Bold)
        }
        Column(Modifier.padding(horizontal = 16.dp)) {
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                placeholder = { Text(if (aiSearch) "e.g. electricity bills from last month" else "Gmail search, e.g. from:amazon newer_than:7d") },
                leadingIcon = { Icon(if (aiSearch) Icons.Filled.AutoAwesome else Icons.Filled.Search, null, tint = InkSoft) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { search() }),
                modifier = Modifier.fillMaxWidth()
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = aiSearch, onClick = { aiSearch = true }, label = { Text("Ask in words (AI)") })
                FilterChip(selected = !aiSearch, onClick = { aiSearch = false }, label = { Text("Gmail search") })
                Spacer(Modifier.weight(1f))
                if (input.isNotBlank() || activeQuery != "in:inbox") {
                    TextButton(onClick = { input = ""; load(null) }) { Text("Inbox", color = InkSoft) }
                }
            }
            queryNote?.let { Text(it, color = InkSoft, style = MaterialTheme.typography.labelSmall) }
            error?.let { Text(it, color = StampRed, modifier = Modifier.padding(vertical = 6.dp)) }
        }
        when {
            loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Navy) }
            mails.isEmpty() && error == null -> Text("No mail found.", color = InkSoft, modifier = Modifier.padding(20.dp))
            else -> LazyColumn(contentPadding = PaddingValues(12.dp, 8.dp, 12.dp, 24.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(mails, key = { it.id ?: it.hashCode().toString() }) { m ->
                    Column(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(HubGlass)
                            .clickable(enabled = m.id != null) { m.id?.let(onOpenMail) }
                            .padding(12.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(senderName(m.from_addr), color = Ink, fontWeight = FontWeight.SemiBold, maxLines = 1,
                                overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            Text(mailDate(m.received_at), color = InkSoft, style = MaterialTheme.typography.labelSmall)
                        }
                        Text(m.subject ?: "(no subject)", color = Ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (!m.snippet.isNullOrBlank()) {
                            Text(m.snippet, color = InkSoft, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                if (nextToken != null) {
                    item {
                        Box(Modifier.fillMaxWidth().padding(8.dp), contentAlignment = Alignment.Center) {
                            OutlinedButton(enabled = !loadingMore, onClick = {
                                scope.launch {
                                    loadingMore = true
                                    runCatching { repository.listMail(activeQuery, nextToken) }
                                        .onSuccess { out -> mails = (mails + out.items).distinctBy { it.id }; nextToken = out.next_page_token }
                                        .onFailure { error = mailError(it) }
                                    loadingMore = false
                                }
                            }) { Text(if (loadingMore) "Loading…" else "Load more") }
                        }
                    }
                }
            }
        }
    }
}

/** One email, with an AI reply draft (Gmail access is read-only; nothing is sent). */
@Composable
fun ExpenseMailDetailScreen(repository: HealthVaultRepository, messageId: String, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var mail by remember { mutableStateOf<MailDetailOut?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var instructions by remember { mutableStateOf("") }
    var draft by remember { mutableStateOf<String?>(null) }
    var drafting by remember { mutableStateOf(false) }

    LaunchedEffect(messageId) {
        runCatching { repository.getMail(messageId) }
            .onSuccess { mail = it }
            .onFailure { error = mailError(it) }
    }

    Column(Modifier.fillMaxSize().background(HubBg)) {
        Row(Modifier.fillMaxWidth().padding(4.dp, 4.dp, 16.dp, 0.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Ink) }
            Text("Mail", style = MaterialTheme.typography.titleLarge, color = Ink, fontWeight = FontWeight.Bold)
        }
        error?.let { Text(it, color = StampRed, modifier = Modifier.padding(20.dp)) }
        val m = mail
        if (m == null) {
            if (error == null) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Navy) }
            return@Column
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
            Text(m.subject ?: "(no subject)", style = MaterialTheme.typography.titleMedium, color = Ink, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(4.dp))
            Text(m.from_addr.orEmpty(), color = InkSoft, style = MaterialTheme.typography.bodySmall)
            Text(mailDate(m.received_at), color = InkSoft, style = MaterialTheme.typography.labelSmall)
            Spacer(Modifier.height(14.dp))
            SelectionContainer {
                Text(m.text?.ifBlank { null } ?: m.snippet.orEmpty(), color = Ink, style = MaterialTheme.typography.bodyMedium)
            }
            Spacer(Modifier.height(20.dp))
            HorizontalDivider(color = LineColor)
            Spacer(Modifier.height(14.dp))
            Text("REPLY WITH AI", style = MaterialTheme.typography.labelMedium, color = VaultGold)
            Text("Vault Hub only drafts it. Copy it into Gmail to send.", color = InkSoft, style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = instructions,
                onValueChange = { instructions = it },
                label = { Text("How to reply (optional)") },
                placeholder = { Text("e.g. politely ask for a corrected invoice") },
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(8.dp))
            Button(
                enabled = !drafting,
                onClick = {
                    scope.launch {
                        drafting = true
                        runCatching { repository.draftMailReply(messageId, instructions.trim().ifBlank { null }) }
                            .onSuccess { draft = it.reply; error = null }
                            .onFailure { error = mailError(it) }
                        drafting = false
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = Navy)
            ) {
                Icon(Icons.Filled.AutoAwesome, null, tint = TextDark)
                Spacer(Modifier.width(6.dp))
                Text(if (drafting) "Drafting…" else if (draft == null) "Draft a reply" else "Draft again", color = TextDark)
            }
            draft?.let { reply ->
                Spacer(Modifier.height(12.dp))
                SelectionContainer {
                    Text(
                        reply, color = Ink,
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(HubGlass)
                            .border(1.dp, HubStroke, RoundedCornerShape(12.dp)).padding(14.dp)
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                    OutlinedButton(onClick = {
                        context.getSystemService(ClipboardManager::class.java)
                            ?.setPrimaryClip(ClipData.newPlainText("Reply draft", reply))
                        Toast.makeText(context, "Reply copied", Toast.LENGTH_SHORT).show()
                    }) { Text("Copy") }
                    OutlinedButton(onClick = {
                        context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_SUBJECT, "Re: ${m.subject.orEmpty()}")
                            putExtra(Intent.EXTRA_TEXT, reply)
                        }, "Send reply with"))
                    }) { Text("Share to email app") }
                }
            }
            Spacer(Modifier.height(40.dp))
        }
    }
}
