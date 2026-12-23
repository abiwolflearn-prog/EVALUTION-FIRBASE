package com.example.data.repository

import android.content.Context
import android.util.Log
import com.example.R
import com.example.data.model.AdminAccountRecord
import com.example.data.model.AdminAuditLog
import com.example.data.model.Course
import com.example.data.model.Department
import com.example.data.model.DepartmentAdminDashboardSummary
import com.example.data.model.DepartmentPerformanceRow
import com.example.data.model.EvaluationExportDataset
import com.example.data.model.EvaluationReportExportFilter
import com.example.data.model.ExportFormat
import com.example.data.model.Faculty
import com.example.data.model.Semester
import com.example.data.model.SuperAdminDashboardSummary
import com.example.data.model.Teacher
import com.example.data.model.TeacherEvaluation
import com.example.data.model.TeacherEvaluationReportRow
import com.example.data.model.UserProfile
import com.example.data.model.WcuAcademicCatalogFallback
import com.example.data.model.WcuEvaluationRubricCategories
import com.example.data.model.toCourseWithDocId
import com.example.data.model.toDepartmentWithDocId
import com.example.data.model.toFacultyWithDocId
import com.example.data.model.toTeacherWithDocId
import com.example.data.remote.BackendFunctionUnavailableException
import com.example.data.remote.DepartmentAdminProvisioningGateway
import com.example.data.remote.DepartmentAdminProvisioningResult
import com.example.data.remote.OperationType
import com.example.data.remote.SecondaryAuthAccountCreator
import com.example.data.remote.SecondaryAuthProvisionOutcome
import com.example.data.remote.SecondaryFirebaseAuthAccountCreator
import com.example.data.remote.handleFirestoreError
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await

sealed interface StudentDeleteOutcome {
  data class Deleted(val student: UserProfile) : StudentDeleteOutcome
  data class Archived(val student: UserProfile) : StudentDeleteOutcome
}

sealed interface TeacherDeleteOutcome {
  data class Deleted(val teacher: Teacher) : TeacherDeleteOutcome
  data class Archived(val teacher: Teacher, val preservedReferences: String) : TeacherDeleteOutcome
}

sealed interface CourseDeleteOutcome {
  data class Deleted(val course: Course) : CourseDeleteOutcome
  data class Archived(val course: Course, val preservedReferences: String) : CourseDeleteOutcome
}

