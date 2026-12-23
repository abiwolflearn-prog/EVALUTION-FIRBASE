package com.example.data.repository

import com.example.base.FirestoreEmulatorTestBase
import com.example.data.model.CourseAssignmentOptions
import com.example.data.model.TeacherEvaluation
import com.example.data.model.UserProfile
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestoreException
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Emulator-backed test suite for academic year and semester-based course assignments
 * managed by Department Admins, student visibility filtering, evaluation eligibility,
 * Firestore security rules enforcement, and Super Admin backward compatibility.
 */
class DepartmentCourseAssignmentRuleTest : FirestoreEmulatorTestBase() {

  @Test
  fun `1 department admin creates edits deactivates and reactivates courses by year and semester`() =
    runBlocking {
      val s = UUID.randomUUID().toString().take(6)
      val facId = "fac_dca_$s"
      val deptSeId = "dep_se_dca_$s"
      val deptCsId = "dep_cs_dca_$s"
      val sem1Id = "sem_2026_1_$s"
      val sem2Id = "sem_2026_2_$s"
      val tchSe1Id = "tch_se1_$s"
      val tchSe2Id = "tch_se2_$s"
      val tchCsId = "tch_cs_$s"
      val crsSe1Id = "crs_se1_$s"
      val crsSe6Id = "crs_se6_$s"
      val crsCsId = "crs_cs_$s"

      val deptAdminEmail = "dept_se_dca_$s@wcu.edu.et"
      val deptAdminUid = signInVerifiedTestUser(deptAdminEmail)

      signInVerifiedAdminTestUser(TEST_SUPER_ADMIN_EMAIL)
      val adminRepo = AdminManagementRepository(firestore, auth)
      val userRepo = UserProfileRepository(firestore, auth)

      withTimeout(TIMEOUT_MS) {
        adminRepo.upsertFaculty(facId, "Engineering", "CET").getOrThrow()
        adminRepo.upsertDepartment(deptSeId, "Software Engineering", facId, "SE").getOrThrow()
        adminRepo.upsertDepartment(deptCsId, "Computer Science", facId, "CS").getOrThrow()
        adminRepo.upsertSemester(sem1Id, "Semester 1", "2026/27", isActive = true, isEvaluationOpen = true).getOrThrow()
        adminRepo.upsertSemester(sem2Id, "Semester 2", "2026/27", isActive = true, isEvaluationOpen = true).getOrThrow()

        adminRepo.upsertTeacher(
          teacherId = tchSe1Id,
          fullName = "Dr. SE One",
          email = "se1.$s@wcu.edu.et",
          facultyId = facId,
          departmentId = deptSeId,
          specialization = "SE",
          actorRole = UserProfile.ROLE_SUPER_ADMIN,
        ).getOrThrow()
        adminRepo.upsertTeacher(
          teacherId = tchSe2Id,
          fullName = "Dr. SE Two",
          email = "se2.$s@wcu.edu.et",
          facultyId = facId,
          departmentId = deptSeId,
          specialization = "Systems",
          actorRole = UserProfile.ROLE_SUPER_ADMIN,
        ).getOrThrow()
        adminRepo.upsertTeacher(
          teacherId = tchCsId,
          fullName = "Dr. CS Foreign",
          email = "cs.$s@wcu.edu.et",
          facultyId = facId,
          departmentId = deptCsId,
          specialization = "AI",
          actorRole = UserProfile.ROLE_SUPER_ADMIN,
        ).getOrThrow()

        // Super Admin creates a CS course to verify Department Admin isolation
        adminRepo.upsertCourse(
          courseId = crsCsId,
          courseCode = "COSC301",
          courseName = "CS Algorithms",
          teacherId = tchCsId,
          departmentId = deptCsId,
          semesterId = sem1Id,
          academicYear = "2026/27",
          yearOfStudy = 3,
          semester = CourseAssignmentOptions.SEMESTER_1,
          actorRole = UserProfile.ROLE_SUPER_ADMIN,
        ).getOrThrow()

        adminRepo.createDepartmentAdminAccount(
          targetUid = deptAdminUid,
          fullName = "SE Department Head",
          email = deptAdminEmail,
          facultyId = facId,
          departmentId = deptSeId,
        ).getOrThrow()
      }

      // Sign in as SE Department Admin
      signInVerifiedTestUser(deptAdminEmail)
      val deptAdmin = checkNotNull(withTimeout(TIMEOUT_MS) { userRepo.resolveAdminAccountRecord().getOrThrow() })

      // 1a. Create 1st Year Semester 1 assignment (tests resource == null get check + create)
      val createdYr1 =
        withTimeout(TIMEOUT_MS) {
          adminRepo.upsertCourse(
            courseId = crsSe1Id,
            courseCode = "SENG101",
            courseName = "Intro to Software Engineering",
            teacherId = tchSe1Id,
            departmentId = deptSeId,
            semesterId = sem1Id,
            academicYear = "2026/27",
            isActive = true,
            actorRole = UserProfile.ROLE_DEPARTMENT_ADMIN,
            actorAssignedDepartmentId = deptSeId,
            yearOfStudy = 1,
            semester = CourseAssignmentOptions.SEMESTER_1,
          ).getOrThrow()
        }
      assertEquals(1, createdYr1.yearOfStudy)
      assertEquals(CourseAssignmentOptions.SEMESTER_1, createdYr1.semester)
      assertTrue(createdYr1.isActive)

      // 1b. Create 6th Year Semester 2 assignment
      val createdYr6 =
        withTimeout(TIMEOUT_MS) {
          adminRepo.upsertCourse(
            courseId = crsSe6Id,
            courseCode = "SENG602",
            courseName = "Capstone Research",
            teacherId = tchSe2Id,
            departmentId = deptSeId,
            semesterId = sem2Id,
            academicYear = "2026/27",
            isActive = true,
            actorRole = UserProfile.ROLE_DEPARTMENT_ADMIN,
            actorAssignedDepartmentId = deptSeId,
            yearOfStudy = 6,
            semester = CourseAssignmentOptions.SEMESTER_2,
          ).getOrThrow()
        }
      assertEquals(6, createdYr6.yearOfStudy)
      assertEquals(CourseAssignmentOptions.SEMESTER_2, createdYr6.semester)

      // 1c. Edit assignment (change year, semester, teacher)
      val updated =
        withTimeout(TIMEOUT_MS) {
          adminRepo.upsertCourse(
            courseId = crsSe1Id,
            courseCode = "SENG202",
            courseName = "Software Requirements",
            teacherId = tchSe2Id,
            departmentId = deptSeId,
            semesterId = sem2Id,
            academicYear = "2026/27",
            isActive = true,
            actorRole = UserProfile.ROLE_DEPARTMENT_ADMIN,
            actorAssignedDepartmentId = deptSeId,
            yearOfStudy = 2,
            semester = CourseAssignmentOptions.SEMESTER_2,
          ).getOrThrow()
        }
      assertEquals(2, updated.yearOfStudy)
      assertEquals(CourseAssignmentOptions.SEMESTER_2, updated.semester)
      assertEquals(tchSe2Id, updated.teacherId)

      // 1d. Deactivate and reactivate assignment
      val deactivated =
        withTimeout(TIMEOUT_MS) {
          adminRepo.setDepartmentCourseActiveStatus(crsSe1Id, isActive = false, adminRecord = deptAdmin).getOrThrow()
        }
      assertFalse(deactivated.isActive)

      val reactivated =
        withTimeout(TIMEOUT_MS) {
          adminRepo.setDepartmentCourseActiveStatus(crsSe1Id, isActive = true, adminRecord = deptAdmin).getOrThrow()
        }
      assertTrue(reactivated.isActive)

      // 1e. Validation rejects missing/out-of-range yearOfStudy and invalid semester
      val invalidYearNull =
        withTimeout(TIMEOUT_MS) {
          adminRepo.upsertCourse(
            courseId = "crs_bad_null_$s",
            courseCode = "SENG900",
            courseName = "Invalid Null Year",
            teacherId = tchSe1Id,
            departmentId = deptSeId,
            semesterId = sem1Id,
            academicYear = "2026/27",
            actorRole = UserProfile.ROLE_DEPARTMENT_ADMIN,
            actorAssignedDepartmentId = deptSeId,
            yearOfStudy = null,
            semester = CourseAssignmentOptions.SEMESTER_1,
          )
        }
      assertTrue("Null yearOfStudy must be rejected for Department Admin", invalidYearNull.isFailure)

      val invalidYearSeven =
        withTimeout(TIMEOUT_MS) {
          adminRepo.upsertCourse(
            courseId = "crs_bad_7_$s",
            courseCode = "SENG907",
            courseName = "Invalid Year 7",
            teacherId = tchSe1Id,
            departmentId = deptSeId,
            semesterId = sem1Id,
            academicYear = "2026/27",
            actorRole = UserProfile.ROLE_DEPARTMENT_ADMIN,
            actorAssignedDepartmentId = deptSeId,
            yearOfStudy = 7,
            semester = CourseAssignmentOptions.SEMESTER_1,
          )
        }
      assertTrue("yearOfStudy = 7 must be rejected", invalidYearSeven.isFailure)

      val invalidSemester =
        withTimeout(TIMEOUT_MS) {
          adminRepo.upsertCourse(
            courseId = "crs_bad_sem_$s",
            courseCode = "SENG908",
            courseName = "Invalid Semester",
            teacherId = tchSe1Id,
            departmentId = deptSeId,
            semesterId = sem1Id,
            academicYear = "2026/27",
            actorRole = UserProfile.ROLE_DEPARTMENT_ADMIN,
            actorAssignedDepartmentId = deptSeId,
            yearOfStudy = 3,
            semester = "Summer",
          )
        }
      assertTrue("Non-1/2 semester must be rejected", invalidSemester.isFailure)

      // 2a. Blocked from assigning a teacher from another department (repo + direct Firestore write)
      val crossDeptTeacherAssign =
        withTimeout(TIMEOUT_MS) {
          adminRepo.upsertCourse(
            courseId = "crs_foreign_tch_$s",
            courseCode = "SENG399",
            courseName = "Cross Dept Teacher",
            teacherId = tchCsId,
            departmentId = deptSeId,
            semesterId = sem1Id,
            academicYear = "2026/27",
            actorRole = UserProfile.ROLE_DEPARTMENT_ADMIN,
            actorAssignedDepartmentId = deptSeId,
            yearOfStudy = 3,
            semester = CourseAssignmentOptions.SEMESTER_1,
          )
        }
      assertTrue("Assigning teacher from another dept must fail in repo", crossDeptTeacherAssign.isFailure)

      assertPermissionDenied("Direct Firestore create with teacher from another dept must fail") {
        firestore.collection(AdminManagementRepository.COLLECTION_COURSES)
          .document("crs_direct_foreign_tch_$s")
          .set(
            mapOf(
              "id" to "crs_direct_foreign_tch_$s",
              "courseCode" to "SENG398",
              "courseName" to "Foreign Teacher Direct",
              "teacherId" to tchCsId,
              "departmentId" to deptSeId,
              "semesterId" to sem1Id,
              "academicYear" to "2026/27",
              "yearOfStudy" to 3,
              "semester" to "Semester 1",
              "isActive" to true,
            )
          )
          .await()
      }

      // 2b. Blocked from creating/modifying/toggling another department's course (repo + direct Firestore)
      val crossDeptToggle =
        withTimeout(TIMEOUT_MS) {
          adminRepo.setDepartmentCourseActiveStatus(crsCsId, isActive = false, adminRecord = deptAdmin)
        }
      assertTrue("Toggling another dept's course must fail", crossDeptToggle.isFailure)

      assertPermissionDenied("Direct Firestore read of another dept's course must fail") {
        firestore.collection(AdminManagementRepository.COLLECTION_COURSES)
          .document(crsCsId)
          .get()
          .await()
      }

      assertPermissionDenied("Direct Firestore update of another dept's course must fail") {
        firestore.collection(AdminManagementRepository.COLLECTION_COURSES)
          .document(crsCsId)
          .update("isActive", false)
          .await()
      }

      assertPermissionDenied("Direct Firestore create missing yearOfStudy/semester must fail for Dept Admin") {
        firestore.collection(AdminManagementRepository.COLLECTION_COURSES)
          .document("crs_no_yr_sem_$s")
          .set(
            mapOf(
              "id" to "crs_no_yr_sem_$s",
              "courseCode" to "SENG377",
              "courseName" to "Missing Assignment Fields",
              "teacherId" to tchSe1Id,
              "departmentId" to deptSeId,
              "semesterId" to sem1Id,
              "academicYear" to "2026/27",
              "isActive" to true,
            )
          )
          .await()
      }
    }

