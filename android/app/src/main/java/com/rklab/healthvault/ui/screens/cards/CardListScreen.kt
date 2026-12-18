package com.rklab.healthvault.ui.screens.cards

import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import com.rklab.healthvault.data.model.CardOut
import com.rklab.healthvault.data.model.CardUpdate
import com.rklab.healthvault.data.repository.HealthVaultRepository
import com.rklab.healthvault.ui.components.HealthIdCard
import com.rklab.healthvault.ui.theme.*
import com.rklab.healthvault.util.FileUtil
import com.rklab.healthvault.util.ViewModelFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Fields of the add / edit form. */
private data class CardForm(
    val hospital: String = "",
    val ward: String = "",
    val bloodGroup: String = "",
    val validFrom: String = "",
    val validTill: String = "",
    val patientId: String = "",
    val notes: String = "",
) {
    companion object {
        fun of(c: CardOut) = CardForm(
            c.hospital_name, c.ward.orEmpty(), c.blood_group.orEmpty(), c.valid_from.orEmpty(),
            c.valid_till.orEmpty(), c.patient_id.orEmpty(), c.notes.orEmpty()
        )
    }
}

private val DATE_RE = Regex("""\d{4}-\d{2}-\d{2}""")

@Composable
fun CardListScreen(
    repository: HealthVaultRepository,
    personId: String,
    personName: String,
    onBack: () -> Unit
) {
    val viewModel: CardsViewModel = viewModel(factory = ViewModelFactory(repository))
    val state by viewModel.state.collectAsState()
    var showAddSheet by remember { mutableStateOf(false) }
    var openCardId by remember { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf<CardOut?>(null) }
    val isViewer = repository.isViewer

    LaunchedEffect(personId) { viewModel.load(personId) }

    Box(modifier = Modifier.fillMaxSize().background(HubBg)) {
        Column(modifier = Modifier.fillMaxSize().padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onBack) { Text("← Back", color = Navy) }
            }
            Text("$personName'S CARDS".uppercase(), style = MaterialTheme.typography.labelMedium, color = VaultGold)
            Spacer(Modifier.height(4.dp))
            Text("Hospital ID cards", style = MaterialTheme.typography.headlineMedium, color = Ink)
            Spacer(Modifier.height(4.dp))
            Text("Tap a card to see its photo, edit or remove it.", color = InkSoft, style = MaterialTheme.typography.bodySmall)
            state.error?.let {
                Spacer(Modifier.height(8.dp))
                Text(it, color = StampRed)
            }
            Spacer(Modifier.height(14.dp))

            if (state.loading) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Navy) }
            } else if (state.cards.isEmpty()) {
                Text("No cards yet for $personName. Add one with the button below.", color = InkSoft)
            } else {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(20.dp), contentPadding = PaddingValues(bottom = 90.dp)) {
                    items(state.cards, key = { it.id }) { card ->
                        HealthIdCard(
                            card = card,
                            patientName = personName,
                            onClick = { openCardId = card.id },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
        }

        if (!isViewer) {
            FloatingActionButton(
                onClick = { showAddSheet = true },
                containerColor = Navy, contentColor = White,
                modifier = Modifier.align(Alignment.BottomEnd).padding(20.dp)
            ) { Icon(Icons.Filled.Add, contentDescription = "Add card") }
        }
    }

    if (showAddSheet) {
        CardFormSheet(
            title = "Add hospital",
            initial = CardForm(),
            saving = state.saving,
            onDismiss = { showAddSheet = false },
            onConfirm = { f ->
                viewModel.addCard(
                    personId, f.hospital, f.ward.ifBlank { null }, f.bloodGroup.ifBlank { null },
                    f.validFrom.ifBlank { null }, f.validTill.ifBlank { null },
                    f.patientId.ifBlank { null }, f.notes.ifBlank { null }
                ) { showAddSheet = false }
            }
        )
    }

    editing?.let { card ->
        CardFormSheet(
            title = "Edit ${card.hospital_name}",
            initial = CardForm.of(card),
            saving = state.saving,
            onDismiss = { editing = null },
            onConfirm = { f ->
                // Empty strings clear a field; Gson drops only nulls.
                viewModel.updateCard(
                    personId, card.id,
                    CardUpdate(
                        hospital_name = f.hospital.trim(), ward = f.ward.trim(), blood_group = f.bloodGroup.trim(),
                        valid_from = f.validFrom.trim(), valid_till = f.validTill.trim(),
                        patient_id = f.patientId.trim(), notes = f.notes.trim()
                    )
                ) { editing = null }
            }
        )
    }

    val openCard = state.cards.firstOrNull { it.id == openCardId }
    if (openCard != null && editing == null) {
        CardDetailSheet(
            repository = repository,
            card = openCard,
            personName = personName,
            canEdit = !isViewer,
            onDismiss = { openCardId = null },
            onEdit = { editing = openCard },
            onDelete = { viewModel.deleteCard(personId, openCard.id) { openCardId = null } },
            onCardChanged = viewModel::replace,
            onError = viewModel::setError
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CardDetailSheet(
    repository: HealthVaultRepository,
    card: CardOut,
    personName: String,
    canEdit: Boolean,
    onDismiss: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onCardChanged: (CardOut) -> Unit,
    onError: (String?) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var photo by remember(card.id) { mutableStateOf<ImageBitmap?>(null) }
    var photoBusy by remember { mutableStateOf(false) }
    var photoVersion by remember { mutableIntStateOf(0) }
    var confirmDelete by remember { mutableStateOf(false) }
    var captureFile by remember { mutableStateOf<File?>(null) }

    LaunchedEffect(card.id, card.has_image, photoVersion) {
        photo = null
        if (!card.has_image) return@LaunchedEffect
        photo = runCatching {
            withContext(Dispatchers.IO) {
                val f = File(context.cacheDir, "card_${card.id}.img")
                repository.downloadCardImage(card.id, f)
                BitmapFactory.decodeFile(f.absolutePath)?.asImageBitmap().also { f.delete() }
            }
        }.getOrNull()
    }

    fun upload(file: File, mime: String) {
        scope.launch {
            photoBusy = true
            runCatching { withContext(Dispatchers.IO) { repository.uploadCardImage(card.id, file, mime) } }
                .onSuccess { onCardChanged(it); photoVersion++; onError(null) }
                .onFailure { onError("Couldn't upload the photo: ${it.message ?: "network error"}") }
            file.delete()
            photoBusy = false
        }
    }

    val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            val mime = FileUtil.mimeTypeOf(context, uri)
            upload(FileUtil.copyUriToCacheFile(context, uri, "card_photo"), mime)
        }
    }
    val takePicture = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val f = captureFile
        if (ok && f != null && f.exists()) upload(FileUtil.enhanceImageFile(f), "image/jpeg")
    }

    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = Paper) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            HealthIdCard(card = card, patientName = personName, modifier = Modifier.fillMaxWidth())

            DetailLine("Patient ID", card.patient_id)
            DetailLine("Ward", card.ward)
            DetailLine("Blood group", card.blood_group)
            DetailLine("Valid", listOfNotNull(card.valid_from, card.valid_till).joinToString(" → ").ifBlank { null })
            DetailLine("Notes", card.notes)

            Text("CARD PHOTO", style = MaterialTheme.typography.labelMedium, color = VaultGold)
            Box(
                Modifier.fillMaxWidth().heightIn(min = 120.dp).clip(RoundedCornerShape(14.dp)).background(HubGlass),
                contentAlignment = Alignment.Center
            ) {
                when {
                    photoBusy -> CircularProgressIndicator(color = Navy, modifier = Modifier.padding(24.dp))
                    photo != null -> Image(
                        bitmap = photo!!, contentDescription = "Photo of ${card.hospital_name} card",
                        contentScale = ContentScale.FillWidth, modifier = Modifier.fillMaxWidth()
                    )
                    card.has_image -> CircularProgressIndicator(color = Navy, modifier = Modifier.padding(24.dp))
                    else -> Text(
                        "No photo yet. Add the physical card so it's handy at the front desk.",
                        color = InkSoft, modifier = Modifier.padding(20.dp)
                    )
                }
            }
            if (canEdit) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        val f = FileUtil.newCaptureFile(context)
                        captureFile = f
                        takePicture.launch(FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", f))
                    }, enabled = !photoBusy, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Outlined.CameraAlt, null); Spacer(Modifier.width(6.dp)); Text("Camera")
                    }
                    OutlinedButton(onClick = {
                        pickImage.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    }, enabled = !photoBusy, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Outlined.Image, null); Spacer(Modifier.width(6.dp)); Text("Gallery")
                    }
                }
                if (card.has_image) {
                    TextButton(onClick = {
                        scope.launch {
                            photoBusy = true
                            runCatching { repository.deleteCardImage(card.id) }
                                .onSuccess { onCardChanged(it) }
                                .onFailure { onError("Couldn't remove the photo") }
                            photoBusy = false
                        }
                    }, enabled = !photoBusy) { Text("Remove photo", color = StampRed) }
                }
                HorizontalDivider(color = LineColor)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = onEdit, modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(containerColor = Navy)
                    ) { Icon(Icons.Outlined.Edit, null, tint = White); Spacer(Modifier.width(6.dp)); Text("Edit", color = White) }
                    OutlinedButton(onClick = { confirmDelete = true }, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Outlined.Delete, null, tint = StampRed); Spacer(Modifier.width(6.dp)); Text("Delete", color = StampRed)
                    }
                }
            }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete this card?") },
            text = { Text("Remove the ${card.hospital_name} card for $personName? Documents filed under this hospital stay.") },
            confirmButton = { TextButton(onClick = { confirmDelete = false; onDelete() }) { Text("Delete", color = StampRed) } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun DetailLine(label: String, value: String?) {
    if (value.isNullOrBlank()) return
    Row {
        Text(label, color = InkSoft, modifier = Modifier.width(110.dp))
        Text(value, color = Ink, fontWeight = FontWeight.Medium)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CardFormSheet(
    title: String,
    initial: CardForm,
    saving: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (CardForm) -> Unit
) {
    var f by remember { mutableStateOf(initial) }
    val datesOk = listOf(f.validFrom, f.validTill).all { it.isBlank() || DATE_RE.matches(it.trim()) }

    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = Paper) {
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp).padding(bottom = 24.dp)
        ) {
            Text(title, style = MaterialTheme.typography.headlineMedium, color = Ink)
            Spacer(Modifier.height(8.dp))
            Text(
                "Creates the hospital folder and ID card. Documents (except insurance) are filed under it.",
                style = MaterialTheme.typography.bodySmall,
                color = InkSoft
            )
            Spacer(Modifier.height(16.dp))

            LabeledField("Hospital name*", f.hospital) { f = f.copy(hospital = it) }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.weight(1f)) { LabeledField("Ward", f.ward) { f = f.copy(ward = it) } }
                Box(Modifier.weight(1f)) { LabeledField("Blood group", f.bloodGroup) { f = f.copy(bloodGroup = it) } }
            }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.weight(1f)) { LabeledField("Valid from (YYYY-MM-DD)", f.validFrom) { f = f.copy(validFrom = it) } }
                Box(Modifier.weight(1f)) { LabeledField("Valid till (YYYY-MM-DD)", f.validTill) { f = f.copy(validTill = it) } }
            }
            if (!datesOk) Text("Use dates like 2026-04-30", color = StampRed, style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(10.dp))
            LabeledField("Patient ID number", f.patientId) { f = f.copy(patientId = it) }
            Text("Stored encrypted", style = MaterialTheme.typography.labelSmall, color = Sage)
            Spacer(Modifier.height(10.dp))
            LabeledField("Notes", f.notes) { f = f.copy(notes = it) }

            Spacer(Modifier.height(20.dp))
            Button(
                onClick = { onConfirm(f) },
                enabled = f.hospital.isNotBlank() && datesOk && !saving,
                modifier = Modifier.fillMaxWidth().height(48.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Navy)
            ) {
                Text(if (saving) "Saving…" else "Save card", color = White)
            }
        }
    }
}

@Composable
private fun LabeledField(label: String, value: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth()
    )
}
