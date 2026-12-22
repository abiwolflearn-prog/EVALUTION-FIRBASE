package com.example.ui.admin

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.Analytics
import androidx.compose.material.icons.filled.AssignmentTurnedIn
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.School
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.FeedbackBannerCard
import com.example.R
import com.example.WcuUniversityBanner
import com.example.data.export.EvaluationReportExporter
import com.example.data.model.AdminAccountRecord
import com.example.data.model.Course
import com.example.data.model.CourseAssignmentOptions
import com.example.data.model.DepartmentAdminDashboardSummary
import com.example.data.model.Teacher
import com.example.data.model.UserProfile
import com.example.ui.theme.WcuGold500
import com.example.ui.theme.WcuNavy900
import com.example.ui.theme.WcuWhite
import java.util.Locale

enum class DepartmentAdminSection(val label: String) {
  DASHBOARD("Dashboard"),
  STUDENTS("Students"),
  TEACHERS("Teachers"),
  COURSES("Courses"),
  EVALUATIONS("Evaluations"),
  REPORTS("Reports"),
  PROFILE_SETTINGS("Profile / Settings"),
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun DepartmentAdminDashboardScreen(
  profile: UserProfile,
  adminRecord: AdminAccountRecord,
  emailVerified: Boolean,
  isDark: Boolean,
  onToggleDark: () -> Unit,
  feedbackBanner: Pair<Boolean, String>?,
  onClearBanner: () -> Unit,
  onSignOut: () -> Unit,
  viewModel: AdminManagementViewModel = viewModel(factory = AdminManagementViewModel.Factory),
) {
  val context = LocalContext.current
  val uiState by viewModel.departmentAdminUiState.collectAsStateWithLifecycle()
  val isMutating by viewModel.isMutating.collectAsStateWithLifecycle()
  val isExporting by viewModel.isExporting.collectAsStateWithLifecycle()
  val lastExportedReport by viewModel.lastExportedReport.collectAsStateWithLifecycle()
  val actionBanner by viewModel.actionBanner.collectAsStateWithLifecycle()

  var currentSection by rememberSaveable { mutableStateOf(DepartmentAdminSection.DASHBOARD) }
  var showLogoutDialog by rememberSaveable { mutableStateOf(false) }
  var pendingDeleteStudent by remember { mutableStateOf<UserProfile?>(null) }
  var pendingDeleteTeacher by remember { mutableStateOf<Teacher?>(null) }
  var pendingDeleteCourse by remember { mutableStateOf<Course?>(null) }

  if (currentSection != DepartmentAdminSection.DASHBOARD) {
    BackHandler { currentSection = DepartmentAdminSection.DASHBOARD }
  }

  LaunchedEffect(adminRecord.uid, adminRecord.departmentId) {
    viewModel.loadDepartmentAdminDashboard(adminRecord)
  }

  if (showLogoutDialog) {
    AlertDialog(
      onDismissRequest = { showLogoutDialog = false },
      title = { Text("Confirm Department Admin Sign Out") },
      text = { Text("Sign out of your Wachemo University Department Admin portal?") },
      confirmButton = {
        Button(
          onClick = {
            showLogoutDialog = false
            onSignOut()
          },
          modifier = Modifier.testTag("confirm_dept_admin_logout_button"),
        ) {
          Text("Sign Out")
        }
      },
      dismissButton = {
        TextButton(onClick = { showLogoutDialog = false }) {
          Text("Cancel")
        }
      },
    )
  }

  pendingDeleteStudent?.let { targetStudent ->
    ConfirmDeleteDialog(
      title = "Delete or Archive Student",
      recordName = "${targetStudent.fullName} (${targetStudent.studentId} • ${targetStudent.email})",
      recordType = "Student",
      impactMessage = "If this student has submitted evaluations, their profile will be safely archived (deactivated) so evaluation history remains intact. If they have no evaluations, their Firestore profile will be permanently deleted. Without Cloud Functions/Admin SDK, the Firebase Auth login credential requires removal in Firebase Console.",
      confirmLabel = "Delete / Archive",
      isMutating = isMutating,
      confirmTestTag = "dept_admin_confirm_delete_student_button",
      reasonTestTag = "dept_admin_delete_student_reason_input",
      onDismiss = { pendingDeleteStudent = null },
      onConfirm = { reason ->
        viewModel.deleteStudentAsDepartmentAdmin(targetStudent, reason, adminRecord)
        pendingDeleteStudent = null
      },
    )
  }

  pendingDeleteTeacher?.let { targetTeacher ->
    ConfirmDeleteDialog(
      title = "Delete or Archive Teacher",
      recordName = "${targetTeacher.fullName} (${targetTeacher.id} • ${targetTeacher.email})",
      recordType = "Teacher",
      impactMessage = "If this teacher has assigned courses or existing evaluations, they will be safely archived (deactivated) so academic references and evaluation history remain intact. Otherwise, their record is permanently deleted. Archived or deleted teachers cannot receive new evaluations.",
      confirmLabel = "Delete / Archive",
      isMutating = isMutating,
      confirmTestTag = "dept_admin_confirm_delete_teacher_button",
      reasonTestTag = "dept_admin_delete_teacher_reason_input",
      onDismiss = { pendingDeleteTeacher = null },
      onConfirm = { reason ->
        viewModel.deleteTeacherAsDepartmentAdmin(targetTeacher, reason, adminRecord)
        pendingDeleteTeacher = null
      },
    )
  }

  pendingDeleteCourse?.let { targetCourse ->
    ConfirmDeleteDialog(
      title = "Delete or Archive Course",
      recordName = "${targetCourse.courseCode} — ${targetCourse.courseName} (${targetCourse.id})",
      recordType = "Course",
      impactMessage = "If this course has existing evaluations, it will be safely archived (deactivated) so evaluation history remains intact. Otherwise, it is permanently deleted (removing its teacher assignment and student eligibility). Archived or deleted courses cannot receive new evaluations.",
      confirmLabel = "Delete / Archive",
      isMutating = isMutating,
      confirmTestTag = "dept_admin_confirm_delete_course_button",
      reasonTestTag = "dept_admin_delete_course_reason_input",
      onDismiss = { pendingDeleteCourse = null },
      onConfirm = { reason ->
        viewModel.deleteCourseAsDepartmentAdmin(targetCourse, reason, adminRecord)
        pendingDeleteCourse = null
      },
    )
  }

  Scaffold(
    modifier = Modifier
      .fillMaxSize()
      .testTag("department_admin_dashboard_screen"),
    contentWindowInsets = WindowInsets.safeDrawing,
    topBar = {
      TopAppBar(
        title = {
          Column {
            Text(
              text = "WCU Department Admin Console",
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.Bold,
              color = WcuWhite,
            )
            Text(
              text = "LEVEL 2 • DEPT: ${adminRecord.departmentId} (${adminRecord.facultyId})",
              style = MaterialTheme.typography.labelSmall,
              color = WcuGold500,
            )
          }
        },
        actions = {
          IconButton(
            onClick = { viewModel.loadDepartmentAdminDashboard(adminRecord) },
            modifier = Modifier.testTag("dept_admin_refresh_button"),
          ) {
            Icon(
              imageVector = Icons.Default.Refresh,
              contentDescription = "Refresh Department Dashboard",
              tint = WcuWhite,
            )
          }
          IconButton(onClick = onToggleDark) {
            Icon(
              imageVector = if (isDark) Icons.Default.LightMode else Icons.Default.DarkMode,
              contentDescription = stringResource(R.string.switch_theme),
              tint = WcuWhite,
            )
          }
          IconButton(
            onClick = { showLogoutDialog = true },
            modifier = Modifier.testTag("dept_admin_logout_button"),
          ) {
            Icon(
              imageVector = Icons.AutoMirrored.Filled.Logout,
              contentDescription = "Sign Out",
              tint = WcuWhite,
            )
          }
        },
        colors = TopAppBarDefaults.topAppBarColors(containerColor = WcuNavy900),
      )
    },
  ) { innerPadding ->
    Column(
      modifier = Modifier
        .fillMaxSize()
        .padding(innerPadding),
    ) {
      // Strictly 7 Department Admin Sections (no Faculties, no other Departments, no Admin creation)
      LazyRow(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 12.dp, vertical = 8.dp)
          .testTag("dept_admin_section_nav_row"),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        items(DepartmentAdminSection.entries) { section ->
          FilterChip(
            selected = currentSection == section,
            onClick = { currentSection = section },
            label = { Text(section.label) },
            modifier = Modifier.testTag("dept_admin_nav_${section.name.lowercase()}"),
          )
        }
      }

      when (val state = uiState) {
        DepartmentAdminUiState.Loading -> {
          Box(
            modifier = Modifier
              .fillMaxSize()
              .testTag("dept_admin_loading_state"),
            contentAlignment = Alignment.Center,
          ) {
            Column(
              horizontalAlignment = Alignment.CenterHorizontally,
              verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
              CircularProgressIndicator()
              Text("Loading department records for ${adminRecord.departmentId}...")
            }
          }
        }

        is DepartmentAdminUiState.Error -> {
          Column(
            modifier = Modifier
              .fillMaxSize()
              .padding(24.dp)
              .testTag("dept_admin_error_state"),
            verticalArrangement = Arrangement.spacedBy(12.dp),
          ) {
            FeedbackBannerCard(
              isError = true,
              message = state.message,
              onDismiss = { viewModel.loadDepartmentAdminDashboard(adminRecord) },
            )
            Button(
              onClick = { viewModel.loadDepartmentAdminDashboard(adminRecord) },
              modifier = Modifier.testTag("dept_admin_retry_button"),
            ) {
              Text("Retry Department Load")
            }
          }
        }

        is DepartmentAdminUiState.Success -> {
          val summary = state.summary

          LazyColumn(
            modifier = Modifier
              .fillMaxSize()
              .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
          ) {
            if (feedbackBanner != null) {
              item {
                FeedbackBannerCard(
                  isError = feedbackBanner.first,
                  message = feedbackBanner.second,
                  onDismiss = onClearBanner,
                )
              }
            }

            if (actionBanner != null) {
              item {
                FeedbackBannerCard(
                  isError = actionBanner!!.first,
                  message = actionBanner!!.second,
                  onDismiss = viewModel::clearActionBanner,
                )
              }
            }

            when (currentSection) {
              DepartmentAdminSection.DASHBOARD -> {
                item {
                  WcuUniversityBanner(
                    title = summary.departmentDisplayName,
                    subtitle = "${summary.facultyDisplayName} • Assigned Admin: ${profile.fullName}",
                  )
                }

                // Assigned Faculty & Department Scope Card
                item {
                  Card(
                    modifier = Modifier
                      .fillMaxWidth()
                      .testTag("dept_admin_scope_card"),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(
                      containerColor = MaterialTheme.colorScheme.secondaryContainer,
                    ),
                  ) {
                    Row(
                      modifier = Modifier.padding(14.dp),
                      horizontalArrangement = Arrangement.spacedBy(10.dp),
                      verticalAlignment = Alignment.CenterVertically,
                    ) {
                      Icon(
                        imageVector = Icons.Default.Lock,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                      )
                      Column {
                        Text(
                          text = "Department-Scoped Access Enforced",
                          style = MaterialTheme.typography.labelLarge,
                          fontWeight = FontWeight.Bold,
                        )
                        Text(
                          text = "Faculty: ${summary.facultyDisplayName} (${adminRecord.facultyId}) • Department: ${summary.departmentDisplayName} (${adminRecord.departmentId})",
                          style = MaterialTheme.typography.bodySmall,
                        )
                      }
                    }
                  }
                }

                // Department KPI Card
                item {
                  DepartmentAdminKpiCard(summary = summary)
                }

                // Quick Actions
                item {
                  Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                  ) {
                    Column(
                      modifier = Modifier.padding(16.dp),
                      verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                      Text(
                        text = "Department Quick Actions",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                      )
                      FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                      ) {
                        AssistChip(
                          onClick = { currentSection = DepartmentAdminSection.TEACHERS },
                          label = { Text("Manage Department Teachers") },
                          leadingIcon = { Icon(Icons.Default.School, contentDescription = null) },
                          modifier = Modifier.testTag("dept_quick_action_teachers"),
                        )
                        AssistChip(
                          onClick = { currentSection = DepartmentAdminSection.COURSES },
                          label = { Text("Manage Department Courses") },
                          leadingIcon = { Icon(Icons.AutoMirrored.Filled.MenuBook, contentDescription = null) },
                          modifier = Modifier.testTag("dept_quick_action_courses"),
                        )
                        AssistChip(
                          onClick = { currentSection = DepartmentAdminSection.STUDENTS },
                          label = { Text("View Department Students") },
                          leadingIcon = { Icon(Icons.Default.Group, contentDescription = null) },
                          modifier = Modifier.testTag("dept_quick_action_students"),
                        )
                        AssistChip(
                          onClick = { currentSection = DepartmentAdminSection.EVALUATIONS },
                          label = { Text("View Department Evaluations") },
                          leadingIcon = { Icon(Icons.Default.AssignmentTurnedIn, contentDescription = null) },
                          modifier = Modifier.testTag("dept_quick_action_evaluations"),
                        )
                        AssistChip(
                          onClick = { currentSection = DepartmentAdminSection.REPORTS },
                          label = { Text("Department Reports") },
                          leadingIcon = { Icon(Icons.Default.Analytics, contentDescription = null) },
                          modifier = Modifier.testTag("dept_quick_action_reports"),
                        )
                      }
                    }
                  }
                }

                // Recent Department Evaluations
                item {
                  DepartmentEvaluationsListCard(summary = summary)
                }
              }

              DepartmentAdminSection.STUDENTS -> {
                item {
                  var rejectingStudent by remember { mutableStateOf<UserProfile?>(null) }
                  var rejectionReasonInput by rememberSaveable { mutableStateOf("") }

                  rejectingStudent?.let { target ->
                    AlertDialog(
                      onDismissRequest = {
                        rejectingStudent = null
                        rejectionReasonInput = ""
                      },
                      title = { Text("Reject Student Registration") },
                      text = {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                          Text(
                            text = "Reject academic information for ${target.fullName} (${target.studentId})? The student can correct and resubmit.",
                            style = MaterialTheme.typography.bodySmall,
                          )
                          OutlinedTextField(
                            value = rejectionReasonInput,
                            onValueChange = { rejectionReasonInput = it },
                            label = { Text("Reason for rejection (optional)") },
                            placeholder = { Text("e.g., Incorrect Student ID or Academic Year") },
                            modifier = Modifier
                              .fillMaxWidth()
                              .testTag("dept_admin_reject_reason_input"),
                          )
                        }
                      },
                      confirmButton = {
                        Button(
                          onClick = {
                            viewModel.reviewStudentRegistrationAsDepartmentAdmin(
                              studentUid = target.uid,
                              approve = false,
                              rejectionReason = rejectionReasonInput,
                              adminRecord = adminRecord,
                            )
                            rejectingStudent = null
                            rejectionReasonInput = ""
                          },
                          enabled = !isMutating,
                          modifier = Modifier.testTag("dept_admin_confirm_reject_button"),
                        ) {
                          Text("Confirm Reject")
                        }
                      },
                      dismissButton = {
                        TextButton(
                          onClick = {
                            rejectingStudent = null
                            rejectionReasonInput = ""
                          },
                        ) {
                          Text("Cancel")
                        }
                      },
                    )
                  }

                  Card(
                    modifier = Modifier
                      .fillMaxWidth()
                      .testTag("dept_admin_students_card"),
                    shape = RoundedCornerShape(16.dp),
                  ) {
                    Column(
                      modifier = Modifier.padding(16.dp),
                      verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                      Text(
                        text = "${summary.departmentDisplayName} Students (${summary.departmentStudents.size})",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                      )
                      if (summary.departmentStudents.isEmpty()) {
                        Text(
                          text = "No students registered in ${summary.departmentDisplayName} yet.",
                          style = MaterialTheme.typography.bodySmall,
                        )
                      } else {
                        summary.departmentStudents.forEach { student ->
                          val status = student.normalizedRegistrationStatus
                          Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth(),
                          ) {
                            Column(
                              modifier = Modifier.padding(12.dp),
                              verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                              Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                              ) {
                                Text(
                                  text = student.fullName,
                                  fontWeight = FontWeight.Bold,
                                  modifier = Modifier.weight(1f),
                                )
                                Surface(
                                  color = when (status) {
                                    UserProfile.STATUS_APPROVED -> MaterialTheme.colorScheme.primaryContainer
                                    UserProfile.STATUS_REJECTED -> MaterialTheme.colorScheme.errorContainer
                                    else -> WcuGold500.copy(alpha = 0.22f)
                                  },
                                  shape = RoundedCornerShape(999.dp),
                                ) {
                                  Text(
                                    text = status,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = when (status) {
                                      UserProfile.STATUS_APPROVED -> MaterialTheme.colorScheme.onPrimaryContainer
                                      UserProfile.STATUS_REJECTED -> MaterialTheme.colorScheme.onErrorContainer
                                      else -> MaterialTheme.colorScheme.onSurface
                                    },
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                  )
                                }
                              }
                              Text(
                                "${student.studentId} • ${student.email} • Year ${student.yearOfStudy}",
                                style = MaterialTheme.typography.bodySmall,
                              )
                              Text(
                                "${student.academicYear.ifBlank { "2026/27" }} • ${student.semester.ifBlank { "Semester I" }}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                              )
                              if (student.isRegistrationRejected && student.rejectionReason.isNotBlank()) {
                                Text(
                                  text = "Rejection reason: ${student.rejectionReason}",
                                  style = MaterialTheme.typography.labelSmall,
                                  color = MaterialTheme.colorScheme.error,
                                )
                              }
                              if (!student.isActive) {
                                Text(
                                  text = "ARCHIVED / INACTIVE (Evaluation history preserved)",
                                  style = MaterialTheme.typography.labelSmall,
                                  color = MaterialTheme.colorScheme.error,
                                  fontWeight = FontWeight.SemiBold,
                                )
                              }
                              FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                              ) {
                                if (!student.isRegistrationApproved && student.isActive) {
                                  Button(
                                    onClick = {
                                      viewModel.reviewStudentRegistrationAsDepartmentAdmin(
                                        studentUid = student.uid,
                                        approve = true,
                                        adminRecord = adminRecord,
                                      )
                                    },
                                    enabled = !isMutating,
                                    modifier = Modifier.testTag("dept_admin_approve_student_${student.uid}"),
                                  ) {
                                    Text("Approve")
                                  }
                                }
                                if (!student.isRegistrationRejected && student.isActive) {
                                  OutlinedButton(
                                    onClick = {
                                      rejectionReasonInput = ""
                                      rejectingStudent = student
                                    },
                                    enabled = !isMutating,
                                    modifier = Modifier.testTag("dept_admin_reject_student_${student.uid}"),
                                  ) {
                                    Text("Reject")
                                  }
                                }
                                if (student.isActive) {
                                  OutlinedButton(
                                    onClick = { pendingDeleteStudent = student },
                                    enabled = !isMutating,
                                    colors = ButtonDefaults.outlinedButtonColors(
                                      contentColor = MaterialTheme.colorScheme.error,
                                    ),
                                    modifier = Modifier.testTag("dept_admin_delete_student_${student.uid}"),
                                  ) {
                                    Text("Delete")
                                  }
                                }
                              }
                            }
                          }
                        }
                      }
                    }
                  }
                }
              }

              DepartmentAdminSection.TEACHERS -> {
                item {
                  DepartmentAdminTeachersSection(
                    summary = summary,
                    isMutating = isMutating,
                    onSaveTeacher = { id, name, email, spec ->
                      viewModel.saveTeacherAsDepartmentAdmin(
                        teacherId = id,
                        fullName = name,
                        email = email,
                        specialization = spec,
                        isActive = true,
                        adminRecord = adminRecord,
                      )
                    },
                    onDeleteTeacher = { target -> pendingDeleteTeacher = target },
                  )
                }
              }

              DepartmentAdminSection.COURSES -> {
                item {
                  DepartmentAdminCoursesSection(
                    summary = summary,
                    isMutating = isMutating,
                    onSaveCourse = { id, code, name, teacherId, yearOfStudy, semester, semId, year, isActive ->
                      viewModel.saveCourseAsDepartmentAdmin(
                        courseId = id,
                        courseCode = code,
                        courseName = name,
                        teacherId = teacherId,
                        yearOfStudy = yearOfStudy,
                        semester = semester,
                        semesterId = semId,
                        academicYear = year,
                        isActive = isActive,
                        adminRecord = adminRecord,
                      )
                    },
                    onToggleCourseStatus = { course, newActive ->
                      viewModel.toggleDepartmentCourseStatus(
                        course = course,
                        isActive = newActive,
                        adminRecord = adminRecord,
                      )
                    },
                    onDeleteCourse = { target -> pendingDeleteCourse = target },
                  )
                }
              }

              DepartmentAdminSection.EVALUATIONS -> {
                item {
                  DepartmentAdminKpiCard(summary = summary)
                }
                item {
                  DepartmentEvaluationsListCard(summary = summary)
                }
              }

              DepartmentAdminSection.REPORTS -> {
                item {
                  DepartmentAdminEvaluationReportSection(
                    summary = summary,
                    isExporting = isExporting,
                    lastExportedReport = lastExportedReport,
                    onExportReport = { format, filter ->
                      viewModel.exportDepartmentAdminReport(
                        outputDir = EvaluationReportExporter.getReportsDirectory(context),
                        format = format,
                        filter = filter,
                        adminRecord = adminRecord,
                      )
                    },
                  )
                }
                item {
                  DepartmentAdminKpiCard(summary = summary)
                }
                item {
                  DepartmentEvaluationsListCard(summary = summary)
                }
              }

              DepartmentAdminSection.PROFILE_SETTINGS -> {
                item {
                  Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                  ) {
                    Column(
                      modifier = Modifier.padding(16.dp),
                      verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                      Text(
                        text = "Department Administrator Profile",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                      )
                      Text(
                        "UID: ${profile.uid}",
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                      )
                      Text("Full Name: ${profile.fullName}")
                      Text("Email: ${profile.email} (Verified: $emailVerified)")
                      Text("Role: DEPARTMENT_ADMIN (Level 2)")
                      Text("Assigned Faculty: ${summary.facultyDisplayName} (${adminRecord.facultyId})")
                      Text("Assigned Department: ${summary.departmentDisplayName} (${adminRecord.departmentId})")
                      Text(
                        "Note: Only a Super Admin can modify your assigned Faculty or Department.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                      )
                    }
                  }
                }
              }
            }

