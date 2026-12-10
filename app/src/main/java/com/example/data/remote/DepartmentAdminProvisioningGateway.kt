package com.example.data.remote

import com.example.data.model.AdminAccountRecord
import com.example.data.model.UserProfile
import com.google.firebase.functions.FirebaseFunctions
import com.google.firebase.functions.FirebaseFunctionsException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await

data class DepartmentAdminProvisioningResult(
  val record: AdminAccountRecord,
  val authAccountCreated: Boolean,
)

interface DepartmentAdminProvisioningGateway {
  suspend fun provisionDepartmentAdmin(
    fullName: String,
    email: String,
    facultyId: String,
    departmentId: String,
  ): DepartmentAdminProvisioningResult
}

/**
 * Invokes the privileged `provisionDepartmentAdmin` Firebase Cloud Function (Admin SDK)
 * so Firebase Authentication accounts are created/resolved and linked to `/admins/{uid}`
 * strictly on the backend without manual UID entry or client-side Admin privileges.
 */
class FirebaseFunctionsDepartmentAdminProvisioningGateway(
  private val functionsProvider: () -> FirebaseFunctions = { FirebaseFunctions.getInstance() },
) : DepartmentAdminProvisioningGateway {

  override suspend fun provisionDepartmentAdmin(
    fullName: String,
    email: String,
    facultyId: String,
    departmentId: String,
  ): DepartmentAdminProvisioningResult {
    val cleanName = fullName.trim()
    val normalizedEmail = email.trim().lowercase()
    val cleanFacultyId = facultyId.trim()
    val cleanDepartmentId = departmentId.trim()

    val payload =
      hashMapOf(
        "fullName" to cleanName,
        "email" to normalizedEmail,
        "facultyId" to cleanFacultyId,
        "departmentId" to cleanDepartmentId,
      )

    val callableResult =
      try {
        functionsProvider()
          .getHttpsCallable(FUNCTION_PROVISION_DEPARTMENT_ADMIN)
          .call(payload)
          .await()
      } catch (e: CancellationException) {
        throw e
      } catch (e: FirebaseFunctionsException) {
        throw mapFunctionsException(e)
      } catch (e: Exception) {
        throw IllegalStateException(
          e.localizedMessage
            ?: "Unable to reach the administrator provisioning backend. Please verify network connectivity and backend deployment.",
          e,
        )
      }

    val rawData =
      callableResult.getData() as? Map<*, *>
        ?: throw IllegalStateException(
          "Invalid response received from the administrator provisioning backend."
        )

    val resolvedUid = (rawData["uid"] as? String)?.trim().orEmpty()
    if (resolvedUid.isBlank()) {
      throw IllegalStateException(
        "Administrator provisioning backend did not return a valid Firebase Auth UID."
      )
    }

    val resolvedEmail =
      (rawData["email"] as? String)?.trim()?.lowercase().orEmpty().ifBlank { normalizedEmail }
    val resolvedName = (rawData["fullName"] as? String)?.trim().orEmpty().ifBlank { cleanName }
    val resolvedRole =
      (rawData["role"] as? String)?.trim().orEmpty().ifBlank { UserProfile.ROLE_DEPARTMENT_ADMIN }
    val resolvedFacultyId =
      (rawData["facultyId"] as? String)?.trim().orEmpty().ifBlank { cleanFacultyId }
    val resolvedDepartmentId =
      (rawData["departmentId"] as? String)?.trim().orEmpty().ifBlank { cleanDepartmentId }
    val isActive = (rawData["isActive"] as? Boolean) ?: true
    val createdBy = (rawData["createdBy"] as? String)?.trim().orEmpty()
    val authAccountCreated = (rawData["authAccountCreated"] as? Boolean) ?: false

    val record =
      AdminAccountRecord(
        uid = resolvedUid,
        fullName = resolvedName,
        email = resolvedEmail,
        role = resolvedRole,
        facultyId = resolvedFacultyId,
        departmentId = resolvedDepartmentId,
        isActive = isActive,
        createdBy = createdBy,
      )

    return DepartmentAdminProvisioningResult(
      record = record,
      authAccountCreated = authAccountCreated,
    )
  }

  private fun mapFunctionsException(e: FirebaseFunctionsException): Exception {
    val serverMessage = e.message?.trim().orEmpty()
    return when (e.code) {
      FirebaseFunctionsException.Code.UNAUTHENTICATED,
      FirebaseFunctionsException.Code.PERMISSION_DENIED ->
        SecurityException(
          serverMessage.ifBlank {
            "Access denied: Only an authenticated, active Super Admin can create administrators."
          },
          e,
        )
      FirebaseFunctionsException.Code.ALREADY_EXISTS ->
        IllegalStateException(
          serverMessage.ifBlank {
            "An administrator account with this email already exists."
          },
          e,
        )
      FirebaseFunctionsException.Code.INVALID_ARGUMENT,
      FirebaseFunctionsException.Code.FAILED_PRECONDITION ->
        IllegalArgumentException(
          serverMessage.ifBlank {
            "Administrator details could not be validated by the server."
          },
          e,
        )
      FirebaseFunctionsException.Code.NOT_FOUND,
      FirebaseFunctionsException.Code.UNAVAILABLE ->
        IllegalStateException(
          "Administrator provisioning backend service (provisionDepartmentAdmin) is unavailable or not yet deployed. Ensure Cloud Functions are deployed on a Blaze-enabled Firebase project and try again.",
          e,
        )
      else ->
        IllegalStateException(
          serverMessage.ifBlank {
            "Failed to create administrator on the backend (${e.code})."
          },
          e,
        )
    }
  }

  companion object {
    const val FUNCTION_PROVISION_DEPARTMENT_ADMIN = "provisionDepartmentAdmin"
  }
}
