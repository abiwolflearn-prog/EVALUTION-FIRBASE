package com.example.data.repository

import android.content.Context
import android.util.Log
import com.example.R
import com.example.data.model.Course
import com.example.data.model.Department
import com.example.data.model.Faculty
import com.example.data.model.PendingCourseEvaluationItem
import com.example.data.model.RecentEvaluationActivityItem
import com.example.data.model.Semester
import com.example.data.model.StudentDashboardSummary
import com.example.data.model.Teacher
import com.example.data.model.TeacherEvaluation
import com.example.data.model.UserProfile
import com.example.data.model.CourseAssignmentOptions
import com.example.data.model.WcuAcademicCatalogFallback
import com.example.data.model.toCourseWithDocId
import com.example.data.model.toDepartmentWithDocId
import com.example.data.model.toFacultyWithDocId
import com.example.data.model.toTeacherWithDocId
import com.example.data.remote.OperationType
import com.example.data.remote.handleFirestoreError
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.snapshots
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.tasks.await

class StudentDashboardRepository(
  private val db: FirebaseFirestore,
  private val auth: FirebaseAuth = Firebase.auth,
) {
  constructor(context: Context) : this(
    FirebaseFirestore.getInstance(
      context.applicationContext.getString(R.string.firestore_database_id)
    ),
    Firebase.auth,
  )

  private fun requireUserId(): String {
    return auth.currentUser?.uid
      ?: throw IllegalStateException("User must be signed in before loading Student Dashboard.")
  }

  /**
   * Loads the complete Student Dashboard summary from Cloud Firestore:
   * - Student profile (`/users/{uid}`)
   * - Faculty (`/faculties/{facultyId}`) and Department (`/departments/{departmentId}`)
   * - Active Semester (`/semesters`)
   * - Active Department Teachers (`/teachers`)
   * - Active Department Courses (`/courses`)
   * - Student's Submitted Evaluations (`/evaluations` filtered by `studentId == uid`)
   */
  suspend fun loadStudentDashboard(
    uid: String = requireUserId(),
  ): Result<StudentDashboardSummary> = runCatching {
    val profileDocRef = db.collection(COLLECTION_USERS).document(uid)
    val profile =
      try {
        val snap = profileDocRef.get().await()
        snap.toObject(
          UserProfile::class.java,
          DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
        ) ?: throw IllegalStateException("Student profile document /users/$uid not found.")
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        handleFirestoreError(e, OperationType.GET, profileDocRef.path)
        throw e
      }

    val cleanFacultyId = profile.facultyId.trim()
    val cleanDepartmentId = profile.departmentId.trim()
    val faculty = fetchFacultyOrNull(cleanFacultyId)
    val department = fetchDepartmentOrNull(cleanDepartmentId)
    val activeSemester = fetchActiveSemesterOrNull()

    // While PENDING or REJECTED (or email not verified), students can view their profile and instructions
    // but cannot access department-specific teachers, courses, or submit evaluations.
    if (!profile.isRegistrationApproved || auth.currentUser?.isEmailVerified != true) {
      return@runCatching buildDashboardSummary(
        profile = profile,
        faculty = faculty,
        department = department,
        activeSemester = activeSemester,
        departmentTeachers = emptyList(),
        teacherById = emptyMap(),
        departmentCourses = emptyList(),
        courseById = emptyMap(),
        studentEvaluations = emptyList(),
      )
    }

    val departmentTeachers = fetchActiveTeachersForDepartment(cleanDepartmentId)
    val departmentCourses = fetchActiveCoursesForStudent(profile)
    val studentEvaluations = fetchStudentEvaluations(profile.uid)

    // Also resolve any teachers assigned to courses or evaluated by the student if they belong to cross-cutting faculties
    val teacherById = departmentTeachers.associateBy { it.id }.toMutableMap()
    val missingTeacherIds =
      (departmentCourses.map { it.teacherId.trim() } + studentEvaluations.map { it.teacherId.trim() })
        .filter { it.isNotBlank() && !teacherById.containsKey(it) }
        .distinct()

    for (teacherId in missingTeacherIds) {
      fetchTeacherOrNull(teacherId)?.let { teacher ->
        if (teacher.isActive) {
          teacherById[teacher.id] = teacher
        }
      }
    }

    // Also resolve any courses referenced in the student's evaluation history
    val courseById = departmentCourses.associateBy { it.id }.toMutableMap()
    val missingCourseIds =
      studentEvaluations
        .map { it.courseId }
        .filter { it.isNotBlank() && !courseById.containsKey(it) }
        .distinct()

    for (courseId in missingCourseIds) {
      fetchCourseOrNull(courseId)?.let { course ->
        courseById[course.id] = course
      }
    }

    buildDashboardSummary(
      profile = profile,
      faculty = faculty,
      department = department,
      activeSemester = activeSemester,
      departmentTeachers = departmentTeachers,
      teacherById = teacherById,
      departmentCourses = departmentCourses,
      courseById = courseById,
      studentEvaluations = studentEvaluations,
    )
  }

  /**
   * Real-time reactive stream of the Student Dashboard summary backed by Firestore snapshot listeners.
   * Dynamically switches between profile-only mode (PENDING/REJECTED) and full department teacher/course
   * listeners (APPROVED + verified email) so admin approval unlocks access immediately without re-login.
   */
  @OptIn(ExperimentalCoroutinesApi::class)
  fun observeStudentDashboard(
    fallbackProfile: UserProfile,
  ): Flow<StudentDashboardSummary> = flow {
    val uid = fallbackProfile.uid.ifBlank { requireUserId() }
    val userDocRef = db.collection(COLLECTION_USERS).document(uid)
    val activeSemester = fetchActiveSemesterOrNull()

    val userFlow =
      userDocRef.snapshots().map { snap ->
        snap.toObject(UserProfile::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
          ?: fallbackProfile
      }

    emitAll(
      userFlow
        .flatMapLatest { liveProfile ->
          val cleanFacultyId = liveProfile.facultyId.trim()
          val cleanDepartmentId = liveProfile.departmentId.trim()
          val faculty = fetchFacultyOrNull(cleanFacultyId)
          val department = fetchDepartmentOrNull(cleanDepartmentId)
          val semesterVariants = CourseAssignmentOptions.semesterQueryVariants(liveProfile.semester)

          if (
            !liveProfile.isRegistrationApproved ||
              auth.currentUser?.isEmailVerified != true ||
              cleanDepartmentId.isBlank() ||
              liveProfile.yearOfStudy !in 1..6 ||
              semesterVariants.isEmpty()
          ) {
            flowOf(
              buildDashboardSummary(
                profile = liveProfile,
                faculty = faculty,
                department = department,
                activeSemester = activeSemester,
                departmentTeachers = emptyList(),
                teacherById = emptyMap(),
                departmentCourses = emptyList(),
                courseById = emptyMap(),
                studentEvaluations = emptyList(),
              )
            )
          } else {
            val teachersQuery =
              db.collection(COLLECTION_TEACHERS)
                .whereEqualTo("departmentId", cleanDepartmentId)
                .whereEqualTo("isActive", true)
            val coursesQuery =
              db.collection(COLLECTION_COURSES)
                .whereEqualTo("departmentId", cleanDepartmentId)
                .whereEqualTo("isActive", true)
                .whereEqualTo("yearOfStudy", liveProfile.yearOfStudy)
                .whereIn("semester", semesterVariants)
            val evaluationsQuery =
              db.collection(COLLECTION_EVALUATIONS)
                .whereEqualTo("studentId", uid)

            val teachersFlow =
              teachersQuery.snapshots().map { snap ->
                snap.documents.mapNotNull { it.toTeacherWithDocId() }
              }

            val coursesFlow =
              coursesQuery.snapshots().map { snap ->
                snap.documents.mapNotNull { it.toCourseWithDocId() }
              }

            val evaluationsFlow =
              evaluationsQuery.snapshots().map { snap ->
                snap.toObjects(
                  TeacherEvaluation::class.java,
                  DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
                )
              }

            combine(teachersFlow, coursesFlow, evaluationsFlow) {
              liveTeachers,
              liveCourses,
              liveEvaluations ->
              Triple(liveTeachers, liveCourses, liveEvaluations)
            }.mapLatest { (liveTeachers, liveCourses, liveEvaluations) ->
              val teacherById = liveTeachers.associateBy { it.id }.toMutableMap()
              val missingTeacherIds =
                (liveCourses.map { it.teacherId.trim() } + liveEvaluations.map { it.teacherId.trim() })
                  .filter { it.isNotBlank() && !teacherById.containsKey(it) }
                  .distinct()
              for (teacherId in missingTeacherIds) {
                fetchTeacherOrNull(teacherId)?.let { teacher ->
                  if (teacher.isActive) {
                    teacherById[teacher.id] = teacher
                  }
                }
              }

              val courseById = liveCourses.associateBy { it.id }.toMutableMap()
              val missingCourseIds =
                liveEvaluations
                  .map { it.courseId.trim() }
                  .filter { it.isNotBlank() && !courseById.containsKey(it) }
                  .distinct()
              for (courseId in missingCourseIds) {
                fetchCourseOrNull(courseId)?.let { course ->
                  courseById[course.id] = course
                }
              }

              buildDashboardSummary(
                profile = liveProfile,
                faculty = faculty,
                department = department,
                activeSemester = activeSemester,
                departmentTeachers = liveTeachers,
                teacherById = teacherById,
                departmentCourses = liveCourses,
                courseById = courseById,
                studentEvaluations = liveEvaluations,
              )
            }
          }
        }
        .catch { error ->
          val firestoreError =
            generateSequence(error) { it.cause }
              .filterIsInstance<FirebaseFirestoreException>()
              .firstOrNull()
          if (firestoreError == null && error is CancellationException) throw error
          val exceptionToLog = firestoreError ?: (error as? Exception)
          if (exceptionToLog != null && auth.currentUser?.uid == uid) {
            handleFirestoreError(exceptionToLog, OperationType.LIST, COLLECTION_EVALUATIONS)
          }
          throw error
        }
    )
  }

  private suspend fun fetchFacultyOrNull(facultyId: String): Faculty? {
    if (facultyId.isBlank()) return null
    val docRef = db.collection(COLLECTION_FACULTIES).document(facultyId)
    return try {
      val snap = docRef.get().await()
      if (!snap.exists()) return null
      val faculty = snap.toFacultyWithDocId()
      faculty?.takeIf { it.isActive }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.GET, docRef.path)
      null
    }
  }

  private suspend fun fetchDepartmentOrNull(departmentId: String): Department? {
    if (departmentId.isBlank()) return null
    val docRef = db.collection(COLLECTION_DEPARTMENTS).document(departmentId)
    return try {
      val snap = docRef.get().await()
      if (!snap.exists()) return null
      val dept = snap.toDepartmentWithDocId()
      dept?.takeIf { it.isActive }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.GET, docRef.path)
      null
    }
  }

  private suspend fun fetchActiveSemesters(): List<Semester> {
    return try {
      val querySnapshot =
        db.collection(COLLECTION_SEMESTERS)
          .whereEqualTo("isActive", true)
          .get()
          .await()
      querySnapshot.toObjects(
        Semester::class.java,
        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
      )
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.LIST, COLLECTION_SEMESTERS)
      emptyList()
    }
  }

  private suspend fun fetchActiveSemesterOrNull(): Semester? =
    fetchActiveSemesters().let { list ->
      list.firstOrNull { it.isEvaluationOpen } ?: list.firstOrNull()
    }

  private fun resolveSemesterForCourse(
    activeSemesters: List<Semester>,
    course: Course,
  ): Semester? {
    if (activeSemesters.isEmpty()) return null
    val courseSemesterId = course.semesterId.trim()
    if (courseSemesterId.isNotBlank()) {
      activeSemesters.firstOrNull { it.id == courseSemesterId }?.let { return it }
    }
    val courseAcademicYear = course.academicYear.trim()
    val courseSemesterLabel = CourseAssignmentOptions.resolveCourseSemesterLabel(course)
    activeSemesters
      .firstOrNull { sem ->
        val matchesYear =
          courseAcademicYear.isBlank() || sem.academicYear.trim() == courseAcademicYear
        val matchesLabel =
          courseSemesterLabel !in CourseAssignmentOptions.SEMESTER_OPTIONS ||
            CourseAssignmentOptions.normalizeSemesterLabel(sem.name) == courseSemesterLabel
        matchesYear && matchesLabel
      }
      ?.let { return it }
    return activeSemesters.firstOrNull { it.isEvaluationOpen } ?: activeSemesters.firstOrNull()
  }

  private suspend fun fetchActiveTeachersForDepartment(departmentId: String): List<Teacher> {
    val cleanDepartmentId = departmentId.trim()
    if (cleanDepartmentId.isBlank()) return emptyList()
    return try {
      val querySnapshot =
        db.collection(COLLECTION_TEACHERS)
          .whereEqualTo("departmentId", cleanDepartmentId)
          .whereEqualTo("isActive", true)
          .get()
          .await()
      querySnapshot.documents
        .mapNotNull { it.toTeacherWithDocId() }
        .sortedBy { it.fullName }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.LIST, COLLECTION_TEACHERS)
      throw e
    }
  }

  private suspend fun fetchTeacherOrNull(teacherId: String): Teacher? {
    val cleanTeacherId = teacherId.trim()
    if (cleanTeacherId.isBlank()) return null
    val docRef = db.collection(COLLECTION_TEACHERS).document(cleanTeacherId)
    return try {
      val snap = docRef.get().await()
      if (!snap.exists()) return null
      snap.toTeacherWithDocId()
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.GET, docRef.path)
      null
    }
  }

  private suspend fun fetchActiveCoursesForStudent(profile: UserProfile): List<Course> {
    val cleanDepartmentId = profile.departmentId.trim()
    if (cleanDepartmentId.isBlank() || profile.yearOfStudy !in 1..6) return emptyList()
    val semesterVariants = CourseAssignmentOptions.semesterQueryVariants(profile.semester)
    if (semesterVariants.isEmpty()) return emptyList()
    return try {
      val querySnapshot =
        db.collection(COLLECTION_COURSES)
          .whereEqualTo("departmentId", cleanDepartmentId)
          .whereEqualTo("isActive", true)
          .whereEqualTo("yearOfStudy", profile.yearOfStudy)
          .whereIn("semester", semesterVariants)
          .get()
          .await()
      querySnapshot.documents
        .mapNotNull { it.toCourseWithDocId() }
        .filter { CourseAssignmentOptions.isEligibleForStudent(it, profile) }
        .sortedBy { it.courseCode }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.LIST, COLLECTION_COURSES)
      throw e
    }
  }

  private suspend fun fetchCourseOrNull(courseId: String): Course? {
    val cleanCourseId = courseId.trim()
    if (cleanCourseId.isBlank()) return null
    val docRef = db.collection(COLLECTION_COURSES).document(cleanCourseId)
    return try {
      val snap = docRef.get().await()
      if (!snap.exists()) return null
      snap.toCourseWithDocId()
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.GET, docRef.path)
      null
    }
  }

  private suspend fun fetchStudentEvaluations(studentUid: String): List<TeacherEvaluation> {
    return try {
      val querySnapshot =
        db.collection(COLLECTION_EVALUATIONS)
          .whereEqualTo("studentId", studentUid)
          .get()
          .await()
      querySnapshot
        .toObjects(
          TeacherEvaluation::class.java,
          DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
        )
        .sortedByDescending { it.submittedAt?.toDate()?.time ?: 0L }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.LIST, COLLECTION_EVALUATIONS)
      throw e
    }
  }

  private fun buildDashboardSummary(
    profile: UserProfile,
    faculty: Faculty?,
    department: Department?,
    activeSemester: Semester?,
    departmentTeachers: List<Teacher>,
    teacherById: Map<String, Teacher>,
    departmentCourses: List<Course>,
    courseById: Map<String, Course>,
    studentEvaluations: List<TeacherEvaluation>,
  ): StudentDashboardSummary {
    val allActiveTeachersMap = linkedMapOf<String, Teacher>()
    departmentTeachers.filter { it.isActive }.forEach { allActiveTeachersMap[it.id] = it }
    teacherById.values.filter { it.isActive }.forEach { allActiveTeachersMap[it.id] = it }

    // Eligible courses are active department courses matching student's year of study and semester
    // whose assigned teacher is active.
    val eligibleCourses =
      departmentCourses.filter { course ->
        val matchesStudent = CourseAssignmentOptions.isEligibleForStudent(course, profile)
        if (!matchesStudent) return@filter false
        val hasActiveTeacher = allActiveTeachersMap.containsKey(course.teacherId.trim())
        if (!hasActiveTeacher) {
          Log.w(
            TAG,
            "Hiding course '${course.courseCode}' (${course.id}): assigned teacherId='${course.teacherId}' was not found or is inactive.",
          )
        }
        hasActiveTeacher
      }

    // Students see only teachers assigned to their eligible courses.
    val eligibleTeacherIds = eligibleCourses.map { it.teacherId.trim() }.toSet()
    val availableTeachers =
      allActiveTeachersMap.values
        .filter { it.id in eligibleTeacherIds }
        .sortedBy { it.fullName }
    val activeTeachersMap = availableTeachers.associateBy { it.id }

    // Determine which eligible courses have already been evaluated by this student
    val evaluatedCourseSemesterKeys =
      studentEvaluations
        .map { "${it.teacherId}_${it.courseId}_${it.semesterId}" }
        .toSet()

    val semesterDisplayName =
      activeSemester?.let { "${it.name} (${it.academicYear})" } ?: "Current Academic Semester"

    val pendingEvaluations =
      eligibleCourses
        .filter { course ->
          val key = "${course.teacherId}_${course.id}_${course.semesterId}"
          !evaluatedCourseSemesterKeys.contains(key)
        }
        .mapNotNull { course ->
          val teacher = activeTeachersMap[course.teacherId] ?: return@mapNotNull null
          PendingCourseEvaluationItem(
            course = course,
            teacher = teacher,
            semesterName = semesterDisplayName,
          )
        }

    val completedCount = studentEvaluations.size
    val pendingCount = pendingEvaluations.size
    val totalTargetEvaluations = completedCount + pendingCount

    val progressFraction =
      if (totalTargetEvaluations > 0) {
        (completedCount.toFloat() / totalTargetEvaluations.toFloat()).coerceIn(0f, 1f)
      } else {
        0f
      }
    val progressPercent = (progressFraction * 100f).roundToInt().coerceIn(0, 100)

    val recentActivity =
      studentEvaluations.map { eval ->
        val teacherName =
          teacherById[eval.teacherId]?.fullName ?: "Instructor (${eval.teacherId})"
        val course = courseById[eval.courseId]
        RecentEvaluationActivityItem(
          evaluationId = eval.evaluationId.ifBlank { eval.id },
          teacherId = eval.teacherId,
          teacherName = teacherName,
          courseId = eval.courseId,
          courseCode = course?.courseCode ?: eval.courseId.uppercase(),
          courseName = course?.courseName ?: "Academic Course (${eval.courseId})",
          semesterId = eval.semesterId,
          academicYear = eval.academicYear,
          overallScore = eval.overallScore,
          comment = eval.comment,
          submittedAtMillis = eval.submittedAt?.toDate()?.time,
          status = eval.status,
        )
      }

    return StudentDashboardSummary(
      profile = profile,
      faculty = faculty,
      department = department,
      facultyDisplayName = WcuAcademicCatalogFallback.resolveFacultyName(faculty, profile.facultyId),
      departmentDisplayName =
        WcuAcademicCatalogFallback.resolveDepartmentName(department, profile.departmentId),
      activeSemester = activeSemester,
      totalAvailableTeachers = availableTeachers.size,
      availableTeachers = availableTeachers,
      totalEligibleCourses = eligibleCourses.size,
      pendingEvaluationsCount = pendingCount,
      completedEvaluationsCount = completedCount,
      evaluationProgressPercent = progressPercent,
      evaluationProgressFraction = progressFraction,
      pendingEvaluations = pendingEvaluations,
      recentEvaluationActivity = recentActivity,
    )
  }

  /**
   * Submits an immutable 6-category, 18-question teacher evaluation to `/evaluations/{evaluationId}`
   * where `evaluationId = "${studentUid}_${teacherId}_${courseId}_${semesterId}"`.
   *
   * Enforces:
   * - Active student profile (`role == "student"` and `isActive == true`)
   * - Course active and matching student's `departmentId` and selected `teacherId`
   * - All 18 rubric questions (`q_1`..`q_18`) rated 1..5 stars
   * - 6 category averages (`cat_1`..`cat_6`) and `overallScore` accurately calculated
   * - Duplicate evaluation submission prevention
   */
  private suspend fun fetchTeacherForSubmission(teacherId: String): Teacher? {
    val docRef = db.collection(COLLECTION_TEACHERS).document(teacherId)
    return try {
      val snap = docRef.get().await()
      if (!snap.exists()) return null
      snap.toTeacherWithDocId()
    } catch (e: CancellationException) {
      throw e
    } catch (e: FirebaseFirestoreException) {
      handleFirestoreError(e, OperationType.GET, docRef.path)
      throw formatEvaluationFirestoreException(e, "unable to verify assigned teacher '$teacherId'")
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.GET, docRef.path)
      throw e
    }
  }

  private suspend fun fetchCourseForSubmission(courseId: String): Course? {
    val docRef = db.collection(COLLECTION_COURSES).document(courseId)
    return try {
      val snap = docRef.get().await()
      if (!snap.exists()) return null
      snap.toCourseWithDocId()
    } catch (e: CancellationException) {
      throw e
    } catch (e: FirebaseFirestoreException) {
      handleFirestoreError(e, OperationType.GET, docRef.path)
      if (e.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) {
        throw SecurityException(
          "You do not have permission to evaluate course '$courseId'. Ensure it is active and assigned to your department, year of study, and semester.",
          e,
        )
      }
      throw formatEvaluationFirestoreException(e, "unable to verify course '$courseId'")
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.GET, docRef.path)
      throw e
    }
  }

  private fun formatEvaluationFirestoreException(
    e: FirebaseFirestoreException,
    context: String,
  ): Exception =
    when (e.code) {
      FirebaseFirestoreException.Code.PERMISSION_DENIED ->
        SecurityException(
          "Evaluation rejected by security rules ($context). Confirm your email is verified, registration is APPROVED, the teacher/course are active and assigned to your department, year, and semester, and you have not already submitted this evaluation.",
          e,
        )
      FirebaseFirestoreException.Code.ALREADY_EXISTS ->
        IllegalStateException(
          "Duplicate evaluation prevented: you have already submitted an evaluation for this course and semester.",
          e,
        )
      FirebaseFirestoreException.Code.UNAVAILABLE ->
        IllegalStateException(
          "Network error while submitting evaluation ($context). Please check your connection and try again.",
          e,
        )
      else ->
        IllegalStateException("Evaluation submission failed ($context): ${e.localizedMessage ?: e.code}", e)
    }

  suspend fun submitTeacherEvaluation(
    studentUid: String = requireUserId(),
    teacherId: String,
    courseId: String,
    questionRatings: Map<String, Int>,
    comment: String,
  ): Result<TeacherEvaluation> = runCatching {
    val cleanStudentUid = studentUid.trim()
    val cleanTeacherId = teacherId.trim()
    val cleanCourseId = courseId.trim()
    require(cleanStudentUid.isNotBlank()) { "Authenticated student UID is required." }
    require(cleanTeacherId.isNotBlank()) { "Teacher ID is required." }
    require(cleanCourseId.isNotBlank()) { "Course ID is required." }

    val trimmedComment = comment.trim().take(1000)
    val (categoryRatings, overallScore) =
      com.example.data.model.WcuEvaluationRubricCategories.computeScoresFromQuestionRatings(
        questionRatings
      )

    val profileSnap = db.collection(COLLECTION_USERS).document(cleanStudentUid).get().await()
    val profile =
      profileSnap.toObject(
        UserProfile::class.java,
        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
      ) ?: throw IllegalStateException("Student profile /users/$cleanStudentUid not found.")

    if (!profile.isActive || profile.role != UserProfile.ROLE_STUDENT) {
      throw SecurityException("Only active students can submit teacher evaluations.")
    }
    if (auth.currentUser?.isEmailVerified != true) {
      throw SecurityException(
        "Please verify your email address before submitting teacher evaluations."
      )
    }
    if (!profile.isRegistrationApproved) {
      throw SecurityException(
        "Your academic registration (${profile.normalizedRegistrationStatus}) must be APPROVED by an administrator before submitting teacher evaluations."
      )
    }

    val course =
      fetchCourseForSubmission(cleanCourseId)
        ?: throw SecurityException(
          "Course '$cleanCourseId' was not found or is not assigned to your department, year of study, and semester."
        )
    if (!course.isActive) {
      throw IllegalStateException("Course '${course.courseCode}' is not currently active.")
    }
    if (course.departmentId.trim() != profile.departmentId.trim()) {
      throw SecurityException(
        "Department mismatch: you can only evaluate courses assigned to your department (${profile.departmentId.trim()})."
      )
    }
    if (!CourseAssignmentOptions.isEligibleForStudent(course, profile)) {
      throw SecurityException(
        "Eligibility mismatch: course '${course.courseCode}' is assigned to ${CourseAssignmentOptions.formatYearLabel(course.yearOfStudy)} / ${CourseAssignmentOptions.resolveCourseSemesterLabel(course)}, which does not match your profile (${CourseAssignmentOptions.formatYearLabel(profile.yearOfStudy)} / ${CourseAssignmentOptions.normalizeSemesterLabel(profile.semester)})."
      )
    }
    if (course.teacherId.trim() != cleanTeacherId) {
      throw IllegalArgumentException(
        "Instructor mismatch: teacher '$cleanTeacherId' is not assigned to course '${course.courseCode}'."
      )
    }
    val assignedTeacher =
      fetchTeacherForSubmission(cleanTeacherId)
        ?: throw IllegalArgumentException("Assigned teacher '$cleanTeacherId' was not found.")
    if (!assignedTeacher.isActive) {
      throw IllegalStateException("Assigned teacher '${assignedTeacher.fullName}' is not currently active.")
    }

    val activeSemesters = fetchActiveSemesters()
    val targetSemester = resolveSemesterForCourse(activeSemesters, course)
    if (targetSemester != null && !targetSemester.isEvaluationOpen) {
      throw IllegalStateException("The evaluation window for ${targetSemester.name} is currently closed.")
    }

    val semesterId =
      course.semesterId.trim().ifBlank { targetSemester?.id?.trim().orEmpty().ifBlank { "sem_current" } }
    val academicYear =
      course.academicYear.trim().ifBlank { targetSemester?.academicYear?.trim().orEmpty().ifBlank { "2026/27" } }
    val resolvedFacultyId = profile.facultyId.trim().ifBlank { assignedTeacher.facultyId.trim() }
    val resolvedDepartmentId = profile.departmentId.trim()

    require(resolvedFacultyId.length in 1..80) {
      "Student faculty information is missing. Contact your administrator before submitting evaluations."
    }
    require(semesterId.length in 1..80) { "Course semester ID is invalid for evaluation submission." }
    require(academicYear.length in 4..30) { "Course academic year is invalid for evaluation submission." }

    val evaluationId =
      TeacherEvaluation.buildCompositeId(
        studentUid = cleanStudentUid,
        teacherId = cleanTeacherId,
        courseId = cleanCourseId,
        semesterId = semesterId,
      )
    require(evaluationId.length in 1..128 && evaluationId.matches(Regex("^[a-zA-Z0-9_\\-]+$"))) {
      "Evaluation identifier contains invalid characters or exceeds maximum length (128)."
    }

    // Verify no duplicate evaluation exists for this student + teacher + course + semester
    val existingEvaluations = fetchStudentEvaluations(cleanStudentUid)
    if (existingEvaluations.any { it.evaluationId == evaluationId || it.id == evaluationId }) {
      throw IllegalStateException(
        "Duplicate evaluation prevented: you have already evaluated ${course.courseCode} for this semester."
      )
    }

    val docRef = db.collection(COLLECTION_EVALUATIONS).document(evaluationId)
    val payload =
      mapOf(
        "evaluationId" to evaluationId,
        "studentId" to cleanStudentUid,
        "teacherId" to cleanTeacherId,
        "courseId" to cleanCourseId,
        "departmentId" to resolvedDepartmentId,
        "facultyId" to resolvedFacultyId,
        "semesterId" to semesterId,
        "academicYear" to academicYear,
        "categoryRatings" to categoryRatings,
        "questionRatings" to questionRatings,
        "overallScore" to overallScore,
        "comment" to trimmedComment,
        "submittedAt" to com.google.firebase.firestore.FieldValue.serverTimestamp(),
        "status" to TeacherEvaluation.STATUS_SUBMITTED,
      )

    try {
      docRef.set(payload).await()
    } catch (e: CancellationException) {
      throw e
    } catch (e: FirebaseFirestoreException) {
      handleFirestoreError(e, OperationType.CREATE, docRef.path)
      throw formatEvaluationFirestoreException(e, "${course.courseCode} / ${assignedTeacher.fullName}")
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.CREATE, docRef.path)
      throw e
    }

    TeacherEvaluation(
      id = evaluationId,
      evaluationId = evaluationId,
      studentId = cleanStudentUid,
      teacherId = cleanTeacherId,
      courseId = cleanCourseId,
      departmentId = resolvedDepartmentId,
      facultyId = resolvedFacultyId,
      semesterId = semesterId,
      academicYear = academicYear,
      categoryRatings = categoryRatings,
      questionRatings = questionRatings,
      overallScore = overallScore,
      comment = trimmedComment,
      submittedAt = com.google.firebase.Timestamp.now(),
      status = TeacherEvaluation.STATUS_SUBMITTED,
    )
  }

  companion object {
    private const val TAG = "StudentDashboard"
    const val COLLECTION_USERS = "users"
    const val COLLECTION_FACULTIES = "faculties"
    const val COLLECTION_DEPARTMENTS = "departments"
    const val COLLECTION_TEACHERS = "teachers"
    const val COLLECTION_COURSES = "courses"
    const val COLLECTION_SEMESTERS = "semesters"
    const val COLLECTION_EVALUATIONS = "evaluations"
  }
}
