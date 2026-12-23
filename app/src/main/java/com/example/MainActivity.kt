package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Login
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MarkEmailRead
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.School
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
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
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.credentials.CredentialManager
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.auth.GoogleCredentialAuthHelper
import com.example.data.model.Department
import com.example.data.model.Faculty
import com.example.data.model.UserProfile
import com.example.ui.auth.AuthSessionState
import com.example.ui.auth.AuthViewModel
import com.example.ui.auth.RoleAccessGuard
import com.example.ui.auth.WcuSplashScreen
import com.example.ui.navigation.AdminNavigationGraph
import com.example.ui.navigation.AuthNavigationGraph
import com.example.ui.navigation.StudentNavigationGraph
import com.example.ui.navigation.WcuRoutes
import com.example.ui.theme.MyApplicationTheme
import com.example.ui.theme.WcuBlue100
import com.example.ui.theme.WcuGold500
import com.example.ui.theme.WcuNavy800
import com.example.ui.theme.WcuNavy900
import com.example.ui.theme.WcuWhite
import com.google.firebase.Firebase
import com.google.firebase.auth.auth

enum class Phase1Screen {
  WELCOME,
  LOGIN,
  REGISTER,
  FORGOT_PASSWORD,
  ARCHITECTURE,
}

private val EVALUATION_PILLARS = listOf(
  "01" to "Teaching Quality",
  "02" to "Communication Skills",
  "03" to "Punctuality & Preparation",
  "04" to "Course Management",
  "05" to "Student Support",
  "06" to "Professionalism & Ethics",
)

internal val WCU_SEMESTER_OPTIONS = listOf("Semester I", "Semester II", "Summer")

private val PHASE2_FILES = listOf(
  "app/google-services.json" to "Provisioned Firebase Android config (project: gen-lang-client-0559010770)",
  "app/src/main/res/values/firebase_applet_config.xml" to "Provisioned Firestore enterprise database ID",
  "firebase-blueprint.json & firestore.rules" to "Zero-trust Firestore Security Rules enforcing student role & PII isolation",
  "app/src/main/java/com/example/data/model/UserProfile.kt" to "Firestore UserProfile model (@DocumentId, @ServerTimestamp, defaults)",
  "app/src/main/java/com/example/data/repository/UserProfileRepository.kt" to "Named-database Firestore repository with structured error logging",
  "app/src/main/java/com/example/auth/GoogleCredentialAuthHelper.kt" to "Google Sign-In & Sign-Out via Jetpack Credential Manager",
  "app/src/main/java/com/example/ui/auth/AuthViewModel.kt" to "Centralized Auth state management & role verification",
  "app/src/test/java/com/example/data/repository/UserProfileRepositoryRuleTest.kt" to "Robolectric + Emulator integration tests for all 13 security scenarios",
)

class MainActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    setContent {
      val systemDark = isSystemInDarkTheme()
      var isDarkOverride by rememberSaveable { mutableStateOf<Boolean?>(null) }
      val useDark = isDarkOverride ?: systemDark

      MyApplicationTheme(darkTheme = useDark, dynamicColor = false) {
        WcuPhase2AppRoot(
          isDark = useDark,
          onToggleDark = { isDarkOverride = !useDark },
        )
      }
    }
  }
}