            item { Spacer(modifier = Modifier.height(20.dp)) }
          }
        }
      }
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DepartmentAdminKpiCard(summary: DepartmentAdminDashboardSummary) {
  Card(
    modifier = Modifier
      .fillMaxWidth()
      .testTag("dept_admin_kpi_card"),
    shape = RoundedCornerShape(16.dp),
  ) {
    Column(
      modifier = Modifier.padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text(
          text = "Department Metrics",
          style = MaterialTheme.typography.titleMedium,
          fontWeight = FontWeight.Bold,
        )
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
          Icon(
            imageVector = Icons.Default.Star,
            contentDescription = null,
            tint = WcuGold500,
            modifier = Modifier.size(18.dp),
          )
          Text(
            text = String.format(Locale.US, "%.2f / 5.0", summary.departmentAverageRating),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
          )
        }
      }

      FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        DeptMetricBadge("Dept Students", summary.totalStudents.toString())
        DeptMetricBadge("Active Teachers", summary.totalActiveTeachers.toString())
        DeptMetricBadge("Active Courses", summary.totalActiveCourses.toString())
        DeptMetricBadge("Submitted Evals", summary.totalSubmittedEvaluations.toString())
        DeptMetricBadge("Pending Evals", summary.pendingEvaluationsCount.toString())
      }

      Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          Text(
            text = "Department Evaluation Completion",
            style = MaterialTheme.typography.labelMedium,
          )
          Text(
            text = "${summary.completionPercentage}%",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
          )
        }
        LinearProgressIndicator(
          progress = { (summary.completionPercentage / 100f).coerceIn(0f, 1f) },
          modifier = Modifier
            .fillMaxWidth()
            .height(8.dp)
            .clip(RoundedCornerShape(999.dp)),
        )
      }
    }
  }
}

