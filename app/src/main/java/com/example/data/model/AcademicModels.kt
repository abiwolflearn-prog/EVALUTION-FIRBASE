package com.example.data.model

import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp

@IgnoreExtraProperties
data class Faculty(
  val id: String = "",
  val name: String = "",
  val description: String = "",
  @field:JvmField val isActive: Boolean = true,
  @ServerTimestamp val createdAt: Timestamp? = null,
  @ServerTimestamp val updatedAt: Timestamp? = null,
)

@IgnoreExtraProperties
data class Department(
  val id: String = "",
  val name: String = "",
  val facultyId: String = "",
  val description: String = "",
  @field:JvmField val isActive: Boolean = true,
  @ServerTimestamp val createdAt: Timestamp? = null,
  @ServerTimestamp val updatedAt: Timestamp? = null,
)

@IgnoreExtraProperties
data class Teacher(
  val id: String = "",
  val fullName: String = "",
  val email: String = "",
  val profileImage: String = "",
  val facultyId: String = "",
  val departmentId: String = "",
  val specialization: String = "",
  @field:JvmField val isActive: Boolean = true,
  @ServerTimestamp val createdAt: Timestamp? = null,
  @ServerTimestamp val updatedAt: Timestamp? = null,
)

@IgnoreExtraProperties
data class Course(
  val id: String = "",
  val courseCode: String = "",
  val courseName: String = "",
  val teacherId: String = "",
  val departmentId: String = "",
  val semesterId: String = "",
  val academicYear: String = "",
  val yearOfStudy: Int? = null,
  val semester: String = "",
  @field:JvmField val isActive: Boolean = true,
  @ServerTimestamp val createdAt: Timestamp? = null,
  @ServerTimestamp val updatedAt: Timestamp? = null,
)

/**
 * Deserializes a `/faculties/{docId}` snapshot while guaranteeing `id` matches the actual
 * Firestore document ID and `name`/`description` are trimmed.
 */
