package com.example.data.model

import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp

@IgnoreExtraProperties
data class UserProfile(
  @DocumentId val id: String = "",
  val uid: String = "",
  val fullName: String = "",
  val email: String = "",
  val studentId: String = "",
  val role: String = ROLE_STUDENT,
  val facultyId: String = "",
  val departmentId: String = "",
  val yearOfStudy: Int = 1,
  val academicYear: String = "",
  val semester: String = "",
  val registrationStatus: String = STATUS_PENDING,
  val rejectionReason: String = "",
  @field:JvmField val isActive: Boolean = true,
  @ServerTimestamp val createdAt: Timestamp? = null,
  @ServerTimestamp val updatedAt: Timestamp? = null,
) {
  val isSuperAdminRole: Boolean
    get() = (role == ROLE_SUPER_ADMIN || role == ROLE_ADMIN) && isActive

  val isDepartmentAdminRole: Boolean
    get() =
      role == ROLE_DEPARTMENT_ADMIN &&
        isActive &&
        facultyId.isNotBlank() &&
        departmentId.isNotBlank()

  val isAdminRole: Boolean
    get() = isSuperAdminRole || isDepartmentAdminRole

  val isStudentRole: Boolean
    get() = role == ROLE_STUDENT && isActive

  val normalizedRegistrationStatus: String
    get() =
      when (registrationStatus.trim().uppercase()) {
        STATUS_APPROVED -> STATUS_APPROVED
        STATUS_REJECTED -> STATUS_REJECTED
        else -> STATUS_PENDING
      }

  val isRegistrationPending: Boolean
    get() = normalizedRegistrationStatus == STATUS_PENDING

  val isRegistrationApproved: Boolean
    get() = normalizedRegistrationStatus == STATUS_APPROVED

  val isRegistrationRejected: Boolean
    get() = normalizedRegistrationStatus == STATUS_REJECTED

  companion object {
    const val ROLE_STUDENT = "student"
    const val ROLE_ADMIN = "admin"
    const val ROLE_SUPER_ADMIN = "super_admin"
    const val ROLE_DEPARTMENT_ADMIN = "department_admin"

    const val STATUS_PENDING = "PENDING"
    const val STATUS_APPROVED = "APPROVED"
    const val STATUS_REJECTED = "REJECTED"

    const val WCU_EMAIL_DOMAIN = "@wcu.edu.et"
    const val GMAIL_EMAIL_DOMAIN = "@gmail.com"
    val ALLOWED_STUDENT_EMAIL_DOMAINS = setOf(WCU_EMAIL_DOMAIN, GMAIL_EMAIL_DOMAIN)
    private val STUDENT_EMAIL_REGEX =
      Regex("^[a-z0-9](?:[a-z0-9._+-]*[a-z0-9])?@(wcu\\.edu\\.et|gmail\\.com)$")

    val VALID_REGISTRATION_STATUSES = setOf(STATUS_PENDING, STATUS_APPROVED, STATUS_REJECTED)

    fun isAllowedStudentEmail(email: String): Boolean {
      val trimmed = email.trim().lowercase()
      if (trimmed.length < 11 || trimmed.length > 160 || trimmed.contains("..")) return false
      return STUDENT_EMAIL_REGEX.matches(trimmed)
    }

    fun isWcuUniversityEmail(email: String): Boolean = isAllowedStudentEmail(email)
  }
}
