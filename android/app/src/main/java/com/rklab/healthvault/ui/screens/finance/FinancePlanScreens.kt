package com.rklab.healthvault.ui.screens.finance

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rklab.healthvault.data.model.FinanceBudgetIn
import com.rklab.healthvault.data.model.FinanceBudgetOut
import com.rklab.healthvault.data.model.FinanceCategoryOut
import com.rklab.healthvault.data.model.FinanceRuleIn
import com.rklab.healthvault.data.model.FinanceRuleOut
import com.rklab.healthvault.data.repository.HealthVaultRepository
import com.rklab.healthvault.ui.theme.*
import kotlinx.coroutines.launch
import java.text.NumberFormat
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale

private val planMonthFmt: DateTimeFormatter = DateTimeFormatter.ofPattern("MMMM yyyy")
private val BudgetAmber = Color(0xFFF2B84B)

private fun rupees(v: Double): String =
    NumberFormat.getCurrencyInstance(Locale("en", "IN")).apply { maximumFractionDigits = 0 }.format(v)

private fun categoryLabel(c: FinanceCategoryOut): String =
    if (c.parent_name.isNullOrBlank()) c.name else "${c.parent_name} › ${c.name}"

@Composable
private fun ScreenHeader(title: String, onBack: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(4.dp, 4.dp, 16.dp, 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Ink) }
        Text(title, color = Ink, fontWeight = FontWeight.Bold, fontSize = 22.sp)
    }
}