@Composable
private fun DeptMetricBadge(label: String, value: String) {
  Surface(
    color = MaterialTheme.colorScheme.surfaceVariant,
    shape = RoundedCornerShape(12.dp),
  ) {
    Column(
      modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
      Text(
        text = value,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.primary,
      )
      Text(
        text = label,
        style = MaterialTheme.typography.labelSmall,
      )
    }
  }
}

@Composable
private fun DepartmentEvaluationsListCard(summary: DepartmentAdminDashboardSummary) {
  Card(
    modifier = Modifier
      .fillMaxWidth()
      .testTag("dept_admin_evaluations_card"),
    shape = RoundedCornerShape(16.dp),
  ) {
    Column(
      modifier = Modifier.padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Text(
        text = "Recent Evaluations in ${summary.departmentDisplayName} (${summary.departmentEvaluations.size})",
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
      )
      if (summary.departmentEvaluations.isEmpty()) {
        Text(
          text = "No teacher evaluations submitted in this department yet.",
          style = MaterialTheme.typography.bodySmall,
        )
      } else {
        summary.departmentEvaluations.take(15).forEach { eval ->
          Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth(),
          ) {
            Column(
              modifier = Modifier.padding(12.dp),
              verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
              ) {
                Text(
                  text = "Teacher: ${eval.teacherId} • Course: ${eval.courseId}",
                  style = MaterialTheme.typography.bodyMedium,
                  fontWeight = FontWeight.Bold,
                )
                Text(
                  text = String.format(Locale.US, "%.2f ★", eval.overallScore),
                  style = MaterialTheme.typography.labelLarge,
                  fontWeight = FontWeight.Bold,
                  color = MaterialTheme.colorScheme.primary,
                )
              }
              if (eval.comment.isNotBlank()) {
                Text(
                  text = "\"${eval.comment}\"",
                  style = MaterialTheme.typography.bodySmall,
                )
              }
            }
          }
        }
      }
    }
  }
}

