package com.example.data.repository

import android.content.Context
import com.example.R
import com.example.data.model.AdminAccountRecord
import com.example.data.model.Department
import com.example.data.model.Faculty
import com.example.data.model.UserProfile
import com.example.data.model.toDepartmentWithDocId
import com.example.data.model.toFacultyWithDocId
import com.example.data.remote.OperationType
import com.example.data.remote.handleFirestoreError
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await

class UserProfileRepository(
  private val db: FirebaseFirestore,
  private val auth: FirebaseAuth = Firebase.auth,
) {
  constructor(context: Context) : this(
    FirebaseFirestore.getInstance(
      context.applicationContext.getString(R.string.firestore_database_id)
    ),
    Firebase.auth,
  )

  private fun requireUserId(): String {
    return auth.currentUser?.uid
      ?: throw IllegalStateException("User must be signed in before accessing Firestore.")
  }

  /**
   * Loads active faculties from `/faculties` (`isActive == true`) using exact Firestore document IDs.
   * Callable both before and after authentication to populate student registration dropdowns.
   */
  suspend fun loadActiveFaculties(): Result<List<Faculty>> = runCatching {
    try {
      val snapshot =
        db.collection(COLLECTION_FACULTIES)
          .whereEqualTo("isActive", true)
          .get()
          .await()
      snapshot.documents
        .mapNotNull { it.toFacultyWithDocId() }
        .filter { it.isActive && it.id.isNotBlank() && it.name.isNotBlank() }
        .sortedBy { it.name.lowercase() }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.LIST, COLLECTION_FACULTIES)
      throw e
    }
  }

  /**
   * Loads active departments belonging to [facultyId] from `/departments`
   * (`facultyId == cleanFacultyId && isActive == true`) using exact Firestore document IDs.
   */
  suspend fun loadActiveDepartmentsForFaculty(facultyId: String): Result<List<Department>> =
    runCatching {
      val cleanFacultyId = facultyId.trim()
      if (cleanFacultyId.isBlank()) return@runCatching emptyList()
      try {
        val snapshot =
          db.collection(COLLECTION_DEPARTMENTS)
            .whereEqualTo("facultyId", cleanFacultyId)
            .whereEqualTo("isActive", true)
            .get()
            .await()
        snapshot.documents
          .mapNotNull { it.toDepartmentWithDocId() }
          .filter {
            it.isActive &&
              it.id.isNotBlank() &&
              it.name.isNotBlank() &&
              it.facultyId == cleanFacultyId
          }
          .sortedBy { it.name.lowercase() }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        handleFirestoreError(e, OperationType.LIST, "$COLLECTION_DEPARTMENTS?facultyId=$cleanFacultyId")
        throw e
      }
    }

  /**
   * Verifies that [facultyId] exists and is active in `/faculties`, [departmentId] exists and is
   * active in `/departments`, and `department.facultyId == facultyId`.
   * Returns trimmed `(facultyId, departmentId)` document IDs.
   */
  suspend fun validateFacultyAndDepartment(
    facultyId: String,
    departmentId: String,
  ): Pair<String, String> {
    val cleanFacultyId = facultyId.trim()
    val cleanDepartmentId = departmentId.trim()
    require(cleanFacultyId.isNotBlank()) { "Faculty selection is required." }
    require(cleanDepartmentId.isNotBlank()) { "Department selection is required." }

    val facultyRef = db.collection(COLLECTION_FACULTIES).document(cleanFacultyId)
    val facultySnap =
      try {
        facultyRef.get().await()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        handleFirestoreError(e, OperationType.GET, facultyRef.path)
        throw e
      }
    val faculty = facultySnap.takeIf { it.exists() }?.toFacultyWithDocId()
      ?: throw IllegalArgumentException("Selected faculty is not available. Please refresh and choose an active faculty.")
    if (!faculty.isActive) {
      throw IllegalArgumentException("Selected faculty '${faculty.name.ifBlank { cleanFacultyId }}' is inactive.")
    }

    val departmentRef = db.collection(COLLECTION_DEPARTMENTS).document(cleanDepartmentId)
    val departmentSnap =
      try {
        departmentRef.get().await()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        handleFirestoreError(e, OperationType.GET, departmentRef.path)
        throw e
      }
    val department = departmentSnap.takeIf { it.exists() }?.toDepartmentWithDocId()
      ?: throw IllegalArgumentException("Selected department is not available. Please refresh and choose an active department.")
    if (!department.isActive) {
      throw IllegalArgumentException("Selected department '${department.name.ifBlank { cleanDepartmentId }}' is inactive.")
    }
    if (department.facultyId != cleanFacultyId) {
      throw IllegalArgumentException(
        "Selected department '${department.name.ifBlank { cleanDepartmentId }}' does not belong to '${faculty.name.ifBlank { cleanFacultyId }}'."
      )
    }
    return cleanFacultyId to cleanDepartmentId
  }

  /**
   * Creates a verified student profile in `/users/{uid}`.
   * Enforces:
   * - Valid Wachemo University (`@wcu.edu.et`) or Gmail (`@gmail.com`) student email
   * - `role = "student"` on client registration — never allows self-assigned admin privileges
   * - `registrationStatus = "PENDING"` by default — students cannot self-approve
   */
  suspend fun createStudentProfile(
    fullName: String,
    email: String,
    studentId: String,
    facultyId: String,
    departmentId: String,
    yearOfStudy: Int = 1,
    academicYear: String = DEFAULT_ACADEMIC_YEAR,
    semester: String = DEFAULT_SEMESTER,
  ): Result<UserProfile> = runCatching {
    val uid = requireUserId()
    val trimmedName = fullName.trim()
    val trimmedEmail = email.trim().lowercase()
    val normalizedStudentId = studentId.trim().uppercase()
    val trimmedAcademicYear = academicYear.trim()
    val trimmedSemester = semester.trim()

    require(trimmedName.length >= 2) { "Full name must be at least 2 characters." }
    require(UserProfile.isAllowedStudentEmail(trimmedEmail)) {
      "Only valid @wcu.edu.et or @gmail.com email addresses are accepted for student registration."
    }
    require(normalizedStudentId.startsWith("WCU/") || normalizedStudentId.startsWith("WCU-")) {
      "Student ID must follow official WCU format (e.g., WCU/1420/16)."
    }
    require(facultyId.isNotBlank()) { "Faculty selection is required." }
    require(departmentId.isNotBlank()) { "Department selection is required." }
    require(yearOfStudy in 1..7) { "Year of study must be between 1 and 7." }
    require(trimmedAcademicYear.length in 4..30) {
      "Academic year is required (e.g., 2026/27)."
    }
    require(trimmedSemester.length in 2..40) {
      "Academic semester is required (e.g., Semester I)."
    }

    val (cleanFacultyId, cleanDepartmentId) =
      validateFacultyAndDepartment(facultyId = facultyId, departmentId = departmentId)

    val docRef = db.collection(COLLECTION_USERS).document(uid)
    val payload =
      mapOf<String, Any?>(
        "uid" to uid,
        "fullName" to trimmedName,
        "email" to trimmedEmail,
        "studentId" to normalizedStudentId,
        "role" to UserProfile.ROLE_STUDENT,
        "facultyId" to cleanFacultyId,
        "departmentId" to cleanDepartmentId,
        "yearOfStudy" to yearOfStudy,
        "academicYear" to trimmedAcademicYear,
        "semester" to trimmedSemester,
        "registrationStatus" to UserProfile.STATUS_PENDING,
        "rejectionReason" to "",
        "isActive" to true,
        "createdAt" to FieldValue.serverTimestamp(),
        "updatedAt" to FieldValue.serverTimestamp(),
      ).filterValues { it != null }.mapValues { it.value as Any }

    try {
      docRef.set(payload).await()
      val snapshot = docRef.get().await()
      snapshot.toObject(
        UserProfile::class.java,
        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
      ) ?: UserProfile(
        id = uid,
        uid = uid,
        fullName = trimmedName,
        email = trimmedEmail,
        studentId = normalizedStudentId,
        role = UserProfile.ROLE_STUDENT,
        facultyId = cleanFacultyId,
        departmentId = cleanDepartmentId,
        yearOfStudy = yearOfStudy,
        academicYear = trimmedAcademicYear,
        semester = trimmedSemester,
        registrationStatus = UserProfile.STATUS_PENDING,
        rejectionReason = "",
        isActive = true,
      )
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.CREATE, docRef.path)
      throw e
    }
  }

  /**
   * Fetches a user profile by UID. Security rules enforce that students can only fetch their own UID.
   */
  suspend fun getUserProfile(uid: String = requireUserId()): Result<UserProfile?> = runCatching {
    val docRef = db.collection(COLLECTION_USERS).document(uid)
    try {
      val snapshot = docRef.get().await()
      if (!snapshot.exists()) return@runCatching null
      snapshot.toObject(
        UserProfile::class.java,
        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
      )
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.GET, docRef.path)
      throw e
    }
  }

  /**
   * Queries the authenticated user's own profile using the Query Enforcer filter `whereEqualTo("uid", uid)`.
   */
  suspend fun queryOwnUserProfiles(): Result<List<UserProfile>> = runCatching {
    val uid = requireUserId()
    val path = COLLECTION_USERS
    try {
      val querySnapshot =
        db.collection(COLLECTION_USERS)
          .whereEqualTo("uid", uid)
          .get()
          .await()
      querySnapshot.toObjects(
        UserProfile::class.java,
        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
      )
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.LIST, path)
      throw e
    }
  }

  /**
   * Real-time observation of the authenticated user's profile.
   */
  fun observeUserProfile(uid: String = requireUserId()): Flow<UserProfile?> = flow {
    val docRef = db.collection(COLLECTION_USERS).document(uid)
    emitAll(
      docRef
        .snapshots()
        .map { snapshot ->
          if (snapshot.exists()) {
            snapshot.toObject(
              UserProfile::class.java,
              DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
            )
          } else {
            null
          }
        }
        .catch { error ->
          val firestoreError =
            generateSequence(error) { it.cause }
              .filterIsInstance<FirebaseFirestoreException>()
              .firstOrNull()
          if (firestoreError == null && error is CancellationException) throw error
          val exceptionToLog = firestoreError ?: (error as? Exception)
          if (exceptionToLog != null && auth.currentUser?.uid == uid) {
            handleFirestoreError(exceptionToLog, OperationType.GET, docRef.path)
          }
          throw error
        }
    )
  }

  /**
   * Updates permitted student profile fields (`fullName`, `studentId`, `facultyId`, `departmentId`, `yearOfStudy`).
   * Never modifies `role`, `uid`, `email`, `isActive`, or `createdAt`.
   */
  suspend fun updateStudentProfile(
    fullName: String,
    studentId: String,
    facultyId: String,
    departmentId: String,
    yearOfStudy: Int,
  ): Result<Unit> = runCatching {
    val uid = requireUserId()
    val (cleanFacultyId, cleanDepartmentId) =
      validateFacultyAndDepartment(facultyId = facultyId, departmentId = departmentId)
    val docRef = db.collection(COLLECTION_USERS).document(uid)
    val updates =
      mapOf<String, Any?>(
        "fullName" to fullName.trim(),
        "studentId" to studentId.trim().uppercase(),
        "facultyId" to cleanFacultyId,
        "departmentId" to cleanDepartmentId,
        "yearOfStudy" to yearOfStudy,
        "updatedAt" to FieldValue.serverTimestamp(),
      ).filterValues { it != null }.mapValues { it.value as Any }

    try {
      docRef.update(updates).await()
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.UPDATE, docRef.path)
      throw e
    }
  }

  /**
   * Allows a student whose academic registration was `REJECTED` to correct their academic
   * information and resubmit for administrator review, resetting `registrationStatus` to `PENDING`
   * and clearing `rejectionReason`. Students can never self-approve.
   */
  suspend fun resubmitRejectedAcademicProfile(
    fullName: String,
    studentId: String,
    facultyId: String,
    departmentId: String,
    yearOfStudy: Int,
    academicYear: String,
    semester: String,
  ): Result<UserProfile> = runCatching {
    val uid = requireUserId()
    val trimmedName = fullName.trim()
    val normalizedStudentId = studentId.trim().uppercase()
    val trimmedAcademicYear = academicYear.trim()
    val trimmedSemester = semester.trim()

    require(trimmedName.length >= 2) { "Full name must be at least 2 characters." }
    require(normalizedStudentId.startsWith("WCU/") || normalizedStudentId.startsWith("WCU-")) {
      "Student ID must follow official WCU format (e.g., WCU/1420/16)."
    }
    require(facultyId.isNotBlank()) { "Faculty selection is required." }
    require(departmentId.isNotBlank()) { "Department selection is required." }
    require(yearOfStudy in 1..7) { "Year of study must be between 1 and 7." }
    require(trimmedAcademicYear.length in 4..30) { "Academic year is required (e.g., 2026/27)." }
    require(trimmedSemester.length in 2..40) { "Academic semester is required (e.g., Semester I)." }

    val docRef = db.collection(COLLECTION_USERS).document(uid)
    val existingSnap = docRef.get().await()
    val existing =
      existingSnap.toObject(
        UserProfile::class.java,
        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
      ) ?: throw IllegalStateException("Student profile /users/$uid not found.")

    if (!existing.isRegistrationRejected) {
      throw IllegalStateException(
        "Only rejected academic registrations can be corrected and resubmitted."
      )
    }

    val (cleanFacultyId, cleanDepartmentId) =
      validateFacultyAndDepartment(facultyId = facultyId, departmentId = departmentId)

    val updates =
      mapOf<String, Any>(
        "fullName" to trimmedName,
        "studentId" to normalizedStudentId,
        "facultyId" to cleanFacultyId,
        "departmentId" to cleanDepartmentId,
        "yearOfStudy" to yearOfStudy,
        "academicYear" to trimmedAcademicYear,
        "semester" to trimmedSemester,
        "registrationStatus" to UserProfile.STATUS_PENDING,
        "rejectionReason" to "",
        "updatedAt" to FieldValue.serverTimestamp(),
      )

    try {
      docRef.update(updates).await()
      val refreshed = docRef.get().await()
      refreshed.toObject(
        UserProfile::class.java,
        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
      ) ?: existing.copy(
        fullName = trimmedName,
        studentId = normalizedStudentId,
        facultyId = cleanFacultyId,
        departmentId = cleanDepartmentId,
        yearOfStudy = yearOfStudy,
        academicYear = trimmedAcademicYear,
        semester = trimmedSemester,
        registrationStatus = UserProfile.STATUS_PENDING,
        rejectionReason = "",
      )
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.UPDATE, docRef.path)
      throw e
    }
  }

  /**
   * Result of verifying an authenticated Firebase user against the trusted `/admins/{uid}`
   * collection in the named Cloud Firestore database.
   */
  sealed interface AdminAuthorizationResult {
    data class Authorized(val record: AdminAccountRecord) : AdminAuthorizationResult

    data class Denied(
      val reason: String,
      val denialCode: DenialCode,
    ) : AdminAuthorizationResult

    enum class DenialCode {
      NOT_AUTHENTICATED,
      NOT_FOUND,
      UID_MISMATCH,
      INACTIVE,
      INVALID_ROLE,
      INVALID_DEPARTMENT_ASSIGNMENT,
      READ_ERROR,
    }
  }

  /**
   * Verifies the currently authenticated Firebase Auth user against `/admins/{uid}` in Cloud Firestore:
   * 1. Document `/admins/{uid}` must exist.
   * 2. Document `uid` field must match Firebase Auth UID.
   * 3. Document `isActive` field must be explicitly `true`.
   * 4. Document `role` field must be explicitly `super_admin` or `department_admin`.
   * 5. For `department_admin`, `facultyId` and `departmentId` must be non-blank and `/departments/{departmentId}`
   *    must exist, be active, and belong to `facultyId`.
   *
   * Never grants privileges based on email address or client-supplied claims.
   */
  suspend fun verifyAdministratorAuthorization(): Result<AdminAuthorizationResult> = runCatching {
    val currentUser = auth.currentUser
      ?: return@runCatching AdminAuthorizationResult.Denied(
        reason = "No authenticated Firebase session.",
        denialCode = AdminAuthorizationResult.DenialCode.NOT_AUTHENTICATED,
      )
    val authUid = currentUser.uid

    val adminDocRef = db.collection(COLLECTION_ADMINS).document(authUid)
    val adminDocSnapshot =
      try {
        adminDocRef.get().await()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        handleFirestoreError(e, OperationType.GET, adminDocRef.path)
        return@runCatching AdminAuthorizationResult.Denied(
          reason = "Access Denied: Unable to verify administrator authorization record.",
          denialCode = AdminAuthorizationResult.DenialCode.READ_ERROR,
        )
      }

    if (!adminDocSnapshot.exists()) {
      return@runCatching AdminAuthorizationResult.Denied(
        reason =
          "Access Denied: This account is not registered as an authorized Wachemo University administrator.",
        denialCode = AdminAuthorizationResult.DenialCode.NOT_FOUND,
      )
    }

    val docUid = adminDocSnapshot.getString("uid")?.trim().orEmpty()
    if (docUid.isBlank() || docUid != authUid) {
      return@runCatching AdminAuthorizationResult.Denied(
        reason = "Access Denied: Administrator authorization UID mismatch.",
        denialCode = AdminAuthorizationResult.DenialCode.UID_MISMATCH,
      )
    }

    val rawIsActive = adminDocSnapshot.getBoolean("isActive")
    if (rawIsActive != true) {
      return@runCatching AdminAuthorizationResult.Denied(
        reason = "Access Denied: This administrator account is inactive or has been deactivated.",
        denialCode = AdminAuthorizationResult.DenialCode.INACTIVE,
      )
    }

    val rawRole = adminDocSnapshot.getString("role")?.trim().orEmpty()
    if (rawRole != UserProfile.ROLE_SUPER_ADMIN && rawRole != UserProfile.ROLE_DEPARTMENT_ADMIN) {
      return@runCatching AdminAuthorizationResult.Denied(
        reason = "Access Denied: Administrator record does not have a valid role.",
        denialCode = AdminAuthorizationResult.DenialCode.INVALID_ROLE,
      )
    }

    val rawFacultyId = adminDocSnapshot.getString("facultyId")?.trim()?.takeIf { it.isNotBlank() }
    val rawDepartmentId =
      adminDocSnapshot.getString("departmentId")?.trim()?.takeIf { it.isNotBlank() }

    if (rawRole == UserProfile.ROLE_DEPARTMENT_ADMIN) {
      if (rawFacultyId.isNullOrBlank() || rawDepartmentId.isNullOrBlank()) {
        return@runCatching AdminAuthorizationResult.Denied(
          reason =
            "Access Denied: Department Administrator account is missing a valid faculty or department assignment.",
          denialCode = AdminAuthorizationResult.DenialCode.INVALID_DEPARTMENT_ASSIGNMENT,
        )
      }

      val deptDocRef = db.collection(COLLECTION_DEPARTMENTS).document(rawDepartmentId)
      val deptSnapshot =
        try {
          deptDocRef.get().await()
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          handleFirestoreError(e, OperationType.GET, deptDocRef.path)
          null
        }

      val deptFacultyId = deptSnapshot?.getString("facultyId")?.trim().orEmpty()
      val deptActive = deptSnapshot?.getBoolean("isActive") ?: false
      if (deptSnapshot == null || !deptSnapshot.exists() || !deptActive || deptFacultyId != rawFacultyId) {
        return@runCatching AdminAuthorizationResult.Denied(
          reason =
            "Access Denied: Department Administrator's assigned department ($rawDepartmentId) is invalid or inactive.",
          denialCode = AdminAuthorizationResult.DenialCode.INVALID_DEPARTMENT_ASSIGNMENT,
        )
      }
    }

    val parsed =
      adminDocSnapshot.toObject(
        AdminAccountRecord::class.java,
        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
      ) ?: return@runCatching AdminAuthorizationResult.Denied(
        reason = "Access Denied: Malformed administrator record.",
        denialCode = AdminAuthorizationResult.DenialCode.INVALID_ROLE,
      )

    val verifiedRecord =
      parsed.copy(
        uid = docUid,
        role = rawRole,
        facultyId = if (rawRole == UserProfile.ROLE_DEPARTMENT_ADMIN) rawFacultyId else null,
        departmentId = if (rawRole == UserProfile.ROLE_DEPARTMENT_ADMIN) rawDepartmentId else null,
        isActive = true,
      )

    if (!verifiedRecord.isSuperAdmin && !verifiedRecord.isDepartmentAdmin) {
      return@runCatching AdminAuthorizationResult.Denied(
        reason = "Access Denied: Administrator record failed authorization checks.",
        denialCode = AdminAuthorizationResult.DenialCode.INVALID_ROLE,
      )
    }

    AdminAuthorizationResult.Authorized(verifiedRecord)
  }

  /**
   * Resolves the trusted Administrator Authorization Record strictly from `/admins/{uid}`.
   * Returns `null` for missing, inactive, UID-mismatched, or malformed records.
   */
  suspend fun resolveAdminAccountRecord(): Result<AdminAccountRecord?> = runCatching {
    if (auth.currentUser == null) {
      throw IllegalStateException("No authenticated user session.")
    }
    when (val result = verifyAdministratorAuthorization().getOrThrow()) {
      is AdminAuthorizationResult.Authorized -> result.record
      is AdminAuthorizationResult.Denied -> null
    }
  }

  /**
   * Verifies whether the currently authenticated user is an active authorized Wachemo University Administrator
   * (either Super Admin or Department Admin).
   */
  suspend fun verifyAdminAuthorization(): Result<Boolean> = runCatching {
    val adminRecord = resolveAdminAccountRecord().getOrNull()
    adminRecord != null && adminRecord.isActive && (adminRecord.isSuperAdmin || adminRecord.isDepartmentAdmin)
  }

  companion object {
    const val COLLECTION_USERS = "users"
    const val COLLECTION_ADMINS = "admins"
    const val COLLECTION_FACULTIES = "faculties"
    const val COLLECTION_DEPARTMENTS = "departments"
    const val DEFAULT_ACADEMIC_YEAR = "2026/27"
    const val DEFAULT_SEMESTER = "Semester I"
  }
}