/** Monthly budgets per expense category, with spent-vs-limit bars. */
@Composable
fun FinanceBudgetsScreen(repository: HealthVaultRepository, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var month by remember { mutableStateOf(YearMonth.now()) }
    var budgets by remember { mutableStateOf<List<FinanceBudgetOut>>(emptyList()) }
    var categories by remember { mutableStateOf<List<FinanceCategoryOut>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf<FinanceBudgetOut?>(null) }
    var adding by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf<FinanceBudgetOut?>(null) }

    fun reload() {
        scope.launch {
            loading = true
            runCatching {
                if (categories.isEmpty()) categories = repository.listFinanceCategories().filter { it.kind == "expense" }
                budgets = repository.listFinanceBudgets(month.toString()).sortedByDescending { it.spent / maxOf(it.amount, 1.0) }
                error = null
            }.onFailure { error = it.message ?: "Couldn't load budgets" }
            loading = false
        }
    }
    LaunchedEffect(month) { reload() }

    fun save(categoryId: String, amount: Double, copyToNext: Boolean) {
        scope.launch {
            runCatching {
                repository.saveFinanceBudget(FinanceBudgetIn(categoryId, month.toString(), amount))
                if (copyToNext) repository.saveFinanceBudget(FinanceBudgetIn(categoryId, month.plusMonths(1).toString(), amount))
            }.onSuccess { adding = false; editing = null; reload() }
                .onFailure { error = it.message ?: "Couldn't save budget" }
        }
    }

    val totalBudget = budgets.sumOf { it.amount }
    val totalSpent = budgets.sumOf { it.spent }

    Box(Modifier.fillMaxSize().background(HubBg)) {
        Column(Modifier.fillMaxSize()) {
            ScreenHeader("Budgets", onBack)
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                IconButton(onClick = { month = month.minusMonths(1) }) { Icon(Icons.Filled.ChevronLeft, "Previous month", tint = Ink) }
                Text(month.format(planMonthFmt), color = Ink, fontWeight = FontWeight.SemiBold)
                IconButton(onClick = { month = month.plusMonths(1) }) { Icon(Icons.Filled.ChevronRight, "Next month", tint = Ink) }
            }
            if (budgets.isNotEmpty()) {
                BudgetSummaryCard(totalSpent, totalBudget)
            }
            error?.let { Text(it, color = StampRed, modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp)) }
            if (loading && budgets.isEmpty()) {
                Box(Modifier.fillMaxWidth().padding(40.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            }
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 96.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(budgets, key = { it.id }) { b ->
                    BudgetRow(b, onClick = { editing = b }, onDelete = { confirmDelete = b })
                }
                if (!loading && budgets.isEmpty()) {
                    item {
                        Column(Modifier.fillMaxWidth().padding(top = 32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("No budgets for ${month.format(planMonthFmt)}", color = Ink, fontWeight = FontWeight.SemiBold)
                            Spacer(Modifier.height(4.dp))
                            Text("Set a monthly limit for a category to see how much is left.", color = InkSoft)
                            Spacer(Modifier.height(14.dp))
                            OutlinedButton(onClick = {
                                scope.launch {
                                    runCatching {
                                        val prev = repository.listFinanceBudgets(month.minusMonths(1).toString())
                                        if (prev.isEmpty()) throw IllegalStateException("Last month has no budgets to copy")
                                        prev.forEach { repository.saveFinanceBudget(FinanceBudgetIn(it.category_id, month.toString(), it.amount)) }
                                    }.onSuccess { reload() }.onFailure { error = it.message }
                                }
                            }) { Text("Copy last month's budgets") }
                        }
                    }
                }
            }
        }
        FloatingActionButton(
            onClick = { adding = true },
            modifier = Modifier.align(Alignment.BottomEnd).padding(20.dp),
            containerColor = ExpenseRed,
            contentColor = Color.White,
            shape = CircleShape
        ) { Icon(Icons.Filled.Add, contentDescription = "Add budget") }
    }

    if (adding || editing != null) {
        BudgetDialog(
            existing = editing,
            categories = categories.filter { c -> editing != null || budgets.none { it.category_id == c.id } },
            onDismiss = { adding = false; editing = null },
            onSave = ::save
        )
    }
    confirmDelete?.let { b ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("Remove budget?") },
            text = { Text("Remove the ${b.category_name} budget for ${month.format(planMonthFmt)}? Your entries stay.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = null
                    scope.launch {
                        runCatching { repository.deleteFinanceBudget(b.id) }.onFailure { error = it.message }
                        reload()
                    }
                }) { Text("Remove", color = StampRed) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun BudgetSummaryCard(spent: Double, budget: Double) {
    val left = budget - spent
    val frac = if (budget > 0) (spent / budget).toFloat() else 0f
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(18.dp)).background(CardOutline).padding(18.dp)
    ) {
        Text("TOTAL THIS MONTH", color = InkSoft, style = MaterialTheme.typography.labelSmall)
        Spacer(Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            Text(rupees(spent), color = Ink, fontWeight = FontWeight.Bold, fontSize = 26.sp)
            Text("  of ${rupees(budget)}", color = InkSoft, modifier = Modifier.padding(bottom = 4.dp))
        }
        Spacer(Modifier.height(10.dp))
        LinearProgressIndicator(
            progress = frac.coerceIn(0f, 1f),
            modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)),
            color = barColor(frac),
            trackColor = LineColor
        )
        Spacer(Modifier.height(8.dp))
        Text(
            if (left >= 0) "${rupees(left)} left" else "${rupees(-left)} over budget",
            color = if (left >= 0) Sage else StampRed,
            fontWeight = FontWeight.SemiBold
        )
    }
}

private fun barColor(frac: Float): Color = when {
    frac > 1f -> StampRed
    frac >= 0.8f -> BudgetAmber
    else -> Sage
}

