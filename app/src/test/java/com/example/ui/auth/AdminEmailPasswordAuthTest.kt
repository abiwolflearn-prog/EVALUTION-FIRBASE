package com.example.ui.auth

import com.example.base.FirestoreEmulatorTestBase
import com.example.data.model.UserProfile
import com.example.data.repository.AdminManagementRepository
import com.example.data.repository.UserProfileRepository
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Robolectric + Firebase Auth & Firestore Emulator integration test suite covering
 * Administrator Firebase Email/Password authentication, strict `/admins/{uid}` Firestore
 * authorization, negative security cases, and password reset flow.
 */
class AdminEmailPasswordAuthTest : FirestoreEmulatorTestBase() {

  @Test
  fun `1 valid super admin email and password authenticates and resolves super admin session`() =
    runBlocking {
      val suffix = UUID.randomUUID().toString().take(6)
      val superEmail = "super_login_$suffix@wcu.edu.et"
      val superUid = signInVerifiedAdminTestUser(email = superEmail, fullName = "Dr. WCU Super Admin")
      auth.signOut()

      val userRepo = UserProfileRepository(firestore, auth)
      val viewModel = AuthViewModel(repository = userRepo, auth = auth, demoModeEnabled = false)

      val result =
        withTimeout(DEFAULT_TIMEOUT_MS) {
          viewModel.authenticateAndAuthorizeAdmin(superEmail, DEFAULT_PASSWORD)
        }

      assertTrue("Valid Super Admin email/password must succeed", result.isSuccess)
      val record = result.getOrThrow()
      assertEquals(superUid, record.uid)
      assertTrue(record.isSuperAdmin)
      assertFalse(record.isDepartmentAdmin)

      val session = viewModel.sessionState.value
      assertTrue(session is AuthSessionState.AuthenticatedAdmin)
      assertTrue(RoleAccessGuard.canAccessSuperAdminDestination(session, demoModeAllowed = false))
      assertFalse(RoleAccessGuard.canAccessDepartmentAdminDestination(session, demoModeAllowed = false))
      assertEquals(superUid, auth.currentUser?.uid)
    }

  @Test
  fun `2 valid department admin email and password authenticates and verifies department assignment`() =
    runBlocking {
      val suffix = UUID.randomUUID().toString().take(6)
      val facId = "fac_auth_$suffix"
      val deptId = "dep_auth_$suffix"
      val deptAdminEmail = "dept_login_$suffix@wcu.edu.et"

      // Create Firebase Auth account for Department Admin
      val deptAdminUid = signInVerifiedTestUser(deptAdminEmail)

      // Sign in as Super Admin to create Faculty, Department, and Department Admin record
      signInVerifiedAdminTestUser(TEST_SUPER_ADMIN_EMAIL)
      val adminRepo = AdminManagementRepository(firestore, auth)
      withTimeout(DEFAULT_TIMEOUT_MS) {
        adminRepo.upsertFaculty(facId, "College of Engineering", "CET").getOrThrow()
        adminRepo.upsertDepartment(deptId, "Software Engineering", facId, "SE").getOrThrow()
        adminRepo
          .createDepartmentAdminAccount(
            targetUid = deptAdminUid,
            fullName = "Dr. Dept Chair",
            email = deptAdminEmail,
            facultyId = facId,
            departmentId = deptId,
          )
          .getOrThrow()
      }
      auth.signOut()

      val userRepo = UserProfileRepository(firestore, auth)
      val viewModel = AuthViewModel(repository = userRepo, auth = auth, demoModeEnabled = false)

      val result =
        withTimeout(DEFAULT_TIMEOUT_MS) {
          viewModel.authenticateAndAuthorizeAdmin(deptAdminEmail, DEFAULT_PASSWORD)
        }

      assertTrue("Valid Department Admin email/password must succeed", result.isSuccess)
      val record = result.getOrThrow()
      assertEquals(deptAdminUid, record.uid)
      assertTrue(record.isDepartmentAdmin)
      assertFalse(record.isSuperAdmin)
      assertEquals(facId, record.facultyId)
      assertEquals(deptId, record.departmentId)

      val session = viewModel.sessionState.value
      assertTrue(session is AuthSessionState.AuthenticatedAdmin)
      assertTrue(RoleAccessGuard.canAccessDepartmentAdminDestination(session, demoModeAllowed = false))
      assertFalse(RoleAccessGuard.canAccessSuperAdminDestination(session, demoModeAllowed = false))
    }

