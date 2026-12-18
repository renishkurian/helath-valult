package com.rklab.healthvault.ui.screens.reports

import android.widget.Toast
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.WbSunny
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rklab.healthvault.data.model.ReportOut
import com.rklab.healthvault.data.model.ReportSettingsIn
import com.rklab.healthvault.data.model.ReportSettingsOut
import com.rklab.healthvault.data.repository.HealthVaultRepository
import com.rklab.healthvault.ui.theme.*
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.TimeZone

private val ReportShape = RoundedCornerShape(16.dp)
private val WEEKDAYS = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")

private fun kindStyle(kind: String): Triple<ImageVector, Color, String> = when (kind) {
    "weekly" -> Triple(Icons.Outlined.CalendarMonth, HubViolet, "Weekly")
    "alert" -> Triple(Icons.Outlined.NotificationsActive, HubRose, "Alert")
    else -> Triple(Icons.Outlined.WbSunny, HubAmber, "Daily")
}

/** Server timestamps are naive UTC. */
private fun whenLabel(iso: String): String = runCatching {
    val utc = LocalDateTime.parse(iso.substringBefore('Z').take(19))
    val local = utc.atOffset(ZoneOffset.UTC).atZoneSameInstant(ZoneId.systemDefault())
    val mins = Duration.between(local.toInstant(), java.time.Instant.now()).toMinutes()
    when {
        mins < 1 -> "just now"
        mins < 60 -> "$mins min ago"
        mins < 24 * 60 -> "${mins / 60} h ago"
        else -> local.format(DateTimeFormatter.ofPattern("dd MMM, h:mm a"))
    }
}.getOrElse { iso.take(16).replace('T', ' ') }

private fun hourLabel(h: Int): String = when {
    h == 0 -> "12:00 AM"
    h < 12 -> "$h:00 AM"
    h == 12 -> "12:00 PM"
    else -> "${h - 12}:00 PM"
}

private fun deviceOffsetMinutes(): Int = TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 60_000

@Composable
private fun TopBar(title: String, onBack: () -> Unit, actions: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth().statusBarsPadding().padding(4.dp, 4.dp, 8.dp, 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Ink) }
        Text(title, color = Ink, fontWeight = FontWeight.Bold, fontSize = 22.sp, modifier = Modifier.weight(1f))
        actions()
    }
}