  @Test
  fun `2 student visibility and evaluation eligibility enforce department year semester and active status`() =
    runBlocking {
      val s = UUID.randomUUID().toString().take(6)
      val facId = "fac_vis_$s"
      val deptSeId = "dep_se_vis_$s"
      val deptCsId = "dep_cs_vis_$s"
      val sem1Id = "sem_2026_1_$s"
      val sem2Id = "sem_2026_2_$s"

      val tchEligibleId = "tch_elig_$s"
      val tchUnassignedId = "tch_unass_$s"
      val tchInactiveId = "tch_inact_$s"
      val tchWrongYearId = "tch_wryr_$s"
      val tchWrongSemId = "tch_wrsem_$s"
      val tchCsId = "tch_cs_vis_$s"

      val crsEligibleId = "crs_elig_$s"
      val crsInactiveId = "crs_inact_$s"
      val crsInactiveTeacherId = "crs_inact_tch_$s"
      val crsWrongYearId = "crs_wryr_$s"
      val crsWrongSemId = "crs_wrsem_$s"
      val crsWrongDeptId = "crs_wrdept_$s"
      val crsLegacyNoYearId = "crs_legacy_$s"

      signInVerifiedAdminTestUser(TEST_SUPER_ADMIN_EMAIL)
      val adminRepo = AdminManagementRepository(firestore, auth)
      val userRepo = UserProfileRepository(firestore, auth)
      val studentRepo = StudentDashboardRepository(firestore, auth)
      val dirRepo = AcademicDirectoryRepository(firestore, auth)

      withTimeout(TIMEOUT_MS) {
        adminRepo.upsertFaculty(facId, "Engineering", "CET").getOrThrow()
        adminRepo.upsertDepartment(deptSeId, "Software Engineering", facId, "SE").getOrThrow()
        adminRepo.upsertDepartment(deptCsId, "Computer Science", facId, "CS").getOrThrow()
        adminRepo.upsertSemester(sem1Id, "Semester 1", "2026/27", isActive = true, isEvaluationOpen = true).getOrThrow()
        adminRepo.upsertSemester(sem2Id, "Semester 2", "2026/27", isActive = true, isEvaluationOpen = true).getOrThrow()

        adminRepo.upsertTeacher(tchEligibleId, "Dr. Eligible", "elig.$s@wcu.edu.et", facId, deptSeId, "Arch", isActive = true, actorRole = UserProfile.ROLE_SUPER_ADMIN).getOrThrow()
        adminRepo.upsertTeacher(tchUnassignedId, "Dr. Unassigned", "unass.$s@wcu.edu.et", facId, deptSeId, "Net", isActive = true, actorRole = UserProfile.ROLE_SUPER_ADMIN).getOrThrow()
        adminRepo.upsertTeacher(tchInactiveId, "Dr. Inactive", "inact.$s@wcu.edu.et", facId, deptSeId, "Old", isActive = false, actorRole = UserProfile.ROLE_SUPER_ADMIN).getOrThrow()
        adminRepo.upsertTeacher(tchWrongYearId, "Dr. Year Four", "yr4.$s@wcu.edu.et", facId, deptSeId, "AI", isActive = true, actorRole = UserProfile.ROLE_SUPER_ADMIN).getOrThrow()
        adminRepo.upsertTeacher(tchWrongSemId, "Dr. Sem Two", "sem2.$s@wcu.edu.et", facId, deptSeId, "Cloud", isActive = true, actorRole = UserProfile.ROLE_SUPER_ADMIN).getOrThrow()
        adminRepo.upsertTeacher(tchCsId, "Dr. CS Teacher", "cs.$s@wcu.edu.et", facId, deptCsId, "DB", isActive = true, actorRole = UserProfile.ROLE_SUPER_ADMIN).getOrThrow()

        // Eligible: SE, Year 3, Semester 1, active course + active teacher
        adminRepo.upsertCourse(crsEligibleId, "SENG301", "Software Design", tchEligibleId, deptSeId, sem1Id, "2026/27", isActive = true, actorRole = UserProfile.ROLE_SUPER_ADMIN, yearOfStudy = 3, semester = "Semester 1").getOrThrow()
        // Inactive course: SE, Year 3, Semester 1, isActive = false
        adminRepo.upsertCourse(crsInactiveId, "SENG302", "Disabled Course", tchEligibleId, deptSeId, sem1Id, "2026/27", isActive = false, actorRole = UserProfile.ROLE_SUPER_ADMIN, yearOfStudy = 3, semester = "Semester 1").getOrThrow()
        // Active course with inactive teacher
        adminRepo.upsertCourse(crsInactiveTeacherId, "SENG303", "Inactive Teacher Course", tchInactiveId, deptSeId, sem1Id, "2026/27", isActive = true, actorRole = UserProfile.ROLE_SUPER_ADMIN, yearOfStudy = 3, semester = "Semester 1").getOrThrow()
        // Wrong year: SE, Year 4, Semester 1
        adminRepo.upsertCourse(crsWrongYearId, "SENG401", "Year 4 Course", tchWrongYearId, deptSeId, sem1Id, "2026/27", isActive = true, actorRole = UserProfile.ROLE_SUPER_ADMIN, yearOfStudy = 4, semester = "Semester 1").getOrThrow()
        // Wrong semester: SE, Year 3, Semester 2
        adminRepo.upsertCourse(crsWrongSemId, "SENG304", "Semester 2 Course", tchWrongSemId, deptSeId, sem2Id, "2026/27", isActive = true, actorRole = UserProfile.ROLE_SUPER_ADMIN, yearOfStudy = 3, semester = "Semester 2").getOrThrow()
        // Wrong department: CS, Year 3, Semester 1
        adminRepo.upsertCourse(crsWrongDeptId, "COSC301", "CS Course", tchCsId, deptCsId, sem1Id, "2026/27", isActive = true, actorRole = UserProfile.ROLE_SUPER_ADMIN, yearOfStudy = 3, semester = "Semester 1").getOrThrow()
        // Super Admin legacy course without yearOfStudy/semester must still succeed!
        val legacyCourse = adminRepo.upsertCourse(crsLegacyNoYearId, "SENG999", "Legacy Super Admin Course", tchUnassignedId, deptSeId, sem1Id, "2026/27", isActive = true, actorRole = UserProfile.ROLE_SUPER_ADMIN).getOrThrow()
        assertNotNull(legacyCourse)
        assertEquals(null, legacyCourse.yearOfStudy)
        assertEquals("", legacyCourse.semester)
      }

      // Register & approve SE Year 3, Semester I student (tests normalization "Semester I" -> "Semester 1")
      val studentEmail = "stu_se_y3_$s@wcu.edu.et"
      val studentUid = signInVerifiedTestUser(studentEmail)
      withTimeout(TIMEOUT_MS) {
        userRepo.createStudentProfile(
          fullName = "Eligible Student",
          email = studentEmail,
          studentId = "WCU/3030/16",
          facultyId = facId,
          departmentId = deptSeId,
          yearOfStudy = 3,
          academicYear = "2026/27",
          semester = "Semester I",
        ).getOrThrow()
      }

      signInVerifiedAdminTestUser(TEST_SUPER_ADMIN_EMAIL)
      val superAdminRecord = checkNotNull(userRepo.resolveAdminAccountRecord().getOrThrow())
      val approvedProfile =
        withTimeout(TIMEOUT_MS) {
          adminRepo.reviewStudentAcademicRegistration(studentUid, approve = true, adminRecord = superAdminRecord).getOrThrow()
        }

      signInVerifiedTestUser(studentEmail)

      // 2a. Dashboard returns ONLY eligible course & active assigned teacher
      val dashboard = withTimeout(TIMEOUT_MS) { studentRepo.loadStudentDashboard(studentUid).getOrThrow() }
      assertEquals(1, dashboard.totalEligibleCourses)
      assertEquals(1, dashboard.totalAvailableTeachers)
      assertEquals(listOf(tchEligibleId), dashboard.availableTeachers.map { it.id })
      assertEquals(listOf(crsEligibleId), dashboard.pendingEvaluations.map { it.course.id })

      // 2b. Real-time flow agrees
      val streamed = withTimeout(TIMEOUT_MS) { studentRepo.observeStudentDashboard(approvedProfile).first() }
      assertEquals(1, streamed.totalEligibleCourses)
      assertEquals(listOf(tchEligibleId), streamed.availableTeachers.map { it.id })

      // 2c. AcademicDirectoryRepository scopes courses to student's dept, year, and normalized semester
      val snapshot = withTimeout(TIMEOUT_MS) {
        dirRepo.loadAcademicDirectorySnapshot(studentUid = studentUid, studentProfile = approvedProfile).getOrThrow()
      }
      val visibleCourseIds = snapshot.courses.map { it.id }.toSet()
      assertTrue(visibleCourseIds.contains(crsEligibleId))
      assertFalse(visibleCourseIds.contains(crsInactiveId))
      assertFalse(visibleCourseIds.contains(crsWrongYearId))
      assertFalse(visibleCourseIds.contains(crsWrongSemId))
      assertFalse(visibleCourseIds.contains(crsWrongDeptId))
      assertFalse(visibleCourseIds.contains(crsLegacyNoYearId))

      // 2d. Direct Firestore get on ineligible courses returns PERMISSION_DENIED
      for (blockedCourseId in listOf(crsInactiveId, crsWrongYearId, crsWrongSemId, crsWrongDeptId, crsLegacyNoYearId)) {
        assertPermissionDenied("Student must not read ineligible course $blockedCourseId") {
          firestore.collection(StudentDashboardRepository.COLLECTION_COURSES)
            .document(blockedCourseId)
            .get()
            .await()
        }
      }

      // 2e. Ineligible evaluations rejected by BOTH repository and direct Firestore rules
      val ratings = (1..18).associate { "q_$it" to 4 }
      val evalCases =
        listOf(
          Triple(crsInactiveId, tchEligibleId, sem1Id) to "inactive course",
          Triple(crsInactiveTeacherId, tchInactiveId, sem1Id) to "inactive teacher",
          Triple(crsWrongYearId, tchWrongYearId, sem1Id) to "wrong year",
          Triple(crsWrongSemId, tchWrongSemId, sem2Id) to "wrong semester",
          Triple(crsWrongDeptId, tchCsId, sem1Id) to "wrong department",
          Triple(crsEligibleId, tchUnassignedId, sem1Id) to "wrong teacher for course",
        )
      for ((triple, label) in evalCases) {
        val (courseId, teacherId, semesterId) = triple
        val repoResult =
          withTimeout(TIMEOUT_MS) {
            studentRepo.submitTeacherEvaluation(
              studentUid = studentUid,
              teacherId = teacherId,
              courseId = courseId,
              questionRatings = ratings,
              comment = "Should fail: $label",
            )
          }
        assertTrue("Repository must reject evaluation for $label", repoResult.isFailure)

        val evalId = TeacherEvaluation.buildCompositeId(studentUid, teacherId, courseId, semesterId)
        val evalDeptId = if (courseId == crsWrongDeptId) deptCsId else deptSeId
        assertPermissionDenied("Firestore rules must reject evaluation for $label") {
          firestore.collection(StudentDashboardRepository.COLLECTION_EVALUATIONS)
            .document(evalId)
            .set(
              mapOf(
                "evaluationId" to evalId,
                "studentId" to studentUid,
                "teacherId" to teacherId,
                "courseId" to courseId,
                "departmentId" to evalDeptId,
                "facultyId" to facId,
                "semesterId" to semesterId,
                "academicYear" to "2026/27",
                "categoryRatings" to (1..6).associate { "cat_$it" to 4.0 },
                "questionRatings" to ratings,
                "overallScore" to 4.0,
                "comment" to "Direct write must fail: $label",
                "submittedAt" to FieldValue.serverTimestamp(),
                "status" to TeacherEvaluation.STATUS_SUBMITTED,
              )
            )
            .await()
        }
      }

      // 2f. Eligible evaluation succeeds!
      val submitted =
        withTimeout(TIMEOUT_MS) {
          studentRepo.submitTeacherEvaluation(
            studentUid = studentUid,
            teacherId = tchEligibleId,
            courseId = crsEligibleId,
            questionRatings = ratings,
            comment = "Eligible evaluation",
          ).getOrThrow()
        }
      assertEquals(crsEligibleId, submitted.courseId)
      assertEquals(tchEligibleId, submitted.teacherId)
    }

