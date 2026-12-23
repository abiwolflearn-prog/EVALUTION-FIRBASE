package com.example.data.repository

import com.example.base.FirestoreEmulatorTestBase
import com.example.data.model.UserProfile
import com.google.firebase.auth.FirebaseAuthInvalidCredentialsException
import com.google.firebase.auth.FirebaseAuthUserCollisionException
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestoreException
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class UserProfileRepositoryRuleTest : FirestoreEmulatorTestBase() {

  @Before
  fun seedBaselineCatalog() = runBlocking {
    val docs =
      listOf(
        "faculties/fac_eng_tech" to mapOf("id" to "fac_eng_tech", "name" to "College of Engineering and Technology", "description" to "CET", "isActive" to true),
        "faculties/fac_med_health" to mapOf("id" to "fac_med_health", "name" to "College of Medicine and Health Sciences", "description" to "CMHS", "isActive" to true),
        "faculties/fac_bus_econ" to mapOf("id" to "fac_bus_econ", "name" to "College of Business and Economics", "description" to "CBE", "isActive" to true),
        "departments/dep_se" to mapOf("id" to "dep_se", "name" to "Software Engineering", "facultyId" to "fac_eng_tech", "description" to "SE", "isActive" to true),
        "departments/dep_cs" to mapOf("id" to "dep_cs", "name" to "Computer Science", "facultyId" to "fac_eng_tech", "description" to "CS", "isActive" to true),
        "departments/dep_nurs" to mapOf("id" to "dep_nurs", "name" to "Comprehensive Nursing", "facultyId" to "fac_med_health", "description" to "Nursing", "isActive" to true),
        "departments/dep_acct" to mapOf("id" to "dep_acct", "name" to "Accounting and Finance", "facultyId" to "fac_bus_econ", "description" to "Accounting", "isActive" to true),
      )
    withContext(Dispatchers.IO) {
      val writes = org.json.JSONArray()
      for ((path, data) in docs) {
        val fields = org.json.JSONObject()
        for ((k, v) in data) {
          when (v) {
            is String -> fields.put(k, org.json.JSONObject().put("stringValue", v))
            is Boolean -> fields.put(k, org.json.JSONObject().put("booleanValue", v))
          }
        }
        writes.put(
          org.json.JSONObject().put(
            "update",
            org.json.JSONObject()
              .put("name", "projects/$PROJECT_ID/databases/$databaseId/documents/$path")
              .put("fields", fields),
          )
        )
      }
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
      conn.outputStream.use { it.write(org.json.JSONObject().put("writes", writes).toString().toByteArray(Charsets.UTF_8)) }
      val code = conn.responseCode
      if (code !in 200..299) {
        val err = conn.errorStream?.bufferedReader()?.readText().orEmpty()
        conn.disconnect()
        error("Failed to seed baseline catalog in emulator (HTTP $code): $err")
      }
      conn.disconnect()
    }
  }

  @Test
  fun `1 firebase initialization configures named database and auth`() {
    assertNotNull(firestore)
    assertNotNull(auth)
    assertTrue(databaseId.isNotBlank())
  }

  @Test
  fun `2 student registration creates Firestore user profile with student role`() = runBlocking {
    val uniqueEmail = "student_${UUID.randomUUID().toString().take(8)}@wcu.edu.et"
    val uid = signInTestUser(uniqueEmail)
    val repository = UserProfileRepository(firestore, auth)

    val createResult =
      withTimeout(DEFAULT_TIMEOUT_MS) {
        repository.createStudentProfile(
          fullName = "Abebe Kebede",
          email = uniqueEmail,
          studentId = "WCU/1420/16",
          facultyId = "fac_eng_tech",
          departmentId = "dep_se",
          yearOfStudy = 3,
        )
      }

    assertTrue("Expected registration profile creation to succeed", createResult.isSuccess)
    val profile = createResult.getOrThrow()
    assertEquals(uid, profile.uid)
    assertEquals("Abebe Kebede", profile.fullName)
    assertEquals("WCU/1420/16", profile.studentId)
    assertEquals(UserProfile.ROLE_STUDENT, profile.role)
    assertEquals(UserProfile.STATUS_PENDING, profile.registrationStatus)
    assertEquals(UserProfileRepository.DEFAULT_ACADEMIC_YEAR, profile.academicYear)
    assertEquals(UserProfileRepository.DEFAULT_SEMESTER, profile.semester)
    assertTrue(profile.isActive)
  }

  @Test
  fun `3 duplicate email registration is rejected by Firebase Auth`() = runBlocking {
    val duplicateEmail = "dup_${UUID.randomUUID().toString().take(8)}@wcu.edu.et"
    withContext(Dispatchers.IO) {
      withTimeout(DEFAULT_TIMEOUT_MS) {
        auth.createUserWithEmailAndPassword(duplicateEmail, DEFAULT_PASSWORD).await()
      }
    }

    try {
      withContext(Dispatchers.IO) {
        withTimeout(DEFAULT_TIMEOUT_MS) {
          auth.createUserWithEmailAndPassword(duplicateEmail, DEFAULT_PASSWORD).await()
        }
      }
      fail("Expected FirebaseAuthUserCollisionException on duplicate email registration")
    } catch (e: FirebaseAuthUserCollisionException) {
      assertNotNull(e.message)
    }
  }

  @Test
  fun `4 valid login and 9 authentication persistence across repository reads`() = runBlocking {
    val email = "login_${UUID.randomUUID().toString().take(8)}@wcu.edu.et"
    val uid = signInTestUser(email)
    val repository = UserProfileRepository(firestore, auth)

    withTimeout(DEFAULT_TIMEOUT_MS) {
      repository.createStudentProfile(
        fullName = "Hanna Tadesse",
        email = email,
        studentId = "WCU/2048/16",
        facultyId = "fac_med_health",
        departmentId = "dep_nurs",
        yearOfStudy = 2,
      ).getOrThrow()
    }

    // Sign out and sign back in with valid credentials
    auth.signOut()
    withContext(Dispatchers.IO) {
      withTimeout(DEFAULT_TIMEOUT_MS) {
        auth.signInWithEmailAndPassword(email, DEFAULT_PASSWORD).await()
      }
    }

    assertNotNull("Expected currentUser session to persist", auth.currentUser)
    assertEquals(uid, auth.currentUser?.uid)

    val fetched =
      withTimeout(DEFAULT_TIMEOUT_MS) {
        repository.getUserProfile(uid).getOrThrow()
      }
    assertNotNull(fetched)
    assertEquals("Hanna Tadesse", fetched?.fullName)
    assertEquals("WCU/2048/16", fetched?.studentId)
  }

  @Test
  fun `5 invalid password and 6 invalid email are rejected`() = runBlocking {
    val email = "valid_${UUID.randomUUID().toString().take(8)}@wcu.edu.et"
    signInTestUser(email, "CorrectPass123!")
    auth.signOut()

    // 5. Invalid password
    try {
      withContext(Dispatchers.IO) {
        withTimeout(DEFAULT_TIMEOUT_MS) {
          auth.signInWithEmailAndPassword(email, "WrongPassword999!").await()
        }
      }
      fail("Expected invalid password login to fail")
    } catch (e: FirebaseAuthInvalidCredentialsException) {
      assertNotNull(e.message)
    }

    // 6. Invalid email format
    try {
      withContext(Dispatchers.IO) {
        withTimeout(DEFAULT_TIMEOUT_MS) {
          auth.signInWithEmailAndPassword("not-an-email-address", DEFAULT_PASSWORD).await()
        }
      }
      fail("Expected malformed email login to fail")
    } catch (e: FirebaseAuthInvalidCredentialsException) {
      assertNotNull(e.message)
    }
  }

  @Test
  fun `7 password reset and 8 email verification execute against Firebase Auth`() = runBlocking {
    val email = "verify_${UUID.randomUUID().toString().take(8)}@wcu.edu.et"
    signInTestUser(email)

    val currentUser = checkNotNull(auth.currentUser)
    withContext(Dispatchers.IO) {
      withTimeout(DEFAULT_TIMEOUT_MS) {
        currentUser.sendEmailVerification().await()
        auth.sendPasswordResetEmail(email).await()
      }
    }
    assertEquals(email, currentUser.email)
  }

  @Test
  fun `10 logout clears session and unauthenticated Firestore access is denied`() = runBlocking {
    val email = "logout_${UUID.randomUUID().toString().take(8)}@wcu.edu.et"
    val uid = signInTestUser(email)
    val repository = UserProfileRepository(firestore, auth)

    withTimeout(DEFAULT_TIMEOUT_MS) {
      repository.createStudentProfile(
        fullName = "Dawit Bekele",
        email = email,
        studentId = "WCU/3010/16",
        facultyId = "fac_bus_econ",
        departmentId = "dep_acct",
        yearOfStudy = 4,
      ).getOrThrow()
    }

    auth.signOut()

    try {
      withTimeout(FLOW_TIMEOUT_MS) {
        firestore.collection("users").document(uid).get().await()
      }
      fail("Expected PERMISSION_DENIED when reading profile after logout")
    } catch (e: Exception) {
      val fsEx = checkNotNull(e.unwrapFirestoreException()) { "Expected FirebaseFirestoreException, got $e" }
      assertEquals(FirebaseFirestoreException.Code.PERMISSION_DENIED, fsEx.code)
    }
  }

  @Test
  fun `11 unauthorized admin access is rejected and 12 student role escalation is prevented`() =
    runBlocking {
      val email = "student_no_admin_${UUID.randomUUID().toString().take(8)}@wcu.edu.et"
      val uid = signInTestUser(email)
      val repository = UserProfileRepository(firestore, auth)

      // Attempt to directly create a document with role = 'admin' in Firestore
      try {
        withTimeout(DEFAULT_TIMEOUT_MS) {
          firestore
            .collection("users")
            .document(uid)
            .set(
              mapOf(
                "uid" to uid,
                "fullName" to "Escalation Attempt",
                "email" to email,
                "studentId" to "WCU/9999/16",
                "role" to UserProfile.ROLE_ADMIN,
                "facultyId" to "fac_eng_tech",
                "departmentId" to "dep_cs",
                "yearOfStudy" to 3,
                "isActive" to true,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp(),
              )
            )
            .await()
        }
        fail("Expected PERMISSION_DENIED when student attempts to self-assign admin role on create")
      } catch (e: Exception) {
        val fsEx = checkNotNull(e.unwrapFirestoreException())
        assertEquals(FirebaseFirestoreException.Code.PERMISSION_DENIED, fsEx.code)
      }

      // Create valid student profile
      withTimeout(DEFAULT_TIMEOUT_MS) {
        repository.createStudentProfile(
          fullName = "Meron Hailu",
          email = email,
          studentId = "WCU/5120/16",
          facultyId = "fac_eng_tech",
          departmentId = "dep_cs",
          yearOfStudy = 3,
        ).getOrThrow()
      }

      // Verify student is NOT authorized as admin
      val isAdmin =
        withTimeout(DEFAULT_TIMEOUT_MS) {
          repository.verifyAdminAuthorization().getOrThrow()
        }
      assertFalse("Regular student must not pass admin verification", isAdmin)

      // Attempt to escalate role to 'admin' via update
      try {
        withTimeout(DEFAULT_TIMEOUT_MS) {
          firestore
            .collection("users")
            .document(uid)
            .update(
              mapOf(
                "role" to UserProfile.ROLE_ADMIN,
                "updatedAt" to FieldValue.serverTimestamp(),
              )
            )
            .await()
        }
        fail("Expected PERMISSION_DENIED when student attempts to escalate role on update")
      } catch (e: Exception) {
        val fsEx = checkNotNull(e.unwrapFirestoreException())
        assertEquals(FirebaseFirestoreException.Code.PERMISSION_DENIED, fsEx.code)
      }
    }

  @Test
  fun `13 firestore cross-user access restrictions enforce PII isolation`() = runBlocking {
    val aliceEmail = "alice_${UUID.randomUUID().toString().take(8)}@wcu.edu.et"
    val bobEmail = "bob_${UUID.randomUUID().toString().take(8)}@wcu.edu.et"

    val aliceUid = signInTestUser(aliceEmail)
    val aliceRepo = UserProfileRepository(firestore, auth)
    withTimeout(DEFAULT_TIMEOUT_MS) {
      aliceRepo.createStudentProfile(
        fullName = "Alice WCU",
        email = aliceEmail,
        studentId = "WCU/1111/16",
        facultyId = "fac_eng_tech",
        departmentId = "dep_se",
        yearOfStudy = 3,
      ).getOrThrow()
    }

    // Observe Alice's own profile succeeds
    val observedAlice =
      withTimeout(FLOW_TIMEOUT_MS) {
        aliceRepo.observeUserProfile(aliceUid).first { it != null }
      }
    assertEquals("Alice WCU", observedAlice?.fullName)

    // Switch to Bob and attempt to read Alice's profile
    signInTestUser(bobEmail)
    val bobRepo = UserProfileRepository(firestore, auth)

    val crossReadResult =
      withTimeout(DEFAULT_TIMEOUT_MS) {
        bobRepo.getUserProfile(aliceUid)
      }
    assertTrue("Expected cross-user read to fail", crossReadResult.isFailure)
    val fsEx = checkNotNull(crossReadResult.exceptionOrNull()?.unwrapFirestoreException())
    assertEquals(FirebaseFirestoreException.Code.PERMISSION_DENIED, fsEx.code)
  }

  @Test
  fun `14 student allowed email enforcement self-approval block admin reject student resubmit and admin approve`() =
    runBlocking {
      // 1. Validate allowed (@wcu.edu.et, @gmail.com) vs rejected domains & invalid formats
      assertTrue(UserProfile.isAllowedStudentEmail("student@gmail.com"))
      assertTrue(UserProfile.isAllowedStudentEmail("student@wcu.edu.et"))
      assertTrue(UserProfile.isAllowedStudentEmail("Student.Name+1@GMAIL.COM"))
      assertTrue(UserProfile.isAllowedStudentEmail("a@gmail.com"))
      assertFalse(UserProfile.isAllowedStudentEmail("student@yahoo.com"))
      assertFalse(UserProfile.isAllowedStudentEmail("student@hotmail.com"))
      assertFalse(UserProfile.isAllowedStudentEmail("not-an-email"))
      assertFalse(UserProfile.isAllowedStudentEmail("@gmail.com"))
      assertFalse(UserProfile.isAllowedStudentEmail(".student@gmail.com"))
      assertFalse(UserProfile.isAllowedStudentEmail("student.@gmail.com"))
      assertFalse(UserProfile.isAllowedStudentEmail("student..name@gmail.com"))
      assertFalse(UserProfile.isAllowedStudentEmail("student name@gmail.com"))
      assertFalse(UserProfile.isAllowedStudentEmail("student@gmail.com.evil.com"))
      assertFalse(UserProfile.isAllowedStudentEmail("student@mail.gmail.com"))
      assertFalse(UserProfile.isAllowedStudentEmail("student@wcu.edu.et.evil.com"))

      val userRepo = UserProfileRepository(firestore, auth)

      // 1b. Non-allowed domains (@yahoo.com, @hotmail.com) and invalid formats must be rejected by repo and rules
      val yahooEmail = "student_${UUID.randomUUID().toString().take(8)}@yahoo.com"
      signInTestUser(yahooEmail)
      val yahooResult =
        withTimeout(DEFAULT_TIMEOUT_MS) {
          userRepo.createStudentProfile(
            fullName = "External Yahoo User",
            email = yahooEmail,
            studentId = "WCU/8001/16",
            facultyId = "fac_eng_tech",
            departmentId = "dep_se",
            yearOfStudy = 2,
            academicYear = "2026/27",
            semester = "Semester I",
          )
        }
      assertTrue("@yahoo.com student email must be rejected", yahooResult.isFailure)

      val hotmailEmail = "student_${UUID.randomUUID().toString().take(8)}@hotmail.com"
      signInTestUser(hotmailEmail)
      val hotmailResult =
        withTimeout(DEFAULT_TIMEOUT_MS) {
          userRepo.createStudentProfile(
            fullName = "External Hotmail User",
            email = hotmailEmail,
            studentId = "WCU/8002/16",
            facultyId = "fac_eng_tech",
            departmentId = "dep_se",
            yearOfStudy = 2,
            academicYear = "2026/27",
            semester = "Semester I",
          )
        }
      assertTrue("@hotmail.com student email must be rejected", hotmailResult.isFailure)

      // 1c. Valid @gmail.com student registers -> succeeds with status PENDING, supports login, verification & reset
      val gmailStudentEmail = "student_${UUID.randomUUID().toString().take(8)}@gmail.com"
      val gmailUid = signInVerifiedTestUser(gmailStudentEmail)
      val gmailProfile =
        withTimeout(DEFAULT_TIMEOUT_MS) {
          userRepo
            .createStudentProfile(
              fullName = "Gmail Student",
              email = gmailStudentEmail,
              studentId = "WCU/8101/16",
              facultyId = "fac_eng_tech",
              departmentId = "dep_se",
              yearOfStudy = 2,
              academicYear = "2026/27",
              semester = "Semester I",
            )
            .getOrThrow()
        }
      assertEquals(gmailUid, gmailProfile.uid)
      assertEquals(gmailStudentEmail, gmailProfile.email)
      assertEquals(UserProfile.STATUS_PENDING, gmailProfile.registrationStatus)
      withContext(Dispatchers.IO) {
        withTimeout(DEFAULT_TIMEOUT_MS) {
          auth.currentUser!!.sendEmailVerification().await()
          auth.sendPasswordResetEmail(gmailStudentEmail).await()
        }
      }
      auth.signOut()
      withContext(Dispatchers.IO) {
        withTimeout(DEFAULT_TIMEOUT_MS) {
          auth.signInWithEmailAndPassword(gmailStudentEmail, DEFAULT_PASSWORD).await()
        }
      }
      assertEquals(gmailUid, auth.currentUser?.uid)

      // 2. Valid @wcu.edu.et student registers -> status defaults to PENDING
      val studentEmail = "lifecycle_${UUID.randomUUID().toString().take(8)}@wcu.edu.et"
      val studentUid = signInVerifiedTestUser(studentEmail)
      val created =
        withTimeout(DEFAULT_TIMEOUT_MS) {
          userRepo
            .createStudentProfile(
              fullName = "Selamawit Bekele",
              email = studentEmail,
              studentId = "WCU/8821/16",
              facultyId = "fac_eng_tech",
              departmentId = "dep_se",
              yearOfStudy = 3,
              academicYear = "2026/27",
              semester = "Semester I",
            )
            .getOrThrow()
        }
      assertEquals(UserProfile.STATUS_PENDING, created.registrationStatus)

      // 3. Student cannot self-approve in Firestore
      try {
        withTimeout(DEFAULT_TIMEOUT_MS) {
          firestore
            .collection("users")
            .document(studentUid)
            .update(
              mapOf(
                "registrationStatus" to UserProfile.STATUS_APPROVED,
                "updatedAt" to FieldValue.serverTimestamp(),
              )
            )
            .await()
        }
        fail("Expected PERMISSION_DENIED when student attempts to self-approve")
      } catch (e: Exception) {
        val fsEx = checkNotNull(e.unwrapFirestoreException())
        assertEquals(FirebaseFirestoreException.Code.PERMISSION_DENIED, fsEx.code)
      }

      // 4. Super Admin rejects student with reason
      signInVerifiedAdminTestUser(TEST_SUPER_ADMIN_EMAIL)
      val adminRepo = AdminManagementRepository(firestore, auth)
      val superAdminRecord = checkNotNull(userRepo.resolveAdminAccountRecord().getOrThrow())
      val rejected =
        withTimeout(DEFAULT_TIMEOUT_MS) {
          adminRepo
            .reviewStudentAcademicRegistration(
              studentUid = studentUid,
              approve = false,
              rejectionReason = "Incorrect semester selected",
              adminRecord = superAdminRecord,
            )
            .getOrThrow()
        }
      assertEquals(UserProfile.STATUS_REJECTED, rejected.registrationStatus)
      assertEquals("Incorrect semester selected", rejected.rejectionReason)

      // 5. Rejected student corrects and resubmits academic info -> status resets to PENDING
      signInVerifiedTestUser(studentEmail)
      val resubmitted =
        withTimeout(DEFAULT_TIMEOUT_MS) {
          userRepo
            .resubmitRejectedAcademicProfile(
              fullName = "Selamawit Bekele",
              studentId = "WCU/8821/17",
              facultyId = "fac_eng_tech",
              departmentId = "dep_se",
              yearOfStudy = 3,
              academicYear = "2026/27",
              semester = "Semester II",
            )
            .getOrThrow()
        }
      assertEquals(UserProfile.STATUS_PENDING, resubmitted.registrationStatus)
      assertEquals("", resubmitted.rejectionReason)
      assertEquals("Semester II", resubmitted.semester)
      assertEquals("WCU/8821/17", resubmitted.studentId)

      // 6. Super Admin approves student -> status becomes APPROVED
      signInVerifiedAdminTestUser(TEST_SUPER_ADMIN_EMAIL)
      val approved =
        withTimeout(DEFAULT_TIMEOUT_MS) {
          adminRepo
            .reviewStudentAcademicRegistration(
              studentUid = studentUid,
              approve = true,
              adminRecord = superAdminRecord,
            )
            .getOrThrow()
        }
      assertEquals(UserProfile.STATUS_APPROVED, approved.registrationStatus)
      assertEquals("", approved.rejectionReason)
    }

  private companion object {
    const val DEFAULT_TIMEOUT_MS = 5000L
    const val FLOW_TIMEOUT_MS = 3000L
  }
}
