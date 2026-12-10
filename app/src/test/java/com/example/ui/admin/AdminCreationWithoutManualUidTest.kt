package com.example.ui.admin

import com.example.base.FirestoreEmulatorTestBase
import com.example.data.model.AdminAccountRecord
import com.example.data.model.UserProfile
import com.example.data.remote.DepartmentAdminProvisioningGateway
import com.example.data.remote.DepartmentAdminProvisioningResult
import com.example.data.repository.AdminManagementRepository
import java.util.UUID
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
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

  companion object {
    private const val DEFAULT_TIMEOUT_MS = 15_000L
  }
}