  @Test
  fun `3 incorrect password fails cleanly without authenticating session`() = runBlocking {
    val suffix = UUID.randomUUID().toString().take(6)
    val superEmail = "wrong_pass_$suffix@wcu.edu.et"
    signInVerifiedAdminTestUser(email = superEmail)
    auth.signOut()

    val userRepo = UserProfileRepository(firestore, auth)
    val viewModel = AuthViewModel(repository = userRepo, auth = auth, demoModeEnabled = false)

    val result =
      withTimeout(DEFAULT_TIMEOUT_MS) {
        viewModel.authenticateAndAuthorizeAdmin(superEmail, "IncorrectPassword999!")
      }

    assertTrue("Incorrect password must fail", result.isFailure)
    assertNull("Firebase user must remain signed out on incorrect password", auth.currentUser)
    assertEquals(AuthSessionState.Unauthenticated, viewModel.sessionState.value)
    val banner = viewModel.feedbackBanner.value
    assertNotNull(banner)
    assertTrue("Feedback banner must indicate error", banner!!.first)
  }

  @Test
  fun `4 nonexistent administrator is rejected and no automatic account is created`() = runBlocking {
    val suffix = UUID.randomUUID().toString().take(6)
    val nonexistentEmail = "ghost_admin_$suffix@wcu.edu.et"

    val userRepo = UserProfileRepository(firestore, auth)
    val viewModel = AuthViewModel(repository = userRepo, auth = auth, demoModeEnabled = false)

    val result =
      withTimeout(DEFAULT_TIMEOUT_MS) {
        viewModel.authenticateAndAuthorizeAdmin(nonexistentEmail, DEFAULT_PASSWORD)
      }

    assertTrue("Nonexistent administrator must be rejected", result.isFailure)
    assertNull("Must not auto-create or sign in nonexistent administrator", auth.currentUser)
    assertEquals(AuthSessionState.Unauthenticated, viewModel.sessionState.value)
    assertTrue(viewModel.feedbackBanner.value?.first == true)
  }

  @Test
  fun `5 inactive administrator is denied and signed out immediately`() = runBlocking {
    val suffix = UUID.randomUUID().toString().take(6)
    val facId = "fac_inact_$suffix"
    val deptId = "dep_inact_$suffix"
    val inactiveEmail = "inactive_admin_$suffix@wcu.edu.et"

    val inactiveUid = signInVerifiedTestUser(inactiveEmail)
    signInVerifiedAdminTestUser(TEST_SUPER_ADMIN_EMAIL)
    val adminRepo = AdminManagementRepository(firestore, auth)
    withTimeout(DEFAULT_TIMEOUT_MS) {
      adminRepo.upsertFaculty(facId, "College of Engineering", "CET").getOrThrow()
      adminRepo.upsertDepartment(deptId, "Computer Science", facId, "CS").getOrThrow()
      adminRepo
        .createDepartmentAdminAccount(
          targetUid = inactiveUid,
          fullName = "Inactive Admin",
          email = inactiveEmail,
          facultyId = facId,
          departmentId = deptId,
        )
        .getOrThrow()
      adminRepo.setAdministratorActiveStatus(inactiveUid, isActive = false).getOrThrow()
    }
    auth.signOut()

    val userRepo = UserProfileRepository(firestore, auth)
    val viewModel = AuthViewModel(repository = userRepo, auth = auth, demoModeEnabled = false)

    val result =
      withTimeout(DEFAULT_TIMEOUT_MS) {
        viewModel.authenticateAndAuthorizeAdmin(inactiveEmail, DEFAULT_PASSWORD)
      }

    assertTrue("Inactive administrator must be denied", result.isFailure)
    assertTrue(result.exceptionOrNull() is SecurityException)
    assertNull("Inactive administrator must be signed out immediately", auth.currentUser)
    assertEquals(AuthSessionState.Unauthenticated, viewModel.sessionState.value)
    assertTrue(
      "Error message should mention inactive/deactivated",
      viewModel.feedbackBanner.value?.second.orEmpty().contains("inactive", ignoreCase = true),
    )
  }

