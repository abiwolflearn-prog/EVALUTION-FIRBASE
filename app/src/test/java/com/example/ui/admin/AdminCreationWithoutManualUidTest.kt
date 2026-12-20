package com.example.ui.admin

import com.example.base.FirestoreEmulatorTestBase
import com.example.data.model.AdminAccountRecord
import com.example.data.model.UserProfile
import com.example.data.remote.BackendFunctionUnavailableException
import com.example.data.remote.DepartmentAdminProvisioningGateway
import com.example.data.remote.DepartmentAdminProvisioningResult
import com.example.data.remote.SecondaryAuthAccountCreator
import com.example.data.remote.SecondaryAuthProvisionOutcome
import com.example.data.remote.SecondaryFirebaseAuthAccountCreator
import com.example.data.repository.AdminManagementRepository
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import java.util.UUID
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies administrator creation without manual Firebase Auth UID entry:
 * - Repository and ViewModel invoke the backend provisioning gateway with name, email,
 *   facultyId, and departmentId only (no manual UID).
 * - Backend-generated UID is linked to `/admins/{uid}` and surfaced cleanly in UI state.
 * - Existing Auth accounts and duplicate admin emails are handled safely without duplicates.
 * - Unauthorized (non-Super-Admin) callers are strictly blocked.
 */
class AdminCreationWithoutManualUidTest : FirestoreEmulatorTestBase() {

  private class FakeBackendProvisioningGateway(
    private val handler:
      suspend (fullName: String, email: String, facultyId: String, departmentId: String) -> DepartmentAdminProvisioningResult,
  ) : DepartmentAdminProvisioningGateway {
    var invocationCount: Int = 0
      private set

    override suspend fun provisionDepartmentAdmin(
      fullName: String,
      email: String,
      facultyId: String,
      departmentId: String,
    ): DepartmentAdminProvisioningResult {
      invocationCount += 1
      return handler(fullName, email, facultyId, departmentId)
    }
  }

  @Test
  fun `1 super admin creates department admin without manual UID and backend links generated UID`() =
    runBlocking {
      val suffix = UUID.randomUUID().toString().take(6)
      val facId = "fac_auto_$suffix"
      val deptId = "dep_auto_$suffix"
      val newAdminEmail = "new_chair_$suffix@wcu.edu.et"

      val superAdminUid = signInVerifiedAdminTestUser("super_auto_$suffix@wcu.edu.et")

      // Seed valid faculty & department
      val seedRepo = AdminManagementRepository(firestore, auth)
      withTimeout(DEFAULT_TIMEOUT_MS) {
        seedRepo.upsertFaculty(facId, "College of Engineering", "CET").getOrThrow()
        seedRepo.upsertDepartment(deptId, "Software Engineering", facId, "SE").getOrThrow()
      }

      // Simulate the privileged backend creating a Firebase Auth user + returning its UID
      val backendGeneratedUid = "backend_auth_uid_$suffix"
      val fakeGateway =
        FakeBackendProvisioningGateway { fullName, email, fId, dId ->
          // Backend Admin SDK links the newly created UID to /admins/{uid}
          val createdRecord =
            seedRepo
              .createDepartmentAdminAccount(
                targetUid = backendGeneratedUid,
                fullName = fullName,
                email = email,
                facultyId = fId,
                departmentId = dId,
              )
              .getOrThrow()
          DepartmentAdminProvisioningResult(
            record = createdRecord,
            authAccountCreated = true,
          )
        }

      val repo = AdminManagementRepository(firestore, auth, provisioningGateway = fakeGateway)
      val result =
        withTimeout(DEFAULT_TIMEOUT_MS) {
          repo.provisionDepartmentAdmin(
            fullName = "Dr. Mekdes Tadesse",
            email = newAdminEmail.uppercase(),
            facultyId = facId,
            departmentId = deptId,
          )
        }

      assertTrue("Super Admin provisioning without manual UID must succeed", result.isSuccess)
      assertEquals(1, fakeGateway.invocationCount)

      val provisioned = result.getOrThrow()
      assertTrue(provisioned.authAccountCreated)
      assertEquals(backendGeneratedUid, provisioned.record.uid)
      assertEquals(newAdminEmail, provisioned.record.email)
      assertEquals(UserProfile.ROLE_DEPARTMENT_ADMIN, provisioned.record.role)
      assertEquals(facId, provisioned.record.facultyId)
      assertEquals(deptId, provisioned.record.departmentId)
      assertEquals(superAdminUid, provisioned.record.createdBy)
      assertTrue(provisioned.record.isActive)
    }