fun DocumentSnapshot.toFacultyWithDocId(): Faculty? {
  val parsed = toObject(Faculty::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
    ?: return null
  return parsed.copy(
    id = id,
    name = parsed.name.trim(),
    description = parsed.description.trim(),
  )
}

/**
 * Deserializes a `/departments/{docId}` snapshot while guaranteeing `id` matches the actual
 * Firestore document ID and `facultyId`/`name`/`description` are trimmed.
 */
fun DocumentSnapshot.toDepartmentWithDocId(): Department? {
  val parsed = toObject(Department::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
    ?: return null
  return parsed.copy(
    id = id,
    name = parsed.name.trim(),
    facultyId = parsed.facultyId.trim(),
    description = parsed.description.trim(),
  )
}

/**
 * Deserializes a `/teachers/{docId}` snapshot while guaranteeing `id` matches the actual
 * Firestore document ID and `facultyId`/`departmentId` are trimmed.
 */
fun DocumentSnapshot.toTeacherWithDocId(): Teacher? {
  val parsed = toObject(Teacher::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
    ?: return null
  return parsed.copy(
    id = id,
    facultyId = parsed.facultyId.trim(),
    departmentId = parsed.departmentId.trim(),
  )
}

/**
 * Deserializes a `/courses/{docId}` snapshot while guaranteeing `id` matches the actual
 * Firestore document ID, string reference IDs are trimmed, and numeric `yearOfStudy` is safe.
 */
fun DocumentSnapshot.toCourseWithDocId(): Course? {
  val parsed = toObject(Course::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
    ?: return null
  val rawYear = (get("yearOfStudy") as? Number)?.toInt() ?: parsed.yearOfStudy
  return parsed.copy(
    id = id,
    teacherId = parsed.teacherId.trim(),
    departmentId = parsed.departmentId.trim(),
    semesterId = parsed.semesterId.trim(),
    academicYear = parsed.academicYear.trim(),
    yearOfStudy = rawYear,
    semester = parsed.semester.trim(),
  )
}

object CourseAssignmentOptions {
  const val SEMESTER_1 = "Semester 1"
  const val SEMESTER_2 = "Semester 2"

  private val SEMESTER_1_VARIANTS = listOf("Semester 1", "Semester I", "semester 1", "semester i", "1")
  private val SEMESTER_2_VARIANTS = listOf("Semester 2", "Semester II", "semester 2", "semester ii", "2")

  val YEAR_OF_STUDY_OPTIONS: List<Pair<Int, String>> =
    listOf(
      1 to "1st Year",
      2 to "2nd Year",
      3 to "3rd Year",
      4 to "4th Year",
      5 to "5th Year",
      6 to "6th Year",
    )

  val SEMESTER_OPTIONS: List<String> = listOf(SEMESTER_1, SEMESTER_2)

  fun formatYearLabel(yearOfStudy: Int?): String =
    YEAR_OF_STUDY_OPTIONS.firstOrNull { it.first == yearOfStudy }?.second
      ?: if (yearOfStudy != null && yearOfStudy > 0) "Year $yearOfStudy" else "Unassigned Year"

  fun normalizeSemesterLabel(raw: String): String {
    val trimmed = raw.trim()
    val lower = trimmed.lowercase()
    return when {
      lower == "semester 1" || lower == "semester i" || lower == "1" || lower.endsWith("_1") ->
        SEMESTER_1
      lower == "semester 2" || lower == "semester ii" || lower == "2" || lower.endsWith("_2") ->
        SEMESTER_2
      else -> trimmed
    }
  }

  /**
   * Returns all Firestore-rule-equivalent semester labels for `whereIn("semester", ...)` queries
   * so legacy course records saved as `"Semester I"` / `"semester 1"` / `"1"` remain visible.
   */
  fun semesterQueryVariants(raw: String): List<String> =
    when (normalizeSemesterLabel(raw)) {
      SEMESTER_1 -> SEMESTER_1_VARIANTS
      SEMESTER_2 -> SEMESTER_2_VARIANTS
      else -> raw.trim().takeIf { it.isNotBlank() }?.let { listOf(it) } ?: emptyList()
    }

  fun resolveCourseSemesterLabel(course: Course): String {
    if (course.semester.isNotBlank()) return normalizeSemesterLabel(course.semester)
    val fromId = normalizeSemesterLabel(course.semesterId)
    return if (fromId in SEMESTER_OPTIONS) fromId else "Unassigned Semester"
  }

  fun defaultSemesterIdFor(semesterLabel: String, academicYear: String = "2026/27"): String {
    val yearPrefix =
      academicYear.trim().take(4).filter { it.isDigit() }.ifBlank { "2026" }
    val semNumber =
      when (normalizeSemesterLabel(semesterLabel)) {
        SEMESTER_2 -> "2"
        else -> "1"
      }
    return "sem_${yearPrefix}_$semNumber"
  }

  fun isEligibleForStudent(course: Course, student: UserProfile): Boolean {
    if (!course.isActive) return false
    if (course.departmentId.trim() != student.departmentId.trim()) return false
    val courseYear = course.yearOfStudy ?: return false
    if (courseYear != student.yearOfStudy) return false
    val courseSemester = normalizeSemesterLabel(course.semester)
    val studentSemester = normalizeSemesterLabel(student.semester)
    if (courseSemester.isBlank() || studentSemester.isBlank()) return false
    return courseSemester == studentSemester
  }
}

@IgnoreExtraProperties
data class Semester(
  val id: String = "",
  val name: String = "",
  val academicYear: String = "",
  @field:JvmField val isActive: Boolean = true,
  @field:JvmField val isEvaluationOpen: Boolean = true,
  val startDate: String = "",
  val endDate: String = "",
  @ServerTimestamp val createdAt: Timestamp? = null,
  @ServerTimestamp val updatedAt: Timestamp? = null,
)

@IgnoreExtraProperties
data class TeacherEvaluation(
  @DocumentId val id: String = "",
  val evaluationId: String = "",
  val studentId: String = "",
  val teacherId: String = "",
  val courseId: String = "",
  val departmentId: String = "",
  val facultyId: String = "",
  val semesterId: String = "",
  val academicYear: String = "",
  val categoryRatings: Map<String, Double> = emptyMap(),
  val questionRatings: Map<String, Int> = emptyMap(),
  val overallScore: Double = 0.0,
  val comment: String = "",
  @ServerTimestamp val submittedAt: Timestamp? = null,
  val status: String = STATUS_SUBMITTED,
) {
  companion object {
    const val STATUS_SUBMITTED = "submitted"

    fun buildCompositeId(
      studentUid: String,
      teacherId: String,
      courseId: String,
      semesterId: String,
    ): String = "${studentUid}_${teacherId}_${courseId}_${semesterId}"
  }
}

data class PendingCourseEvaluationItem(
  val course: Course,
  val teacher: Teacher,
  val semesterName: String,
)

data class RecentEvaluationActivityItem(
  val evaluationId: String,
  val teacherId: String,
  val teacherName: String,
  val courseId: String,
  val courseCode: String,
  val courseName: String,
  val semesterId: String,
  val academicYear: String,
  val overallScore: Double,
  val comment: String,
  val submittedAtMillis: Long?,
  val status: String,
)

data class StudentDashboardSummary(
  val profile: UserProfile,
  val faculty: Faculty?,
  val department: Department?,
  val facultyDisplayName: String,
  val departmentDisplayName: String,
  val activeSemester: Semester?,
  val totalAvailableTeachers: Int,
  val availableTeachers: List<Teacher>,
  val totalEligibleCourses: Int,
  val pendingEvaluationsCount: Int,
  val completedEvaluationsCount: Int,
  val evaluationProgressPercent: Int,
  val evaluationProgressFraction: Float,
  val pendingEvaluations: List<PendingCourseEvaluationItem>,
  val recentEvaluationActivity: List<RecentEvaluationActivityItem>,
)

object WcuAcademicCatalogFallback {
  private val facultyNames =
    mapOf(
      "fac_eng_tech" to "College of Engineering and Technology (CET)",
      "fac_nat_comp" to "College of Natural and Computational Sciences (CNCS)",
      "fac_med_health" to "College of Medicine and Health Sciences (CMHS)",
      "fac_bus_econ" to "College of Business and Economics (CBE)",
      "fac_soc_hum" to "College of Social Sciences and Humanities (CSSH)",
      "fac_agri" to "College of Agricultural Sciences (CANR)",
    )

  private val departmentNames =
    mapOf(
      "dep_se" to "Software Engineering (SEng)",
      "dep_cs" to "Computer Science (CS)",
      "dep_it" to "Information Technology (IT)",
      "dep_ece" to "Electrical and Computer Engineering (ECE)",
      "dep_civil" to "Civil Engineering (CEng)",
      "dep_math" to "Mathematics (MATH)",
      "dep_stat" to "Statistics (STAT)",
      "dep_nurs" to "Comprehensive Nursing (NURS)",
      "dep_ph" to "Public Health Officer (PH)",
      "dep_acct" to "Accounting and Finance (ACCT)",
      "dep_mgmt" to "Management (MGMT)",
      "dep_law" to "School of Law (LAW)",
      "dep_plant" to "Plant Science (PLSC)",
    )

  private val departmentToFaculty =
    mapOf(
      "dep_se" to "fac_eng_tech",
      "dep_cs" to "fac_eng_tech",
      "dep_it" to "fac_eng_tech",
      "dep_ece" to "fac_eng_tech",
      "dep_civil" to "fac_eng_tech",
      "dep_math" to "fac_nat_comp",
      "dep_stat" to "fac_nat_comp",
      "dep_nurs" to "fac_med_health",
      "dep_ph" to "fac_med_health",
      "dep_acct" to "fac_bus_econ",
      "dep_mgmt" to "fac_bus_econ",
      "dep_law" to "fac_soc_hum",
      "dep_plant" to "fac_agri",
    )

  fun hasDefaultFaculty(facultyId: String): Boolean = facultyNames.containsKey(facultyId)

  fun defaultFacultyIdForDepartment(departmentId: String): String? =
    departmentToFaculty[departmentId]

  fun resolveFacultyName(faculty: Faculty?, facultyId: String): String {
    if (faculty != null && faculty.name.isNotBlank()) return faculty.name
    return facultyNames[facultyId] ?: facultyId.ifBlank { "Unassigned Faculty" }
  }

  fun resolveDepartmentName(department: Department?, departmentId: String): String {
    if (department != null && department.name.isNotBlank()) return department.name
    return departmentNames[departmentId] ?: departmentId.ifBlank { "Unassigned Department" }
  }
}
