package com.example.data.repository

import com.example.base.FirestoreEmulatorTestBase
import com.example.data.model.AdminAccountRecord
import com.example.data.model.TeacherEvaluation
import com.example.data.model.UserProfile
import com.example.ui.auth.AuthSessionState
import com.example.ui.auth.RoleAccessGuard
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestoreException
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Comprehensive Robolectric + Firebase Emulator integration test suite covering all 14 required
 * Super Admin, Department Admin, and Student authorization & functional scenarios.
 */
class AdminHierarchyRuleTest : FirestoreEmulatorTestBase() {

  @Test
  fun `1 to 12 super admin and department admin hierarchy enforces department isolation and blocks cross-department access`() =
    runBlocking {
      val suffix = UUID.randomUUID().toString().take(6)
      val facEngId = "fac_eng_$suffix"
      val deptSeId = "dep_se_$suffix"
      val deptCsId = "dep_cs_$suffix"
      val semId = "sem_adm_$suffix"
      val tchSeId = "tch_se_$suffix"
      val tchCsId = "tch_cs_$suffix"
      val crsSeId = "crs_se_$suffix"
      val crsCsId = "crs_cs_$suffix"

      // Sign in as verified Super Admin (seeded in /admins/{uid} via emulator bootstrap)
      val superAdminUid = signInVerifiedAdminTestUser(TEST_SUPER_ADMIN_EMAIL)
      val adminRepo = AdminManagementRepository(firestore, auth)
      val userRepo = UserProfileRepository(firestore, auth)

      // Scenario 1: Super Admin can access Super Admin dashboard & RoleAccessGuard verifies Level 1 access
      val resolvedSuperAdminRecord =
        withTimeout(DEFAULT_TIMEOUT_MS) {
          userRepo.resolveAdminAccountRecord().getOrThrow()
        }
      assertNotNull(resolvedSuperAdminRecord)
      assertTrue(resolvedSuperAdminRecord!!.isSuperAdmin)
      assertFalse(resolvedSuperAdminRecord.isDepartmentAdmin)

      val superAdminProfile =
        UserProfile(
          id = superAdminUid,
          uid = superAdminUid,
          fullName = "WCU Super Admin",
          email = TEST_SUPER_ADMIN_EMAIL,
          role = UserProfile.ROLE_SUPER_ADMIN,
          facultyId = "WCU-SUPER-ADMIN",
          departmentId = "UNIVERSITY-WIDE",
          isActive = true,
        )
      val superAdminSession =
        AuthSessionState.AuthenticatedAdmin(
          profile = superAdminProfile,
          emailVerified = true,
          adminRecord = resolvedSuperAdminRecord,
        )
      assertTrue(RoleAccessGuard.canAccessSuperAdminDestination(superAdminSession))
      assertFalse(RoleAccessGuard.canAccessDepartmentAdminDestination(superAdminSession))
      assertFalse(RoleAccessGuard.canAccessStudentGraph(superAdminSession))

      // Super Admin creates Faculty and two Departments (Software Engineering & Computer Science)
      withTimeout(DEFAULT_TIMEOUT_MS) {
        adminRepo
          .upsertFaculty(
            facultyId = facEngId,
            name = "College of Engineering and Technology",
            description = "Engineering & Computing",
          )
          .getOrThrow()

        adminRepo
          .upsertDepartment(
            departmentId = deptSeId,
            name = "Software Engineering",
            facultyId = facEngId,
            description = "SE Department",
          )
          .getOrThrow()

        adminRepo
          .upsertDepartment(
            departmentId = deptCsId,
            name = "Computer Science",
            facultyId = facEngId,
            description = "CS Department",
          )
          .getOrThrow()

        firestore
          .collection(AdminManagementRepository.COLLECTION_SEMESTERS)
          .document(semId)
          .set(
            mapOf(
              "id" to semId,
              "name" to "Semester I",
              "academicYear" to "2026/27",
              "isActive" to true,
              "isEvaluationOpen" to true,
            )
          )
          .await()
      }

      // Create two email-verified students: one in Software Engineering (deptSeId), one in Computer Science (deptCsId)
      val seStudentEmail = "stu_se_$suffix@wcu.edu.et"
      val seStudentUid = signInVerifiedTestUser(seStudentEmail)
      withTimeout(DEFAULT_TIMEOUT_MS) {
        userRepo
          .createStudentProfile(
            fullName = "Dawit Tadesse (SE)",
            email = seStudentEmail,
            studentId = "WCU/1001/16",
            facultyId = facEngId,
            departmentId = deptSeId,
            yearOfStudy = 3,
          )
          .getOrThrow()
      }

      val csStudentEmail = "stu_cs_$suffix@wcu.edu.et"
      val csStudentUid = signInVerifiedTestUser(csStudentEmail)
      withTimeout(DEFAULT_TIMEOUT_MS) {
        userRepo
          .createStudentProfile(
            fullName = "Hanna Alemu (CS)",
            email = csStudentEmail,
            studentId = "WCU/2002/16",
            facultyId = facEngId,
            departmentId = deptCsId,
            yearOfStudy = 3,
          )
          .getOrThrow()
      }

      // Create user auth account for Department Admin (assigned to Software Engineering: deptSeId)
      val deptAdminEmail = "dept_admin_se_$suffix@wcu.edu.et"
      val deptAdminUid = signInTestUser(deptAdminEmail)

      // Switch back to Super Admin session to provision the Department Admin record in /admins/{deptAdminUid}
      signInVerifiedAdminTestUser(TEST_SUPER_ADMIN_EMAIL)

      // Scenario 2: Super Admin can create and assign a Department Admin without losing Super Admin session
      val createdDeptAdminRecord =
        withTimeout(DEFAULT_TIMEOUT_MS) {
          adminRepo
            .createDepartmentAdminAccount(
              targetUid = deptAdminUid,
              fullName = "Dr. Samuel Girma",
              email = deptAdminEmail,
              facultyId = facEngId,
              departmentId = deptSeId,
            )
            .getOrThrow()
        }
      assertEquals(deptAdminUid, createdDeptAdminRecord.uid)
      assertEquals(UserProfile.ROLE_DEPARTMENT_ADMIN, createdDeptAdminRecord.role)
      assertEquals(facEngId, createdDeptAdminRecord.facultyId)
      assertEquals(deptSeId, createdDeptAdminRecord.departmentId)
      assertTrue(createdDeptAdminRecord.isActive)
      assertEquals("Super Admin session must remain active", superAdminUid, auth.currentUser?.uid)

      // Super Admin seeds initial CS teacher & course so we can test cross-department protections
      withTimeout(DEFAULT_TIMEOUT_MS) {
        adminRepo
          .upsertTeacher(
            teacherId = tchCsId,
            fullName = "Dr. CS Instructor",
            email = "cs.inst@wcu.edu.et",
            facultyId = facEngId,
            departmentId = deptCsId,
            specialization = "AI",
            actorRole = UserProfile.ROLE_SUPER_ADMIN,
          )
          .getOrThrow()
        adminRepo
          .upsertCourse(
            courseId = crsCsId,
            courseCode = "COSC301",
            courseName = "Artificial Intelligence",
            teacherId = tchCsId,
            departmentId = deptCsId,
            semesterId = semId,
            academicYear = "2026/27",
            actorRole = UserProfile.ROLE_SUPER_ADMIN,
            yearOfStudy = 3,
            semester = "Semester 1",
          )
          .getOrThrow()

        // Approve CS student as Super Admin
        adminRepo
          .reviewStudentAcademicRegistration(
            studentUid = csStudentUid,
            approve = true,
            adminRecord = resolvedSuperAdminRecord,
          )
          .getOrThrow()
      }

      // Scenario 3: Department Admin logs in, resolves trusted /admins/{uid} record, and is routed to Department Admin dashboard
      signInTestUser(deptAdminEmail)
      val resolvedDeptAdmin =
        withTimeout(DEFAULT_TIMEOUT_MS) {
          userRepo.resolveAdminAccountRecord().getOrThrow()
        }
      assertNotNull(resolvedDeptAdmin)
      assertTrue(resolvedDeptAdmin!!.isDepartmentAdmin)
      assertFalse(resolvedDeptAdmin.isSuperAdmin)
      assertEquals(deptSeId, resolvedDeptAdmin.departmentId)

      val deptAdminProfile =
        UserProfile(
          id = deptAdminUid,
          uid = deptAdminUid,
          fullName = resolvedDeptAdmin.fullName,
          email = resolvedDeptAdmin.email,
          role = UserProfile.ROLE_DEPARTMENT_ADMIN,
          facultyId = facEngId,
          departmentId = deptSeId,
          isActive = true,
        )
      val deptAdminSession =
        AuthSessionState.AuthenticatedAdmin(
          profile = deptAdminProfile,
          emailVerified = true,
          adminRecord = resolvedDeptAdmin,
        )
      assertTrue(RoleAccessGuard.canAccessDepartmentAdminDestination(deptAdminSession))
      assertFalse(
        "Department Admin must never access Super Admin destinations",
        RoleAccessGuard.canAccessSuperAdminDestination(deptAdminSession),
      )
      assertFalse(RoleAccessGuard.canAccessStudentGraph(deptAdminSession))

      // Scenario 6 & 8: Department Admin can manage teachers and courses in their assigned department (deptSeId)
      withTimeout(DEFAULT_TIMEOUT_MS) {
        val createdTeacher =
          adminRepo
            .upsertTeacher(
              teacherId = tchSeId,
              fullName = "Dr. SE Instructor",
              email = "se.inst@wcu.edu.et",
              facultyId = facEngId,
              departmentId = deptSeId,
              specialization = "Software Architecture",
              actorRole = UserProfile.ROLE_DEPARTMENT_ADMIN,
              actorAssignedDepartmentId = deptSeId,
            )
            .getOrThrow()
        assertEquals(tchSeId, createdTeacher.id)

        val createdCourse =
          adminRepo
            .upsertCourse(
              courseId = crsSeId,
              courseCode = "SENG301",
              courseName = "Software Architecture",
              teacherId = tchSeId,
              departmentId = deptSeId,
              semesterId = semId,
              academicYear = "2026/27",
              actorRole = UserProfile.ROLE_DEPARTMENT_ADMIN,
              actorAssignedDepartmentId = deptSeId,
              yearOfStudy = 3,
              semester = "Semester 1",
            )
            .getOrThrow()
        assertEquals(crsSeId, createdCourse.id)
      }

      // Scenario 7 & 9: Department Admin CANNOT manage teachers or courses in another department (deptCsId)
      val crossDeptTeacherResult =
        withTimeout(DEFAULT_TIMEOUT_MS) {
          adminRepo.upsertTeacher(
            teacherId = "tch_unauthorized_$suffix",
            fullName = "Unauthorized CS Teacher",
            email = "unauth.tch@wcu.edu.et",
            facultyId = facEngId,
            departmentId = deptCsId,
            specialization = "Forbidden",
            actorRole = UserProfile.ROLE_DEPARTMENT_ADMIN,
            actorAssignedDepartmentId = deptSeId,
          )
        }
      assertTrue(
        "Department Admin must be blocked from creating teacher in another department",
        crossDeptTeacherResult.isFailure,
      )

      val crossDeptCourseResult =
        withTimeout(DEFAULT_TIMEOUT_MS) {
          adminRepo.upsertCourse(
            courseId = "crs_unauthorized_$suffix",
            courseCode = "COSC999",
            courseName = "Unauthorized CS Course",
            teacherId = tchCsId,
            departmentId = deptCsId,
            semesterId = semId,
            academicYear = "2026/27",
            actorRole = UserProfile.ROLE_DEPARTMENT_ADMIN,
            actorAssignedDepartmentId = deptSeId,
            yearOfStudy = 3,
            semester = "Semester 1",
          )
        }
      assertTrue(
        "Department Admin must be blocked from creating course in another department",
        crossDeptCourseResult.isFailure,
      )

      // Department Admin approves own-department (SE) student and is blocked from approving CS student
      withTimeout(DEFAULT_TIMEOUT_MS) {
        val approvedSeStudent =
          adminRepo
            .reviewStudentAcademicRegistration(
              studentUid = seStudentUid,
              approve = true,
              adminRecord = resolvedDeptAdmin,
            )
            .getOrThrow()
        assertTrue(approvedSeStudent.isRegistrationApproved)

        val crossDeptApprovalAttempt =
          adminRepo.reviewStudentAcademicRegistration(
            studentUid = csStudentUid,
            approve = false,
            rejectionReason = "Unauthorized cross-dept attempt",
            adminRecord = resolvedDeptAdmin,
          )
        assertTrue(
          "Department Admin must be blocked from reviewing students outside their department",
          crossDeptApprovalAttempt.isFailure,
        )
      }

      // Have approved email-verified SE student and CS student each submit an evaluation in their respective department
      signInVerifiedTestUser(seStudentEmail)
      val seEvalId = TeacherEvaluation.buildCompositeId(seStudentUid, tchSeId, crsSeId, semId)
      withTimeout(DEFAULT_TIMEOUT_MS) {
        firestore
          .collection(AdminManagementRepository.COLLECTION_EVALUATIONS)
          .document(seEvalId)
          .set(
            mapOf(
              "evaluationId" to seEvalId,
              "studentId" to seStudentUid,
              "teacherId" to tchSeId,
              "courseId" to crsSeId,
              "departmentId" to deptSeId,
              "facultyId" to facEngId,
              "semesterId" to semId,
              "academicYear" to "2026/27",
              "categoryRatings" to (1..6).associate { "cat_$it" to 5.0 },
              "questionRatings" to (1..18).associate { "q_$it" to 5 },
              "overallScore" to 5.0,
              "comment" to "Excellent SE course.",
              "submittedAt" to FieldValue.serverTimestamp(),
              "status" to TeacherEvaluation.STATUS_SUBMITTED,
            )
          )
          .await()
      }

      signInVerifiedTestUser(csStudentEmail)
      val csEvalId = TeacherEvaluation.buildCompositeId(csStudentUid, tchCsId, crsCsId, semId)
      withTimeout(DEFAULT_TIMEOUT_MS) {
        firestore
          .collection(AdminManagementRepository.COLLECTION_EVALUATIONS)
          .document(csEvalId)
          .set(
            mapOf(
              "evaluationId" to csEvalId,
              "studentId" to csStudentUid,
              "teacherId" to tchCsId,
              "courseId" to crsCsId,
              "departmentId" to deptCsId,
              "facultyId" to facEngId,
              "semesterId" to semId,
              "academicYear" to "2026/27",
              "categoryRatings" to (1..6).associate { "cat_$it" to 4.0 },
              "questionRatings" to (1..18).associate { "q_$it" to 4 },
              "overallScore" to 4.0,
              "comment" to "Good CS course.",
              "submittedAt" to FieldValue.serverTimestamp(),
              "status" to TeacherEvaluation.STATUS_SUBMITTED,
            )
          )
          .await()
      }

      // Switch back to SE Department Admin
      signInTestUser(deptAdminEmail)

      // Scenario 4 & 10: Department Admin can view students and evaluations in their assigned department (deptSeId)
      val deptDashboard =
        withTimeout(DEFAULT_TIMEOUT_MS) {
          adminRepo.loadDepartmentAdminDashboardSummary(resolvedDeptAdmin).getOrThrow()
        }
      assertEquals(1, deptDashboard.totalStudents)
      assertEquals(seStudentUid, deptDashboard.departmentStudents.first().uid)
      assertEquals(1, deptDashboard.totalSubmittedEvaluations)
      assertEquals(seEvalId, deptDashboard.departmentEvaluations.first().evaluationId)

      // Scenario 5 & 11: Department Admin CANNOT view students or evaluations from another department (deptCsId)
      try {
        withTimeout(DEFAULT_TIMEOUT_MS) {
          firestore
            .collection(AdminManagementRepository.COLLECTION_USERS)
            .document(csStudentUid)
            .get()
            .await()
        }
        fail("Expected PERMISSION_DENIED when Department Admin reads student from another department")
      } catch (e: Exception) {
        val fsEx = checkNotNull(e.unwrapFirestoreException())
        assertEquals(FirebaseFirestoreException.Code.PERMISSION_DENIED, fsEx.code)
      }

      try {
        withTimeout(DEFAULT_TIMEOUT_MS) {
          firestore
            .collection(AdminManagementRepository.COLLECTION_EVALUATIONS)
            .document(csEvalId)
            .get()
            .await()
        }
        fail("Expected PERMISSION_DENIED when Department Admin reads evaluation from another department")
      } catch (e: Exception) {
        val fsEx = checkNotNull(e.unwrapFirestoreException())
        assertEquals(FirebaseFirestoreException.Code.PERMISSION_DENIED, fsEx.code)
      }

      // Scenario 12: Department Admin CANNOT create or modify other administrators
      val illegalCreateAdmin =
        withTimeout(DEFAULT_TIMEOUT_MS) {
          adminRepo.createDepartmentAdminAccount(
            targetUid = "illegal_admin_$suffix",
            fullName = "Illegal Admin",
            email = "illegal@wcu.edu.et",
            facultyId = facEngId,
            departmentId = deptSeId,
          )
        }
      assertTrue(
        "Department Admin must be blocked from creating administrators",
        illegalCreateAdmin.isFailure,
      )
    }

