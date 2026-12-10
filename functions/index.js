/**
 * Wachemo University Teacher Evaluation System
 * Privileged Server-Side Firebase Cloud Functions (Admin SDK)
 *
 * Security Invariants:
 * 1. Never bundle service account keys in the Android client APK.
 * 2. Strictly verifies every caller against an explicit active `/admins/{uid}` record
 *    with `role === 'super_admin'` and `isActive === true` in the app's named Firestore database.
 *    No hardcoded email privilege bypasses exist.
 * 3. Provisioning, activating/deactivating, and reassigning Department Admins executes
 *    server-side via Firebase Admin SDK so the Super Admin's client session is NEVER replaced
 *    and Department Admins can never elevate roles or modify Super Admin accounts.
 * 4. Every administrative mutation writes an immutable record to `/audit_logs/{logId}`.
 */

const { onCall, HttpsError } = require('firebase-functions/v2/https');
const admin = require('firebase-admin');
const { getFirestore, FieldValue } = require('firebase-admin/firestore');

const FIRESTORE_DATABASE_ID =
  process.env.FIRESTORE_DATABASE_ID ||
  'ai-studio-android-evalutio-67808f24-98a1-409a-b24e-93903ebf3221';

function getNamedDb() {
  const app = admin.apps.length ? admin.app() : admin.initializeApp();
  return getFirestore(app, FIRESTORE_DATABASE_ID);
}

/**
 * Strictly verifies that the authenticated caller holds an explicit, active
 * `super_admin` record in `/admins/{callerUid}`.
 */
async function verifyActiveSuperAdmin(db, authContext) {
  if (!authContext || !authContext.uid) {
    throw new HttpsError('unauthenticated', 'Authentication is required.');
  }

  const callerUid = authContext.uid;
  const adminSnap = await db.collection('admins').doc(callerUid).get();
  if (!adminSnap.exists) {
    throw new HttpsError(
      'permission-denied',
      'Caller does not have a trusted /admins authorization record.'
    );
  }

  const adminData = adminSnap.data();
  if (!adminData || adminData.isActive !== true) {
    throw new HttpsError(
      'permission-denied',
      'Administrator account is deactivated.'
    );
  }

  if (adminData.role !== 'super_admin') {
    throw new HttpsError(
      'permission-denied',
      'Only an active SUPER_ADMIN can invoke this operation.'
    );
  }

  return callerUid;
}

const EMAIL_REGEX = /^[^\s@]+@[^\s@]+\.[^\s@]+$/;
const DOC_ID_REGEX = /^[a-zA-Z0-9_-]{1,128}$/;

/**
 * Core server-side handler for provisioning a Department Admin without manual UID entry.
 *
 * Security Invariants:
 * - Caller MUST be an authenticated, active `super_admin` in `/admins/{callerUid}`.
 * - Never trusts a client-supplied UID or role; always resolves/creates the Firebase Auth
 *   account by normalized email via Admin SDK and hardcodes `role = 'department_admin'`.
 * - Prevents duplicate Firebase Auth accounts and duplicate `/admins` records.
 * - Rolls back a newly created Firebase Auth user if the Firestore transaction fails.
 */