  @Test
  fun `3 dept admin creates teacher and course and student sees canonical legacy and missing-id records`() =
    runBlocking {
      val s = UUID.randomUUID().toString().take(6)
      val facId = "fac_e2e_$s"
      val deptId = "dep_cs_e2e_$s"
      val sem1Id = "sem_2026_1_e2e_$s"
      val tchActiveId = "tch_e2e_act_$s"
      val tchInactiveId = "tch_e2e_inact_$s"
      val tchMissingIdField = "tch_e2e_noid_$s"
      val crsCanonId = "crs_e2e_canon_$s"
      val crsLegacyId = "crs_e2e_leg_$s"

      val deptAdminEmail = "dept_cs_e2e_$s@wcu.edu.et"
      val deptAdminUid = signInVerifiedTestUser(deptAdminEmail)

      signInVerifiedAdminTestUser(TEST_SUPER_ADMIN_EMAIL)
      val adminRepo = AdminManagementRepository(firestore, auth)
      val userRepo = UserProfileRepository(firestore, auth)
      val studentRepo = StudentDashboardRepository(firestore, auth)
      val dirRepo = AcademicDirectoryRepository(firestore, auth)

      withTimeout(TIMEOUT_MS) {
        adminRepo.upsertFaculty(facId, "Engineering and Technology", "CET").getOrThrow()
        adminRepo.upsertDepartment(deptId, "Computer Science", facId, "CS").getOrThrow()
        adminRepo.upsertSemester(sem1Id, "Semester 1", "2026/27", isActive = true, isEvaluationOpen = true).getOrThrow()
        adminRepo.createDepartmentAdminAccount(
          targetUid = deptAdminUid,
          fullName = "CS Department Head",
          email = deptAdminEmail,
          facultyId = facId,
          departmentId = deptId,
        ).getOrThrow()
      }

      // 1. Department Admin creates active teacher and inactive teacher (and blank specialization is rejected)
      signInVerifiedTestUser(deptAdminEmail)
      withTimeout(TIMEOUT_MS) {
        val blankSpecResult =
          adminRepo.upsertTeacher(
            teacherId = "tch_bad_spec_$s",
            fullName = "Dr. Blank Spec",
            email = "badspec.$s@wcu.edu.et",
            facultyId = facId,
            departmentId = deptId,
            specialization = " ",
            isActive = true,
            actorRole = UserProfile.ROLE_DEPARTMENT_ADMIN,
            actorAssignedDepartmentId = deptId,
          )
        assertTrue("Blank specialization must fail validation", blankSpecResult.isFailure)

        val createdTeacher =
          adminRepo.upsertTeacher(
            teacherId = tchActiveId,
            fullName = "Dr. Abebe Kebede",
            email = "abebe.$s@wcu.edu.et",
            facultyId = facId,
            departmentId = deptId,
            specialization = "Distributed Systems",
            isActive = true,
            actorRole = UserProfile.ROLE_DEPARTMENT_ADMIN,
            actorAssignedDepartmentId = deptId,
          ).getOrThrow()
        assertEquals(tchActiveId, createdTeacher.id)
        assertEquals(deptId, createdTeacher.departmentId)
        assertTrue(createdTeacher.isActive)

        adminRepo.upsertTeacher(
          teacherId = tchInactiveId,
          fullName = "Dr. Archived",
          email = "arch.$s@wcu.edu.et",
          facultyId = facId,
          departmentId = deptId,
          specialization = "Legacy",
          isActive = false,
          actorRole = UserProfile.ROLE_DEPARTMENT_ADMIN,
          actorAssignedDepartmentId = deptId,
        ).getOrThrow()

        // 2. Assigning an inactive teacher to a new course is blocked
        val inactiveAssignResult =
          adminRepo.upsertCourse(
            courseId = "crs_inact_assign_$s",
            courseCode = "COSC399",
            courseName = "Should Reject Inactive Teacher",
            teacherId = tchInactiveId,
            departmentId = deptId,
            semesterId = sem1Id,
            academicYear = "2026/27",
            isActive = true,
            actorRole = UserProfile.ROLE_DEPARTMENT_ADMIN,
            actorAssignedDepartmentId = deptId,
            yearOfStudy = 3,
            semester = CourseAssignmentOptions.SEMESTER_1,
          )
        assertTrue("Assigning inactive teacher to a new course must fail", inactiveAssignResult.isFailure)

        // 3. Assign active teacher using actual Firestore doc ID + dept + year + semester
        val createdCourse =
          adminRepo.upsertCourse(
            courseId = crsCanonId,
            courseCode = "COSC301",
            courseName = "Data Structures & Algorithms",
            teacherId = createdTeacher.id,
            departmentId = " $deptId ",
            semesterId = sem1Id,
            academicYear = "2026/27",
            isActive = true,
            actorRole = UserProfile.ROLE_DEPARTMENT_ADMIN,
            actorAssignedDepartmentId = " $deptId ",
            yearOfStudy = 3,
            semester = CourseAssignmentOptions.SEMESTER_1,
          ).getOrThrow()
        assertEquals(tchActiveId, createdCourse.teacherId)
        assertEquals(deptId, createdCourse.departmentId)
      }

      // 4. Seed a legacy teacher with missing 'id' field and a legacy course with "Semester I" & missing 'id' field
      seedRawDocumentInEmulator(
        collection = "teachers",
        documentId = tchMissingIdField,
        fields =
          org.json.JSONObject()
            .put("fullName", org.json.JSONObject().put("stringValue", "Dr. Legacy No-ID"))
            .put("email", org.json.JSONObject().put("stringValue", "legacy.$s@wcu.edu.et"))
            .put("profileImage", org.json.JSONObject().put("stringValue", ""))
            .put("facultyId", org.json.JSONObject().put("stringValue", facId))
            .put("departmentId", org.json.JSONObject().put("stringValue", deptId))
            .put("specialization", org.json.JSONObject().put("stringValue", "Databases"))
            .put("isActive", org.json.JSONObject().put("booleanValue", true)),
      )
      seedRawDocumentInEmulator(
        collection = "courses",
        documentId = crsLegacyId,
        fields =
          org.json.JSONObject()
            .put("courseCode", org.json.JSONObject().put("stringValue", "COSC302"))
            .put("courseName", org.json.JSONObject().put("stringValue", "Operating Systems"))
            .put("teacherId", org.json.JSONObject().put("stringValue", tchMissingIdField))
            .put("departmentId", org.json.JSONObject().put("stringValue", deptId))
            .put("semesterId", org.json.JSONObject().put("stringValue", sem1Id))
            .put("academicYear", org.json.JSONObject().put("stringValue", "2026/27"))
            .put("yearOfStudy", org.json.JSONObject().put("integerValue", "3"))
            .put("semester", org.json.JSONObject().put("stringValue", "Semester I"))
            .put("isActive", org.json.JSONObject().put("booleanValue", true)),
      )

      // 5. Register & approve student in same department, year 3, Semester 1
      val studentEmail = "stu_e2e_$s@wcu.edu.et"
      val studentUid = signInVerifiedTestUser(studentEmail)
      withTimeout(TIMEOUT_MS) {
        userRepo.createStudentProfile(
          fullName = "E2E CS Student",
          email = studentEmail,
          studentId = "WCU/4040/16",
          facultyId = facId,
          departmentId = deptId,
          yearOfStudy = 3,
          academicYear = "2026/27",
          semester = "Semester 1",
        ).getOrThrow()
      }

      signInVerifiedAdminTestUser(TEST_SUPER_ADMIN_EMAIL)
      val superAdmin = checkNotNull(userRepo.resolveAdminAccountRecord().getOrThrow())
      val approvedProfile =
        withTimeout(TIMEOUT_MS) {
          adminRepo.reviewStudentAcademicRegistration(studentUid, approve = true, adminRecord = superAdmin).getOrThrow()
        }

      // 6. Verify student sees BOTH canonical and legacy courses & teachers in dashboard, realtime stream, and directory
      signInVerifiedTestUser(studentEmail)
      val expectedCourses = setOf(crsCanonId, crsLegacyId)
      val expectedTeachers = setOf(tchActiveId, tchMissingIdField)

      val dashboard = withTimeout(TIMEOUT_MS) { studentRepo.loadStudentDashboard(studentUid).getOrThrow() }
      assertEquals(2, dashboard.totalEligibleCourses)
      assertEquals(2, dashboard.totalAvailableTeachers)
      assertEquals(expectedCourses, dashboard.pendingEvaluations.map { it.course.id }.toSet())
      assertEquals(expectedTeachers, dashboard.availableTeachers.map { it.id }.toSet())

      val streamed = withTimeout(TIMEOUT_MS) { studentRepo.observeStudentDashboard(approvedProfile).first() }
      assertEquals(expectedCourses, streamed.pendingEvaluations.map { it.course.id }.toSet())
      assertEquals(expectedTeachers, streamed.availableTeachers.map { it.id }.toSet())

      val directory =
        withTimeout(TIMEOUT_MS) {
          dirRepo.loadAcademicDirectorySnapshot(studentUid = studentUid, studentProfile = approvedProfile).getOrThrow()
        }
      assertEquals(expectedCourses, directory.courses.map { it.id }.toSet())
      assertTrue(directory.teachers.map { it.id }.containsAll(expectedTeachers))
    }