  @Test
  fun `6 student attempting administrator login is rejected and signed out`() = runBlocking {
    val suffix = UUID.randomUUID().toString().take(6)
    val studentEmail = "stu_try_admin_$suffix@wcu.edu.et"
    signInVerifiedTestUser(studentEmail)

    val userRepo = UserProfileRepository(firestore, auth)
    withTimeout(DEFAULT_TIMEOUT_MS) {
      userRepo
        .createStudentProfile(
          fullName = "Student Account",
          email = studentEmail,
          studentId = "WCU/4020/16",
          facultyId = "fac_eng_tech",
          departmentId = "dep_se",
          yearOfStudy = 3,
        )
        .getOrThrow()
    }
    auth.signOut()

    val viewModel = AuthViewModel(repository = userRepo, auth = auth, demoModeEnabled = false)
    val result =
      withTimeout(DEFAULT_TIMEOUT_MS) {
        viewModel.authenticateAndAuthorizeAdmin(studentEmail, DEFAULT_PASSWORD)
      }

    assertTrue("Student must be rejected on Administrator login", result.isFailure)
    assertTrue(result.exceptionOrNull() is SecurityException)
    assertNull("Student session must be signed out after failed admin login", auth.currentUser)
    assertEquals(AuthSessionState.Unauthenticated, viewModel.sessionState.value)
    assertTrue(
      "Error banner should explain student accounts cannot sign in to Administrator Portal",
      viewModel.feedbackBanner.value?.second.orEmpty().contains("Student accounts", ignoreCase = true),
    )
  }

  @Test
  fun `7 unauthorized Firebase Auth account without admins record is rejected and signed out`() =
    runBlocking {
      val suffix = UUID.randomUUID().toString().take(6)
      val unauthorizedEmail = "unauth_user_$suffix@wcu.edu.et"
      signInVerifiedTestUser(unauthorizedEmail)
      auth.signOut()

      val userRepo = UserProfileRepository(firestore, auth)
      val viewModel = AuthViewModel(repository = userRepo, auth = auth, demoModeEnabled = false)

      val result =
        withTimeout(DEFAULT_TIMEOUT_MS) {
          viewModel.authenticateAndAuthorizeAdmin(unauthorizedEmail, DEFAULT_PASSWORD)
        }

      assertTrue("Unauthorized Firebase Auth account must be rejected", result.isFailure)
      assertTrue(result.exceptionOrNull() is SecurityException)
      assertNull("Unauthorized account must be signed out immediately", auth.currentUser)
      assertEquals(AuthSessionState.Unauthenticated, viewModel.sessionState.value)
      assertTrue(viewModel.feedbackBanner.value?.first == true)
    }

  @Test
  fun `8 password reset flow works for administrators and preserves wcu email rule for students`() =
    runBlocking {
      val suffix = UUID.randomUUID().toString().take(6)
      val adminEmail = "reset_admin_$suffix@wcu.edu.et"
      val studentEmail = "reset_student_$suffix@wcu.edu.et"
      signInVerifiedAdminTestUser(adminEmail)
      signInVerifiedTestUser(studentEmail)
      auth.signOut()

      val userRepo = UserProfileRepository(firestore, auth)
      val viewModel = AuthViewModel(repository = userRepo, auth = auth, demoModeEnabled = false)

      // Administrator reset with valid email succeeds
      val adminResetOk =
        withTimeout(DEFAULT_TIMEOUT_MS) {
          viewModel.requestPasswordReset(adminEmail, forRole = UserProfile.ROLE_ADMIN)
        }
      assertTrue("Admin password reset must succeed for registered email", adminResetOk.isSuccess)
      assertEquals(false, viewModel.feedbackBanner.value?.first)

      // Administrator reset with malformed email fails validation
      val adminResetInvalid =
        withTimeout(DEFAULT_TIMEOUT_MS) {
          viewModel.requestPasswordReset("invalid-email-format", forRole = UserProfile.ROLE_ADMIN)
        }
      assertTrue("Malformed email must fail validation", adminResetInvalid.isFailure)
      assertEquals(true, viewModel.feedbackBanner.value?.first)

      // Student password reset continues to enforce @wcu.edu.et exclusively
      val studentNonWcuReset =
        withTimeout(DEFAULT_TIMEOUT_MS) {
          viewModel.requestPasswordReset("external@gmail.com", forRole = UserProfile.ROLE_STUDENT)
        }
      assertTrue("Student reset must still reject non-@wcu.edu.et emails", studentNonWcuReset.isFailure)

      val studentWcuReset =
        withTimeout(DEFAULT_TIMEOUT_MS) {
          viewModel.requestPasswordReset(studentEmail, forRole = UserProfile.ROLE_STUDENT)
        }
      assertTrue("Student reset must succeed for registered @wcu.edu.et email", studentWcuReset.isSuccess)
    }

