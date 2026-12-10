const test = require('node:test');
const assert = require('node:assert/strict');
const { HttpsError } = require('firebase-functions/v2/https');
const { provisionDepartmentAdminHandler } = require('./index');

/**
 * Lightweight in-memory Firestore & Firebase Auth test harness for verifying
 * `provisionDepartmentAdminHandler` security invariants, automatic Auth UID resolution,
 * duplicate protection, and rollback without requiring external network access.
 */
function createFakeEnvironment({
  initialDocs = {},
  initialAuthUsers = {},
  failTransaction = false,
} = {}) {
  const store = new Map(Object.entries(initialDocs).map(([k, v]) => [k, { ...v }]));
  const authUsersByUid = new Map();
  const authUsersByEmail = new Map();
  let createdAuthUsersCount = 0;
  let deletedAuthUids = [];
  let autoIdCounter = 1;

  for (const user of Object.values(initialAuthUsers)) {
    authUsersByUid.set(user.uid, { ...user });
    authUsersByEmail.set(user.email.toLowerCase(), { ...user });
  }

  const fakeAuth = {
    async getUserByEmail(email) {
      const normalized = email.trim().toLowerCase();
      const found = authUsersByEmail.get(normalized);
      if (!found) {
        const err = new Error('There is no user record corresponding to the provided identifier.');
        err.code = 'auth/user-not-found';
        throw err;
      }
      return { ...found };
    },
    async createUser({ email, displayName, emailVerified }) {
      const normalized = email.trim().toLowerCase();
      if (authUsersByEmail.has(normalized)) {
        const err = new Error('The email address is already in use by another account.');
        err.code = 'auth/email-already-exists';
        throw err;
      }
      createdAuthUsersCount += 1;
      const uid = `generated_uid_${createdAuthUsersCount}`;
      const record = {
        uid,
        email: normalized,
        displayName,
        emailVerified: Boolean(emailVerified),
        disabled: false,
      };
      authUsersByUid.set(uid, record);
      authUsersByEmail.set(normalized, record);
      return { ...record };
    },
    async deleteUser(uid) {
      deletedAuthUids.push(uid);
      const existing = authUsersByUid.get(uid);
      if (existing) {
        authUsersByUid.delete(uid);
        authUsersByEmail.delete(existing.email.toLowerCase());
      }
    },
  };

  function makeDocRef(collectionName, docId) {
    const path = `${collectionName}/${docId}`;
    return {
      id: docId,
      path,
      async get() {
        const data = store.get(path);
        return {
          id: docId,
          exists: data !== undefined,
          data: () => (data !== undefined ? { ...data } : undefined),
        };
      },
    };
  }

  const fakeDb = {
    collection(collectionName) {
      return {
        doc(docId) {
          const resolvedId = docId || `auto_${autoIdCounter++}`;
          return makeDocRef(collectionName, resolvedId);
        },
        where(field, op, value) {
          assert.equal(op, '==');
          return {
            limit(n) {
              return {
                async get() {
                  const matched = [];
                  for (const [path, docData] of store.entries()) {
                    if (path.startsWith(`${collectionName}/`) && docData[field] === value) {
                      const id = path.slice(collectionName.length + 1);
                      matched.push({ id, data: () => ({ ...docData }) });
                      if (matched.length >= n) break;
                    }
                  }
                  return {
                    empty: matched.length === 0,
                    size: matched.length,
                    docs: matched,
                  };
                },
              };
            },
          };
        },
      };
    },
    async runTransaction(fn) {
      if (failTransaction) {
        throw new Error('Simulated Firestore transaction failure');
      }
      const stagedWrites = [];
      const tx = {
        async get(ref) {
          return ref.get();
        },
        set(ref, value) {
          stagedWrites.push({ path: ref.path, value: { ...value } });
        },
      };
      const result = await fn(tx);
      for (const write of stagedWrites) {
        store.set(write.path, write.value);
      }
      return result;
    },
  };

  return {
    db: fakeDb,
    auth: fakeAuth,
    store,
    authUsersByUid,
    authUsersByEmail,
    getCreatedAuthUsersCount: () => createdAuthUsersCount,
    getDeletedAuthUids: () => deletedAuthUids,
  };
}

