package com.example.data.remote

import android.util.Log
import com.example.data.model.AdminAccountRecord
import com.example.data.model.UserProfile
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.auth.FirebaseAuthUserCollisionException
import com.google.firebase.auth.userProfileChangeRequest
import com.google.firebase.functions.FirebaseFunctions
import com.google.firebase.functions.FirebaseFunctionsException
import java.security.SecureRandom
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await

data class DepartmentAdminProvisioningResult(
  val record: AdminAccountRecord,
  val authAccountCreated: Boolean,
  val passwordResetEmailSent: Boolean = true,
  val passwordResetError: String? = null,
)

/**
 * Thrown when the `provisionDepartmentAdmin` Cloud Function is not deployed or unreachable
 * (for example, on a Spark-plan Firebase project where Cloud Functions cannot be deployed).
 */
class BackendFunctionUnavailableException(
  message: String,
  cause: Throwable? = null,
) : IllegalStateException(message, cause)

interface DepartmentAdminProvisioningGateway {
  suspend fun provisionDepartmentAdmin(
    fullName: String,
    email: String,
    facultyId: String,
    departmentId: String,
  ): DepartmentAdminProvisioningResult
}

sealed interface SecondaryAuthProvisionOutcome {
  data class Created(
    val uid: String,
    val rollbackDelete: suspend () -> Unit,
    val sendPasswordResetAndSignOut: suspend () -> Result<Unit>,
  ) : SecondaryAuthProvisionOutcome

  data object EmailAlreadyInUse : SecondaryAuthProvisionOutcome
}

interface SecondaryAuthAccountCreator {
  suspend fun createAuthAccountWithoutReplacingSession(
    email: String,
    displayName: String,
  ): SecondaryAuthProvisionOutcome
}

/**
 * Creates a Firebase Authentication Email/Password account using an isolated secondary
 * [FirebaseApp] instance so the active Super Admin's primary [FirebaseAuth] session is NEVER
 * signed out or replaced. Works on the Firebase Spark ($0/month) plan without Cloud Functions.
 */