/** History of the reporting agent's digests and alerts. */
@Composable
fun ReportsScreen(repository: HealthVaultRepository, onBack: () -> Unit, onOpenSettings: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var reports by remember { mutableStateOf<List<ReportOut>>(emptyList()) }
    var settings by remember { mutableStateOf<ReportSettingsOut?>(null) }
    var filter by remember { mutableStateOf<String?>(null) }
    var openId by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var menu by remember { mutableStateOf(false) }

    fun reload() {
        scope.launch {
            runCatching {
                reports = repository.listReports()
                if (settings == null) settings = repository.reportSettings()
                error = null
            }.onFailure { error = it.message ?: "Couldn't load reports" }
            loading = false
        }
    }
    LaunchedEffect(Unit) { reload() }

    fun runNow(kind: String) {
        scope.launch {
            busy = true
            runCatching { repository.runReport(kind) }
                .onSuccess { r ->
                    if (r == null) Toast.makeText(context, "Nothing new needs an alert", Toast.LENGTH_SHORT).show()
                    else openId = r.id
                    reload()
                }
                .onFailure { error = it.message ?: "Couldn't run the report" }
            busy = false
        }
    }

    val shown = reports.filter { filter == null || it.kind == filter }

    Column(Modifier.fillMaxSize().background(HubBg)) {
        TopBar("Reports", onBack) {
            IconButton(onClick = onOpenSettings) { Icon(Icons.Outlined.Settings, "Report settings", tint = Ink) }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "More", tint = Ink) }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("Make today's digest now") }, onClick = { menu = false; runNow("daily") })
                    DropdownMenuItem(text = { Text("Make weekly review now") }, onClick = { menu = false; runNow("weekly") })
                    DropdownMenuItem(text = { Text("Check for alerts now") }, onClick = { menu = false; runNow("alerts") })
                    DropdownMenuItem(text = { Text("Mark all as read") }, onClick = {
                        menu = false
                        scope.launch { runCatching { repository.markAllReportsRead() }; reload() }
                    })
                }
            }
        }
        settings?.let { s ->
            AgentStatusBanner(s, onOpenSettings)
        }
        Row(
            Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf(null to "All", "daily" to "Daily", "weekly" to "Weekly", "alert" to "Alerts").forEach { (k, label) ->
                FilterChip(selected = filter == k, onClick = { filter = k }, label = { Text(label) })
            }
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth(), color = HubTeal)
        error?.let { Text(it, color = StampRed, modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp)) }
        when {
            loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Navy) }
            shown.isEmpty() -> Column(
                Modifier.fillMaxWidth().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Icon(Icons.Outlined.WbSunny, null, tint = HubAmber, modifier = Modifier.size(40.dp))
                Spacer(Modifier.height(10.dp))
                Text("No reports yet", color = Ink, fontWeight = FontWeight.SemiBold)
                Text(
                    "The agent sends your first digest at ${hourLabel(settings?.daily_hour ?: 8)}. Want one now?",
                    color = InkSoft, modifier = Modifier.padding(top = 4.dp)
                )
                Spacer(Modifier.height(12.dp))
                Button(onClick = { runNow("daily") }, enabled = !busy, colors = ButtonDefaults.buttonColors(containerColor = Navy)) {
                    Text("Make today's digest", color = TextDark)
                }
            }
            else -> LazyColumn(
                contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 32.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(shown, key = { it.id }) { r ->
                    ReportCard(
                        report = r,
                        open = openId == r.id,
                        onToggle = {
                            openId = if (openId == r.id) null else r.id
                            if (!r.read) scope.launch {
                                runCatching { repository.markReportRead(r.id) }.onSuccess { upd ->
                                    reports = reports.map { if (it.id == upd.id) upd else it }
                                }
                            }
                        },
                        onDelete = {
                            scope.launch {
                                runCatching { repository.deleteReport(r.id) }
                                    .onSuccess { reports = reports.filterNot { it.id == r.id } }
                                    .onFailure { error = it.message }
                            }
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun AgentStatusBanner(s: ReportSettingsOut, onOpenSettings: () -> Unit) {
    val text = if (!s.enabled) "The reporting agent is off. Tap to turn it on."
    else buildList {
        if (s.daily) add("daily digest at ${hourLabel(s.daily_hour)}")
        if (s.weekly) add("weekly review on ${WEEKDAYS.getOrElse(s.weekly_day) { "Sun" }}")
        if (s.alerts) add("alerts checked every 30 min")
    }.joinToString(" · ").ifBlank { "Only on-demand reports" }.replaceFirstChar { it.uppercase() }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
            .clip(ReportShape).background(if (s.enabled) HubTeal.copy(alpha = 0.10f) else HubRose.copy(alpha = 0.10f))
            .clickable(onClick = onOpenSettings).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(if (s.enabled) Sage else HubRose))
        Spacer(Modifier.width(10.dp))
        Text(text, color = Ink, fontSize = 13.sp)
    }
}

@Composable
private fun ReportCard(report: ReportOut, open: Boolean, onToggle: () -> Unit, onDelete: () -> Unit) {
    val (icon, tint, label) = kindStyle(report.kind)
    Column(
        Modifier.fillMaxWidth().clip(ReportShape).background(HubGlass).border(1.dp, HubStroke, ReportShape)
            .clickable(onClick = onToggle).animateContentSize().padding(14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(36.dp).clip(RoundedCornerShape(11.dp)).background(tint.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center
            ) { Icon(icon, null, tint = tint, modifier = Modifier.size(18.dp)) }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    report.title, color = Ink, fontSize = 15.sp,
                    fontWeight = if (report.read) FontWeight.Medium else FontWeight.Bold,
                    maxLines = if (open) 3 else 1, overflow = TextOverflow.Ellipsis
                )
                Text("$label · ${whenLabel(report.created_at)}", color = InkSoft, fontSize = 12.sp)
            }
            if (!report.read) Box(Modifier.size(9.dp).clip(CircleShape).background(HubTeal))
        }
        if (open) {
            Spacer(Modifier.height(12.dp))
            SelectionContainer { Text(report.body, color = Ink, fontSize = 14.sp, lineHeight = 21.sp) }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onDelete) {
                    Icon(Icons.Outlined.Delete, null, tint = InkSoft, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Delete", color = InkSoft)
                }
            }
        } else {
            val preview = report.body.lineSequence().map { it.trim().removePrefix("•").trim() }
                .firstOrNull { it.isNotBlank() && it != "Needs attention" && it != "This week" }
            if (preview != null) {
                Spacer(Modifier.height(6.dp))
                Text(preview, color = InkSoft, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** When and how the reporting agent reports. Changes save immediately. */
@Composable
fun ReportSettingsScreen(repository: HealthVaultRepository, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var s by remember { mutableStateOf<ReportSettingsOut?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var sending by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        runCatching { repository.reportSettings() }.onSuccess { s = it }.onFailure { error = it.message }
    }

    fun save(change: ReportSettingsIn) {
        scope.launch {
            // Always send the phone's time zone so "8 AM" means 8 AM here.
            runCatching { repository.updateReportSettings(change.copy(tz_offset_min = deviceOffsetMinutes())) }
                .onSuccess { s = it; error = null }
                .onFailure { error = it.message ?: "Couldn't save" }
        }
    }

    Column(Modifier.fillMaxSize().background(HubBg)) {
        TopBar("Reporting agent", onBack)
        error?.let { Text(it, color = StampRed, modifier = Modifier.padding(horizontal = 20.dp)) }
        val cur = s
        if (cur == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Navy) }
            return@Column
        }
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                "Runs on your Vault Hub server around the clock, even when this phone is off. " +
                    "It watches health, money and tasks, and tells you what needs attention.",
                color = InkSoft, fontSize = 13.sp
            )
            SettingsGroup {
                SwitchRow("Reporting agent", "Turn all automatic reports on or off", cur.enabled) { save(ReportSettingsIn(enabled = it)) }
            }
            SettingsGroup {
                SwitchRow("Daily digest", "A short summary each morning", cur.daily, enabled = cur.enabled) { save(ReportSettingsIn(daily = it)) }
                if (cur.daily && cur.enabled) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
                        Text("Send at", color = InkSoft, modifier = Modifier.weight(1f))
                        OutlinedButton(onClick = { save(ReportSettingsIn(daily_hour = (cur.daily_hour + 23) % 24)) }, contentPadding = PaddingValues(0.dp), modifier = Modifier.size(44.dp)) { Text("−") }
                        Text(hourLabel(cur.daily_hour), color = Ink, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(horizontal = 14.dp))
                        OutlinedButton(onClick = { save(ReportSettingsIn(daily_hour = (cur.daily_hour + 1) % 24)) }, contentPadding = PaddingValues(0.dp), modifier = Modifier.size(44.dp)) { Text("+") }
                    }
                }
                HorizontalDivider(color = LineColor, modifier = Modifier.padding(vertical = 8.dp))
                SwitchRow("Weekly review", "Spending vs last week and what's coming", cur.weekly, enabled = cur.enabled) { save(ReportSettingsIn(weekly = it)) }
                if (cur.weekly && cur.enabled) {
                    Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        WEEKDAYS.forEachIndexed { i, d ->
                            FilterChip(selected = cur.weekly_day == i, onClick = { save(ReportSettingsIn(weekly_day = i)) }, label = { Text(d) })
                        }
                    }
                }
                HorizontalDivider(color = LineColor, modifier = Modifier.padding(vertical = 8.dp))
                SwitchRow(
                    "Instant alerts", "Overdue vaccines, low medicines, expiring cards, budgets at 80% and 100%, overdue payments. Each alerts once.",
                    cur.alerts, enabled = cur.enabled
                ) { save(ReportSettingsIn(alerts = it)) }
            }
            Text("DELIVER BY", color = VaultGold, fontFamily = MonoFont, fontSize = 10.5.sp, modifier = Modifier.padding(start = 4.dp, top = 4.dp))
            SettingsGroup {
                SwitchRow("Phone notification", "Push to this and your other signed-in phones", cur.push, enabled = cur.enabled) { save(ReportSettingsIn(push = it)) }
                HorizontalDivider(color = LineColor, modifier = Modifier.padding(vertical = 8.dp))
                SwitchRow(
                    "Telegram",
                    if (cur.telegram_available) "Send to your vault's Telegram chats" else "Set up a Telegram bot and chat in Settings first",
                    cur.telegram, enabled = cur.enabled && (cur.telegram_available || cur.telegram)
                ) { save(ReportSettingsIn(telegram = it)) }
                HorizontalDivider(color = LineColor, modifier = Modifier.padding(vertical = 8.dp))
                SwitchRow(
                    "Email",
                    if (cur.email_available) "Send to your account email" else "The server's outgoing mail isn't set up yet",
                    cur.email, enabled = cur.enabled && (cur.email_available || cur.email)
                ) { save(ReportSettingsIn(email = it)) }
            }
            SettingsGroup {
                SwitchRow(
                    "AI-written summary",
                    if (cur.ai_available) "Adds a short plain-language opening. Sends the digest's numbers to your AI provider."
                    else "Add an AI provider first (AI → Providers)",
                    cur.ai_summary, enabled = cur.enabled && (cur.ai_available || cur.ai_summary)
                ) { save(ReportSettingsIn(ai_summary = it)) }
            }
            Button(
                onClick = {
                    scope.launch {
                        sending = true
                        runCatching { repository.runReport("daily", deliver = true) }
                            .onSuccess { Toast.makeText(context, "Digest sent. Check your notifications.", Toast.LENGTH_SHORT).show() }
                            .onFailure { error = it.message ?: "Couldn't send" }
                        sending = false
                    }
                },
                enabled = !sending,
                modifier = Modifier.fillMaxWidth().height(50.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Navy)
            ) { Text(if (sending) "Sending…" else "Send me a digest now", color = TextDark) }
            Spacer(Modifier.height(32.dp))
        }
    }
}

@Composable
private fun SettingsGroup(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(ReportShape).background(HubGlass).border(1.dp, HubStroke, ReportShape).padding(16.dp),
        content = content
    )
}

@Composable
private fun SwitchRow(title: String, subtitle: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(enabled = enabled) { onChange(!checked) }.padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, color = if (enabled) Ink else InkSoft, fontWeight = FontWeight.SemiBold)
            Text(subtitle, color = InkSoft, fontSize = 12.5.sp, lineHeight = 17.sp)
        }
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}