  @Test
  fun `2 viewModel surfaces distinct success messages for new vs existing Firebase Auth accounts and errors for duplicates`() =
    runBlocking {
      val suffix = UUID.randomUUID().toString().take(6)
      val superAdminUid = signInVerifiedAdminTestUser("super_vm_$suffix@wcu.edu.et")
      val superProfile =
        UserProfile(
          uid = superAdminUid,
          fullName = "WCU Super Admin",
          email = "super_vm_$suffix@wcu.edu.et",
          role = UserProfile.ROLE_SUPER_ADMIN,
        )

      val seenEmails = mutableSetOf<String>()
      var nextAuthCreated = true
      val fakeGateway =
        FakeBackendProvisioningGateway { fullName, email, facId, deptId ->
          if (!seenEmails.add(email)) {
            throw IllegalStateException("An administrator account already exists for $email.")
          }
          val record =
            AdminAccountRecord(
              uid = "srv_uid_${seenEmails.size}_$suffix",
              fullName = fullName,
              email = email,
              role = UserProfile.ROLE_DEPARTMENT_ADMIN,
              facultyId = facId,
              departmentId = deptId,
              isActive = true,
              createdBy = superAdminUid,
            )
          DepartmentAdminProvisioningResult(
            record = record,
            authAccountCreated = nextAuthCreated,
          )
        }

      val repo = AdminManagementRepository(firestore, auth, provisioningGateway = fakeGateway)
      val viewModel = AdminManagementViewModel(repository = repo, demoModeEnabled = false)

      // A. Brand-new Firebase Auth account created
      var clearedOnSuccess = false
      viewModel.createDepartmentAdmin(
        fullName = "Dr. New Admin",
        email = "brandnew_$suffix@wcu.edu.et",
        facultyId = "fac_eng_tech",
        departmentId = "dep_se",
        adminProfile = superProfile,
        onSuccess = { clearedOnSuccess = true },
      )
      withTimeout(DEFAULT_TIMEOUT_MS) {
        while (viewModel.actionBanner.value == null) delay(25)
      }
      assertTrue("onSuccess callback must fire on successful creation", clearedOnSuccess)
      val newAccountBanner = viewModel.actionBanner.value
      assertNotNull(newAccountBanner)
      assertFalse("Banner must indicate success", newAccountBanner!!.first)
      assertTrue(newAccountBanner.second.contains("Forgot Password"))

      // B. Existing Firebase Auth account safely linked
      nextAuthCreated = false
      viewModel.clearActionBanner()
      viewModel.createDepartmentAdmin(
        fullName = "Dr. Existing Auth",
        email = "existing_auth_$suffix@wcu.edu.et",
        facultyId = "fac_eng_tech",
        departmentId = "dep_cs",
        adminProfile = superProfile,
      )
      withTimeout(DEFAULT_TIMEOUT_MS) {
        while (viewModel.actionBanner.value == null) delay(25)
      }
      val linkedBanner = viewModel.actionBanner.value
      assertNotNull(linkedBanner)
      assertFalse("Banner must indicate success", linkedBanner!!.first)
      assertTrue(linkedBanner.second.contains("Existing Firebase account"))

      // C. Duplicate email safely rejected with clear error banner
      var clearedOnDuplicate = false
      viewModel.clearActionBanner()
      viewModel.createDepartmentAdmin(
        fullName = "Dr. Duplicate",
        email = "brandnew_$suffix@wcu.edu.et",
        facultyId = "fac_eng_tech",
        departmentId = "dep_se",
        adminProfile = superProfile,
        onSuccess = { clearedOnDuplicate = true },
      )
      withTimeout(DEFAULT_TIMEOUT_MS) {
        while (viewModel.actionBanner.value == null) delay(25)
      }
      assertFalse("onSuccess must NOT fire on duplicate error", clearedOnDuplicate)
      val dupBanner = viewModel.actionBanner.value
      assertNotNull(dupBanner)
      assertTrue("Duplicate attempt must display an error banner", dupBanner!!.first)
      assertTrue(dupBanner.second.contains("already exists"))
    }