@Composable
private fun BudgetRow(b: FinanceBudgetOut, onClick: () -> Unit, onDelete: () -> Unit) {
    val frac = if (b.amount > 0) (b.spent / b.amount).toFloat() else 0f
    val left = b.amount - b.spent
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
            .background(CardOutline).clickable(onClick = onClick)
            .padding(start = 16.dp, top = 10.dp, bottom = 14.dp, end = 4.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                b.category_name.ifBlank { "Category" }, color = Ink, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis
            )
            Text("${(frac * 100).toInt()}%", color = barColor(frac), fontWeight = FontWeight.Bold)
            IconButton(onClick = onDelete) { Icon(Icons.Outlined.Delete, contentDescription = "Remove budget", tint = InkSoft) }
        }
        Column(Modifier.padding(end = 12.dp)) {
            LinearProgressIndicator(
                progress = frac.coerceIn(0f, 1f),
                modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
                color = barColor(frac),
                trackColor = LineColor
            )
            Spacer(Modifier.height(6.dp))
            Row {
                Text("${rupees(b.spent)} of ${rupees(b.amount)}", color = InkSoft, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                Text(
                    if (left >= 0) "${rupees(left)} left" else "${rupees(-left)} over",
                    color = if (left >= 0) InkSoft else StampRed,
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CategoryPicker(
    categories: List<FinanceCategoryOut>,
    selectedId: String?,
    enabled: Boolean = true,
    label: String = "Category",
    allowNone: Boolean = false,
    onSelect: (String?) -> Unit
) {
    var open by remember { mutableStateOf(false) }
    val selected = categories.firstOrNull { it.id == selectedId }
    ExposedDropdownMenuBox(expanded = open && enabled, onExpandedChange = { if (enabled) open = it }) {
        OutlinedTextField(
            value = selected?.let(::categoryLabel) ?: if (allowNone) "Any (don't change)" else "",
            onValueChange = {},
            readOnly = true,
            enabled = enabled,
            label = { Text(label) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(open) },
            modifier = Modifier.menuAnchor().fillMaxWidth()
        )
        ExposedDropdownMenu(expanded = open && enabled, onDismissRequest = { open = false }) {
            if (allowNone) {
                DropdownMenuItem(text = { Text("Any (don't change)") }, onClick = { onSelect(null); open = false })
            }
            categories.sortedBy { categoryLabel(it).lowercase() }.forEach { c ->
                DropdownMenuItem(text = { Text(categoryLabel(c)) }, onClick = { onSelect(c.id); open = false })
            }
        }
    }
}

@Composable
private fun BudgetDialog(
    existing: FinanceBudgetOut?,
    categories: List<FinanceCategoryOut>,
    onDismiss: () -> Unit,
    onSave: (categoryId: String, amount: Double, copyToNext: Boolean) -> Unit
) {
    var categoryId by remember { mutableStateOf(existing?.category_id) }
    var amountText by remember { mutableStateOf(existing?.amount?.let { if (it % 1.0 == 0.0) it.toLong().toString() else it.toString() } ?: "") }
    var copyNext by remember { mutableStateOf(false) }
    val amount = amountText.toDoubleOrNull()
    val valid = categoryId != null && amount != null && amount > 0
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (existing == null) "New budget" else "Edit ${existing.category_name}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (existing == null && categories.isEmpty()) {
                    Text("Every expense category already has a budget this month.", color = InkSoft)
                } else {
                    CategoryPicker(categories, categoryId, enabled = existing == null) { categoryId = it }
                }
                OutlinedTextField(
                    value = amountText,
                    onValueChange = { amountText = it.filter { ch -> ch.isDigit() || ch == '.' } },
                    label = { Text("Monthly limit (₹)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth()
                )
                Row(Modifier.clickable { copyNext = !copyNext }, verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = copyNext, onCheckedChange = { copyNext = it })
                    Text("Also set for next month")
                }
            }
        },
        confirmButton = {
            TextButton(enabled = valid, onClick = { onSave(categoryId!!, amount!!, copyNext) }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

/** Text → category rules used when tagging SMS, Gmail and AI entries. */
@Composable
fun FinanceRulesScreen(repository: HealthVaultRepository, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var rules by remember { mutableStateOf<List<FinanceRuleOut>>(emptyList()) }
    var categories by remember { mutableStateOf<List<FinanceCategoryOut>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    var adding by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf<FinanceRuleOut?>(null) }

    fun reload() {
        scope.launch {
            runCatching {
                if (categories.isEmpty()) categories = repository.listFinanceCategories()
                rules = repository.listFinanceRules().sortedBy { it.match_text.lowercase() }
                error = null
            }.onFailure { error = it.message ?: "Couldn't load rules" }
        }
    }
    LaunchedEffect(Unit) { reload() }

    Box(Modifier.fillMaxSize().background(HubBg)) {
        Column(Modifier.fillMaxSize()) {
            ScreenHeader("Auto-tag rules", onBack)
            Text(
                "When a bank SMS, email or AI entry contains the text, it gets this category, type or payee.",
                color = InkSoft, style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 20.dp)
            )
            error?.let { Text(it, color = StampRed, modifier = Modifier.padding(20.dp, 8.dp)) }
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(16.dp, 12.dp, 16.dp, 96.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(rules, key = { it.id }) { r ->
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                            .background(CardOutline).padding(start = 16.dp, top = 8.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("“${r.match_text}”", color = Ink, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                listOfNotNull(
                                    r.category_name?.let { "→ $it" },
                                    r.txn_type?.replaceFirstChar { it.uppercase() },
                                    r.payee?.takeIf { it.isNotBlank() }?.let { "Payee: $it" }
                                ).joinToString(" · ").ifBlank { "No changes set" },
                                color = InkSoft, style = MaterialTheme.typography.bodySmall
                            )
                        }
                        IconButton(onClick = { confirmDelete = r }) { Icon(Icons.Outlined.Delete, "Delete rule", tint = InkSoft) }
                    }
                }
                if (rules.isEmpty()) {
                    item {
                        Text(
                            "No rules yet. Example: “SWIGGY” → Food & dining.",
                            color = InkSoft, modifier = Modifier.padding(top = 24.dp)
                        )
                    }
                }
            }
        }
        FloatingActionButton(
            onClick = { adding = true },
            modifier = Modifier.align(Alignment.BottomEnd).padding(20.dp),
            containerColor = ExpenseRed,
            contentColor = Color.White,
            shape = CircleShape
        ) { Icon(Icons.Filled.Add, contentDescription = "Add rule") }
    }

    if (adding) {
        RuleDialog(
            categories = categories,
            onDismiss = { adding = false },
            onSave = { body ->
                scope.launch {
                    runCatching { repository.createFinanceRule(body) }
                        .onSuccess { adding = false; reload() }
                        .onFailure { error = it.message ?: "Couldn't save rule" }
                }
            }
        )
    }
    confirmDelete?.let { r ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("Delete rule?") },
            text = { Text("Stop auto-tagging messages containing “${r.match_text}”? Existing entries stay as they are.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = null
                    scope.launch {
                        runCatching { repository.deleteFinanceRule(r.id) }.onFailure { error = it.message }
                        reload()
                    }
                }) { Text("Delete", color = StampRed) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun RuleDialog(
    categories: List<FinanceCategoryOut>,
    onDismiss: () -> Unit,
    onSave: (FinanceRuleIn) -> Unit
) {
    var match by remember { mutableStateOf("") }
    var categoryId by remember { mutableStateOf<String?>(null) }
    var txnType by remember { mutableStateOf<String?>(null) }
    var payee by remember { mutableStateOf("") }
    val shownCats = categories.filter { txnType == null || it.kind == txnType }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New rule") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = match, onValueChange = { match = it },
                    label = { Text("When the message contains") },
                    placeholder = { Text("e.g. SWIGGY") },
                    singleLine = true, modifier = Modifier.fillMaxWidth()
                )
                Text("Type", color = InkSoft, style = MaterialTheme.typography.labelMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(null to "Any", "expense" to "Expense", "income" to "Income").forEach { (key, label) ->
                        FilterChip(
                            selected = txnType == key,
                            onClick = {
                                txnType = key
                                if (key != null && categories.firstOrNull { it.id == categoryId }?.kind != key) categoryId = null
                            },
                            label = { Text(label) }
                        )
                    }
                }
                CategoryPicker(shownCats, categoryId, label = "Set category", allowNone = true) { categoryId = it }
                OutlinedTextField(
                    value = payee, onValueChange = { payee = it },
                    label = { Text("Set payee (optional)") },
                    singleLine = true, modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = match.isNotBlank() && (categoryId != null || txnType != null || payee.isNotBlank()),
                onClick = {
                    onSave(FinanceRuleIn(match.trim(), categoryId, txnType, payee.trim().ifBlank { null }))
                }
            ) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}
