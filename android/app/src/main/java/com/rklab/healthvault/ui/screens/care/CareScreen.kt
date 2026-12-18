package com.rklab.healthvault.ui.screens.care

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.rklab.healthvault.data.model.*
import com.rklab.healthvault.data.repository.HealthVaultRepository
import com.rklab.healthvault.ui.theme.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

private enum class CareTab(val label: String) { ICE("ICE card"), MEDS("Medicines"), VAX("Vaccines"), VISITS("Visits & claims"), MORE("Growth & IDs") }

private val CLAIM_STATUSES = listOf("draft", "submitted", "approved", "rejected", "paid")
private val DATE_RE = Regex("""\d{4}-\d{2}-\d{2}""")

private fun claimColor(status: String): Color = when (status) {
    "paid", "approved" -> Sage
    "rejected" -> StampRed
    "submitted" -> Mustard
    else -> InkSoft
}

/** Shared UI plumbing for every tab: errors, delete confirmation, viewer mode. */
private class CareUi(
    val repository: HealthVaultRepository,
    val run: (what: String, block: suspend () -> Unit) -> Unit,
    val confirm: (title: String, body: String, action: suspend () -> Unit) -> Unit,
) {
    val canEdit: Boolean get() = !repository.isViewer
}

@Composable
fun CareScreen(repository: HealthVaultRepository) {
    var personId by remember { mutableStateOf<String?>(null) }
    var people by remember { mutableStateOf<List<PersonOut>>(emptyList()) }
    var tab by remember { mutableStateOf(CareTab.ICE) }
    var error by remember { mutableStateOf<String?>(null) }
    var pendingDelete by remember { mutableStateOf<Triple<String, String, suspend () -> Unit>?>(null) }
    val scope = rememberCoroutineScope()

    val ui = remember(repository) {
        CareUi(
            repository = repository,
            run = { what, block ->
                scope.launch {
                    runCatching { block() }
                        .onSuccess { error = null }
                        .onFailure { error = "Couldn't $what: ${it.message ?: "network error"}" }
                }
            },
            confirm = { t, b, a -> pendingDelete = Triple(t, b, a) }
        )
    }

    LaunchedEffect(Unit) {
        people = runCatching { repository.listPeople() }.getOrDefault(emptyList())
        personId = repository.activePersonFlow().first()?.takeIf { id -> people.any { it.id == id } }
            ?: people.firstOrNull()?.id
    }

    Column(Modifier.fillMaxSize().background(HubBg).padding(horizontal = 20.dp).padding(top = 20.dp)) {
        Text("CARE", style = MaterialTheme.typography.labelMedium, color = VaultGold)
        Spacer(Modifier.height(4.dp))
        Text("Health, not only files", style = MaterialTheme.typography.headlineMedium, color = Ink)
        if (people.size > 1) {
            Spacer(Modifier.height(10.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                people.forEach { p ->
                    FilterChip(selected = p.id == personId, onClick = { personId = p.id }, label = { Text(p.name) })
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        ScrollableTabRow(selectedTabIndex = tab.ordinal, containerColor = Paper, edgePadding = 0.dp) {
            CareTab.entries.forEach { t ->
                Tab(selected = tab == t, onClick = { tab = t }, text = { Text(t.label) })
            }
        }
        error?.let {
            Spacer(Modifier.height(8.dp))
            Text(it, color = StampRed, style = MaterialTheme.typography.bodySmall)
        }
        Spacer(Modifier.height(12.dp))
        val pid = personId
        if (pid == null) {
            Text("Add a family member first.", color = InkSoft)
            return@Column
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            when (tab) {
                CareTab.ICE -> IceSection(ui, people.firstOrNull { it.id == pid }, onSaved = {
                    scope.launch { people = runCatching { repository.listPeople() }.getOrDefault(people) }
                })
                CareTab.MEDS -> MedsSection(ui, pid)
                CareTab.VAX -> VaxSection(ui, pid)
                CareTab.VISITS -> VisitsSection(ui, pid)
                CareTab.MORE -> MoreSection(ui, pid)
            }
            Spacer(Modifier.height(48.dp))
        }
    }

    pendingDelete?.let { (title, body, action) ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text(title) },
            text = { Text(body) },
            confirmButton = {
                TextButton(onClick = { pendingDelete = null; ui.run("delete") { action() } }) { Text("Delete", color = StampRed) }
            },
            dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text("Cancel") } }
        )
    }
}

