package com.rklab.healthvault.ui.screens.finance

import android.Manifest
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.rklab.healthvault.data.model.*
import com.rklab.healthvault.data.repository.HealthVaultRepository
import com.rklab.healthvault.ui.theme.*
import kotlinx.coroutines.launch
import java.io.File
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale

internal val ExpenseRed = Color(0xFFFF6B7A)
internal val IncomeBlue = Color(0xFF5B9CFF)
internal val monthFmt: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM")
internal val monthLabelFmt: DateTimeFormatter = DateTimeFormatter.ofPattern("MMM yyyy")

internal val PAY_METHODS = listOf(
    "upi" to "UPI",
    "debit_card" to "Debit card",
    "credit_card" to "Credit card",
    "atm" to "ATM cash",
    "netbanking" to "Net banking",
    "cash" to "Cash",
    "other" to "Other"
)

internal fun methodLabel(key: String?): String? =
    PAY_METHODS.firstOrNull { it.first == key }?.second ?: key?.replace('_', ' ')

internal fun inr(n: Double): String {
    val sign = if (n < 0) "-" else ""
    val abs = kotlin.math.abs(n)
    val raw = String.format(Locale.US, "%.2f", abs)
    val parts = raw.split(".")
    val whole = parts[0]
    val frac = parts.getOrElse(1) { "00" }
    val body = if (whole.length <= 3) whole else {
        val last3 = whole.takeLast(3)
        var rest = whole.dropLast(3)
        val chunks = mutableListOf<String>()
        while (rest.isNotEmpty()) {
            chunks.add(0, rest.takeLast(2))
            rest = rest.dropLast(2)
        }
        (chunks + last3).joinToString(",")
    }
    return "${sign}₹ $body.$frac"
}

internal fun signedInr(type: String, amount: Double): String = when (type) {
    "income" -> "+${inr(amount)}"
    "expense" -> "−${inr(amount)}"
    else -> inr(amount)
}

internal fun txnAccent(type: String): Color = when (type) {
    "income" -> IncomeBlue
    "expense" -> ExpenseRed
    else -> PurpleAccent
}

internal fun financeInsight(
    summary: FinanceSummaryOut,
    top: FinanceReportRow?,
    highest: FinanceTxnOut?
): String {
    if (top != null && summary.expense > 0) {
        var text = "${top.name} is ${top.pct.toInt()}% of this month’s spend."
        val payee = highest?.payee
        if (!payee.isNullOrBlank() && payee != top.name) {
            text += " Largest single hit: $payee (${inr(highest.amount)})."
        }
        return text
    }
    if (summary.income > 0 && summary.expense == 0.0) {
        return "Income is in and spend is still zero — a quiet month so far."
    }
    return "Add a few expenses to see where this month is going."
}