@Composable
fun WcuPhase2AppRoot(
  isDark: Boolean,
  onToggleDark: () -> Unit,
  authViewModel: AuthViewModel = viewModel(factory = AuthViewModel.Factory),
) {
  val context = LocalContext.current
  val coroutineScope = rememberCoroutineScope()
  val credentialManager = remember(context) { CredentialManager.create(context) }

  val sessionState by authViewModel.sessionState.collectAsStateWithLifecycle()
  val isBusy by authViewModel.isBusy.collectAsStateWithLifecycle()
  val feedbackBanner by authViewModel.feedbackBanner.collectAsStateWithLifecycle()
  val clearCredentialSignal by authViewModel.clearCredentialSignal.collectAsStateWithLifecycle()
  val activeFaculties by authViewModel.activeFaculties.collectAsStateWithLifecycle()
  val activeDepartments by authViewModel.activeDepartments.collectAsStateWithLifecycle()
  val isLoadingFaculties by authViewModel.isLoadingFaculties.collectAsStateWithLifecycle()
  val isLoadingDepartments by authViewModel.isLoadingDepartments.collectAsStateWithLifecycle()
  val catalogError by authViewModel.catalogError.collectAsStateWithLifecycle()

  LaunchedEffect(clearCredentialSignal) {
    if (clearCredentialSignal > 0L) {
      GoogleCredentialAuthHelper.signOut(
        credentialManager = credentialManager,
        scope = coroutineScope,
      )
    }
  }

  when (val state = sessionState) {
    AuthSessionState.Loading -> {
      WcuSplashScreen()
    }

    is AuthSessionState.NeedsStudentEmailVerification -> {
      StudentEmailVerificationGateScreen(
        email = state.email,
        profile = state.profile,
        isBusy = isBusy,
        isDark = isDark,
        onToggleDark = onToggleDark,
        feedbackBanner = feedbackBanner,
        onClearBanner = authViewModel::clearBanner,
        onCheckVerification = authViewModel::refreshEmailVerificationStatus,
        onResendVerification = authViewModel::sendEmailVerification,
        onSignOut = {
          authViewModel.signOutCurrentSession()
          authViewModel.setSuccessBanner("Signed out safely.")
        },
      )
    }

    is AuthSessionState.AuthenticatedStudent -> {
      if (RoleAccessGuard.canAccessStudentGraph(state)) {
        key(state.profile.uid) {
          StudentNavigationGraph(
            profile = state.profile,
            emailVerified = state.emailVerified,
            isDark = isDark,
            onToggleDark = onToggleDark,
            feedbackBanner = feedbackBanner,
            onClearBanner = authViewModel::clearBanner,
            onSendVerification = authViewModel::sendEmailVerification,
            onSignOut = {
              authViewModel.signOutCurrentSession()
              GoogleCredentialAuthHelper.signOut(
                credentialManager = credentialManager,
                scope = coroutineScope,
                onSignOutComplete = {
                  authViewModel.setSuccessBanner("You have signed out safely.")
                },
              )
            },
          )
        }
      } else {
        StudentEmailVerificationGateScreen(
          email = state.profile.email,
          profile = state.profile,
          isBusy = isBusy,
          isDark = isDark,
          onToggleDark = onToggleDark,
          feedbackBanner = feedbackBanner,
          onClearBanner = authViewModel::clearBanner,
          onCheckVerification = authViewModel::refreshEmailVerificationStatus,
          onResendVerification = authViewModel::sendEmailVerification,
          onSignOut = authViewModel::signOutCurrentSession,
        )
      }
    }

    is AuthSessionState.AuthenticatedAdmin -> {
      if (RoleAccessGuard.canAccessAdminGraph(state)) {
        key(state.profile.uid, state.adminRecord.role, state.adminRecord.departmentId) {
          AdminNavigationGraph(
            profile = state.profile,
            adminRecord = state.adminRecord,
            emailVerified = state.emailVerified,
            isDark = isDark,
            onToggleDark = onToggleDark,
            feedbackBanner = feedbackBanner,
            onClearBanner = authViewModel::clearBanner,
            onSignOut = {
              authViewModel.signOutCurrentSession()
              GoogleCredentialAuthHelper.signOut(
                credentialManager = credentialManager,
                scope = coroutineScope,
                onSignOutComplete = {
                  authViewModel.setSuccessBanner("Administrator session signed out.")
                },
              )
            },
          )
        }
      }
    }

    is AuthSessionState.NeedsStudentOnboarding -> {
      AuthNavigationGraph(
        isDark = isDark,
        onToggleDark = onToggleDark,
        startDestination = WcuRoutes.ROUTE_STUDENT_REGISTRATION,
        onboardingState = state,
        isBusy = isBusy,
        feedbackBanner = feedbackBanner,
        onClearBanner = authViewModel::clearBanner,
        onAdminEmailLogin = authViewModel::loginAdminWithEmailAndPassword,
        onStudentEmailLogin = authViewModel::loginStudentWithEmailAndPassword,
        onStudentEmailRegister = authViewModel::registerStudentWithEmailAndPassword,
        onCompleteRegistration = authViewModel::completeStudentRegistration,
        onSendPasswordReset = authViewModel::sendPasswordResetEmail,
        faculties = activeFaculties,
        departments = activeDepartments,
        isLoadingFaculties = isLoadingFaculties,
        isLoadingDepartments = isLoadingDepartments,
        catalogError = catalogError,
        onLoadFaculties = authViewModel::loadRegistrationFaculties,
        onSelectFaculty = authViewModel::loadRegistrationDepartments,
      )
    }

    AuthSessionState.Unauthenticated -> {
      AuthNavigationGraph(
        isDark = isDark,
        onToggleDark = onToggleDark,
        startDestination = WcuRoutes.ROUTE_WELCOME,
        onboardingState = null,
        isBusy = isBusy,
        feedbackBanner = feedbackBanner,
        onClearBanner = authViewModel::clearBanner,
        onAdminEmailLogin = authViewModel::loginAdminWithEmailAndPassword,
        onStudentEmailLogin = authViewModel::loginStudentWithEmailAndPassword,
        onStudentEmailRegister = authViewModel::registerStudentWithEmailAndPassword,
        onCompleteRegistration = authViewModel::completeStudentRegistration,
        onSendPasswordReset = authViewModel::sendPasswordResetEmail,
        faculties = activeFaculties,
        departments = activeDepartments,
        isLoadingFaculties = isLoadingFaculties,
        isLoadingDepartments = isLoadingDepartments,
        catalogError = catalogError,
        onLoadFaculties = authViewModel::loadRegistrationFaculties,
        onSelectFaculty = authViewModel::loadRegistrationDepartments,
      )
    }
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StudentEmailVerificationGateScreen(
  email: String,
  profile: UserProfile?,
  isBusy: Boolean,
  isDark: Boolean,
  onToggleDark: () -> Unit,
  feedbackBanner: Pair<Boolean, String>?,
  onClearBanner: () -> Unit,
  onCheckVerification: () -> Unit,
  onResendVerification: () -> Unit,
  onSignOut: () -> Unit,
) {
  Scaffold(
    modifier = Modifier
      .fillMaxSize()
      .testTag("student_email_verification_gate_screen"),
    contentWindowInsets = WindowInsets.safeDrawing,
    topBar = {
      TopAppBar(
        title = {
          Column {
            Text(
              text = "Verify Institutional Email",
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.Bold,
              color = WcuWhite,
            )
            Text(
              text = "Firebase Email Verification Required",
              style = MaterialTheme.typography.labelSmall,
              color = WcuBlue100,
            )
          }
        },
        actions = {
          IconButton(onClick = onToggleDark) {
            Icon(
              imageVector = if (isDark) Icons.Default.LightMode else Icons.Default.DarkMode,
              contentDescription = stringResource(R.string.switch_theme),
              tint = WcuWhite,
            )
          }
          IconButton(
            onClick = onSignOut,
            modifier = Modifier.testTag("verify_gate_top_sign_out_button"),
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
    Box(
      modifier = Modifier
        .fillMaxSize()
        .padding(innerPadding),
      contentAlignment = Alignment.TopCenter,
    ) {
      LazyColumn(
        modifier = Modifier
          .fillMaxWidth()
          .widthIn(max = 600.dp)
          .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
      ) {
        item { Spacer(modifier = Modifier.height(4.dp)) }

        item {
          WcuUniversityBanner(
            title = "Confirm Your Student Email",
            subtitle = "Verify email ownership before accessing your Student Dashboard",
          )
        }

        if (feedbackBanner != null) {
          item {
            FeedbackBannerCard(
              isError = feedbackBanner.first,
              message = feedbackBanner.second,
              onDismiss = onClearBanner,
            )
          }
        }

        item {
          Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
          ) {
            Column(
              modifier = Modifier.padding(18.dp),
              verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
              Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
              ) {
                Icon(
                  imageVector = Icons.Default.MarkEmailRead,
                  contentDescription = null,
                  tint = MaterialTheme.colorScheme.primary,
                )
                Text(
                  text = "Verification Link Sent",
                  style = MaterialTheme.typography.titleMedium,
                  fontWeight = FontWeight.Bold,
                )
              }
              Text(
                text = "We sent a Firebase verification link to:",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
              Text(
                text = email,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
              )
              Text(
                text = "1. Open your Wachemo University email inbox (check Spam/Junk if needed).\n2. Click the verification link sent by Firebase.\n3. Return here and tap 'I Have Verified My Email — Continue'.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )

              if (profile != null) {
                Surface(
                  color = MaterialTheme.colorScheme.surfaceVariant,
                  shape = RoundedCornerShape(12.dp),
                  modifier = Modifier.fillMaxWidth(),
                ) {
                  Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                  ) {
                    Text(
                      text = "Saved Registration Summary",
                      style = MaterialTheme.typography.labelMedium,
                      fontWeight = FontWeight.Bold,
                    )
                    Text(
                      text = "${profile.fullName} • ${profile.studentId}",
                      style = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                      text = "Academic Year: ${profile.academicYear.ifBlank { "2026/27" }} • ${profile.semester.ifBlank { "Semester I" }} • Status: ${profile.normalizedRegistrationStatus}",
                      style = MaterialTheme.typography.labelSmall,
                      color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                  }
                }
              }

              Button(
                onClick = onCheckVerification,
                enabled = !isBusy,
                modifier = Modifier
                  .fillMaxWidth()
                  .height(50.dp)
                  .testTag("verify_email_continue_button"),
                shape = RoundedCornerShape(12.dp),
              ) {
                if (isBusy) {
                  CircularProgressIndicator(
                    modifier = Modifier.size(22.dp),
                    color = MaterialTheme.colorScheme.onPrimary,
                    strokeWidth = 2.dp,
                  )
                } else {
                  Icon(Icons.Default.Refresh, contentDescription = null)
                  Spacer(modifier = Modifier.width(8.dp))
                  Text("I Have Verified My Email — Continue")
                }
              }

              OutlinedButton(
                onClick = onResendVerification,
                enabled = !isBusy,
                modifier = Modifier
                  .fillMaxWidth()
                  .height(48.dp)
                  .testTag("verify_email_resend_button"),
                shape = RoundedCornerShape(12.dp),
              ) {
                Icon(Icons.Default.MarkEmailRead, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Resend Verification Email")
              }

              OutlinedButton(
                onClick = onSignOut,
                enabled = !isBusy,
                modifier = Modifier
                  .fillMaxWidth()
                  .height(48.dp)
                  .testTag("verify_email_sign_out_button"),
                shape = RoundedCornerShape(12.dp),
              ) {
                Icon(Icons.AutoMirrored.Filled.Logout, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Sign Out")
              }
            }
          }
        }

        item { Spacer(modifier = Modifier.height(16.dp)) }
      }
    }
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WcuUnauthenticatedShell(
  isDark: Boolean,
  onToggleDark: () -> Unit,
  initialScreen: Phase1Screen,
  onboardingState: AuthSessionState.NeedsStudentOnboarding?,
  isBusy: Boolean,
  feedbackBanner: Pair<Boolean, String>?,
  onClearBanner: () -> Unit,
  onAdminEmailLogin: (String, String) -> Unit = { _, _ -> },
  onStudentEmailLogin: (String, String) -> Unit = { _, _ -> },
  onStudentEmailRegister: (String, String, String, String, String, String, String, Int, String, String) -> Unit = { _, _, _, _, _, _, _, _, _, _ -> },
  onCompleteRegistration: (String, String, String, String, String, Int, String, String) -> Unit,
  onSendPasswordReset: (String, String) -> Unit,
) {
  var currentScreen by rememberSaveable(initialScreen) { mutableStateOf(initialScreen) }
  var loginRole by rememberSaveable { mutableStateOf(UserProfile.ROLE_STUDENT) }

  if (currentScreen != Phase1Screen.WELCOME) {
    BackHandler { currentScreen = Phase1Screen.WELCOME }
  }

  Scaffold(
    modifier = Modifier.fillMaxSize(),
    contentWindowInsets = WindowInsets.safeDrawing,
    topBar = {
      TopAppBar(
        navigationIcon = {
          if (currentScreen != Phase1Screen.WELCOME) {
            IconButton(
              onClick = { currentScreen = Phase1Screen.WELCOME },
              modifier = Modifier.testTag("nav_back_button"),
            ) {
              Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = "Back",
                tint = WcuWhite,
              )
            }
          }
        },
        title = {
          Column {
            Text(
              text = when (currentScreen) {
                Phase1Screen.WELCOME -> stringResource(R.string.university_name)
                Phase1Screen.LOGIN -> "Sign In"
                Phase1Screen.REGISTER -> "Student Registration"
                Phase1Screen.FORGOT_PASSWORD -> "Reset Password"
                Phase1Screen.ARCHITECTURE -> "Phase 2 Firebase Auth & Rules"
              },
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.Bold,
              color = WcuWhite,
            )
            Text(
              text = when (currentScreen) {
                Phase1Screen.WELCOME -> "Firebase Auth & Cloud Firestore Connected"
                Phase1Screen.LOGIN -> "Email/Password & Role Verification"
                Phase1Screen.REGISTER -> "Creates Verified /users/{uid} Profile"
                Phase1Screen.FORGOT_PASSWORD -> "Firebase Password Recovery"
                Phase1Screen.ARCHITECTURE -> "Zero-Trust Firestore Security Rules"
              },
              style = MaterialTheme.typography.labelSmall,
              color = WcuBlue100,
            )
          }
        },
        actions = {
          IconButton(
            onClick = onToggleDark,
            modifier = Modifier.testTag("theme_toggle_button"),
          ) {
            Icon(
              imageVector = if (isDark) Icons.Default.LightMode else Icons.Default.DarkMode,
              contentDescription = stringResource(R.string.switch_theme),
              tint = WcuWhite,
            )
          }
        },
        colors = TopAppBarDefaults.topAppBarColors(containerColor = WcuNavy900),
      )
    },
    bottomBar = {
      NavigationBar {
        NavigationBarItem(
          selected = currentScreen == Phase1Screen.WELCOME,
          onClick = { currentScreen = Phase1Screen.WELCOME },
          icon = { Icon(Icons.Default.Home, contentDescription = "Welcome") },
          label = { Text("Welcome") },
          modifier = Modifier.testTag("tab_welcome"),
        )
        NavigationBarItem(
          selected = currentScreen == Phase1Screen.LOGIN || currentScreen == Phase1Screen.FORGOT_PASSWORD,
          onClick = { currentScreen = Phase1Screen.LOGIN },
          icon = { Icon(Icons.AutoMirrored.Filled.Login, contentDescription = "Login") },
          label = { Text("Login") },
          modifier = Modifier.testTag("tab_login"),
        )
        NavigationBarItem(
          selected = currentScreen == Phase1Screen.REGISTER,
          onClick = { currentScreen = Phase1Screen.REGISTER },
          icon = { Icon(Icons.Default.PersonAdd, contentDescription = "Register") },
          label = { Text("Register") },
          modifier = Modifier.testTag("tab_register"),
        )
      }
    },
  ) { innerPadding ->
    Box(
      modifier = Modifier
        .fillMaxSize()
        .padding(innerPadding),
      contentAlignment = Alignment.TopCenter,
    ) {
      when (currentScreen) {
        Phase1Screen.WELCOME -> WelcomePreviewScreen(
          onStudentLogin = {
            loginRole = UserProfile.ROLE_STUDENT
            currentScreen = Phase1Screen.LOGIN
          },
          onStudentRegister = { currentScreen = Phase1Screen.REGISTER },
          onAdminLogin = {
            loginRole = UserProfile.ROLE_ADMIN
            currentScreen = Phase1Screen.LOGIN
          },
        )

        Phase1Screen.LOGIN -> LoginPreviewScreen(
          selectedRole = loginRole,
          isBusy = isBusy,
          feedbackBanner = feedbackBanner,
          onClearBanner = onClearBanner,
          onRoleChange = { loginRole = it },
          onAdminEmailLogin = onAdminEmailLogin,
          onStudentEmailLogin = onStudentEmailLogin,
          onForgotPassword = {
            onClearBanner()
            currentScreen = Phase1Screen.FORGOT_PASSWORD
          },
          onGoToRegister = { currentScreen = Phase1Screen.REGISTER },
        )

        Phase1Screen.REGISTER -> RegisterPreviewScreen(
          onboardingState = onboardingState,
          isBusy = isBusy,
          feedbackBanner = feedbackBanner,
          onClearBanner = onClearBanner,
          onStudentEmailRegister = onStudentEmailRegister,
          onSubmitProfile = onCompleteRegistration,
          onBackToLogin = {
            loginRole = UserProfile.ROLE_STUDENT
            currentScreen = Phase1Screen.LOGIN
          },
        )

        Phase1Screen.FORGOT_PASSWORD -> ForgotPasswordPreviewScreen(
          selectedRole = loginRole,
          isBusy = isBusy,
          feedbackBanner = feedbackBanner,
          onClearBanner = onClearBanner,
          onSendPasswordReset = { email -> onSendPasswordReset(email, loginRole) },
          onBackToLogin = {
            onClearBanner()
            currentScreen = Phase1Screen.LOGIN
          },
        )

        Phase1Screen.ARCHITECTURE -> Phase2ArchitectureScreen()
      }
    }
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AuthenticatedStudentDashboard(
  profile: UserProfile,
  emailVerified: Boolean,
  isDark: Boolean,
  onToggleDark: () -> Unit,
  feedbackBanner: Pair<Boolean, String>?,
  onClearBanner: () -> Unit,
  onSendVerification: () -> Unit,
  onSignOut: () -> Unit,
) {
  var showLogoutDialog by rememberSaveable { mutableStateOf(false) }

  if (showLogoutDialog) {
    AlertDialog(
      onDismissRequest = { showLogoutDialog = false },
      title = { Text("Confirm Sign Out") },
      text = {
        Text("Are you sure you want to sign out of your Wachemo University Student Portal session?")
      },
      confirmButton = {
        Button(
          onClick = {
            showLogoutDialog = false
            onSignOut()
          },
          modifier = Modifier.testTag("confirm_logout_button"),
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

  Scaffold(
    modifier = Modifier.fillMaxSize(),
    contentWindowInsets = WindowInsets.safeDrawing,
    topBar = {
      TopAppBar(
        title = {
          Column {
            Text(
              text = "WCU Student Portal",
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.Bold,
              color = WcuWhite,
            )
            Text(
              text = "${profile.studentId} • Verified Student Session",
              style = MaterialTheme.typography.labelSmall,
              color = WcuBlue100,
            )
          }
        },
        actions = {
          IconButton(onClick = onToggleDark) {
            Icon(
              imageVector = if (isDark) Icons.Default.LightMode else Icons.Default.DarkMode,
              contentDescription = stringResource(R.string.switch_theme),
              tint = WcuWhite,
            )
          }
          IconButton(
            onClick = { showLogoutDialog = true },
            modifier = Modifier.testTag("student_logout_button"),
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
    LazyColumn(
      modifier = Modifier
        .fillMaxSize()
        .padding(innerPadding)
        .padding(horizontal = 16.dp),
      verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
      item { Spacer(modifier = Modifier.height(4.dp)) }

      item {
        WcuUniversityBanner(
          title = "Welcome, ${profile.fullName}",
          subtitle = "Authenticated Student Profile (/users/${profile.uid.take(8)}...)",
        )
      }

      if (feedbackBanner != null) {
        item {
          FeedbackBannerCard(
            isError = feedbackBanner.first,
            message = feedbackBanner.second,
            onDismiss = onClearBanner,
          )
        }
      }

      item {
        Card(
          modifier = Modifier.fillMaxWidth(),
          shape = RoundedCornerShape(16.dp),
        ) {
          Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              Icon(
                imageVector = Icons.Default.VerifiedUser,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
              )
              Text(
                text = "Firestore Student Profile Record",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
              )
            }
            Text("UID: ${profile.uid}", style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
            Text("Full Name: ${profile.fullName}", style = MaterialTheme.typography.bodyMedium)
            Text("Student ID: ${profile.studentId}", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            Text("Email: ${profile.email}", style = MaterialTheme.typography.bodyMedium)
            Text("Role: ${profile.role.uppercase()} (Locked by Firestore Security Rules)", style = MaterialTheme.typography.bodySmall)
            Text("Faculty ID: ${profile.facultyId} • Department ID: ${profile.departmentId}", style = MaterialTheme.typography.bodySmall)
            Text("Year of Study: Year ${profile.yearOfStudy} • Active: ${profile.isActive}", style = MaterialTheme.typography.bodySmall)
          }
        }
      }

      if (!emailVerified) {
        item {
          Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(
              containerColor = MaterialTheme.colorScheme.secondaryContainer,
            ),
          ) {
            Column(
              modifier = Modifier.padding(16.dp),
              verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              Text(
                text = "Email Verification",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
              )
              Text(
                text = "Verify your institutional email address to receive evaluation notifications.",
                style = MaterialTheme.typography.bodySmall,
              )
              OutlinedButton(
                onClick = onSendVerification,
                modifier = Modifier.testTag("send_email_verification_button"),
              ) {
                Icon(Icons.Default.MarkEmailRead, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Send Verification Email")
              }
            }
          }
        }
      }

      item {
        OutlinedButton(
          onClick = { showLogoutDialog = true },
          modifier = Modifier
            .fillMaxWidth()
            .height(48.dp)
            .testTag("student_sign_out_Action_button"),
          shape = RoundedCornerShape(12.dp),
        ) {
          Icon(Icons.AutoMirrored.Filled.Logout, contentDescription = null)
          Spacer(modifier = Modifier.width(8.dp))
          Text("Sign Out of Student Portal")
        }
      }

      item { Spacer(modifier = Modifier.height(16.dp)) }
    }
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AuthenticatedAdminDashboard(
  profile: UserProfile,
  emailVerified: Boolean,
  isDark: Boolean,
  onToggleDark: () -> Unit,
  feedbackBanner: Pair<Boolean, String>?,
  onClearBanner: () -> Unit,
  onSignOut: () -> Unit,
) {
  var showLogoutDialog by rememberSaveable { mutableStateOf(false) }

  if (showLogoutDialog) {
    AlertDialog(
      onDismissRequest = { showLogoutDialog = false },
      title = { Text("Confirm Administrator Sign Out") },
      text = {
        Text("Sign out of the Wachemo University Administrator Portal?")
      },
      confirmButton = {
        Button(
          onClick = {
            showLogoutDialog = false
            onSignOut()
          },
          modifier = Modifier.testTag("confirm_admin_logout_button"),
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

  Scaffold(
    modifier = Modifier.fillMaxSize(),
    contentWindowInsets = WindowInsets.safeDrawing,
    topBar = {
      TopAppBar(
        title = {
          Column {
            Text(
              text = "WCU Administrator Console",
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.Bold,
              color = WcuWhite,
            )
            Text(
              text = "Verified Admin Role (${profile.email})",
              style = MaterialTheme.typography.labelSmall,
              color = WcuGold500,
            )
          }
        },
        actions = {
          IconButton(onClick = onToggleDark) {
            Icon(
              imageVector = if (isDark) Icons.Default.LightMode else Icons.Default.DarkMode,
              contentDescription = stringResource(R.string.switch_theme),
              tint = WcuWhite,
            )
          }
          IconButton(
            onClick = { showLogoutDialog = true },
            modifier = Modifier.testTag("admin_logout_button"),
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
    LazyColumn(
      modifier = Modifier
        .fillMaxSize()
        .padding(innerPadding)
        .padding(horizontal = 16.dp),
      verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
      item { Spacer(modifier = Modifier.height(4.dp)) }

      item {
        WcuUniversityBanner(
          title = "Administrator Portal: ${profile.fullName}",
          subtitle = "Role Verified via Firestore /admins Registry & Token Verification",
        )
      }

      if (feedbackBanner != null) {
        item {
          FeedbackBannerCard(
            isError = feedbackBanner.first,
            message = feedbackBanner.second,
            onDismiss = onClearBanner,
          )
        }
      }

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
              text = "Verified Administrator Session",
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.Bold,
            )
            Text("UID: ${profile.uid}", style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
            Text("Email: ${profile.email} (Verified: $emailVerified)", style = MaterialTheme.typography.bodyMedium)
            Text("Role: ${profile.role.uppercase()}", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
          }
        }
      }

      item {
        OutlinedButton(
          onClick = { showLogoutDialog = true },
          modifier = Modifier
            .fillMaxWidth()
            .height(48.dp),
          shape = RoundedCornerShape(12.dp),
        ) {
          Icon(Icons.AutoMirrored.Filled.Logout, contentDescription = null)
          Spacer(modifier = Modifier.width(8.dp))
          Text("Sign Out of Administrator Portal")
        }
      }
    }
  }
}

@Composable
fun FeedbackBannerCard(
  isError: Boolean,
  message: String,
  onDismiss: () -> Unit,
) {
  Card(
    modifier = Modifier.fillMaxWidth(),
    colors = CardDefaults.cardColors(
      containerColor = if (isError) {
        MaterialTheme.colorScheme.errorContainer
      } else {
        MaterialTheme.colorScheme.primaryContainer
      },
    ),
    shape = RoundedCornerShape(12.dp),
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(14.dp),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(
        text = message,
        style = MaterialTheme.typography.bodySmall,
        color = if (isError) {
          MaterialTheme.colorScheme.onErrorContainer
        } else {
          MaterialTheme.colorScheme.onPrimaryContainer
        },
        modifier = Modifier.weight(1f),
      )
      TextButton(onClick = onDismiss) {
        Text("Dismiss")
      }
    }
  }
}

@Composable
fun WcuUniversityBanner(
  title: String = "Wachemo University",
  subtitle: String = "Teacher Evaluation & Academic Quality Assurance System",
) {
  Card(
    modifier = Modifier.fillMaxWidth(),
    shape = RoundedCornerShape(18.dp),
    colors = CardDefaults.cardColors(containerColor = WcuNavy900),
  ) {
    Column(
      modifier = Modifier.padding(18.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Box(
          modifier = Modifier
            .size(44.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(WcuNavy800)
            .border(1.dp, WcuGold500.copy(alpha = 0.5f), RoundedCornerShape(12.dp)),
          contentAlignment = Alignment.Center,
        ) {
          Icon(
            imageVector = Icons.Default.School,
            contentDescription = null,
            tint = WcuGold500,
          )
        }
        Surface(
          color = WcuNavy800,
          shape = RoundedCornerShape(999.dp),
        ) {
          Text(
            text = stringResource(R.string.campus_tag),
            style = MaterialTheme.typography.labelSmall,
            color = WcuGold500,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
          )
        }
      }
      Text(
        text = title,
        style = MaterialTheme.typography.titleLarge,
        fontWeight = FontWeight.Bold,
        color = WcuWhite,
      )
      Text(
        text = subtitle,
        style = MaterialTheme.typography.bodySmall,
        color = WcuBlue100,
      )
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WelcomePreviewScreen(
  onStudentLogin: () -> Unit = {},
  onStudentRegister: () -> Unit = {},
  onAdminLogin: () -> Unit = {},
) {
  LazyColumn(
    modifier = Modifier
      .fillMaxWidth()
      .widthIn(max = 600.dp)
      .padding(horizontal = 16.dp),
    verticalArrangement = Arrangement.spacedBy(14.dp),
  ) {
    item { Spacer(modifier = Modifier.height(4.dp)) }

    item { WcuUniversityBanner() }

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
            text = stringResource(R.string.welcome_portal_title),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
          )
          Text(
            text = stringResource(R.string.welcome_portal_desc),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
          Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Icon(
              imageVector = Icons.Default.Security,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.primary,
            )
            Text(
              text = "3-Tier Role Access: Student, Department Admin & Super Admin",
              style = MaterialTheme.typography.labelSmall,
              fontWeight = FontWeight.SemiBold,
            )
          }
        }
      }
    }

    // Login & Registration Pages Section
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
            text = "Account Login & Registration",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
          )
          Button(
            onClick = onStudentLogin,
            modifier = Modifier
              .fillMaxWidth()
              .height(50.dp)
              .testTag("welcome_student_login_button"),
            shape = RoundedCornerShape(12.dp),
          ) {
            Icon(Icons.AutoMirrored.Filled.Login, contentDescription = null)
            Spacer(modifier = Modifier.width(8.dp))
            Text(stringResource(R.string.student_sign_in))
          }

          OutlinedButton(
            onClick = onStudentRegister,
            modifier = Modifier
              .fillMaxWidth()
              .height(50.dp)
              .testTag("welcome_student_register_button"),
            shape = RoundedCornerShape(12.dp),
          ) {
            Icon(Icons.Default.PersonAdd, contentDescription = null)
            Spacer(modifier = Modifier.width(8.dp))
            Text(stringResource(R.string.register_student_account))
          }

          OutlinedButton(
            onClick = onAdminLogin,
            modifier = Modifier
              .fillMaxWidth()
              .height(50.dp)
              .testTag("welcome_admin_login_button"),
            shape = RoundedCornerShape(12.dp),
          ) {
            Icon(Icons.Default.Lock, contentDescription = null)
            Spacer(modifier = Modifier.width(8.dp))
            Text(stringResource(R.string.admin_sign_in))
          }
        }
      }
    }

    item { Spacer(modifier = Modifier.height(16.dp)) }
  }
}

@Composable
fun LoginPreviewScreen(
  selectedRole: String,
  isBusy: Boolean,
  feedbackBanner: Pair<Boolean, String>?,
  onClearBanner: () -> Unit,
  onRoleChange: (String) -> Unit,
  onAdminEmailLogin: (String, String) -> Unit = { _, _ -> },
  onStudentEmailLogin: (String, String) -> Unit = { _, _ -> },
  onForgotPassword: () -> Unit,
  onGoToRegister: () -> Unit,
) {
  var studentEmail by rememberSaveable { mutableStateOf("") }
  var studentPassword by rememberSaveable { mutableStateOf("") }
  var passwordVisible by rememberSaveable { mutableStateOf(false) }

  var adminEmail by rememberSaveable { mutableStateOf("") }
  var adminPassword by rememberSaveable { mutableStateOf("") }
  var adminPasswordVisible by rememberSaveable { mutableStateOf(false) }
  var adminEmailError by rememberSaveable { mutableStateOf<String?>(null) }
  var adminPasswordError by rememberSaveable { mutableStateOf<String?>(null) }

  LazyColumn(
    modifier = Modifier
      .fillMaxWidth()
      .widthIn(max = 600.dp)
      .padding(horizontal = 16.dp),
    verticalArrangement = Arrangement.spacedBy(14.dp),
  ) {
    item { Spacer(modifier = Modifier.height(4.dp)) }

    item {
      WcuUniversityBanner(
        title = if (selectedRole == UserProfile.ROLE_ADMIN) {
          "Administrator Portal Sign In"
        } else {
          "Student Portal Sign In"
        },
        subtitle = if (selectedRole == UserProfile.ROLE_ADMIN) {
          stringResource(R.string.admin_login_subtitle)
        } else {
          "Sign in with your @wcu.edu.et or @gmail.com Email & Password"
        },
      )
    }

    item {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        FilterChip(
          selected = selectedRole == UserProfile.ROLE_STUDENT,
          onClick = {
            onRoleChange(UserProfile.ROLE_STUDENT)
            onClearBanner()
          },
          label = { Text("Student Portal") },
          modifier = Modifier
            .weight(1f)
            .testTag("login_role_student_tab"),
        )
        FilterChip(
          selected = selectedRole == UserProfile.ROLE_ADMIN,
          onClick = {
            onRoleChange(UserProfile.ROLE_ADMIN)
            onClearBanner()
          },
          label = { Text("Administrator Portal") },
          modifier = Modifier
            .weight(1f)
            .testTag("login_role_admin_tab"),
        )
      }
    }

    if (selectedRole == UserProfile.ROLE_ADMIN) {
      item {
        Card(
          modifier = Modifier.fillMaxWidth(),
          colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
          ),
          shape = RoundedCornerShape(12.dp),
        ) {
          Row(
            modifier = Modifier.padding(14.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
          ) {
            Icon(
              imageVector = Icons.Default.Lock,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.onSecondaryContainer,
            )
            Text(
              text = stringResource(R.string.admin_restricted_notice),
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
          }
        }
      }
    }

    if (feedbackBanner != null) {
      item {
        FeedbackBannerCard(
          isError = feedbackBanner.first,
          message = feedbackBanner.second,
          onDismiss = onClearBanner,
        )
      }
    }

    item {
      Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
      ) {
        Column(
          modifier = Modifier.padding(16.dp),
          verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          if (selectedRole == UserProfile.ROLE_ADMIN) {
            Text(
              text = stringResource(R.string.admin_login_form_title),
              style = MaterialTheme.typography.titleSmall,
              fontWeight = FontWeight.SemiBold,
            )

            OutlinedTextField(
              value = adminEmail,
              onValueChange = {
                adminEmail = it
                if (adminEmailError != null) adminEmailError = null
              },
              label = { Text(stringResource(R.string.admin_email_label)) },
              placeholder = { Text(stringResource(R.string.admin_email_placeholder)) },
              singleLine = true,
              isError = adminEmailError != null,
              supportingText = adminEmailError?.let { err -> { Text(err) } },
              keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.None,
                autoCorrectEnabled = false,
                keyboardType = KeyboardType.Email,
              ),
              modifier = Modifier
                .fillMaxWidth()
                .testTag("admin_login_email_input"),
            )

            OutlinedTextField(
              value = adminPassword,
              onValueChange = {
                adminPassword = it
                if (adminPasswordError != null) adminPasswordError = null
              },
              label = { Text(stringResource(R.string.admin_password_label)) },
              singleLine = true,
              isError = adminPasswordError != null,
              supportingText = adminPasswordError?.let { err -> { Text(err) } },
              visualTransformation = if (adminPasswordVisible) {
                VisualTransformation.None
              } else {
                PasswordVisualTransformation()
              },
              keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.None,
                autoCorrectEnabled = false,
                keyboardType = KeyboardType.Password,
              ),
              trailingIcon = {
                IconButton(
                  onClick = { adminPasswordVisible = !adminPasswordVisible },
                  modifier = Modifier.testTag("admin_login_password_visibility_toggle"),
                ) {
                  Icon(
                    imageVector = if (adminPasswordVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                    contentDescription = if (adminPasswordVisible) {
                      stringResource(R.string.hide_password)
                    } else {
                      stringResource(R.string.show_password)
                    },
                  )
                }
              },
              modifier = Modifier
                .fillMaxWidth()
                .testTag("admin_login_password_input"),
            )

            Button(
              onClick = {
                val trimmedEmail = adminEmail.trim()
                val emailErr =
                  when {
                    trimmedEmail.isBlank() -> "Administrator email is required."
                    !AuthViewModel.isValidEmailAddress(trimmedEmail) ->
                      "Enter a valid email address (e.g., name@wcu.edu.et)."
                    else -> null
                  }
                val passErr =
                  if (adminPassword.isBlank()) "Password is required." else null

                adminEmailError = emailErr
                adminPasswordError = passErr

                if (emailErr == null && passErr == null) {
                  onAdminEmailLogin(trimmedEmail, adminPassword)
                }
              },
              enabled = !isBusy,
              modifier = Modifier
                .fillMaxWidth()
                .height(50.dp)
                .testTag("admin_email_login_button"),
              shape = RoundedCornerShape(12.dp),
            ) {
              if (isBusy) {
                CircularProgressIndicator(
                  modifier = Modifier.size(22.dp),
                  color = MaterialTheme.colorScheme.onPrimary,
                  strokeWidth = 2.dp,
                )
              } else {
                Icon(Icons.AutoMirrored.Filled.Login, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text(stringResource(R.string.admin_sign_in_button))
              }
            }

            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.End,
            ) {
              TextButton(
                onClick = onForgotPassword,
                modifier = Modifier.testTag("admin_login_forgot_password_link"),
              ) {
                Text(stringResource(R.string.forgot_password))
              }
            }
          } else {
            Text(
              text = "Sign in with your Wachemo University Email & Password",
              style = MaterialTheme.typography.titleSmall,
              fontWeight = FontWeight.SemiBold,
            )

            OutlinedTextField(
              value = studentEmail,
              onValueChange = { studentEmail = it },
              label = { Text("Student Email (@wcu.edu.et or @gmail.com)") },
              placeholder = { Text("student.name@wcu.edu.et or @gmail.com") },
              singleLine = true,
              keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.None,
                autoCorrectEnabled = false,
                keyboardType = KeyboardType.Email,
              ),
              modifier = Modifier
                .fillMaxWidth()
                .testTag("student_login_email_input"),
            )

            OutlinedTextField(
              value = studentPassword,
              onValueChange = { studentPassword = it },
              label = { Text("Password") },
              singleLine = true,
              visualTransformation = if (passwordVisible) {
                VisualTransformation.None
              } else {
                PasswordVisualTransformation()
              },
              keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.None,
                autoCorrectEnabled = false,
                keyboardType = KeyboardType.Password,
              ),
              trailingIcon = {
                IconButton(onClick = { passwordVisible = !passwordVisible }) {
                  Icon(
                    imageVector = if (passwordVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                    contentDescription = if (passwordVisible) "Hide password" else "Show password",
                  )
                }
              },
              modifier = Modifier
                .fillMaxWidth()
                .testTag("student_login_password_input"),
            )

            Button(
              onClick = { onStudentEmailLogin(studentEmail.trim(), studentPassword) },
              enabled = !isBusy,
              modifier = Modifier
                .fillMaxWidth()
                .height(50.dp)
                .testTag("student_email_login_button"),
              shape = RoundedCornerShape(12.dp),
            ) {
              if (isBusy) {
                CircularProgressIndicator(
                  modifier = Modifier.size(22.dp),
                  color = MaterialTheme.colorScheme.onPrimary,
                  strokeWidth = 2.dp,
                )
              } else {
                Icon(Icons.AutoMirrored.Filled.Login, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Sign In as Student")
              }
            }

            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.End,
            ) {
              TextButton(
                onClick = onForgotPassword,
                modifier = Modifier.testTag("login_forgot_password_link"),
              ) {
                Text(stringResource(R.string.forgot_password))
              }
            }
          }
        }
      }
    }

    if (selectedRole == UserProfile.ROLE_STUDENT) {
      item {
        OutlinedButton(
          onClick = onGoToRegister,
          modifier = Modifier
            .fillMaxWidth()
            .height(48.dp)
            .testTag("login_go_to_register_button"),
          shape = RoundedCornerShape(12.dp),
        ) {
          Text("Create New Student Account")
        }
      }
    }

    item { Spacer(modifier = Modifier.height(16.dp)) }
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RegisterPreviewScreen(
  onboardingState: AuthSessionState.NeedsStudentOnboarding?,
  isBusy: Boolean,
  feedbackBanner: Pair<Boolean, String>?,
  faculties: List<Faculty> = emptyList(),
  departments: List<Department> = emptyList(),
  isLoadingFaculties: Boolean = false,
  isLoadingDepartments: Boolean = false,
  catalogError: String? = null,
  onLoadFaculties: () -> Unit = {},
  onSelectFaculty: (String) -> Unit = {},
  onClearBanner: () -> Unit,
  onStudentEmailRegister: (String, String, String, String, String, String, String, Int, String, String) -> Unit = { _, _, _, _, _, _, _, _, _, _ -> },
  onSubmitProfile: (String, String, String, String, String, Int, String, String) -> Unit,
  onBackToLogin: () -> Unit,
) {
  var fullName by rememberSaveable(onboardingState?.displayName) {
    mutableStateOf(onboardingState?.displayName.orEmpty())
  }
  var studentId by rememberSaveable { mutableStateOf("") }
  var email by rememberSaveable(onboardingState?.email) {
    mutableStateOf(onboardingState?.email.orEmpty())
  }
  var password by rememberSaveable { mutableStateOf("") }
  var confirmPassword by rememberSaveable { mutableStateOf("") }
  var passwordVisible by rememberSaveable { mutableStateOf(false) }

  var selectedFacultyId by rememberSaveable { mutableStateOf("") }
  var selectedDepartmentId by rememberSaveable { mutableStateOf("") }
  var selectedYear by rememberSaveable { mutableStateOf(3) }
  var academicYear by rememberSaveable { mutableStateOf("2026/27") }
  var selectedSemester by rememberSaveable { mutableStateOf(WCU_SEMESTER_OPTIONS.first()) }

  var facultyExpanded by remember { mutableStateOf(false) }
  var deptExpanded by remember { mutableStateOf(false) }
  var semesterExpanded by remember { mutableStateOf(false) }

  LaunchedEffect(Unit) {
    onLoadFaculties()
  }

  LaunchedEffect(faculties) {
    if (faculties.isEmpty()) {
      selectedFacultyId = ""
      selectedDepartmentId = ""
    } else if (faculties.none { it.id == selectedFacultyId }) {
      selectedFacultyId = faculties.first().id
      selectedDepartmentId = ""
    }
  }

  LaunchedEffect(selectedFacultyId) {
    selectedDepartmentId = ""
    if (selectedFacultyId.isNotBlank()) {
      onSelectFaculty(selectedFacultyId)
    }
  }

  LaunchedEffect(departments, selectedFacultyId) {
    val matchingDepts = departments.filter { it.facultyId == selectedFacultyId }
    if (matchingDepts.none { it.id == selectedDepartmentId }) {
      selectedDepartmentId = matchingDepts.firstOrNull()?.id.orEmpty()
    }
  }

  val selectedFaculty = faculties.firstOrNull { it.id == selectedFacultyId }
  val availableDepts = departments.filter { it.facultyId == selectedFacultyId && it.isActive }
  val selectedDepartment = availableDepts.firstOrNull { it.id == selectedDepartmentId }
  val canSubmitAcademicSelection =
    !isLoadingFaculties &&
      !isLoadingDepartments &&
      selectedFaculty != null &&
      selectedDepartment != null

  LazyColumn(
    modifier = Modifier
      .fillMaxWidth()
      .widthIn(max = 600.dp)
      .padding(horizontal = 16.dp),
    verticalArrangement = Arrangement.spacedBy(14.dp),
  ) {
    item { Spacer(modifier = Modifier.height(4.dp)) }

    item {
      WcuUniversityBanner(
        title = "Student Account Registration",
        subtitle = "Email & Password (@wcu.edu.et or @gmail.com) • Admin Approval Required",
      )
    }

    if (feedbackBanner != null) {
      item {
        FeedbackBannerCard(
          isError = feedbackBanner.first,
          message = feedbackBanner.second,
          onDismiss = onClearBanner,
        )
      }
    }

    item {
      Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
          containerColor = MaterialTheme.colorScheme.secondaryContainer,
        ),
        shape = RoundedCornerShape(12.dp),
      ) {
        Text(
          text = "Students register using a valid @wcu.edu.et or @gmail.com email and password. After verifying your email, your academic details remain PENDING until an authorized administrator approves them.",
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSecondaryContainer,
          modifier = Modifier.padding(14.dp),
        )
      }
    }

    item {
      Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
      ) {
        Column(
          modifier = Modifier.padding(16.dp),
          verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          Text(
            text = "Student Account & Academic Details",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
          )

          OutlinedTextField(
            value = fullName,
            onValueChange = { fullName = it },
            label = { Text("Full Name") },
            placeholder = { Text("e.g., Abebe Kebede") },
            singleLine = true,
            modifier = Modifier
              .fillMaxWidth()
              .testTag("register_full_name_input"),
          )

          OutlinedTextField(
            value = email,
            onValueChange = { if (onboardingState == null) email = it },
            readOnly = onboardingState != null,
            label = { Text("Student Email (@wcu.edu.et or @gmail.com)") },
            placeholder = { Text("student.name@wcu.edu.et or @gmail.com") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(
              capitalization = KeyboardCapitalization.None,
              autoCorrectEnabled = false,
              keyboardType = KeyboardType.Email,
            ),
            modifier = Modifier
              .fillMaxWidth()
              .testTag("register_email_input"),
          )

          if (onboardingState == null) {
            OutlinedTextField(
              value = password,
              onValueChange = { password = it },
              label = { Text("Password (min 6 characters)") },
              singleLine = true,
              visualTransformation = if (passwordVisible) {
                VisualTransformation.None
              } else {
                PasswordVisualTransformation()
              },
              keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.None,
                autoCorrectEnabled = false,
                keyboardType = KeyboardType.Password,
              ),
              trailingIcon = {
                IconButton(onClick = { passwordVisible = !passwordVisible }) {
                  Icon(
                    imageVector = if (passwordVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                    contentDescription = if (passwordVisible) "Hide password" else "Show password",
                  )
                }
              },
              modifier = Modifier
                .fillMaxWidth()
                .testTag("register_password_input"),
            )

            OutlinedTextField(
              value = confirmPassword,
              onValueChange = { confirmPassword = it },
              label = { Text("Confirm Password") },
              singleLine = true,
              visualTransformation = if (passwordVisible) {
                VisualTransformation.None
              } else {
                PasswordVisualTransformation()
              },
              keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.None,
                autoCorrectEnabled = false,
                keyboardType = KeyboardType.Password,
              ),
              modifier = Modifier
                .fillMaxWidth()
                .testTag("register_confirm_password_input"),
            )
          }

          OutlinedTextField(
            value = studentId,
            onValueChange = { studentId = it },
            label = { Text("Wachemo University Student ID") },
            placeholder = { Text("e.g., WCU/1420/16") },
            singleLine = true,
            modifier = Modifier
              .fillMaxWidth()
              .testTag("register_student_id_input"),
          )

          if (catalogError != null) {
            Surface(
              color = MaterialTheme.colorScheme.errorContainer,
              shape = RoundedCornerShape(10.dp),
              modifier = Modifier.fillMaxWidth(),
            ) {
              Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
              ) {
                Text(
                  text = catalogError,
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onErrorContainer,
                  modifier = Modifier.weight(1f),
                )
                TextButton(
                  onClick = {
                    if (selectedFacultyId.isNotBlank() && faculties.isNotEmpty()) {
                      onSelectFaculty(selectedFacultyId)
                    } else {
                      onLoadFaculties()
                    }
                  },
                  modifier = Modifier.testTag("register_retry_catalog_button"),
                ) {
                  Text("Retry")
                }
              }
            }
          }

          ExposedDropdownMenuBox(
            expanded = facultyExpanded && faculties.isNotEmpty() && !isLoadingFaculties,
            onExpandedChange = {
              if (faculties.isNotEmpty() && !isLoadingFaculties) {
                facultyExpanded = !facultyExpanded
              }
            },
          ) {
            OutlinedTextField(
              value =
                when {
                  isLoadingFaculties -> "Loading faculties..."
                  selectedFaculty != null -> selectedFaculty.name
                  faculties.isEmpty() -> "No active faculties available"
                  else -> "Select College / Faculty"
                },
              onValueChange = {},
              readOnly = true,
              enabled = !isLoadingFaculties && faculties.isNotEmpty(),
              label = { Text("College / Faculty") },
              trailingIcon = {
                ExposedDropdownMenuDefaults.TrailingIcon(
                  expanded = facultyExpanded && faculties.isNotEmpty(),
                )
              },
              modifier = Modifier
                .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                .fillMaxWidth()
                .testTag("register_faculty_dropdown"),
            )
            ExposedDropdownMenu(
              expanded = facultyExpanded && faculties.isNotEmpty(),
              onDismissRequest = { facultyExpanded = false },
            ) {
              faculties.forEach { faculty ->
                DropdownMenuItem(
                  text = { Text(faculty.name) },
                  onClick = {
                    if (selectedFacultyId != faculty.id) {
                      selectedFacultyId = faculty.id
                      selectedDepartmentId = ""
                    }
                    facultyExpanded = false
                  },
                )
              }
            }
          }

          ExposedDropdownMenuBox(
            expanded = deptExpanded && availableDepts.isNotEmpty() && !isLoadingDepartments,
            onExpandedChange = {
              if (availableDepts.isNotEmpty() && !isLoadingDepartments) {
                deptExpanded = !deptExpanded
              }
            },
          ) {
            OutlinedTextField(
              value =
                when {
                  isLoadingDepartments -> "Loading departments..."
                  selectedFaculty == null -> "Select a faculty first"
                  selectedDepartment != null -> selectedDepartment.name
                  availableDepts.isEmpty() -> "No active departments available"
                  else -> "Select Academic Department"
                },
              onValueChange = {},
              readOnly = true,
              enabled = !isLoadingDepartments && availableDepts.isNotEmpty(),
              label = { Text("Academic Department") },
              supportingText =
                if (!isLoadingDepartments && selectedFaculty != null && availableDepts.isEmpty()) {
                  {
                    Text(
                      "No active departments exist under ${selectedFaculty.name}. Please choose another faculty or contact an administrator.",
                      color = MaterialTheme.colorScheme.error,
                    )
                  }
                } else {
                  null
                },
              isError = !isLoadingDepartments && selectedFaculty != null && availableDepts.isEmpty(),
              trailingIcon = {
                ExposedDropdownMenuDefaults.TrailingIcon(
                  expanded = deptExpanded && availableDepts.isNotEmpty(),
                )
              },
              modifier = Modifier
                .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                .fillMaxWidth()
                .testTag("register_department_dropdown"),
            )
            ExposedDropdownMenu(
              expanded = deptExpanded && availableDepts.isNotEmpty(),
              onDismissRequest = { deptExpanded = false },
            ) {
              availableDepts.forEach { dept ->
                DropdownMenuItem(
                  text = { Text(dept.name) },
                  onClick = {
                    selectedDepartmentId = dept.id
                    deptExpanded = false
                  },
                )
              }
            }
          }

          Text(
            text = "Year of Study",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            (1..5).forEach { yr ->
              FilterChip(
                selected = selectedYear == yr,
                onClick = { selectedYear = yr },
                label = { Text("Yr $yr") },
              )
            }
          }

          OutlinedTextField(
            value = academicYear,
            onValueChange = { academicYear = it },
            label = { Text("Academic Year") },
            placeholder = { Text("e.g., 2026/27") },
            singleLine = true,
            modifier = Modifier
              .fillMaxWidth()
              .testTag("register_academic_year_input"),
          )

          ExposedDropdownMenuBox(
            expanded = semesterExpanded,
            onExpandedChange = { semesterExpanded = !semesterExpanded },
          ) {
            OutlinedTextField(
              value = selectedSemester,
              onValueChange = {},
              readOnly = true,
              label = { Text("Semester") },
              trailingIcon = {
                ExposedDropdownMenuDefaults.TrailingIcon(expanded = semesterExpanded)
              },
              modifier = Modifier
                .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                .fillMaxWidth()
                .testTag("register_semester_dropdown"),
            )
            ExposedDropdownMenu(
              expanded = semesterExpanded,
              onDismissRequest = { semesterExpanded = false },
            ) {
              WCU_SEMESTER_OPTIONS.forEach { sem ->
                DropdownMenuItem(
                  text = { Text(sem) },
                  onClick = {
                    selectedSemester = sem
                    semesterExpanded = false
                  },
                )
              }
            }
          }

          Button(
            onClick = {
              val facId = selectedFaculty?.id.orEmpty()
              val depId = selectedDepartment?.id.orEmpty()
              if (facId.isBlank() || depId.isBlank()) return@Button
              if (onboardingState == null) {
                onStudentEmailRegister(
                  fullName,
                  email,
                  password,
                  confirmPassword,
                  studentId,
                  facId,
                  depId,
                  selectedYear,
                  academicYear,
                  selectedSemester,
                )
              } else {
                onSubmitProfile(
                  fullName,
                  email,
                  studentId,
                  facId,
                  depId,
                  selectedYear,
                  academicYear,
                  selectedSemester,
                )
              }
            },
            enabled = !isBusy && canSubmitAcademicSelection,
            modifier = Modifier
              .fillMaxWidth()
              .height(50.dp)
              .testTag("register_submit_button"),
            shape = RoundedCornerShape(12.dp),
          ) {
            if (isBusy) {
              CircularProgressIndicator(
                modifier = Modifier.size(22.dp),
                color = MaterialTheme.colorScheme.onPrimary,
                strokeWidth = 2.dp,
              )
            } else {
              Text(
                if (onboardingState == null) {
                  "Register Student Account"
                } else {
                  "Save Student Profile to Cloud Firestore"
                },
              )
            }
          }
        }
      }
    }

    item {
      OutlinedButton(
        onClick = onBackToLogin,
        modifier = Modifier
          .fillMaxWidth()
          .height(48.dp)
          .testTag("register_back_to_login_button"),
        shape = RoundedCornerShape(12.dp),
      ) {
        Text("Back to Student Sign In")
      }
    }

    item { Spacer(modifier = Modifier.height(16.dp)) }
  }
}

@Composable
fun ForgotPasswordPreviewScreen(
  selectedRole: String = UserProfile.ROLE_STUDENT,
  isBusy: Boolean,
  feedbackBanner: Pair<Boolean, String>?,
  onClearBanner: () -> Unit = {},
  onSendPasswordReset: (String) -> Unit,
  onBackToLogin: () -> Unit,
) {
  val isAdminPortal = selectedRole == UserProfile.ROLE_ADMIN
  var email by rememberSaveable { mutableStateOf("") }

  LazyColumn(
    modifier = Modifier
      .fillMaxWidth()
      .widthIn(max = 600.dp)
      .padding(horizontal = 16.dp),
    verticalArrangement = Arrangement.spacedBy(14.dp),
  ) {
    item { Spacer(modifier = Modifier.height(4.dp)) }

    item {
      WcuUniversityBanner(
        title = if (isAdminPortal) "Administrator Password Recovery" else "Password Recovery",
        subtitle = "Send a Firebase Authentication password reset email",
      )
    }

    if (feedbackBanner != null) {
      item {
        FeedbackBannerCard(
          isError = feedbackBanner.first,
          message = feedbackBanner.second,
          onDismiss = onClearBanner,
        )
      }
    }

    item {
      Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
      ) {
        Column(
          modifier = Modifier.padding(16.dp),
          verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          OutlinedTextField(
            value = email,
            onValueChange = { email = it },
            label = {
              Text(
                if (isAdminPortal) {
                  "Registered Administrator Email"
                } else {
                  "Registered Email Address"
                },
              )
            },
            placeholder = {
              Text(
                if (isAdminPortal) {
                  stringResource(R.string.admin_email_placeholder)
                } else {
                  "student.name@wcu.edu.et or @gmail.com"
                },
              )
            },
            singleLine = true,
            keyboardOptions = KeyboardOptions(
              capitalization = KeyboardCapitalization.None,
              autoCorrectEnabled = false,
              keyboardType = KeyboardType.Email,
            ),
            modifier = Modifier
              .fillMaxWidth()
              .testTag("forgot_password_email_input"),
          )

          Button(
            onClick = { onSendPasswordReset(email) },
            enabled = !isBusy,
            modifier = Modifier
              .fillMaxWidth()
              .height(50.dp)
              .testTag("forgot_password_submit_button"),
            shape = RoundedCornerShape(12.dp),
          ) {
            if (isBusy) {
              CircularProgressIndicator(
                modifier = Modifier.size(22.dp),
                color = MaterialTheme.colorScheme.onPrimary,
                strokeWidth = 2.dp,
              )
            } else {
              Text("Send Password Reset Link")
            }
          }
        }
      }
    }

    item {
      OutlinedButton(
        onClick = onBackToLogin,
        modifier = Modifier
          .fillMaxWidth()
          .height(48.dp)
          .testTag("forgot_password_back_button"),
        shape = RoundedCornerShape(12.dp),
      ) {
        Text("Return to Sign In")
      }
    }
  }
}

@Composable
fun Phase2ArchitectureScreen() {
  LazyColumn(
    modifier = Modifier
      .fillMaxWidth()
      .widthIn(max = 600.dp)
      .padding(horizontal = 16.dp),
    verticalArrangement = Arrangement.spacedBy(10.dp),
  ) {
    item { Spacer(modifier = Modifier.height(4.dp)) }

    item {
      WcuUniversityBanner(
        title = "Phase 2 — Firebase Auth & Firestore Security",
        subtitle = "Provisioned Project: gen-lang-client-0559010770",
      )
    }

    items(PHASE2_FILES) { (path, desc) ->
      Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
      ) {
        Row(
          modifier = Modifier.padding(14.dp),
          horizontalArrangement = Arrangement.spacedBy(10.dp),
          verticalAlignment = Alignment.Top,
        ) {
          Icon(
            imageVector = Icons.Default.CheckCircle,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(18.dp),
          )
          Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
              text = path,
              style = MaterialTheme.typography.bodyMedium,
              fontFamily = FontFamily.Monospace,
              fontWeight = FontWeight.Bold,
              color = MaterialTheme.colorScheme.primary,
            )
            Text(
              text = desc,
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        }
      }
    }

    item { Spacer(modifier = Modifier.height(16.dp)) }
  }
}
