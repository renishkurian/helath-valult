package com.rklab.healthvault.ui.screens.shell

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Favorite
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.TaskAlt
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rklab.healthvault.data.model.AttentionItem
import com.rklab.healthvault.data.model.DashboardSummary
import com.rklab.healthvault.data.repository.HealthVaultRepository
import com.rklab.healthvault.ui.theme.*
import java.text.NumberFormat
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

private val TodayShape = RoundedCornerShape(20.dp)
private val TodayChipShape = RoundedCornerShape(20.dp)
private const val COLLAPSED_ITEMS = 3

private fun todayRupees(v: Double): String =
    NumberFormat.getCurrencyInstance(Locale("en", "IN")).apply { maximumFractionDigits = 0 }.format(v)

private fun severityColor(s: String): Color = when (s) {
    "high" -> HubRose
    "medium" -> HubAmber
    else -> HubTeal
}

/**
 * Landing summary at the top of the hub: what needs attention, money / health /
 * task snapshots, quick actions and the reporting agent's latest news.
 */
@Composable
fun TodayPanel(
    repository: HealthVaultRepository,
    refreshKey: Int,
    onOpenTarget: (String) -> Unit,
    onOpenReports: () -> Unit,
) {
    var summary by remember { mutableStateOf<DashboardSummary?>(null) }
    var failed by remember { mutableStateOf(false) }
    var expanded by remember { mutableStateOf(false) }

    LaunchedEffect(refreshKey) {
        runCatching { repository.dashboardSummary() }
            .onSuccess { summary = it; failed = false }
            .onFailure { failed = summary == null }
    }

    Column(Modifier.fillMaxWidth().animateContentSize()) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 2.dp, bottom = 10.dp)) {
            Text(
                "TODAY · " + LocalDate.now().format(DateTimeFormatter.ofPattern("EEE d MMM")).uppercase(),
                color = VaultGold, fontFamily = MonoFont, fontSize = 10.5.sp,
                fontWeight = FontWeight.Medium, letterSpacing = 1.2.sp, modifier = Modifier.weight(1f)
            )
            ReportsPill(unread = summary?.unread_reports ?: 0, onClick = onOpenReports)
        }

        val s = summary
        when {
            s == null && failed -> TodayCard {
                Text("Couldn't load today's summary. It refreshes when you come back to this screen.", color = HubTextDim, fontSize = 13.sp)
            }
            s == null -> TodaySkeleton()
            else -> {
                AttentionCard(s.attention, expanded, onToggle = { expanded = !expanded }, onOpenTarget = onOpenTarget)
                Spacer(Modifier.height(12.dp))
                Snapshots(s, onOpenTarget)
                Spacer(Modifier.height(12.dp))
                QuickActions(s.modules, onOpenTarget)
            }
        }
    }
}

@Composable
private fun TodayCard(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier
            .clip(TodayShape)
            .background(HubGlass)
            .border(1.dp, HubStroke, TodayShape)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .padding(16.dp),
        content = content
    )
}

@Composable
private fun ReportsPill(unread: Int, onClick: () -> Unit) {
    Row(
        Modifier
            .clip(TodayChipShape)
            .background(HubGlassHi)
            .border(1.dp, HubStroke, TodayChipShape)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = if (unread > 0) "Reports, $unread unread" else "Reports" }
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Outlined.NotificationsActive, null, tint = HubTeal, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(6.dp))
        Text("Reports", color = HubText, fontSize = 12.sp, fontWeight = FontWeight.Medium)
        if (unread > 0) {
            Spacer(Modifier.width(6.dp))
            Box(
                Modifier.clip(CircleShape).background(HubRose).padding(horizontal = 6.dp, vertical = 1.dp),
                contentAlignment = Alignment.Center
            ) { Text(if (unread > 99) "99+" else "$unread", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold) }
        }
    }
}

@Composable
private fun AttentionCard(items: List<AttentionItem>, expanded: Boolean, onToggle: () -> Unit, onOpenTarget: (String) -> Unit) {
    if (items.isEmpty()) {
        TodayCard(Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.CheckCircle, null, tint = Sage, modifier = Modifier.size(28.dp))
                Spacer(Modifier.width(12.dp))
                Column {
                    Text("All clear", color = HubText, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    Text("Nothing needs your attention right now.", color = HubTextDim, fontSize = 12.5.sp)
                }
            }
        }
        return
    }
    val high = items.count { it.severity == "high" }
    TodayCard(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                "${items.size} thing${if (items.size != 1) "s" else ""} to check",
                color = HubText, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f)
            )
            if (high > 0) Text("$high urgent", color = HubRose, fontSize = 12.sp, fontWeight = FontWeight.Medium)
        }
        Spacer(Modifier.height(8.dp))
        val shown = if (expanded) items else items.take(COLLAPSED_ITEMS)
        shown.forEach { a ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(enabled = a.target != null, role = Role.Button) { a.target?.let(onOpenTarget) }
                    .padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(Modifier.size(9.dp).clip(CircleShape).background(severityColor(a.severity)))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(a.title, color = HubText, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (!a.detail.isNullOrBlank()) {
                        Text(a.detail, color = HubTextDim, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (a.target != null) Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = HubTextDim)
            }
        }
        if (items.size > COLLAPSED_ITEMS) {
            TextButton(onClick = onToggle, contentPadding = PaddingValues(horizontal = 0.dp)) {
                Text(if (expanded) "Show less" else "Show all ${items.size}", color = HubTeal)
            }
        }
    }
}