  @Test
  fun `3 unauthorized student and department admin callers cannot provision administrators`() =
    runBlocking {
      val suffix = UUID.randomUUID().toString().take(6)
      val facId = "fac_unauth_$suffix"
      val deptId = "dep_unauth_$suffix"
      val deptEmail = "dept_caller_$suffix@wcu.edu.et"

      val deptUid = signInVerifiedTestUser(deptEmail)
      signInVerifiedAdminTestUser("super_seed_$suffix@wcu.edu.et")
      val seedRepo = AdminManagementRepository(firestore, auth)
      withTimeout(DEFAULT_TIMEOUT_MS) {
        seedRepo.upsertFaculty(facId, "College of Computing", "CC").getOrThrow()
        seedRepo.upsertDepartment(deptId, "Computer Science", facId, "CS").getOrThrow()
        seedRepo
          .createDepartmentAdminAccount(
            targetUid = deptUid,
            fullName = "Dept Caller",
            email = deptEmail,
            facultyId = facId,
            departmentId = deptId,
          )
          .getOrThrow()
      }

      val fakeGateway =
        FakeBackendProvisioningGateway { _, _, _, _ ->
          throw AssertionError("Backend gateway must never be invoked for unauthorized callers")
        }

      // 1. Department Admin attempts to create another administrator -> MUST FAIL
      auth.signOut()
      signInVerifiedTestUser(deptEmail)
      val deptCallerRepo = AdminManagementRepository(firestore, auth, provisioningGateway = fakeGateway)
      val deptAttempt =
        withTimeout(DEFAULT_TIMEOUT_MS) {
          deptCallerRepo.provisionDepartmentAdmin(
            fullName = "Illegal Admin",
            email = "illegal_$suffix@wcu.edu.et",
            facultyId = facId,
            departmentId = deptId,
          )
        }
      assertTrue("Department Admin must be blocked from creating admins", deptAttempt.isFailure)
      assertTrue(deptAttempt.exceptionOrNull() is SecurityException)
      assertEquals(0, fakeGateway.invocationCount)

      // 2. Regular student attempts to create an administrator -> MUST FAIL
      auth.signOut()
      signInVerifiedTestUser("student_caller_$suffix@wcu.edu.et")
      val studentCallerRepo = AdminManagementRepository(firestore, auth, provisioningGateway = fakeGateway)
      val studentAttempt =
        withTimeout(DEFAULT_TIMEOUT_MS) {
          studentCallerRepo.provisionDepartmentAdmin(
            fullName = "Self Promoted Student",
            email = "student_caller_$suffix@wcu.edu.et",
            facultyId = facId,
            departmentId = deptId,
          )
        }
      assertTrue("Student must be blocked from creating admins", studentAttempt.isFailure)
      assertTrue(studentAttempt.exceptionOrNull() is SecurityException)
      assertEquals(0, fakeGateway.invocationCount)

      // 3. Unauthenticated caller -> MUST FAIL
      auth.signOut()
      val anonAttempt =
        withTimeout(DEFAULT_TIMEOUT_MS) {
          studentCallerRepo.provisionDepartmentAdmin(
            fullName = "Anon Caller",
            email = "anon_$suffix@wcu.edu.et",
            facultyId = facId,
            departmentId = deptId,
          )
        }
      assertTrue("Unauthenticated caller must be blocked", anonAttempt.isFailure)
      assertEquals(0, fakeGateway.invocationCount)
    }