  @Test
  fun `13 and 14 student cannot access admin screens and deactivated administrator loses all access immediately`() =
    runBlocking {
      val suffix = UUID.randomUUID().toString().take(6)
      val facId = "fac_deact_$suffix"
      val deptId = "dep_deact_$suffix"

      // Scenario 13: Student cannot access Super Admin or Department Admin screens
      val studentProfile =
        UserProfile(
          id = "stu_$suffix",
          uid = "stu_$suffix",
          fullName = "Meron Tsegaye",
          email = "meron@wcu.edu.et",
          studentId = "WCU/9090/16",
          role = UserProfile.ROLE_STUDENT,
          facultyId = facId,
          departmentId = deptId,
          isActive = true,
        )
      val studentSession = AuthSessionState.AuthenticatedStudent(studentProfile, emailVerified = true)
      assertTrue(RoleAccessGuard.canAccessStudentGraph(studentSession))
      assertFalse(RoleAccessGuard.canAccessAdminGraph(studentSession))
      assertFalse(RoleAccessGuard.canAccessSuperAdminDestination(studentSession))
      assertFalse(RoleAccessGuard.canAccessDepartmentAdminDestination(studentSession))

      // Scenario 14: Super Admin creates a Department Admin, then deactivates them; inactive admin cannot access routes or perform actions
      val deptAdminEmail = "deact_admin_$suffix@wcu.edu.et"
      val deptAdminUid = signInTestUser(deptAdminEmail)

      signInVerifiedAdminTestUser(TEST_SUPER_ADMIN_EMAIL)
      val adminRepo = AdminManagementRepository(firestore, auth)
      val userRepo = UserProfileRepository(firestore, auth)

      withTimeout(DEFAULT_TIMEOUT_MS) {
        adminRepo.upsertFaculty(facId, "Engineering", "Engineering").getOrThrow()
        adminRepo.upsertDepartment(deptId, "Software Eng", facId, "SE").getOrThrow()
        adminRepo
          .createDepartmentAdminAccount(
            targetUid = deptAdminUid,
            fullName = "Temporary Admin",
            email = deptAdminEmail,
            facultyId = facId,
            departmentId = deptId,
          )
          .getOrThrow()

        // Deactivate the Department Admin
        val deactivated =
          adminRepo
            .setAdministratorActiveStatus(
              targetAdminUid = deptAdminUid,
              isActive = false,
            )
            .getOrThrow()
        assertFalse(deactivated.isActive)
      }

      // Sign in as the deactivated Department Admin
      signInTestUser(deptAdminEmail)
      val resolvedRecord =
        withTimeout(DEFAULT_TIMEOUT_MS) {
          userRepo.resolveAdminAccountRecord().getOrThrow()
        }
      assertNull(
        "Deactivated administrator must return null from resolveAdminAccountRecord()",
        resolvedRecord,
      )

      val inactiveSession =
        AuthSessionState.AuthenticatedAdmin(
          profile =
            UserProfile(
              id = deptAdminUid,
              uid = deptAdminUid,
              role = UserProfile.ROLE_DEPARTMENT_ADMIN,
              facultyId = facId,
              departmentId = deptId,
              isActive = false,
            ),
          emailVerified = true,
          adminRecord =
            AdminAccountRecord(
              uid = deptAdminUid,
              role = UserProfile.ROLE_DEPARTMENT_ADMIN,
              facultyId = facId,
              departmentId = deptId,
              isActive = false,
            ),
        )
      assertFalse(RoleAccessGuard.canAccessAdminGraph(inactiveSession))
      assertFalse(RoleAccessGuard.canAccessDepartmentAdminDestination(inactiveSession))
      assertFalse(RoleAccessGuard.canAccessSuperAdminDestination(inactiveSession))

      // Attempt to write a teacher as the deactivated Department Admin -> must fail with PERMISSION_DENIED
      val writeAttempt =
        withTimeout(DEFAULT_TIMEOUT_MS) {
          adminRepo.upsertTeacher(
            teacherId = "tch_blocked_$suffix",
            fullName = "Blocked Teacher",
            email = "blocked@wcu.edu.et",
            facultyId = facId,
            departmentId = deptId,
            specialization = "Blocked",
            actorRole = UserProfile.ROLE_DEPARTMENT_ADMIN,
            actorAssignedDepartmentId = deptId,
          )
        }
      assertTrue(
        "Inactive administrator must be denied Firestore writes by security rules",
        writeAttempt.isFailure,
      )
    }

