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

exports.provisionDepartmentAdmin = onCall(async (request) => {
  const db = getNamedDb();
  const callerUid = await verifyActiveSuperAdmin(db, request.auth);

  const {
    targetUid,
    fullName,
    email,
    facultyId,
    departmentId,
  } = request.data || {};

  if (!fullName || typeof fullName !== 'string' || fullName.trim().length < 2) {
    throw new HttpsError('invalid-argument', 'Valid fullName is required.');
  }
  if (!email || typeof email !== 'string' || !email.includes('@')) {
    throw new HttpsError('invalid-argument', 'Valid email is required.');
  }
  if (!facultyId || !departmentId) {
    throw new HttpsError(
      'invalid-argument',
      'Both facultyId and departmentId are required for a Department Admin.'
    );
  }

  const normalizedEmail = email.trim().toLowerCase();
  const cleanFacultyId = facultyId.trim();
  const cleanDepartmentId = departmentId.trim();

  // Validate faculty and department relationship on the server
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

  // Resolve or create Firebase Auth user via Admin SDK without touching caller session
  let resolvedUid = typeof targetUid === 'string' ? targetUid.trim() : '';
  if (resolvedUid) {
    try {
      await admin.auth().getUser(resolvedUid);
    } catch (_) {
      throw new HttpsError(
        'not-found',
        `Firebase Auth user with UID ${resolvedUid} was not found.`
      );
    }
  } else {
    try {
      const existingUser = await admin.auth().getUserByEmail(normalizedEmail);
      resolvedUid = existingUser.uid;
    } catch (_) {
      const createdUser = await admin.auth().createUser({
        email: normalizedEmail,
        displayName: fullName.trim(),
        emailVerified: true,
      });
      resolvedUid = createdUser.uid;
    }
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

  await db.runTransaction(async (tx) => {
    const existingTargetSnap = await tx.get(adminRef);
    if (existingTargetSnap.exists && existingTargetSnap.data().role === 'super_admin') {
      throw new HttpsError(
        'failed-precondition',
        'Cannot overwrite an existing SUPER_ADMIN authorization record.'
      );
    }

    tx.set(adminRef, {
      uid: resolvedUid,
      fullName: fullName.trim(),
      email: normalizedEmail,
      role: 'department_admin',
      facultyId: cleanFacultyId,
      departmentId: cleanDepartmentId,
      isActive: true,
      createdBy: callerUid,
      createdAt: existingTargetSnap.exists
        ? existingTargetSnap.data().createdAt || now
        : now,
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
      details: `Provisioned Department Admin ${normalizedEmail} for ${cleanDepartmentId} (${cleanFacultyId})`,
      timestamp: now,
    });
  });

  return { uid: resolvedUid, role: 'department_admin', status: 'active' };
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