  @Test
  fun `4 spark fallback creates real auth account via isolated secondary app without replacing super admin session and prevents duplicates`() =
    runBlocking {
      val suffix = UUID.randomUUID().toString().take(6)
      val facId = "fac_spark_$suffix"
      val deptId = "dep_spark_$suffix"
      val newAdminEmail = "spark_chair_$suffix@wcu.edu.et"
      val existingUserEmail = "existing_user_$suffix@wcu.edu.et"

      // Pre-create an existing Auth + /users profile to verify safe reuse without duplicates
      val existingUserUid = signInVerifiedTestUser(existingUserEmail)
      withTimeout(DEFAULT_TIMEOUT_MS) {
        firestore
          .collection("users")
          .document(existingUserUid)
          .set(
            mapOf(
              "uid" to existingUserUid,
              "fullName" to "Existing Faculty Member",
              "email" to existingUserEmail,
              "studentId" to "WCU/0001/16",
              "role" to UserProfile.ROLE_STUDENT,
              "facultyId" to facId,
              "departmentId" to deptId,
              "academicYear" to "2026/27",
              "semester" to "Semester I",
              "registrationStatus" to UserProfile.STATUS_PENDING,
              "rejectionReason" to "",
              "isActive" to true,
              "createdAt" to FieldValue.serverTimestamp(),
              "updatedAt" to FieldValue.serverTimestamp(),
            )
          )
          .await()
      }

      // Sign in as active Super Admin and seed valid faculty/department
      val superAdminUid = signInVerifiedAdminTestUser("super_spark_$suffix@wcu.edu.et")
      val seedRepo = AdminManagementRepository(firestore, auth)
      withTimeout(DEFAULT_TIMEOUT_MS) {
        seedRepo.upsertFaculty(facId, "College of Engineering", "CET").getOrThrow()
        seedRepo.upsertDepartment(deptId, "Software Engineering", facId, "SE").getOrThrow()
      }

      // Simulate Spark plan: Cloud Function is unavailable / not deployed
      val sparkUnavailableGateway =
        FakeBackendProvisioningGateway { _, _, _, _ ->
          throw BackendFunctionUnavailableException("provisionDepartmentAdmin is not deployed")
        }

      // Wire real secondary FirebaseApp to the local Firebase Auth Emulator
      val secondaryAppName = "${SecondaryFirebaseAuthAccountCreator.SECONDARY_APP_NAME}_$suffix"
      val secondaryCreator =
        SecondaryFirebaseAuthAccountCreator(
          secondaryAuthProvider = {
            val primaryApp = FirebaseApp.getInstance()
            val appContext = primaryApp.applicationContext
            val existingApp =
              FirebaseApp.getApps(appContext).firstOrNull { it.name == secondaryAppName }
            if (existingApp != null) {
              FirebaseAuth.getInstance(existingApp)
            } else {
              val createdApp =
                FirebaseApp.initializeApp(
                  appContext,
                  primaryApp.options,
                  secondaryAppName,
                )
              FirebaseAuth.getInstance(createdApp).apply { useEmulator("127.0.0.1", 9099) }
            }
          }
        )

      try {
        val repo =
          AdminManagementRepository(
            db = firestore,
            auth = auth,
            provisioningGateway = sparkUnavailableGateway,
            secondaryAuthAccountCreator = secondaryCreator,
          )

        // A. Brand-new Department Admin created on Spark without Cloud Functions or manual UID
        val createdResult =
          withTimeout(DEFAULT_TIMEOUT_MS) {
            repo.provisionDepartmentAdmin(
              fullName = "Dr. Hana Girma",
              email = newAdminEmail,
              facultyId = facId,
              departmentId = deptId,
            )
          }
        assertTrue(
          "Spark fallback must succeed without Blaze Cloud Functions: ${createdResult.exceptionOrNull()}",
          createdResult.isSuccess,
        )
        val provisioned = createdResult.getOrThrow()
        assertTrue("Must report authAccountCreated=true for brand-new email", provisioned.authAccountCreated)
        assertTrue("Must receive a real non-blank Firebase Auth UID", provisioned.record.uid.length >= 6)
        assertEquals(newAdminEmail, provisioned.record.email)
        assertEquals(UserProfile.ROLE_DEPARTMENT_ADMIN, provisioned.record.role)
        assertEquals(superAdminUid, provisioned.record.createdBy)

        // CRITICAL: Primary Super Admin session must remain intact
        assertEquals(
          "Super Admin must remain signed in on primary FirebaseAuth",
          superAdminUid,
          auth.currentUser?.uid,
        )

        // Verify /admins/{uid} document actually exists in Firestore with the generated UID
        val persistedSnap =
          withTimeout(DEFAULT_TIMEOUT_MS) {
            firestore.collection("admins").document(provisioned.record.uid).get().await()
          }
        assertTrue("Persisted /admins/{uid} document must exist", persistedSnap.exists())
        assertEquals(provisioned.record.uid, persistedSnap.getString("uid"))
        assertEquals(UserProfile.ROLE_DEPARTMENT_ADMIN, persistedSnap.getString("role"))

        // B. Duplicate creation for the same email must fail safely without creating duplicates
        val duplicateResult =
          withTimeout(DEFAULT_TIMEOUT_MS) {
            repo.provisionDepartmentAdmin(
              fullName = "Dr. Hana Duplicate",
              email = newAdminEmail,
              facultyId = facId,
              departmentId = deptId,
            )
          }
        assertTrue("Duplicate administrator email must be rejected", duplicateResult.isFailure)
        assertTrue(duplicateResult.exceptionOrNull()?.message.orEmpty().contains("already exists"))

        // C. Existing Auth user with /users/{uid} record is safely linked without duplicate Auth user
        val linkedResult =
          withTimeout(DEFAULT_TIMEOUT_MS) {
            repo.provisionDepartmentAdmin(
              fullName = "Dr. Linked Chair",
              email = existingUserEmail,
              facultyId = facId,
              departmentId = deptId,
            )
          }
        assertTrue(
          "Existing Auth + /users account must be linked cleanly: ${linkedResult.exceptionOrNull()}",
          linkedResult.isSuccess,
        )
        val linked = linkedResult.getOrThrow()
        assertFalse("Must report authAccountCreated=false when reusing existing Auth account", linked.authAccountCreated)
        assertEquals(existingUserUid, linked.record.uid)
        assertEquals(superAdminUid, auth.currentUser?.uid)
      } finally {
        // Keep test app isolated by unique suffix; no shared singleton deletion
      }
    }