class AdminManagementRepository(
  private val db: FirebaseFirestore,
  private val auth: FirebaseAuth = Firebase.auth,
  private val provisioningGateway: DepartmentAdminProvisioningGateway? = null,
  private val secondaryAuthAccountCreator: SecondaryAuthAccountCreator =
    SecondaryFirebaseAuthAccountCreator(),
) {
  constructor(context: Context) : this(
    FirebaseFirestore.getInstance(
      context.applicationContext.getString(R.string.firestore_database_id)
    ),
    Firebase.auth,
  )

  private fun requireUserId(): String {
    return auth.currentUser?.uid
      ?: throw SecurityException("Administrator must be signed in before executing admin operations.")
  }

  private fun formatProvisioningError(
    step: String,
    e: Throwable,
    forceSecurityException: Boolean = false,
  ): Exception {
    val existingMessage = e.message.orEmpty()
    if (existingMessage.startsWith("Step [")) {
      Log.e(TAG_ADMIN_PROVISION, existingMessage, e)
      return if (forceSecurityException || e is SecurityException) {
        if (e is SecurityException) e else SecurityException(existingMessage, e)
      } else if (e is Exception) {
        e
      } else {
        IllegalStateException(existingMessage, e)
      }
    }
    val causes = generateSequence(e) { it.cause }
    val firestoreEx = causes.filterIsInstance<FirebaseFirestoreException>().firstOrNull()
    val authEx = causes.filterIsInstance<FirebaseAuthException>().firstOrNull()
    val detail =
      when {
        firestoreEx != null ->
          "Firestore ${firestoreEx.code.name}: ${firestoreEx.localizedMessage ?: firestoreEx.message ?: firestoreEx::class.java.simpleName}"
        authEx != null ->
          "Auth ${authEx.errorCode}: ${authEx.localizedMessage ?: authEx.message ?: authEx::class.java.simpleName}"
        else ->
          "${e::class.java.simpleName}: ${e.localizedMessage ?: e.message ?: "Unknown error"}"
      }
    val message = "Step [$step] failed — $detail"
    Log.e(TAG_ADMIN_PROVISION, message, e)
    return if (forceSecurityException || e is SecurityException) {
      SecurityException(message, e)
    } else {
      IllegalStateException(message, e)
    }
  }

  /**
   * Verifies against `/admins/{callerUid}` that the current authenticated caller is an active `super_admin`.
   * Enforces defense-in-depth alongside Firestore Security Rules and Cloud Functions.
   */
  private suspend fun requireActiveSuperAdminCaller(): String {
    val callerUid = requireUserId()
    val snap =
      try {
        db.collection(COLLECTION_ADMINS).document(callerUid).get().await()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        handleFirestoreError(e, OperationType.GET, "$COLLECTION_ADMINS/$callerUid")
        throw formatProvisioningError(
          step = "verify_super_admin",
          e = e,
          forceSecurityException = true,
        )
      }
    val record =
      if (snap.exists()) {
        snap.toObject(
          AdminAccountRecord::class.java,
          DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
        )
      } else {
        null
      }
    if (record == null) {
      throw SecurityException(
        "Access denied [verify_super_admin]: Missing /admins/$callerUid authorization record."
      )
    }
    if (!record.isActive) {
      throw SecurityException(
        "Access denied [verify_super_admin]: /admins/$callerUid has isActive=false."
      )
    }
    if (!record.isSuperAdmin) {
      throw SecurityException(
        "Access denied [verify_super_admin]: /admins/$callerUid has role='${record.role}' (expected 'super_admin')."
      )
    }
    return callerUid
  }

  /**
   * Appends an immutable administrator activity record to `/audit_logs/{logId}` using `FieldValue.serverTimestamp()`.
   */
  suspend fun recordAuditLog(
    actorRole: String,
    assignedDepartmentId: String,
    action: String,
    targetCollection: String,
    targetDocumentId: String,
    details: String,
  ): Result<AdminAuditLog> = runCatching {
    val actorUid = requireUserId()
    val logId = "log_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(8)}"
    val docRef = db.collection(COLLECTION_AUDIT_LOGS).document(logId)

    val payload =
      mapOf(
        "id" to logId,
        "actorUid" to actorUid,
        "actorRole" to actorRole,
        "assignedDepartmentId" to assignedDepartmentId,
        "action" to action,
        "targetCollection" to targetCollection,
        "targetDocumentId" to targetDocumentId,
        "details" to details.take(550),
        "timestamp" to FieldValue.serverTimestamp(),
      )

    try {
      docRef.set(payload).await()
      val snap = docRef.get().await()
      snap.toObject(
        AdminAuditLog::class.java,
        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
      ) ?: AdminAuditLog(
        id = logId,
        actorUid = actorUid,
        actorRole = actorRole,
        assignedDepartmentId = assignedDepartmentId,
        action = action,
        targetCollection = targetCollection,
        targetDocumentId = targetDocumentId,
        details = details,
      )
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.CREATE, docRef.path)
      throw e
    }
  }

  /**
   * Records a structured evaluation report export audit event in `/audit_logs/{logId}`.
   * Includes:
   * - Administrator UID (`actorUid`)
   * - Administrator role (`actorRole`)
   * - Export format (`exportFormat`: `"PDF"` or `"XLSX"`)
   * - Report scope (`reportScope`)
   * - Selected filters (`selectedFilters`)
   * - Export timestamp (`timestamp`)
   * - Number of records exported (`exportedRecordCount`)
   */
  suspend fun recordExportAuditLog(
    actorRole: String,
    assignedDepartmentId: String,
    exportFormat: ExportFormat,
    reportScope: String,
    filter: EvaluationReportExportFilter,
    exportedRecordCount: Int,
  ): Result<AdminAuditLog> = runCatching {
    val actorUid = requireUserId()
    val logId = "log_export_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(8)}"
    val docRef = db.collection(COLLECTION_AUDIT_LOGS).document(logId)
    val filterSummary = filter.toAuditSummaryString().take(480)
    val safeScope =
      reportScope.replace(Regex("[^a-zA-Z0-9_\\- ]"), "").trim().ifBlank { "UNIVERSITY_WIDE" }.take(120)
    val safeTargetId =
      safeScope.replace(" ", "_").ifBlank { "export_report" }.take(100)
    val details =
      "Exported ${exportFormat.code} evaluation report ($safeScope) • $exportedRecordCount records • Filters: $filterSummary"
        .take(550)

    val payload =
      mapOf(
        "id" to logId,
        "actorUid" to actorUid,
        "actorRole" to actorRole,
        "assignedDepartmentId" to assignedDepartmentId,
        "action" to ACTION_EXPORT_EVALUATION_REPORT,
        "targetCollection" to COLLECTION_EVALUATIONS,
        "targetDocumentId" to safeTargetId,
        "exportFormat" to exportFormat.code,
        "reportScope" to safeScope,
        "selectedFilters" to filterSummary,
        "exportedRecordCount" to exportedRecordCount.coerceAtLeast(0),
        "details" to details,
        "timestamp" to FieldValue.serverTimestamp(),
      )

    try {
      docRef.set(payload).await()
      val snap = docRef.get().await()
      snap.toObject(
        AdminAuditLog::class.java,
        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
      ) ?: AdminAuditLog(
        id = logId,
        actorUid = actorUid,
        actorRole = actorRole,
        assignedDepartmentId = assignedDepartmentId,
        action = ACTION_EXPORT_EVALUATION_REPORT,
        targetCollection = COLLECTION_EVALUATIONS,
        targetDocumentId = safeTargetId,
        exportFormat = exportFormat.code,
        reportScope = safeScope,
        selectedFilters = filterSummary,
        exportedRecordCount = exportedRecordCount.coerceAtLeast(0),
        details = details,
      )
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.CREATE, docRef.path)
      throw e
    }
  }

  /**
   * Provisions a Department Admin without requiring manual Firebase Auth UID entry.
   *
   * Execution Strategy:
   * 1. Attempts the privileged `provisionDepartmentAdmin` Cloud Function (Admin SDK) first when
   *    deployed on a Blaze Firebase project.
   * 2. If Cloud Functions are not deployed (e.g., Spark $0/month plan), safely falls back to an
   *    isolated secondary [com.google.firebase.FirebaseApp] auth instance so the active Super Admin
   *    session is NEVER replaced, while `firestore.rules` strictly enforces `isSuperAdmin()` on
   *    `/admins/{uid}` creation.
   */
  suspend fun provisionDepartmentAdmin(
    fullName: String,
    email: String,
    facultyId: String,
    departmentId: String,
  ): Result<DepartmentAdminProvisioningResult> = runCatching {
    val callerUid = requireActiveSuperAdminCaller()

    val cleanFullName = fullName.trim()
    val normalizedEmail = email.trim().lowercase()
    val cleanFacultyId = facultyId.trim()
    val cleanDepartmentId = departmentId.trim()

    require(cleanFullName.length in 2..120) {
      "Administrator full name must be between 2 and 120 characters."
    }
    require(normalizedEmail.length <= 160 && ADMIN_EMAIL_REGEX.matches(normalizedEmail)) {
      "A valid administrator email address is required."
    }
    require(cleanFacultyId.isNotBlank()) { "Faculty assignment is required." }
    require(cleanDepartmentId.isNotBlank()) { "Department assignment is required." }

    val gateway = provisioningGateway
    if (gateway != null) {
      try {
        gateway.provisionDepartmentAdmin(
          fullName = cleanFullName,
          email = normalizedEmail,
          facultyId = cleanFacultyId,
          departmentId = cleanDepartmentId,
        )
      } catch (e: CancellationException) {
        throw e
      } catch (_: BackendFunctionUnavailableException) {
        provisionDepartmentAdminViaSecondaryAuth(
          callerUid = callerUid,
          fullName = cleanFullName,
          normalizedEmail = normalizedEmail,
          facultyId = cleanFacultyId,
          departmentId = cleanDepartmentId,
        )
      }
    } else {
      provisionDepartmentAdminViaSecondaryAuth(
        callerUid = callerUid,
        fullName = cleanFullName,
        normalizedEmail = normalizedEmail,
        facultyId = cleanFacultyId,
        departmentId = cleanDepartmentId,
      )
    }
  }

  /**
   * Spark-compatible administrator provisioning using an isolated secondary FirebaseApp for
   * Firebase Authentication account creation, followed by Super-Admin-authorized Firestore write
   * strictly enforced by `firestore.rules`.
   */
  private suspend fun provisionDepartmentAdminViaSecondaryAuth(
    callerUid: String,
    fullName: String,
    normalizedEmail: String,
    facultyId: String,
    departmentId: String,
  ): DepartmentAdminProvisioningResult {
    // 1. Prevent duplicate administrator records BEFORE touching Firebase Authentication
    val existingAdminSnap =
      try {
        db.collection(COLLECTION_ADMINS)
          .whereEqualTo("email", normalizedEmail)
          .limit(1)
          .get()
          .await()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        handleFirestoreError(e, OperationType.LIST, "$COLLECTION_ADMINS?email=$normalizedEmail")
        throw formatProvisioningError("check_duplicate_admin", e)
      }
    if (!existingAdminSnap.isEmpty) {
      val existingRole = existingAdminSnap.documents.first().getString("role")
      if (existingRole == UserProfile.ROLE_SUPER_ADMIN) {
        throw IllegalArgumentException(
          "Cannot modify or duplicate an existing SUPER_ADMIN authorization record."
        )
      }
      throw IllegalStateException(
        "An administrator account already exists for $normalizedEmail. Use Activate/Deactivate or Change Department instead."
      )
    }

    // 2. Ensure selected faculty & department exist in Firestore (auto-materializing built-in
    // WCU catalog defaults on fresh databases) and verify ownership BEFORE creating any Auth user
    var facSnap =
      try {
        db.collection(COLLECTION_FACULTIES).document(facultyId).get().await()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        handleFirestoreError(e, OperationType.GET, "$COLLECTION_FACULTIES/$facultyId")
        throw formatProvisioningError("read_faculty", e)
      }
    if (!facSnap.exists() && WcuAcademicCatalogFallback.hasDefaultFaculty(facultyId)) {
      val facWrite =
        upsertFaculty(
          facultyId = facultyId,
          name = WcuAcademicCatalogFallback.resolveFacultyName(null, facultyId),
          description = "Wachemo University Academic Faculty",
          isActive = true,
        )
      if (facWrite.isFailure) {
        val err = facWrite.exceptionOrNull() ?: IllegalStateException("Failed to create faculty $facultyId.")
        throw formatProvisioningError("create_default_faculty", err)
      }
      facSnap =
        try {
          db.collection(COLLECTION_FACULTIES).document(facultyId).get().await()
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          handleFirestoreError(e, OperationType.GET, "$COLLECTION_FACULTIES/$facultyId")
          throw formatProvisioningError("verify_default_faculty", e)
        }
    }

    var deptSnap =
      try {
        db.collection(COLLECTION_DEPARTMENTS).document(departmentId).get().await()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        handleFirestoreError(e, OperationType.GET, "$COLLECTION_DEPARTMENTS/$departmentId")
        throw formatProvisioningError("read_department", e)
      }
    if (
      !deptSnap.exists() &&
        facSnap.exists() &&
        WcuAcademicCatalogFallback.defaultFacultyIdForDepartment(departmentId) == facultyId
    ) {
      val deptWrite =
        upsertDepartment(
          departmentId = departmentId,
          name = WcuAcademicCatalogFallback.resolveDepartmentName(null, departmentId),
          facultyId = facultyId,
          description = "Wachemo University Academic Department",
          isActive = true,
        )
      if (deptWrite.isFailure) {
        val err =
          deptWrite.exceptionOrNull() ?: IllegalStateException("Failed to create department $departmentId.")
        throw formatProvisioningError("create_default_department", err)
      }
      deptSnap =
        try {
          db.collection(COLLECTION_DEPARTMENTS).document(departmentId).get().await()
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          handleFirestoreError(e, OperationType.GET, "$COLLECTION_DEPARTMENTS/$departmentId")
          throw formatProvisioningError("verify_default_department", e)
        }
    }

    if (!facSnap.exists() || !deptSnap.exists()) {
      throw IllegalArgumentException(
        "Selected faculty ($facultyId, exists=${facSnap.exists()}) or department ($departmentId, exists=${deptSnap.exists()}) does not exist in Firestore. Please create it first under Faculties/Departments."
      )
    }
    val actualFacultyId = deptSnap.getString("facultyId")
    if (actualFacultyId != facultyId) {
      throw IllegalArgumentException(
        "Selected department ($departmentId) belongs to faculty '$actualFacultyId', not '$facultyId'."
      )
    }

    // 3. Create Firebase Auth account on isolated secondary FirebaseApp (keeps Super Admin signed in)
    val outcome =
      try {
        secondaryAuthAccountCreator.createAuthAccountWithoutReplacingSession(
          email = normalizedEmail,
          displayName = fullName,
        )
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        throw formatProvisioningError("create_auth_account", e)
      }

    when (outcome) {
      is SecondaryAuthProvisionOutcome.Created -> {
        val createdUid = outcome.uid
        val firestoreWriteResult =
          createDepartmentAdminAccount(
            targetUid = createdUid,
            fullName = fullName,
            email = normalizedEmail,
            facultyId = facultyId,
            departmentId = departmentId,
          )
        if (firestoreWriteResult.isFailure) {
          // Roll back the newly created Auth user so no orphaned Auth account remains
          outcome.rollbackDelete()
          val err =
            firestoreWriteResult.exceptionOrNull()
              ?: IllegalStateException("Failed to save administrator record to Firestore.")
          throw formatProvisioningError("write_admin_document", err)
        }
        // Send password setup link & sign out the secondary Auth instance; report actual outcome
        val resetResult = outcome.sendPasswordResetAndSignOut()
        val resetErrorMessage =
          resetResult.exceptionOrNull()?.let { it.localizedMessage ?: it.message ?: it::class.java.simpleName }
        return DepartmentAdminProvisioningResult(
          record = firestoreWriteResult.getOrThrow(),
          authAccountCreated = true,
          passwordResetEmailSent = resetResult.isSuccess,
          passwordResetError = resetErrorMessage,
        )
      }

      SecondaryAuthProvisionOutcome.EmailAlreadyInUse -> {
        // Safely check if this existing Auth user already has a /users/{uid} record in Firestore
        val existingUserSnap =
          try {
            db.collection(COLLECTION_USERS)
              .whereEqualTo("email", normalizedEmail)
              .limit(1)
              .get()
              .await()
          } catch (e: CancellationException) {
            throw e
          } catch (e: Exception) {
            handleFirestoreError(e, OperationType.LIST, "$COLLECTION_USERS?email=$normalizedEmail")
            throw formatProvisioningError("lookup_existing_user", e)
          }
        val matchedUid = existingUserSnap.documents.firstOrNull()?.id?.trim().orEmpty()
        if (matchedUid.isBlank()) {
          throw IllegalStateException(
            "Step [lookup_existing_user]: A Firebase Authentication account with email $normalizedEmail already exists, and no matching /users/{uid} document was found. No duplicate account was created. Use a different administrator email address."
          )
        }
        if (matchedUid == callerUid) {
          throw IllegalArgumentException(
            "Super Admin cannot overwrite their own authorization record."
          )
        }
        val linkedResult =
          createDepartmentAdminAccount(
            targetUid = matchedUid,
            fullName = fullName,
            email = normalizedEmail,
            facultyId = facultyId,
            departmentId = departmentId,
          )
        val createdRecord =
          linkedResult.getOrElse { err ->
            throw formatProvisioningError("link_existing_admin_document", err)
          }
        return DepartmentAdminProvisioningResult(
          record = createdRecord,
          authAccountCreated = false,
          passwordResetEmailSent = false,
          passwordResetError = null,
        )
      }
    }
  }

  /**
   * Authorizes a Department Admin record at `/admins/{targetUid}`.
   *
   * SECURITY INVARIANT:
   * - Requires an explicit active `super_admin` record for the caller in `/admins/{callerUid}`.
   * - Requires a real Firebase Auth UID (`targetUid`); never generates synthetic client UIDs.
   * - Never signs in as the new administrator on the client (never replaces the active Super Admin session).
   * - Enforced by `firestore.rules` so ONLY an active `super_admin` can create `/admins/{targetUid}`
   *   with `role == "department_admin"` and a validated `facultyId` + `departmentId` relationship.
   */
  suspend fun createDepartmentAdminAccount(
    targetUid: String,
    fullName: String,
    email: String,
    facultyId: String,
    departmentId: String,
  ): Result<AdminAccountRecord> = runCatching {
    val callerUid = requireActiveSuperAdminCaller()
    val cleanTargetUid = targetUid.trim()

    require(cleanTargetUid.length in 6..128 && cleanTargetUid.matches(Regex("^[a-zA-Z0-9_\\-]+$"))) {
      "A valid Firebase Auth UID (6–128 alphanumeric, '_' or '-' characters) is required to authorize a real Department Admin."
    }
    require(cleanTargetUid != callerUid) {
      "Super Admin cannot overwrite their own authorization record."
    }
    require(fullName.trim().length >= 2) { "Administrator full name is required." }
    require(email.trim().contains("@")) { "A valid administrator email address is required." }
    require(facultyId.isNotBlank()) { "Faculty assignment is required." }
    require(departmentId.isNotBlank()) { "Department assignment is required." }

    val normalizedEmail = email.trim().lowercase()
    val docRef = db.collection(COLLECTION_ADMINS).document(cleanTargetUid)

    val existingTargetSnap =
      try {
        docRef.get().await()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        handleFirestoreError(e, OperationType.GET, docRef.path)
        throw formatProvisioningError("check_existing_admin_uid", e)
      }
    if (existingTargetSnap.exists()) {
      val existingRole = existingTargetSnap.getString("role")
      if (existingRole == UserProfile.ROLE_SUPER_ADMIN) {
        throw SecurityException("Cannot overwrite an existing SUPER_ADMIN authorization record.")
      }
      throw IllegalStateException(
        "Administrator record /admins/$cleanTargetUid already exists. Use Activate/Deactivate or Change Department instead."
      )
    }

    val payload =
      mapOf(
        "uid" to cleanTargetUid,
        "fullName" to fullName.trim(),
        "email" to normalizedEmail,
        "role" to UserProfile.ROLE_DEPARTMENT_ADMIN,
        "facultyId" to facultyId.trim(),
        "departmentId" to departmentId.trim(),
        "isActive" to true,
        "createdBy" to callerUid,
        "createdAt" to FieldValue.serverTimestamp(),
        "updatedAt" to FieldValue.serverTimestamp(),
      )

    try {
      docRef.set(payload).await()
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.CREATE, docRef.path)
      throw formatProvisioningError("write_admin_document", e)
    }

    // Best-effort audit log & read-back after docRef.set() already succeeded so a transient read
    // error never falsely rolls back a valid Auth user or leaves /admins/{uid} orphaned.
    recordAuditLog(
      actorRole = UserProfile.ROLE_SUPER_ADMIN,
      assignedDepartmentId = "",
      action = "CREATE_DEPARTMENT_ADMIN",
      targetCollection = COLLECTION_ADMINS,
      targetDocumentId = cleanTargetUid,
      details = "Authorized Department Admin $normalizedEmail ($cleanTargetUid) assigned to $departmentId ($facultyId)",
    ).onFailure { err ->
      Log.w(TAG_ADMIN_PROVISION, "Audit log write failed for $cleanTargetUid: ${err.localizedMessage ?: err.message}")
    }

    val snap =
      try {
        docRef.get().await()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        Log.w(TAG_ADMIN_PROVISION, "Post-write read-back failed for ${docRef.path}: ${e.localizedMessage ?: e.message}")
        null
      }

    snap?.toObject(
      AdminAccountRecord::class.java,
      DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
    ) ?: AdminAccountRecord(
      uid = cleanTargetUid,
      fullName = fullName.trim(),
      email = normalizedEmail,
      role = UserProfile.ROLE_DEPARTMENT_ADMIN,
      facultyId = facultyId.trim(),
      departmentId = departmentId.trim(),
      isActive = true,
      createdBy = callerUid,
    )
  }

  /**
   * Activates or deactivates a Department Admin account in `/admins/{targetAdminUid}`.
   * Only callable by a verified active Super Admin; never modifies self or any Super Admin record.
   */
  suspend fun setAdministratorActiveStatus(
    targetAdminUid: String,
    isActive: Boolean,
  ): Result<AdminAccountRecord> = runCatching {
    val callerUid = requireActiveSuperAdminCaller()
    val cleanTargetUid = targetAdminUid.trim()
    require(cleanTargetUid.isNotBlank()) { "Target administrator UID is required." }
    require(cleanTargetUid != callerUid) {
      "Super Admin cannot deactivate or modify their own active status."
    }

    val docRef = db.collection(COLLECTION_ADMINS).document(cleanTargetUid)
    try {
      val existingSnap = docRef.get().await()
      val existing =
        existingSnap.toObject(
          AdminAccountRecord::class.java,
          DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
        ) ?: throw IllegalStateException("Administrator record $cleanTargetUid not found.")

      if (existing.role != UserProfile.ROLE_DEPARTMENT_ADMIN) {
        throw SecurityException(
          "Only department_admin records can be activated or deactivated from the Super Admin console."
        )
      }

      docRef
        .update(
          mapOf(
            "isActive" to isActive,
            "updatedAt" to FieldValue.serverTimestamp(),
          )
        )
        .await()

      recordAuditLog(
        actorRole = UserProfile.ROLE_SUPER_ADMIN,
        assignedDepartmentId = "",
        action = if (isActive) "ACTIVATE_ADMIN" else "DEACTIVATE_ADMIN",
        targetCollection = COLLECTION_ADMINS,
        targetDocumentId = cleanTargetUid,
        details = "${if (isActive) "Activated" else "Deactivated"} Department Admin ${existing.email} ($cleanTargetUid)",
      )

      val refreshed = docRef.get().await()
      refreshed.toObject(
        AdminAccountRecord::class.java,
        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
      ) ?: existing.copy(isActive = isActive)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.UPDATE, docRef.path)
      throw e
    }
  }

  /**
   * Updates the assigned faculty and department of a Department Admin in `/admins/{targetAdminUid}`.
   * Only callable by a verified active Super Admin; never modifies self or any Super Admin record.
   */
  suspend fun updateDepartmentAdminAssignment(
    targetAdminUid: String,
    newFacultyId: String,
    newDepartmentId: String,
  ): Result<AdminAccountRecord> = runCatching {
    val callerUid = requireActiveSuperAdminCaller()
    val cleanTargetUid = targetAdminUid.trim()
    val cleanFacultyId = newFacultyId.trim()
    val cleanDepartmentId = newDepartmentId.trim()

    require(cleanTargetUid.isNotBlank()) { "Target administrator UID is required." }
    require(cleanTargetUid != callerUid) {
      "Super Admin cannot reassign their own authorization record."
    }
    require(cleanFacultyId.isNotBlank() && cleanDepartmentId.isNotBlank()) {
      "Both Faculty and Department must be selected."
    }

    val docRef = db.collection(COLLECTION_ADMINS).document(cleanTargetUid)
    try {
      val existingSnap = docRef.get().await()
      val existing =
        existingSnap.toObject(
          AdminAccountRecord::class.java,
          DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
        ) ?: throw IllegalStateException("Administrator record $cleanTargetUid not found.")

      if (existing.role != UserProfile.ROLE_DEPARTMENT_ADMIN) {
        throw SecurityException(
          "Only department_admin records can be reassigned to a department."
        )
      }

      docRef
        .update(
          mapOf(
            "facultyId" to cleanFacultyId,
            "departmentId" to cleanDepartmentId,
            "updatedAt" to FieldValue.serverTimestamp(),
          )
        )
        .await()

      recordAuditLog(
        actorRole = UserProfile.ROLE_SUPER_ADMIN,
        assignedDepartmentId = "",
        action = "UPDATE_ADMIN_ASSIGNMENT",
        targetCollection = COLLECTION_ADMINS,
        targetDocumentId = cleanTargetUid,
        details = "Reassigned Department Admin ${existing.email} ($cleanTargetUid) to department $cleanDepartmentId ($cleanFacultyId)",
      )

      val refreshed = docRef.get().await()
      refreshed.toObject(
        AdminAccountRecord::class.java,
        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
      ) ?: existing.copy(facultyId = cleanFacultyId, departmentId = cleanDepartmentId)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.UPDATE, docRef.path)
      throw e
    }
  }

  /**
   * Creates or updates a Faculty document in `/faculties/{facultyId}` (Super Admin only).
   */
  suspend fun upsertFaculty(
    facultyId: String,
    name: String,
    description: String,
    isActive: Boolean = true,
  ): Result<Faculty> = runCatching {
    requireUserId()
    val cleanId = facultyId.trim()
    val docRef = db.collection(COLLECTION_FACULTIES).document(cleanId)
    val payload =
      mapOf(
        "id" to cleanId,
        "name" to name.trim(),
        "description" to description.trim(),
        "isActive" to isActive,
        "updatedAt" to FieldValue.serverTimestamp(),
      )
    try {
      docRef.set(payload).await()
      recordAuditLog(
        actorRole = UserProfile.ROLE_SUPER_ADMIN,
        assignedDepartmentId = "",
        action = "UPSERT_FACULTY",
        targetCollection = COLLECTION_FACULTIES,
        targetDocumentId = cleanId,
        details = "Saved faculty ${name.trim()} ($cleanId)",
      )
      Faculty(
        id = cleanId,
        name = name.trim(),
        description = description.trim(),
        isActive = isActive,
      )
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.WRITE, docRef.path)
      throw e
    }
  }

  /**
   * Creates or updates a Department document in `/departments/{departmentId}` (Super Admin only).
   */
  suspend fun upsertDepartment(
    departmentId: String,
    name: String,
    facultyId: String,
    description: String,
    isActive: Boolean = true,
  ): Result<Department> = runCatching {
    requireUserId()
    val cleanId = departmentId.trim()
    val docRef = db.collection(COLLECTION_DEPARTMENTS).document(cleanId)
    val payload =
      mapOf(
        "id" to cleanId,
        "name" to name.trim(),
        "facultyId" to facultyId.trim(),
        "description" to description.trim(),
        "isActive" to isActive,
        "updatedAt" to FieldValue.serverTimestamp(),
      )
    try {
      docRef.set(payload).await()
      recordAuditLog(
        actorRole = UserProfile.ROLE_SUPER_ADMIN,
        assignedDepartmentId = "",
        action = "UPSERT_DEPARTMENT",
        targetCollection = COLLECTION_DEPARTMENTS,
        targetDocumentId = cleanId,
        details = "Saved department ${name.trim()} ($cleanId) under $facultyId",
      )
      Department(
        id = cleanId,
        name = name.trim(),
        facultyId = facultyId.trim(),
        description = description.trim(),
        isActive = isActive,
      )
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.WRITE, docRef.path)
      throw e
    }
  }

  /**
   * Creates or updates a Teacher document in `/teachers/{teacherId}`.
   * Permitted for Super Admin (any department) or Department Admin (ONLY their assigned `facultyId` & `departmentId`).
   */
  suspend fun upsertTeacher(
    teacherId: String,
    fullName: String,
    email: String,
    facultyId: String,
    departmentId: String,
    specialization: String,
    isActive: Boolean = true,
    actorRole: String,
    actorAssignedDepartmentId: String = "",
  ): Result<Teacher> = runCatching {
    requireUserId()
    val cleanId = teacherId.trim()
    val cleanFullName = fullName.trim()
    val cleanEmail = email.trim()
    val cleanFacultyId = facultyId.trim()
    val cleanDepartmentId = departmentId.trim()
    val cleanSpecialization = specialization.trim()

    require(cleanId.length in 1..80 && cleanId.matches(Regex("^[a-zA-Z0-9_\\-]+$"))) {
      "Teacher ID must be 1..80 characters using only letters, numbers, '_' or '-'."
    }
    require(cleanFullName.length in 2..120) {
      "Teacher full name must be between 2 and 120 characters."
    }
    require(cleanEmail.length in 5..160 && cleanEmail.contains("@")) {
      "Please enter a valid teacher email address."
    }
    require(cleanFacultyId.isNotBlank()) { "Faculty ID is required." }
    require(cleanDepartmentId.isNotBlank()) { "Department ID is required." }
    require(cleanSpecialization.length in 2..160) {
      "Specialization must be between 2 and 160 characters."
    }

    val docRef = db.collection(COLLECTION_TEACHERS).document(cleanId)
    val payload =
      mapOf(
        "id" to cleanId,
        "fullName" to cleanFullName,
        "email" to cleanEmail,
        "profileImage" to "",
        "facultyId" to cleanFacultyId,
        "departmentId" to cleanDepartmentId,
        "specialization" to cleanSpecialization,
        "isActive" to isActive,
      )
    try {
      docRef.set(payload).await()
      recordAuditLog(
        actorRole = actorRole,
        assignedDepartmentId = actorAssignedDepartmentId.trim(),
        action = "UPSERT_TEACHER",
        targetCollection = COLLECTION_TEACHERS,
        targetDocumentId = cleanId,
        details = "Saved teacher $cleanFullName ($cleanId) in $cleanDepartmentId",
      )
      Teacher(
        id = cleanId,
        fullName = cleanFullName,
        email = cleanEmail,
        profileImage = "",
        facultyId = cleanFacultyId,
        departmentId = cleanDepartmentId,
        specialization = cleanSpecialization,
        isActive = isActive,
      )
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.WRITE, docRef.path)
      throw e
    }
  }

  /**
   * Creates or updates a Course document in `/courses/{courseId}`.
   * Permitted for Super Admin (any department) or Department Admin (ONLY their assigned `departmentId`,
   * with a teacher belonging to the same department, valid `yearOfStudy` 1..6, and `semester` Semester 1/2).
   */
  suspend fun upsertCourse(
    courseId: String,
    courseCode: String,
    courseName: String,
    teacherId: String,
    departmentId: String,
    semesterId: String,
    academicYear: String,
    isActive: Boolean = true,
    actorRole: String,
    actorAssignedDepartmentId: String = "",
    yearOfStudy: Int? = null,
    semester: String = "",
  ): Result<Course> = runCatching {
    val callerUid = requireUserId()
    val cleanId = courseId.trim()
    val cleanCode = courseCode.trim().uppercase()
    val cleanName = courseName.trim()
    val cleanTeacherId = teacherId.trim()
    val cleanDeptId = departmentId.trim()
    val cleanSemesterId = semesterId.trim()
    val cleanAcademicYear = academicYear.trim()
    val canonicalSemester =
      if (semester.isNotBlank()) {
        com.example.data.model.CourseAssignmentOptions.normalizeSemesterLabel(semester)
      } else {
        ""
      }

    require(cleanId.isNotBlank()) { "Course ID is required." }
    require(cleanCode.length in 2..40) { "Course code must be between 2 and 40 characters." }
    require(cleanName.length in 2..160) { "Course name must be between 2 and 160 characters." }
    require(cleanTeacherId.isNotBlank()) { "Assigned teacher is required." }
    require(cleanDeptId.isNotBlank()) { "Department is required." }
    require(cleanSemesterId.isNotBlank()) { "Semester ID is required." }
    require(cleanAcademicYear.length in 4..30) { "Academic year must be between 4 and 30 characters." }

    if (actorRole == UserProfile.ROLE_DEPARTMENT_ADMIN) {
      val adminSnap = db.collection(COLLECTION_ADMINS).document(callerUid).get().await()
      val adminRecord =
        if (adminSnap.exists()) {
          adminSnap.toObject(
            AdminAccountRecord::class.java,
            DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
          )
        } else {
          null
        }
      if (adminRecord == null || !adminRecord.isDepartmentAdmin) {
        throw SecurityException(
          "Access denied: Only an active Department Admin can manage department course assignments."
        )
      }
      val assignedDeptId = adminRecord.departmentId.orEmpty().trim()
      val cleanActorDeptId = actorAssignedDepartmentId.trim()
      if (cleanDeptId != assignedDeptId ||
        (cleanActorDeptId.isNotBlank() && cleanActorDeptId != assignedDeptId)
      ) {
        throw SecurityException(
          "Access denied: Department Admin ($assignedDeptId) cannot manage courses for department '$cleanDeptId'."
        )
      }
      require(yearOfStudy != null && yearOfStudy in 1..6) {
        "Academic year of study must be selected (1st Year to 6th Year)."
      }
      require(canonicalSemester in com.example.data.model.CourseAssignmentOptions.SEMESTER_OPTIONS) {
        "Semester must be either 'Semester 1' or 'Semester 2'."
      }

      // Verify existing course (if editing) belongs to this Department Admin's department
      val existingCourseSnap = db.collection(COLLECTION_COURSES).document(cleanId).get().await()
      val existingTeacherId =
        if (existingCourseSnap.exists()) {
          val existingDeptId = existingCourseSnap.getString("departmentId").orEmpty().trim()
          if (existingDeptId != assignedDeptId) {
            throw SecurityException(
              "Access denied: Cannot modify course '$cleanId' belonging to department '$existingDeptId'."
            )
          }
          existingCourseSnap.getString("teacherId").orEmpty().trim()
        } else {
          ""
        }

      // Verify assigned teacher exists, belongs to this Department Admin's department,
      // and is active when creating a new course or reassigning to a different teacher.
      val teacherSnap = db.collection(COLLECTION_TEACHERS).document(cleanTeacherId).get().await()
      if (!teacherSnap.exists()) {
        throw IllegalArgumentException(
          "Selected teacher '$cleanTeacherId' does not exist in Firestore."
        )
      }
      val teacherDeptId = teacherSnap.getString("departmentId").orEmpty().trim()
      if (teacherDeptId != assignedDeptId) {
        throw SecurityException(
          "Access denied: Teacher '$cleanTeacherId' belongs to department '$teacherDeptId', not '$assignedDeptId'."
        )
      }
      val isKeepingExistingTeacher = existingCourseSnap.exists() && existingTeacherId == cleanTeacherId
      if (!isKeepingExistingTeacher && teacherSnap.getBoolean("isActive") != true) {
        throw IllegalArgumentException(
          "Selected teacher '$cleanTeacherId' is inactive and cannot be assigned to a course."
        )
      }
    } else {
      if (yearOfStudy != null) {
        require(yearOfStudy in 1..6) { "Year of study must be between 1 and 6." }
      }
      if (canonicalSemester.isNotBlank()) {
        require(canonicalSemester in com.example.data.model.CourseAssignmentOptions.SEMESTER_OPTIONS) {
          "Semester must be either 'Semester 1' or 'Semester 2'."
        }
      }
    }

    val docRef = db.collection(COLLECTION_COURSES).document(cleanId)
    val payload =
      mutableMapOf<String, Any>(
        "id" to cleanId,
        "courseCode" to cleanCode,
        "courseName" to cleanName,
        "teacherId" to cleanTeacherId,
        "departmentId" to cleanDeptId,
        "semesterId" to cleanSemesterId,
        "academicYear" to cleanAcademicYear,
        "isActive" to isActive,
      )
    if (yearOfStudy != null) {
      payload["yearOfStudy"] = yearOfStudy
    }
    if (canonicalSemester.isNotBlank()) {
      payload["semester"] = canonicalSemester
    }

    try {
      docRef.set(payload).await()
      val yearDetail =
        yearOfStudy?.let { " • ${com.example.data.model.CourseAssignmentOptions.formatYearLabel(it)}" }.orEmpty()
      val semDetail = canonicalSemester.takeIf { it.isNotBlank() }?.let { " • $it" }.orEmpty()
      recordAuditLog(
        actorRole = actorRole,
        assignedDepartmentId = actorAssignedDepartmentId,
        action = "UPSERT_COURSE",
        targetCollection = COLLECTION_COURSES,
        targetDocumentId = cleanId,
        details = "Saved course $cleanCode ($cleanId) in $cleanDeptId • teacher=$cleanTeacherId$yearDetail$semDetail • active=$isActive",
      )
      Course(
        id = cleanId,
        courseCode = cleanCode,
        courseName = cleanName,
        teacherId = cleanTeacherId,
        departmentId = cleanDeptId,
        semesterId = cleanSemesterId,
        academicYear = cleanAcademicYear,
        yearOfStudy = yearOfStudy,
        semester = canonicalSemester,
        isActive = isActive,
      )
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.WRITE, docRef.path)
      throw e
    }
  }

  /**
   * Activates or deactivates an existing course assignment strictly within the Department Admin's own department.
   */
  suspend fun setDepartmentCourseActiveStatus(
    courseId: String,
    isActive: Boolean,
    adminRecord: AdminAccountRecord,
  ): Result<Course> = runCatching {
    val callerUid = requireUserId()
    val cleanCourseId = courseId.trim()
    require(cleanCourseId.isNotBlank()) { "Course ID is required." }

    val adminSnap = db.collection(COLLECTION_ADMINS).document(callerUid).get().await()
    val trustedAdmin =
      if (adminSnap.exists()) {
        adminSnap.toObject(
          AdminAccountRecord::class.java,
          DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
        )
      } else {
        null
      }
    if (trustedAdmin == null || !trustedAdmin.isDepartmentAdmin) {
      throw SecurityException(
        "Access denied: Only an active Department Admin can update course assignment status."
      )
    }
    val assignedDeptId = trustedAdmin.departmentId.orEmpty().trim()
    if (adminRecord.departmentId.orEmpty().trim() != assignedDeptId) {
      throw SecurityException(
        "Access denied: Department mismatch for course assignment status update."
      )
    }

    val docRef = db.collection(COLLECTION_COURSES).document(cleanCourseId)
    val snap =
      try {
        docRef.get().await()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        handleFirestoreError(e, OperationType.GET, docRef.path)
        throw e
      }
    if (!snap.exists()) {
      throw IllegalArgumentException("Course assignment '$cleanCourseId' was not found.")
    }
    val existing =
      snap.toCourseWithDocId()
        ?: throw IllegalStateException("Unable to read course assignment '$cleanCourseId'.")
    if (existing.departmentId != assignedDeptId) {
      throw SecurityException(
        "Access denied: Department Admin ($assignedDeptId) cannot modify course '${existing.courseCode}' belonging to '${existing.departmentId}'."
      )
    }

    try {
      docRef.update("isActive", isActive).await()
      recordAuditLog(
        actorRole = UserProfile.ROLE_DEPARTMENT_ADMIN,
        assignedDepartmentId = assignedDeptId,
        action = if (isActive) "ACTIVATE_COURSE_ASSIGNMENT" else "DEACTIVATE_COURSE_ASSIGNMENT",
        targetCollection = COLLECTION_COURSES,
        targetDocumentId = cleanCourseId,
        details = "${if (isActive) "Activated" else "Deactivated"} course assignment ${existing.courseCode} ($cleanCourseId) in $assignedDeptId",
      )
      existing.copy(isActive = isActive)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.UPDATE, docRef.path)
      throw e
    }
  }

  /**
   * Creates or updates an academic semester record in `/semesters/{semesterId}`.
   * Requires Super Admin privileges.
   */
  suspend fun upsertSemester(
    semesterId: String,
    name: String,
    academicYear: String,
    isActive: Boolean = true,
    isEvaluationOpen: Boolean = true,
  ): Result<Semester> = runCatching {
    requireUserId()
    val cleanId = semesterId.trim()
    require(cleanId.isNotBlank()) { "Semester ID is required." }
    require(name.trim().length >= 2) { "Semester name must be at least 2 characters." }
    require(academicYear.trim().length >= 4) { "Academic year must be at least 4 characters (e.g., 2026/27)." }

    val docRef = db.collection(COLLECTION_SEMESTERS).document(cleanId)
    val payload =
      mapOf(
        "id" to cleanId,
        "name" to name.trim(),
        "academicYear" to academicYear.trim(),
        "isActive" to isActive,
        "isEvaluationOpen" to isEvaluationOpen,
      )
    try {
      docRef.set(payload).await()
      recordAuditLog(
        actorRole = UserProfile.ROLE_SUPER_ADMIN,
        assignedDepartmentId = "",
        action = "UPSERT_SEMESTER",
        targetCollection = COLLECTION_SEMESTERS,
        targetDocumentId = cleanId,
        details = "Saved semester ${name.trim()} (${academicYear.trim()}, open=$isEvaluationOpen)",
      )
      Semester(
        id = cleanId,
        name = name.trim(),
        academicYear = academicYear.trim(),
        isActive = isActive,
        isEvaluationOpen = isEvaluationOpen,
      )
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.WRITE, docRef.path)
      throw e
    }
  }

  /**
   * Approves or rejects a student's academic registration in `/users/{studentUid}`.
   * - Super Admin can review any student across all departments.
   * - Department Admin can review ONLY students assigned to their own `departmentId`.
   * - Writes only `registrationStatus`, `rejectionReason`, and `updatedAt`, and logs an audit record.
   */
  suspend fun reviewStudentAcademicRegistration(
    studentUid: String,
    approve: Boolean,
    rejectionReason: String = "",
    adminRecord: AdminAccountRecord,
  ): Result<UserProfile> = runCatching {
    requireUserId()
    if (!adminRecord.isActive || (!adminRecord.isSuperAdmin && !adminRecord.isDepartmentAdmin)) {
      throw SecurityException("Only active authorized administrators can review student registrations.")
    }

    val cleanStudentUid = studentUid.trim()
    require(cleanStudentUid.isNotBlank()) { "Student UID is required." }

    val docRef = db.collection(COLLECTION_USERS).document(cleanStudentUid)
    val snapshot =
      try {
        docRef.get().await()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        handleFirestoreError(e, OperationType.GET, docRef.path)
        throw e
      }

    val existing =
      snapshot.toObject(
        UserProfile::class.java,
        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
      ) ?: throw IllegalStateException("Student profile /users/$cleanStudentUid not found.")

    if (existing.role != UserProfile.ROLE_STUDENT) {
      throw SecurityException("Only student academic registrations can be approved or rejected.")
    }

    if (adminRecord.isDepartmentAdmin) {
      val assignedDept = adminRecord.departmentId.orEmpty()
      if (assignedDept.isBlank() || existing.departmentId != assignedDept) {
        throw SecurityException(
          "Department Admin ($assignedDept) can only review students in their assigned department."
        )
      }
    }

    val newStatus = if (approve) UserProfile.STATUS_APPROVED else UserProfile.STATUS_REJECTED
    val cleanReason =
      if (approve) {
        ""
      } else {
        rejectionReason.trim().take(500).ifBlank {
          "Please verify and resubmit your Student ID, Faculty, Department, Academic Year, and Semester."
        }
      }

    val updates =
      mapOf<String, Any>(
        "registrationStatus" to newStatus,
        "rejectionReason" to cleanReason,
        "updatedAt" to FieldValue.serverTimestamp(),
      )

    try {
      docRef.update(updates).await()
      val actorRole =
        if (adminRecord.isDepartmentAdmin) UserProfile.ROLE_DEPARTMENT_ADMIN
        else UserProfile.ROLE_SUPER_ADMIN
      val assignedDeptForLog =
        if (adminRecord.isDepartmentAdmin) adminRecord.departmentId.orEmpty() else ""
      recordAuditLog(
        actorRole = actorRole,
        assignedDepartmentId = assignedDeptForLog,
        action = if (approve) "APPROVE_STUDENT_REGISTRATION" else "REJECT_STUDENT_REGISTRATION",
        targetCollection = COLLECTION_USERS,
        targetDocumentId = cleanStudentUid,
        details =
          if (approve) {
            "Approved student ${existing.studentId} (${existing.email}) in ${existing.departmentId}"
          } else {
            "Rejected student ${existing.studentId} (${existing.email}) in ${existing.departmentId}: $cleanReason"
          },
      )
      val refreshed = docRef.get().await()
      refreshed.toObject(
        UserProfile::class.java,
        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
      ) ?: existing.copy(
        registrationStatus = newStatus,
        rejectionReason = cleanReason,
      )
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.UPDATE, docRef.path)
      throw e
    }
  }

  /**
   * Safely deletes an empty faculty document from `/faculties/{facultyId}`.
   * Super Admin only. Never cascade-deletes related academic or evaluation records.
   */
  suspend fun deleteFaculty(
    facultyId: String,
    reason: String = "",
  ): Result<Faculty> = runCatching {
    requireActiveSuperAdminCaller()
    val cleanId = facultyId.trim()
    require(cleanId.isNotBlank()) { "Faculty ID is required." }

    val docRef = db.collection(COLLECTION_FACULTIES).document(cleanId)
    val existing =
      try {
        docRef.get().await().toFacultyWithDocId()
          ?: throw IllegalStateException("Faculty record '$cleanId' not found.")
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        handleFirestoreError(e, OperationType.GET, docRef.path)
        throw e
      }

    val blockers = mutableListOf<String>()
    val dependencyChecks =
      listOf(
        COLLECTION_DEPARTMENTS to "departments",
        COLLECTION_USERS to "students/users",
        COLLECTION_TEACHERS to "teachers",
        COLLECTION_ADMINS to "administrators",
        COLLECTION_EVALUATIONS to "evaluations",
      )
    for ((collection, label) in dependencyChecks) {
      val hasAny =
        try {
          !db.collection(collection)
            .whereEqualTo("facultyId", cleanId)
            .limit(1)
            .get()
            .await()
            .isEmpty
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          handleFirestoreError(e, OperationType.LIST, "$collection?facultyId=$cleanId")
          throw e
        }
      if (hasAny) {
        blockers.add(label)
      }
    }

    if (blockers.isNotEmpty()) {
      throw IllegalStateException(
        "Cannot delete faculty '${existing.name}' ($cleanId) because related records exist in: ${blockers.joinToString(", ")}. Remove or reassign those records first."
      )
    }

    try {
      docRef.delete().await()
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.DELETE, docRef.path)
      throw e
    }

    val cleanReason = reason.trim().take(250)
    val auditDetails =
      buildString {
        append("Deleted empty faculty '${existing.name}' ($cleanId)")
        if (cleanReason.isNotBlank()) append(". Reason: $cleanReason")
      }
    recordAuditLog(
      actorRole = UserProfile.ROLE_SUPER_ADMIN,
      assignedDepartmentId = "",
      action = ACTION_DELETE_FACULTY,
      targetCollection = COLLECTION_FACULTIES,
      targetDocumentId = cleanId,
      details = auditDetails,
    ).onFailure { err ->
      Log.w(TAG_ADMIN_PROVISION, "Audit log write failed after faculty delete: ${err.message}", err)
    }

    existing
  }

  /**
   * Safely deletes an empty department document from `/departments/{departmentId}`.
   * Super Admin only. Never cascade-deletes related academic or evaluation records.
   */
  suspend fun deleteDepartment(
    departmentId: String,
    reason: String = "",
  ): Result<Department> = runCatching {
    requireActiveSuperAdminCaller()
    val cleanId = departmentId.trim()
    require(cleanId.isNotBlank()) { "Department ID is required." }

    val docRef = db.collection(COLLECTION_DEPARTMENTS).document(cleanId)
    val existing =
      try {
        docRef.get().await().toDepartmentWithDocId()
          ?: throw IllegalStateException("Department record '$cleanId' not found.")
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        handleFirestoreError(e, OperationType.GET, docRef.path)
        throw e
      }

    val blockers = mutableListOf<String>()
    val dependencyChecks =
      listOf(
        COLLECTION_USERS to "students/users",
        COLLECTION_TEACHERS to "teachers",
        COLLECTION_COURSES to "courses",
        COLLECTION_ADMINS to "administrators",
        COLLECTION_EVALUATIONS to "evaluations",
      )
    for ((collection, label) in dependencyChecks) {
      val hasAny =
        try {
          !db.collection(collection)
            .whereEqualTo("departmentId", cleanId)
            .limit(1)
            .get()
            .await()
            .isEmpty
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          handleFirestoreError(e, OperationType.LIST, "$collection?departmentId=$cleanId")
          throw e
        }
      if (hasAny) {
        blockers.add(label)
      }
    }

    if (blockers.isNotEmpty()) {
      throw IllegalStateException(
        "Cannot delete department '${existing.name}' ($cleanId) because related records exist in: ${blockers.joinToString(", ")}. Remove or reassign those records first."
      )
    }

    try {
      docRef.delete().await()
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.DELETE, docRef.path)
      throw e
    }

    val cleanReason = reason.trim().take(250)
    val auditDetails =
      buildString {
        append("Deleted empty department '${existing.name}' ($cleanId, faculty=${existing.facultyId})")
        if (cleanReason.isNotBlank()) append(". Reason: $cleanReason")
      }
    recordAuditLog(
      actorRole = UserProfile.ROLE_SUPER_ADMIN,
      assignedDepartmentId = "",
      action = ACTION_DELETE_DEPARTMENT,
      targetCollection = COLLECTION_DEPARTMENTS,
      targetDocumentId = cleanId,
      details = auditDetails,
    ).onFailure { err ->
      Log.w(TAG_ADMIN_PROVISION, "Audit log write failed after department delete: ${err.message}", err)
    }

    existing
  }

  /**
   * Deletes a Department Admin authorization record from `/admins/{targetAdminUid}`.
   * Super Admin only; blocks self-deletion and protects all Super Admin records (including the last active Super Admin).
   * Note: Without Cloud Functions / Admin SDK, the Firebase Authentication user credential is not deleted client-side,
   * but removing `/admins/{targetAdminUid}` immediately revokes all Firestore admin access and blocks admin login.
   */
  suspend fun deleteDepartmentAdmin(
    targetAdminUid: String,
    reason: String = "",
  ): Result<AdminAccountRecord> = runCatching {
    val callerUid = requireActiveSuperAdminCaller()
    val cleanTargetUid = targetAdminUid.trim()
    require(cleanTargetUid.isNotBlank()) { "Target administrator UID is required." }
    if (cleanTargetUid == callerUid) {
      throw SecurityException("Super Admin cannot delete their own administrator account.")
    }

    val docRef = db.collection(COLLECTION_ADMINS).document(cleanTargetUid)
    val existing =
      try {
        docRef.get().await().toObject(
          AdminAccountRecord::class.java,
          DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
        ) ?: throw IllegalStateException("Administrator record '$cleanTargetUid' not found.")
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        handleFirestoreError(e, OperationType.GET, docRef.path)
        throw e
      }

    if (existing.role != UserProfile.ROLE_DEPARTMENT_ADMIN) {
      throw SecurityException(
        "Only department_admin accounts can be deleted from the app. Super Admin accounts are protected so the last active Super Admin cannot be removed."
      )
    }

    try {
      docRef.delete().await()
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.DELETE, docRef.path)
      throw e
    }

    val cleanReason = reason.trim().take(250)
    val auditDetails =
      buildString {
        append("Deleted Department Admin '${existing.fullName}' (${existing.email}, uid=$cleanTargetUid, dept=${existing.departmentId})")
        if (cleanReason.isNotBlank()) append(". Reason: $cleanReason")
        append(". Firebase Auth credential requires Console/Admin SDK removal.")
      }
    recordAuditLog(
      actorRole = UserProfile.ROLE_SUPER_ADMIN,
      assignedDepartmentId = "",
      action = ACTION_DELETE_DEPARTMENT_ADMIN,
      targetCollection = COLLECTION_ADMINS,
      targetDocumentId = cleanTargetUid,
      details = auditDetails,
    ).onFailure { err ->
      Log.w(TAG_ADMIN_PROVISION, "Audit log write failed after admin delete: ${err.message}", err)
    }

    existing
  }

  /**
   * Safely deletes or archives a student profile in `/users/{studentUid}`.
   * - Super Admin: any eligible student across departments.
   * - Department Admin: ONLY students assigned to their own `departmentId`.
   * - If the student has submitted evaluations, archives the profile (`isActive = false`) so evaluation history remains intact.
   * - If no evaluations exist, permanently deletes `/users/{studentUid}`.
   * - Note: Without Cloud Functions / Admin SDK, Firebase Auth credentials are not deleted client-side.
   */
  suspend fun deleteOrArchiveStudent(
    studentUid: String,
    adminRecord: AdminAccountRecord,
    reason: String = "",
  ): Result<StudentDeleteOutcome> = runCatching {
    requireUserId()
    if (!adminRecord.isActive || (!adminRecord.isSuperAdmin && !adminRecord.isDepartmentAdmin)) {
      throw SecurityException("Only active authorized administrators can delete or archive student records.")
    }

    val cleanStudentUid = studentUid.trim()
    require(cleanStudentUid.isNotBlank()) { "Student UID is required." }

    val docRef = db.collection(COLLECTION_USERS).document(cleanStudentUid)
    val existing =
      try {
        docRef.get().await().toObject(
          UserProfile::class.java,
          DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
        ) ?: throw IllegalStateException("Student profile /users/$cleanStudentUid not found.")
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        handleFirestoreError(e, OperationType.GET, docRef.path)
        throw e
      }

    if (existing.role != UserProfile.ROLE_STUDENT) {
      throw SecurityException("Only student records can be deleted or archived via student management.")
    }

    val assignedDept = adminRecord.departmentId?.trim().orEmpty()
    if (adminRecord.isDepartmentAdmin) {
      if (assignedDept.isBlank() || existing.departmentId != assignedDept) {
        throw SecurityException(
          "Department Admin ($assignedDept) can only delete or archive students in their assigned department."
        )
      }
    }

    val hasEvaluations =
      try {
        val evalQuery =
          if (adminRecord.isDepartmentAdmin) {
            db.collection(COLLECTION_EVALUATIONS)
              .whereEqualTo("departmentId", assignedDept)
              .whereEqualTo("studentId", cleanStudentUid)
              .limit(1)
          } else {
            db.collection(COLLECTION_EVALUATIONS)
              .whereEqualTo("studentId", cleanStudentUid)
              .limit(1)
          }
        !evalQuery.get().await().isEmpty
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        handleFirestoreError(e, OperationType.LIST, "$COLLECTION_EVALUATIONS?studentId=$cleanStudentUid")
        throw e
      }

    val actorRole =
      if (adminRecord.isDepartmentAdmin) UserProfile.ROLE_DEPARTMENT_ADMIN
      else UserProfile.ROLE_SUPER_ADMIN
    val assignedDeptForLog = if (adminRecord.isDepartmentAdmin) assignedDept else ""
    val cleanReason = reason.trim().take(250)

    if (hasEvaluations) {
      if (!existing.isActive) {
        throw IllegalStateException(
          "Student '${existing.fullName}' (${existing.studentId}) is already archived to preserve evaluation history."
        )
      }
      try {
        docRef.update(
          mapOf(
            "isActive" to false,
            "updatedAt" to FieldValue.serverTimestamp(),
          )
        ).await()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        handleFirestoreError(e, OperationType.UPDATE, docRef.path)
        throw e
      }

      val auditDetails =
        buildString {
          append("Archived student ${existing.studentId} (${existing.fullName}, ${existing.email}, dept=${existing.departmentId}) to preserve evaluation history")
          if (cleanReason.isNotBlank()) append(". Reason: $cleanReason")
        }
      recordAuditLog(
        actorRole = actorRole,
        assignedDepartmentId = assignedDeptForLog,
        action = ACTION_ARCHIVE_STUDENT,
        targetCollection = COLLECTION_USERS,
        targetDocumentId = cleanStudentUid,
        details = auditDetails,
      ).onFailure { err ->
        Log.w(TAG_ADMIN_PROVISION, "Audit log write failed after student archive: ${err.message}", err)
      }

      StudentDeleteOutcome.Archived(existing.copy(isActive = false))
    } else {
      try {
        docRef.delete().await()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        handleFirestoreError(e, OperationType.DELETE, docRef.path)
        throw e
      }

      val auditDetails =
        buildString {
          append("Deleted student profile ${existing.studentId} (${existing.fullName}, ${existing.email}, dept=${existing.departmentId}); no evaluations existed")
          if (cleanReason.isNotBlank()) append(". Reason: $cleanReason")
          append(". Firebase Auth credential requires Console/Admin SDK removal.")
        }
      recordAuditLog(
        actorRole = actorRole,
        assignedDepartmentId = assignedDeptForLog,
        action = ACTION_DELETE_STUDENT,
        targetCollection = COLLECTION_USERS,
        targetDocumentId = cleanStudentUid,
        details = auditDetails,
      ).onFailure { err ->
        Log.w(TAG_ADMIN_PROVISION, "Audit log write failed after student delete: ${err.message}", err)
      }

      StudentDeleteOutcome.Deleted(existing)
    }
  }

  /**
   * Safely deletes or archives a teacher record in `/teachers/{teacherId}`.
   * - Super Admin: any teacher across departments.
   * - Department Admin: ONLY teachers assigned to their own `departmentId`.
   * - Checks assigned courses and existing evaluations; if any exist, safely archives (`isActive = false`)
   *   instead of permanently deleting so academic references and evaluation history remain intact.
   * - Archived or deleted teachers are blocked from receiving new evaluations by Firestore Security Rules.
   */
  suspend fun deleteOrArchiveTeacher(
    teacherId: String,
    adminRecord: AdminAccountRecord,
    reason: String = "",
  ): Result<TeacherDeleteOutcome> = runCatching {
    requireUserId()
    if (!adminRecord.isActive || (!adminRecord.isSuperAdmin && !adminRecord.isDepartmentAdmin)) {
      throw SecurityException("Only active authorized administrators can delete or archive teachers.")
    }

    val cleanTeacherId = teacherId.trim()
    require(cleanTeacherId.isNotBlank()) { "Teacher ID is required." }

    val docRef = db.collection(COLLECTION_TEACHERS).document(cleanTeacherId)
    val existing =
      try {
        docRef.get().await().toTeacherWithDocId()
          ?: throw IllegalStateException("Teacher record '$cleanTeacherId' not found.")
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        handleFirestoreError(e, OperationType.GET, docRef.path)
        throw e
      }

    val assignedDept = adminRecord.departmentId?.trim().orEmpty()
    if (adminRecord.isDepartmentAdmin) {
      if (assignedDept.isBlank() || existing.departmentId != assignedDept) {
        throw SecurityException(
          "Department Admin ($assignedDept) can only delete or archive teachers in their assigned department."
        )
      }
    }

    val blockers = mutableListOf<String>()
    val hasCourses =
      try {
        val courseQuery =
          if (adminRecord.isDepartmentAdmin) {
            db.collection(COLLECTION_COURSES)
              .whereEqualTo("departmentId", assignedDept)
              .whereEqualTo("teacherId", cleanTeacherId)
              .limit(1)
          } else {
            db.collection(COLLECTION_COURSES)
              .whereEqualTo("teacherId", cleanTeacherId)
              .limit(1)
          }
        !courseQuery.get().await().isEmpty
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        handleFirestoreError(e, OperationType.LIST, "$COLLECTION_COURSES?teacherId=$cleanTeacherId")
        throw e
      }
    if (hasCourses) blockers.add("assigned courses")

    val hasEvaluations =
      try {
        val evalQuery =
          if (adminRecord.isDepartmentAdmin) {
            db.collection(COLLECTION_EVALUATIONS)
              .whereEqualTo("departmentId", assignedDept)
              .whereEqualTo("teacherId", cleanTeacherId)
              .limit(1)
          } else {
            db.collection(COLLECTION_EVALUATIONS)
              .whereEqualTo("teacherId", cleanTeacherId)
              .limit(1)
          }
        !evalQuery.get().await().isEmpty
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        handleFirestoreError(e, OperationType.LIST, "$COLLECTION_EVALUATIONS?teacherId=$cleanTeacherId")
        throw e
      }
    if (hasEvaluations) blockers.add("existing evaluations")

    val actorRole =
      if (adminRecord.isDepartmentAdmin) UserProfile.ROLE_DEPARTMENT_ADMIN
      else UserProfile.ROLE_SUPER_ADMIN
    val assignedDeptForLog = if (adminRecord.isDepartmentAdmin) assignedDept else ""
    val cleanReason = reason.trim().take(250)

    if (blockers.isNotEmpty()) {
      val refSummary = blockers.joinToString(" and ")
      if (!existing.isActive) {
        throw IllegalStateException(
          "Teacher '${existing.fullName}' ($cleanTeacherId) is already archived and cannot be permanently deleted because of $refSummary."
        )
      }
      try {
        docRef.update(mapOf("isActive" to false)).await()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        handleFirestoreError(e, OperationType.UPDATE, docRef.path)
        throw e
      }

      val auditDetails =
        buildString {
          append("Archived teacher '${existing.fullName}' ($cleanTeacherId, dept=${existing.departmentId}) to preserve $refSummary")
          if (cleanReason.isNotBlank()) append(". Reason: $cleanReason")
        }
      recordAuditLog(
        actorRole = actorRole,
        assignedDepartmentId = assignedDeptForLog,
        action = ACTION_ARCHIVE_TEACHER,
        targetCollection = COLLECTION_TEACHERS,
        targetDocumentId = cleanTeacherId,
        details = auditDetails,
      ).onFailure { err ->
        Log.w(TAG_ADMIN_PROVISION, "Audit log write failed after teacher archive: ${err.message}", err)
      }

      TeacherDeleteOutcome.Archived(existing.copy(isActive = false), refSummary)
    } else {
      try {
        docRef.delete().await()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        handleFirestoreError(e, OperationType.DELETE, docRef.path)
        throw e
      }

      val auditDetails =
        buildString {
          append("Deleted teacher '${existing.fullName}' ($cleanTeacherId, dept=${existing.departmentId}); no assigned courses or evaluations existed")
          if (cleanReason.isNotBlank()) append(". Reason: $cleanReason")
        }
      recordAuditLog(
        actorRole = actorRole,
        assignedDepartmentId = assignedDeptForLog,
        action = ACTION_DELETE_TEACHER,
        targetCollection = COLLECTION_TEACHERS,
        targetDocumentId = cleanTeacherId,
        details = auditDetails,
      ).onFailure { err ->
        Log.w(TAG_ADMIN_PROVISION, "Audit log write failed after teacher delete: ${err.message}", err)
      }

      TeacherDeleteOutcome.Deleted(existing)
    }
  }

  /**
   * Safely deletes or archives a course record in `/courses/{courseId}`.
   * - Super Admin: any course across departments.
   * - Department Admin: ONLY courses assigned to their own `departmentId`.
   * - Checks existing evaluations; if any exist, safely archives (`isActive = false`) instead of deleting
   *   so evaluation history and reports remain intact.
   * - Archived or deleted courses are blocked from receiving new evaluations by Firestore Security Rules.
   */
  suspend fun deleteOrArchiveCourse(
    courseId: String,
    adminRecord: AdminAccountRecord,
    reason: String = "",
  ): Result<CourseDeleteOutcome> = runCatching {
    requireUserId()
    if (!adminRecord.isActive || (!adminRecord.isSuperAdmin && !adminRecord.isDepartmentAdmin)) {
      throw SecurityException("Only active authorized administrators can delete or archive courses.")
    }

    val cleanCourseId = courseId.trim()
    require(cleanCourseId.isNotBlank()) { "Course ID is required." }

    val docRef = db.collection(COLLECTION_COURSES).document(cleanCourseId)
    val existing =
      try {
        docRef.get().await().toCourseWithDocId()
          ?: throw IllegalStateException("Course record '$cleanCourseId' not found.")
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        handleFirestoreError(e, OperationType.GET, docRef.path)
        throw e
      }

    val assignedDept = adminRecord.departmentId?.trim().orEmpty()
    if (adminRecord.isDepartmentAdmin) {
      if (assignedDept.isBlank() || existing.departmentId != assignedDept) {
        throw SecurityException(
          "Department Admin ($assignedDept) can only delete or archive courses in their assigned department."
        )
      }
    }

    val hasEvaluations =
      try {
        val evalQuery =
          if (adminRecord.isDepartmentAdmin) {
            db.collection(COLLECTION_EVALUATIONS)
              .whereEqualTo("departmentId", assignedDept)
              .whereEqualTo("courseId", cleanCourseId)
              .limit(1)
          } else {
            db.collection(COLLECTION_EVALUATIONS)
              .whereEqualTo("courseId", cleanCourseId)
              .limit(1)
          }
        !evalQuery.get().await().isEmpty
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        handleFirestoreError(e, OperationType.LIST, "$COLLECTION_EVALUATIONS?courseId=$cleanCourseId")
        throw e
      }

    val actorRole =
      if (adminRecord.isDepartmentAdmin) UserProfile.ROLE_DEPARTMENT_ADMIN
      else UserProfile.ROLE_SUPER_ADMIN
    val assignedDeptForLog = if (adminRecord.isDepartmentAdmin) assignedDept else ""
    val cleanReason = reason.trim().take(250)

    if (hasEvaluations) {
      val refSummary = "existing evaluations"
      if (!existing.isActive) {
        throw IllegalStateException(
          "Course '${existing.courseCode} — ${existing.courseName}' ($cleanCourseId) is already archived and cannot be permanently deleted because of $refSummary."
        )
      }
      try {
        docRef.update(mapOf("isActive" to false)).await()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        handleFirestoreError(e, OperationType.UPDATE, docRef.path)
        throw e
      }

      val auditDetails =
        buildString {
          append("Archived course '${existing.courseCode} — ${existing.courseName}' ($cleanCourseId, dept=${existing.departmentId}, teacher=${existing.teacherId}) to preserve $refSummary")
          if (cleanReason.isNotBlank()) append(". Reason: $cleanReason")
        }
      recordAuditLog(
        actorRole = actorRole,
        assignedDepartmentId = assignedDeptForLog,
        action = ACTION_ARCHIVE_COURSE,
        targetCollection = COLLECTION_COURSES,
        targetDocumentId = cleanCourseId,
        details = auditDetails,
      ).onFailure { err ->
        Log.w(TAG_ADMIN_PROVISION, "Audit log write failed after course archive: ${err.message}", err)
      }

      CourseDeleteOutcome.Archived(existing.copy(isActive = false), refSummary)
    } else {
      try {
        docRef.delete().await()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        handleFirestoreError(e, OperationType.DELETE, docRef.path)
        throw e
      }

      val auditDetails =
        buildString {
          append("Deleted course '${existing.courseCode} — ${existing.courseName}' ($cleanCourseId, dept=${existing.departmentId}, teacher=${existing.teacherId}); no evaluations existed")
          if (cleanReason.isNotBlank()) append(". Reason: $cleanReason")
        }
      recordAuditLog(
        actorRole = actorRole,
        assignedDepartmentId = assignedDeptForLog,
        action = ACTION_DELETE_COURSE,
        targetCollection = COLLECTION_COURSES,
        targetDocumentId = cleanCourseId,
        details = auditDetails,
      ).onFailure { err ->
        Log.w(TAG_ADMIN_PROVISION, "Audit log write failed after course delete: ${err.message}", err)
      }

      CourseDeleteOutcome.Deleted(existing)
    }
  }

  /**
   * Loads the university-wide Super Admin Dashboard summary from Cloud Firestore.
   * Requires Super Admin privileges.
   */
  suspend fun loadSuperAdminDashboardSummary(
    adminProfile: UserProfile,
  ): Result<SuperAdminDashboardSummary> = runCatching {
    requireUserId()
    val faculties =
      db.collection(COLLECTION_FACULTIES)
        .get()
        .await()
        .documents
        .mapNotNull { it.toFacultyWithDocId() }
        .sortedBy { it.name }

    val departments =
      db.collection(COLLECTION_DEPARTMENTS)
        .get()
        .await()
        .documents
        .mapNotNull { it.toDepartmentWithDocId() }
        .sortedBy { it.name }

    val teachers =
      db.collection(COLLECTION_TEACHERS)
        .get()
        .await()
        .documents
        .mapNotNull { it.toTeacherWithDocId() }
        .sortedBy { it.fullName }

    val courses =
      db.collection(COLLECTION_COURSES)
        .get()
        .await()
        .documents
        .mapNotNull { it.toCourseWithDocId() }
        .sortedBy { it.courseCode }

    val allUsers =
      db.collection(COLLECTION_USERS)
        .get()
        .await()
        .toObjects(UserProfile::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)

    val students = allUsers.filter { it.role == UserProfile.ROLE_STUDENT }

    val administrators =
      db.collection(COLLECTION_ADMINS)
        .get()
        .await()
        .toObjects(
          AdminAccountRecord::class.java,
          DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
        )
        .sortedBy { it.fullName }

    val semesters =
      db.collection(COLLECTION_SEMESTERS)
        .get()
        .await()
        .toObjects(Semester::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)

    val evaluations =
      db.collection(COLLECTION_EVALUATIONS)
        .get()
        .await()
        .toObjects(
          TeacherEvaluation::class.java,
          DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
        )

    val auditLogs =
      db.collection(COLLECTION_AUDIT_LOGS)
        .limit(50)
        .get()
        .await()
        .toObjects(AdminAuditLog::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
        .sortedByDescending { it.timestamp?.toDate()?.time ?: 0L }

    val facultiesById = faculties.associateBy { it.id }
    val activeCourses = courses.filter { it.isActive }
    val activeTeachers = teachers.filter { it.isActive }

    // Compute per-department performance comparison
    val deptComparisons =
      departments.map { dept ->
        val deptStudents = students.filter { it.departmentId == dept.id && it.isActive }
        val deptTeachers = activeTeachers.filter { it.departmentId == dept.id }
        val deptCourses = activeCourses.filter { it.departmentId == dept.id }
        val deptEvals = evaluations.filter { it.departmentId == dept.id }
        val expectedEvals = deptStudents.size * deptCourses.size
        val completionPct =
          if (expectedEvals > 0) {
            ((deptEvals.size.toDouble() / expectedEvals.toDouble()) * 100.0)
              .roundToInt()
              .coerceIn(0, 100)
          } else if (deptEvals.isNotEmpty()) {
            100
          } else {
            0
          }
        val avgScore =
          if (deptEvals.isNotEmpty()) {
            deptEvals.map { it.overallScore }.average()
          } else {
            0.0
          }
        DepartmentPerformanceRow(
          departmentId = dept.id,
          departmentName = dept.name,
          facultyId = dept.facultyId,
          facultyName =
            WcuAcademicCatalogFallback.resolveFacultyName(
              facultiesById[dept.facultyId],
              dept.facultyId,
            ),
          studentCount = deptStudents.size,
          activeTeacherCount = deptTeachers.size,
          activeCourseCount = deptCourses.size,
          submittedEvaluationCount = deptEvals.size,
          averageScore = avgScore,
          completionPercentage = completionPct,
        )
      }

    val totalExpectedUniversityEvals =
      departments.sumOf { dept ->
        val deptStudentCount = students.count { it.departmentId == dept.id && it.isActive }
        val deptCourseCount = activeCourses.count { it.departmentId == dept.id }
        deptStudentCount * deptCourseCount
      }
    val totalPending = (totalExpectedUniversityEvals - evaluations.size).coerceAtLeast(0)
    val universityCompletionPct =
      if (totalExpectedUniversityEvals > 0) {
        ((evaluations.size.toDouble() / totalExpectedUniversityEvals.toDouble()) * 100.0)
          .roundToInt()
          .coerceIn(0, 100)
      } else if (evaluations.isNotEmpty()) {
        100
      } else {
        0
      }

    val overallAvg =
      if (evaluations.isNotEmpty()) {
        evaluations.map { it.overallScore }.average()
      } else {
        0.0
      }

    SuperAdminDashboardSummary(
      adminProfile = adminProfile,
      totalFaculties = faculties.size,
      totalDepartments = departments.size,
      totalStudents = students.size,
      totalTeachers = activeTeachers.size,
      totalActiveCourses = activeCourses.size,
      totalAdministrators = administrators.size,
      totalSubmittedEvaluations = evaluations.size,
      totalPendingEvaluations = totalPending,
      completionPercentage = universityCompletionPct,
      overallUniversityRating = overallAvg,
      faculties = faculties,
      departments = departments,
      teachers = teachers,
      courses = courses,
      students = students,
      administrators = administrators,
      semesters = semesters,
      departmentComparisons = deptComparisons,
      recentAuditLogs = auditLogs,
    )
  }

  /**
   * Loads the strictly department-scoped dashboard summary for a Department Admin.
   *
   * IMPORTANT: Every Firestore query uses server-side `.whereEqualTo("departmentId", deptId)`
   * constraints so it satisfies the least-privilege `firestore.rules` without touching other departments.
   */
  suspend fun loadDepartmentAdminDashboardSummary(
    adminRecord: AdminAccountRecord,
  ): Result<DepartmentAdminDashboardSummary> = runCatching {
    requireUserId()
    val deptId =
      adminRecord.departmentId?.trim()?.takeIf { it.isNotBlank() }
        ?: throw IllegalArgumentException("Department Admin record is missing assigned departmentId.")
    val facId =
      adminRecord.facultyId?.trim()?.takeIf { it.isNotBlank() }
        ?: throw IllegalArgumentException("Department Admin record is missing assigned facultyId.")

    val faculty =
      db.collection(COLLECTION_FACULTIES)
        .document(facId)
        .get()
        .await()
        .toFacultyWithDocId()

    val department =
      db.collection(COLLECTION_DEPARTMENTS)
        .document(deptId)
        .get()
        .await()
        .toDepartmentWithDocId()

    // Department-scoped query for students (satisfies /users list rule)
    val departmentStudents =
      try {
        db.collection(COLLECTION_USERS)
          .whereEqualTo("departmentId", deptId)
          .whereEqualTo("role", UserProfile.ROLE_STUDENT)
          .get()
          .await()
          .toObjects(UserProfile::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
          .sortedBy { it.fullName }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        handleFirestoreError(e, OperationType.LIST, "$COLLECTION_USERS?departmentId=$deptId")
        throw e
      }

    // Department-scoped query for teachers
    val departmentTeachers =
      try {
        db.collection(COLLECTION_TEACHERS)
          .whereEqualTo("departmentId", deptId)
          .get()
          .await()
          .documents
          .mapNotNull { it.toTeacherWithDocId() }
          .sortedBy { it.fullName }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        handleFirestoreError(e, OperationType.LIST, "$COLLECTION_TEACHERS?departmentId=$deptId")
        throw e
      }

    // Department-scoped query for courses
    val departmentCourses =
      try {
        db.collection(COLLECTION_COURSES)
          .whereEqualTo("departmentId", deptId)
          .get()
          .await()
          .documents
          .mapNotNull { it.toCourseWithDocId() }
          .sortedBy { it.courseCode }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        handleFirestoreError(e, OperationType.LIST, "$COLLECTION_COURSES?departmentId=$deptId")
        throw e
      }

    // Department-scoped query for evaluations (satisfies /evaluations list rule)
    val departmentEvaluations =
      try {
        db.collection(COLLECTION_EVALUATIONS)
          .whereEqualTo("departmentId", deptId)
          .get()
          .await()
          .toObjects(
            TeacherEvaluation::class.java,
            DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
          )
          .sortedByDescending { it.submittedAt?.toDate()?.time ?: 0L }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        handleFirestoreError(e, OperationType.LIST, "$COLLECTION_EVALUATIONS?departmentId=$deptId")
        throw e
      }

    // Department-scoped query for audit logs (satisfies /audit_logs list rule)
    val departmentAuditLogs =
      try {
        db.collection(COLLECTION_AUDIT_LOGS)
          .whereEqualTo("assignedDepartmentId", deptId)
          .limit(30)
          .get()
          .await()
          .toObjects(AdminAuditLog::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
          .sortedByDescending { it.timestamp?.toDate()?.time ?: 0L }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        handleFirestoreError(e, OperationType.LIST, "$COLLECTION_AUDIT_LOGS?assignedDepartmentId=$deptId")
        throw e
      }

    val activeStudents = departmentStudents.filter { it.isActive }
    val activeTeachers = departmentTeachers.filter { it.isActive }
    val activeCourses = departmentCourses.filter { it.isActive }

    val expectedEvaluations = activeStudents.size * activeCourses.size
    val pendingCount = (expectedEvaluations - departmentEvaluations.size).coerceAtLeast(0)
    val completionPct =
      if (expectedEvaluations > 0) {
        ((departmentEvaluations.size.toDouble() / expectedEvaluations.toDouble()) * 100.0)
          .roundToInt()
          .coerceIn(0, 100)
      } else if (departmentEvaluations.isNotEmpty()) {
        100
      } else {
        0
      }

    val avgScore =
      if (departmentEvaluations.isNotEmpty()) {
        departmentEvaluations.map { it.overallScore }.average()
      } else {
        0.0
      }

    DepartmentAdminDashboardSummary(
      adminRecord = adminRecord,
      department = department,
      faculty = faculty,
      departmentDisplayName =
        WcuAcademicCatalogFallback.resolveDepartmentName(department, deptId),
      facultyDisplayName = WcuAcademicCatalogFallback.resolveFacultyName(faculty, facId),
      totalStudents = activeStudents.size,
      totalActiveTeachers = activeTeachers.size,
      totalActiveCourses = activeCourses.size,
      totalSubmittedEvaluations = departmentEvaluations.size,
      pendingEvaluationsCount = pendingCount,
      completionPercentage = completionPct,
      departmentAverageRating = avgScore,
      departmentStudents = departmentStudents,
      departmentTeachers = departmentTeachers,
      departmentCourses = departmentCourses,
      departmentEvaluations = departmentEvaluations,
      recentAuditLogs = departmentAuditLogs,
    )
  }

  /**
   * Authorizes, fetches, filters, and aggregates evaluation data for PDF or Excel (.xlsx) export.
   *
   * SECURITY INVARIANTS (Stage B):
   * 1. Verifies authenticated user identity (`auth.currentUser`).
   * 2. Verifies user role and active status using `/users/{uid}` and `/admins/{uid}`.
   * 3. Rejects all Student accounts with `SecurityException`.
   * 4. Rejects inactive Department Admin or Super Admin accounts with `SecurityException`.
   * 5. For `department_admin`, validates `facultyId` and `departmentId` against trusted `/admins/{uid}`
   *    and rejects any attempt to export another department's data with `SecurityException`.
   * 6. For `super_admin`, supports university-wide or filtered exports across faculties, departments,
   *    teachers, courses, and semesters.
   */
  suspend fun prepareAuthorizedExportDataset(
    filter: EvaluationReportExportFilter = EvaluationReportExportFilter(),
  ): Result<EvaluationExportDataset> = runCatching {
    val currentUser =
      auth.currentUser
        ?: throw SecurityException("Export access denied: User must be signed in.")
    val callerUid = currentUser.uid

    // 1. Check /users/{uid} if present to block students or deactivated user profiles immediately
    val userProfile =
      try {
        val userSnap = db.collection(COLLECTION_USERS).document(callerUid).get().await()
        if (userSnap.exists()) {
          userSnap.toObject(
            UserProfile::class.java,
            DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
          )
        } else {
          null
        }
      } catch (e: CancellationException) {
        throw e
      } catch (_: Exception) {
        null
      }

    if (userProfile != null) {
      if (userProfile.role == UserProfile.ROLE_STUDENT) {
        throw SecurityException(
          "Export access denied: Students are not permitted to export evaluation reports."
        )
      }
      if (!userProfile.isActive) {
        throw SecurityException(
          "Export access denied: User profile ($callerUid) is inactive."
        )
      }
    }

    // 2. Fetch trusted /admins/{uid} document (strictly required; no hardcoded email bypasses)
    val adminRecord =
      try {
        val adminSnap = db.collection(COLLECTION_ADMINS).document(callerUid).get().await()
        if (adminSnap.exists()) {
          adminSnap.toObject(
            AdminAccountRecord::class.java,
            DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
          )
        } else {
          null
        }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        throw SecurityException(
          "Export access denied: Active administrator authorization record (/admins/$callerUid) is required.",
          e,
        )
      }

    if (adminRecord == null) {
      throw SecurityException(
        "Export access denied: No trusted /admins/$callerUid authorization record exists."
      )
    }

    if (!adminRecord.isActive) {
      throw SecurityException(
        "Export access denied: Administrator account ($callerUid) is deactivated."
      )
    }

    val isSuperAdmin = adminRecord.isSuperAdmin
    val isDepartmentAdmin = !isSuperAdmin && adminRecord.isDepartmentAdmin

    if (!isSuperAdmin && !isDepartmentAdmin) {
      throw SecurityException(
        "Export access denied: Caller ($callerUid) does not hold active Department Admin or Super Admin privileges."
      )
    }

    if (isDepartmentAdmin) {
      val trustedAdmin =
        adminRecord
          ?: throw SecurityException("Export access denied: Missing /admins/$callerUid record.")
      val assignedDeptId =
        trustedAdmin.departmentId?.takeIf { it.isNotBlank() }
          ?: throw SecurityException("Export access denied: Department Admin has no assigned departmentId.")
      val assignedFacId =
        trustedAdmin.facultyId?.takeIf { it.isNotBlank() }
          ?: throw SecurityException("Export access denied: Department Admin has no assigned facultyId.")

      // Reject cross-department or cross-faculty filter attempts
      if (!filter.departmentId.isNullOrBlank() && filter.departmentId.trim() != assignedDeptId) {
        throw SecurityException(
          "Export access denied: Department Admin ($assignedDeptId) cannot export evaluation reports for another department (${filter.departmentId})."
        )
      }
      if (!filter.facultyId.isNullOrBlank() && filter.facultyId.trim() != assignedFacId) {
        throw SecurityException(
          "Export access denied: Department Admin ($assignedFacId) cannot export evaluation reports for another faculty (${filter.facultyId})."
        )
      }

      // Fetch department-scoped data from Firestore
      val faculty =
        db.collection(COLLECTION_FACULTIES)
          .document(assignedFacId)
          .get()
          .await()
          .toFacultyWithDocId()
      val department =
        db.collection(COLLECTION_DEPARTMENTS)
          .document(assignedDeptId)
          .get()
          .await()
          .toDepartmentWithDocId()
      val semesters =
        db.collection(COLLECTION_SEMESTERS)
          .get()
          .await()
          .toObjects(Semester::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
      val deptTeachers =
        db.collection(COLLECTION_TEACHERS)
          .whereEqualTo("departmentId", assignedDeptId)
          .get()
          .await()
          .documents
          .mapNotNull { it.toTeacherWithDocId() }
      val deptCourses =
        db.collection(COLLECTION_COURSES)
          .whereEqualTo("departmentId", assignedDeptId)
          .get()
          .await()
          .documents
          .mapNotNull { it.toCourseWithDocId() }
      val deptEvaluations =
        db.collection(COLLECTION_EVALUATIONS)
          .whereEqualTo("departmentId", assignedDeptId)
          .get()
          .await()
          .toObjects(
            TeacherEvaluation::class.java,
            DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
          )
      val deptStudents =
        db.collection(COLLECTION_USERS)
          .whereEqualTo("departmentId", assignedDeptId)
          .whereEqualTo("role", UserProfile.ROLE_STUDENT)
          .get()
          .await()
          .toObjects(UserProfile::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)

      val enforcedFilter =
        filter.copy(
          facultyId = assignedFacId,
          departmentId = assignedDeptId,
        )

      buildExportDatasetFromRecords(
        actorUid = callerUid,
        actorName =
          trustedAdmin.fullName.ifBlank {
            userProfile?.fullName?.ifBlank { trustedAdmin.email } ?: trustedAdmin.email
          },
        actorRole = UserProfile.ROLE_DEPARTMENT_ADMIN,
        assignedFacultyId = assignedFacId,
        assignedDepartmentId = assignedDeptId,
        filter = enforcedFilter,
        faculties = listOfNotNull(faculty),
        departments = listOfNotNull(department),
        semesters = semesters,
        teachers = deptTeachers,
        courses = deptCourses,
        students = deptStudents,
        evaluations = deptEvaluations,
      )
    } else {
      // Super Admin: load university-wide records and apply optional filters
      val faculties =
        db.collection(COLLECTION_FACULTIES)
          .get()
          .await()
          .documents
          .mapNotNull { it.toFacultyWithDocId() }
      val departments =
        db.collection(COLLECTION_DEPARTMENTS)
          .get()
          .await()
          .documents
          .mapNotNull { it.toDepartmentWithDocId() }
      val semesters =
        db.collection(COLLECTION_SEMESTERS)
          .get()
          .await()
          .toObjects(Semester::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
      val teachers =
        db.collection(COLLECTION_TEACHERS)
          .get()
          .await()
          .documents
          .mapNotNull { it.toTeacherWithDocId() }
      val courses =
        db.collection(COLLECTION_COURSES)
          .get()
          .await()
          .documents
          .mapNotNull { it.toCourseWithDocId() }
      val students =
        db.collection(COLLECTION_USERS)
          .get()
          .await()
          .toObjects(UserProfile::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
          .filter { it.role == UserProfile.ROLE_STUDENT }
      val evaluations =
        db.collection(COLLECTION_EVALUATIONS)
          .get()
          .await()
          .toObjects(
            TeacherEvaluation::class.java,
            DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
          )

      buildExportDatasetFromRecords(
        actorUid = callerUid,
        actorName =
          adminRecord?.fullName?.takeIf { it.isNotBlank() }
            ?: userProfile?.fullName?.takeIf { it.isNotBlank() }
            ?: currentUser.email.orEmpty().ifBlank { "WCU Super Admin" },
        actorRole = UserProfile.ROLE_SUPER_ADMIN,
        assignedFacultyId = null,
        assignedDepartmentId = null,
        filter = filter,
        faculties = faculties,
        departments = departments,
        semesters = semesters,
        teachers = teachers,
        courses = courses,
        students = students,
        evaluations = evaluations,
      )
    }
  }

  companion object {
    const val COLLECTION_USERS = "users"
    const val COLLECTION_ADMINS = "admins"
    const val COLLECTION_AUDIT_LOGS = "audit_logs"
    const val COLLECTION_FACULTIES = "faculties"
    const val COLLECTION_DEPARTMENTS = "departments"
    const val COLLECTION_TEACHERS = "teachers"
    const val COLLECTION_COURSES = "courses"
    const val COLLECTION_SEMESTERS = "semesters"
    const val COLLECTION_EVALUATIONS = "evaluations"
    const val ACTION_EXPORT_EVALUATION_REPORT = "EXPORT_EVALUATION_REPORT"
    const val ACTION_DELETE_FACULTY = "DELETE_FACULTY"
    const val ACTION_DELETE_DEPARTMENT = "DELETE_DEPARTMENT"
    const val ACTION_DELETE_DEPARTMENT_ADMIN = "DELETE_DEPARTMENT_ADMIN"
    const val ACTION_DELETE_STUDENT = "DELETE_STUDENT"
    const val ACTION_ARCHIVE_STUDENT = "ARCHIVE_STUDENT"
    const val ACTION_DELETE_TEACHER = "DELETE_TEACHER"
    const val ACTION_ARCHIVE_TEACHER = "ARCHIVE_TEACHER"
    const val ACTION_DELETE_COURSE = "DELETE_COURSE"
    const val ACTION_ARCHIVE_COURSE = "ARCHIVE_COURSE"
    private const val TAG_ADMIN_PROVISION = "AdminProvision"

    fun classifyRating(score: Double, evaluationCount: Int): String {
      if (evaluationCount <= 0 || score <= 0.0) return "No Submissions Yet"
      return when {
        score >= 4.50 -> "Excellent (Distinction)"
        score >= 4.00 -> "Very Good"
        score >= 3.00 -> "Satisfactory"
        else -> "Needs Improvement"
      }
    }

    /**
     * Pure, deterministic aggregation builder that enforces role-based scope and filter matching
     * to produce an [EvaluationExportDataset].
     */
    fun buildExportDatasetFromRecords(
      actorUid: String,
      actorName: String,
      actorRole: String,
      assignedFacultyId: String?,
      assignedDepartmentId: String?,
      filter: EvaluationReportExportFilter,
      faculties: List<Faculty>,
      departments: List<Department>,
      semesters: List<Semester>,
      teachers: List<Teacher>,
      courses: List<Course>,
      students: List<UserProfile>,
      evaluations: List<TeacherEvaluation>,
    ): EvaluationExportDataset {
      if (actorRole == UserProfile.ROLE_STUDENT) {
        throw SecurityException("Export access denied: Students cannot export evaluation reports.")
      }

      val isSuperAdmin =
        actorRole == UserProfile.ROLE_SUPER_ADMIN || actorRole == UserProfile.ROLE_ADMIN
      val isDeptAdmin = actorRole == UserProfile.ROLE_DEPARTMENT_ADMIN

      if (!isSuperAdmin && !isDeptAdmin) {
        throw SecurityException("Export access denied: Unauthorized role '$actorRole'.")
      }

      val effectiveFacultyId =
        if (isDeptAdmin) {
          val assignedFac =
            assignedFacultyId?.takeIf { it.isNotBlank() }
              ?: throw SecurityException("Department Admin missing assigned facultyId.")
          if (!filter.facultyId.isNullOrBlank() && filter.facultyId.trim() != assignedFac) {
            throw SecurityException(
              "Department Admin ($assignedFac) cannot export faculty ${filter.facultyId}."
            )
          }
          assignedFac
        } else {
          filter.facultyId?.trim()?.takeIf { it.isNotBlank() }
        }

      val effectiveDepartmentId =
        if (isDeptAdmin) {
          val assignedDept =
            assignedDepartmentId?.takeIf { it.isNotBlank() }
              ?: throw SecurityException("Department Admin missing assigned departmentId.")
          if (!filter.departmentId.isNullOrBlank() && filter.departmentId.trim() != assignedDept) {
            throw SecurityException(
              "Department Admin ($assignedDept) cannot export department ${filter.departmentId}."
            )
          }
          assignedDept
        } else {
          filter.departmentId?.trim()?.takeIf { it.isNotBlank() }
        }

      val cleanTeacherId = filter.teacherId?.trim()?.takeIf { it.isNotBlank() }
      val cleanCourseId = filter.courseId?.trim()?.takeIf { it.isNotBlank() }
      val cleanSemesterId = filter.semesterId?.trim()?.takeIf { it.isNotBlank() }

      val facultiesById = faculties.associateBy { it.id }
      val departmentsById = departments.associateBy { it.id }
      val semestersById = semesters.associateBy { it.id }
      val teachersById = teachers.associateBy { it.id }
      val coursesById = courses.associateBy { it.id }

      // Filter evaluations according to authorized scope and user-selected filters
      val filteredEvaluations =
        evaluations.filter { eval ->
          val evalFacultyId =
            eval.facultyId.ifBlank {
              departmentsById[eval.departmentId]?.facultyId
                ?: teachersById[eval.teacherId]?.facultyId.orEmpty()
            }
          val matchesFaculty =
            effectiveFacultyId == null || evalFacultyId == effectiveFacultyId
          val matchesDepartment =
            effectiveDepartmentId == null || eval.departmentId == effectiveDepartmentId
          val matchesTeacher = cleanTeacherId == null || eval.teacherId == cleanTeacherId
          val matchesCourse = cleanCourseId == null || eval.courseId == cleanCourseId
          val matchesSemester = cleanSemesterId == null || eval.semesterId == cleanSemesterId
          val submittedMillis = eval.submittedAt?.toDate()?.time
          val matchesStartDate =
            filter.startDateMillis == null ||
              (submittedMillis != null && submittedMillis >= filter.startDateMillis)
          val matchesEndDate =
            filter.endDateMillis == null ||
              (submittedMillis != null && submittedMillis <= filter.endDateMillis)

          matchesFaculty &&
            matchesDepartment &&
            matchesTeacher &&
            matchesCourse &&
            matchesSemester &&
            matchesStartDate &&
            matchesEndDate
        }

      // Filter courses to include in the report table (matching scope & filters)
      val scopedCourses =
        courses.filter { course ->
          val courseFacId =
            departmentsById[course.departmentId]?.facultyId
              ?: teachersById[course.teacherId]?.facultyId.orEmpty()
          val matchesFaculty =
            effectiveFacultyId == null || courseFacId == effectiveFacultyId
          val matchesDepartment =
            effectiveDepartmentId == null || course.departmentId == effectiveDepartmentId
          val matchesTeacher = cleanTeacherId == null || course.teacherId == cleanTeacherId
          val matchesCourse = cleanCourseId == null || course.id == cleanCourseId
          val matchesSemester = cleanSemesterId == null || course.semesterId == cleanSemesterId
          matchesFaculty && matchesDepartment && matchesTeacher && matchesCourse && matchesSemester
        }

      // Build distinct (teacherId, courseId, semesterId) groups from both evaluations and scopedCourses
      data class GroupKey(
        val teacherId: String,
        val courseId: String,
        val semesterId: String,
        val departmentId: String,
      )

      val evalsByGroup =
        filteredEvaluations.groupBy { eval ->
          GroupKey(
            teacherId = eval.teacherId,
            courseId = eval.courseId,
            semesterId = eval.semesterId,
            departmentId = eval.departmentId,
          )
        }

      val allGroupKeys = linkedSetOf<GroupKey>()
      allGroupKeys.addAll(evalsByGroup.keys)
      scopedCourses.forEach { course ->
        val key =
          GroupKey(
            teacherId = course.teacherId,
            courseId = course.id,
            semesterId = course.semesterId,
            departmentId = course.departmentId,
          )
        // If date filter is active, only include courses that have matching evaluations in that date window
        if (filter.startDateMillis == null && filter.endDateMillis == null) {
          allGroupKeys.add(key)
        }
      }

      val reportRows =
        allGroupKeys
          .map { key ->
            val groupEvals = evalsByGroup[key].orEmpty()
            val teacher = teachersById[key.teacherId]
            val course = coursesById[key.courseId]
            val deptId =
              key.departmentId.ifBlank {
                course?.departmentId ?: teacher?.departmentId.orEmpty()
              }
            val dept = departmentsById[deptId]
            val facId =
              dept?.facultyId
                ?: teacher?.facultyId
                ?: groupEvals.firstOrNull()?.facultyId.orEmpty()
            val fac = facultiesById[facId]
            val sem = semestersById[key.semesterId]

            val avgScore =
              if (groupEvals.isNotEmpty()) {
                groupEvals.map { it.overallScore }.average()
              } else {
                0.0
              }

            val catAverages =
              WcuEvaluationRubricCategories.ALL_CATEGORIES.associate { (catId, _) ->
                val scores =
                  groupEvals.mapNotNull { eval ->
                    eval.categoryRatings[catId]
                      ?: eval.overallScore.takeIf { it > 0.0 }
                  }
                catId to (if (scores.isNotEmpty()) scores.average() else 0.0)
              }

            TeacherEvaluationReportRow(
              teacherId = key.teacherId,
              teacherName = teacher?.fullName ?: "Instructor (${key.teacherId})",
              teacherEmail = teacher?.email ?: "",
              specialization = teacher?.specialization ?: "Academic Staff",
              facultyId = facId,
              facultyName = WcuAcademicCatalogFallback.resolveFacultyName(fac, facId),
              departmentId = deptId,
              departmentName = WcuAcademicCatalogFallback.resolveDepartmentName(dept, deptId),
              courseId = key.courseId,
              courseCode = course?.courseCode ?: key.courseId.uppercase(),
              courseName = course?.courseName ?: "Course (${key.courseId})",
              semesterId = key.semesterId,
              semesterLabel = sem?.name ?: key.semesterId.ifBlank { "Active Semester" },
              academicYear =
                course?.academicYear?.takeIf { it.isNotBlank() }
                  ?: sem?.academicYear?.takeIf { it.isNotBlank() }
                  ?: groupEvals.firstOrNull()?.academicYear?.takeIf { it.isNotBlank() }
                  ?: "2026/27",
              evaluationCount = groupEvals.size,
              averageRating = avgScore,
              categoryScores = catAverages,
              performanceClassification = classifyRating(avgScore, groupEvals.size),
            )
          }
          .sortedWith(
            compareByDescending<TeacherEvaluationReportRow> { it.evaluationCount }
              .thenByDescending { it.averageRating }
              .thenBy { it.departmentName }
              .thenBy { it.teacherName }
          )

      val overallCategoryAverages =
        WcuEvaluationRubricCategories.ALL_CATEGORIES.associate { (catId, _) ->
          val scores =
            filteredEvaluations.mapNotNull { eval ->
              eval.categoryRatings[catId] ?: eval.overallScore.takeIf { it > 0.0 }
            }
          catId to (if (scores.isNotEmpty()) scores.average() else 0.0)
        }

      val overallAverageRating =
        if (filteredEvaluations.isNotEmpty()) {
          filteredEvaluations.map { it.overallScore }.average()
        } else {
          0.0
        }

      val scopedDepartments =
        departments.filter { dept ->
          (effectiveFacultyId == null || dept.facultyId == effectiveFacultyId) &&
            (effectiveDepartmentId == null || dept.id == effectiveDepartmentId)
        }

      val deptComparisons =
        scopedDepartments.map { dept ->
          val deptStudents = students.filter { it.departmentId == dept.id && it.isActive }
          val deptTeachers = teachers.filter { it.departmentId == dept.id && it.isActive }
          val deptCourses = courses.filter { it.departmentId == dept.id && it.isActive }
          val deptEvals = filteredEvaluations.filter { it.departmentId == dept.id }
          val expected = deptStudents.size * deptCourses.size
          val pct =
            if (expected > 0) {
              ((deptEvals.size.toDouble() / expected.toDouble()) * 100.0)
                .roundToInt()
                .coerceIn(0, 100)
            } else if (deptEvals.isNotEmpty()) {
              100
            } else {
              0
            }
          val avg = if (deptEvals.isNotEmpty()) deptEvals.map { it.overallScore }.average() else 0.0
          DepartmentPerformanceRow(
            departmentId = dept.id,
            departmentName = dept.name,
            facultyId = dept.facultyId,
            facultyName =
              WcuAcademicCatalogFallback.resolveFacultyName(
                facultiesById[dept.facultyId],
                dept.facultyId,
              ),
            studentCount = deptStudents.size,
            activeTeacherCount = deptTeachers.size,
            activeCourseCount = deptCourses.size,
            submittedEvaluationCount = deptEvals.size,
            averageScore = avg,
            completionPercentage = pct,
          )
        }

      val activeSem =
        if (cleanSemesterId != null) {
          semestersById[cleanSemesterId]
        } else {
          semesters.firstOrNull { it.isActive } ?: semesters.firstOrNull()
        }

      val facultyLabel =
        if (effectiveFacultyId != null) {
          WcuAcademicCatalogFallback.resolveFacultyName(
            facultiesById[effectiveFacultyId],
            effectiveFacultyId,
          )
        } else {
          "All University Faculties (${faculties.size.coerceAtLeast(1)} Colleges)"
        }

      val departmentLabel =
        if (effectiveDepartmentId != null) {
          WcuAcademicCatalogFallback.resolveDepartmentName(
            departmentsById[effectiveDepartmentId],
            effectiveDepartmentId,
          )
        } else {
          "All Academic Departments (${scopedDepartments.size.coerceAtLeast(1)} Departments)"
        }

      val reportScope =
        when {
          isDeptAdmin -> "DEPT_${effectiveDepartmentId.orEmpty().uppercase()}"
          effectiveDepartmentId != null -> "FILTERED_DEPT_${effectiveDepartmentId.uppercase()}"
          effectiveFacultyId != null -> "FILTERED_FACULTY_${effectiveFacultyId.uppercase()}"
          else -> "UNIVERSITY_WIDE"
        }

      val reportTitle =
        if (isDeptAdmin) {
          "Wachemo University • Department Teacher Evaluation Report ($departmentLabel)"
        } else if (effectiveDepartmentId != null || effectiveFacultyId != null) {
          "Wachemo University • Filtered Institutional Evaluation Report"
        } else {
          "Wachemo University • University-Wide Teacher Evaluation Report"
        }

      val generatedAtIso =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss 'EAT'", Locale.US).format(Date())

      return EvaluationExportDataset(
        reportTitle = reportTitle,
        universityName = "Wachemo University (WCU)",
        generatedAtIso = generatedAtIso,
        generatedByUid = actorUid,
        generatedByName = actorName,
        generatedByRole = actorRole,
        reportScope = reportScope,
        facultyLabel = facultyLabel,
        departmentLabel = departmentLabel,
        semesterLabel = activeSem?.name ?: cleanSemesterId ?: "Semester I",
        academicYearLabel = activeSem?.academicYear ?: "2026/27",
        appliedFilterSummary = filter.toAuditSummaryString(),
        totalEvaluationsCount = filteredEvaluations.size,
        totalTeachersEvaluated =
          filteredEvaluations.map { it.teacherId }.distinct().size,
        totalCoursesEvaluated =
          filteredEvaluations.map { it.courseId }.distinct().size,
        overallAverageRating = overallAverageRating,
        categoryAverages = overallCategoryAverages,
        teacherCourseRows = reportRows,
        departmentComparisonRows = deptComparisons,
      )
    }

    private val ADMIN_EMAIL_REGEX = Regex("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")
  }
}