@Composable
fun FinanceTransScreen(
    repository: HealthVaultRepository,
    onAdd: () -> Unit,
    onOpenModules: () -> Unit,
    onEdit: (String) -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var month by remember { mutableStateOf(YearMonth.now()) }
    val monthKey = month.format(monthFmt)
    var summary by remember { mutableStateOf<FinanceSummaryOut?>(null) }
    var items by remember { mutableStateOf<List<FinanceTxnOut>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    var photoTxn by remember { mutableStateOf<FinanceTxnOut?>(null) }
    var pendingDelete by remember { mutableStateOf<FinanceTxnOut?>(null) }

    fun reload() {
        scope.launch {
            runCatching {
                summary = repository.financeSummary(monthKey)
                items = repository.listFinanceTransactions(monthKey)
            }.onFailure { error = it.message }
        }
    }
    LaunchedEffect(monthKey) {
        reload()
        FinanceSmsIngestor.scanInbox(context)
    }

    Box(Modifier.fillMaxSize().background(HubBg)) {
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().padding(20.dp, 16.dp, 8.dp, 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text("MONEY MANAGER", style = MaterialTheme.typography.labelMedium, color = VaultGold)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("‹", color = InkSoft, modifier = Modifier.clickable { month = month.minusMonths(1) }.padding(end = 8.dp), fontWeight = FontWeight.Bold)
                        Text(month.format(monthLabelFmt), style = MaterialTheme.typography.headlineMedium, color = Ink, fontWeight = FontWeight.Bold)
                        Text("›", color = InkSoft, modifier = Modifier.clickable { month = month.plusMonths(1) }.padding(start = 8.dp), fontWeight = FontWeight.Bold)
                    }
                }
                IconButton(onClick = onOpenModules) {
                    Icon(Icons.Filled.Apps, contentDescription = "Modules", tint = InkSoft)
                }
            }
            IncomingSmsBanner(onChanged = { reload() })
            summary?.let { s ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SummaryChip("Opening", inr(s.opening), Ink, Modifier.weight(1f))
                    SummaryChip("Income", inr(s.income), IncomeBlue, Modifier.weight(1f))
                    SummaryChip("Expenses", inr(s.expense), ExpenseRed, Modifier.weight(1f))
                    SummaryChip("Total", inr(s.closing), Ink, Modifier.weight(1f))
                }
                Text(
                    "Last month ${inr(s.prev_income)} in · ${inr(s.prev_expense)} out carried into this month.",
                    color = InkSoft,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
                )
            }
            error?.let { Text(it, color = StampRed, modifier = Modifier.padding(16.dp)) }
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 96.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(items, key = { it.id }) { t ->
                    FinanceTxnCard(
                        txn = t,
                        onClick = { onEdit(t.id) },
                        onEdit = { onEdit(t.id) },
                        onDelete = { pendingDelete = t },
                        onPhoto = if (t.has_image) ({ photoTxn = t }) else null
                    )
                }
            }
        }
        photoTxn?.let { txn ->
            FinancePhotoDialog(repository, txn) { photoTxn = null }
        }
        pendingDelete?.let { txn ->
            AlertDialog(
                onDismissRequest = { pendingDelete = null },
                title = { Text("Move to trash?") },
                text = { Text("You can restore it from Trash later.") },
                confirmButton = {
                    TextButton(onClick = {
                        val id = txn.id
                        pendingDelete = null
                        scope.launch {
                            runCatching { repository.deleteFinanceTransaction(id) }
                                .onSuccess { reload() }
                                .onFailure { error = it.message }
                        }
                    }) { Text("Move to trash", color = StampRed) }
                },
                dismissButton = {
                    TextButton(onClick = { pendingDelete = null }) { Text("Cancel") }
                }
            )
        }
        FloatingActionButton(
            onClick = onAdd,
            modifier = Modifier.align(Alignment.BottomEnd).padding(20.dp),
            containerColor = ExpenseRed,
            contentColor = Color.White,
            shape = CircleShape
        ) { Icon(Icons.Filled.Add, contentDescription = "Add") }
    }
}