class SecondaryFirebaseAuthAccountCreator(
  private val secondaryAuthProvider: () -> FirebaseAuth = { getOrCreateSecondaryAuth() },
) : SecondaryAuthAccountCreator {

  override suspend fun createAuthAccountWithoutReplacingSession(
    email: String,
    displayName: String,
  ): SecondaryAuthProvisionOutcome {
    val normalizedEmail = email.trim().lowercase()
    val cleanDisplayName = displayName.trim()
    val secondaryAuth =
      try {
        secondaryAuthProvider()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        val msg = "Secondary FirebaseApp Auth initialization failed: ${e::class.java.simpleName}: ${e.localizedMessage ?: e.message}"
        Log.e(TAG, msg, e)
        throw IllegalStateException(msg, e)
      }

    // Ensure the isolated secondary session starts clean without touching primary Auth
    runCatching { secondaryAuth.signOut() }

    val tempPassword = generateSecureTemporaryPassword()

    val authResult =
      try {
        secondaryAuth.createUserWithEmailAndPassword(normalizedEmail, tempPassword).await()
      } catch (e: CancellationException) {
        throw e
      } catch (_: FirebaseAuthUserCollisionException) {
        runCatching { secondaryAuth.signOut() }
        return SecondaryAuthProvisionOutcome.EmailAlreadyInUse
      } catch (e: FirebaseAuthException) {
        runCatching { secondaryAuth.signOut() }
        val detail = "Auth ${e.errorCode}: ${e.localizedMessage ?: e.message ?: "Authentication error"}"
        Log.e(TAG, "createUserWithEmailAndPassword failed — $detail", e)
        throw IllegalStateException(detail, e)
      } catch (e: Exception) {
        runCatching { secondaryAuth.signOut() }
        val detail = "${e::class.java.simpleName}: ${e.localizedMessage ?: e.message ?: "Unknown Auth error"}"
        Log.e(TAG, "createUserWithEmailAndPassword failed — $detail", e)
        throw IllegalStateException(detail, e)
      }

    val createdUser =
      authResult.user
        ?: run {
          runCatching { secondaryAuth.signOut() }
          throw IllegalStateException(
            "Firebase Authentication did not return a user record for $normalizedEmail."
          )
        }

    // Set display name best-effort without failing provisioning if profile update throws
    runCatching {
      val profileUpdates = userProfileChangeRequest { this.displayName = cleanDisplayName }
      createdUser.updateProfile(profileUpdates).await()
    }.onFailure { e ->
      Log.w(TAG, "Display name update failed for ${createdUser.uid}: ${e.localizedMessage ?: e.message}")
    }

    return SecondaryAuthProvisionOutcome.Created(
      uid = createdUser.uid,
      rollbackDelete = {
        try {
          createdUser.delete().await()
          Log.w(TAG, "Rolled back newly created Auth user ${createdUser.uid} after Firestore failure.")
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          Log.e(
            TAG,
            "Failed to roll back Auth user ${createdUser.uid}: ${e::class.java.simpleName}: ${e.localizedMessage ?: e.message}",
            e,
          )
        } finally {
          runCatching { secondaryAuth.signOut() }
        }
      },
      sendPasswordResetAndSignOut = {
        try {
          secondaryAuth.sendPasswordResetEmail(normalizedEmail).await()
          Result.success(Unit)
        } catch (e: CancellationException) {
          throw e
        } catch (e: FirebaseAuthException) {
          val detail = "Auth ${e.errorCode}: ${e.localizedMessage ?: e.message ?: "Password reset failed"}"
          Log.e(TAG, "sendPasswordResetEmail failed for $normalizedEmail — $detail", e)
          Result.failure(IllegalStateException(detail, e))
        } catch (e: Exception) {
          val detail = "${e::class.java.simpleName}: ${e.localizedMessage ?: e.message ?: "Password reset failed"}"
          Log.e(TAG, "sendPasswordResetEmail failed for $normalizedEmail — $detail", e)
          Result.failure(IllegalStateException(detail, e))
        } finally {
          runCatching { secondaryAuth.signOut() }
        }
      },
    )
  }

  companion object {
    const val SECONDARY_APP_NAME = "wcu_admin_provisioner"
    private const val TAG = "AdminProvision"
    private val secureRandom = SecureRandom()
    private const val UPPER = "ABCDEFGHJKLMNPQRSTUVWXYZ"
    private const val LOWER = "abcdefghijkmnopqrstuvwxyz"
    private const val DIGITS = "23456789"
    private const val SYMBOLS = "!@#$%^&*-_=+"
    private const val ALL_CHARS = UPPER + LOWER + DIGITS + SYMBOLS

    fun getOrCreateSecondaryAuth(primaryApp: FirebaseApp = FirebaseApp.getInstance()): FirebaseAuth {
      synchronized(this) {
        val options = primaryApp.options
        require(options.apiKey.isNotBlank() && options.projectId.orEmpty().isNotBlank()) {
          "Primary FirebaseApp options are missing apiKey or projectId; cannot initialize secondary Auth."
        }
        val appContext = primaryApp.applicationContext
        val existing =
          FirebaseApp.getApps(appContext).firstOrNull { it.name == SECONDARY_APP_NAME }
        val secondaryApp =
          existing ?: FirebaseApp.initializeApp(appContext, options, SECONDARY_APP_NAME)
        return FirebaseAuth.getInstance(secondaryApp)
      }
    }

    private fun generateSecureTemporaryPassword(): String {
      val chars = CharArray(24)
      chars[0] = UPPER[secureRandom.nextInt(UPPER.length)]
      chars[1] = LOWER[secureRandom.nextInt(LOWER.length)]
      chars[2] = DIGITS[secureRandom.nextInt(DIGITS.length)]
      chars[3] = SYMBOLS[secureRandom.nextInt(SYMBOLS.length)]
      for (i in 4 until chars.size) {
        chars[i] = ALL_CHARS[secureRandom.nextInt(ALL_CHARS.length)]
      }
      // Fisher-Yates shuffle with SecureRandom
      for (i in chars.lastIndex downTo 1) {
        val j = secureRandom.nextInt(i + 1)
        val tmp = chars[i]
        chars[i] = chars[j]
        chars[j] = tmp
      }
      return String(chars)
    }
  }
}

/**
 * Invokes the privileged `provisionDepartmentAdmin` Firebase Cloud Function (Admin SDK)
 * when deployed on a Blaze project. Throws [BackendFunctionUnavailableException] if the
 * callable function is not deployed so the repository can fall back cleanly on Spark.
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
        throw BackendFunctionUnavailableException(
          e.localizedMessage
            ?: "Unable to reach the administrator provisioning Cloud Function.",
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
      FirebaseFunctionsException.Code.UNAVAILABLE,
      FirebaseFunctionsException.Code.UNIMPLEMENTED,
      FirebaseFunctionsException.Code.INTERNAL,
      FirebaseFunctionsException.Code.UNKNOWN,
      FirebaseFunctionsException.Code.DEADLINE_EXCEEDED ->
        BackendFunctionUnavailableException(
          "Administrator provisioning Cloud Function (provisionDepartmentAdmin) is not deployed.",
          e,
        )
      else ->
        BackendFunctionUnavailableException(
          serverMessage.ifBlank {
            "Administrator provisioning Cloud Function is unavailable (${e.code})."
          },
          e,
        )
    }
  }

  companion object {
    const val FUNCTION_PROVISION_DEPARTMENT_ADMIN = "provisionDepartmentAdmin"
  }
}