async function provisionDepartmentAdminHandler({ db, auth, authContext, data }) {
  const callerUid = await verifyActiveSuperAdmin(db, authContext);

  const { fullName, email, facultyId, departmentId } = data || {};

  if (typeof fullName !== 'string' || fullName.trim().length < 2 || fullName.trim().length > 120) {
    throw new HttpsError(
      'invalid-argument',
      'Administrator full name must be between 2 and 120 characters.'
    );
  }
  if (typeof email !== 'string' || email.trim().length > 160 || !EMAIL_REGEX.test(email.trim())) {
    throw new HttpsError('invalid-argument', 'A valid administrator email address is required.');
  }
  if (typeof facultyId !== 'string' || !DOC_ID_REGEX.test(facultyId.trim())) {
    throw new HttpsError('invalid-argument', 'A valid faculty assignment is required.');
  }
  if (typeof departmentId !== 'string' || !DOC_ID_REGEX.test(departmentId.trim())) {
    throw new HttpsError('invalid-argument', 'A valid department assignment is required.');
  }

  const cleanFullName = fullName.trim();
  const normalizedEmail = email.trim().toLowerCase();
  const cleanFacultyId = facultyId.trim();
  const cleanDepartmentId = departmentId.trim();

  // Validate faculty and department relationship on the server before touching Auth
  const [facSnap, deptSnap, duplicateEmailSnap] = await Promise.all([
    db.collection('faculties').doc(cleanFacultyId).get(),
    db.collection('departments').doc(cleanDepartmentId).get(),
    db.collection('admins').where('email', '==', normalizedEmail).limit(1).get(),
  ]);

  if (!facSnap.exists || !deptSnap.exists) {
    throw new HttpsError(
      'failed-precondition',
      'Selected faculty or department does not exist.'
    );
  }
  if (deptSnap.data().facultyId !== cleanFacultyId) {
    throw new HttpsError(
      'failed-precondition',
      'Selected department does not belong to the selected faculty.'
    );
  }
  if (!duplicateEmailSnap.empty) {
    const existingAdmin = duplicateEmailSnap.docs[0].data();
    if (existingAdmin && existingAdmin.role === 'super_admin') {
      throw new HttpsError(
        'failed-precondition',
        'Cannot modify or duplicate an existing SUPER_ADMIN authorization record.'
      );
    }
    throw new HttpsError(
      'already-exists',
      `An administrator account already exists for ${normalizedEmail}. Use Activate/Deactivate or Change Department instead.`
    );
  }

  // Automatically resolve existing Firebase Auth account or create a new one on the backend.
  // Never accept a client-supplied UID and never create duplicate Auth accounts.
  let resolvedUid = '';
  let authAccountCreated = false;
  try {
    const existingUser = await auth.getUserByEmail(normalizedEmail);
    if (existingUser.disabled) {
      throw new HttpsError(
        'failed-precondition',
        `The Firebase Authentication account for ${normalizedEmail} is disabled. Re-enable it in Firebase Console before authorizing.`
      );
    }
    resolvedUid = existingUser.uid;
  } catch (err) {
    if (err instanceof HttpsError) {
      throw err;
    }
    if (err && err.code === 'auth/user-not-found') {
      try {
        const createdUser = await auth.createUser({
          email: normalizedEmail,
          displayName: cleanFullName,
          emailVerified: true,
        });
        resolvedUid = createdUser.uid;
        authAccountCreated = true;
      } catch (createErr) {
        if (createErr && createErr.code === 'auth/email-already-exists') {
          const existingUser = await auth.getUserByEmail(normalizedEmail);
          resolvedUid = existingUser.uid;
        } else {
          throw new HttpsError(
            'internal',
            'Failed to create Firebase Authentication account for the new administrator.'
          );
        }
      }
    } else {
      throw new HttpsError(
        'internal',
        'Failed to verify Firebase Authentication account for the specified email.'
      );
    }
  }

  if (!resolvedUid) {
    throw new HttpsError(
      'internal',
      'Unable to resolve Firebase Authentication UID for the administrator.'
    );
  }

  if (resolvedUid === callerUid) {
    throw new HttpsError(
      'failed-precondition',
      'Super Admin cannot overwrite their own authorization record.'
    );
  }

  const now = FieldValue.serverTimestamp();
  const adminRef = db.collection('admins').doc(resolvedUid);
  const auditRef = db.collection('audit_logs').doc();

  try {
    await db.runTransaction(async (tx) => {
      const existingTargetSnap = await tx.get(adminRef);
      if (existingTargetSnap.exists) {
        const existingData = existingTargetSnap.data();
        if (existingData && existingData.role === 'super_admin') {
          throw new HttpsError(
            'failed-precondition',
            'Cannot overwrite an existing SUPER_ADMIN authorization record.'
          );
        }
        throw new HttpsError(
          'already-exists',
          `An administrator record already exists for ${normalizedEmail}. Use Activate/Deactivate or Change Department instead.`
        );
      }

      tx.set(adminRef, {
        uid: resolvedUid,
        fullName: cleanFullName,
        email: normalizedEmail,
        role: 'department_admin',
        facultyId: cleanFacultyId,
        departmentId: cleanDepartmentId,
        isActive: true,
        createdBy: callerUid,
        createdAt: now,
        updatedAt: now,
      });

      tx.set(auditRef, {
        id: auditRef.id,
        actorUid: callerUid,
        actorRole: 'super_admin',
        assignedDepartmentId: '',
        action: 'CREATE_DEPARTMENT_ADMIN',
        targetCollection: 'admins',
        targetDocumentId: resolvedUid,
        details: `${authAccountCreated ? 'Created Auth user and provisioned' : 'Linked existing Auth user and provisioned'} Department Admin ${normalizedEmail} for ${cleanDepartmentId} (${cleanFacultyId})`,
        timestamp: now,
      });
    });
  } catch (txErr) {
    if (authAccountCreated) {
      try {
        await auth.deleteUser(resolvedUid);
      } catch (_) {
        // Best-effort rollback so a failed Firestore write does not leave an orphan Auth account.
      }
    }
    throw txErr;
  }

  return {
    uid: resolvedUid,
    fullName: cleanFullName,
    email: normalizedEmail,
    role: 'department_admin',
    facultyId: cleanFacultyId,
    departmentId: cleanDepartmentId,
    isActive: true,
    createdBy: callerUid,
    authAccountCreated,
    status: 'active',
  };
}

exports.provisionDepartmentAdminHandler = provisionDepartmentAdminHandler;

exports.provisionDepartmentAdmin = onCall(async (request) => {
  const db = getNamedDb();
  return provisionDepartmentAdminHandler({
    db,
    auth: admin.auth(),
    authContext: request.auth,
    data: request.data,
  });
});

