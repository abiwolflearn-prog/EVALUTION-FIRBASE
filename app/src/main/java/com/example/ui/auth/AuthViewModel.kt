package com.example.ui.auth

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.R
import com.example.data.model.AdminAccountRecord
import com.example.data.model.Department
import com.example.data.model.Faculty
import com.example.data.model.UserProfile
import com.example.data.repository.UserProfileRepository
import com.google.firebase.Firebase
import com.google.firebase.auth.EmailAuthProvider
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.auth.auth
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

sealed interface AuthSessionState {
  data object Loading : AuthSessionState
  data object Unauthenticated : AuthSessionState
  data class NeedsStudentOnboarding(
    val uid: String,
    val email: String,
    val displayName: String,
    val emailVerified: Boolean,
  ) : AuthSessionState
  data class NeedsStudentEmailVerification(
    val uid: String,
    val email: String,
    val profile: UserProfile?,
  ) : AuthSessionState
  data class AuthenticatedStudent(
    val profile: UserProfile,
    val emailVerified: Boolean,
  ) : AuthSessionState
  data class AuthenticatedAdmin(
    val profile: UserProfile,
    val emailVerified: Boolean,
    val adminRecord: AdminAccountRecord =
      AdminAccountRecord(
        uid = profile.uid,
        fullName = profile.fullName,
        email = profile.email,
        role =
          if (profile.role == UserProfile.ROLE_DEPARTMENT_ADMIN) {
            UserProfile.ROLE_DEPARTMENT_ADMIN
          } else {
            UserProfile.ROLE_SUPER_ADMIN
          },
        facultyId = profile.facultyId.takeIf { it.isNotBlank() },
        departmentId = profile.departmentId.takeIf { it.isNotBlank() },
        isActive = profile.isActive,
      ),
  ) : AuthSessionState
}

/**
 * Enforces strict 3-tier role-based navigation graph and destination isolation:
 * - LEVEL 1 (`super_admin`): Accesses ONLY Super Admin destinations inside [AdminNavigationGraph].
 * - LEVEL 2 (`department_admin`): Accesses ONLY Department Admin destinations inside [AdminNavigationGraph];
 *   NEVER accesses Super Admin destinations or Student destinations.
 * - LEVEL 3 (`student`): Accesses ONLY [StudentNavigationGraph] after email verification; NEVER accesses any administrator destination.
 * - Inactive accounts (`isActive == false`) immediately lose access to all authenticated destinations.
 */
object RoleAccessGuard {
  fun canAccessStudentGraph(
    state: AuthSessionState,
  ): Boolean {
    return state is AuthSessionState.AuthenticatedStudent &&
      state.emailVerified &&
      state.profile.isActive &&
      state.profile.role == UserProfile.ROLE_STUDENT &&
      !state.profile.isAdminRole
  }

  fun canAccessApprovedStudentFeatures(
    state: AuthSessionState,
  ): Boolean {
    return state is AuthSessionState.AuthenticatedStudent &&
      canAccessStudentGraph(state) &&
      state.profile.isRegistrationApproved
  }

  fun canAccessSuperAdminDestination(
    state: AuthSessionState,
  ): Boolean {
    return state is AuthSessionState.AuthenticatedAdmin &&
      state.profile.isActive &&
      state.adminRecord.isActive &&
      state.adminRecord.isSuperAdmin &&
      state.profile.isSuperAdminRole &&
      !state.profile.isDepartmentAdminRole &&
      !state.profile.isStudentRole
  }

  fun canAccessDepartmentAdminDestination(
    state: AuthSessionState,
  ): Boolean {
    return state is AuthSessionState.AuthenticatedAdmin &&
      state.profile.isActive &&
      state.adminRecord.isActive &&
      state.adminRecord.isDepartmentAdmin &&
      state.profile.isDepartmentAdminRole &&
      !state.profile.isSuperAdminRole &&
      !state.profile.isStudentRole
  }

  fun canAccessAdminGraph(
    state: AuthSessionState,
  ): Boolean {
    return canAccessSuperAdminDestination(state) ||
      canAccessDepartmentAdminDestination(state)
  }

  fun canExportEvaluationReport(
    state: AuthSessionState,
  ): Boolean {
    return canAccessSuperAdminDestination(state) ||
      canAccessDepartmentAdminDestination(state)
  }
}

