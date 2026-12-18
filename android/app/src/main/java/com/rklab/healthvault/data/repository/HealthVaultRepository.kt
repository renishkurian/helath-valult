package com.rklab.healthvault.data.repository

import android.content.Context
import com.rklab.healthvault.data.ServerConfigManager
import com.rklab.healthvault.data.TokenManager
import com.rklab.healthvault.data.local.*
import com.rklab.healthvault.data.model.*
import com.rklab.healthvault.data.remote.ApiService
import com.rklab.healthvault.data.sync.ConnectivityObserver
import com.rklab.healthvault.data.sync.SyncWorker
import com.rklab.healthvault.util.FileUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.IOException

/** Result type for uploadDocument — distinguishes an online success from an offline queue. */
sealed class UploadResult {
    data class Success(val doc: DocumentOut) : UploadResult()
    /** File saved to pending_uploads; will be sent when the Pi is reachable again. */
    object QueuedOffline : UploadResult()
}

class HealthVaultRepository(
    private val api: ApiService,
    val tokenManager: TokenManager,
    private val serverConfig: ServerConfigManager,
    private val db: AppDatabase,
    val connectivityObserver: ConnectivityObserver,
    private val appContext: Context
) {
    val isLoggedIn: Boolean get() = tokenManager.getAccessToken() != null

    // ---------- Offline indicators (exposed to UI) ----------

    /** Live count of uploads waiting to be sent when the server is back. */
    val pendingUploadCount: Flow<Int> = db.pendingUploadDao().count()

    /** Returns a live list of all distinct hospital names ever entered by this account. */
    fun getAllHospitals(): Flow<List<String>> = combine(
        db.documentDao().getHospitalNames(),
        db.cardDao().getHospitalNames()
    ) { docHospitals, cardHospitals ->
        (docHospitals + cardHospitals).distinct().sorted()
    }

    // ---------- Server configuration ----------
    fun isServerConfigured(): Boolean = serverConfig.isConfigured()
    fun getServerUrl(): String? = serverConfig.getServerUrl()
    fun saveServerUrl(url: String) = serverConfig.setServerUrl(url)
    fun clearServerUrl() = serverConfig.clear()
    suspend fun testServerConnection(url: String): Result<Unit> = serverConfig.testConnection(url)

    // ---------- Auth ----------
    class TotpNeeded(val totpToken: String) : Exception("TOTP_REQUIRED")

    suspend fun login(email: String, password: String) {
        val res = api.login(email, password)
        if (res.totp_required) throw TotpNeeded(res.totp_token.orEmpty())
        tokenManager.saveTokens(res.access_token, res.refresh_token)
        runCatching { me() }
        com.rklab.healthvault.push.DevicePush.sync(appContext.applicationContext as android.app.Application)
    }

    suspend fun verifyTotp(totpToken: String, code: String) {
        val res = api.totpVerify(TotpVerifyIn(totpToken, code))
        tokenManager.saveTokens(res.access_token, res.refresh_token)
        runCatching { me() }
        com.rklab.healthvault.push.DevicePush.sync(appContext.applicationContext as android.app.Application)
    }

    /** Null when the server has no Google client set up (or is too old). */
    suspend fun googleClientId(): String? =
        runCatching { api.googleConfig() }.getOrNull()?.takeIf { it.enabled && it.client_id.isNotBlank() }?.client_id

    suspend fun loginWithGoogle(idToken: String, create: Boolean) {
        val res = api.googleLogin(GoogleLoginIn(idToken, create))
        if (res.totp_required) throw TotpNeeded(res.totp_token.orEmpty())
        tokenManager.saveTokens(res.access_token, res.refresh_token)
        runCatching { me() }
        com.rklab.healthvault.push.DevicePush.sync(appContext.applicationContext as android.app.Application)
    }

    suspend fun register(email: String, password: String, fullName: String) {
        val res = api.register(RegisterRequest(email, password, fullName))
        tokenManager.saveTokens(res.access_token, res.refresh_token)
        runCatching { me() }
        com.rklab.healthvault.push.DevicePush.sync(appContext.applicationContext as android.app.Application)
    }

    suspend fun registerDevice(body: DeviceTokenIn) {
        api.registerDevice(body)
    }

    fun logout() {
        tokenManager.clear()
        com.rklab.healthvault.data.remote.VaultUnlockCenter.clear()
        // Wipe the local cache so a new user doesn't see the previous user's data.
        CoroutineScope(Dispatchers.IO).launch {
            db.personDao().deleteAll()
            db.cardDao().deleteAll()
            db.documentDao().deleteAll()
            db.reminderDao().deleteAll()
            db.pendingUploadDao().deleteAll()
            com.rklab.healthvault.data.VaultAutofillStore.clear(appContext)
        }
    }

    suspend fun me(): UserOut {
        val user = api.me()
        tokenManager.setRole(user.role)
        tokenManager.setShowAskAiFab(user.show_ask_ai_fab)
        return user
    }

    suspend fun inviteViewer(email: String, password: String, fullName: String, personIds: List<String> = emptyList()) =
        api.inviteViewer(InviteViewerRequest(email, password, fullName, personIds))

    suspend fun inviteFamilyMember(
        email: String,
        password: String,
        fullName: String,
        relation: String = "other",
        personId: String? = null,
    ) = api.inviteFamilyMember(InviteMemberRequest(email, password, fullName, relation, personId))

    suspend fun listFamilyMembers() = api.listFamilyMembers()

    suspend fun listFamilyShareTargets() = api.listFamilyShareTargets()

    suspend fun listFamilyShares(resourceType: String, resourceId: String) =
        api.listFamilyShares(resourceType, resourceId)

    suspend fun upsertFamilyShare(resourceType: String, resourceId: String, toUserId: String, permission: String) =
        api.upsertFamilyShare(resourceType, resourceId, FamilyShareIn(toUserId, permission))

    suspend fun revokeFamilyShare(resourceType: String, resourceId: String, toUserId: String) {
        api.revokeFamilyShare(resourceType, resourceId, toUserId)
    }

    suspend fun totpSetup() = api.totpSetup()
    suspend fun totpEnable(code: String) = api.totpEnable(TotpVerifyIn(code = code))
    suspend fun totpDisable(code: String) = api.totpDisable(TotpVerifyIn(code = code))
    suspend fun setAppApprove(enabled: Boolean) = api.setAppApprove(AppApproveIn(enabled))
    suspend fun setAskAiFab(enabled: Boolean): UserOut {
        val user = api.setAskAiFab(AskAiFabIn(enabled))
        tokenManager.setShowAskAiFab(user.show_ask_ai_fab)
        return user
    }
    suspend fun pendingLoginChallenges() = api.listLoginChallenges()
    suspend fun getLoginChallenge(id: String) = api.getLoginChallenge(id)
    suspend fun approveLoginChallenge(id: String) = api.approveLoginChallenge(id)
    suspend fun denyLoginChallenge(id: String) = api.denyLoginChallenge(id)
    suspend fun updatePerson(id: String, update: PersonUpdate) = api.updatePerson(id, update)
    suspend fun enableIce(personId: String) = api.enableIce(personId)
    suspend fun createSharePack(title: String, documentIds: List<String>, pin: String? = null, hours: Int = 48) =
        api.createSharePack(SharePackCreate(title, documentIds, hours, pin = pin))
    suspend fun listSharePacks() = api.listSharePacks()
    suspend fun revokeSharePack(id: String) = api.revokeSharePack(id)
    suspend fun listMedicines(personId: String) = api.listMedicines(personId)
    suspend fun addMedicine(body: MedicineIn) = api.addMedicine(body)
    suspend fun deleteMedicine(id: String) = api.deleteMedicine(id).requireOk()
    suspend fun listVaccinations(personId: String) = api.listVaccinations(personId)
    suspend fun addVaccination(body: VaccinationIn) = api.addVaccination(body)
    suspend fun deleteVaccination(id: String) = api.deleteVaccination(id).requireOk()
    suspend fun listVisits(personId: String) = api.listVisits(personId)
    suspend fun addVisit(body: VisitIn) = api.addVisit(body)
    suspend fun deleteVisit(id: String) = api.deleteVisit(id).requireOk()
    suspend fun listClaims(personId: String) = api.listClaims(personId)
    suspend fun addClaim(body: ClaimIn) = api.addClaim(body)
    suspend fun updateClaim(id: String, body: ClaimUpdate) = api.updateClaim(id, body)
    suspend fun deleteClaim(id: String) = api.deleteClaim(id).requireOk()
    suspend fun yearlySpend(personId: String) = api.yearlySpend(personId)
    suspend fun listDoctors() = api.listDoctors()
    suspend fun addDoctor(body: DoctorIn) = api.addDoctor(body)
    suspend fun deleteDoctor(id: String) = api.deleteDoctor(id)
    suspend fun listGrowth(personId: String) = api.listGrowth(personId)
    suspend fun addGrowth(body: GrowthIn) = api.addGrowth(body)
    suspend fun deleteGrowth(id: String) = api.deleteGrowth(id).requireOk()
    suspend fun listUhids(personId: String) = api.listUhids(personId)
    suspend fun addUhid(body: UhidIn) = api.addUhid(body)
    suspend fun deleteUhid(id: String) = api.deleteUhid(id).requireOk()
    suspend fun timeline(personId: String) = api.timeline(personId)
    suspend fun storageStats() = api.storageStats()
    suspend fun googleDriveStatus() = api.googleDriveStatus()
    suspend fun googleDriveSettings(body: GoogleDriveSettingsIn) = api.googleDriveSettings(body)
    suspend fun googleDriveRun() = api.googleDriveRun()

    // ---------- Password Vault ----------
    suspend fun listVaultFolders() = api.listVaultFolders()
    suspend fun createVaultFolder(name: String) = api.createVaultFolder(VaultFolderIn(name))
    suspend fun deleteVaultFolder(id: String) = api.deleteVaultFolder(id)
    suspend fun listVaultItems(
        q: String? = null,
        itemType: String? = null,
        folderId: String? = null,
        favorite: Boolean = false
    ): List<VaultItemOut> {
        val items = api.listVaultItems(q, itemType, folderId, favorite)
        // Only a full, unfiltered list may replace the autofill cache: a search
        // or folder view would otherwise shrink autofill to that subset.
        if (q.isNullOrBlank() && itemType == null && folderId == null && !favorite) {
            com.rklab.healthvault.data.VaultAutofillStore.save(appContext, items)
        }
        return items
    }

    /** Re-pull logins for autofill (background sync; silent if Passwords is locked). */
    suspend fun refreshAutofillCache() {
        runCatching { listVaultItems() }
    }

    /**
     * Save a login Android offered to store after a sign-in. Updates the password
     * of a matching login (same site/app and username) or creates a new one.
     * Returns a short message for the user.
     */
    suspend fun saveAutofillLogin(
        webDomain: String?,
        packageName: String?,
        appLabel: String?,
        username: String?,
        password: String
    ): String {
        val store = com.rklab.healthvault.data.VaultAutofillStore
        val match = com.rklab.healthvault.autofill.AutofillMatch
        val uri = match.uriFor(webDomain, packageName)
        val user = username?.trim()?.takeIf { it.isNotEmpty() }
        val existing = store.load(appContext).firstOrNull {
            store.matches(it, webDomain, packageName) && (it.username ?: "").equals(user ?: "", ignoreCase = true)
        }
        return if (existing != null) {
            if (existing.password == password) return "Already saved in Vault Hub"
            updateVaultItem(existing.id, VaultItemUpdate(password = password))
            "Updated password for ${existing.name}"
        } else {
            val name = match.hostOf(webDomain)?.let { match.baseDomain(it) }
                ?: appLabel?.takeIf { it.isNotBlank() }
                ?: packageName ?: "Saved login"
            createVaultItem(
                VaultItemIn(name = name, item_type = "login", username = user, password = password, uris = listOfNotNull(uri))
            )
            "Saved $name to Vault Hub"
        }
    }

    /** Remember a picked login for this site/app next time (adds the URI). */
    suspend fun linkAutofillUri(loginId: String, uri: String) {
        val item = api.getVaultItem(loginId)
        if (uri in item.uris) return
        updateVaultItem(loginId, VaultItemUpdate(uris = item.uris + uri))
    }
    suspend fun createVaultItem(body: VaultItemIn): VaultItemOut {
        val item = api.createVaultItem(body)
        runCatching { listVaultItems() }
        return item
    }
    suspend fun getVaultItem(id: String) = api.getVaultItem(id)
    suspend fun updateVaultItem(id: String, body: VaultItemUpdate): VaultItemOut {
        val item = api.updateVaultItem(id, body)
        runCatching { listVaultItems() }
        return item
    }
    suspend fun trashVaultItem(id: String) {
        api.trashVaultItem(id)
        runCatching { listVaultItems() }
    }
    suspend fun restoreVaultItem(id: String) = api.restoreVaultItem(id)
    suspend fun deleteVaultItemForever(id: String) = api.deleteVaultItemForever(id)
    suspend fun favoriteVaultItem(id: String) = api.favoriteVaultItem(id)
    suspend fun unfavoriteVaultItem(id: String) = api.unfavoriteVaultItem(id)
    suspend fun vaultItemTotp(id: String) = api.vaultItemTotp(id)
    suspend fun vaultItemHistory(id: String) = api.vaultItemHistory(id)
    suspend fun generatePassword(body: VaultGenerateIn = VaultGenerateIn()) = api.generatePassword(body)
    suspend fun vaultHealth() = api.vaultHealth()
    suspend fun listVaultTrash() = api.listVaultTrash()
    suspend fun emptyVaultTrash() = api.emptyVaultTrash()
    suspend fun listVaultSends() = api.listVaultSends()
    suspend fun createVaultSend(body: VaultSendCreate) = api.createVaultSend(body)
    suspend fun revokeVaultSend(id: String) = api.revokeVaultSend(id)
    suspend fun listSecretSends() = api.listSecretSends()
    suspend fun createSecretSend(body: VaultSendCreate) = api.createSecretSend(body)
    suspend fun revokeSecretSend(id: String) = api.revokeSecretSend(id)
    suspend fun listSecretSendRequests(status: String? = "pending") = api.listSecretSendRequests(status)
    suspend fun listVaultSendRequests(status: String? = "pending") = api.listVaultSendRequests(status)
    suspend fun markVaultSendRequestSeen(id: String) = api.markVaultSendRequestSeen(id)
    suspend fun grantVaultSendRequest(id: String) = api.grantVaultSendRequest(id)
    suspend fun dismissVaultSendRequest(id: String) = api.dismissVaultSendRequest(id)
    suspend fun transferFamilyResource(
        resourceType: String,
        resourceId: String,
        toUserId: String,
        keepAccess: Boolean = true,
        keepPermission: String = "edit"
    ) = api.transferFamilyResource(
        resourceType,
        resourceId,
        FamilyTransferIn(toUserId, keepAccess, keepPermission)
    )
    suspend fun downloadVaultSendRequestPhoto(id: String, destination: java.io.File): java.io.File {
        val body = api.downloadVaultSendRequestPhoto(id)
        body.byteStream().use { input ->
            destination.outputStream().use { output -> input.copyTo(output) }
        }
        return destination
    }
    suspend fun lockerSummary() = api.lockerSummary()
    suspend fun diarySummary() = api.diarySummary()
    suspend fun listDiaryCategories() = api.listDiaryCategories()
    suspend fun createDiaryCategory(name: String, color: String? = null) =
        api.createDiaryCategory(DiaryCategoryIn(name = name, color = color))
    suspend fun deleteDiaryCategory(id: String) = api.deleteDiaryCategory(id)
    suspend fun listDiaryEntries(
        categoryId: String? = null,
        q: String? = null,
        pinned: Boolean = false
    ) = api.listDiaryEntries(categoryId, q, pinned)
    suspend fun getDiaryEntry(id: String) = api.getDiaryEntry(id)
    suspend fun updateDiaryEntry(id: String, body: DiaryEntryUpdate) = api.updateDiaryEntry(id, body)
    suspend fun deleteDiaryEntry(id: String) { api.deleteDiaryEntry(id) }
    suspend fun createDiaryEntry(
        title: String,
        body: String?,
        entryDate: String?,
        categoryId: String?,
        tags: String?,
        mood: String?,
        pinned: Boolean,
        images: List<File>
    ): DiaryEntryOut {
        fun text(v: String?) = v?.toRequestBody("text/plain".toMediaTypeOrNull())
        val parts = images.map { file ->
            val mime = when (file.extension.lowercase()) {
                "png" -> "image/png"
                "webp" -> "image/webp"
                "gif" -> "image/gif"
                else -> "image/jpeg"
            }
            MultipartBody.Part.createFormData(
                "images",
                file.name,
                file.asRequestBody(mime.toMediaTypeOrNull())
            )
        }
        return api.createDiaryEntry(
            title = title.toRequestBody("text/plain".toMediaTypeOrNull()),
            body = text(body),
            entryDate = text(entryDate),
            categoryId = text(categoryId),
            tags = text(tags),
            mood = text(mood),
            pinned = text(if (pinned) "true" else "false"),
            images = parts
        )
    }
    suspend fun listLockerTypes() = api.listLockerTypes()
    suspend fun listLockerFolders() = api.listLockerFolders()
    suspend fun createLockerFolder(name: String) = api.createLockerFolder(LockerFolderIn(name = name.trim()))
    suspend fun deleteLockerFolder(id: String) { api.deleteLockerFolder(id) }
    suspend fun listLockerItems(
        docType: String? = null,
        folderId: String? = null,
        personId: String? = null,
        q: String? = null,
        expiring: Boolean = false
    ) = api.listLockerItems(docType, folderId, personId, q, expiring)
    suspend fun getLockerItem(id: String) = api.getLockerItem(id)
    suspend fun listLockerFiles(id: String) = api.listLockerFiles(id)
    suspend fun updateLockerItem(id: String, body: LockerItemUpdate) = api.updateLockerItem(id, body)
    suspend fun deleteLockerItem(id: String) { api.deleteLockerItem(id) }
    suspend fun addLockerFiles(itemId: String, files: List<File>, mimeTypes: List<String>): List<LockerFileOut> {
        val fileParts = files.mapIndexed { idx, file ->
            val mime = mimeTypes.getOrElse(idx) { "application/octet-stream" }
            MultipartBody.Part.createFormData("files", file.name, file.asRequestBody(mime.toMediaTypeOrNull()))
        }
        return api.addLockerFiles(itemId, fileParts)
    }
    suspend fun deleteLockerFile(itemId: String, fileId: String) { api.deleteLockerFile(itemId, fileId) }
    suspend fun createLockerItem(
        title: String,
        docType: String,
        customType: String?,
        folderId: String? = null,
        personId: String? = null,
        holderName: String?,
        issuer: String?,
        idNumber: String?,
        issuedOn: String?,
        expiryDate: String?,
        tags: String?,
        notes: String?,
        files: List<File>,
        mimeTypes: List<String>
    ): LockerItemOut {
        fun text(v: String) = v.toRequestBody("text/plain".toMediaTypeOrNull())
        val fileParts = files.mapIndexed { idx, file ->
            val mime = mimeTypes.getOrElse(idx) { "application/octet-stream" }
            MultipartBody.Part.createFormData("files", file.name, file.asRequestBody(mime.toMediaTypeOrNull()))
        }
        return api.createLockerItem(
            title = text(title),
            docType = text(docType),
            customType = customType?.let { text(it) },
            folderId = folderId?.let { text(it) },
            personId = personId?.let { text(it) },
            holderName = holderName?.let { text(it) },
            issuer = issuer?.let { text(it) },
            idNumber = idNumber?.let { text(it) },
            issuedOn = issuedOn?.let { text(it) },
            expiryDate = expiryDate?.let { text(it) },
            tags = tags?.let { text(it) },
            notes = notes?.let { text(it) },
            files = fileParts
        )
    }
    suspend fun downloadLockerItem(id: String, destination: File): File {
        val body = api.downloadLockerItem(id)
        body.byteStream().use { input ->
            destination.outputStream().use { output -> input.copyTo(output) }
        }
        return destination
    }
    suspend fun downloadLockerFile(itemId: String, fileId: String, destination: File): File {
        val body = api.downloadLockerFile(itemId, fileId)
        body.byteStream().use { input ->
            destination.outputStream().use { output -> input.copyTo(output) }
        }
        return destination
    }
    suspend fun viewLockerFile(itemId: String, fileId: String, destination: File): File {
        val body = api.viewLockerFile(itemId, fileId)
        body.byteStream().use { input ->
            destination.outputStream().use { output -> input.copyTo(output) }
        }
        return destination
    }
    suspend fun listLockerItemSends(itemId: String) = api.listLockerItemSends(itemId)
    suspend fun createLockerSend(itemId: String, body: VaultSendCreate) = api.createLockerSend(itemId, body)
    suspend fun revokeLockerSend(sendId: String) { api.revokeLockerSend(sendId) }
    suspend fun revokeAllLockerItemSends(itemId: String) { api.revokeAllLockerItemSends(itemId) }

    suspend fun urlSummary() = api.urlSummary()
    suspend fun listUrlItems(
        q: String? = null,
        categoryId: String? = null,
        tagId: String? = null,
        favorite: Boolean = false
    ) = api.listUrlItems(q, categoryId, tagId, favorite)
    suspend fun createUrlItem(body: UrlItemIn) = api.createUrlItem(body)
    suspend fun getUrlItem(id: String) = api.getUrlItem(id)
    suspend fun updateUrlItem(id: String, body: UrlItemUpdate) = api.updateUrlItem(id, body)
    suspend fun deleteUrlItem(id: String) { api.deleteUrlItem(id) }
    suspend fun refreshUrlPreview(id: String) = api.refreshUrlPreview(id)
    suspend fun toggleUrlFavorite(id: String) = api.toggleUrlFavorite(id)
    suspend fun createUrlShare(id: String, body: UrlShareCreate) = api.createUrlShare(id, body)
    suspend fun listUrlShares(itemId: String? = null) = api.listUrlShares(itemId)
    suspend fun revokeUrlShare(id: String) { api.revokeUrlShare(id) }
    suspend fun listUrlCategories() = api.listUrlCategories()
    suspend fun createUrlCategory(body: UrlCategoryIn) = api.createUrlCategory(body)
    suspend fun updateUrlCategory(id: String, body: UrlCategoryIn) = api.updateUrlCategory(id, body)
    suspend fun deleteUrlCategory(id: String) { api.deleteUrlCategory(id) }
    suspend fun listUrlTags() = api.listUrlTags()
    suspend fun createUrlTag(body: UrlTagIn) = api.createUrlTag(body)
    suspend fun updateUrlTag(id: String, body: UrlTagIn) = api.updateUrlTag(id, body)
    suspend fun deleteUrlTag(id: String) { api.deleteUrlTag(id) }

    suspend fun financeSummary(yearMonth: String? = null) = api.financeSummary(yearMonth)
    suspend fun listFinanceAccounts() = api.listFinanceAccounts()
    suspend fun createFinanceAccount(body: FinanceAccountIn) = api.createFinanceAccount(body)
    suspend fun listFinanceCategories(accountId: String? = null) = api.listFinanceCategories(accountId)
    suspend fun createFinanceCategory(body: FinanceCategoryIn) = api.createFinanceCategory(body)
    suspend fun listFinanceTransactions(
        yearMonth: String? = null,
        q: String? = null,
        accountId: String? = null
    ) = api.listFinanceTransactions(yearMonth, accountId = accountId, q = q)
    suspend fun createFinanceTransaction(body: FinanceTxnIn) = api.createFinanceTransaction(body)
    suspend fun getFinanceTransaction(id: String) = api.getFinanceTransaction(id)
    suspend fun updateFinanceTransaction(id: String, body: FinanceTxnIn) = api.updateFinanceTransaction(id, body)
    suspend fun uploadFinanceImage(id: String, file: File, mime: String = "image/jpeg"): FinanceTxnOut {
        val part = MultipartBody.Part.createFormData(
            "file",
            file.name,
            file.asRequestBody(mime.toMediaTypeOrNull())
        )
        return api.uploadFinanceImage(id, part)
    }
    suspend fun downloadFinanceImage(id: String, destination: File): File {
        val body = api.downloadFinanceImage(id)
        body.byteStream().use { input ->
            destination.outputStream().use { output -> input.copyTo(output) }
        }
        return destination
    }
    suspend fun deleteFinanceTransaction(id: String) = api.deleteFinanceTransaction(id)
    suspend fun listFinanceTrash() = api.listFinanceTrash()
    suspend fun emptyFinanceTrash() = api.emptyFinanceTrash()
    suspend fun restoreFinanceTransaction(id: String) = api.restoreFinanceTransaction(id)
    suspend fun permanentDeleteFinanceTransaction(id: String) = api.permanentDeleteFinanceTransaction(id)
    suspend fun listFinanceEmis(status: String? = null) = api.listFinanceEmis(status)
    suspend fun createFinanceEmi(body: FinanceEmiIn) = api.createFinanceEmi(body)
    suspend fun postFinanceEmi(id: String) = api.postFinanceEmi(id)
    suspend fun pauseFinanceEmi(id: String) = api.pauseFinanceEmi(id)
    suspend fun deleteFinanceEmi(id: String) = api.deleteFinanceEmi(id)
    suspend fun financeReports(yearMonth: String? = null, kind: String = "expense") =
        api.financeReports(yearMonth, kind)
    suspend fun financeCharts(yearMonth: String? = null) = api.financeCharts(yearMonth)
    suspend fun listFinanceBudgets(yearMonth: String) = api.listFinanceBudgets(yearMonth)
    suspend fun saveFinanceBudget(body: FinanceBudgetIn) = api.saveFinanceBudget(body)
    suspend fun deleteFinanceBudget(id: String) = api.deleteFinanceBudget(id)
    suspend fun listFinanceRules() = api.listFinanceRules()
    suspend fun createFinanceRule(body: FinanceRuleIn) = api.createFinanceRule(body)
    suspend fun deleteFinanceRule(id: String) = api.deleteFinanceRule(id)
    suspend fun listFinanceAiKeys() = api.listFinanceAiKeys()
    suspend fun createFinanceAiKey(body: FinanceAiKeyIn) = api.createFinanceAiKey(body)
    suspend fun listFinanceMessages() = api.listFinanceMessages()
    suspend fun ingestFinanceMessages(body: FinanceMessageIn) = api.ingestFinanceMessages(body)
    suspend fun acceptFinanceMessage(id: String) = api.acceptFinanceMessage(id)
    suspend fun labAlerts(personId: String) = api.labAlerts(personId)
    suspend fun favoriteDocument(id: String) = api.favoriteDocument(id)
    suspend fun unfavoriteDocument(id: String) = api.unfavoriteDocument(id)
    suspend fun bulkDeleteDocuments(ids: List<String>) = api.bulkDeleteDocuments(BulkIds(ids))
    suspend fun bulkTagDocuments(ids: List<String>, tags: String) = api.bulkTagDocuments(BulkIds(ids, tags))
    suspend fun recentDocuments() = api.recentDocuments()
    suspend fun listDocumentsFiltered(
        personId: String?,
        category: DocCategory? = null,
        year: String? = null,
        hospital: String? = null,
        tag: String? = null,
        expiring: Boolean = false,
        favorite: Boolean = false
    ) = api.listDocuments(personId, category?.name?.lowercase(), tag, year, hospital, expiring, favorite)

    suspend fun listVaultMembers() = api.listVaultMembers()

    suspend fun removeVaultMember(id: String) = api.removeVaultMember(id)

    val isViewer: Boolean get() = tokenManager.getRole() == "viewer"
    val isFamilyAdmin: Boolean
        get() {
            val role = tokenManager.getRole()
            return role == "owner" || role == "superadmin"
        }

    // ---------- People ----------

    /**
     * Cache-first: returns the Room cache immediately if the server is unreachable.
     * On success, updates the cache for next time.
     */
    suspend fun listPeople(): List<PersonOut> = try {
        val people = api.listPeople()
        db.personDao().upsertAll(people.map { it.toEntity() })
        people
    } catch (e: IOException) {
        db.personDao().getAllOnce().map { it.toModel() }
    }

    suspend fun addFamilyMember(name: String, relation: Relation, dob: String?, bloodGroup: String?): PersonOut {
        val person = api.addPerson(PersonCreate(name, relation, dob, bloodGroup))
        db.personDao().upsertAll(listOf(person.toEntity()))
        return person
    }

    suspend fun deletePerson(id: String) {
        api.deletePerson(id)
        db.cardDao().deleteByPerson(id)
        db.documentDao().deleteByPerson(id)
    }

    suspend fun setActivePerson(personId: String) = tokenManager.setActivePerson(personId)
    fun activePersonFlow() = tokenManager.activePersonFlow()

    // ---------- Cards ----------

    suspend fun listCards(personId: String? = null): List<CardOut> = try {
        val cards = api.listCards(personId)
        if (personId != null) {
            db.cardDao().deleteByPerson(personId)
            db.cardDao().upsertAll(cards.map { it.toEntity() })
        }
        cards
    } catch (e: IOException) {
        val cached = if (personId != null)
            db.cardDao().getByPersonOnce(personId)
        else
            emptyList()
        cached.map { it.toModel() }
    }

    suspend fun addCard(
        personId: String, hospitalName: String, ward: String?,
        bloodGroup: String?, validFrom: String?, validTill: String?,
        patientId: String?, notes: String?
    ): CardOut {
        val card = api.addCard(CardCreate(personId, hospitalName, ward, bloodGroup, validFrom, validTill, patientId, notes))
        db.cardDao().upsertAll(listOf(card.toEntity()))
        return card
    }

    suspend fun deleteCard(id: String) = api.deleteCard(id).requireOk()

    suspend fun updateCard(id: String, body: CardUpdate): CardOut {
        val card = api.updateCard(id, body)
        db.cardDao().upsertAll(listOf(card.toEntity()))
        return card
    }

    suspend fun uploadCardImage(id: String, file: File, mime: String = "image/jpeg"): CardOut {
        val part = MultipartBody.Part.createFormData("photo", file.name, file.asRequestBody(mime.toMediaTypeOrNull()))
        return api.uploadCardImage(id, part)
    }

    suspend fun downloadCardImage(id: String, destination: File): File {
        api.downloadCardImage(id).byteStream().use { input ->
            destination.outputStream().use { output -> input.copyTo(output) }
        }
        return destination
    }

    suspend fun deleteCardImage(id: String) = api.deleteCardImage(id)

    // ---------- Documents ----------

    suspend fun listDocuments(personId: String? = null, category: DocCategory? = null): List<DocumentOut> = try {
        val docs = api.listDocuments(personId, category?.name?.lowercase())
        if (personId != null) {
            if (category == null) {
                db.documentDao().deleteByPerson(personId)
                db.documentDao().upsertAll(docs.map { it.toEntity() })
            } else {
                db.documentDao().upsertAll(docs.map { it.toEntity() })
            }
        }
        docs
    } catch (e: IOException) {
        val cached = when {
            personId != null && category != null ->
                db.documentDao().getByPersonAndCategory(personId, category.name.lowercase())
            personId != null ->
                db.documentDao().getByPersonOnce(personId)
            else -> emptyList()
        }
        cached.map { it.toModel() }
    }

    /**
     * Upload a document.
     * - Online → uploads to Pi immediately and returns [UploadResult.Success].
     * - Offline (IOException) → saves to pending_uploads, enqueues SyncWorker,
     *   and returns [UploadResult.QueuedOffline].
     */
    suspend fun uploadDocument(
        personId: String,
        category: DocCategory,
        customCategory: String?,
        title: String,
        hospitalName: String?,
        docDate: String?,
        notes: String?,
        files: List<File>,
        mimeTypes: List<String>,
        expiryDate: String? = null,
        tags: String? = null
    ): UploadResult {
        fun text(v: String) = v.toRequestBody("text/plain".toMediaTypeOrNull())
        val fileParts = files.mapIndexed { idx, file ->
            val mime = mimeTypes.getOrElse(idx) { "application/octet-stream" }
            MultipartBody.Part.createFormData("files", file.name, file.asRequestBody(mime.toMediaTypeOrNull()))
        }
        return try {
            val doc = api.uploadDocument(
                personId = text(personId),
                category = text(category.name.lowercase()),
                customCategory = customCategory?.let { text(it) },
                title = text(title),
                hospitalName = hospitalName?.let { text(it) },
                docDate = docDate?.let { text(it) },
                notes = notes?.let { text(it) },
                expiryDate = expiryDate?.let { text(it) },
                tags = tags?.let { text(it) },
                files = fileParts
            )
            db.documentDao().upsertAll(listOf(doc.toEntity()))
            
            if (files.isNotEmpty()) {
                val documentsDir = File(appContext.filesDir, "documents")
                documentsDir.mkdirs()
                val dest = File(documentsDir, doc.id)
                files.first().copyTo(dest, overwrite = true)
            }
            
            UploadResult.Success(doc)
        } catch (e: IOException) {
            val (dirPath, mimeJoined) = FileUtil.stagePendingUpload(appContext, files, mimeTypes)
            db.pendingUploadDao().insert(
                PendingUploadEntity(
                    person_id = personId,
                    category = category.name.lowercase(),
                    custom_category = customCategory,
                    title = title,
                    hospital_name = hospitalName,
                    doc_date = docDate,
                    expiry_date = expiryDate,
                    tags = tags,
                    notes = notes,
                    file_path = dirPath,
                    mime_type = mimeJoined
                )
            )
            SyncWorker.enqueueNow(appContext)
            UploadResult.QueuedOffline
        }
    }

    suspend fun updateDocument(
        documentId: String,
        update: DocumentUpdate
    ): DocumentOut {
        val updated = api.updateDocument(documentId, update)
        db.documentDao().upsertAll(listOf(updated.toEntity()))
        return updated
    }

    suspend fun listDocumentFiles(documentId: String): List<com.rklab.healthvault.data.model.DocumentFileOut> =
        api.listDocumentFiles(documentId)

    // ---------- Versions ----------
    suspend fun replaceDocumentVersion(
        documentId: String, title: String?, notes: String?,
        files: List<File>, mimeTypes: List<String>
    ): DocumentOut {
        fun text(v: String) = v.toRequestBody("text/plain".toMediaTypeOrNull())
        val fileParts = files.mapIndexed { idx, file ->
            val mime = mimeTypes.getOrElse(idx) { "application/octet-stream" }
            MultipartBody.Part.createFormData("files", file.name, file.asRequestBody(mime.toMediaTypeOrNull()))
        }
        val doc = api.replaceDocumentVersion(documentId, title?.let { text(it) }, notes?.let { text(it) }, fileParts)
        db.documentDao().upsertAll(listOf(doc.toEntity()))
        return doc
    }

    suspend fun listDocumentVersions(documentId: String): List<com.rklab.healthvault.data.model.DocumentVersionOut> =
        api.listDocumentVersions(documentId)

    suspend fun downloadDocumentVersionFile(documentId: String, versionId: String, index: Int, destination: File): File {
        val body = api.downloadDocumentVersionFile(documentId, versionId, index)
        body.byteStream().use { input ->
            destination.outputStream().use { output -> input.copyTo(output) }
        }
        return destination
    }

    // ---------- Share links ----------
    suspend fun createShareLink(documentId: String, expiresInHours: Int = 48, maxViews: Int? = null, pin: String? = null) =
        api.createShareLink(com.rklab.healthvault.data.model.ShareLinkCreate(documentId, expiresInHours, maxViews, pin))

    suspend fun listMyShareLinks(documentId: String? = null) = api.listMyShareLinks(documentId)

    suspend fun getShareLink(id: String) = api.getShareLink(id)

    suspend fun revokeShareLink(id: String) = api.revokeShareLink(id)

    // ---------- Audit log ----------
    suspend fun listAuditLog(documentId: String? = null, limit: Int = 100) =
        api.listAuditLog(documentId, limit)

    // ---------- Backup ----------
    suspend fun exportBackup(destination: File, personId: String? = null, password: String? = null): File {
        val body = api.exportBackup(personId, password)
        body.byteStream().use { input ->
            destination.outputStream().use { output -> input.copyTo(output) }
        }
        return destination
    }

    suspend fun restoreBackup(file: File, password: String?) {
        val part = MultipartBody.Part.createFormData(
            "file", file.name, file.asRequestBody("application/octet-stream".toMediaTypeOrNull())
        )
        api.restoreBackup(part, password?.toRequestBody("text/plain".toMediaTypeOrNull()))
    }

    suspend fun labTrends(personId: String, metric: String? = null): List<LabTrend> =
        api.labTrends(personId, metric)

    suspend fun getDocument(id: String): DocumentOut = api.getDocument(id)
    suspend fun documentDuplicates() = api.documentDuplicates()

    // Today screen + reporting agent
    suspend fun dashboardSummary() = api.dashboardSummary()
    suspend fun listReports() = api.listReports()
    suspend fun reportSettings() = api.reportSettings()
    suspend fun updateReportSettings(body: ReportSettingsIn) = api.updateReportSettings(body)
    /** Returns null when nothing new needed an alert (server sends JSON null). */
    suspend fun runReport(kind: String, deliver: Boolean = false): ReportOut? {
        val r = api.runReport(ReportRunIn(kind, deliver))
        if (!r.isSuccessful) throw retrofit2.HttpException(r)
        return r.body()
    }
    suspend fun markReportRead(id: String) = api.markReportRead(id)
    suspend fun markAllReportsRead() = api.markAllReportsRead()
    suspend fun deleteReport(id: String) = api.deleteReport(id).requireOk()

    suspend fun downloadDocumentFile(documentId: String, fileId: String, destination: File): File {
        val body = api.downloadDocumentFile(documentId, fileId)
        body.byteStream().use { input ->
            destination.outputStream().use { output -> input.copyTo(output) }
        }
        return destination
    }

    suspend fun downloadDocument(id: String, destination: File): File {
        val body = api.downloadDocument(id)
        body.byteStream().use { input ->
            destination.outputStream().use { output -> input.copyTo(output) }
        }
        return destination
    }

    suspend fun deleteDocument(id: String) {
        api.deleteDocument(id)
        // Remove from local cache
        db.documentDao().deleteAll()   // simple: next listDocuments() will repopulate
    }

    // ---------- Reminders ----------

    suspend fun listReminders(personId: String? = null, upcomingOnly: Boolean = false): List<ReminderOut> = try {
        val reminders = api.listReminders(personId, upcomingOnly)
        db.reminderDao().upsertAll(reminders.map { it.toEntity() })
        reminders
    } catch (e: IOException) {
        val cached = if (personId != null)
            db.reminderDao().getByPersonOnce(personId)
        else
            db.reminderDao().getAllOnce()
        cached.map { it.toModel() }
    }

    suspend fun addReminder(
        personId: String, title: String, description: String?,
        remindAtIso: String, repeatRule: RepeatRule, documentId: String? = null
    ): ReminderOut {
        val reminder = api.addReminder(ReminderCreate(personId, documentId, title, description, remindAtIso, repeatRule))
        db.reminderDao().upsertAll(listOf(reminder.toEntity()))
        return reminder
    }

    suspend fun updateReminder(id: String, body: ReminderUpdate): ReminderOut {
        val reminder = api.updateReminder(id, body)
        db.reminderDao().upsertAll(listOf(reminder.toEntity()))
        return reminder
    }

    suspend fun deleteReminder(id: String) {
        api.deleteReminder(id)
        db.reminderDao().deleteById(id)
    }

    suspend fun completeReminder(id: String): ReminderOut {
        val updated = api.completeReminder(id)
        db.reminderDao().upsertAll(listOf(updated.toEntity()))
        return updated
    }

    // ---------- Search ----------
    suspend fun search(query: String, personId: String? = null): SearchResult = api.search(query, personId)

    // ---------- Internal: called by SyncWorker ----------

    /**
     * Full cache refresh + pending-upload drain.
     * Throws on unrecoverable error so SyncWorker can call Result.retry().
     */
    suspend fun syncAll() {
        // 1. Refresh all people
        val people = api.listPeople()
        db.personDao().upsertAll(people.map { it.toEntity() })

        // 2. Refresh cards, documents for each person
        for (person in people) {
            val cards = api.listCards(person.id)
            db.cardDao().deleteByPerson(person.id)
            db.cardDao().upsertAll(cards.map { it.toEntity() })

            val docs = api.listDocuments(person.id, null)
            db.documentDao().deleteByPerson(person.id)
            db.documentDao().upsertAll(docs.map { it.toEntity() })
        }

        // 3. Refresh reminders
        val reminders = api.listReminders()
        db.reminderDao().upsertAll(reminders.map { it.toEntity() })

        // Keep autofill logins fresh even if the Passwords screen isn't opened.
        refreshAutofillCache()

        runCatching {
            api.listLoginChallenges().firstOrNull()?.let {
                com.rklab.healthvault.util.LoginChallengeNotifier.show(appContext, it)
            }
        }

        // 4. Drain pending uploads
        val pending = db.pendingUploadDao().getAll()
        for (upload in pending) {
            try {
                val staged = FileUtil.listStagedPendingFiles(upload.file_path)
                if (staged.isEmpty()) {
                    db.pendingUploadDao().delete(upload)
                    continue
                }
                val mimes = upload.mime_type.split("\n").filter { it.isNotBlank() }
                fun text(v: String) = v.toRequestBody("text/plain".toMediaTypeOrNull())
                val fileParts = staged.mapIndexed { idx, file ->
                    val mime = mimes.getOrElse(idx) { "application/octet-stream" }
                    MultipartBody.Part.createFormData(
                        "files", file.name,
                        file.asRequestBody(mime.toMediaTypeOrNull())
                    )
                }
                val doc = api.uploadDocument(
                    personId = text(upload.person_id),
                    category = text(upload.category),
                    customCategory = upload.custom_category?.let { text(it) },
                    title = text(upload.title),
                    hospitalName = upload.hospital_name?.let { text(it) },
                    docDate = upload.doc_date?.let { text(it) },
                    notes = upload.notes?.let { text(it) },
                    expiryDate = upload.expiry_date?.let { text(it) },
                    tags = upload.tags?.let { text(it) },
                    files = fileParts
                )
                db.documentDao().upsertAll(listOf(doc.toEntity()))
                
                val documentsDir = File(appContext.filesDir, "documents")
                documentsDir.mkdirs()
                val dest = File(documentsDir, doc.id)
                staged.first().copyTo(dest, overwrite = true)

                // Clean staged copies
                val stagedRoot = File(upload.file_path)
                if (stagedRoot.isDirectory) stagedRoot.deleteRecursively()
                
                db.pendingUploadDao().delete(upload)
            } catch (e: Exception) {
                // Leave this row in the queue; SyncWorker will retry.
            }
        }
    }

    // ---------- Shared AI ----------
    suspend fun aiStatus() = api.aiStatus()
    suspend fun listAiProviders() = api.listAiProviders()
    suspend fun createAiProvider(body: AiProviderIn) = api.createAiProvider(body)
    suspend fun deleteAiProvider(id: String) = api.deleteAiProvider(id)
    suspend fun testAiProvider(id: String) = api.testAiProvider(id)
    suspend fun testAiConnection() = api.testAiConnection()
    suspend fun listAiChatThreads() = api.listAiChatThreads()
    suspend fun getAiChatThread(id: String) = api.getAiChatThread(id)
    suspend fun deleteAiChatThread(id: String) = api.deleteAiChatThread(id)
    suspend fun listAiBrain() = api.listAiBrain()
    suspend fun teachAiBrain(content: String, kind: String = "preference") =
        api.teachAiBrain(AiBrainMemoryIn(content = content, kind = kind))
    suspend fun forgetAiBrain(id: String) = api.forgetAiBrain(id)
    suspend fun aiChat(message: String, threadId: String? = null) =
        api.aiChat(AiChatIn(message = message, thread_id = threadId))
    suspend fun applyAiShopList(action: AiVaultAction) = api.applyAiShopList(action)
    suspend fun applyAiDiaryEntry(action: AiVaultAction) = api.applyAiDiaryEntry(action)
    suspend fun applyAiFinanceTxn(action: AiVaultAction) = api.applyAiFinanceTxn(action)
    suspend fun applyAiDiaryFolder(action: AiVaultAction) = api.applyAiDiaryFolder(action)
    suspend fun listAiUsage(client: String? = null, limit: Int = 100) =
        api.listAiUsage(client, limit)
    suspend fun aiUsageSummary(days: Int = 30) = api.aiUsageSummary(days)

    // ---------- Expense Analyser ----------
    suspend fun expenseAnalyserStatus() = api.expenseAnalyserStatus()
    suspend fun listMail(q: String? = null, pageToken: String? = null) = api.listMail(q, 25, pageToken)
    suspend fun getMail(id: String) = api.getMail(id)
    suspend fun searchMail(question: String) = api.searchMail(MailSearchIn(question))
    suspend fun draftMailReply(id: String, instructions: String?) = api.draftMailReply(id, MailReplyIn(instructions))
    suspend fun listExpenseAnalyserItems(
        status: String? = null,
        statuses: String? = null,
        kind: String? = null,
        limit: Int = 200
    ) = api.listExpenseAnalyserItems(status, statuses, kind, limit)
    suspend fun updateExpenseAnalyserItem(id: String, body: ExpenseAnalyserItemUpdate) =
        api.updateExpenseAnalyserItem(id, body)
    suspend fun ignoreExpenseAnalyserItem(id: String) = api.ignoreExpenseAnalyserItem(id)
    suspend fun postExpenseAnalyserItem(id: String, body: ExpenseAnalyserPostIn = ExpenseAnalyserPostIn()) =
        api.postExpenseAnalyserItem(id, body)
    suspend fun syncExpenseAnalyser() = api.syncExpenseAnalyser()
    suspend fun listExpenseAnalyserSyncLogs(limit: Int = 30) = api.listExpenseAnalyserSyncLogs(limit)
    suspend fun retagExpenseAnalyser() = api.retagExpenseAnalyser()
    suspend fun clearExpenseAnalyser() = api.clearExpenseAnalyser()
    suspend fun reconcileExpenseAnalyser() = api.reconcileExpenseAnalyser()
    suspend fun saveExpenseAnalyserQuery(query: String?) =
        api.saveExpenseAnalyserQuery(ExpenseAnalyserQueryIn(query))
    suspend fun saveExpenseAnalyserExcludes(subjectsText: String, fromEmailsText: String) =
        api.saveExpenseAnalyserExcludes(
            ExpenseAnalyserExcludesIn(
                subjects_text = subjectsText,
                from_emails_text = fromEmailsText,
            )
        )
    suspend fun saveExpenseAnalyserSchedule(enabled: Boolean, hour: Int) =
        api.saveExpenseAnalyserSchedule(ExpenseAnalyserScheduleIn(enabled, hour))
    suspend fun expenseAnalyserInsights(month: String? = null) = api.expenseAnalyserInsights(month)
    suspend fun disconnectExpenseAnalyser() = api.disconnectExpenseAnalyser()
    suspend fun importExpenseAnalyserPdfs() = api.importExpenseAnalyserPdfs()
    suspend fun listExpenseAnalyserMailPdfs(status: String? = null) = api.listExpenseAnalyserMailPdfs(status)
    suspend fun ignoreExpenseAnalyserMailPdf(id: String) = api.ignoreExpenseAnalyserMailPdf(id)
    suspend fun downloadExpenseAnalyserMailPdf(id: String, destination: File, inline: Boolean = false): File {
        val body = if (inline) api.viewExpenseAnalyserMailPdf(id) else api.downloadExpenseAnalyserMailPdf(id)
        body.byteStream().use { input ->
            destination.outputStream().use { output -> input.copyTo(output) }
        }
        return destination
    }
    suspend fun listShopPdfPasswords() = api.listShopPdfPasswords()
    suspend fun saveShopPdfPassword(body: ShopPdfPasswordIn) = api.saveShopPdfPassword(body)
    suspend fun deleteShopPdfPassword(id: String) { api.deleteShopPdfPassword(id) }

    // ---------- Shopping List ----------
    suspend fun trackerSummary() = api.trackerSummary()
    suspend fun listShopLists(completed: Boolean? = null) = api.listShopLists(completed)
    suspend fun createShopList(body: ShopListIn) = api.createShopList(body)
    suspend fun getShopList(id: String) = api.getShopList(id)
    suspend fun updateShopList(id: String, body: ShopListUpdate) = api.updateShopList(id, body)
    suspend fun deleteShopList(id: String) { api.deleteShopList(id) }
    suspend fun listShopTrash() = api.listShopTrash()
    suspend fun restoreShopList(id: String) = api.restoreShopList(id)
    suspend fun permanentDeleteShopList(id: String) { api.permanentDeleteShopList(id) }
    suspend fun emptyShopTrash() { api.emptyShopTrash() }
    suspend fun addShopItem(listId: String, body: ShopItemIn) = api.addShopItem(listId, body)
    suspend fun updateShopItem(listId: String, itemId: String, body: ShopItemUpdate) =
        api.updateShopItem(listId, itemId, body)
    suspend fun suggestShopItems(q: String, limit: Int = 8) = api.suggestShopItems(q, limit)
    suspend fun toggleShopItem(listId: String, itemId: String) = api.toggleShopItem(listId, itemId)
    suspend fun approveShopItem(listId: String, itemId: String) = api.approveShopItem(listId, itemId)
    suspend fun rejectShopItem(listId: String, itemId: String) { api.rejectShopItem(listId, itemId) }
    suspend fun deleteShopItem(listId: String, itemId: String) { api.deleteShopItem(listId, itemId) }
    suspend fun shareShopList(id: String) = api.shareShopList(id)
    suspend fun sendShopList(id: String, body: ShopSendIn) = api.sendShopList(id, body)
    suspend fun postShopListFinance(id: String, body: ShopListPostFinanceIn) =
        api.postShopListFinance(id, body)
    suspend fun shopQuickAdd() = api.shopQuickAdd()
    suspend fun listShopCatalog() = api.listShopCatalog()
    suspend fun translateShopCatalog(text: String) =
        api.translateShopCatalog(ShopCatalogTranslateIn(q = text, text = text))
    suspend fun addShopCatalogItem(body: ShopCatalogItemIn) = api.addShopCatalogItem(body)
    suspend fun updateShopCatalogItem(id: String, body: ShopCatalogItemIn) =
        api.updateShopCatalogItem(id, body)
    suspend fun deleteShopCatalogItem(id: String) { api.deleteShopCatalogItem(id) }
    suspend fun shopSent() = api.shopSent()
    suspend fun recallShopSend(id: String) { api.recallShopSend(id) }
    suspend fun uploadShopReceipt(listId: String, file: File, mime: String = "image/jpeg"): ShopReceiptOut {
        val part = MultipartBody.Part.createFormData(
            "file",
            file.name,
            file.asRequestBody(mime.toMediaTypeOrNull())
        )
        return api.uploadShopReceipt(listId, part)
    }
    suspend fun downloadShopReceipt(listId: String, receiptId: String, destination: File): File {
        val body = api.downloadShopReceipt(listId, receiptId)
        body.byteStream().use { input ->
            destination.outputStream().use { output -> input.copyTo(output) }
        }
        return destination
    }
    suspend fun deleteShopReceipt(listId: String, receiptId: String) {
        api.deleteShopReceipt(listId, receiptId)
    }
    suspend fun listShopFriends() = api.listShopFriends()
    suspend fun addShopFriend(body: ShopContactIn) = api.addShopFriend(body)
    suspend fun deleteShopFriend(id: String) { api.deleteShopFriend(id) }
    suspend fun shopInbox() = api.shopInbox()
    suspend fun acceptShopSend(id: String) = api.acceptShopSend(id)
    suspend fun rejectShopSend(id: String) { api.rejectShopSend(id) }

    // ---------- To Do ----------
    suspend fun listTodoTasks(status: String? = null, readyForQa: Boolean? = null) =
        api.listTodoTasks(status, readyForQa)
    suspend fun createTodoTask(body: TodoTaskCreate) = api.createTodoTask(body)
    suspend fun getTodoTask(id: String) = api.getTodoTask(id)
    suspend fun updateTodoTask(id: String, body: TodoTaskUpdate) = api.updateTodoTask(id, body)
    suspend fun deleteTodoTask(id: String) { api.deleteTodoTask(id) }

    // ---------- Trash (health documents, diary, locker, links) ----------
    suspend fun listDocumentTrash() = api.listDocumentTrash()
    suspend fun emptyDocumentTrash() { api.emptyDocumentTrash().requireOk() }
    suspend fun restoreDocument(id: String) = api.restoreDocument(id)
    suspend fun deleteDocumentForever(id: String) { api.deleteDocumentForever(id).requireOk() }

    suspend fun listDiaryTrash() = api.listDiaryTrash()
    suspend fun emptyDiaryTrash() { api.emptyDiaryTrash().requireOk() }
    suspend fun restoreDiary(id: String) = api.restoreDiary(id)
    suspend fun deleteDiaryForever(id: String) { api.deleteDiaryForever(id).requireOk() }

    suspend fun listLockerTrash() = api.listLockerTrash()
    suspend fun emptyLockerTrash() { api.emptyLockerTrash().requireOk() }
    suspend fun restoreLocker(id: String) = api.restoreLocker(id)
    suspend fun deleteLockerForever(id: String) { api.deleteLockerForever(id).requireOk() }

    suspend fun listUrlTrash() = api.listUrlTrash()
    suspend fun emptyUrlTrash() { api.emptyUrlTrash().requireOk() }
    suspend fun restoreUrl(id: String) = api.restoreUrl(id)
    suspend fun deleteUrlForever(id: String) { api.deleteUrlForever(id).requireOk() }

    // ---------- Family invitation ----------
    suspend fun familyRequest() = api.familyRequest()
    suspend fun acceptFamilyRequest() { api.acceptFamilyRequest().requireOk() }
    suspend fun rejectFamilyRequest() { api.rejectFamilyRequest().requireOk() }

    private fun retrofit2.Response<Unit>.requireOk() {
        if (!isSuccessful) throw retrofit2.HttpException(this)
    }
}