  @Test
  fun `15 hardcoded email bypass is eliminated and super admin manages department admins without self or super admin mutation`() =
    runBlocking {
      val suffix = UUID.randomUUID().toString().take(6)
      val facId = "fac_sec_$suffix"
      val deptAId = "dep_sec_a_$suffix"
      val deptBId = "dep_sec_b_$suffix"

      val adminRepo = AdminManagementRepository(firestore, auth)
      val userRepo = UserProfileRepository(firestore, auth)

      // 1. Former hardcoded Super Admin email WITHOUT an explicit /admins/{uid} doc must be completely denied
      signInVerifiedTestUser("abelbimrew868@gmail.com")
      val unauthorizedAdminRecord =
        withTimeout(DEFAULT_TIMEOUT_MS) {
          userRepo.resolveAdminAccountRecord().getOrThrow()
        }
      assertNull(
        "Former hardcoded email without an explicit /admins/{uid} record must NOT resolve as admin",
        unauthorizedAdminRecord,
      )
      val unauthorizedWrite =
        withTimeout(DEFAULT_TIMEOUT_MS) {
          adminRepo.upsertFaculty(facId, "Unauthorized Faculty", "Must fail")
        }
      assertTrue(
        "Former hardcoded email without /admins/{uid} must be blocked by Firestore rules",
        unauthorizedWrite.isFailure,
      )

      // 2. Seed a real active Super Admin and second Super Admin, plus a candidate Department Admin UID
      val deptAdminEmail = "dept_real_$suffix@wcu.edu.et"
      val deptAdminUid = signInVerifiedTestUser(deptAdminEmail)
      val secondSuperAdminUid = signInVerifiedAdminTestUser("second.super.$suffix@wcu.edu.et")
      val superAdminUid = signInVerifiedAdminTestUser(TEST_SUPER_ADMIN_EMAIL)

      withTimeout(DEFAULT_TIMEOUT_MS) {
        adminRepo.upsertFaculty(facId, "College of Computing", "Computing").getOrThrow()
        adminRepo.upsertDepartment(deptAId, "Software Engineering", facId, "SE").getOrThrow()
        adminRepo.upsertDepartment(deptBId, "Information Systems", facId, "IS").getOrThrow()
      }

      // 3. Blank or synthetic target UID must be rejected (real Firebase Auth UID is mandatory)
      val blankUidAttempt =
        withTimeout(DEFAULT_TIMEOUT_MS) {
          adminRepo.createDepartmentAdminAccount(
            targetUid = "",
            fullName = "Missing UID Admin",
            email = deptAdminEmail,
            facultyId = facId,
            departmentId = deptAId,
          )
        }
      assertTrue("Blank Firebase Auth UID must be rejected", blankUidAttempt.isFailure)

      // 4. Super Admin creates Department Admin, reassigns department, deactivates, and reactivates
      withTimeout(DEFAULT_TIMEOUT_MS) {
        val created =
          adminRepo
            .createDepartmentAdminAccount(
              targetUid = deptAdminUid,
              fullName = "Dr. Birhanu Tesfaye",
              email = deptAdminEmail,
              facultyId = facId,
              departmentId = deptAId,
            )
            .getOrThrow()
        assertEquals(deptAId, created.departmentId)
        assertTrue(created.isActive)

        val reassigned =
          adminRepo
            .updateDepartmentAdminAssignment(
              targetAdminUid = deptAdminUid,
              newFacultyId = facId,
              newDepartmentId = deptBId,
            )
            .getOrThrow()
        assertEquals(deptBId, reassigned.departmentId)

        val deactivated =
          adminRepo.setAdministratorActiveStatus(deptAdminUid, isActive = false).getOrThrow()
        assertFalse(deactivated.isActive)

        val reactivated =
          adminRepo.setAdministratorActiveStatus(deptAdminUid, isActive = true).getOrThrow()
        assertTrue(reactivated.isActive)
      }

      // 5. Super Admin cannot deactivate self or modify another Super Admin
      val selfDeactivate =
        withTimeout(DEFAULT_TIMEOUT_MS) {
          adminRepo.setAdministratorActiveStatus(superAdminUid, isActive = false)
        }
      assertTrue("Super Admin must not be allowed to deactivate self", selfDeactivate.isFailure)

      val otherSuperDeactivate =
        withTimeout(DEFAULT_TIMEOUT_MS) {
          adminRepo.setAdministratorActiveStatus(secondSuperAdminUid, isActive = false)
        }
      assertTrue(
        "Super Admin must not be allowed to modify another Super Admin",
        otherSuperDeactivate.isFailure,
      )
    }