@Composable
private fun Snapshots(s: DashboardSummary, onOpenTarget: (String) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        s.money?.let { m ->
            SnapshotCard(Icons.Outlined.AccountBalanceWallet, HubRose, "Money", onClick = { onOpenTarget("finance") }) {
                Text(todayRupees(m.expense), color = HubText, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Text("spent this month", color = HubTextDim, fontSize = 11.5.sp)
                Spacer(Modifier.height(8.dp))
                if (m.budget_total > 0) {
                    val frac = (m.budget_spent / m.budget_total).toFloat()
                    LinearProgressIndicator(
                        progress = frac.coerceIn(0f, 1f),
                        modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)),
                        color = if (frac > 1f) HubRose else if (frac >= 0.8f) HubAmber else Sage,
                        trackColor = HubStroke
                    )
                    Spacer(Modifier.height(4.dp))
                    Text("${(frac * 100).toInt()}% of budget", color = HubTextDim, fontSize = 11.sp)
                } else if (m.prev_expense > 0) {
                    Text("Last month ${todayRupees(m.prev_expense)}", color = HubTextDim, fontSize = 11.sp)
                } else {
                    Text("Income ${todayRupees(m.income)}", color = HubTextDim, fontSize = 11.sp)
                }
            }
        }
        s.health?.let { h ->
            SnapshotCard(Icons.Outlined.Favorite, HubTeal, "Health", onClick = { onOpenTarget("health") }) {
                if (h.locked) {
                    Text("Locked", color = HubText, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    Text("Open Health to unlock", color = HubTextDim, fontSize = 11.5.sp)
                } else {
                    val today = h.reminders_today.size
                    Text("$today", color = HubText, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    Text("reminder${if (today != 1) "s" else ""} today", color = HubTextDim, fontSize = 11.5.sp)
                    Spacer(Modifier.height(8.dp))
                    val next = h.reminders_today.firstOrNull() ?: h.upcoming_reminders.firstOrNull()
                    Text(
                        next?.title?.let { "Next: $it" }
                            ?: if (h.due_vaccines.isNotEmpty()) "${h.due_vaccines.size} vaccine(s) due soon" else "No upcoming reminders",
                        color = HubTextDim, fontSize = 11.sp, maxLines = 2, overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
        s.tasks?.let { t ->
            SnapshotCard(Icons.Outlined.TaskAlt, HubViolet, "To Do", onClick = { onOpenTarget("todo") }) {
                Text("${t.open}", color = HubText, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Text("open task${if (t.open != 1) "s" else ""}", color = HubTextDim, fontSize = 11.5.sp)
                Spacer(Modifier.height(8.dp))
                Text(
                    when {
                        t.overdue_count > 0 -> "${t.overdue_count} overdue"
                        t.due_today_count > 0 -> "${t.due_today_count} due today"
                        else -> "Nothing overdue"
                    },
                    color = if (t.overdue_count > 0) HubRose else HubTextDim, fontSize = 11.sp
                )
            }
        }
    }
}

@Composable
private fun SnapshotCard(
    icon: ImageVector,
    tint: Color,
    label: String,
    onClick: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    TodayCard(Modifier.width(168.dp).heightIn(min = 150.dp), onClick = onClick) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(30.dp).clip(RoundedCornerShape(10.dp)).background(tint.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center
            ) { Icon(icon, null, tint = tint, modifier = Modifier.size(16.dp)) }
            Spacer(Modifier.width(8.dp))
            Text(label, color = HubTextDim, fontSize = 12.sp, fontWeight = FontWeight.Medium)
        }
        Spacer(Modifier.height(10.dp))
        content()
    }
}

@Composable
private fun QuickActions(modules: List<String>, onOpenTarget: (String) -> Unit) {
    val actions = buildList {
        if ("finance" in modules) add(Triple("Add expense", Icons.Outlined.Add, "finance_add"))
        if ("health" in modules) add(Triple("Add reminder", Icons.Outlined.NotificationsActive, "reminders"))
        if ("todo" in modules) add(Triple("New task", Icons.Outlined.TaskAlt, "todo"))
        if ("ai" in modules) add(Triple("Ask AI", Icons.Outlined.AutoAwesome, "ai"))
    }
    if (actions.isEmpty()) return
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        actions.forEach { (label, icon, target) ->
            Row(
                Modifier
                    .heightIn(min = 44.dp)
                    .clip(TodayChipShape)
                    .background(HubGlass)
                    .border(1.dp, HubStroke, TodayChipShape)
                    .clickable(role = Role.Button) { onOpenTarget(target) }
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(icon, null, tint = HubTeal, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(label, color = HubText, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            }
        }
    }
}

@Composable
private fun TodaySkeleton() {
    val shimmer = HubGlassHi
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.fillMaxWidth().height(120.dp).clip(TodayShape).background(shimmer))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            repeat(2) { Box(Modifier.width(168.dp).height(150.dp).clip(TodayShape).background(shimmer)) }
        }
    }
}