  @Test
  fun `9 firestore authorization rejects uid mismatch and invalid department assignment`() =
    runBlocking {
      val suffix = UUID.randomUUID().toString().take(6)

      // Case A: /admins/{uid} doc exists, but stored `uid` field does not match Firebase Auth UID
      val mismatchEmail = "uid_mismatch_$suffix@wcu.edu.et"
      val mismatchUid = signInVerifiedTestUser(mismatchEmail)
      seedRawAdminDocumentInEmulator(
        docId = mismatchUid,
        storedUid = "different_uid_value",
        email = mismatchEmail,
        role = UserProfile.ROLE_SUPER_ADMIN,
        facultyId = null,
        departmentId = null,
        isActive = true,
      )
      auth.signOut()

      val userRepo = UserProfileRepository(firestore, auth)
      val viewModel = AuthViewModel(repository = userRepo, auth = auth, demoModeEnabled = false)
      val mismatchResult =
        withTimeout(DEFAULT_TIMEOUT_MS) {
          viewModel.authenticateAndAuthorizeAdmin(mismatchEmail, DEFAULT_PASSWORD)
        }
      assertTrue("UID mismatch in /admins/{uid} must be rejected", mismatchResult.isFailure)
      assertNull("UID mismatch must be signed out immediately", auth.currentUser)

      // Case B: Department Admin points to a non-existent departmentId
      val badDeptEmail = "bad_dept_admin_$suffix@wcu.edu.et"
      val badDeptUid = signInVerifiedTestUser(badDeptEmail)
      seedRawAdminDocumentInEmulator(
        docId = badDeptUid,
        storedUid = badDeptUid,
        email = badDeptEmail,
        role = UserProfile.ROLE_DEPARTMENT_ADMIN,
        facultyId = "fac_missing_$suffix",
        departmentId = "dep_missing_$suffix",
        isActive = true,
      )
      auth.signOut()

      val badDeptResult =
        withTimeout(DEFAULT_TIMEOUT_MS) {
          viewModel.authenticateAndAuthorizeAdmin(badDeptEmail, DEFAULT_PASSWORD)
        }
      assertTrue("Department Admin with invalid department assignment must be rejected", badDeptResult.isFailure)
      assertNull("Invalid department assignment must be signed out immediately", auth.currentUser)
    }

  private suspend fun seedRawAdminDocumentInEmulator(
    docId: String,
    storedUid: String,
    email: String,
    role: String,
    facultyId: String?,
    departmentId: String?,
    isActive: Boolean,
  ) =
    withContext(Dispatchers.IO) {
      val nowIso = Instant.now().minusSeconds(1).toString()
      val fields =
        JSONObject()
          .put("uid", JSONObject().put("stringValue", storedUid))
          .put("fullName", JSONObject().put("stringValue", "Test Admin"))
          .put("email", JSONObject().put("stringValue", email))
          .put("role", JSONObject().put("stringValue", role))
          .put(
            "facultyId",
            if (facultyId == null) JSONObject().put("nullValue", JSONObject.NULL)
            else JSONObject().put("stringValue", facultyId),
          )
          .put(
            "departmentId",
            if (departmentId == null) JSONObject().put("nullValue", JSONObject.NULL)
            else JSONObject().put("stringValue", departmentId),
          )
          .put("isActive", JSONObject().put("booleanValue", isActive))
          .put("createdBy", JSONObject().put("stringValue", "system_bootstrap"))
          .put("createdAt", JSONObject().put("timestampValue", nowIso))
          .put("updatedAt", JSONObject().put("timestampValue", nowIso))

      val updateDoc =
        JSONObject()
          .put("name", "projects/$PROJECT_ID/databases/$databaseId/documents/admins/$docId")
          .put("fields", fields)
      val body =
        JSONObject()
          .put("writes", JSONArray().put(JSONObject().put("update", updateDoc)))
          .toString()

      val url =
        URL(
          "http://$EMULATOR_HOST:$FIRESTORE_PORT/v1/projects/$PROJECT_ID/databases/$databaseId/documents:commit"
        )
      val conn =
        (url.openConnection() as HttpURLConnection).apply {
          requestMethod = "POST"
          doOutput = true
          setRequestProperty("Content-Type", "application/json")
          setRequestProperty("Authorization", "Bearer owner")
        }
      conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
      val code = conn.responseCode
      conn.disconnect()
      check(code in 200..299) { "Failed to seed raw admin doc in emulator (HTTP $code)" }
    }

  private companion object {
    const val DEFAULT_TIMEOUT_MS = 5000L
  }
}