function baseAcademicDocs() {
  return {
    'admins/super_uid_1': {
      uid: 'super_uid_1',
      fullName: 'WCU Super Admin',
      email: 'super@wcu.edu.et',
      role: 'super_admin',
      isActive: true,
    },
    'admins/dept_uid_1': {
      uid: 'dept_uid_1',
      fullName: 'Existing Dept Admin',
      email: 'dept1@wcu.edu.et',
      role: 'department_admin',
      facultyId: 'fac_eng_tech',
      departmentId: 'dep_cs',
      isActive: true,
    },
    'admins/inactive_super_uid': {
      uid: 'inactive_super_uid',
      fullName: 'Disabled Super Admin',
      email: 'inactive.super@wcu.edu.et',
      role: 'super_admin',
      isActive: false,
    },
    'faculties/fac_eng_tech': {
      id: 'fac_eng_tech',
      name: 'College of Engineering and Technology',
      isActive: true,
    },
    'faculties/fac_med_health': {
      id: 'fac_med_health',
      name: 'College of Medicine and Health Sciences',
      isActive: true,
    },
    'departments/dep_se': {
      id: 'dep_se',
      name: 'Software Engineering',
      facultyId: 'fac_eng_tech',
      isActive: true,
    },
    'departments/dep_nurs': {
      id: 'dep_nurs',
      name: 'Comprehensive Nursing',
      facultyId: 'fac_med_health',
      isActive: true,
    },
  };
}

test('creates Firebase Auth user automatically without manual UID and links /admins/{uid}', async () => {
  const env = createFakeEnvironment({
    initialDocs: baseAcademicDocs(),
  });

  const result = await provisionDepartmentAdminHandler({
    db: env.db,
    auth: env.auth,
    authContext: { uid: 'super_uid_1' },
    data: {
      fullName: 'Dr. Selamawit Bekele',
      email: 'Selamawit.Bekele@WCU.EDU.ET',
      facultyId: 'fac_eng_tech',
      departmentId: 'dep_se',
    },
  });

  assert.equal(result.authAccountCreated, true);
  assert.equal(result.uid, 'generated_uid_1');
  assert.equal(result.email, 'selamawit.bekele@wcu.edu.et');
  assert.equal(result.role, 'department_admin');
  assert.equal(result.facultyId, 'fac_eng_tech');
  assert.equal(result.departmentId, 'dep_se');
  assert.equal(env.getCreatedAuthUsersCount(), 1);

  const savedAdmin = env.store.get('admins/generated_uid_1');
  assert.ok(savedAdmin, 'Firestore /admins/{uid} document must be created with backend UID');
  assert.equal(savedAdmin.uid, 'generated_uid_1');
  assert.equal(savedAdmin.role, 'department_admin');
  assert.equal(savedAdmin.isActive, true);
  assert.equal(savedAdmin.createdBy, 'super_uid_1');
});

test('reuses existing Firebase Auth account safely without creating duplicate Auth users', async () => {
  const env = createFakeEnvironment({
    initialDocs: baseAcademicDocs(),
    initialAuthUsers: {
      existing_auth_uid_42: {
        uid: 'existing_auth_uid_42',
        email: 'existing.chair@wcu.edu.et',
        displayName: 'Existing Chair',
        disabled: false,
      },
    },
  });

  const result = await provisionDepartmentAdminHandler({
    db: env.db,
    auth: env.auth,
    authContext: { uid: 'super_uid_1' },
    data: {
      fullName: 'Dr. Existing Chair',
      email: 'existing.chair@wcu.edu.et',
      facultyId: 'fac_eng_tech',
      departmentId: 'dep_se',
    },
  });

  assert.equal(result.authAccountCreated, false);
  assert.equal(result.uid, 'existing_auth_uid_42');
  assert.equal(env.getCreatedAuthUsersCount(), 0, 'Must NOT create a duplicate Auth user');

  const savedAdmin = env.store.get('admins/existing_auth_uid_42');
  assert.ok(savedAdmin);
  assert.equal(savedAdmin.uid, 'existing_auth_uid_42');
  assert.equal(savedAdmin.role, 'department_admin');
});

test('blocks duplicate administrator creation for an email already in /admins', async () => {
  const env = createFakeEnvironment({
    initialDocs: baseAcademicDocs(),
    initialAuthUsers: {
      dept_uid_1: {
        uid: 'dept_uid_1',
        email: 'dept1@wcu.edu.et',
        disabled: false,
      },
    },
  });

  await assert.rejects(
    () =>
      provisionDepartmentAdminHandler({
        db: env.db,
        auth: env.auth,
        authContext: { uid: 'super_uid_1' },
        data: {
          fullName: 'Duplicate Dept Admin',
          email: 'dept1@wcu.edu.et',
          facultyId: 'fac_eng_tech',
          departmentId: 'dep_se',
        },
      }),
    (err) => err instanceof HttpsError && err.code === 'already-exists'
  );
  assert.equal(env.getCreatedAuthUsersCount(), 0);
});