// ---------------- shared pieces ----------------

@Composable
private fun SectionHeader(title: String, count: Int? = null, onAdd: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title.uppercase(), style = MaterialTheme.typography.labelMedium, color = VaultGold)
        if (count != null && count > 0) Text("  $count", style = MaterialTheme.typography.labelMedium, color = InkSoft)
        Spacer(Modifier.weight(1f))
        if (onAdd != null) {
            TextButton(onClick = onAdd) {
                Icon(Icons.Filled.Add, contentDescription = null, tint = Navy)
                Spacer(Modifier.width(4.dp))
                Text("Add", color = Navy)
            }
        }
    }
}

@Composable
private fun RecordRow(
    title: String,
    subtitle: String? = null,
    badge: String? = null,
    badgeColor: Color = InkSoft,
    onClick: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(HubGlass)
            .border(1.dp, HubStroke, RoundedCornerShape(14.dp))
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(start = 14.dp, top = 10.dp, bottom = 10.dp, end = if (onDelete != null) 2.dp else 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = Ink, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!subtitle.isNullOrBlank()) {
                Text(subtitle, color = InkSoft, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        if (badge != null) {
            Text(
                badge.replaceFirstChar { it.uppercase() },
                color = badgeColor,
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(badgeColor.copy(alpha = 0.14f))
                    .padding(horizontal = 8.dp, vertical = 3.dp)
            )
        }
        if (onDelete != null) {
            IconButton(onClick = onDelete) { Icon(Icons.Outlined.Delete, contentDescription = "Delete", tint = InkSoft) }
        }
    }
}

@Composable
private fun EmptyLine(text: String) {
    Text(text, color = InkSoft, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 6.dp))
}

/** One field in a [FormDialog]. */
private data class Field(
    val key: String,
    val label: String,
    val initial: String = "",
    val required: Boolean = false,
    val date: Boolean = false,
    val number: Boolean = false,
    val multiline: Boolean = false,
)

@Composable
private fun FormDialog(
    title: String,
    fields: List<Field>,
    confirmLabel: String = "Save",
    extra: (@Composable () -> Unit)? = null,
    onDismiss: () -> Unit,
    onSave: (Map<String, String>) -> Unit,
) {
    val values = remember { mutableStateMapOf<String, String>().apply { fields.forEach { put(it.key, it.initial) } } }
    fun bad(f: Field): Boolean {
        val v = values[f.key].orEmpty().trim()
        return (f.required && v.isEmpty()) ||
            (f.date && v.isNotEmpty() && !DATE_RE.matches(v)) ||
            (f.number && v.isNotEmpty() && v.toDoubleOrNull() == null)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                fields.forEach { f ->
                    val v = values[f.key].orEmpty()
                    val showErr = v.isNotBlank() && bad(f)
                    OutlinedTextField(
                        value = v,
                        onValueChange = { values[f.key] = it },
                        label = { Text(f.label + if (f.required) " *" else "") },
                        placeholder = if (f.date) ({ Text("YYYY-MM-DD") }) else null,
                        singleLine = !f.multiline,
                        isError = showErr,
                        supportingText = if (showErr) ({ Text(if (f.date) "Use a date like 2026-04-30" else "Enter a number") }) else null,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = when {
                                f.number -> KeyboardType.Decimal
                                f.date -> KeyboardType.Number
                                else -> KeyboardType.Text
                            }
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                extra?.invoke()
            }
        },
        confirmButton = {
            TextButton(
                enabled = fields.none(::bad),
                onClick = { onSave(fields.associate { it.key to values[it.key].orEmpty().trim() }) }
            ) { Text(confirmLabel) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

private fun String.orNull(): String? = ifBlank { null }

// ---------------- ICE ----------------

@Composable
private fun IceSection(ui: CareUi, person: PersonOut?, onSaved: () -> Unit) {
    if (person == null) return
    val context = LocalContext.current
    var allergies by remember(person.id) { mutableStateOf(person.allergies.orEmpty()) }
    var conditions by remember(person.id) { mutableStateOf(person.conditions.orEmpty()) }
    var emName by remember(person.id) { mutableStateOf(person.emergency_name.orEmpty()) }
    var emPhone by remember(person.id) { mutableStateOf(person.emergency_phone.orEmpty()) }
    var abha by remember(person.id) { mutableStateOf(person.abha_id.orEmpty()) }
    var ayushman by remember(person.id) { mutableStateOf(person.ayushman_id.orEmpty()) }
    var saved by remember(person.id) { mutableStateOf(false) }
    val iceUrl = person.ice_token?.let { ui.repository.getServerUrl()?.trimEnd('/') + "/ice/$it" }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(person.name, color = Ink, style = MaterialTheme.typography.titleMedium)
        Text(
            "In an emergency, anyone with the link sees allergies, conditions and who to call. Nothing else.",
            color = InkSoft, style = MaterialTheme.typography.bodySmall
        )
        if (iceUrl != null) {
            Text(iceUrl, color = InkSoft, style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = {
                context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, "ICE card for ${person.name}: $iceUrl")
                }, "Share ICE card"))
            }) { Text("Share ICE card") }
        }
        OutlinedTextField(allergies, { allergies = it }, label = { Text("Allergies") }, modifier = Modifier.fillMaxWidth(), enabled = ui.canEdit)
        OutlinedTextField(conditions, { conditions = it }, label = { Text("Conditions") }, modifier = Modifier.fillMaxWidth(), enabled = ui.canEdit)
        OutlinedTextField(emName, { emName = it }, label = { Text("Emergency contact") }, modifier = Modifier.fillMaxWidth(), enabled = ui.canEdit)
        OutlinedTextField(
            emPhone, { emPhone = it }, label = { Text("Emergency phone") }, modifier = Modifier.fillMaxWidth(), enabled = ui.canEdit,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone)
        )
        OutlinedTextField(abha, { abha = it }, label = { Text("ABHA ID") }, modifier = Modifier.fillMaxWidth(), enabled = ui.canEdit)
        OutlinedTextField(ayushman, { ayushman = it }, label = { Text("Ayushman ID") }, modifier = Modifier.fillMaxWidth(), enabled = ui.canEdit)
        if (ui.canEdit) {
            Button(onClick = {
                ui.run("save the ICE card") {
                    ui.repository.updatePerson(person.id, PersonUpdate(allergies, conditions, emName, emPhone, abha, ayushman))
                    ui.repository.enableIce(person.id)
                    saved = true
                    onSaved()
                }
            }, colors = ButtonDefaults.buttonColors(containerColor = Navy)) { Text("Save ICE card", color = TextDark) }
        }
        if (saved) Text("Saved", color = Sage)
    }
}