@Composable
internal fun FinanceTxnCard(
    txn: FinanceTxnOut,
    onEdit: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
    onPhoto: (() -> Unit)? = null,
    onClick: (() -> Unit)? = null
) {
    var menu by remember { mutableStateOf(false) }
    val showMenu = onEdit != null || onDelete != null || onPhoto != null
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(CardSurface)
            .border(1.dp, HubStroke, RoundedCornerShape(18.dp))
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier
                .size(44.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(txnAccent(txn.txn_type).copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center
        ) {
            Text(
                when (txn.txn_type) { "income" -> "↓"; "expense" -> "↑"; else -> "↔" },
                color = txnAccent(txn.txn_type),
                fontWeight = FontWeight.Bold
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                txn.payee ?: txn.category_name ?: txn.txn_type,
                color = Ink,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                buildString {
                    append(txn.category_name ?: txn.txn_type)
                    if (!txn.description.isNullOrBlank() && !txn.payee.isNullOrBlank()) {
                        append(" · "); append(txn.description)
                    }
                },
                color = InkSoft,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                buildString {
                    append(txn.txn_date)
                    txn.txn_time?.take(5)?.let { append(" · "); append(it) }
                    methodLabel(txn.payment_method)?.let { append(" · "); append(it) }
                },
                color = InkSoft,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Text(
            signedInr(txn.txn_type, txn.amount),
            color = txnAccent(txn.txn_type),
            fontWeight = FontWeight.Bold
        )
        if (showMenu) {
            Box {
                IconButton(onClick = { menu = true }, modifier = Modifier.size(44.dp)) {
                    Icon(Icons.Filled.MoreVert, contentDescription = "More actions", tint = InkSoft)
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    onPhoto?.let {
                        DropdownMenuItem(
                            text = { Text("Receipt") },
                            onClick = { menu = false; it() }
                        )
                    }
                    onEdit?.let {
                        DropdownMenuItem(
                            text = { Text("Edit") },
                            onClick = { menu = false; it() }
                        )
                    }
                    onDelete?.let {
                        DropdownMenuItem(
                            text = { Text("Move to trash", color = StampRed) },
                            onClick = { menu = false; it() }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SummaryChip(label: String, value: String, color: Color, modifier: Modifier = Modifier) {
    Column(
        modifier
            .clip(RoundedCornerShape(14.dp))
            .background(HubGlass)
            .border(1.dp, HubStroke, RoundedCornerShape(14.dp))
            .padding(12.dp)
    ) {
        Text(label.uppercase(), color = VaultGold, style = MaterialTheme.typography.labelSmall)
        Spacer(Modifier.height(4.dp))
        Text(value, color = color, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
fun FinanceStatsScreen(repository: HealthVaultRepository) {
    val scope = rememberCoroutineScope()
    var month by remember { mutableStateOf(YearMonth.now()) }
    val monthKey = month.format(monthFmt)
    var charts by remember { mutableStateOf<FinanceChartsOut?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(monthKey) {
        scope.launch {
            runCatching { charts = repository.financeCharts(monthKey) }
                .onFailure { error = it.message }
        }
    }
    val data = charts
    LazyColumn(
        Modifier.fillMaxSize().background(HubBg),
        contentPadding = PaddingValues(20.dp, 16.dp, 20.dp, 32.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item {
            Text("CHARTS", style = MaterialTheme.typography.labelMedium, color = VaultGold)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("‹", color = InkSoft, modifier = Modifier.clickable { month = month.minusMonths(1) }.padding(end = 8.dp), fontWeight = FontWeight.Bold)
                Text(month.format(monthLabelFmt), style = MaterialTheme.typography.headlineMedium, color = Ink, fontWeight = FontWeight.Bold)
                Text("›", color = InkSoft, modifier = Modifier.clickable { month = month.plusMonths(1) }.padding(start = 8.dp), fontWeight = FontWeight.Bold)
            }
        }
        error?.let { item { Text(it, color = StampRed) } }
        if (data != null) {
            item {
                Text(inr(data.expense), color = ExpenseRed, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text("Expenses · income ${inr(data.income)}", color = InkSoft, style = MaterialTheme.typography.bodySmall)
            }
            item {
                Text("Daily expenses", color = Ink, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(8.dp))
                MiniBars(
                    values = data.daily.map { it.expense.toFloat() },
                    labels = data.daily.map { it.day.toString() },
                    color = ExpenseRed,
                    showEvery = 5
                )
            }
            item {
                Text("Amount histogram", color = Ink, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(8.dp))
                MiniBars(
                    values = data.histogram.map { it.count.toFloat() },
                    labels = data.histogram.map { it.name.replace("₹", "") },
                    color = Sage
                )
            }
            item {
                Text("Weekday spend", color = Ink, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(8.dp))
                MiniBars(
                    values = data.weekday.map { it.amount.toFloat() },
                    labels = data.weekday.map { it.name },
                    color = ExpenseRed
                )
            }
            item {
                Text("Last 12 months", color = Ink, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(8.dp))
                MiniBars(
                    values = data.trend.map { it.expense.toFloat() },
                    labels = data.trend.map { it.label },
                    color = ExpenseRed
                )
            }
            items(data.categories) { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("${row.pct.toInt()}%  ${row.name}", color = Ink)
                    Text(inr(row.amount), color = Ink, fontWeight = FontWeight.SemiBold)
                }
                LinearProgressIndicator(
                    progress = (row.pct / 100.0).toFloat().coerceIn(0f, 1f),
                    modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(99.dp)),
                    color = ExpenseRed,
                    trackColor = HubGlass,
                )
            }
        }
    }
}

@Composable
private fun MiniBars(
    values: List<Float>,
    labels: List<String>,
    color: Color,
    showEvery: Int = 1
) {
    val max = values.maxOrNull()?.coerceAtLeast(0.01f) ?: 1f
    Row(
        Modifier.fillMaxWidth().height(132.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        verticalAlignment = Alignment.Bottom
    ) {
        values.forEachIndexed { i, v ->
            Column(
                Modifier.weight(1f).fillMaxHeight(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Bottom
            ) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height((104.dp * (v / max)).coerceAtLeast(2.dp))
                        .clip(RoundedCornerShape(4.dp))
                        .background(color.copy(alpha = 0.9f))
                )
                if (showEvery <= 1 || i % showEvery == 0 || i == values.lastIndex) {
                    Text(
                        labels.getOrElse(i) { "" },
                        color = InkSoft,
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1
                    )
                } else {
                    Spacer(Modifier.height(14.dp))
                }
            }
        }
    }
}

@Composable
fun FinanceMoreScreen(
    repository: HealthVaultRepository,
    onOpenModules: () -> Unit,
    onOpenInbox: () -> Unit,
    onOpenEmi: () -> Unit = {},
    onOpenBudgets: () -> Unit = {},
    onOpenRules: () -> Unit = {},
    onOpenAiProviders: () -> Unit = {},
    onOpenExpense: () -> Unit = {},
    onOpenTrash: () -> Unit = {}
) {
    Column(Modifier.fillMaxSize().background(HubBg).padding(20.dp)) {
        Text("Settings", style = MaterialTheme.typography.headlineMedium, color = Ink, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(20.dp))
        IncomingSmsToggle()
        Spacer(Modifier.height(8.dp))
        MoreRow("Budgets", "Monthly limits per category — see what's left") { onOpenBudgets() }
        MoreRow("Recurring payments", "EMI, chitty, loan, rent — auto-add and due alerts") { onOpenEmi() }
        MoreRow("Trash", "Restore deleted entries or empty them for good") { onOpenTrash() }
        MoreRow("Expense Analyser", "Gmail bank alerts — match, fill gaps, then post") { onOpenExpense() }
        MoreRow("AI & SMS inbox", "Review pending tags or paste a message") { onOpenInbox() }
        MoreRow("Auto-tag rules", "\"SWIGGY\" → Food: tag SMS and email entries your way") { onOpenRules() }
        MoreRow("AI providers", "Shared keys for SMS tagging and Ask AI") { onOpenAiProviders() }
        MoreRow("Switch module", "Health / Passwords / Money / Mail") { onOpenModules() }
    }
}

private fun openAppDetails(context: android.content.Context) {
    context.startActivity(
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", context.packageName, null)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    )
}

@Composable
private fun SmsRestrictedHelp(onDismiss: () -> Unit, onOpenSettings: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("SMS was blocked") },
        text = {
            Text(
                "Sideloaded apps cannot turn SMS on from the toggle. On the next screen:\n\n" +
                    "1. Tap the ⋮ menu (top right)\n" +
                    "2. Tap Allow restricted settings\n" +
                    "3. Open Permissions → SMS → Allow\n" +
                    "4. Come back here and turn Incoming SMS on again."
            )
        },
        confirmButton = {
            TextButton(onClick = onOpenSettings) { Text("Open app settings") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        }
    )
}

@Composable
private fun IncomingSmsToggle() {
    val context = LocalContext.current
    var enabled by remember {
        mutableStateOf(FinanceSmsPrefs.isEnabled(context) && FinanceSmsPrefs.hasSmsPermission(context))
    }
    var showHelp by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val ok = grants[Manifest.permission.READ_SMS] == true &&
            grants[Manifest.permission.RECEIVE_SMS] == true
        FinanceSmsPrefs.setEnabled(context, ok)
        enabled = ok
        if (ok) FinanceSmsIngestor.scanInbox(context) else showHelp = true
    }
    val perms = buildList {
        add(Manifest.permission.READ_SMS)
        add(Manifest.permission.RECEIVE_SMS)
        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
    }
    if (showHelp) {
        SmsRestrictedHelp(
            onDismiss = { showHelp = false },
            onOpenSettings = {
                showHelp = false
                openAppDetails(context)
            }
        )
    }
    Row(
        Modifier.fillMaxWidth().padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text("Incoming SMS", color = Ink, fontWeight = FontWeight.SemiBold)
            Text(
                "Bank and UPI alerts are tagged as they arrive. Sideloaded builds need Allow restricted settings first.",
                color = InkSoft,
                style = MaterialTheme.typography.bodySmall
            )
        }
        Switch(
            checked = enabled,
            onCheckedChange = { on ->
                if (on) {
                    if (FinanceSmsPrefs.hasSmsPermission(context)) {
                        FinanceSmsPrefs.setEnabled(context, true)
                        enabled = true
                        FinanceSmsIngestor.scanInbox(context)
                    } else {
                        launcher.launch(perms.toTypedArray())
                    }
                } else {
                    FinanceSmsPrefs.setEnabled(context, false)
                    enabled = false
                }
            }
        )
    }
}

@Composable
internal fun IncomingSmsBanner(onChanged: () -> Unit) {
    val context = LocalContext.current
    var enabled by remember {
        mutableStateOf(FinanceSmsPrefs.isEnabled(context) && FinanceSmsPrefs.hasSmsPermission(context))
    }
    if (enabled) return
    var showHelp by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val ok = grants[Manifest.permission.READ_SMS] == true &&
            grants[Manifest.permission.RECEIVE_SMS] == true
        FinanceSmsPrefs.setEnabled(context, ok)
        enabled = ok
        if (ok) {
            FinanceSmsIngestor.scanInbox(context)
            onChanged()
        } else {
            showHelp = true
        }
    }
    val perms = buildList {
        add(Manifest.permission.READ_SMS)
        add(Manifest.permission.RECEIVE_SMS)
        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
    }
    if (showHelp) {
        SmsRestrictedHelp(
            onDismiss = { showHelp = false },
            onOpenSettings = {
                showHelp = false
                openAppDetails(context)
            }
        )
    }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(HubGlass)
            .clickable { launcher.launch(perms.toTypedArray()) }
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text("Read incoming SMS", color = Ink, fontWeight = FontWeight.SemiBold)
            Text("Allow SMS so bank alerts tag themselves", color = InkSoft, style = MaterialTheme.typography.bodySmall)
        }
        Text("Allow", color = IncomeBlue, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun MoreRow(title: String, subtitle: String, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 14.dp)) {
        Text(title, color = Ink, fontWeight = FontWeight.SemiBold)
        Text(subtitle, color = InkSoft, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
fun FinanceInboxScreen(repository: HealthVaultRepository, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var text by remember { mutableStateOf("") }
    var messages by remember { mutableStateOf<List<FinanceMessageOut>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    fun reload() { scope.launch { runCatching { messages = repository.listFinanceMessages() } } }
    LaunchedEffect(Unit) { reload() }
    Column(Modifier.fillMaxSize().background(HubBg).padding(20.dp)) {
        TextButton(onClick = onBack) { Text("← More", color = InkSoft) }
        Text("AI & SMS", style = MaterialTheme.typography.headlineMedium, color = Ink, fontWeight = FontWeight.Bold)
        Text(
            "Incoming bank SMS is tagged automatically when SMS is allowed. Paste here only if a message was missed.",
            color = InkSoft,
            style = MaterialTheme.typography.bodySmall
        )
        Spacer(Modifier.height(8.dp))
        IncomingSmsToggle()
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(value = text, onValueChange = { text = it }, label = { Text("Paste bank / UPI message") }, modifier = Modifier.fillMaxWidth(), minLines = 4)
        Spacer(Modifier.height(8.dp))
        Button(onClick = {
            scope.launch {
                runCatching { repository.ingestFinanceMessages(FinanceMessageIn(text)) }
                    .onSuccess { text = ""; reload() }
                    .onFailure { error = it.message }
            }
        }, colors = ButtonDefaults.buttonColors(containerColor = Navy)) { Text("Read & tag") }
        error?.let { Text(it, color = StampRed) }
        Spacer(Modifier.height(12.dp))
        LazyColumn {
            items(messages, key = { it.id }) { m ->
                Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
                    Text("${m.payee ?: m.suggested_category}  ${m.amount?.let { inr(it) } ?: ""}", color = Ink, fontWeight = FontWeight.SemiBold)
                    Text("${m.direction} · ${methodLabel(m.payment_method) ?: "—"} · ${m.suggested_category ?: "—"}", color = InkSoft, style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { scope.launch { runCatching { repository.acceptFinanceMessage(m.id) }; reload() } }) { Text("Accept") }
                    }
                }
                HorizontalDivider(color = LineColor)
            }
        }
    }
}

@Composable
internal fun FinancePhotoDialog(
    repository: HealthVaultRepository,
    txn: FinanceTxnOut,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var bitmap by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(txn.id) {
        runCatching {
            val dest = File(context.cacheDir, "fn_${txn.id}.jpg")
            repository.downloadFinanceImage(txn.id, dest)
            BitmapFactory.decodeFile(dest.absolutePath)
        }.onSuccess { bitmap = it }.onFailure { error = it.message }
    }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnBackPress = true, dismissOnClickOutside = true)
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.88f))
                .clickable(
                    indication = null,
                    interactionSource = remember { MutableInteractionSource() },
                    onClick = onDismiss
                )
        ) {
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.align(Alignment.TopEnd).padding(8.dp)
            ) {
                Icon(Icons.Filled.Close, contentDescription = "Close", tint = Color.White)
            }
            Box(Modifier.fillMaxSize().padding(20.dp), contentAlignment = Alignment.Center) {
                when {
                    bitmap != null -> Image(
                        bitmap = bitmap!!.asImageBitmap(),
                        contentDescription = "Receipt",
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)),
                        contentScale = ContentScale.Fit
                    )
                    error != null -> Text(error ?: "", color = StampRed)
                    else -> CircularProgressIndicator(color = IncomeBlue)
                }
            }
        }
    }
}