exports.setDepartmentAdminStatus = onCall(async (request) => {
  const db = getNamedDb();
  const callerUid = await verifyActiveSuperAdmin(db, request.auth);

  const { targetUid, isActive } = request.data || {};
  if (!targetUid || typeof targetUid !== 'string' || !targetUid.trim()) {
    throw new HttpsError('invalid-argument', 'Valid targetUid is required.');
  }
  if (typeof isActive !== 'boolean') {
    throw new HttpsError('invalid-argument', 'Boolean isActive is required.');
  }

  const cleanTargetUid = targetUid.trim();
  if (cleanTargetUid === callerUid) {
    throw new HttpsError(
      'failed-precondition',
      'Super Admin cannot modify their own active status.'
    );
  }

  const now = FieldValue.serverTimestamp();
  const adminRef = db.collection('admins').doc(cleanTargetUid);
  const auditRef = db.collection('audit_logs').doc();

  await db.runTransaction(async (tx) => {
    const snap = await tx.get(adminRef);
    if (!snap.exists) {
      throw new HttpsError('not-found', `Administrator ${cleanTargetUid} not found.`);
    }
    const existing = snap.data();
    if (existing.role !== 'department_admin') {
      throw new HttpsError(
        'permission-denied',
        'Only department_admin accounts can be activated or deactivated via this operation.'
      );
    }

    tx.update(adminRef, {
      isActive,
      updatedAt: now,
    });

    tx.set(auditRef, {
      id: auditRef.id,
      actorUid: callerUid,
      actorRole: 'super_admin',
      assignedDepartmentId: '',
      action: isActive ? 'ACTIVATE_ADMIN' : 'DEACTIVATE_ADMIN',
      targetCollection: 'admins',
      targetDocumentId: cleanTargetUid,
      details: `${isActive ? 'Activated' : 'Deactivated'} Department Admin ${existing.email} (${cleanTargetUid})`,
      timestamp: now,
    });
  });

  return { uid: cleanTargetUid, isActive };
});

exports.updateDepartmentAdminAssignment = onCall(async (request) => {
  const db = getNamedDb();
  const callerUid = await verifyActiveSuperAdmin(db, request.auth);

  const { targetUid, facultyId, departmentId } = request.data || {};
  if (!targetUid || typeof targetUid !== 'string' || !targetUid.trim()) {
    throw new HttpsError('invalid-argument', 'Valid targetUid is required.');
  }
  if (!facultyId || !departmentId) {
    throw new HttpsError(
      'invalid-argument',
      'Both facultyId and departmentId are required.'
    );
  }

  const cleanTargetUid = targetUid.trim();
  const cleanFacultyId = facultyId.trim();
  const cleanDepartmentId = departmentId.trim();

  if (cleanTargetUid === callerUid) {
    throw new HttpsError(
      'failed-precondition',
      'Super Admin cannot reassign their own administrator record.'
    );
  }

  const [facSnap, deptSnap] = await Promise.all([
    db.collection('faculties').doc(cleanFacultyId).get(),
    db.collection('departments').doc(cleanDepartmentId).get(),
  ]);
  if (!facSnap.exists || !deptSnap.exists) {
    throw new HttpsError(
      'failed-precondition',
      'Selected faculty or department does not exist.'
    );
  }
  if (deptSnap.data().facultyId !== cleanFacultyId) {
    throw new HttpsError(
      'failed-precondition',
      'Selected department does not belong to the selected faculty.'
    );
  }

  const now = FieldValue.serverTimestamp();
  const adminRef = db.collection('admins').doc(cleanTargetUid);
  const auditRef = db.collection('audit_logs').doc();

  await db.runTransaction(async (tx) => {
    const snap = await tx.get(adminRef);
    if (!snap.exists) {
      throw new HttpsError('not-found', `Administrator ${cleanTargetUid} not found.`);
    }
    const existing = snap.data();
    if (existing.role !== 'department_admin') {
      throw new HttpsError(
        'permission-denied',
        'Only department_admin accounts can be reassigned to a department.'
      );
    }

    tx.update(adminRef, {
      facultyId: cleanFacultyId,
      departmentId: cleanDepartmentId,
      updatedAt: now,
    });

    tx.set(auditRef, {
      id: auditRef.id,
      actorUid: callerUid,
      actorRole: 'super_admin',
      assignedDepartmentId: '',
      action: 'UPDATE_ADMIN_ASSIGNMENT',
      targetCollection: 'admins',
      targetDocumentId: cleanTargetUid,
      details: `Reassigned Department Admin ${existing.email} to ${cleanDepartmentId} (${cleanFacultyId})`,
      timestamp: now,
    });
  });

  return {
    uid: cleanTargetUid,
    facultyId: cleanFacultyId,
    departmentId: cleanDepartmentId,
  };
});