// ---------------- Medicines ----------------

@Composable
private fun MedsSection(ui: CareUi, personId: String) {
    var items by remember(personId) { mutableStateOf<List<MedicineOut>>(emptyList()) }
    var reload by remember { mutableIntStateOf(0) }
    var adding by remember { mutableStateOf(false) }
    LaunchedEffect(personId, reload) { items = runCatching { ui.repository.listMedicines(personId) }.getOrDefault(emptyList()) }

    SectionHeader("Medicines", items.size, if (ui.canEdit) ({ adding = true }) else null)
    if (items.isEmpty()) EmptyLine("No medicines yet. Add one to track doses and refills.")
    items.forEach { m ->
        val low = m.remaining != null && m.remaining <= 5
        RecordRow(
            title = m.name,
            subtitle = listOfNotNull(m.dose, m.timing, m.refill_at?.let { "refill $it" }, m.notes).joinToString(" · "),
            badge = m.remaining?.let { "$it left" },
            badgeColor = if (low) StampRed else InkSoft,
            onDelete = if (ui.canEdit) ({
                ui.confirm("Delete medicine?", "Remove ${m.name} from the list?") {
                    ui.repository.deleteMedicine(m.id); reload++
                }
            }) else null
        )
    }
    if (adding) {
        FormDialog(
            title = "Add medicine",
            fields = listOf(
                Field("name", "Medicine", required = true),
                Field("dose", "Dose, e.g. 500 mg"),
                Field("timing", "When, e.g. after breakfast"),
                Field("remaining", "Tablets left", number = true),
                Field("refill", "Refill by", date = true),
            ),
            onDismiss = { adding = false },
            onSave = { v ->
                adding = false
                ui.run("add the medicine") {
                    ui.repository.addMedicine(
                        MedicineIn(
                            personId, v.getValue("name"), v.getValue("dose").orNull(), v.getValue("timing").orNull(),
                            remaining = v.getValue("remaining").toDoubleOrNull()?.toInt(), refill_at = v.getValue("refill").orNull()
                        )
                    )
                    reload++
                }
            }
        )
    }
}