  @Test
  fun `16 department admin trims assigned departmentId and sees pending and approved own-department students only`() =
    runBlocking {
      val suffix = UUID.randomUUID().toString().take(6)
      val facId = "fac_trim_$suffix"
      val deptSeId = "dep_se_trim_$suffix"
      val deptCsId = "dep_cs_trim_$suffix"

      val deptAdminEmail = "dept_trim_$suffix@wcu.edu.et"
      val deptAdminUid = signInVerifiedTestUser(deptAdminEmail)

      val stuSePendingEmail = "stu_se_p_$suffix@gmail.com"
      val stuSePendingUid = signInVerifiedTestUser(stuSePendingEmail)
      val stuCsEmail = "stu_cs_t_$suffix@wcu.edu.et"
      val stuCsUid = signInVerifiedTestUser(stuCsEmail)

      signInVerifiedAdminTestUser(TEST_SUPER_ADMIN_EMAIL)
      val adminRepo = AdminManagementRepository(firestore, auth)
      val userRepo = UserProfileRepository(firestore, auth)

      withTimeout(DEFAULT_TIMEOUT_MS) {
        adminRepo.upsertFaculty(facId, "Engineering", "CET").getOrThrow()
        adminRepo.upsertDepartment(deptSeId, "Software Engineering", facId, "SE").getOrThrow()
        adminRepo.upsertDepartment(deptCsId, "Computer Science", facId, "CS").getOrThrow()
        adminRepo.createDepartmentAdminAccount(
          targetUid = deptAdminUid,
          fullName = "SE Trim Head",
          email = deptAdminEmail,
          facultyId = facId,
          departmentId = deptSeId,
        ).getOrThrow()
      }

      signInVerifiedTestUser(stuSePendingEmail)
      withTimeout(DEFAULT_TIMEOUT_MS) {
        userRepo.createStudentProfile(
          fullName = "Pending SE Gmail",
          email = stuSePendingEmail,
          studentId = "WCU/7701/16",
          facultyId = facId,
          departmentId = deptSeId,
          yearOfStudy = 3,
          academicYear = "2026/27",
          semester = "Semester I",
        ).getOrThrow()
      }

      signInVerifiedTestUser(stuCsEmail)
      withTimeout(DEFAULT_TIMEOUT_MS) {
        userRepo.createStudentProfile(
          fullName = "CS Student",
          email = stuCsEmail,
          studentId = "WCU/7702/16",
          facultyId = facId,
          departmentId = deptCsId,
          yearOfStudy = 3,
          academicYear = "2026/27",
          semester = "Semester I",
        ).getOrThrow()
      }

      signInVerifiedAdminTestUser(TEST_SUPER_ADMIN_EMAIL)
      val superAdminSummary =
        withTimeout(DEFAULT_TIMEOUT_MS) {
          adminRepo.loadSuperAdminDashboardSummary(
            UserProfile(
              id = auth.currentUser!!.uid,
              uid = auth.currentUser!!.uid,
              email = TEST_SUPER_ADMIN_EMAIL,
              role = UserProfile.ROLE_SUPER_ADMIN,
              isActive = true,
            )
          ).getOrThrow()
        }
      assertTrue(superAdminSummary.students.any { it.uid == stuSePendingUid })
      assertTrue(superAdminSummary.students.any { it.uid == stuCsUid })

      signInVerifiedTestUser(deptAdminEmail)
      val paddedRecord =
        checkNotNull(withTimeout(DEFAULT_TIMEOUT_MS) { userRepo.resolveAdminAccountRecord().getOrThrow() })
          .copy(facultyId = "  $facId  ", departmentId = "  $deptSeId  ")
      val deptSummary =
        withTimeout(DEFAULT_TIMEOUT_MS) {
          adminRepo.loadDepartmentAdminDashboardSummary(paddedRecord).getOrThrow()
        }
      assertEquals(1, deptSummary.departmentStudents.size)
      assertEquals(stuSePendingUid, deptSummary.departmentStudents.first().uid)
      assertEquals(1, deptSummary.totalStudents)
      assertTrue(deptSummary.departmentStudents.none { it.uid == stuCsUid })
    }