  @Test
  fun `5 default spark provisioning auto-creates missing catalog faculty and department on a fresh database without cloud functions`() =
    runBlocking {
      val suffix = UUID.randomUUID().toString().take(6)
      val newAdminEmail = "fresh_db_chair_$suffix@wcu.edu.et"

      // Sign in as active Super Admin on a database where fac_eng_tech / dep_se are NOT pre-seeded
      val superAdminUid = signInVerifiedAdminTestUser("super_fresh_$suffix@wcu.edu.et")

      val secondaryAppName = "${SecondaryFirebaseAuthAccountCreator.SECONDARY_APP_NAME}_$suffix"
      val secondaryCreator =
        SecondaryFirebaseAuthAccountCreator(
          secondaryAuthProvider = {
            val primaryApp = FirebaseApp.getInstance()
            val appContext = primaryApp.applicationContext
            val existingApp =
              FirebaseApp.getApps(appContext).firstOrNull { it.name == secondaryAppName }
            if (existingApp != null) {
              FirebaseAuth.getInstance(existingApp)
            } else {
              val createdApp =
                FirebaseApp.initializeApp(
                  appContext,
                  primaryApp.options,
                  secondaryAppName,
                )
              FirebaseAuth.getInstance(createdApp).apply { useEmulator("127.0.0.1", 9099) }
            }
          }
        )

      try {
        // Default provisioningGateway = null (Spark default; never calls cloudfunctions.net)
        val repo =
          AdminManagementRepository(
            db = firestore,
            auth = auth,
            secondaryAuthAccountCreator = secondaryCreator,
          )

        val result =
          withTimeout(DEFAULT_TIMEOUT_MS) {
            repo.provisionDepartmentAdmin(
              fullName = "Dr. Fresh Catalog Chair",
              email = newAdminEmail,
              facultyId = "fac_eng_tech",
              departmentId = "dep_se",
            )
          }

        assertTrue(
          "Fresh-DB Spark provisioning must succeed on first tap: ${result.exceptionOrNull()}",
          result.isSuccess,
        )
        val provisioned = result.getOrThrow()
        assertTrue(provisioned.authAccountCreated)
        assertEquals("fac_eng_tech", provisioned.record.facultyId)
        assertEquals("dep_se", provisioned.record.departmentId)
        assertEquals(superAdminUid, auth.currentUser?.uid)

        // Confirm fac_eng_tech, dep_se, and /admins/{uid} were persisted in Firestore
        val facSnap = withTimeout(DEFAULT_TIMEOUT_MS) { firestore.collection("faculties").document("fac_eng_tech").get().await() }
        val deptSnap = withTimeout(DEFAULT_TIMEOUT_MS) { firestore.collection("departments").document("dep_se").get().await() }
        val adminSnap = withTimeout(DEFAULT_TIMEOUT_MS) { firestore.collection("admins").document(provisioned.record.uid).get().await() }
        assertTrue("Default faculty must be materialized in Firestore", facSnap.exists())
        assertTrue("Default department must be materialized in Firestore", deptSnap.exists())
        assertTrue("New Department Admin must be persisted in /admins/{uid}", adminSnap.exists())
      } finally {
        // Keep test app isolated by unique suffix
      }
    }