// ---------------- Vaccines ----------------

@Composable
private fun VaxSection(ui: CareUi, personId: String) {
    var items by remember(personId) { mutableStateOf<List<VaccinationOut>>(emptyList()) }
    var reload by remember { mutableIntStateOf(0) }
    var adding by remember { mutableStateOf(false) }
    LaunchedEffect(personId, reload) { items = runCatching { ui.repository.listVaccinations(personId) }.getOrDefault(emptyList()) }

    SectionHeader("Vaccinations", items.size, if (ui.canEdit) ({ adding = true }) else null)
    if (items.isEmpty()) EmptyLine("No vaccinations recorded yet.")
    items.sortedWith(compareByDescending<VaccinationOut> { it.overdue }.thenBy { it.next_due ?: "9999" }).forEach { v ->
        RecordRow(
            title = "${v.vaccine_name} · dose ${v.dose_number}",
            subtitle = listOfNotNull(v.given_on?.let { "given $it" }, v.next_due?.let { "next $it" }, v.notes).joinToString(" · "),
            badge = if (v.overdue) "overdue" else if (v.next_due != null) "due" else null,
            badgeColor = if (v.overdue) StampRed else Mustard,
            onDelete = if (ui.canEdit) ({
                ui.confirm("Delete vaccination?", "Remove ${v.vaccine_name} dose ${v.dose_number}?") {
                    ui.repository.deleteVaccination(v.id); reload++
                }
            }) else null
        )
    }
    if (adding) {
        FormDialog(
            title = "Add vaccination",
            fields = listOf(
                Field("name", "Vaccine", required = true),
                Field("dose", "Dose number", initial = "1", number = true),
                Field("given", "Given on", date = true),
                Field("next", "Next due", date = true),
            ),
            onDismiss = { adding = false },
            onSave = { v ->
                adding = false
                ui.run("add the vaccination") {
                    ui.repository.addVaccination(
                        VaccinationIn(
                            personId, v.getValue("name"), v.getValue("dose").toDoubleOrNull()?.toInt() ?: 1,
                            given_on = v.getValue("given").orNull(), next_due = v.getValue("next").orNull()
                        )
                    )
                    reload++
                }
            }
        )
    }
}

// ---------------- Visits & claims ----------------