  @Test
  fun `17 safe student and department admin deletion preserves evaluation history and protects super admins`() =
    runBlocking {
      val suffix = UUID.randomUUID().toString().take(6)
      val facId = "fac_del_$suffix"
      val deptSeId = "dep_se_del_$suffix"
      val deptCsId = "dep_cs_del_$suffix"
      val semId = "sem_del_$suffix"
      val tchId = "tch_del_$suffix"
      val crsId = "crs_del_$suffix"

      val deptAdminSeEmail = "dept_se_del_$suffix@wcu.edu.et"
      val deptAdminSeUid = signInVerifiedTestUser(deptAdminSeEmail)
      val deptAdminTargetEmail = "dept_tgt_del_$suffix@wcu.edu.et"
      val deptAdminTargetUid = signInVerifiedTestUser(deptAdminTargetEmail)
      val stuSeNoEvalEmail = "stu_noeval_se_$suffix@wcu.edu.et"
      val stuSeNoEvalUid = signInVerifiedTestUser(stuSeNoEvalEmail)
      val stuSeWithEvalEmail = "stu_eval_se_$suffix@gmail.com"
      val stuSeWithEvalUid = signInVerifiedTestUser(stuSeWithEvalEmail)
      val stuCsEmail = "stu_cs_del_$suffix@wcu.edu.et"
      val stuCsUid = signInVerifiedTestUser(stuCsEmail)
      val stuSupDelEmail = "stu_sup_del_$suffix@gmail.com"
      val stuSupDelUid = signInVerifiedTestUser(stuSupDelEmail)

      val superAdminUid = signInVerifiedAdminTestUser(TEST_SUPER_ADMIN_EMAIL)
      val adminRepo = AdminManagementRepository(firestore, auth)
      val userRepo = UserProfileRepository(firestore, auth)
      val studentRepo = StudentDashboardRepository(firestore, auth)

      withTimeout(DEFAULT_TIMEOUT_MS) {
        adminRepo.upsertFaculty(facId, "Engineering Del", "CET").getOrThrow()
        adminRepo.upsertDepartment(deptSeId, "Software Eng Del", facId, "SE").getOrThrow()
        adminRepo.upsertDepartment(deptCsId, "Computer Sci Del", facId, "CS").getOrThrow()
        adminRepo.upsertSemester(semId, "Semester I", "2026/27", isActive = true, isEvaluationOpen = true).getOrThrow()
        adminRepo.upsertTeacher(tchId, "Dr. Eval Teacher", "tch_del_$suffix@wcu.edu.et", facId, deptSeId, "SE", true, UserProfile.ROLE_SUPER_ADMIN, "").getOrThrow()
        adminRepo.upsertCourse(crsId, "SE301", "Testing", tchId, deptSeId, semId, "2026/27", true, UserProfile.ROLE_SUPER_ADMIN, "", 3, "Semester I").getOrThrow()
        adminRepo.createDepartmentAdminAccount(deptAdminSeUid, "SE Head Del", deptAdminSeEmail, facId, deptSeId).getOrThrow()
        adminRepo.createDepartmentAdminAccount(deptAdminTargetUid, "CS Head Del", deptAdminTargetEmail, facId, deptCsId).getOrThrow()
      }

      // Register students
      listOf(
        stuSeNoEvalEmail to deptSeId,
        stuSeWithEvalEmail to deptSeId,
        stuCsEmail to deptCsId,
        stuSupDelEmail to deptCsId,
      ).forEach { (email, dept) ->
        signInVerifiedTestUser(email)
        withTimeout(DEFAULT_TIMEOUT_MS) {
          userRepo.createStudentProfile(
            fullName = "Student ${email.substringBefore('@')}",
            email = email,
            studentId = "WCU/${email.hashCode().and(0xFFF)}/16",
            facultyId = facId,
            departmentId = dept,
            yearOfStudy = 3,
            academicYear = "2026/27",
            semester = "Semester I",
          ).getOrThrow()
        }
      }

      // Approve student who will submit an evaluation
      signInVerifiedAdminTestUser(TEST_SUPER_ADMIN_EMAIL)
      val superAdminRecord =
        checkNotNull(withTimeout(DEFAULT_TIMEOUT_MS) { userRepo.resolveAdminAccountRecord().getOrThrow() })
      withTimeout(DEFAULT_TIMEOUT_MS) {
        adminRepo.reviewStudentAcademicRegistration(stuSeWithEvalUid, true, "", superAdminRecord).getOrThrow()
      }

      // Student submits evaluation
      signInVerifiedTestUser(stuSeWithEvalEmail)
      val ratings = (1..18).associate { "q_$it" to 5 }
      val evalId =
        withTimeout(DEFAULT_TIMEOUT_MS) {
          studentRepo.submitTeacherEvaluation(
            studentUid = stuSeWithEvalUid,
            teacherId = tchId,
            courseId = crsId,
            questionRatings = ratings,
            comment = "Keep this evaluation record intact.",
          ).getOrThrow().evaluationId
        }

      // Unauthorized student cannot delete anything (even if passing a spoofed AdminAccountRecord)
      val unauthAttempt =
        withTimeout(DEFAULT_TIMEOUT_MS) {
          adminRepo.deleteOrArchiveStudent(stuSeNoEvalUid, superAdminRecord, "unauthorized")
        }
      assertTrue("Unauthorized student must be denied deletion", unauthAttempt.isFailure)

      // Dept Admin (SE): delete own-dept student without evals, archive own-dept student with evals, denied cross-dept
      signInVerifiedTestUser(deptAdminSeEmail)
      val seAdminRecord =
        checkNotNull(withTimeout(DEFAULT_TIMEOUT_MS) { userRepo.resolveAdminAccountRecord().getOrThrow() })

      val crossDeptAttempt =
        withTimeout(DEFAULT_TIMEOUT_MS) {
          adminRepo.deleteOrArchiveStudent(stuCsUid, seAdminRecord, "cross dept")
        }
      assertTrue("Dept Admin must not delete cross-department student", crossDeptAttempt.isFailure)

      val deleteSuperAttempt =
        withTimeout(DEFAULT_TIMEOUT_MS) {
          adminRepo.deleteDepartmentAdmin(superAdminUid, "attempt")
        }
      assertTrue("Dept Admin must not delete Super Admin", deleteSuperAttempt.isFailure)

      val seDeleteOutcome =
        withTimeout(DEFAULT_TIMEOUT_MS) {
          adminRepo.deleteOrArchiveStudent(stuSeNoEvalUid, seAdminRecord, "withdrawn").getOrThrow()
        }
      assertTrue(seDeleteOutcome is StudentDeleteOutcome.Deleted)

      val seArchiveOutcome =
        withTimeout(DEFAULT_TIMEOUT_MS) {
          adminRepo.deleteOrArchiveStudent(stuSeWithEvalUid, seAdminRecord, "graduated").getOrThrow()
        }
      assertTrue(seArchiveOutcome is StudentDeleteOutcome.Archived)
      val archivedSnap = firestore.collection("users").document(stuSeWithEvalUid).get().await()
      assertTrue("Archived student doc must remain", archivedSnap.exists())
      assertEquals(false, archivedSnap.getBoolean("isActive"))

      // Evaluation history MUST remain intact
      assertTrue(
        "Evaluation history must remain intact after archiving student",
        firestore.collection("evaluations").document(evalId).get().await().exists(),
      )

      // Super Admin: verify deleted student doc is gone, delete another student, delete Dept Admin, blocked from deleting self
      signInVerifiedAdminTestUser(TEST_SUPER_ADMIN_EMAIL)
      assertFalse(firestore.collection("users").document(stuSeNoEvalUid).get().await().exists())
      val superDeleteStu =
        withTimeout(DEFAULT_TIMEOUT_MS) {
          adminRepo.deleteOrArchiveStudent(stuSupDelUid, superAdminRecord, "duplicate").getOrThrow()
        }
      assertTrue(superDeleteStu is StudentDeleteOutcome.Deleted)
      assertFalse(firestore.collection("users").document(stuSupDelUid).get().await().exists())

      val selfDeleteAttempt =
        withTimeout(DEFAULT_TIMEOUT_MS) {
          adminRepo.deleteDepartmentAdmin(superAdminUid, "self")
        }
      assertTrue("Super Admin must not delete self / last active Super Admin", selfDeleteAttempt.isFailure)

      val deletedDeptAdmin =
        withTimeout(DEFAULT_TIMEOUT_MS) {
          adminRepo.deleteDepartmentAdmin(deptAdminTargetUid, "reassigned out").getOrThrow()
        }
      assertEquals(deptAdminTargetUid, deletedDeptAdmin.uid)
      assertFalse(firestore.collection("admins").document(deptAdminTargetUid).get().await().exists())
    }

