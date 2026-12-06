/**
 * Wachemo University Teacher Evaluation System
 * Secure One-Time Initial SUPER_ADMIN Bootstrap Script (Firebase Admin SDK)
 *
 * Security Invariants:
 * 1. Runs ONLY in a trusted server/operator environment using Firebase Admin SDK
 *    (Application Default Credentials / GOOGLE_APPLICATION_CREDENTIALS). Never bundle in APK.
 * 2. Targets the app's existing named Firestore database:
 *    `ai-studio-android-evalutio-67808f24-98a1-409a-b24e-93903ebf3221` (overridable via FIRESTORE_DATABASE_ID).
 * 3. Strictly ONE-TIME and IDEMPOTENT via an atomic Firestore transaction:
 *    - Checks `/system_config/super_admin_bootstrap` lock AND checks for any existing active `super_admin` in `/admins`.
 *    - If already bootstrapped for the SAME Firebase Auth UID, exits cleanly with no changes.
 *    - If already bootstrapped for a DIFFERENT UID (or another active super_admin already exists), aborts
 *      without modifying anything so multiple initial Super Admins can never be accidentally created.
 * 4. Reuses the exact `/admins/{uid}` schema expected by `firestore.rules` and Android `AdminAccountRecord`.
 *
 * Usage:
 *   export GOOGLE_APPLICATION_CREDENTIALS="/path/to/service-account.json"
 *   node functions/bootstrap-super-admin.js --email superadmin@example.com --name "WCU Super Administrator"
 *   # or:
 *   node functions/bootstrap-super-admin.js --uid "<firebase-auth-uid>" --name "WCU Super Administrator"
 */

const admin = require('firebase-admin');
const { getFirestore, FieldValue } = require('firebase-admin/firestore');

const DEFAULT_PROJECT_ID = 'gen-lang-client-0559010770';
const DEFAULT_DATABASE_ID = 'ai-studio-android-evalutio-67808f24-98a1-409a-b24e-93903ebf3221';
const BOOTSTRAP_LOCK_COLLECTION = 'system_config';
const BOOTSTRAP_LOCK_DOC_ID = 'super_admin_bootstrap';

function parseCliArgs(argv) {
  const args = {};
  for (let i = 0; i < argv.length; i++) {
    const token = argv[i];
    if (token === '--uid' && argv[i + 1]) {
      args.uid = argv[++i];
    } else if (token === '--email' && argv[i + 1]) {
      args.email = argv[++i];
    } else if (token === '--name' && argv[i + 1]) {
      args.fullName = argv[++i];
    } else if (token === '--project' && argv[i + 1]) {
      args.projectId = argv[++i];
    } else if (token === '--database' && argv[i + 1]) {
      args.databaseId = argv[++i];
    }
  }
  return args;
}

/**
 * Executes the atomic, idempotent one-time bootstrap for the first SUPER_ADMIN.
 *
 * @param {object} params
 * @param {FirebaseFirestore.Firestore} params.db - Admin SDK Firestore instance for the named database
 * @param {object} params.targetUser - Resolved Firebase Auth user `{ uid, email, displayName, disabled }`
 * @param {string} [params.fullName] - Optional explicit display name override
 * @param {string} [params.databaseId] - Named database ID recorded in the bootstrap lock
 * @returns {Promise<{ status: 'created' | 'already_bootstrapped', uid: string, email: string }>}
 */