  @Test
  fun `6 viewModel honestly reports password setup email failure instead of claiming it was sent`() =
    runBlocking {
      val suffix = UUID.randomUUID().toString().take(6)
      val superAdminUid = signInVerifiedAdminTestUser("super_reset_fail_$suffix@wcu.edu.et")
      val superProfile =
        UserProfile(
          uid = superAdminUid,
          fullName = "WCU Super Admin",
          email = "super_reset_fail_$suffix@wcu.edu.et",
          role = UserProfile.ROLE_SUPER_ADMIN,
        )

      val fakeGateway =
        FakeBackendProvisioningGateway { fullName, email, facId, deptId ->
          DepartmentAdminProvisioningResult(
            record =
              AdminAccountRecord(
                uid = "srv_reset_uid_$suffix",
                fullName = fullName,
                email = email,
                role = UserProfile.ROLE_DEPARTMENT_ADMIN,
                facultyId = facId,
                departmentId = deptId,
                isActive = true,
                createdBy = superAdminUid,
              ),
            authAccountCreated = true,
            passwordResetEmailSent = false,
            passwordResetError = "Auth ERROR_TOO_MANY_REQUESTS: quota exceeded",
          )
        }

      val repo = AdminManagementRepository(firestore, auth, provisioningGateway = fakeGateway)
      val viewModel = AdminManagementViewModel(repository = repo, demoModeEnabled = false)

      viewModel.createDepartmentAdmin(
        fullName = "Dr. Reset Failure",
        email = "reset_fail_$suffix@wcu.edu.et",
        facultyId = "fac_eng_tech",
        departmentId = "dep_se",
        adminProfile = superProfile,
      )
      withTimeout(DEFAULT_TIMEOUT_MS) {
        while (viewModel.actionBanner.value == null) delay(25)
      }

      val banner = viewModel.actionBanner.value
      assertNotNull(banner)
      assertFalse("Account creation succeeded even though reset email failed", banner!!.first)
      assertTrue(
        "Banner must clearly state email could not be sent: ${banner.second}",
        banner.second.contains("Password setup email could not be sent"),
      )
      assertTrue(
        "Banner must include exact Auth error code: ${banner.second}",
        banner.second.contains("ERROR_TOO_MANY_REQUESTS"),
      )
      assertFalse(
        "Banner must NOT falsely claim a password setup email was sent",
        banner.second.contains("A password setup email was sent"),
      )
    }

  @Test
  fun `7 firestore failure during admin write rolls back newly created auth account and exposes exact step and error`() =
    runBlocking {
      val suffix = UUID.randomUUID().toString().take(6)
      val facId = "fac_rollback_$suffix"
      val deptId = "dep_rollback_$suffix"
      val superAdminUid = signInVerifiedAdminTestUser("super_rollback_$suffix@wcu.edu.et")
      val seedRepo = AdminManagementRepository(firestore, auth)
      withTimeout(DEFAULT_TIMEOUT_MS) {
        seedRepo.upsertFaculty(facId, "College of Engineering", "CET").getOrThrow()
        seedRepo.upsertDepartment(deptId, "Software Engineering", facId, "SE").getOrThrow()
      }

      // Return an invalid UID that passes Auth creation stub but fails Firestore admin validation
      // (or caller UID itself so createDepartmentAdminAccount throws immediately after Auth creation)
      var rollbackInvoked = false
      val stubSecondaryCreator =
        object : SecondaryAuthAccountCreator {
          override suspend fun createAuthAccountWithoutReplacingSession(
            email: String,
            displayName: String,
          ): SecondaryAuthProvisionOutcome {
            return SecondaryAuthProvisionOutcome.Created(
              uid = superAdminUid,
              rollbackDelete = { rollbackInvoked = true },
              sendPasswordResetAndSignOut = {
                throw AssertionError("Password reset email must NOT be sent if Firestore write fails")
              },
            )
          }
        }

      val repo =
        AdminManagementRepository(
          db = firestore,
          auth = auth,
          secondaryAuthAccountCreator = stubSecondaryCreator,
        )

      val result =
        withTimeout(DEFAULT_TIMEOUT_MS) {
          repo.provisionDepartmentAdmin(
            fullName = "Dr. Rollback Test",
            email = "rollback_$suffix@wcu.edu.et",
            facultyId = facId,
            departmentId = deptId,
          )
        }

      assertTrue("Provisioning must fail when Firestore admin write fails", result.isFailure)
      assertTrue("rollbackDelete must be invoked when Firestore write fails", rollbackInvoked)
      val msg = result.exceptionOrNull()?.message.orEmpty()
      assertTrue(
        "Error must expose failing step name: $msg",
        msg.contains("Step [write_admin_document]"),
      )
      assertEquals(
        "Super Admin session must remain intact",
        superAdminUid,
        auth.currentUser?.uid,
      )
    }

  companion object {
    private const val DEFAULT_TIMEOUT_MS = 15_000L
  }
}