@Composable
private fun DepartmentAdminTeachersSection(
  summary: DepartmentAdminDashboardSummary,
  isMutating: Boolean,
  onSaveTeacher: (String, String, String, String) -> Unit,
  onDeleteTeacher: (Teacher) -> Unit,
) {
  var idInput by rememberSaveable { mutableStateOf("") }
  var nameInput by rememberSaveable { mutableStateOf("") }
  var emailInput by rememberSaveable { mutableStateOf("") }
  var specInput by rememberSaveable { mutableStateOf("") }

  Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
    Card(
      modifier = Modifier
        .fillMaxWidth()
        .testTag("dept_admin_add_teacher_card"),
      shape = RoundedCornerShape(16.dp),
    ) {
      Column(
        modifier = Modifier.padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Text(
          text = "Add or Update Teacher in ${summary.departmentDisplayName}",
          style = MaterialTheme.typography.titleMedium,
          fontWeight = FontWeight.Bold,
        )
        Text(
          text = "Automatically locked to Faculty ${summary.adminRecord.facultyId} and Department ${summary.adminRecord.departmentId}.",
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(
          value = idInput,
          onValueChange = { idInput = it },
          label = { Text("Teacher ID (e.g. tch_se_10)") },
          singleLine = true,
          modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
          value = nameInput,
          onValueChange = { nameInput = it },
          label = { Text("Teacher Full Name") },
          singleLine = true,
          modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
          value = emailInput,
          onValueChange = { emailInput = it },
          label = { Text("Institutional Email") },
          singleLine = true,
          modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
          value = specInput,
          onValueChange = { specInput = it },
          label = { Text("Academic Rank & Specialization") },
          singleLine = true,
          modifier = Modifier.fillMaxWidth(),
        )
        Button(
          onClick = {
            onSaveTeacher(idInput, nameInput, emailInput, specInput)
            idInput = ""
            nameInput = ""
            emailInput = ""
            specInput = ""
          },
          enabled = !isMutating && idInput.isNotBlank() && nameInput.isNotBlank() && emailInput.contains("@"),
          modifier = Modifier.testTag("dept_admin_save_teacher_button"),
        ) {
          Text("Save Department Teacher")
        }
      }
    }

    Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
      Column(
        modifier = Modifier.padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Text(
          text = "Department Teachers (${summary.departmentTeachers.size})",
          style = MaterialTheme.typography.titleMedium,
          fontWeight = FontWeight.Bold,
        )
        summary.departmentTeachers.forEach { teacher ->
          Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth(),
          ) {
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Column(modifier = Modifier.weight(1f)) {
                Text(teacher.fullName, fontWeight = FontWeight.Bold)
                Text(
                  "${teacher.specialization} • ${teacher.email} • Active: ${teacher.isActive}",
                  style = MaterialTheme.typography.bodySmall,
                )
              }
              OutlinedButton(
                onClick = { onDeleteTeacher(teacher) },
                enabled = !isMutating,
                colors = ButtonDefaults.outlinedButtonColors(
                  contentColor = MaterialTheme.colorScheme.error,
                ),
                modifier = Modifier.testTag("dept_admin_delete_teacher_${teacher.id}"),
              ) {
                Text("Delete")
              }
            }
          }
        }
      }
    }
  }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun DepartmentAdminCoursesSection(
  summary: DepartmentAdminDashboardSummary,
  isMutating: Boolean,
  onSaveCourse: (
    courseId: String,
    courseCode: String,
    courseName: String,
    teacherId: String,
    yearOfStudy: Int,
    semester: String,
    semesterId: String,
    academicYear: String,
    isActive: Boolean,
  ) -> Unit,
  onToggleCourseStatus: (course: Course, isActive: Boolean) -> Unit,
  onDeleteCourse: (course: Course) -> Unit,
) {
  val deptCourses = summary.departmentCourses
  val deptTeachers = summary.departmentTeachers
  val activeTeachers = remember(deptTeachers) { deptTeachers.filter { it.isActive } }
  val teachersById = remember(deptTeachers) { deptTeachers.associateBy { it.id } }

  // Null means creating a new course assignment; non-null means editing an existing department course
  var selectedExistingCourseId by rememberSaveable { mutableStateOf("") }
  var idInput by rememberSaveable { mutableStateOf("") }
  var codeInput by rememberSaveable { mutableStateOf("") }
  var nameInput by rememberSaveable { mutableStateOf("") }
  var teacherIdInput by rememberSaveable { mutableStateOf("") }
  var selectedYearOfStudy by rememberSaveable { mutableStateOf(1) }
  var selectedSemester by rememberSaveable { mutableStateOf(CourseAssignmentOptions.SEMESTER_1) }
  var semesterIdInput by rememberSaveable { mutableStateOf("") }
  var academicYearInput by rememberSaveable { mutableStateOf("2026/27") }
  var isActiveInput by rememberSaveable { mutableStateOf(true) }

  var courseDropdownExpanded by remember { mutableStateOf(false) }
  var teacherDropdownExpanded by remember { mutableStateOf(false) }
  var yearDropdownExpanded by remember { mutableStateOf(false) }
  var semesterDropdownExpanded by remember { mutableStateOf(false) }

  val selectableTeachers =
    remember(activeTeachers, deptTeachers, teacherIdInput) {
      val current = deptTeachers.firstOrNull { it.id == teacherIdInput }
      if (current != null && activeTeachers.none { it.id == current.id }) {
        activeTeachers + current
      } else {
        activeTeachers
      }
    }

  LaunchedEffect(activeTeachers, selectedExistingCourseId) {
    if (selectedExistingCourseId.isBlank() &&
      selectableTeachers.none { it.id == teacherIdInput }
    ) {
      teacherIdInput = activeTeachers.firstOrNull()?.id.orEmpty()
    }
  }

  fun loadCourseIntoForm(course: Course) {
    selectedExistingCourseId = course.id
    idInput = course.id
    codeInput = course.courseCode
    nameInput = course.courseName
    teacherIdInput = course.teacherId
    selectedYearOfStudy = course.yearOfStudy?.takeIf { it in 1..6 } ?: 1
    val resolvedSem = CourseAssignmentOptions.resolveCourseSemesterLabel(course)
    selectedSemester =
      if (resolvedSem in CourseAssignmentOptions.SEMESTER_OPTIONS) resolvedSem
      else CourseAssignmentOptions.SEMESTER_1
    semesterIdInput = course.semesterId
    academicYearInput = course.academicYear.ifBlank { "2026/27" }
    isActiveInput = course.isActive
  }

  fun resetFormToNew() {
    selectedExistingCourseId = ""
    idInput = ""
    codeInput = ""
    nameInput = ""
    teacherIdInput = activeTeachers.firstOrNull()?.id.orEmpty()
    selectedYearOfStudy = 1
    selectedSemester = CourseAssignmentOptions.SEMESTER_1
    semesterIdInput = ""
    academicYearInput = "2026/27"
    isActiveInput = true
  }

  val isEditingExisting = selectedExistingCourseId.isNotBlank()

  Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
    Card(
      modifier = Modifier
        .fillMaxWidth()
        .testTag("dept_admin_add_course_card"),
      shape = RoundedCornerShape(16.dp),
    ) {
      Column(
        modifier = Modifier.padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        Text(
          text = if (isEditingExisting) {
            "Edit Course Assignment (${codeInput.ifBlank { selectedExistingCourseId }})"
          } else {
            "Assign Course & Teacher in ${summary.departmentDisplayName}"
          },
          style = MaterialTheme.typography.titleMedium,
          fontWeight = FontWeight.Bold,
        )
        Text(
          text = "Locked to Department ${summary.adminRecord.departmentId}. Only courses and teachers in your department can be assigned.",
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        // Existing Course Selector (or Create New Course)
        ExposedDropdownMenuBox(
          expanded = courseDropdownExpanded,
          onExpandedChange = { courseDropdownExpanded = !courseDropdownExpanded },
        ) {
          val selectedCourseLabel =
            deptCourses.firstOrNull { it.id == selectedExistingCourseId }?.let {
              "${it.courseCode} — ${it.courseName}"
            } ?: "Create New Department Course"
          OutlinedTextField(
            value = selectedCourseLabel,
            onValueChange = {},
            readOnly = true,
            label = { Text("Course") },
            trailingIcon = {
              ExposedDropdownMenuDefaults.TrailingIcon(expanded = courseDropdownExpanded)
            },
            modifier = Modifier
              .menuAnchor(MenuAnchorType.PrimaryNotEditable)
              .fillMaxWidth()
              .testTag("dept_admin_course_dropdown"),
          )
          ExposedDropdownMenu(
            expanded = courseDropdownExpanded,
            onDismissRequest = { courseDropdownExpanded = false },
          ) {
            DropdownMenuItem(
              text = { Text("Create New Department Course") },
              onClick = {
                resetFormToNew()
                courseDropdownExpanded = false
              },
            )
            deptCourses.forEach { course ->
              DropdownMenuItem(
                text = { Text("${course.courseCode} — ${course.courseName}") },
                onClick = {
                  loadCourseIntoForm(course)
                  courseDropdownExpanded = false
                },
              )
            }
          }
        }

        // Academic Year of Study (1st Year - 6th Year)
        ExposedDropdownMenuBox(
          expanded = yearDropdownExpanded,
          onExpandedChange = { yearDropdownExpanded = !yearDropdownExpanded },
        ) {
          OutlinedTextField(
            value = CourseAssignmentOptions.formatYearLabel(selectedYearOfStudy),
            onValueChange = {},
            readOnly = true,
            label = { Text("Academic Year") },
            trailingIcon = {
              ExposedDropdownMenuDefaults.TrailingIcon(expanded = yearDropdownExpanded)
            },
            modifier = Modifier
              .menuAnchor(MenuAnchorType.PrimaryNotEditable)
              .fillMaxWidth()
              .testTag("dept_admin_year_dropdown"),
          )
          ExposedDropdownMenu(
            expanded = yearDropdownExpanded,
            onDismissRequest = { yearDropdownExpanded = false },
          ) {
            CourseAssignmentOptions.YEAR_OF_STUDY_OPTIONS.forEach { (yearValue, yearLabel) ->
              DropdownMenuItem(
                text = { Text(yearLabel) },
                onClick = {
                  selectedYearOfStudy = yearValue
                  yearDropdownExpanded = false
                },
              )
            }
          }
        }

        // Semester (Semester 1 / Semester 2)
        ExposedDropdownMenuBox(
          expanded = semesterDropdownExpanded,
          onExpandedChange = { semesterDropdownExpanded = !semesterDropdownExpanded },
        ) {
          OutlinedTextField(
            value = selectedSemester,
            onValueChange = {},
            readOnly = true,
            label = { Text("Semester") },
            trailingIcon = {
              ExposedDropdownMenuDefaults.TrailingIcon(expanded = semesterDropdownExpanded)
            },
            modifier = Modifier
              .menuAnchor(MenuAnchorType.PrimaryNotEditable)
              .fillMaxWidth()
              .testTag("dept_admin_semester_dropdown"),
          )
          ExposedDropdownMenu(
            expanded = semesterDropdownExpanded,
            onDismissRequest = { semesterDropdownExpanded = false },
          ) {
            CourseAssignmentOptions.SEMESTER_OPTIONS.forEach { semLabel ->
              DropdownMenuItem(
                text = { Text(semLabel) },
                onClick = {
                  selectedSemester = semLabel
                  if (!isEditingExisting) {
                    semesterIdInput = ""
                  }
                  semesterDropdownExpanded = false
                },
              )
            }
          }
        }

        if (!isEditingExisting) {
          OutlinedTextField(
            value = idInput,
            onValueChange = { idInput = it },
            label = { Text("Course ID (e.g. crs_se_409)") },
            singleLine = true,
            modifier = Modifier
              .fillMaxWidth()
              .testTag("dept_admin_course_id_input"),
          )
          OutlinedTextField(
            value = codeInput,
            onValueChange = { codeInput = it },
            label = { Text("Course Code (e.g. SENG409)") },
            singleLine = true,
            modifier = Modifier
              .fillMaxWidth()
              .testTag("dept_admin_course_code_input"),
          )
          OutlinedTextField(
            value = nameInput,
            onValueChange = { nameInput = it },
            label = { Text("Course Title") },
            singleLine = true,
            modifier = Modifier
              .fillMaxWidth()
              .testTag("dept_admin_course_name_input"),
          )
        }

        // Department-Scoped Teacher Dropdown
        ExposedDropdownMenuBox(
          expanded = teacherDropdownExpanded,
          onExpandedChange = {
            if (selectableTeachers.isNotEmpty()) {
              teacherDropdownExpanded = !teacherDropdownExpanded
            }
          },
        ) {
          val selectedTeacherLabel =
            selectableTeachers.firstOrNull { it.id == teacherIdInput }?.let {
              if (it.isActive) it.fullName else "${it.fullName} (Inactive)"
            } ?: if (selectableTeachers.isEmpty()) "No active teachers in department" else "Select Teacher"
          OutlinedTextField(
            value = selectedTeacherLabel,
            onValueChange = {},
            readOnly = true,
            label = { Text("Assigned Teacher") },
            trailingIcon = {
              ExposedDropdownMenuDefaults.TrailingIcon(expanded = teacherDropdownExpanded)
            },
            modifier = Modifier
              .menuAnchor(MenuAnchorType.PrimaryNotEditable)
              .fillMaxWidth()
              .testTag("dept_admin_teacher_dropdown"),
          )
          ExposedDropdownMenu(
            expanded = teacherDropdownExpanded,
            onDismissRequest = { teacherDropdownExpanded = false },
          ) {
            selectableTeachers.forEach { teacher ->
              DropdownMenuItem(
                text = {
                  Text(if (teacher.isActive) teacher.fullName else "${teacher.fullName} (Inactive)")
                },
                onClick = {
                  teacherIdInput = teacher.id
                  teacherDropdownExpanded = false
                },
              )
            }
          }
        }

        OutlinedTextField(
          value = academicYearInput,
          onValueChange = { academicYearInput = it },
          label = { Text("Academic Calendar Year (e.g. 2026/27)") },
          singleLine = true,
          modifier = Modifier
            .fillMaxWidth()
            .testTag("dept_admin_calendar_year_input"),
        )

        // Assignment Status: Active / Inactive
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
          Text(
            text = "Assignment Status",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
          Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
              selected = isActiveInput,
              onClick = { isActiveInput = true },
              label = { Text("Active") },
              modifier = Modifier.testTag("dept_admin_assignment_status_active"),
            )
            FilterChip(
              selected = !isActiveInput,
              onClick = { isActiveInput = false },
              label = { Text("Inactive") },
              modifier = Modifier.testTag("dept_admin_assignment_status_inactive"),
            )
          }
        }

        val canSave =
          !isMutating &&
            idInput.trim().isNotBlank() &&
            codeInput.trim().length >= 2 &&
            nameInput.trim().length >= 2 &&
            teacherIdInput.isNotBlank() &&
            selectableTeachers.any { it.id == teacherIdInput } &&
            selectedYearOfStudy in 1..6 &&
            selectedSemester in CourseAssignmentOptions.SEMESTER_OPTIONS &&
            academicYearInput.trim().length >= 4

        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Button(
            onClick = {
              onSaveCourse(
                idInput,
                codeInput,
                nameInput,
                teacherIdInput,
                selectedYearOfStudy,
                selectedSemester,
                semesterIdInput,
                academicYearInput,
                isActiveInput,
              )
              resetFormToNew()
            },
            enabled = canSave,
            modifier = Modifier
              .weight(1f)
              .testTag("dept_admin_save_course_button"),
          ) {
            Text(if (isEditingExisting) "Update Assignment" else "Save Assignment")
          }
          if (isEditingExisting) {
            OutlinedButton(
              onClick = { resetFormToNew() },
              enabled = !isMutating,
              modifier = Modifier.testTag("dept_admin_cancel_edit_course_button"),
            ) {
              Text("Cancel")
            }
          }
        }
      }
    }

    Card(
      modifier = Modifier
        .fillMaxWidth()
        .testTag("dept_admin_courses_list_card"),
      shape = RoundedCornerShape(16.dp),
    ) {
      Column(
        modifier = Modifier.padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Text(
          text = "Department Course Assignments (${deptCourses.size})",
          style = MaterialTheme.typography.titleMedium,
          fontWeight = FontWeight.Bold,
        )
        if (deptCourses.isEmpty()) {
          Text(
            text = "No course assignments in ${summary.departmentDisplayName} yet.",
            style = MaterialTheme.typography.bodySmall,
          )
        } else {
          deptCourses.forEach { course ->
            val teacherLabel =
              teachersById[course.teacherId]?.fullName ?: course.teacherId
            val yearLabel = CourseAssignmentOptions.formatYearLabel(course.yearOfStudy)
            val semLabel = CourseAssignmentOptions.resolveCourseSemesterLabel(course)
            Surface(
              color = MaterialTheme.colorScheme.surfaceVariant,
              shape = RoundedCornerShape(12.dp),
              modifier = Modifier
                .fillMaxWidth()
                .testTag("dept_admin_course_item_${course.id}"),
            ) {
              Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
              ) {
                Row(
                  modifier = Modifier.fillMaxWidth(),
                  horizontalArrangement = Arrangement.SpaceBetween,
                  verticalAlignment = Alignment.CenterVertically,
                ) {
                  Text(
                    text = "${course.courseCode} — ${course.courseName}",
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                  )
                  Surface(
                    color = if (course.isActive) {
                      MaterialTheme.colorScheme.primaryContainer
                    } else {
                      MaterialTheme.colorScheme.errorContainer
                    },
                    shape = RoundedCornerShape(999.dp),
                  ) {
                    Text(
                      text = if (course.isActive) "Active" else "Inactive",
                      style = MaterialTheme.typography.labelSmall,
                      fontWeight = FontWeight.Bold,
                      color = if (course.isActive) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                      } else {
                        MaterialTheme.colorScheme.onErrorContainer
                      },
                      modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                  }
                }
                Text(
                  text = "Teacher: $teacherLabel",
                  style = MaterialTheme.typography.bodySmall,
                )
                Text(
                  text = "$yearLabel • $semLabel • Calendar: ${course.academicYear}",
                  style = MaterialTheme.typography.labelSmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                  modifier = Modifier.fillMaxWidth(),
                  horizontalArrangement = Arrangement.spacedBy(8.dp),
                  verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                  OutlinedButton(
                    onClick = { loadCourseIntoForm(course) },
                    enabled = !isMutating,
                    modifier = Modifier.testTag("dept_admin_edit_course_${course.id}"),
                  ) {
                    Text("Edit")
                  }
                  Button(
                    onClick = { onToggleCourseStatus(course, !course.isActive) },
                    enabled = !isMutating,
                    modifier = Modifier.testTag("dept_admin_toggle_course_${course.id}"),
                  ) {
                    Text(if (course.isActive) "Deactivate" else "Activate")
                  }
                  OutlinedButton(
                    onClick = { onDeleteCourse(course) },
                    enabled = !isMutating,
                    colors = ButtonDefaults.outlinedButtonColors(
                      contentColor = MaterialTheme.colorScheme.error,
                    ),
                    modifier = Modifier.testTag("dept_admin_delete_course_${course.id}"),
                  ) {
                    Text("Delete")
                  }
                }
              }
            }
          }
        }
      }
    }
  }
}
