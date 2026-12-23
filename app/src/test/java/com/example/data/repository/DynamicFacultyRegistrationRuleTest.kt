package com.example.data.repository

import com.example.base.FirestoreEmulatorTestBase
import com.example.data.model.CourseAssignmentOptions
import com.example.data.model.UserProfile
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * End-to-end emulator-backed verification that student registration dynamically loads ALL
 * active faculties and departments created by Super Admin (including custom ones), validates
 * faculty/department consistency, isolates students per Department Admin, shows assigned
 * courses/teachers, and permits evaluation submission across every department.
 */
class DynamicFacultyRegistrationRuleTest : FirestoreEmulatorTestBase() {

  private data class Scenario(
    val label: String,
    val facultyId: String,
    val facultyName: String,
    val departmentId: String,
    val departmentName: String,
    val courseCode: String,
    val courseName: String,
  )

  @Test
  fun `dynamic faculties and departments support full student registration admin visibility and evaluation workflow`() =
    runBlocking {
      val s = UUID.randomUUID().toString().take(6)
      val semId = "sem_2026_1_dyn_$s"

      val scenarios =
        listOf(
          Scenario(
            label = "CET-CS",
            facultyId = "fac_cet_dyn_$s",
            facultyName = "College of Engineering and Technology $s",
            departmentId = "dep_cs_dyn_$s",
            departmentName = "Computer Science $s",
            courseCode = "COSC301",
            courseName = "Algorithms $s",
          ),
          Scenario(
            label = "HS-Nursing",
            facultyId = "fac_hs_dyn_$s",
            facultyName = "College of Health Sciences $s",
            departmentId = "dep_nurs_dyn_$s",
            departmentName = "Comprehensive Nursing $s",
            courseCode = "NURS301",
            courseName = "Adult Health Nursing $s",
          ),
          Scenario(
            label = "HS-PublicHealth",
            facultyId = "fac_hs_dyn_$s",
            facultyName = "College of Health Sciences $s",
            departmentId = "dep_ph_dyn_$s",
            departmentName = "Public Health $s",
            courseCode = "PUBH301",
            courseName = "Epidemiology $s",
          ),
          Scenario(
            label = "Custom-Arch-Urban",
            facultyId = "fac_arch_custom_$s",
            facultyName = "School of Architecture and Design $s",
            departmentId = "dep_urban_custom_$s",
            departmentName = "Urban Planning $s",
            courseCode = "URBP301",
            courseName = "Urban Systems $s",
          ),
        )

      val emptyFacId = "fac_empty_dyn_$s"
      val emptyFacName = "Faculty With No Active Depts $s"
      val inactiveDeptId = "dep_empty_inact_$s"
      val inactiveFacId = "fac_inact_dyn_$s"
      val orphanDeptId = "dep_orphan_act_$s"

      val adminRepo = AdminManagementRepository(firestore, auth)
      val userRepo = UserProfileRepository(firestore, auth)
      val studentRepo = StudentDashboardRepository(firestore, auth)

      // 1. Pre-create auth users for each Department Admin so Super Admin can assign them
      val deptAdminCreds =
        scenarios.associateWith { sc ->
          val email = "dept_${sc.label.lowercase().replace("-", "_")}_$s@wcu.edu.et"
          val uid = signInVerifiedTestUser(email)
          uid to email
        }

      // 2. Super Admin seeds all faculties, departments (including empty & inactive), semester, teachers, courses, and Dept Admins
      signInVerifiedAdminTestUser(TEST_SUPER_ADMIN_EMAIL)
      withTimeout(TIMEOUT_MS) {
        adminRepo.upsertSemester(
          semesterId = semId,
          name = "Semester 1",
          academicYear = "2026/27",
          isActive = true,
          isEvaluationOpen = true,
        ).getOrThrow()

        // Create unique faculties
        scenarios.distinctBy { it.facultyId }.forEach { sc ->
          adminRepo.upsertFaculty(sc.facultyId, sc.facultyName, sc.label, isActive = true).getOrThrow()
        }
        adminRepo.upsertFaculty(emptyFacId, emptyFacName, "No active depts", isActive = true).getOrThrow()
        adminRepo.upsertFaculty(inactiveFacId, "Inactive Faculty $s", "Archived", isActive = false).getOrThrow()

        // Create active departments, inactive department under empty faculty, and orphan active dept under inactive faculty
        scenarios.forEach { sc ->
          adminRepo.upsertDepartment(sc.departmentId, sc.departmentName, sc.facultyId, sc.label, isActive = true).getOrThrow()
        }
        adminRepo.upsertDepartment(inactiveDeptId, "Inactive Dept $s", emptyFacId, "Disabled", isActive = false).getOrThrow()
        adminRepo.upsertDepartment(orphanDeptId, "Orphan Active Dept $s", inactiveFacId, "Parent inactive", isActive = true).getOrThrow()

        // Create Department Admins, active teachers, and active courses (year 3, Semester 1)
        scenarios.forEach { sc ->
          val (adminUid, adminEmail) = deptAdminCreds.getValue(sc)
          adminRepo.createDepartmentAdminAccount(
            targetUid = adminUid,
            fullName = "${sc.label} Admin",
            email = adminEmail,
            facultyId = sc.facultyId,
            departmentId = sc.departmentId,
          ).getOrThrow()

          val teacherId = "tch_${sc.departmentId}"
          val courseId = "crs_${sc.departmentId}"
          adminRepo.upsertTeacher(
            teacherId = teacherId,
            fullName = "Dr. ${sc.label}",
            email = "tch.${sc.label.lowercase().replace("-", "_")}.$s@wcu.edu.et",
            facultyId = sc.facultyId,
            departmentId = sc.departmentId,
            specialization = sc.departmentName,
            isActive = true,
            actorRole = UserProfile.ROLE_SUPER_ADMIN,
          ).getOrThrow()
          adminRepo.upsertCourse(
            courseId = courseId,
            courseCode = sc.courseCode,
            courseName = sc.courseName,
            teacherId = teacherId,
            departmentId = sc.departmentId,
            semesterId = semId,
            academicYear = "2026/27",
            isActive = true,
            actorRole = UserProfile.ROLE_SUPER_ADMIN,
            yearOfStudy = 3,
            semester = CourseAssignmentOptions.SEMESTER_1,
          ).getOrThrow()
        }
      }

      // 3. Verify unauthenticated (pre-login) dynamic catalog loading returns exact Firestore IDs & names
      auth.signOut()
      val loadedFaculties = withTimeout(TIMEOUT_MS) { userRepo.loadActiveFaculties().getOrThrow() }
      val loadedFacMap = loadedFaculties.associateBy { it.id }

      scenarios.distinctBy { it.facultyId }.forEach { sc ->
        assertEquals(sc.facultyName, loadedFacMap[sc.facultyId]?.name)
      }
      assertEquals(emptyFacName, loadedFacMap[emptyFacId]?.name)
      assertFalse("Inactive faculty must not appear in registration dropdown", loadedFacMap.containsKey(inactiveFacId))

      // College of Health Sciences must return both Comprehensive Nursing & Public Health
      val hsId = scenarios[1].facultyId
      val hsDepts = withTimeout(TIMEOUT_MS) { userRepo.loadActiveDepartmentsForFaculty(hsId).getOrThrow() }
      assertEquals(
        setOf(scenarios[1].departmentId, scenarios[2].departmentId),
        hsDepts.map { it.id }.toSet(),
      )

      // Custom Super Admin faculty must return its custom department
      val customFacId = scenarios[3].facultyId
      val customDepts = withTimeout(TIMEOUT_MS) { userRepo.loadActiveDepartmentsForFaculty(customFacId).getOrThrow() }
      assertEquals(listOf(scenarios[3].departmentId), customDepts.map { it.id })
      assertEquals(scenarios[3].departmentName, customDepts.first().name)

      // Faculty with zero active departments (only an inactive dept) must return empty list
      val emptyDepts = withTimeout(TIMEOUT_MS) { userRepo.loadActiveDepartmentsForFaculty(emptyFacId).getOrThrow() }
      assertTrue("Faculty with no active departments must return empty list", emptyDepts.isEmpty())

      // 4. Verify validation rejects mismatched, inactive, and nonexistent faculty/department pairs
      val stuBadEmail = "stu_bad_dyn_$s@wcu.edu.et"
      signInVerifiedTestUser(stuBadEmail)
      withTimeout(TIMEOUT_MS) {
        val mismatch =
          userRepo.createStudentProfile(
            fullName = "Mismatch Student",
            email = stuBadEmail,
            studentId = "WCU/9001/16",
            facultyId = scenarios[1].facultyId, // Health Sciences
            departmentId = scenarios[0].departmentId, // Computer Science
            yearOfStudy = 3,
            academicYear = "2026/27",
            semester = CourseAssignmentOptions.SEMESTER_1,
          )
        assertTrue("Mismatched faculty/department must fail", mismatch.isFailure)

        val inactiveDept =
          userRepo.createStudentProfile(
            fullName = "Inactive Dept Student",
            email = stuBadEmail,
            studentId = "WCU/9002/16",
            facultyId = emptyFacId,
            departmentId = inactiveDeptId,
            yearOfStudy = 3,
            academicYear = "2026/27",
            semester = CourseAssignmentOptions.SEMESTER_1,
          )
        assertTrue("Inactive department must fail", inactiveDept.isFailure)

        val inactiveFac =
          userRepo.createStudentProfile(
            fullName = "Inactive Fac Student",
            email = stuBadEmail,
            studentId = "WCU/9003/16",
            facultyId = inactiveFacId,
            departmentId = orphanDeptId,
            yearOfStudy = 3,
            academicYear = "2026/27",
            semester = CourseAssignmentOptions.SEMESTER_1,
          )
        assertTrue("Inactive faculty must fail", inactiveFac.isFailure)

        val missingIds =
          userRepo.createStudentProfile(
            fullName = "Missing Ids Student",
            email = stuBadEmail,
            studentId = "WCU/9004/16",
            facultyId = "fac_does_not_exist_$s",
            departmentId = "dep_does_not_exist_$s",
            yearOfStudy = 3,
            academicYear = "2026/27",
            semester = CourseAssignmentOptions.SEMESTER_1,
          )
        assertTrue("Nonexistent IDs must fail", missingIds.isFailure)
      }

      // 5. Full independent end-to-end flow for ALL 4 departments
      val studentUidsByScenario = mutableMapOf<Scenario, String>()
      val studentEmailsByScenario = mutableMapOf<Scenario, String>()

      scenarios.forEachIndexed { idx, sc ->
        val stuEmail = "stu_${sc.label.lowercase().replace("-", "_")}_$s@wcu.edu.et"
        val stuUid = signInVerifiedTestUser(stuEmail)
        studentUidsByScenario[sc] = stuUid
        studentEmailsByScenario[sc] = stuEmail

        val createdProfile =
          withTimeout(TIMEOUT_MS) {
            userRepo.createStudentProfile(
              fullName = "Student ${sc.label}",
              email = stuEmail,
              studentId = "WCU/700${idx + 1}/16",
              facultyId = " ${sc.facultyId} ",
              departmentId = " ${sc.departmentId} ",
              yearOfStudy = 3,
              academicYear = "2026/27",
              semester = CourseAssignmentOptions.SEMESTER_1,
            ).getOrThrow()
          }
        assertEquals(sc.facultyId, createdProfile.facultyId)
        assertEquals(sc.departmentId, createdProfile.departmentId)
      }

      val ratings = (1..18).associate { "q_$it" to 5 }

      scenarios.forEach { sc ->
        val (_, adminEmail) = deptAdminCreds.getValue(sc)
        val expectedStuUid = studentUidsByScenario.getValue(sc)
        val otherStuUids = studentUidsByScenario.filterKeys { it != sc }.values.toSet()

        // Department Admin sees ONLY their own department's student and approves them
        signInVerifiedTestUser(adminEmail)
        val adminRecord = checkNotNull(withTimeout(TIMEOUT_MS) { userRepo.resolveAdminAccountRecord().getOrThrow() })
        val summary = withTimeout(TIMEOUT_MS) { adminRepo.loadDepartmentAdminDashboardSummary(adminRecord).getOrThrow() }
        val visibleStuUids = summary.departmentStudents.map { it.uid }.toSet()
        assertTrue("${sc.label} admin must see its own student", visibleStuUids.contains(expectedStuUid))
        assertTrue("${sc.label} admin must not see students from other departments", visibleStuUids.intersect(otherStuUids).isEmpty())

        withTimeout(TIMEOUT_MS) {
          adminRepo.reviewStudentAcademicRegistration(expectedStuUid, approve = true, adminRecord = adminRecord).getOrThrow()
        }

        // Approved student sees assigned course & teacher and submits evaluation successfully
        signInVerifiedTestUser(studentEmailsByScenario.getValue(sc))
        val teacherId = "tch_${sc.departmentId}"
        val courseId = "crs_${sc.departmentId}"

        val dashboard = withTimeout(TIMEOUT_MS) { studentRepo.loadStudentDashboard(expectedStuUid).getOrThrow() }
        assertEquals("${sc.label} expected 1 eligible course", 1, dashboard.totalEligibleCourses)
        assertEquals("${sc.label} expected 1 available teacher", 1, dashboard.totalAvailableTeachers)
        assertEquals(listOf(courseId), dashboard.pendingEvaluations.map { it.course.id })
        assertEquals(listOf(teacherId), dashboard.availableTeachers.map { it.id })

        val submitted =
          withTimeout(TIMEOUT_MS) {
            studentRepo.submitTeacherEvaluation(
              studentUid = expectedStuUid,
              teacherId = teacherId,
              courseId = courseId,
              questionRatings = ratings,
              comment = "Great course in ${sc.departmentName}",
            ).getOrThrow()
          }
        assertEquals(sc.departmentId, submitted.departmentId)
        assertEquals(sc.facultyId, submitted.facultyId)
        assertEquals(courseId, submitted.courseId)
        assertEquals(teacherId, submitted.teacherId)
      }
    }

  private companion object {
    const val TIMEOUT_MS = 10000L
  }
}