@Composable
private fun VisitsSection(ui: CareUi, personId: String) {
    var visits by remember(personId) { mutableStateOf<List<VisitOut>>(emptyList()) }
    var claims by remember(personId) { mutableStateOf<List<ClaimOut>>(emptyList()) }
    var spend by remember(personId) { mutableStateOf<SpendOut?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var addingVisit by remember { mutableStateOf(false) }
    var addingClaim by remember { mutableStateOf(false) }
    var editingClaim by remember { mutableStateOf<ClaimOut?>(null) }
    LaunchedEffect(personId, reload) {
        visits = runCatching { ui.repository.listVisits(personId) }.getOrDefault(emptyList())
        claims = runCatching { ui.repository.listClaims(personId) }.getOrDefault(emptyList())
        spend = runCatching { ui.repository.yearlySpend(personId) }.getOrNull()
    }

    spend?.let { s ->
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(HubGlassHi).padding(16.dp)
        ) {
            Text("SPENT IN ${s.year}", style = MaterialTheme.typography.labelSmall, color = InkSoft)
            Text("₹%,.0f".format(s.total), color = Ink, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.headlineSmall)
            Text("Bills ₹%,.0f · Claims ₹%,.0f".format(s.bills, s.claims), color = InkSoft, style = MaterialTheme.typography.bodySmall)
        }
    }

    SectionHeader("Visits", visits.size, if (ui.canEdit) ({ addingVisit = true }) else null)
    if (visits.isEmpty()) EmptyLine("No hospital visits yet.")
    visits.sortedByDescending { it.visit_date ?: it.created_at }.forEach { v ->
        RecordRow(
            title = v.hospital_name ?: v.doctor_name ?: "Visit",
            subtitle = listOfNotNull(v.visit_date, v.doctor_name?.takeIf { v.hospital_name != null }, v.reason).joinToString(" · "),
            onDelete = if (ui.canEdit) ({
                ui.confirm("Delete visit?", "Remove this visit${v.visit_date?.let { " on $it" } ?: ""}?") {
                    ui.repository.deleteVisit(v.id); reload++
                }
            }) else null
        )
    }

    SectionHeader("Insurance claims", claims.size, if (ui.canEdit) ({ addingClaim = true }) else null)
    if (claims.isEmpty()) EmptyLine("No claims. Track one from draft through to paid.")
    claims.sortedByDescending { it.created_at }.forEach { c ->
        RecordRow(
            title = c.insurer ?: "Claim",
            subtitle = listOfNotNull(c.claim_number ?: "No claim no.", c.amount?.let { "₹$it" }, c.submitted_on?.let { "sent $it" }).joinToString(" · "),
            badge = c.status,
            badgeColor = claimColor(c.status),
            onClick = if (ui.canEdit) ({ editingClaim = c }) else null,
        )
    }

    if (addingVisit) {
        FormDialog(
            title = "Add visit",
            fields = listOf(
                Field("hospital", "Hospital"),
                Field("doctor", "Doctor"),
                Field("date", "Date", date = true),
                Field("reason", "Reason"),
            ),
            onDismiss = { addingVisit = false },
            onSave = { v ->
                addingVisit = false
                ui.run("add the visit") {
                    ui.repository.addVisit(
                        VisitIn(
                            personId, v.getValue("hospital").orNull(), v.getValue("doctor").orNull(),
                            v.getValue("date").orNull(), v.getValue("reason").orNull()
                        )
                    )
                    reload++
                }
            }
        )
    }
    if (addingClaim) {
        ClaimDialog(null, onDismiss = { addingClaim = false }) { insurer, number, amount, status, submitted, notes ->
            addingClaim = false
            ui.run("add the claim") {
                ui.repository.addClaim(ClaimIn(personId, insurer, number, amount, status, submitted, notes))
                reload++
            }
        }
    }
    editingClaim?.let { c ->
        ClaimDialog(
            c,
            onDismiss = { editingClaim = null },
            onDelete = {
                editingClaim = null
                ui.confirm("Delete claim?", "Remove the ${c.insurer ?: "insurance"} claim${c.claim_number?.let { " $it" } ?: ""}?") {
                    ui.repository.deleteClaim(c.id); reload++
                }
            }
        ) { insurer, number, amount, status, submitted, notes ->
            editingClaim = null
            ui.run("save the claim") {
                // Empty strings clear a field; Gson leaves out only nulls.
                ui.repository.updateClaim(
                    c.id,
                    ClaimUpdate(insurer ?: "", number ?: "", amount ?: "", status, submitted ?: "", notes ?: "")
                )
                reload++
            }
        }
    }
}

@Composable
private fun ClaimDialog(
    existing: ClaimOut?,
    onDismiss: () -> Unit,
    onDelete: (() -> Unit)? = null,
    onSave: (insurer: String?, number: String?, amount: String?, status: String, submitted: String?, notes: String?) -> Unit,
) {
    var status by remember { mutableStateOf(existing?.status ?: "draft") }
    FormDialog(
        title = if (existing == null) "Add claim" else "Edit claim",
        fields = listOf(
            Field("insurer", "Insurer", existing?.insurer.orEmpty()),
            Field("number", "Claim number", existing?.claim_number.orEmpty()),
            Field("amount", "Amount (₹)", existing?.amount.orEmpty(), number = true),
            Field("submitted", "Submitted on", existing?.submitted_on.orEmpty(), date = true),
            Field("notes", "Notes", existing?.notes.orEmpty(), multiline = true),
        ),
        extra = {
            Text("Status", color = InkSoft, style = MaterialTheme.typography.labelMedium)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                CLAIM_STATUSES.forEach { s ->
                    FilterChip(selected = status == s, onClick = { status = s }, label = { Text(s.replaceFirstChar { it.uppercase() }) })
                }
            }
            if (onDelete != null) {
                TextButton(onClick = onDelete) { Text("Delete claim", color = StampRed) }
            }
        },
        onDismiss = onDismiss,
        onSave = { v ->
            onSave(
                v.getValue("insurer").orNull(), v.getValue("number").orNull(), v.getValue("amount").orNull(),
                status, v.getValue("submitted").orNull(), v.getValue("notes").orNull()
            )
        }
    )
}

// ---------------- Growth, hospital IDs, doctors, timeline ----------------