class AuthViewModel(
  private val repository: UserProfileRepository,
  private val auth: FirebaseAuth = Firebase.auth,
) : ViewModel() {

  private val _sessionState = MutableStateFlow<AuthSessionState>(AuthSessionState.Loading)
  val sessionState: StateFlow<AuthSessionState> = _sessionState.asStateFlow()

  private val _isBusy = MutableStateFlow(false)
  val isBusy: StateFlow<Boolean> = _isBusy.asStateFlow()

  private val _feedbackBanner = MutableStateFlow<Pair<Boolean, String>?>(null)
  val feedbackBanner: StateFlow<Pair<Boolean, String>?> = _feedbackBanner.asStateFlow()

  private val _clearCredentialSignal = MutableStateFlow(0L)
  val clearCredentialSignal: StateFlow<Long> = _clearCredentialSignal.asStateFlow()

  private val _activeFaculties = MutableStateFlow<List<Faculty>>(emptyList())
  val activeFaculties: StateFlow<List<Faculty>> = _activeFaculties.asStateFlow()

  private val _activeDepartments = MutableStateFlow<List<Department>>(emptyList())
  val activeDepartments: StateFlow<List<Department>> = _activeDepartments.asStateFlow()

  private val _isLoadingFaculties = MutableStateFlow(false)
  val isLoadingFaculties: StateFlow<Boolean> = _isLoadingFaculties.asStateFlow()

  private val _isLoadingDepartments = MutableStateFlow(false)
  val isLoadingDepartments: StateFlow<Boolean> = _isLoadingDepartments.asStateFlow()

  private val _catalogError = MutableStateFlow<String?>(null)
  val catalogError: StateFlow<String?> = _catalogError.asStateFlow()

  private var requestedFacultyId: String = ""
  private var suppressAuthStateListener: Boolean = false

  private val authStateListener = FirebaseAuth.AuthStateListener { firebaseAuth ->
    if (suppressAuthStateListener) return@AuthStateListener
    val currentUser = firebaseAuth.currentUser
    if (currentUser == null) {
      _sessionState.value = AuthSessionState.Unauthenticated
    } else {
      resolveAuthenticatedUserSession(currentUser, requestedRole = null)
    }
  }

  init {
    auth.addAuthStateListener(authStateListener)
  }

  fun clearBanner() {
    _feedbackBanner.value = null
  }

  fun setErrorBanner(message: String) {
    _feedbackBanner.value = true to message
  }

  fun setSuccessBanner(message: String) {
    _feedbackBanner.value = false to message
  }

  /**
   * Loads active faculties from `/faculties` for the Student Registration dropdowns.
   * Uses exact Firestore document IDs and never falls back to hardcoded faculty lists.
   */
  fun loadRegistrationFaculties() {
    viewModelScope.launch {
      _isLoadingFaculties.value = true
      _catalogError.value = null
      repository
        .loadActiveFaculties()
        .onSuccess { faculties ->
          _activeFaculties.value = faculties
          _isLoadingFaculties.value = false
          if (faculties.isEmpty()) {
            requestedFacultyId = ""
            _activeDepartments.value = emptyList()
          }
        }
        .onFailure { error ->
          _activeFaculties.value = emptyList()
          _activeDepartments.value = emptyList()
          _isLoadingFaculties.value = false
          _catalogError.value =
            error.localizedMessage ?: "Unable to load active faculties from Cloud Firestore."
        }
    }
  }

  /**
   * Loads active departments belonging to [facultyId] from `/departments`.
   * Guards against stale responses when the student switches faculties quickly.
   */
  fun loadRegistrationDepartments(facultyId: String) {
    val cleanFacultyId = facultyId.trim()
    requestedFacultyId = cleanFacultyId
    if (cleanFacultyId.isBlank()) {
      _activeDepartments.value = emptyList()
      _isLoadingDepartments.value = false
      return
    }
    viewModelScope.launch {
      _isLoadingDepartments.value = true
      _activeDepartments.value = emptyList()
      _catalogError.value = null
      repository
        .loadActiveDepartmentsForFaculty(cleanFacultyId)
        .onSuccess { departments ->
          if (requestedFacultyId == cleanFacultyId) {
            _activeDepartments.value = departments
            _isLoadingDepartments.value = false
          }
        }
        .onFailure { error ->
          if (requestedFacultyId == cleanFacultyId) {
            _activeDepartments.value = emptyList()
            _isLoadingDepartments.value = false
            _catalogError.value =
              error.localizedMessage ?: "Unable to load active departments for the selected faculty."
          }
        }
    }
  }

  fun signOutCurrentSession() {
    auth.signOut()
    _sessionState.value = AuthSessionState.Unauthenticated
  }

  private fun denyUnauthorizedSession(message: String, clearGoogleCredential: Boolean) {
    _isBusy.value = false
    _feedbackBanner.value = true to message
    auth.signOut()
    if (clearGoogleCredential) {
      _clearCredentialSignal.value = System.currentTimeMillis()
    }
    _sessionState.value = AuthSessionState.Unauthenticated
  }

  fun resolveAuthenticatedUserSession(
    firebaseUser: FirebaseUser,
    requestedRole: String? = null,
  ) {
    viewModelScope.launch {
      _isBusy.value = true
      val uid = firebaseUser.uid
      val hasPasswordProvider =
        firebaseUser.providerData.any { it.providerId == EmailAuthProvider.PROVIDER_ID }
      val signedInWithGoogleOnly =
        firebaseUser.providerData.any { it.providerId == GoogleAuthProvider.PROVIDER_ID } &&
          !hasPasswordProvider

      // Administrators and students authenticate exclusively with Firebase Email & Password.
      if (signedInWithGoogleOnly) {
        denyUnauthorizedSession(
          message =
            "Access Denied: Google Sign-In is disabled. Please sign in with your Firebase Email & Password.",
          clearGoogleCredential = true,
        )
        return@launch
      }

      // Always verify against the trusted Firestore /admins/{uid} record first on login/session restore
      val adminAuthzResult = repository.verifyAdministratorAuthorization().getOrNull()
      val trustedAdminRecord =
        (adminAuthzResult as? UserProfileRepository.AdminAuthorizationResult.Authorized)?.record
      val requestedAdminLogin =
        requestedRole == UserProfile.ROLE_ADMIN ||
          requestedRole == UserProfile.ROLE_SUPER_ADMIN ||
          requestedRole == UserProfile.ROLE_DEPARTMENT_ADMIN

      // 1. Any Administrator login attempt MUST pass full /admins/{uid} verification.
      if (requestedAdminLogin && trustedAdminRecord == null) {
        val denialMessage =
          (adminAuthzResult as? UserProfileRepository.AdminAuthorizationResult.Denied)?.reason
            ?: "Access Denied: Account (${firebaseUser.email ?: uid}) is not authorized as an active administrator in /admins."
        denyUnauthorizedSession(
          message = denialMessage,
          clearGoogleCredential = false,
        )
        return@launch
      }

      val profileResult = repository.getUserProfile(uid)

      profileResult
        .onSuccess { existingProfile ->
          // 2. If user has a trusted active AdminAccountRecord (Super Admin or Department Admin)
          if (trustedAdminRecord != null && trustedAdminRecord.isActive) {
            if (existingProfile != null && !existingProfile.isActive) {
              denyUnauthorizedSession(
                message = "Your Wachemo University administrator account has been deactivated.",
                clearGoogleCredential = true,
              )
              return@onSuccess
            }

            val resolvedRole =
              if (trustedAdminRecord.isDepartmentAdmin) {
                UserProfile.ROLE_DEPARTMENT_ADMIN
              } else {
                UserProfile.ROLE_SUPER_ADMIN
              }

            val resolvedFacultyId =
              if (trustedAdminRecord.isDepartmentAdmin) {
                trustedAdminRecord.facultyId.orEmpty()
              } else {
                "WCU-SUPER-ADMIN"
              }

            val resolvedDepartmentId =
              if (trustedAdminRecord.isDepartmentAdmin) {
                trustedAdminRecord.departmentId.orEmpty()
              } else {
                "UNIVERSITY-WIDE"
              }

            val adminProfile =
              UserProfile(
                id = uid,
                uid = uid,
                fullName =
                  trustedAdminRecord.fullName.ifBlank {
                    existingProfile?.fullName
                      ?: firebaseUser.displayName
                      ?: "WCU Administrator"
                  },
                email = trustedAdminRecord.email.ifBlank { firebaseUser.email.orEmpty() },
                studentId = "",
                role = resolvedRole,
                facultyId = resolvedFacultyId,
                departmentId = resolvedDepartmentId,
                yearOfStudy = 1,
                isActive = true,
              )

            if (requestedRole == UserProfile.ROLE_STUDENT) {
              _feedbackBanner.value =
                false to "Administrator account verified (${resolvedRole.uppercase()}). Redirected to Administrator Portal."
            }

            _sessionState.value =
              AuthSessionState.AuthenticatedAdmin(
                profile = adminProfile,
                emailVerified = firebaseUser.isEmailVerified,
                adminRecord = trustedAdminRecord,
              )
            _isBusy.value = false
            return@onSuccess
          }

          // 3. If existingProfile claims an admin role in /users/{uid} but has NO active trusted /admins/{uid} record,
          // treat as deactivated / unauthorized admin and sign out immediately!
          if (existingProfile != null && existingProfile.isAdminRole) {
            _isBusy.value = false
            _feedbackBanner.value =
              true to "Administrator authorization is inactive or revoked. Session terminated."
            auth.signOut()
            _sessionState.value = AuthSessionState.Unauthenticated
            return@onSuccess
          }

          // 4. Regular Student flow (requires @wcu.edu.et or @gmail.com + verified email before dashboard access)
          val studentEmail = (firebaseUser.email ?: existingProfile?.email).orEmpty().trim().lowercase()
          if (!UserProfile.isAllowedStudentEmail(studentEmail)) {
            _isBusy.value = false
            _feedbackBanner.value =
              true to "Student accounts must use a valid @wcu.edu.et or @gmail.com email address."
            auth.signOut()
            _sessionState.value = AuthSessionState.Unauthenticated
            return@onSuccess
          }

          runCatching { firebaseUser.reload().await() }
          val isVerified = firebaseUser.isEmailVerified
          if (isVerified) {
            runCatching { firebaseUser.getIdToken(true).await() }
          }

          if (!isVerified) {
            _sessionState.value =
              AuthSessionState.NeedsStudentEmailVerification(
                uid = uid,
                email = studentEmail,
                profile = existingProfile,
              )
          } else if (existingProfile == null) {
            _sessionState.value =
              AuthSessionState.NeedsStudentOnboarding(
                uid = uid,
                email = studentEmail,
                displayName = firebaseUser.displayName.orEmpty(),
                emailVerified = true,
              )
          } else if (!existingProfile.isActive) {
            _feedbackBanner.value =
              true to "Your Wachemo University account has been deactivated by an administrator."
            auth.signOut()
            _sessionState.value = AuthSessionState.Unauthenticated
          } else {
            _sessionState.value =
              AuthSessionState.AuthenticatedStudent(
                profile = existingProfile.copy(role = UserProfile.ROLE_STUDENT),
                emailVerified = true,
              )
          }
          _isBusy.value = false
        }
        .onFailure { error ->
          _isBusy.value = false
          _feedbackBanner.value =
            true to (error.localizedMessage ?: "Failed to load user profile from Cloud Firestore.")
        }
    }
  }

  /**
   * Registers a new Wachemo University student using Email & Password ONLY.
   * Enforces:
   * - Valid `@wcu.edu.et` or `@gmail.com` student email
   * - Saves Student ID, Faculty, Department, Academic Year, and Semester to `/users/{uid}`
   * - Defaults `registrationStatus` to `PENDING`
   * - Sends Firebase Email Verification and gates dashboard access until verified
   */
  fun registerStudentWithEmailAndPassword(
    fullName: String,
    email: String,
    password: String,
    confirmPassword: String,
    studentId: String,
    facultyId: String,
    departmentId: String,
    yearOfStudy: Int,
    academicYear: String,
    semester: String,
  ) {
    val trimmedName = fullName.trim()
    val trimmedEmail = email.trim().lowercase()
    val normalizedStudentId = studentId.trim().uppercase()
    val trimmedFacultyId = facultyId.trim()
    val trimmedDepartmentId = departmentId.trim()
    val trimmedAcademicYear = academicYear.trim()
    val trimmedSemester = semester.trim()

    when {
      trimmedName.length < 2 -> {
        _feedbackBanner.value = true to "Please enter your full name (at least 2 characters)."
        return
      }
      !UserProfile.isAllowedStudentEmail(trimmedEmail) -> {
        _feedbackBanner.value =
          true to "Only valid @wcu.edu.et or @gmail.com email addresses are accepted."
        return
      }
      password.length < 6 -> {
        _feedbackBanner.value = true to "Password must be at least 6 characters long."
        return
      }
      password != confirmPassword -> {
        _feedbackBanner.value = true to "Passwords do not match."
        return
      }
      !normalizedStudentId.startsWith("WCU/") && !normalizedStudentId.startsWith("WCU-") -> {
        _feedbackBanner.value =
          true to "Student ID must follow official WCU format (e.g., WCU/1420/16)."
        return
      }
      trimmedFacultyId.isBlank() || trimmedDepartmentId.isBlank() -> {
        _feedbackBanner.value =
          true to "Please select an active Faculty and Department before registering."
        return
      }
      trimmedAcademicYear.length < 4 -> {
        _feedbackBanner.value = true to "Please enter a valid Academic Year (e.g., 2026/27)."
        return
      }
      trimmedSemester.length < 2 -> {
        _feedbackBanner.value = true to "Please select your Academic Semester."
        return
      }
    }

    viewModelScope.launch {
      _isBusy.value = true
      _feedbackBanner.value = null
      suppressAuthStateListener = true
      try {
        // Validate exact faculty/department Firestore relationship BEFORE creating an Auth account.
        val (verifiedFacultyId, verifiedDepartmentId) =
          repository.validateFacultyAndDepartment(
            facultyId = trimmedFacultyId,
            departmentId = trimmedDepartmentId,
          )

        val authResult = auth.createUserWithEmailAndPassword(trimmedEmail, password).await()
        val createdUser =
          authResult.user
            ?: throw IllegalStateException("Firebase account creation did not return a user.")

        val profileResult =
          repository.createStudentProfile(
            fullName = trimmedName,
            email = trimmedEmail,
            studentId = normalizedStudentId,
            facultyId = verifiedFacultyId,
            departmentId = verifiedDepartmentId,
            yearOfStudy = yearOfStudy,
            academicYear = trimmedAcademicYear,
            semester = trimmedSemester,
          )

        val createdProfile =
          profileResult.getOrElse { profileError ->
            runCatching { createdUser.delete().await() }
            auth.signOut()
            throw profileError
          }

        runCatching { createdUser.sendEmailVerification().await() }

        _isBusy.value = false
        _feedbackBanner.value =
          false to
            "Registration saved (Status: PENDING). A verification link has been sent to $trimmedEmail. Verify your email to access your Student Dashboard."
        _sessionState.value =
          AuthSessionState.NeedsStudentEmailVerification(
            uid = createdUser.uid,
            email = trimmedEmail,
            profile = createdProfile,
          )
      } catch (e: Exception) {
        _isBusy.value = false
        _feedbackBanner.value =
          true to formatEmailAuthError(e, "Failed to register student account.")
      } finally {
        suppressAuthStateListener = false
      }
    }
  }

  /**
   * Authenticates a student using Email & Password ONLY (`@wcu.edu.et` or `@gmail.com`).
   * Blocks Student Dashboard access until Firebase Email Verification is complete.
   */
  fun loginStudentWithEmailAndPassword(
    email: String,
    password: String,
  ) {
    val trimmedEmail = email.trim().lowercase()
    if (!UserProfile.isAllowedStudentEmail(trimmedEmail)) {
      _feedbackBanner.value =
        true to "Student sign-in accepts only valid @wcu.edu.et or @gmail.com email addresses."
      return
    }
    if (password.isEmpty()) {
      _feedbackBanner.value = true to "Please enter your password."
      return
    }

    viewModelScope.launch {
      _isBusy.value = true
      _feedbackBanner.value = null
      suppressAuthStateListener = true
      try {
        val authResult = auth.signInWithEmailAndPassword(trimmedEmail, password).await()
        val user =
          authResult.user
            ?: throw IllegalStateException("Sign-in succeeded without a Firebase user session.")

        // Ensure administrator accounts continue using the dedicated Administrator portal flow
        val trustedAdmin = repository.resolveAdminAccountRecord().getOrNull()
        if (trustedAdmin != null && trustedAdmin.isActive) {
          _isBusy.value = false
          resolveAuthenticatedUserSession(user, UserProfile.ROLE_STUDENT)
          return@launch
        }

        runCatching { user.reload().await() }
        val existingProfile = repository.getUserProfile(user.uid).getOrNull()

        if (!user.isEmailVerified) {
          _isBusy.value = false
          _feedbackBanner.value =
            true to
              "Email verification required. Please check your $trimmedEmail inbox and click the verification link before continuing."
          _sessionState.value =
            AuthSessionState.NeedsStudentEmailVerification(
              uid = user.uid,
              email = trimmedEmail,
              profile = existingProfile,
            )
          return@launch
        }

        runCatching { user.getIdToken(true).await() }

        if (existingProfile == null) {
          _sessionState.value =
            AuthSessionState.NeedsStudentOnboarding(
              uid = user.uid,
              email = trimmedEmail,
              displayName = user.displayName.orEmpty(),
              emailVerified = true,
            )
        } else if (!existingProfile.isActive) {
          _feedbackBanner.value =
            true to "Your Wachemo University account has been deactivated by an administrator."
          auth.signOut()
          _sessionState.value = AuthSessionState.Unauthenticated
        } else {
          _sessionState.value =
            AuthSessionState.AuthenticatedStudent(
              profile = existingProfile.copy(role = UserProfile.ROLE_STUDENT),
              emailVerified = true,
            )
        }
        _isBusy.value = false
      } catch (e: Exception) {
        _isBusy.value = false
        _feedbackBanner.value =
          true to formatEmailAuthError(e, "Invalid student email or password.")
      } finally {
        suppressAuthStateListener = false
      }
    }
  }

  /**
   * Reloads the current Firebase Auth user to check if the student has clicked the verification link.
   * Grants basic Student Dashboard access immediately once verified.
   */
  fun refreshEmailVerificationStatus() {
    val user = auth.currentUser
    if (user == null) {
      _sessionState.value = AuthSessionState.Unauthenticated
      return
    }
    viewModelScope.launch {
      _isBusy.value = true
      _feedbackBanner.value = null
      try {
        user.reload().await()
        if (user.isEmailVerified) {
          runCatching { user.getIdToken(true).await() }
          _feedbackBanner.value =
            false to "Email verified! Opening your Wachemo University Student Dashboard."
          resolveAuthenticatedUserSession(user, UserProfile.ROLE_STUDENT)
        } else {
          _isBusy.value = false
          _feedbackBanner.value =
            true to
              "Email (${user.email}) is not verified yet. Please click the link in your inbox, then tap 'I Have Verified My Email'."
        }
      } catch (e: Exception) {
        _isBusy.value = false
        _feedbackBanner.value =
          true to (e.localizedMessage ?: "Unable to check email verification status.")
      }
    }
  }

  /**
   * Authenticates an administrator using Firebase Email & Password ONLY (`signInWithEmailAndPassword`).
   * Never creates administrator accounts automatically and never grants privileges based on email alone.
   * After Firebase Auth succeeds, verifies `/admins/{uid}` existence, UID match, `isActive == true`,
   * valid role (`super_admin` or `department_admin`), and valid department assignment for Department Admins.
   * Rejects and immediately signs out unauthorized, inactive, or student accounts.
   */
  fun loginAdminWithEmailAndPassword(
    email: String,
    password: String,
  ) {
    viewModelScope.launch {
      authenticateAndAuthorizeAdmin(email = email, password = password)
    }
  }

  suspend fun authenticateAndAuthorizeAdmin(
    email: String,
    password: String,
  ): Result<AdminAccountRecord> {
    val trimmedEmail = email.trim().lowercase()
    when {
      trimmedEmail.isBlank() -> {
        val msg = "Please enter your administrator email address."
        _feedbackBanner.value = true to msg
        return Result.failure(IllegalArgumentException(msg))
      }
      !isValidEmailAddress(trimmedEmail) -> {
        val msg = "Please enter a valid institutional email address (e.g., admin.name@wcu.edu.et)."
        _feedbackBanner.value = true to msg
        return Result.failure(IllegalArgumentException(msg))
      }
      password.isBlank() -> {
        val msg = "Please enter your password."
        _feedbackBanner.value = true to msg
        return Result.failure(IllegalArgumentException(msg))
      }
    }

    _isBusy.value = true
    _feedbackBanner.value = null
    suppressAuthStateListener = true
    return try {
      val authResult = auth.signInWithEmailAndPassword(trimmedEmail, password).await()
      val user =
        authResult.user
          ?: throw IllegalStateException("Sign-in succeeded without a Firebase user session.")
      val uid = user.uid

      when (val authz = repository.verifyAdministratorAuthorization().getOrThrow()) {
        is UserProfileRepository.AdminAuthorizationResult.Authorized -> {
          val record = authz.record
          val existingProfile = repository.getUserProfile(uid).getOrNull()
          if (existingProfile != null && !existingProfile.isActive) {
            val msg = "Access Denied: Your Wachemo University administrator account has been deactivated."
            denyUnauthorizedSession(msg, clearGoogleCredential = false)
            return Result.failure(SecurityException(msg))
          }

          val resolvedRole =
            if (record.isDepartmentAdmin) {
              UserProfile.ROLE_DEPARTMENT_ADMIN
            } else {
              UserProfile.ROLE_SUPER_ADMIN
            }
          val resolvedFacultyId =
            if (record.isDepartmentAdmin) record.facultyId.orEmpty() else "WCU-SUPER-ADMIN"
          val resolvedDepartmentId =
            if (record.isDepartmentAdmin) record.departmentId.orEmpty() else "UNIVERSITY-WIDE"

          val adminProfile =
            UserProfile(
              id = uid,
              uid = uid,
              fullName =
                record.fullName.ifBlank {
                  existingProfile?.fullName ?: user.displayName ?: "WCU Administrator"
                },
              email = record.email.ifBlank { user.email.orEmpty() },
              studentId = "",
              role = resolvedRole,
              facultyId = resolvedFacultyId,
              departmentId = resolvedDepartmentId,
              yearOfStudy = 1,
              isActive = true,
            )

          _sessionState.value =
            AuthSessionState.AuthenticatedAdmin(
              profile = adminProfile,
              emailVerified = user.isEmailVerified,
              adminRecord = record,
            )
          _isBusy.value = false
          Result.success(record)
        }

        is UserProfileRepository.AdminAuthorizationResult.Denied -> {
          val denialMessage =
            if (authz.denialCode == UserProfileRepository.AdminAuthorizationResult.DenialCode.NOT_FOUND) {
              val existingProfile = repository.getUserProfile(uid).getOrNull()
              if (existingProfile != null && existingProfile.isStudentRole) {
                "Access Denied: Student accounts cannot sign in to the Administrator Portal. Please use Student Portal Sign In."
              } else {
                authz.reason
              }
            } else {
              authz.reason
            }
          denyUnauthorizedSession(denialMessage, clearGoogleCredential = false)
          Result.failure(SecurityException(denialMessage))
        }
      }
    } catch (e: Exception) {
      if (_sessionState.value !is AuthSessionState.AuthenticatedAdmin) {
        runCatching { auth.signOut() }
        _sessionState.value = AuthSessionState.Unauthenticated
      }
      _isBusy.value = false
      val friendlyError = formatAdminEmailAuthError(e)
      _feedbackBanner.value = true to friendlyError
      Result.failure(e)
    } finally {
      suppressAuthStateListener = false
    }
  }

  private fun formatAdminEmailAuthError(error: Exception): String {
    val authException = error as? FirebaseAuthException
    val message = error.localizedMessage.orEmpty()
    val isInvalidCredential =
      authException?.errorCode in setOf(
        "ERROR_INVALID_CREDENTIAL",
        "ERROR_WRONG_PASSWORD",
        "ERROR_USER_NOT_FOUND",
      ) || message.contains("incorrect, malformed or has expired", ignoreCase = true)
    return when {
      authException?.errorCode == "ERROR_OPERATION_NOT_ALLOWED" ->
        "Email/Password sign-in is disabled in Firebase Console. Enable Authentication → Sign-in method → Email/Password."
      isInvalidCredential ->
        "Incorrect administrator email or password, or no password has been set for this account yet. Double-check your email and password or tap Forgot Password to reset it."
      authException?.errorCode == "ERROR_INVALID_EMAIL" ->
        "The email address format is invalid. Please enter a valid administrator email."
      authException?.errorCode == "ERROR_USER_DISABLED" ->
        "This Firebase administrator account has been disabled."
      authException?.errorCode == "ERROR_TOO_MANY_REQUESTS" ->
        "Too many failed sign-in attempts. Please wait a few minutes or reset your password."
      else -> error.localizedMessage ?: "Administrator authentication failed. Please try again."
    }
  }

  private fun formatEmailAuthError(error: Exception, fallback: String): String {
    val authException = error as? FirebaseAuthException
    val message = error.localizedMessage.orEmpty()
    val isInvalidCredential =
      authException?.errorCode in setOf(
        "ERROR_INVALID_CREDENTIAL",
        "ERROR_WRONG_PASSWORD",
        "ERROR_USER_NOT_FOUND",
      ) || message.contains("incorrect, malformed or has expired", ignoreCase = true)
    return when {
      authException?.errorCode == "ERROR_OPERATION_NOT_ALLOWED" ->
        "Email/Password sign-in is disabled in Firebase Console. Enable Authentication → Sign-in method → Email/Password for project gen-lang-client-0559010770."
      authException?.errorCode == "ERROR_EMAIL_ALREADY_IN_USE" ->
        "This email address is already registered. Please sign in or reset your password."
      isInvalidCredential ->
        "Incorrect email or password, or no account exists with this email. Double-check your credentials, create a new student account, or tap Forgot Password."
      authException?.errorCode == "ERROR_INVALID_EMAIL" ->
        "The email address format is invalid. Please enter a valid email address."
      authException?.errorCode == "ERROR_USER_DISABLED" ->
        "This Firebase account has been disabled. Please contact an administrator."
      authException?.errorCode == "ERROR_TOO_MANY_REQUESTS" ->
        "Too many failed sign-in attempts. Please wait a few minutes or reset your password."
      authException?.errorCode == "ERROR_WEAK_PASSWORD" ->
        "Password is too weak. Please choose a stronger password (at least 6 characters)."
      else -> error.localizedMessage ?: fallback
    }
  }

  fun completeStudentRegistration(
    fullName: String,
    email: String,
    studentId: String,
    facultyId: String,
    departmentId: String,
    yearOfStudy: Int,
    academicYear: String = UserProfileRepository.DEFAULT_ACADEMIC_YEAR,
    semester: String = UserProfileRepository.DEFAULT_SEMESTER,
  ) {
    viewModelScope.launch {
      _isBusy.value = true
      _feedbackBanner.value = null

      val isAdmin = repository.verifyAdminAuthorization().getOrDefault(false)
      if (isAdmin) {
        _isBusy.value = false
        _feedbackBanner.value =
          true to "Administrator accounts cannot register as students or acquire student permissions."
        return@launch
      }

      val result =
        repository.createStudentProfile(
          fullName = fullName,
          email = email,
          studentId = studentId,
          facultyId = facultyId.trim(),
          departmentId = departmentId.trim(),
          yearOfStudy = yearOfStudy,
          academicYear = academicYear,
          semester = semester,
        )

      result
        .onSuccess { createdProfile ->
          _isBusy.value = false
          val user = auth.currentUser
          val isVerified = user?.isEmailVerified == true
          if (isVerified) {
            _feedbackBanner.value =
              false to "Student profile (${createdProfile.studentId}) saved (Status: PENDING approval)."
            _sessionState.value =
              AuthSessionState.AuthenticatedStudent(
                profile = createdProfile,
                emailVerified = true,
              )
          } else {
            runCatching { user?.sendEmailVerification()?.await() }
            _feedbackBanner.value =
              false to "Student profile saved. Please verify your email (${createdProfile.email}) to continue."
            _sessionState.value =
              AuthSessionState.NeedsStudentEmailVerification(
                uid = createdProfile.uid,
                email = createdProfile.email,
                profile = createdProfile,
              )
          }
        }
        .onFailure { error ->
          _isBusy.value = false
          _feedbackBanner.value =
            true to (error.localizedMessage ?: "Failed to register student profile.")
        }
    }
  }

  fun sendPasswordResetEmail(
    email: String,
    forRole: String = UserProfile.ROLE_STUDENT,
  ) {
    viewModelScope.launch {
      requestPasswordReset(email = email, forRole = forRole)
    }
  }

  suspend fun requestPasswordReset(
    email: String,
    forRole: String = UserProfile.ROLE_STUDENT,
  ): Result<Unit> {
    val trimmed = email.trim().lowercase()
    val isAdminPortal =
      forRole == UserProfile.ROLE_ADMIN ||
        forRole == UserProfile.ROLE_SUPER_ADMIN ||
        forRole == UserProfile.ROLE_DEPARTMENT_ADMIN

    if (isAdminPortal) {
      if (!isValidEmailAddress(trimmed)) {
        val msg = "Please enter a valid registered administrator email address."
        _feedbackBanner.value = true to msg
        return Result.failure(IllegalArgumentException(msg))
      }
    } else if (!UserProfile.isAllowedStudentEmail(trimmed)) {
      val msg = "Please enter a registered student email ending in @wcu.edu.et or @gmail.com."
      _feedbackBanner.value = true to msg
      return Result.failure(IllegalArgumentException(msg))
    }

    _isBusy.value = true
    _feedbackBanner.value = null
    return try {
      auth.sendPasswordResetEmail(trimmed).await()
      _isBusy.value = false
      _feedbackBanner.value =
        false to "Password reset instructions sent to $trimmed via Firebase Authentication."
      Result.success(Unit)
    } catch (e: Exception) {
      _isBusy.value = false
      val errorMsg = e.localizedMessage ?: "Failed to send password reset email."
      _feedbackBanner.value = true to errorMsg
      Result.failure(e)
    }
  }

  fun sendEmailVerification() {
    val user = auth.currentUser ?: return
    viewModelScope.launch {
      _isBusy.value = true
      try {
        user.sendEmailVerification().await()
        _isBusy.value = false
        _feedbackBanner.value =
          false to "Verification email sent to ${user.email}. Please check your inbox and spam folder."
      } catch (e: Exception) {
        _isBusy.value = false
        _feedbackBanner.value =
          true to (e.localizedMessage ?: "Could not send verification email.")
      }
    }
  }

  override fun onCleared() {
    super.onCleared()
    auth.removeAuthStateListener(authStateListener)
  }

  companion object {
    private val EMAIL_REGEX = Regex("^[A-Za-z0-9+_.-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$")

    fun isValidEmailAddress(email: String): Boolean = EMAIL_REGEX.matches(email.trim())

    val Factory = viewModelFactory {
      initializer {
        val app =
          checkNotNull(this[APPLICATION_KEY]) {
            "APPLICATION_KEY missing from CreationExtras"
          }
        val databaseId = app.getString(R.string.firestore_database_id)
        val db = FirebaseFirestore.getInstance(databaseId)
        AuthViewModel(UserProfileRepository(db))
      }
    }
  }
}