test('ignores forged client targetUid and role elevation attempts', async () => {
  const env = createFakeEnvironment({
    initialDocs: baseAcademicDocs(),
  });

  const result = await provisionDepartmentAdminHandler({
    db: env.db,
    auth: env.auth,
    authContext: { uid: 'super_uid_1' },
    data: {
      targetUid: 'forged_manual_uid_999',
      role: 'super_admin',
      fullName: 'Dr. Dawit Hailu',
      email: 'dawit.hailu@wcu.edu.et',
      facultyId: 'fac_eng_tech',
      departmentId: 'dep_se',
    },
  });

  assert.equal(result.uid, 'generated_uid_1');
  assert.equal(result.role, 'department_admin');
  assert.equal(env.store.has('admins/forged_manual_uid_999'), false);
  assert.equal(env.store.get('admins/generated_uid_1').role, 'department_admin');
});

test('rejects unauthenticated, student, department admin, and inactive super admin callers', async () => {
  const env = createFakeEnvironment({
    initialDocs: baseAcademicDocs(),
  });
  const payload = {
    fullName: 'Unauthorized Target',
    email: 'target@wcu.edu.et',
    facultyId: 'fac_eng_tech',
    departmentId: 'dep_se',
  };

  await assert.rejects(
    () => provisionDepartmentAdminHandler({ db: env.db, auth: env.auth, authContext: null, data: payload }),
    (err) => err instanceof HttpsError && err.code === 'unauthenticated'
  );

  await assert.rejects(
    () =>
      provisionDepartmentAdminHandler({
        db: env.db,
        auth: env.auth,
        authContext: { uid: 'random_student_uid' },
        data: payload,
      }),
    (err) => err instanceof HttpsError && err.code === 'permission-denied'
  );

  await assert.rejects(
    () =>
      provisionDepartmentAdminHandler({
        db: env.db,
        auth: env.auth,
        authContext: { uid: 'dept_uid_1' },
        data: payload,
      }),
    (err) => err instanceof HttpsError && err.code === 'permission-denied'
  );

  await assert.rejects(
    () =>
      provisionDepartmentAdminHandler({
        db: env.db,
        auth: env.auth,
        authContext: { uid: 'inactive_super_uid' },
        data: payload,
      }),
    (err) => err instanceof HttpsError && err.code === 'permission-denied'
  );

  assert.equal(env.getCreatedAuthUsersCount(), 0);
});

test('rejects mismatched faculty/department before creating any Auth account', async () => {
  const env = createFakeEnvironment({
    initialDocs: baseAcademicDocs(),
  });

  await assert.rejects(
    () =>
      provisionDepartmentAdminHandler({
        db: env.db,
        auth: env.auth,
        authContext: { uid: 'super_uid_1' },
        data: {
          fullName: 'Dr. Mismatch',
          email: 'mismatch@wcu.edu.et',
          facultyId: 'fac_eng_tech',
          departmentId: 'dep_nurs',
        },
      }),
    (err) => err instanceof HttpsError && err.code === 'failed-precondition'
  );
  assert.equal(env.getCreatedAuthUsersCount(), 0);
});

test('rolls back newly created Firebase Auth user if Firestore transaction fails', async () => {
  const env = createFakeEnvironment({
    initialDocs: baseAcademicDocs(),
    failTransaction: true,
  });

  await assert.rejects(
    () =>
      provisionDepartmentAdminHandler({
        db: env.db,
        auth: env.auth,
        authContext: { uid: 'super_uid_1' },
        data: {
          fullName: 'Dr. Rollback Test',
          email: 'rollback@wcu.edu.et',
          facultyId: 'fac_eng_tech',
          departmentId: 'dep_se',
        },
      }),
    /Simulated Firestore transaction failure/
  );

  assert.equal(env.getCreatedAuthUsersCount(), 1);
  assert.deepEqual(env.getDeletedAuthUids(), ['generated_uid_1']);
  assert.equal(env.authUsersByEmail.has('rollback@wcu.edu.et'), false);
});