@Composable
private fun MoreSection(ui: CareUi, personId: String) {
    var doctors by remember { mutableStateOf<List<DoctorOut>>(emptyList()) }
    var growth by remember(personId) { mutableStateOf<List<GrowthOut>>(emptyList()) }
    var uhids by remember(personId) { mutableStateOf<List<UhidOut>>(emptyList()) }
    var timeline by remember(personId) { mutableStateOf<List<TimelineItem>>(emptyList()) }
    var alerts by remember(personId) { mutableStateOf<List<LabAlert>>(emptyList()) }
    var reload by remember { mutableIntStateOf(0) }
    var addingGrowth by remember { mutableStateOf(false) }
    var addingUhid by remember { mutableStateOf(false) }
    LaunchedEffect(personId, reload) {
        doctors = runCatching { ui.repository.listDoctors() }.getOrDefault(emptyList())
        growth = runCatching { ui.repository.listGrowth(personId) }.getOrDefault(emptyList())
        uhids = runCatching { ui.repository.listUhids(personId) }.getOrDefault(emptyList())
        timeline = runCatching { ui.repository.timeline(personId) }.getOrDefault(emptyList())
        alerts = runCatching { ui.repository.labAlerts(personId) }.getOrDefault(emptyList())
    }

    alerts.forEach {
        Text(
            it.message, color = Mustard,
            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(RoundedCornerShape(12.dp))
                .background(Mustard.copy(alpha = 0.10f)).padding(12.dp)
        )
    }

    SectionHeader("Growth", growth.size, if (ui.canEdit) ({ addingGrowth = true }) else null)
    if (growth.isEmpty()) EmptyLine("No height or weight readings yet.")
    growth.sortedByDescending { it.measured_at }.forEach { g ->
        RecordRow(
            title = g.measured_at,
            subtitle = listOfNotNull(g.height_cm?.let { "$it cm" }, g.weight_kg?.let { "$it kg" }).joinToString(" · ").ifBlank { "—" },
            onDelete = if (ui.canEdit) ({
                ui.confirm("Delete reading?", "Remove the reading from ${g.measured_at}?") {
                    ui.repository.deleteGrowth(g.id); reload++
                }
            }) else null
        )
    }

    SectionHeader("Hospital IDs (UHID)", uhids.size, if (ui.canEdit) ({ addingUhid = true }) else null)
    if (uhids.isEmpty()) EmptyLine("Save each hospital's patient number so it's handy at the desk.")
    uhids.forEach { u ->
        RecordRow(
            title = u.hospital_name,
            subtitle = u.uhid,
            onDelete = if (ui.canEdit) ({
                ui.confirm("Delete hospital ID?", "Remove the ${u.hospital_name} ID?") {
                    ui.repository.deleteUhid(u.id); reload++
                }
            }) else null
        )
    }

    SectionHeader("Doctors", doctors.size)
    if (doctors.isEmpty()) EmptyLine("No doctors saved. Use the Doctors tab to add them.")
    doctors.forEach { RecordRow(it.name, listOfNotNull(it.specialty, it.hospital_name, it.phone).joinToString(" · ")) }

    SectionHeader("Timeline")
    if (timeline.isEmpty()) EmptyLine("Nothing on the timeline yet.")
    timeline.take(20).forEach {
        RecordRow(it.title, listOfNotNull(it.at.take(10), it.kind.replace('_', ' '), it.detail).joinToString(" · "))
    }

    if (addingGrowth) {
        FormDialog(
            title = "Add growth reading",
            fields = listOf(
                Field("date", "Date", initial = java.time.LocalDate.now().toString(), required = true, date = true),
                Field("height", "Height (cm)", number = true),
                Field("weight", "Weight (kg)", number = true),
            ),
            onDismiss = { addingGrowth = false },
            onSave = { v ->
                addingGrowth = false
                ui.run("add the reading") {
                    ui.repository.addGrowth(GrowthIn(personId, v.getValue("date"), v.getValue("height").orNull(), v.getValue("weight").orNull()))
                    reload++
                }
            }
        )
    }
    if (addingUhid) {
        FormDialog(
            title = "Add hospital ID",
            fields = listOf(
                Field("hospital", "Hospital", required = true),
                Field("uhid", "UHID / patient number", required = true),
            ),
            onDismiss = { addingUhid = false },
            onSave = { v ->
                addingUhid = false
                ui.run("add the hospital ID") {
                    ui.repository.addUhid(UhidIn(personId, v.getValue("hospital"), v.getValue("uhid")))
                    reload++
                }
            }
        )
    }
}