  @Test
  fun `18 faculty and department deletion blocks when dependencies exist and deletes cleanly when empty`() =
    runBlocking {
      val suffix = UUID.randomUUID().toString().take(6)
      val facWithDeptId = "fac_depblk_$suffix"
      val deptWithCourseId = "dep_crsblk_$suffix"
      val emptyFacId = "fac_empty_$suffix"
      val emptyDeptId = "dep_empty_$suffix"
      val tchId = "tch_blk_$suffix"
      val crsId = "crs_blk_$suffix"
      val semId = "sem_blk_$suffix"

      signInVerifiedAdminTestUser(TEST_SUPER_ADMIN_EMAIL)
      val adminRepo = AdminManagementRepository(firestore, auth)

      withTimeout(DEFAULT_TIMEOUT_MS) {
        adminRepo.upsertFaculty(facWithDeptId, "Faculty With Depts", "Has child dept").getOrThrow()
        adminRepo.upsertDepartment(deptWithCourseId, "Dept With Records", facWithDeptId, "Has course").getOrThrow()
        adminRepo.upsertSemester(semId, "Semester I", "2026/27", true, true).getOrThrow()
        adminRepo.upsertTeacher(tchId, "Dr. Blocker", "blk_$suffix@wcu.edu.et", facWithDeptId, deptWithCourseId, "SE", true, UserProfile.ROLE_SUPER_ADMIN, "").getOrThrow()
        adminRepo.upsertCourse(crsId, "SE401", "Capstone", tchId, deptWithCourseId, semId, "2026/27", true, UserProfile.ROLE_SUPER_ADMIN, "", 4, "Semester I").getOrThrow()

        adminRepo.upsertFaculty(emptyFacId, "Empty Faculty", "No deps").getOrThrow()
        adminRepo.upsertDepartment(emptyDeptId, "Empty Department", emptyFacId, "No deps").getOrThrow()
      }

      // Blocked: faculty with dependent department
      val blockedFac = withTimeout(DEFAULT_TIMEOUT_MS) { adminRepo.deleteFaculty(facWithDeptId, "test") }
      assertTrue("Faculty with dependent records must be blocked", blockedFac.isFailure)
      assertTrue(firestore.collection("faculties").document(facWithDeptId).get().await().exists())
      assertTrue(firestore.collection("departments").document(deptWithCourseId).get().await().exists())

      // Blocked: department with dependent teachers/courses
      val blockedDept = withTimeout(DEFAULT_TIMEOUT_MS) { adminRepo.deleteDepartment(deptWithCourseId, "test") }
      assertTrue("Department with dependent records must be blocked", blockedDept.isFailure)
      assertTrue(firestore.collection("departments").document(deptWithCourseId).get().await().exists())
      assertTrue(firestore.collection("courses").document(crsId).get().await().exists())

      // Allowed: delete empty department first, then empty faculty
      val blockedEmptyFacWhileDeptExists = withTimeout(DEFAULT_TIMEOUT_MS) { adminRepo.deleteFaculty(emptyFacId, "too early") }
      assertTrue("Faculty with even an empty child department must be blocked", blockedEmptyFacWhileDeptExists.isFailure)

      val deletedDept = withTimeout(DEFAULT_TIMEOUT_MS) { adminRepo.deleteDepartment(emptyDeptId, "cleanup").getOrThrow() }
      assertEquals(emptyDeptId, deletedDept.id)
      assertFalse(firestore.collection("departments").document(emptyDeptId).get().await().exists())

      val deletedFac = withTimeout(DEFAULT_TIMEOUT_MS) { adminRepo.deleteFaculty(emptyFacId, "cleanup").getOrThrow() }
      assertEquals(emptyFacId, deletedFac.id)
      assertFalse(firestore.collection("faculties").document(emptyFacId).get().await().exists())
    }