async function bootstrapInitialSuperAdmin({
  db,
  targetUser,
  fullName,
  databaseId = DEFAULT_DATABASE_ID,
}) {
  if (!targetUser || !targetUser.uid || typeof targetUser.uid !== 'string') {
    throw new Error('A valid Firebase Auth user with a non-empty UID is required.');
  }
  if (targetUser.disabled) {
    throw new Error(`Firebase Auth user ${targetUser.uid} is disabled and cannot be bootstrapped.`);
  }

  const uid = targetUser.uid.trim();
  const email = (targetUser.email || '').trim().toLowerCase();
  if (!email || !email.includes('@')) {
    throw new Error(`Firebase Auth user ${uid} does not have a valid email address.`);
  }

  const resolvedFullName = (
    fullName ||
    targetUser.displayName ||
    'WCU Super Administrator'
  ).trim();
  if (resolvedFullName.length < 2 || resolvedFullName.length > 120) {
    throw new Error('fullName must be between 2 and 120 characters.');
  }

  const lockRef = db.collection(BOOTSTRAP_LOCK_COLLECTION).doc(BOOTSTRAP_LOCK_DOC_ID);
  const targetAdminRef = db.collection('admins').doc(uid);
  const activeSuperAdminsQuery = db
    .collection('admins')
    .where('role', '==', 'super_admin')
    .where('isActive', '==', true)
    .limit(2);

  return db.runTransaction(async (tx) => {
    const [lockSnap, targetAdminSnap, existingSuperAdminsSnap] = await Promise.all([
      tx.get(lockRef),
      tx.get(targetAdminRef),
      tx.get(activeSuperAdminsQuery),
    ]);

    const lockData = lockSnap.exists ? lockSnap.data() : null;
    const targetAdminData = targetAdminSnap.exists ? targetAdminSnap.data() : null;

    // 1. Idempotent re-run check: bootstrap already completed for this exact UID
    if (
      lockData &&
      lockData.completed === true &&
      lockData.superAdminUid === uid &&
      targetAdminData &&
      targetAdminData.role === 'super_admin' &&
      targetAdminData.isActive === true
    ) {
      return { status: 'already_bootstrapped', uid, email };
    }

    // 2. Hard one-time lock check: prevent creating a second initial Super Admin
    if (lockData && lockData.completed === true) {
      throw new Error(
        `One-time Super Admin bootstrap was already completed for UID ${lockData.superAdminUid}. Aborting to prevent creating multiple initial Super Admins.`
      );
    }

    // 3. Secondary check: abort if any active super_admin already exists in /admins
    const existingOtherSuperAdmin = existingSuperAdminsSnap.docs.find((d) => d.id !== uid);
    if (existingOtherSuperAdmin) {
      throw new Error(
        `An active super_admin already exists (/admins/${existingOtherSuperAdmin.id}). One-time bootstrap cannot run again.`
      );
    }

    // If this exact UID already has an active super_admin record without lock doc, seal the lock idempotently
    const now = FieldValue.serverTimestamp();
    if (
      targetAdminData &&
      targetAdminData.role === 'super_admin' &&
      targetAdminData.isActive === true
    ) {
      tx.set(lockRef, {
        completed: true,
        superAdminUid: uid,
        superAdminEmail: email,
        databaseId,
        bootstrappedAt: now,
      });
      return { status: 'already_bootstrapped', uid, email };
    }

    // 4. Create the initial /admins/{uid} record matching the existing /admins schema
    tx.set(targetAdminRef, {
      uid,
      fullName: resolvedFullName,
      email,
      role: 'super_admin',
      facultyId: null,
      departmentId: null,
      isActive: true,
      createdBy: 'system_bootstrap',
      createdAt: now,
      updatedAt: now,
    });

    // 5. Write the permanent one-time bootstrap lock
    tx.set(lockRef, {
      completed: true,
      superAdminUid: uid,
      superAdminEmail: email,
      databaseId,
      bootstrappedAt: now,
    });

    // 6. Write an immutable audit log entry
    const auditRef = db.collection('audit_logs').doc(`bootstrap_super_admin_${Date.now()}`);
    tx.set(auditRef, {
      id: auditRef.id,
      actorUid: uid,
      actorRole: 'super_admin',
      assignedDepartmentId: '',
      action: 'BOOTSTRAP_INITIAL_SUPER_ADMIN',
      targetCollection: 'admins',
      targetDocumentId: uid,
      details: `One-time server-side bootstrap authorized initial Super Admin ${email} (${uid})`,
      timestamp: now,
    });

    return { status: 'created', uid, email };
  });
}

async function runCli() {
  const cli = parseCliArgs(process.argv.slice(2));
  const uid = (cli.uid || process.env.SUPER_ADMIN_UID || '').trim();
  const email = (cli.email || process.env.SUPER_ADMIN_EMAIL || '').trim();
  const fullName = (cli.fullName || process.env.SUPER_ADMIN_NAME || '').trim();
  const projectId = (cli.projectId || process.env.GCP_PROJECT || DEFAULT_PROJECT_ID).trim();
  const databaseId = (cli.databaseId || process.env.FIRESTORE_DATABASE_ID || DEFAULT_DATABASE_ID).trim();

  if (!uid && !email) {
    console.error(
      'Error: Provide --uid <firebaseAuthUid> or --email <googleAccountEmail> (or set SUPER_ADMIN_UID / SUPER_ADMIN_EMAIL).'
    );
    process.exit(1);
  }

  const app = admin.apps.length
    ? admin.app()
    : admin.initializeApp({ projectId });

  const auth = admin.auth(app);
  const db = getFirestore(app, databaseId);

  const targetUser = uid
    ? await auth.getUser(uid)
    : await auth.getUserByEmail(email);

  const result = await bootstrapInitialSuperAdmin({
    db,
    targetUser,
    fullName: fullName || undefined,
    databaseId,
  });

  if (result.status === 'already_bootstrapped') {
    console.log(
      `[OK] Super Admin bootstrap already completed for ${result.email} (UID: ${result.uid}) in database ${databaseId}. No changes made.`
    );
  } else {
    console.log(
      `[SUCCESS] Initial SUPER_ADMIN bootstrapped in /admins/${result.uid} (${result.email}) on database ${databaseId}. One-time bootstrap lock is now sealed.`
    );
  }
}

if (require.main === module) {
  runCli().catch((err) => {
    console.error('[BOOTSTRAP FAILED]', err.message || err);
    process.exit(1);
  });
}

module.exports = {
  DEFAULT_PROJECT_ID,
  DEFAULT_DATABASE_ID,
  BOOTSTRAP_LOCK_COLLECTION,
  BOOTSTRAP_LOCK_DOC_ID,
  bootstrapInitialSuperAdmin,
};