  private suspend fun seedRawDocumentInEmulator(
    collection: String,
    documentId: String,
    fields: org.json.JSONObject,
  ) =
    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
      val updateDoc =
        org.json.JSONObject()
          .put("name", "projects/$PROJECT_ID/databases/$databaseId/documents/$collection/$documentId")
          .put("fields", fields)
      val body =
        org.json.JSONObject()
          .put("writes", org.json.JSONArray().put(org.json.JSONObject().put("update", updateDoc)))
          .toString()
      val url =
        java.net.URL(
          "http://$EMULATOR_HOST:$FIRESTORE_PORT/v1/projects/$PROJECT_ID/databases/$databaseId/documents:commit"
        )
      val conn =
        (url.openConnection() as java.net.HttpURLConnection).apply {
          requestMethod = "POST"
          doOutput = true
          setRequestProperty("Content-Type", "application/json")
          setRequestProperty("Authorization", "Bearer owner")
        }
      conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
      val code = conn.responseCode
      if (code !in 200..299) {
        val err = conn.errorStream?.bufferedReader()?.readText().orEmpty()
        conn.disconnect()
        error("Failed to seed raw document $collection/$documentId (HTTP $code): $err")
      }
      conn.disconnect()
    }

  private suspend fun assertPermissionDenied(message: String, block: suspend () -> Unit) {
    try {
      withTimeout(TIMEOUT_MS) { block() }
      fail("Expected PERMISSION_DENIED: $message")
    } catch (e: Exception) {
      val fsEx = e.unwrapFirestoreException()
      assertNotNull("$message (non-Firestore exception: ${e::class.simpleName}: ${e.message})", fsEx)
      assertEquals(message, FirebaseFirestoreException.Code.PERMISSION_DENIED, fsEx!!.code)
    }
  }

  private companion object {
    const val TIMEOUT_MS = 6000L
  }
}
