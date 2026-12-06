package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.UserProfile
import com.example.ui.auth.AuthSessionState
import com.example.ui.auth.RoleAccessGuard
import com.example.ui.navigation.WcuMajorUiSection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

  @Test
  fun `read string from context`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val appName = context.getString(R.string.app_name)
    assertEquals("WCU Evaluation", appName)
  }

  @Test
  fun `eight major UI sections are organized with strict auth student and admin separation`() {
    val sections = WcuMajorUiSection.entries
    assertEquals(8, sections.size)

    val authSections = sections.filter { !it.requiresAuthentication }
    val studentSections = sections.filter { it.requiredRole == UserProfile.ROLE_STUDENT }
    val adminSections = sections.filter { it.requiredRole == UserProfile.ROLE_ADMIN }

    assertEquals(
      listOf(
        WcuMajorUiSection.SPLASH_SCREEN,
        WcuMajorUiSection.WELCOME_ROLE_SELECTION,
        WcuMajorUiSection.STUDENT_REGISTRATION,
        WcuMajorUiSection.LOGIN,
        WcuMajorUiSection.FORGOT_PASSWORD,
      ),
      authSections,
    )
    assertEquals(
      listOf(
        WcuMajorUiSection.STUDENT_DASHBOARD,
        WcuMajorUiSection.TEACHER_EVALUATION,
      ),
      studentSections,
    )
    assertEquals(
      listOf(WcuMajorUiSection.ADMINISTRATOR_DASHBOARD),
      adminSections,
    )
  }

  @Test
  fun `role access guard prevents students from accessing admin screens and admins from student permissions`() {
    val activeStudent =
      UserProfile(
        id = "stu_1",
        uid = "stu_1",
        fullName = "Abebe Kebede",
        email = "abebe@wcu.edu.et",
        studentId = "WCU/1420/16",
        role = UserProfile.ROLE_STUDENT,
        facultyId = "fac_eng_tech",
        departmentId = "dep_se",
        isActive = true,
      )
    val activeAdmin =
      UserProfile(
        id = "adm_1",
        uid = "adm_1",
        fullName = "WCU QA Admin",
        email = "admin@wcu.edu.et",
        studentId = "",
        role = UserProfile.ROLE_ADMIN,
        facultyId = "WCU-ADMIN",
        departmentId = "QA-OFFICE",
        isActive = true,
      )

    val studentSession = AuthSessionState.AuthenticatedStudent(activeStudent, emailVerified = true)
    val adminSession = AuthSessionState.AuthenticatedAdmin(activeAdmin, emailVerified = true)

    // Student can access Student graph, NEVER Admin graph
    assertTrue(RoleAccessGuard.canAccessStudentGraph(studentSession))
    assertFalse(RoleAccessGuard.canAccessAdminGraph(studentSession))

    // Admin can access Admin graph, NEVER Student graph
    assertTrue(RoleAccessGuard.canAccessAdminGraph(adminSession))
    assertFalse(RoleAccessGuard.canAccessStudentGraph(adminSession))

    // Unauthenticated or Loading states cannot access either authenticated graph
    assertFalse(RoleAccessGuard.canAccessStudentGraph(AuthSessionState.Unauthenticated))
    assertFalse(RoleAccessGuard.canAccessAdminGraph(AuthSessionState.Unauthenticated))
    assertFalse(RoleAccessGuard.canAccessStudentGraph(AuthSessionState.Loading))
    assertFalse(RoleAccessGuard.canAccessAdminGraph(AuthSessionState.Loading))
  }

  @Test
  fun `student email domain validation accepts only wcu edu et addresses`() {
    assertTrue(UserProfile.isWcuUniversityEmail("abebe.kebede@wcu.edu.et"))
    assertTrue(UserProfile.isWcuUniversityEmail("  STUDENT.01@WCU.EDU.ET  "))
    assertFalse(UserProfile.isWcuUniversityEmail("student@gmail.com"))
    assertFalse(UserProfile.isWcuUniversityEmail("@wcu.edu.et"))
    assertFalse(UserProfile.isWcuUniversityEmail("student@fakewcu.edu.et"))
    assertFalse(UserProfile.isWcuUniversityEmail(""))
  }

  @Test
  fun `student dashboard and evaluation guards enforce email verification and approval status`() {
    val pendingStudent =
      UserProfile(
        id = "stu_pending",
        uid = "stu_pending",
        fullName = "Pending Student",
        email = "pending@wcu.edu.et",
        studentId = "WCU/1001/16",
        role = UserProfile.ROLE_STUDENT,
        facultyId = "fac_eng_tech",
        departmentId = "dep_se",
        academicYear = "2026/27",
        semester = "Semester I",
        registrationStatus = UserProfile.STATUS_PENDING,
        isActive = true,
      )
    val rejectedStudent = pendingStudent.copy(registrationStatus = UserProfile.STATUS_REJECTED)
    val approvedStudent = pendingStudent.copy(registrationStatus = UserProfile.STATUS_APPROVED)

    // Unverified student cannot enter StudentNavigationGraph
    assertFalse(
      RoleAccessGuard.canAccessStudentGraph(
        AuthSessionState.AuthenticatedStudent(approvedStudent, emailVerified = false),
      ),
    )

    // Verified PENDING or REJECTED student can enter basic dashboard, NOT approved features
    val pendingSession = AuthSessionState.AuthenticatedStudent(pendingStudent, emailVerified = true)
    assertTrue(RoleAccessGuard.canAccessStudentGraph(pendingSession))
    assertFalse(RoleAccessGuard.canAccessApprovedStudentFeatures(pendingSession))

    val rejectedSession = AuthSessionState.AuthenticatedStudent(rejectedStudent, emailVerified = true)
    assertTrue(RoleAccessGuard.canAccessStudentGraph(rejectedSession))
    assertFalse(RoleAccessGuard.canAccessApprovedStudentFeatures(rejectedSession))

    // Verified APPROVED student can access both dashboard and approved features
    val approvedSession = AuthSessionState.AuthenticatedStudent(approvedStudent, emailVerified = true)
    assertTrue(RoleAccessGuard.canAccessStudentGraph(approvedSession))
    assertTrue(RoleAccessGuard.canAccessApprovedStudentFeatures(approvedSession))
  }

  @Test
  fun `demo accounts are strictly blocked when demo mode is disabled for production builds`() {
    val demoSuperAdminSession =
      AuthSessionState.AuthenticatedAdmin(
        profile = com.example.data.model.WcuDemoDataProvider.demoSuperAdminProfile,
        emailVerified = true,
        adminRecord = com.example.data.model.WcuDemoDataProvider.demoSuperAdminRecord,
      )
    val demoDeptAdminSession =
      AuthSessionState.AuthenticatedAdmin(
        profile = com.example.data.model.WcuDemoDataProvider.demoDepartmentAdminProfile,
        emailVerified = true,
        adminRecord = com.example.data.model.WcuDemoDataProvider.demoDepartmentAdminRecord,
      )
    val demoStudentSession =
      AuthSessionState.AuthenticatedStudent(
        profile = com.example.data.model.WcuDemoDataProvider.demoStudentProfile,
        emailVerified = true,
      )

    // In debug/testing (demoModeAllowed = true), demo UIDs are recognized and permitted
    assertTrue(
      com.example.data.model.WcuDemoDataProvider.isDemoUid(
        com.example.data.model.WcuDemoDataProvider.DEMO_SUPER_ADMIN_UID,
        demoModeAllowed = true,
      )
    )
    assertTrue(RoleAccessGuard.canAccessSuperAdminDestination(demoSuperAdminSession, demoModeAllowed = true))
    assertTrue(RoleAccessGuard.canAccessDepartmentAdminDestination(demoDeptAdminSession, demoModeAllowed = true))
    assertTrue(RoleAccessGuard.canAccessStudentGraph(demoStudentSession, demoModeAllowed = true))

    // In production (demoModeAllowed = false), ALL demo UIDs and sessions must be strictly rejected
    assertFalse(
      com.example.data.model.WcuDemoDataProvider.isDemoUid(
        com.example.data.model.WcuDemoDataProvider.DEMO_SUPER_ADMIN_UID,
        demoModeAllowed = false,
      )
    )
    assertFalse(RoleAccessGuard.canAccessAdminGraph(demoSuperAdminSession, demoModeAllowed = false))
    assertFalse(RoleAccessGuard.canAccessSuperAdminDestination(demoSuperAdminSession, demoModeAllowed = false))
    assertFalse(RoleAccessGuard.canAccessAdminGraph(demoDeptAdminSession, demoModeAllowed = false))
    assertFalse(RoleAccessGuard.canAccessDepartmentAdminDestination(demoDeptAdminSession, demoModeAllowed = false))
    assertFalse(RoleAccessGuard.canExportEvaluationReport(demoSuperAdminSession, demoModeAllowed = false))
    assertFalse(RoleAccessGuard.canAccessStudentGraph(demoStudentSession, demoModeAllowed = false))
  }
}