  @Test
  fun `19 safe teacher and course delete or archive preserves evaluation history and blocks new evaluations`() =
    runBlocking {
      val suffix = UUID.randomUUID().toString().take(6)
      val facId = "fac_tc_$suffix"
      val deptSeId = "dep_se_tc_$suffix"
      val deptCsId = "dep_cs_tc_$suffix"
      val semId = "sem_tc_$suffix"

      val tchSeFree = "tch_free_se_$suffix"
      val tchSeUsed = "tch_used_se_$suffix"
      val tchCsFree = "tch_free_cs_$suffix"
      val tchSupFree = "tch_free_sup_$suffix"
      val crsSeFree = "crs_free_se_$suffix"
      val crsSeUsed = "crs_used_se_$suffix"
      val crsCsFree = "crs_free_cs_$suffix"
      val crsSupFree = "crs_free_sup_$suffix"

      val deptAdminSeEmail = "dept_se_tc_$suffix@wcu.edu.et"
      val deptAdminSeUid = signInVerifiedTestUser(deptAdminSeEmail)
      val stuSeEmail = "stu_se_tc_$suffix@wcu.edu.et"
      val stuSeUid = signInVerifiedTestUser(stuSeEmail)

      signInVerifiedAdminTestUser(TEST_SUPER_ADMIN_EMAIL)
      val adminRepo = AdminManagementRepository(firestore, auth)
      val userRepo = UserProfileRepository(firestore, auth)
      val studentRepo = StudentDashboardRepository(firestore, auth)
      val superAdminRecord =
        checkNotNull(withTimeout(DEFAULT_TIMEOUT_MS) { userRepo.resolveAdminAccountRecord().getOrThrow() })

      withTimeout(DEFAULT_TIMEOUT_MS) {
        adminRepo.upsertFaculty(facId, "Engineering TC", "CET").getOrThrow()
        adminRepo.upsertDepartment(deptSeId, "SE TC", facId, "SE").getOrThrow()
        adminRepo.upsertDepartment(deptCsId, "CS TC", facId, "CS").getOrThrow()
        adminRepo.upsertSemester(semId, "Semester I", "2026/27", true, true).getOrThrow()
        adminRepo.createDepartmentAdminAccount(deptAdminSeUid, "SE Head TC", deptAdminSeEmail, facId, deptSeId).getOrThrow()

        adminRepo.upsertTeacher(tchSeFree, "Free SE Teacher", "free_se_$suffix@wcu.edu.et", facId, deptSeId, "SE", true, UserProfile.ROLE_SUPER_ADMIN, "").getOrThrow()
        adminRepo.upsertTeacher(tchSeUsed, "Used SE Teacher", "used_se_$suffix@wcu.edu.et", facId, deptSeId, "SE", true, UserProfile.ROLE_SUPER_ADMIN, "").getOrThrow()
        adminRepo.upsertTeacher(tchCsFree, "Free CS Teacher", "free_cs_$suffix@wcu.edu.et", facId, deptCsId, "CS", true, UserProfile.ROLE_SUPER_ADMIN, "").getOrThrow()
        adminRepo.upsertTeacher(tchSupFree, "Sup Free Teacher", "free_sup_$suffix@wcu.edu.et", facId, deptCsId, "CS", true, UserProfile.ROLE_SUPER_ADMIN, "").getOrThrow()

        adminRepo.upsertCourse(crsSeFree, "SE201", "Unused Course", tchSeFree, deptSeId, semId, "2026/27", true, UserProfile.ROLE_SUPER_ADMIN, "", 3, "Semester I").getOrThrow()
        adminRepo.upsertCourse(crsSeUsed, "SE202", "Evaluated Course", tchSeUsed, deptSeId, semId, "2026/27", true, UserProfile.ROLE_SUPER_ADMIN, "", 3, "Semester I").getOrThrow()
        adminRepo.upsertCourse(crsCsFree, "CS201", "CS Course", tchCsFree, deptCsId, semId, "2026/27", true, UserProfile.ROLE_SUPER_ADMIN, "", 3, "Semester I").getOrThrow()
        adminRepo.upsertCourse(crsSupFree, "CS202", "Sup Course", tchSupFree, deptCsId, semId, "2026/27", true, UserProfile.ROLE_SUPER_ADMIN, "", 3, "Semester I").getOrThrow()
      }

      // Register & approve SE student, submit evaluation for (tchSeUsed, crsSeUsed)
      signInVerifiedTestUser(stuSeEmail)
      withTimeout(DEFAULT_TIMEOUT_MS) {
        userRepo.createStudentProfile("Eval Student TC", stuSeEmail, "WCU/8811/16", facId, deptSeId, 3, "2026/27", "Semester I").getOrThrow()
      }
      signInVerifiedAdminTestUser(TEST_SUPER_ADMIN_EMAIL)
      withTimeout(DEFAULT_TIMEOUT_MS) {
        adminRepo.reviewStudentAcademicRegistration(stuSeUid, true, "", superAdminRecord).getOrThrow()
      }
      signInVerifiedTestUser(stuSeEmail)
      val evalId =
        withTimeout(DEFAULT_TIMEOUT_MS) {
          studentRepo.submitTeacherEvaluation(
            studentUid = stuSeUid,
            teacherId = tchSeUsed,
            courseId = crsSeUsed,
            questionRatings = (1..18).associate { "q_$it" to 5 },
            comment = "Must remain intact",
          ).getOrThrow().evaluationId
        }

      // Dept Admin (SE): blocked cross-dept deletes; deletes free own-dept course & teacher; archives used own-dept course & teacher
      signInVerifiedTestUser(deptAdminSeEmail)
      val seAdminRecord =
        checkNotNull(withTimeout(DEFAULT_TIMEOUT_MS) { userRepo.resolveAdminAccountRecord().getOrThrow() })

      assertTrue(withTimeout(DEFAULT_TIMEOUT_MS) { adminRepo.deleteOrArchiveTeacher(tchCsFree, seAdminRecord, "cross dept") }.isFailure)
      assertTrue(withTimeout(DEFAULT_TIMEOUT_MS) { adminRepo.deleteOrArchiveCourse(crsCsFree, seAdminRecord, "cross dept") }.isFailure)

      val delFreeCrs = withTimeout(DEFAULT_TIMEOUT_MS) { adminRepo.deleteOrArchiveCourse(crsSeFree, seAdminRecord, "cancelled").getOrThrow() }
      assertTrue(delFreeCrs is CourseDeleteOutcome.Deleted)
      val delFreeTch = withTimeout(DEFAULT_TIMEOUT_MS) { adminRepo.deleteOrArchiveTeacher(tchSeFree, seAdminRecord, "left").getOrThrow() }
      assertTrue(delFreeTch is TeacherDeleteOutcome.Deleted)

      val archUsedCrs = withTimeout(DEFAULT_TIMEOUT_MS) { adminRepo.deleteOrArchiveCourse(crsSeUsed, seAdminRecord, "retired").getOrThrow() }
      assertTrue(archUsedCrs is CourseDeleteOutcome.Archived)
      val archUsedTch = withTimeout(DEFAULT_TIMEOUT_MS) { adminRepo.deleteOrArchiveTeacher(tchSeUsed, seAdminRecord, "retired").getOrThrow() }
      assertTrue(archUsedTch is TeacherDeleteOutcome.Archived)

      // Evaluation history remains intact
      assertTrue(firestore.collection("evaluations").document(evalId).get().await().exists())

      // Verify student CANNOT submit new evaluations for archived teacher/course
      signInVerifiedTestUser(stuSeEmail)
      val retryEval =
        withTimeout(DEFAULT_TIMEOUT_MS) {
          studentRepo.submitTeacherEvaluation(
            studentUid = stuSeUid,
            teacherId = tchSeUsed,
            courseId = crsSeUsed,
            questionRatings = (1..18).associate { "q_$it" to 4 },
            comment = "Should fail",
          )
        }
      assertTrue("Archived teacher and course must reject new evaluations", retryEval.isFailure)

      // Super Admin: delete eligible course & teacher across departments
      signInVerifiedAdminTestUser(TEST_SUPER_ADMIN_EMAIL)
      assertFalse(firestore.collection("courses").document(crsSeFree).get().await().exists())
      assertFalse(firestore.collection("teachers").document(tchSeFree).get().await().exists())
      assertEquals(false, firestore.collection("courses").document(crsSeUsed).get().await().getBoolean("isActive"))
      assertEquals(false, firestore.collection("teachers").document(tchSeUsed).get().await().getBoolean("isActive"))

      val supDelCrs = withTimeout(DEFAULT_TIMEOUT_MS) { adminRepo.deleteOrArchiveCourse(crsSupFree, superAdminRecord, "cleanup").getOrThrow() }
      assertTrue(supDelCrs is CourseDeleteOutcome.Deleted)
      val supDelTch = withTimeout(DEFAULT_TIMEOUT_MS) { adminRepo.deleteOrArchiveTeacher(tchSupFree, superAdminRecord, "cleanup").getOrThrow() }
      assertTrue(supDelTch is TeacherDeleteOutcome.Deleted)
    }

  private companion object {
    const val DEFAULT_TIMEOUT_MS = 5000L
  }
}
