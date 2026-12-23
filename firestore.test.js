const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require('@firebase/rules-unit-testing');
const { test, before, after, beforeEach } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || 'demo-no-project';
const STUDENT_ALICE_UID = 'student_alice_123';
const STUDENT_BOB_UID = 'student_bob_456';
const ADMIN_UID = 'admin_wcu_001';

const [emulatorHost, emulatorPortStr] = (
  process.env.FIRESTORE_EMULATOR_HOST || '127.0.0.1:8085'
).split(':');
const emulatorPort = parseInt(emulatorPortStr, 10);

function validStudentPayload(uid, overrides = {}) {
  return {
    uid,
    fullName: 'Abebe Kebede',
    email: 'abebe.kebede@wcu.edu.et',
    studentId: 'WCU/1420/16',
    role: 'student',
    facultyId: 'fac_eng_tech',
    departmentId: 'dep_se',
    yearOfStudy: 3,
    academicYear: '2026/27',
    semester: 'Semester I',
    registrationStatus: 'PENDING',
    rejectionReason: '',
    isActive: true,
    createdAt: new Date(Date.now() - 1000),
    updatedAt: new Date(Date.now() - 1000),
    ...overrides,
  };
}

function validEvaluationPayload(evaluationId, studentId, overrides = {}) {
  const categoryRatings = {
    cat_1: 4.67,
    cat_2: 4.33,
    cat_3: 5.0,
    cat_4: 4.67,
    cat_5: 4.33,
    cat_6: 5.0,
  };
  const questionRatings = {};
  for (let i = 1; i <= 18; i++) {
    questionRatings[`q_${i}`] = 5;
  }
  return {
    evaluationId,
    studentId,
    teacherId: 'tch_01',
    courseId: 'crs_se301',
    departmentId: 'dep_se',
    facultyId: 'fac_eng_tech',
    semesterId: 'sem_2026_1',
    academicYear: '2026/27',
    categoryRatings,
    questionRatings,
    overallScore: 4.67,
    comment: 'Clear explanations and well-organized lab sessions.',
    submittedAt: new Date(Date.now() - 500),
    status: 'submitted',
    ...overrides,
  };
}

before(async () => {
  const rules = fs.readFileSync('./firestore.rules', 'utf8');
  testEnv = await initializeTestEnvironment({
    projectId: PROJECT_ID,
    firestore: {
      rules,
      host: emulatorHost,
      port: emulatorPort,
    },
  });
});

after(async () => {
  if (testEnv) {
    await testEnv.cleanup();
  }
});

beforeEach(async () => {
  if (testEnv) {
    await testEnv.clearFirestore();
    await testEnv.withSecurityRulesDisabled(async (ctx) => {
      const db = ctx.firestore();
      await db.collection('faculties').doc('fac_eng_tech').set({
        id: 'fac_eng_tech',
        name: 'College of Engineering and Technology',
        description: 'Engineering and Technology',
        isActive: true,
      });
      await db.collection('departments').doc('dep_se').set({
        id: 'dep_se',
        name: 'Software Engineering',
        facultyId: 'fac_eng_tech',
        description: 'Software Engineering',
        isActive: true,
      });
      await db.collection('departments').doc('dep_cs').set({
        id: 'dep_cs',
        name: 'Computer Science',
        facultyId: 'fac_eng_tech',
        description: 'Computer Science',
        isActive: true,
      });
    });
  }
});

test('1. Unauthenticated user cannot read or create user profiles', async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  await assertFails(unauthDb.collection('users').doc(STUDENT_ALICE_UID).get());
  await assertFails(
    unauthDb
      .collection('users')
      .doc(STUDENT_ALICE_UID)
      .set(validStudentPayload(STUDENT_ALICE_UID))
  );
});

test('2. Authenticated student can create their own valid student profile', async () => {
  const aliceDb = testEnv.authenticatedContext(STUDENT_ALICE_UID).firestore();
  await assertSucceeds(
    aliceDb
      .collection('users')
      .doc(STUDENT_ALICE_UID)
      .set(validStudentPayload(STUDENT_ALICE_UID))
  );
  await assertSucceeds(
    aliceDb.collection('users').doc(STUDENT_ALICE_UID).get()
  );
});

test('3. Student role escalation prevention: student cannot self-assign admin role on create', async () => {
  const aliceDb = testEnv.authenticatedContext(STUDENT_ALICE_UID).firestore();
  await assertFails(
    aliceDb
      .collection('users')
      .doc(STUDENT_ALICE_UID)
      .set(validStudentPayload(STUDENT_ALICE_UID, { role: 'admin' }))
  );
});

test('4. Student role escalation prevention: student cannot escalate role to admin on update', async () => {
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx
      .firestore()
      .collection('users')
      .doc(STUDENT_ALICE_UID)
      .set(validStudentPayload(STUDENT_ALICE_UID));
  });

  const aliceDb = testEnv.authenticatedContext(STUDENT_ALICE_UID).firestore();
  await assertFails(
    aliceDb.collection('users').doc(STUDENT_ALICE_UID).update({
      role: 'admin',
      updatedAt: new Date(Date.now() - 500),
    })
  );
});

test('5. Student can update own permitted profile fields (fullName, departmentId, yearOfStudy)', async () => {
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx
      .firestore()
      .collection('users')
      .doc(STUDENT_ALICE_UID)
      .set(validStudentPayload(STUDENT_ALICE_UID));
  });

  const aliceDb = testEnv.authenticatedContext(STUDENT_ALICE_UID).firestore();
  await assertSucceeds(
    aliceDb.collection('users').doc(STUDENT_ALICE_UID).update({
      fullName: 'Abebe Kebede Tadesse',
      yearOfStudy: 4,
      updatedAt: new Date(Date.now() - 500),
    })
  );
});

test('6. PII isolation: Student cannot read or update another student profile', async () => {
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx
      .firestore()
      .collection('users')
      .doc(STUDENT_BOB_UID)
      .set(validStudentPayload(STUDENT_BOB_UID, { email: 'bob@wcu.edu.et' }));
  });

  const aliceDb = testEnv.authenticatedContext(STUDENT_ALICE_UID).firestore();
  await assertFails(aliceDb.collection('users').doc(STUDENT_BOB_UID).get());
  await assertFails(
    aliceDb.collection('users').doc(STUDENT_BOB_UID).update({
      fullName: 'Tampered Name',
      updatedAt: new Date(Date.now() - 500),
    })
  );
});

test('7. Query Enforcer: Student cannot list all users without uid filter', async () => {
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx
      .firestore()
      .collection('users')
      .doc(STUDENT_ALICE_UID)
      .set(validStudentPayload(STUDENT_ALICE_UID));
    await ctx
      .firestore()
      .collection('users')
      .doc(STUDENT_BOB_UID)
      .set(validStudentPayload(STUDENT_BOB_UID));
  });

  const aliceDb = testEnv.authenticatedContext(STUDENT_ALICE_UID).firestore();
  await assertFails(aliceDb.collection('users').get());
  await assertSucceeds(
    aliceDb.collection('users').where('uid', '==', STUDENT_ALICE_UID).get()
  );
});

test('8. Shadow update rejection: Student cannot inject unauthorized extra fields', async () => {
  const aliceDb = testEnv.authenticatedContext(STUDENT_ALICE_UID).firestore();
  await assertFails(
    aliceDb
      .collection('users')
      .doc(STUDENT_ALICE_UID)
      .set(validStudentPayload(STUDENT_ALICE_UID, { isSuperUser: true }))
  );
});

test('9. Unauthorized admin registry access: Student cannot write to /admins/{uid}', async () => {
  const aliceDb = testEnv.authenticatedContext(STUDENT_ALICE_UID).firestore();
  await assertFails(
    aliceDb.collection('admins').doc(STUDENT_ALICE_UID).set({
      uid: STUDENT_ALICE_UID,
      email: 'abebe.kebede@wcu.edu.et',
      createdAt: new Date(Date.now() - 500),
    })
  );
});

test('10. Authorized Admin (in /admins/{uid}) can read and manage student profiles', async () => {
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection('admins').doc(ADMIN_UID).set({
      uid: ADMIN_UID,
      fullName: 'WCU Super Admin',
      email: 'admin.qa@wcu.edu.et',
      role: 'super_admin',
      isActive: true,
      createdBy: 'system_bootstrap',
      createdAt: new Date(Date.now() - 1000),
      updatedAt: new Date(Date.now() - 1000),
    });
    await ctx
      .firestore()
      .collection('users')
      .doc(STUDENT_ALICE_UID)
      .set(validStudentPayload(STUDENT_ALICE_UID));
  });

  const adminDb = testEnv.authenticatedContext(ADMIN_UID).firestore();
  await assertSucceeds(adminDb.collection('users').doc(STUDENT_ALICE_UID).get());
  await assertSucceeds(adminDb.collection('users').get());
  await assertSucceeds(
    adminDb.collection('users').doc(STUDENT_ALICE_UID).update({
      isActive: false,
      updatedAt: new Date(Date.now() - 200),
    })
  );
});

test('11. Phase 3A: Academic collections allow approved verified student read but restrict writes to Admin', async () => {
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection('admins').doc(ADMIN_UID).set({
      uid: ADMIN_UID,
      fullName: 'WCU Super Admin',
      email: 'admin.qa@wcu.edu.et',
      role: 'super_admin',
      isActive: true,
      createdBy: 'system_bootstrap',
      createdAt: new Date(Date.now() - 1000),
      updatedAt: new Date(Date.now() - 1000),
    });
    await db.collection('users').doc(STUDENT_ALICE_UID).set(
      validStudentPayload(STUDENT_ALICE_UID, { registrationStatus: 'APPROVED' })
    );
  });

  const adminDb = testEnv.authenticatedContext(ADMIN_UID).firestore();
  const aliceDb = testEnv
    .authenticatedContext(STUDENT_ALICE_UID, {
      email: 'abebe.kebede@wcu.edu.et',
      email_verified: true,
    })
    .firestore();

  const teacherDoc = {
    id: 'tch_01',
    fullName: 'Dr. Tesfaye Worku',
    email: 'tesfaye.worku@wcu.edu.et',
    profileImage: '',
    facultyId: 'fac_eng_tech',
    departmentId: 'dep_se',
    specialization: 'Distributed Systems & Software Architecture',
    isActive: true,
  };

  await assertSucceeds(adminDb.collection('teachers').doc('tch_01').set(teacherDoc));
  await assertFails(aliceDb.collection('teachers').doc('tch_02').set({ ...teacherDoc, id: 'tch_02' }));
  await assertSucceeds(aliceDb.collection('teachers').doc('tch_01').get());
});

test('12. Phase 3A: Evaluation submission enforces department eligibility, composite ID duplicate prevention, and immutability', async () => {
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection('users').doc(STUDENT_ALICE_UID).set(
      validStudentPayload(STUDENT_ALICE_UID, { registrationStatus: 'APPROVED' })
    );
    await db.collection('users').doc(STUDENT_BOB_UID).set(
      validStudentPayload(STUDENT_BOB_UID, {
        email: 'bob@wcu.edu.et',
        departmentId: 'dep_nurs',
        registrationStatus: 'APPROVED',
      })
    );
    await db.collection('teachers').doc('tch_01').set({
      id: 'tch_01',
      fullName: 'Dr. Tesfaye Worku',
      email: 'tesfaye.worku@wcu.edu.et',
      profileImage: '',
      facultyId: 'fac_eng_tech',
      departmentId: 'dep_se',
      specialization: 'Software Architecture',
      isActive: true,
    });
    await db.collection('courses').doc('crs_se301').set({
      id: 'crs_se301',
      courseCode: 'SEng3011',
      courseName: 'Software Architecture',
      teacherId: 'tch_01',
      departmentId: 'dep_se',
      semesterId: 'sem_2026_1',
      academicYear: '2026/27',
      yearOfStudy: 3,
      semester: 'Semester 1',
      isActive: true,
    });
  });

  const aliceDb = testEnv
    .authenticatedContext(STUDENT_ALICE_UID, {
      email: 'abebe.kebede@wcu.edu.et',
      email_verified: true,
    })
    .firestore();
  const bobDb = testEnv
    .authenticatedContext(STUDENT_BOB_UID, {
      email: 'bob@wcu.edu.et',
      email_verified: true,
    })
    .firestore();

  const evalId = `${STUDENT_ALICE_UID}_tch_01_crs_se301_sem_2026_1`;

  // Alice (in dep_se) can submit her evaluation once
  await assertSucceeds(
    aliceDb
      .collection('evaluations')
      .doc(evalId)
      .set(validEvaluationPayload(evalId, STUDENT_ALICE_UID))
  );

  // Duplicate submission or rating modification is rejected (allow update: if false)
  await assertFails(
    aliceDb
      .collection('evaluations')
      .doc(evalId)
      .set(validEvaluationPayload(evalId, STUDENT_ALICE_UID, { overallScore: 1.0 }))
  );

  // Deletion of submitted evaluation is rejected
  await assertFails(aliceDb.collection('evaluations').doc(evalId).delete());

  // Bob (in dep_nurs) cannot read Alice's evaluation and cannot evaluate a dep_se course
  await assertFails(bobDb.collection('evaluations').doc(evalId).get());
  const bobEvalId = `${STUDENT_BOB_UID}_tch_01_crs_se301_sem_2026_1`;
  await assertFails(
    bobDb
      .collection('evaluations')
      .doc(bobEvalId)
      .set(validEvaluationPayload(bobEvalId, STUDENT_BOB_UID))
  );
});

test('13. Super Admin can create and assign a Department Admin after verifying faculty and department exist', async () => {
  const DEPT_ADMIN_SE_UID = 'dept_admin_se_001';
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection('admins').doc(ADMIN_UID).set({
      uid: ADMIN_UID,
      fullName: 'University Super Admin',
      email: 'super.admin@wcu.edu.et',
      role: 'super_admin',
      isActive: true,
      createdAt: new Date(Date.now() - 2000),
    });
    await db.collection('faculties').doc('fac_eng_tech').set({
      id: 'fac_eng_tech',
      name: 'College of Engineering and Technology',
      description: 'Engineering programs',
      isActive: true,
    });
    await db.collection('departments').doc('dep_se').set({
      id: 'dep_se',
      name: 'Software Engineering',
      facultyId: 'fac_eng_tech',
      description: 'SE department',
      isActive: true,
    });
  });

  const superAdminDb = testEnv.authenticatedContext(ADMIN_UID).firestore();
  await assertSucceeds(
    superAdminDb.collection('admins').doc(DEPT_ADMIN_SE_UID).set({
      uid: DEPT_ADMIN_SE_UID,
      fullName: 'Dr. Dawit Bekele',
      email: 'dawit.bekele@wcu.edu.et',
      role: 'department_admin',
      facultyId: 'fac_eng_tech',
      departmentId: 'dep_se',
      isActive: true,
      createdBy: ADMIN_UID,
      createdAt: new Date(Date.now() - 500),
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Rejects assigning a department that does NOT belong to the specified faculty
  await assertFails(
    superAdminDb.collection('admins').doc('dept_admin_invalid').set({
      uid: 'dept_admin_invalid',
      fullName: 'Invalid Dept Admin',
      email: 'invalid@wcu.edu.et',
      role: 'department_admin',
      facultyId: 'fac_med_health',
      departmentId: 'dep_se',
      isActive: true,
      createdBy: ADMIN_UID,
      createdAt: new Date(Date.now() - 500),
      updatedAt: new Date(Date.now() - 500),
    })
  );
});

test('14. Department Admin can read/manage ONLY their assigned department and is blocked from other departments', async () => {
  const DEPT_ADMIN_SE_UID = 'dept_admin_se_001';
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection('admins').doc(DEPT_ADMIN_SE_UID).set({
      uid: DEPT_ADMIN_SE_UID,
      fullName: 'Dr. Dawit Bekele',
      email: 'dawit.bekele@wcu.edu.et',
      role: 'department_admin',
      facultyId: 'fac_eng_tech',
      departmentId: 'dep_se',
      isActive: true,
      createdBy: ADMIN_UID,
      createdAt: new Date(Date.now() - 1000),
    });
    await db.collection('users').doc(STUDENT_ALICE_UID).set(
      validStudentPayload(STUDENT_ALICE_UID, { departmentId: 'dep_se', facultyId: 'fac_eng_tech' })
    );
    await db.collection('users').doc(STUDENT_BOB_UID).set(
      validStudentPayload(STUDENT_BOB_UID, { departmentId: 'dep_cs', facultyId: 'fac_eng_tech' })
    );
    await db.collection('evaluations').doc('eval_se_1').set(
      validEvaluationPayload('eval_se_1', STUDENT_ALICE_UID, { departmentId: 'dep_se', facultyId: 'fac_eng_tech' })
    );
    await db.collection('evaluations').doc('eval_cs_1').set(
      validEvaluationPayload('eval_cs_1', STUDENT_BOB_UID, { departmentId: 'dep_cs', facultyId: 'fac_eng_tech' })
    );
  });

  const seAdminDb = testEnv.authenticatedContext(DEPT_ADMIN_SE_UID).firestore();

  // Assigned department (dep_se) student & evaluation reads succeed
  await assertSucceeds(seAdminDb.collection('users').doc(STUDENT_ALICE_UID).get());
  await assertSucceeds(seAdminDb.collection('evaluations').doc('eval_se_1').get());

  // Cross-department (dep_cs) student & evaluation reads fail
  await assertFails(seAdminDb.collection('users').doc(STUDENT_BOB_UID).get());
  await assertFails(seAdminDb.collection('evaluations').doc('eval_cs_1').get());

  // Assigned department teacher & course writes succeed
  await assertSucceeds(
    seAdminDb.collection('teachers').doc('tch_se_99').set({
      id: 'tch_se_99',
      fullName: 'Dr. Solomon Tadesse',
      email: 'solomon@wcu.edu.et',
      profileImage: '',
      facultyId: 'fac_eng_tech',
      departmentId: 'dep_se',
      specialization: 'Software Testing',
      isActive: true,
    })
  );
  await assertSucceeds(
    seAdminDb.collection('courses').doc('crs_se_99').set({
      id: 'crs_se_99',
      courseCode: 'SENG499',
      courseName: 'Software Quality Engineering',
      teacherId: 'tch_se_99',
      departmentId: 'dep_se',
      semesterId: 'sem_2026_1',
      academicYear: '2026/27',
      yearOfStudy: 4,
      semester: 'Semester 1',
      isActive: true,
    })
  );

  // Cross-department teacher & course writes fail
  await assertFails(
    seAdminDb.collection('teachers').doc('tch_cs_99').set({
      id: 'tch_cs_99',
      fullName: 'Dr. Other Dept',
      email: 'other@wcu.edu.et',
      profileImage: '',
      facultyId: 'fac_eng_tech',
      departmentId: 'dep_cs',
      specialization: 'AI',
      isActive: true,
    })
  );
  await assertFails(
    seAdminDb.collection('courses').doc('crs_cs_99').set({
      id: 'crs_cs_99',
      courseCode: 'COSC499',
      courseName: 'Compilers',
      teacherId: 'tch_cs_99',
      departmentId: 'dep_cs',
      semesterId: 'sem_2026_1',
      academicYear: '2026/27',
      yearOfStudy: 4,
      semester: 'Semester 1',
      isActive: true,
    })
  );
});

test('15. Department Admin cannot create/modify administrators or change their own assigned department', async () => {
  const DEPT_ADMIN_SE_UID = 'dept_admin_se_001';
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection('admins').doc(DEPT_ADMIN_SE_UID).set({
      uid: DEPT_ADMIN_SE_UID,
      fullName: 'Dr. Dawit Bekele',
      email: 'dawit.bekele@wcu.edu.et',
      role: 'department_admin',
      facultyId: 'fac_eng_tech',
      departmentId: 'dep_se',
      isActive: true,
      createdBy: ADMIN_UID,
      createdAt: new Date(Date.now() - 1000),
    });
  });

  const seAdminDb = testEnv.authenticatedContext(DEPT_ADMIN_SE_UID).firestore();

  // Can read own /admins/{uid} record
  await assertSucceeds(seAdminDb.collection('admins').doc(DEPT_ADMIN_SE_UID).get());

  // Cannot create another admin
  await assertFails(
    seAdminDb.collection('admins').doc('new_admin_99').set({
      uid: 'new_admin_99',
      fullName: 'Unauthorized Admin',
      email: 'unauth@wcu.edu.et',
      role: 'department_admin',
      facultyId: 'fac_eng_tech',
      departmentId: 'dep_se',
      isActive: true,
      createdBy: DEPT_ADMIN_SE_UID,
      createdAt: new Date(Date.now() - 500),
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Cannot modify own assigned department or escalate to super_admin
  await assertFails(
    seAdminDb.collection('admins').doc(DEPT_ADMIN_SE_UID).update({
      departmentId: 'dep_cs',
    })
  );
  await assertFails(
    seAdminDb.collection('admins').doc(DEPT_ADMIN_SE_UID).update({
      role: 'super_admin',
    })
  );
});

test('16. Inactive administrator (isActive == false) cannot perform any admin actions', async () => {
  const INACTIVE_ADMIN_UID = 'inactive_admin_001';
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection('admins').doc(INACTIVE_ADMIN_UID).set({
      uid: INACTIVE_ADMIN_UID,
      fullName: 'Former Dept Admin',
      email: 'former@wcu.edu.et',
      role: 'department_admin',
      facultyId: 'fac_eng_tech',
      departmentId: 'dep_se',
      isActive: false,
      createdBy: ADMIN_UID,
      createdAt: new Date(Date.now() - 1000),
    });
    await db.collection('users').doc(STUDENT_ALICE_UID).set(
      validStudentPayload(STUDENT_ALICE_UID, { departmentId: 'dep_se' })
    );
  });

  const inactiveAdminDb = testEnv.authenticatedContext(INACTIVE_ADMIN_UID).firestore();
  await assertFails(inactiveAdminDb.collection('users').doc(STUDENT_ALICE_UID).get());
  await assertFails(
    inactiveAdminDb.collection('teachers').doc('tch_se_blocked').set({
      id: 'tch_se_blocked',
      fullName: 'Blocked Write',
      email: 'blocked@wcu.edu.et',
      profileImage: '',
      facultyId: 'fac_eng_tech',
      departmentId: 'dep_se',
      specialization: 'None',
      isActive: true,
    })
  );
});

test('17. Phase 5: Export audit logs enforce role, department scope, and valid exportFormat', async () => {
  const DEPT_ADMIN_SE_UID = 'dept_admin_se_001';
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection('admins').doc(ADMIN_UID).set({
      uid: ADMIN_UID,
      fullName: 'University Super Admin',
      email: 'super.admin@wcu.edu.et',
      role: 'super_admin',
      isActive: true,
      createdAt: new Date(Date.now() - 2000),
    });
    await db.collection('admins').doc(DEPT_ADMIN_SE_UID).set({
      uid: DEPT_ADMIN_SE_UID,
      fullName: 'Dr. Dawit Bekele',
      email: 'dawit.bekele@wcu.edu.et',
      role: 'department_admin',
      facultyId: 'fac_eng_tech',
      departmentId: 'dep_se',
      isActive: true,
      createdBy: ADMIN_UID,
      createdAt: new Date(Date.now() - 1000),
    });
  });

  const superAdminDb = testEnv.authenticatedContext(ADMIN_UID).firestore();
  const seAdminDb = testEnv.authenticatedContext(DEPT_ADMIN_SE_UID).firestore();
  const aliceDb = testEnv.authenticatedContext(STUDENT_ALICE_UID).firestore();

  // Super Admin can record university-wide PDF export audit log
  await assertSucceeds(
    superAdminDb.collection('audit_logs').doc('exp_log_super_1').set({
      id: 'exp_log_super_1',
      actorUid: ADMIN_UID,
      actorRole: 'super_admin',
      assignedDepartmentId: '',
      action: 'EXPORT_EVALUATION_REPORT_PDF',
      targetCollection: 'evaluations',
      targetDocumentId: 'UNIVERSITY_WIDE',
      exportFormat: 'PDF',
      reportScope: 'UNIVERSITY_WIDE',
      selectedFilters: 'ALL (Unfiltered)',
      exportedRecordCount: 42,
      details: 'Exported university-wide PDF report',
      timestamp: new Date(Date.now() - 200),
    })
  );

  // Department Admin can record own-department XLSX export audit log
  await assertSucceeds(
    seAdminDb.collection('audit_logs').doc('exp_log_dept_1').set({
      id: 'exp_log_dept_1',
      actorUid: DEPT_ADMIN_SE_UID,
      actorRole: 'department_admin',
      assignedDepartmentId: 'dep_se',
      action: 'EXPORT_EVALUATION_REPORT_XLSX',
      targetCollection: 'evaluations',
      targetDocumentId: 'dep_se',
      exportFormat: 'XLSX',
      reportScope: 'DEPARTMENT:dep_se',
      selectedFilters: 'faculty=fac_eng_tech, department=dep_se',
      exportedRecordCount: 14,
      details: 'Exported department XLSX report',
      timestamp: new Date(Date.now() - 200),
    })
  );

  // Department Admin CANNOT forge an audit log for another department
  await assertFails(
    seAdminDb.collection('audit_logs').doc('exp_log_dept_forged').set({
      id: 'exp_log_dept_forged',
      actorUid: DEPT_ADMIN_SE_UID,
      actorRole: 'department_admin',
      assignedDepartmentId: 'dep_cs',
      action: 'EXPORT_EVALUATION_REPORT_PDF',
      targetCollection: 'evaluations',
      targetDocumentId: 'dep_cs',
      exportFormat: 'PDF',
      reportScope: 'DEPARTMENT:dep_cs',
      selectedFilters: 'department=dep_cs',
      exportedRecordCount: 10,
      details: 'Forged cross-department export log',
      timestamp: new Date(Date.now() - 200),
    })
  );

  // Student CANNOT write or read export audit logs
  await assertFails(
    aliceDb.collection('audit_logs').doc('exp_log_student').set({
      id: 'exp_log_student',
      actorUid: STUDENT_ALICE_UID,
      actorRole: 'student',
      assignedDepartmentId: 'dep_se',
      action: 'EXPORT_EVALUATION_REPORT_PDF',
      targetCollection: 'evaluations',
      targetDocumentId: 'dep_se',
      exportFormat: 'PDF',
      reportScope: 'DEPARTMENT:dep_se',
      selectedFilters: 'ALL',
      exportedRecordCount: 1,
      details: 'Student export attempt',
      timestamp: new Date(Date.now() - 200),
    })
  );
  await assertFails(aliceDb.collection('audit_logs').doc('exp_log_dept_1').get());
});

test('18. Student registration allows @wcu.edu.et and @gmail.com and rejects other domains or invalid formats', async () => {
  const gmailDb = testEnv.authenticatedContext(STUDENT_ALICE_UID).firestore();
  await assertSucceeds(
    gmailDb
      .collection('users')
      .doc(STUDENT_ALICE_UID)
      .set(validStudentPayload(STUDENT_ALICE_UID, { email: 'student@gmail.com' }))
  );

  const wcuDb = testEnv.authenticatedContext(STUDENT_BOB_UID).firestore();
  await assertSucceeds(
    wcuDb
      .collection('users')
      .doc(STUDENT_BOB_UID)
      .set(validStudentPayload(STUDENT_BOB_UID, { email: 'student@wcu.edu.et' }))
  );

  for (const invalidEmail of [
    'student@yahoo.com',
    'student@hotmail.com',
    'not-an-email',
    '@gmail.com',
    '.student@gmail.com',
    'student.@gmail.com',
    'student..name@gmail.com',
    'student@gmail.com.evil.com',
    'student@mail.gmail.com',
  ]) {
    const uid = `bad_${invalidEmail.replace(/[^a-z0-9]/gi, '_')}`.slice(0, 40);
    const badDb = testEnv.authenticatedContext(uid).firestore();
    await assertFails(
      badDb
        .collection('users')
        .doc(uid)
        .set(validStudentPayload(uid, { email: invalidEmail }))
    );
  }
});

test('19. Student cannot self-approve on create or update', async () => {
  const aliceDb = testEnv.authenticatedContext(STUDENT_ALICE_UID).firestore();

  // Cannot create profile directly as APPROVED
  await assertFails(
    aliceDb
      .collection('users')
      .doc(STUDENT_ALICE_UID)
      .set(validStudentPayload(STUDENT_ALICE_UID, { registrationStatus: 'APPROVED' }))
  );

  // Create valid PENDING profile
  await assertSucceeds(
    aliceDb
      .collection('users')
      .doc(STUDENT_ALICE_UID)
      .set(validStudentPayload(STUDENT_ALICE_UID, { registrationStatus: 'PENDING' }))
  );

  // Cannot update registrationStatus to APPROVED
  await assertFails(
    aliceDb.collection('users').doc(STUDENT_ALICE_UID).update({
      registrationStatus: 'APPROVED',
      updatedAt: new Date(Date.now() - 200),
    })
  );
});

test('20. PENDING, REJECTED, and unverified students cannot read teachers/courses or submit evaluations', async () => {
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection('users').doc(STUDENT_ALICE_UID).set(
      validStudentPayload(STUDENT_ALICE_UID, { registrationStatus: 'PENDING' })
    );
    await db.collection('users').doc(STUDENT_BOB_UID).set(
      validStudentPayload(STUDENT_BOB_UID, {
        email: 'bob@wcu.edu.et',
        registrationStatus: 'APPROVED',
      })
    );
    await db.collection('teachers').doc('tch_01').set({
      id: 'tch_01',
      fullName: 'Dr. Tesfaye Worku',
      email: 'tesfaye.worku@wcu.edu.et',
      profileImage: '',
      facultyId: 'fac_eng_tech',
      departmentId: 'dep_se',
      specialization: 'SE',
      isActive: true,
    });
    await db.collection('courses').doc('crs_se301').set({
      id: 'crs_se301',
      courseCode: 'SEng3011',
      courseName: 'Software Architecture',
      teacherId: 'tch_01',
      departmentId: 'dep_se',
      semesterId: 'sem_2026_1',
      academicYear: '2026/27',
      isActive: true,
    });
  });

  // Verified email but PENDING student -> blocked
  const alicePendingDb = testEnv
    .authenticatedContext(STUDENT_ALICE_UID, {
      email: 'abebe.kebede@wcu.edu.et',
      email_verified: true,
    })
    .firestore();
  await assertFails(alicePendingDb.collection('teachers').doc('tch_01').get());
  await assertFails(alicePendingDb.collection('courses').doc('crs_se301').get());
  const pendingEvalId = `${STUDENT_ALICE_UID}_tch_01_crs_se301_sem_2026_1`;
  await assertFails(
    alicePendingDb
      .collection('evaluations')
      .doc(pendingEvalId)
      .set(validEvaluationPayload(pendingEvalId, STUDENT_ALICE_UID))
  );

  // APPROVED student but UNVERIFIED email -> blocked
  const bobUnverifiedDb = testEnv
    .authenticatedContext(STUDENT_BOB_UID, {
      email: 'bob@wcu.edu.et',
      email_verified: false,
    })
    .firestore();
  await assertFails(bobUnverifiedDb.collection('teachers').doc('tch_01').get());
  await assertFails(bobUnverifiedDb.collection('courses').doc('crs_se301').get());
  const bobEvalId = `${STUDENT_BOB_UID}_tch_01_crs_se301_sem_2026_1`;
  await assertFails(
    bobUnverifiedDb
      .collection('evaluations')
      .doc(bobEvalId)
      .set(validEvaluationPayload(bobEvalId, STUDENT_BOB_UID))
  );
});

test('21. Super Admin and matching Department Admin can approve/reject students; cross-department admin is blocked', async () => {
  const DEPT_ADMIN_SE_UID = 'dept_admin_se_001';
  const DEPT_ADMIN_CS_UID = 'dept_admin_cs_001';
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection('admins').doc(ADMIN_UID).set({
      uid: ADMIN_UID,
      email: 'super.admin@wcu.edu.et',
      role: 'super_admin',
      isActive: true,
      createdAt: new Date(Date.now() - 1000),
    });
    await db.collection('admins').doc(DEPT_ADMIN_SE_UID).set({
      uid: DEPT_ADMIN_SE_UID,
      email: 'se.admin@wcu.edu.et',
      role: 'department_admin',
      facultyId: 'fac_eng_tech',
      departmentId: 'dep_se',
      isActive: true,
      createdBy: ADMIN_UID,
      createdAt: new Date(Date.now() - 1000),
    });
    await db.collection('admins').doc(DEPT_ADMIN_CS_UID).set({
      uid: DEPT_ADMIN_CS_UID,
      email: 'cs.admin@wcu.edu.et',
      role: 'department_admin',
      facultyId: 'fac_eng_tech',
      departmentId: 'dep_cs',
      isActive: true,
      createdBy: ADMIN_UID,
      createdAt: new Date(Date.now() - 1000),
    });
    await db.collection('users').doc(STUDENT_ALICE_UID).set(
      validStudentPayload(STUDENT_ALICE_UID, { departmentId: 'dep_se', registrationStatus: 'PENDING' })
    );
  });

  const superAdminDb = testEnv.authenticatedContext(ADMIN_UID).firestore();
  const seAdminDb = testEnv.authenticatedContext(DEPT_ADMIN_SE_UID).firestore();
  const csAdminDb = testEnv.authenticatedContext(DEPT_ADMIN_CS_UID).firestore();

  // Cross-department admin cannot approve/reject dep_se student
  await assertFails(
    csAdminDb.collection('users').doc(STUDENT_ALICE_UID).update({
      registrationStatus: 'APPROVED',
      rejectionReason: '',
      updatedAt: new Date(Date.now() - 200),
    })
  );

  // Matching department admin can reject with reason
  await assertSucceeds(
    seAdminDb.collection('users').doc(STUDENT_ALICE_UID).update({
      registrationStatus: 'REJECTED',
      rejectionReason: 'Verify Student ID format',
      updatedAt: new Date(Date.now() - 200),
    })
  );

  // Super Admin can approve student
  await assertSucceeds(
    superAdminDb.collection('users').doc(STUDENT_ALICE_UID).update({
      registrationStatus: 'APPROVED',
      rejectionReason: '',
      updatedAt: new Date(Date.now() - 100),
    })
  );
});

test('22. REJECTED student can correct academic info and resubmit to PENDING, but cannot self-approve', async () => {
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx
      .firestore()
      .collection('users')
      .doc(STUDENT_ALICE_UID)
      .set(
        validStudentPayload(STUDENT_ALICE_UID, {
          registrationStatus: 'REJECTED',
          rejectionReason: 'Wrong semester selected',
        })
      );
  });

  const aliceDb = testEnv.authenticatedContext(STUDENT_ALICE_UID).firestore();

  // Cannot self-approve from REJECTED
  await assertFails(
    aliceDb.collection('users').doc(STUDENT_ALICE_UID).update({
      registrationStatus: 'APPROVED',
      rejectionReason: '',
      updatedAt: new Date(Date.now() - 200),
    })
  );

  // Can correct academic fields and resubmit to PENDING with empty rejectionReason
  await assertSucceeds(
    aliceDb.collection('users').doc(STUDENT_ALICE_UID).update({
      studentId: 'WCU/1420/17',
      academicYear: '2026/27',
      semester: 'Semester II',
      registrationStatus: 'PENDING',
      rejectionReason: '',
      updatedAt: new Date(Date.now() - 200),
    })
  );
});

test('23. Removed hardcoded email bypass: email without explicit active /admins/{uid} record has zero admin access', async () => {
  const FORMER_BYPASS_UID = 'former_bypass_uid_001';
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx
      .firestore()
      .collection('users')
      .doc(STUDENT_ALICE_UID)
      .set(validStudentPayload(STUDENT_ALICE_UID));
  });

  const unbootstrappedDb = testEnv
    .authenticatedContext(FORMER_BYPASS_UID, {
      email: 'abelbimrew868@gmail.com',
      email_verified: true,
    })
    .firestore();

  await assertFails(unbootstrappedDb.collection('users').doc(STUDENT_ALICE_UID).get());
  await assertFails(
    unbootstrappedDb.collection('faculties').doc('fac_unauth').set({
      id: 'fac_unauth',
      name: 'Unauthorized Faculty',
      description: 'Should fail',
      isActive: true,
    })
  );
  await assertFails(
    unbootstrappedDb.collection('admins').doc('dept_admin_unauth').set({
      uid: 'dept_admin_unauth',
      fullName: 'Unauthorized Admin',
      email: 'unauth@wcu.edu.et',
      role: 'department_admin',
      facultyId: 'fac_eng_tech',
      departmentId: 'dep_se',
      isActive: true,
      createdBy: FORMER_BYPASS_UID,
      createdAt: new Date(Date.now() - 500),
      updatedAt: new Date(Date.now() - 500),
    })
  );
});

test('24. Malformed /admins/{uid} doc missing explicit role or isActive is denied all admin privileges', async () => {
  const MALFORMED_ADMIN_UID = 'malformed_admin_001';
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection('admins').doc(MALFORMED_ADMIN_UID).set({
      uid: MALFORMED_ADMIN_UID,
      email: 'legacy@wcu.edu.et',
      createdAt: new Date(Date.now() - 1000),
    });
    await db
      .collection('users')
      .doc(STUDENT_ALICE_UID)
      .set(validStudentPayload(STUDENT_ALICE_UID));
  });

  const malformedDb = testEnv.authenticatedContext(MALFORMED_ADMIN_UID).firestore();
  await assertFails(malformedDb.collection('users').doc(STUDENT_ALICE_UID).get());
  await assertFails(
    malformedDb.collection('faculties').doc('fac_legacy').set({
      id: 'fac_legacy',
      name: 'Legacy Write',
      description: 'Must fail',
      isActive: true,
    })
  );
});

test('25. Super Admin can update/deactivate/reassign department_admin, but cannot create or modify super_admin or self', async () => {
  const SECOND_SUPER_UID = 'super_admin_002';
  const DEPT_ADMIN_UID = 'dept_admin_target_001';
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection('admins').doc(ADMIN_UID).set({
      uid: ADMIN_UID,
      fullName: 'Primary Super Admin',
      email: 'super1@wcu.edu.et',
      role: 'super_admin',
      isActive: true,
      createdBy: 'system_bootstrap',
      createdAt: new Date(Date.now() - 2000),
      updatedAt: new Date(Date.now() - 2000),
    });
    await db.collection('admins').doc(SECOND_SUPER_UID).set({
      uid: SECOND_SUPER_UID,
      fullName: 'Secondary Super Admin',
      email: 'super2@wcu.edu.et',
      role: 'super_admin',
      isActive: true,
      createdBy: 'system_bootstrap',
      createdAt: new Date(Date.now() - 2000),
      updatedAt: new Date(Date.now() - 2000),
    });
    await db.collection('faculties').doc('fac_eng_tech').set({
      id: 'fac_eng_tech',
      name: 'College of Engineering',
      description: 'Engineering',
      isActive: true,
    });
    await db.collection('departments').doc('dep_se').set({
      id: 'dep_se',
      name: 'Software Engineering',
      facultyId: 'fac_eng_tech',
      description: 'SE',
      isActive: true,
    });
    await db.collection('departments').doc('dep_cs').set({
      id: 'dep_cs',
      name: 'Computer Science',
      facultyId: 'fac_eng_tech',
      description: 'CS',
      isActive: true,
    });
    await db.collection('admins').doc(DEPT_ADMIN_UID).set({
      uid: DEPT_ADMIN_UID,
      fullName: 'Dr. Target Dept Admin',
      email: 'target.dept@wcu.edu.et',
      role: 'department_admin',
      facultyId: 'fac_eng_tech',
      departmentId: 'dep_se',
      isActive: true,
      createdBy: ADMIN_UID,
      createdAt: new Date(Date.now() - 1500),
      updatedAt: new Date(Date.now() - 1500),
    });
  });

  const superAdminDb = testEnv.authenticatedContext(ADMIN_UID).firestore();

  // Super Admin CAN reassign and deactivate/reactivate department_admin
  await assertSucceeds(
    superAdminDb.collection('admins').doc(DEPT_ADMIN_UID).update({
      facultyId: 'fac_eng_tech',
      departmentId: 'dep_cs',
      updatedAt: new Date(Date.now() - 200),
    })
  );
  await assertSucceeds(
    superAdminDb.collection('admins').doc(DEPT_ADMIN_UID).update({
      isActive: false,
      updatedAt: new Date(Date.now() - 150),
    })
  );

  // Super Admin CANNOT promote a department_admin to super_admin
  await assertFails(
    superAdminDb.collection('admins').doc(DEPT_ADMIN_UID).update({
      role: 'super_admin',
      updatedAt: new Date(Date.now() - 100),
    })
  );

  // Super Admin CANNOT create a new super_admin from client
  await assertFails(
    superAdminDb.collection('admins').doc('new_super_999').set({
      uid: 'new_super_999',
      fullName: 'Client Super Admin',
      email: 'client.super@wcu.edu.et',
      role: 'super_admin',
      facultyId: null,
      departmentId: null,
      isActive: true,
      createdBy: ADMIN_UID,
      createdAt: new Date(Date.now() - 100),
      updatedAt: new Date(Date.now() - 100),
    })
  );

  // Super Admin CANNOT deactivate self or modify another Super Admin
  await assertFails(
    superAdminDb.collection('admins').doc(ADMIN_UID).update({
      isActive: false,
      updatedAt: new Date(Date.now() - 100),
    })
  );
  await assertFails(
    superAdminDb.collection('admins').doc(SECOND_SUPER_UID).update({
      isActive: false,
      updatedAt: new Date(Date.now() - 100),
    })
  );
});

test('26. Department Admin cannot read or modify Super Admin or other Department Admin records', async () => {
  const DEPT_ADMIN_SE_UID = 'dept_admin_se_001';
  const DEPT_ADMIN_CS_UID = 'dept_admin_cs_001';
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection('admins').doc(ADMIN_UID).set({
      uid: ADMIN_UID,
      fullName: 'Primary Super Admin',
      email: 'super1@wcu.edu.et',
      role: 'super_admin',
      isActive: true,
      createdBy: 'system_bootstrap',
      createdAt: new Date(Date.now() - 2000),
      updatedAt: new Date(Date.now() - 2000),
    });
    await db.collection('admins').doc(DEPT_ADMIN_SE_UID).set({
      uid: DEPT_ADMIN_SE_UID,
      fullName: 'SE Admin',
      email: 'se.admin@wcu.edu.et',
      role: 'department_admin',
      facultyId: 'fac_eng_tech',
      departmentId: 'dep_se',
      isActive: true,
      createdBy: ADMIN_UID,
      createdAt: new Date(Date.now() - 1500),
      updatedAt: new Date(Date.now() - 1500),
    });
    await db.collection('admins').doc(DEPT_ADMIN_CS_UID).set({
      uid: DEPT_ADMIN_CS_UID,
      fullName: 'CS Admin',
      email: 'cs.admin@wcu.edu.et',
      role: 'department_admin',
      facultyId: 'fac_eng_tech',
      departmentId: 'dep_cs',
      isActive: true,
      createdBy: ADMIN_UID,
      createdAt: new Date(Date.now() - 1500),
      updatedAt: new Date(Date.now() - 1500),
    });
  });

  const seAdminDb = testEnv.authenticatedContext(DEPT_ADMIN_SE_UID).firestore();
  await assertFails(seAdminDb.collection('admins').doc(ADMIN_UID).get());
  await assertFails(seAdminDb.collection('admins').doc(DEPT_ADMIN_CS_UID).get());
  await assertFails(
    seAdminDb.collection('admins').doc(ADMIN_UID).update({
      isActive: false,
      updatedAt: new Date(Date.now() - 100),
    })
  );
  await assertFails(
    seAdminDb.collection('admins').doc(DEPT_ADMIN_CS_UID).update({
      isActive: false,
      updatedAt: new Date(Date.now() - 100),
    })
  );
});

test('27. /system_config bootstrap lock is strictly denied to all client access including Super Admin', async () => {
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection('admins').doc(ADMIN_UID).set({
      uid: ADMIN_UID,
      fullName: 'Primary Super Admin',
      email: 'super1@wcu.edu.et',
      role: 'super_admin',
      isActive: true,
      createdBy: 'system_bootstrap',
      createdAt: new Date(Date.now() - 2000),
      updatedAt: new Date(Date.now() - 2000),
    });
    await db.collection('system_config').doc('super_admin_bootstrap').set({
      bootstrapped: true,
      initialSuperAdminUid: ADMIN_UID,
      initialSuperAdminEmail: 'super1@wcu.edu.et',
    });
  });

  const superAdminDb = testEnv.authenticatedContext(ADMIN_UID).firestore();
  const studentDb = testEnv.authenticatedContext(STUDENT_ALICE_UID).firestore();
  const unauthDb = testEnv.unauthenticatedContext().firestore();

  await assertFails(superAdminDb.collection('system_config').doc('super_admin_bootstrap').get());
  await assertFails(
    superAdminDb.collection('system_config').doc('super_admin_bootstrap').set({
      bootstrapped: false,
    })
  );
  await assertFails(studentDb.collection('system_config').doc('super_admin_bootstrap').get());
  await assertFails(unauthDb.collection('system_config').doc('super_admin_bootstrap').get());
});

test('28. Super Admin sees students across departments; Department Admin sees only assigned department students', async () => {
  const DEPT_ADMIN_SE_UID = 'dept_admin_se_vis_28';
  const STU_SE_APPROVED = 'stu_se_app_28';
  const STU_SE_PENDING = 'stu_se_pen_28';
  const STU_CS_APPROVED = 'stu_cs_app_28';

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection('faculties').doc('fac_eng_tech').set({
      id: 'fac_eng_tech', name: 'Engineering', description: 'CET', isActive: true,
    });
    await db.collection('departments').doc('dep_se').set({
      id: 'dep_se', name: 'Software Engineering', facultyId: 'fac_eng_tech', description: 'SE', isActive: true,
    });
    await db.collection('departments').doc('dep_cs').set({
      id: 'dep_cs', name: 'Computer Science', facultyId: 'fac_eng_tech', description: 'CS', isActive: true,
    });
    await db.collection('admins').doc(ADMIN_UID).set({
      uid: ADMIN_UID, fullName: 'Super Admin', email: 'super@wcu.edu.et', role: 'super_admin',
      isActive: true, createdBy: 'system_bootstrap',
      createdAt: new Date(Date.now() - 2000), updatedAt: new Date(Date.now() - 2000),
    });
    await db.collection('admins').doc(DEPT_ADMIN_SE_UID).set({
      uid: DEPT_ADMIN_SE_UID, fullName: 'SE Head', email: 'head.se@wcu.edu.et', role: 'department_admin',
      facultyId: 'fac_eng_tech', departmentId: 'dep_se', isActive: true, createdBy: ADMIN_UID,
      createdAt: new Date(Date.now() - 2000), updatedAt: new Date(Date.now() - 2000),
    });
    await db.collection('users').doc(STU_SE_APPROVED).set(
      validStudentPayload(STU_SE_APPROVED, { departmentId: 'dep_se', registrationStatus: 'APPROVED' })
    );
    await db.collection('users').doc(STU_SE_PENDING).set(
      validStudentPayload(STU_SE_PENDING, { email: 'pending.se@gmail.com', departmentId: 'dep_se', registrationStatus: 'PENDING' })
    );
    await db.collection('users').doc(STU_CS_APPROVED).set(
      validStudentPayload(STU_CS_APPROVED, { email: 'cs@wcu.edu.et', departmentId: 'dep_cs', registrationStatus: 'APPROVED' })
    );
  });

  const superAdminDb = testEnv.authenticatedContext(ADMIN_UID).firestore();
  const seAdminDb = testEnv.authenticatedContext(DEPT_ADMIN_SE_UID).firestore();

  const superSnap = await assertSucceeds(superAdminDb.collection('users').get());
  if (superSnap.size !== 3) throw new Error(`Expected Super Admin to see 3 students, got ${superSnap.size}`);

  const seSnap = await assertSucceeds(
    seAdminDb.collection('users').where('departmentId', '==', 'dep_se').where('role', '==', 'student').get()
  );
  if (seSnap.size !== 2) throw new Error(`Expected SE Department Admin to see 2 SE students, got ${seSnap.size}`);

  await assertFails(
    seAdminDb.collection('users').where('departmentId', '==', 'dep_cs').where('role', '==', 'student').get()
  );
  await assertFails(seAdminDb.collection('users').get());
});

test('29. Evaluation rules accept normalized semester formats while blocking unassigned, wrong-semester, unauthorized, and duplicate submissions', async () => {
  const STU_LOWER = 'stu_lower_29';
  const STU_SUFFIX = 'stu_suffix_29';
  const STU_WRONG_SEM = 'stu_sem2_29';
  const STU_UNAPPROVED = 'stu_unapp_29';
  const TCH_ASSIGNED = 'tch_ass_29';
  const TCH_UNASSIGNED = 'tch_unass_29';
  const CRS_OK = 'crs_ok_29';
  const CRS_LEGACY_SEM = 'crs_legacy_29';
  const SEM_ID = 'sem_2026_1';

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection('teachers').doc(TCH_ASSIGNED).set({
      id: TCH_ASSIGNED, fullName: 'Dr Assigned', email: 'ass@wcu.edu.et', profileImage: '',
      facultyId: 'fac_eng_tech', departmentId: 'dep_se', specialization: 'SE', isActive: true,
    });
    await db.collection('teachers').doc(TCH_UNASSIGNED).set({
      id: TCH_UNASSIGNED, fullName: 'Dr Other', email: 'other@wcu.edu.et', profileImage: '',
      facultyId: 'fac_eng_tech', departmentId: 'dep_se', specialization: 'Other', isActive: true,
    });
    await db.collection('courses').doc(CRS_OK).set({
      id: CRS_OK, courseCode: 'SE301', courseName: 'Software Design', teacherId: TCH_ASSIGNED,
      departmentId: 'dep_se', semesterId: SEM_ID, academicYear: '2026/27',
      yearOfStudy: 3, semester: 'Semester 1', isActive: true,
    });
    await db.collection('courses').doc(CRS_LEGACY_SEM).set({
      id: CRS_LEGACY_SEM, courseCode: 'SE302', courseName: 'Legacy Course', teacherId: TCH_ASSIGNED,
      departmentId: 'dep_se', semesterId: SEM_ID, academicYear: '2026/27',
      yearOfStudy: 3, semester: 'semester 1', isActive: true,
    });
    await db.collection('users').doc(STU_LOWER).set(
      validStudentPayload(STU_LOWER, { semester: ' semester i ', registrationStatus: 'APPROVED' })
    );
    await db.collection('users').doc(STU_SUFFIX).set(
      validStudentPayload(STU_SUFFIX, { email: 'suf@gmail.com', semester: 'sem_2026_1', registrationStatus: 'APPROVED' })
    );
    await db.collection('users').doc(STU_WRONG_SEM).set(
      validStudentPayload(STU_WRONG_SEM, { email: 'sem2@wcu.edu.et', semester: 'Semester II', registrationStatus: 'APPROVED' })
    );
    await db.collection('users').doc(STU_UNAPPROVED).set(
      validStudentPayload(STU_UNAPPROVED, { email: 'unapp@wcu.edu.et', semester: 'Semester I', registrationStatus: 'PENDING' })
    );
  });

  const makeEval = (studentId, teacherId, courseId) => {
    const evaluationId = `${studentId}_${teacherId}_${courseId}_${SEM_ID}`;
    const q = {};
    for (let i = 1; i <= 18; i++) q[`q_${i}`] = 4;
    const c = {};
    for (let i = 1; i <= 6; i++) c[`cat_${i}`] = 4.0;
    return {
      evaluationId,
      studentId,
      teacherId,
      courseId,
      departmentId: 'dep_se',
      facultyId: 'fac_eng_tech',
      semesterId: SEM_ID,
      academicYear: '2026/27',
      categoryRatings: c,
      questionRatings: q,
      overallScore: 4.0,
      comment: 'Solid teaching',
      submittedAt: new Date(Date.now() - 1000),
      status: 'submitted',
    };
  };

  const lowerDb = testEnv.authenticatedContext(STU_LOWER, { email: 'abebe.kebede@wcu.edu.et', email_verified: true }).firestore();
  const suffixDb = testEnv.authenticatedContext(STU_SUFFIX, { email: 'suf@gmail.com', email_verified: true }).firestore();
  const sem2Db = testEnv.authenticatedContext(STU_WRONG_SEM, { email: 'sem2@wcu.edu.et', email_verified: true }).firestore();
  const unappDb = testEnv.authenticatedContext(STU_UNAPPROVED, { email: 'unapp@wcu.edu.et', email_verified: true }).firestore();
  const unauthDb = testEnv.unauthenticatedContext().firestore();

  // Valid normalized student semesters and legacy lowercase course semester succeed
  await assertSucceeds(lowerDb.collection('courses').doc(CRS_OK).get());
  await assertSucceeds(lowerDb.collection('courses').doc(CRS_LEGACY_SEM).get());
  const okEval = makeEval(STU_LOWER, TCH_ASSIGNED, CRS_OK);
  await assertSucceeds(lowerDb.collection('evaluations').doc(okEval.evaluationId).set(okEval));
  const legacyEval = makeEval(STU_LOWER, TCH_ASSIGNED, CRS_LEGACY_SEM);
  await assertSucceeds(lowerDb.collection('evaluations').doc(legacyEval.evaluationId).set(legacyEval));
  const suffixEval = makeEval(STU_SUFFIX, TCH_ASSIGNED, CRS_OK);
  await assertSucceeds(suffixDb.collection('evaluations').doc(suffixEval.evaluationId).set(suffixEval));

  // Duplicate submission strictly rejected
  await assertFails(lowerDb.collection('evaluations').doc(okEval.evaluationId).set(okEval));

  // Unassigned teacher rejected
  const badTeacherEval = makeEval(STU_LOWER, TCH_UNASSIGNED, CRS_OK);
  await assertFails(lowerDb.collection('evaluations').doc(badTeacherEval.evaluationId).set(badTeacherEval));

  // Wrong semester rejected
  const wrongSemEval = makeEval(STU_WRONG_SEM, TCH_ASSIGNED, CRS_OK);
  await assertFails(sem2Db.collection('evaluations').doc(wrongSemEval.evaluationId).set(wrongSemEval));

  // Unapproved student and unauthenticated user rejected
  const unappEval = makeEval(STU_UNAPPROVED, TCH_ASSIGNED, CRS_OK);
  await assertFails(unappDb.collection('evaluations').doc(unappEval.evaluationId).set(unappEval));
  await assertFails(unauthDb.collection('evaluations').doc(unappEval.evaluationId).set(unappEval));
});

test('30. Role-scoped student delete & archive rules enforce department scope and preserve evaluations & audit logs', async () => {
  const DEPT_ADMIN_SE_UID = 'del_dept_se_001';
  const DEPT_ADMIN_CS_UID = 'del_dept_cs_001';
  const STU_SE_DEL = 'del_stu_se_001';
  const STU_SE_ARCH = 'del_stu_se_002';
  const STU_CS = 'del_stu_cs_001';
  const STU_SUP_DEL = 'del_stu_sup_001';
  const EVAL_ID = 'del_eval_001';
  const AUDIT_ID = 'del_audit_001';

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection('admins').doc(ADMIN_UID).set({
      uid: ADMIN_UID,
      fullName: 'Primary Super Admin',
      email: 'super@wcu.edu.et',
      role: 'super_admin',
      isActive: true,
      createdBy: 'system_bootstrap',
      createdAt: new Date(Date.now() - 2000),
      updatedAt: new Date(Date.now() - 2000),
    });
    await db.collection('admins').doc(DEPT_ADMIN_SE_UID).set({
      uid: DEPT_ADMIN_SE_UID,
      fullName: 'SE Admin',
      email: 'se.del@wcu.edu.et',
      role: 'department_admin',
      facultyId: 'fac_eng_tech',
      departmentId: 'dep_se',
      isActive: true,
      createdBy: ADMIN_UID,
      createdAt: new Date(Date.now() - 2000),
      updatedAt: new Date(Date.now() - 2000),
    });
    await db.collection('admins').doc(DEPT_ADMIN_CS_UID).set({
      uid: DEPT_ADMIN_CS_UID,
      fullName: 'CS Admin',
      email: 'cs.del@wcu.edu.et',
      role: 'department_admin',
      facultyId: 'fac_eng_tech',
      departmentId: 'dep_cs',
      isActive: true,
      createdBy: ADMIN_UID,
      createdAt: new Date(Date.now() - 2000),
      updatedAt: new Date(Date.now() - 2000),
    });
    await db.collection('users').doc(ADMIN_UID).set({
      uid: ADMIN_UID,
      fullName: 'Super Profile',
      email: 'super@wcu.edu.et',
      studentId: '',
      role: 'super_admin',
      facultyId: '',
      departmentId: '',
      yearOfStudy: 1,
      isActive: true,
      createdAt: new Date(Date.now() - 2000),
      updatedAt: new Date(Date.now() - 2000),
    });
    await db.collection('users').doc(STU_SE_DEL).set(
      validStudentPayload(STU_SE_DEL, { departmentId: 'dep_se', registrationStatus: 'APPROVED' })
    );
    await db.collection('users').doc(STU_SE_ARCH).set(
      validStudentPayload(STU_SE_ARCH, { departmentId: 'dep_se', registrationStatus: 'APPROVED', isActive: true })
    );
    await db.collection('users').doc(STU_CS).set(
      validStudentPayload(STU_CS, { departmentId: 'dep_cs', registrationStatus: 'APPROVED' })
    );
    await db.collection('users').doc(STU_SUP_DEL).set(
      validStudentPayload(STU_SUP_DEL, { departmentId: 'dep_cs', registrationStatus: 'APPROVED' })
    );
    await db.collection('evaluations').doc(EVAL_ID).set({
      evaluationId: EVAL_ID,
      studentId: STU_SE_ARCH,
      teacherId: 'tch_1',
      courseId: 'crs_1',
      departmentId: 'dep_se',
      facultyId: 'fac_eng_tech',
      semesterId: 'sem_1',
      academicYear: '2026/27',
      overallScore: 4.5,
      status: 'submitted',
      submittedAt: new Date(Date.now() - 1000),
    });
    await db.collection('audit_logs').doc(AUDIT_ID).set({
      id: AUDIT_ID,
      actorUid: ADMIN_UID,
      actorRole: 'super_admin',
      assignedDepartmentId: '',
      action: 'TEST_SEED',
      targetCollection: 'users',
      targetDocumentId: STU_SE_ARCH,
      timestamp: new Date(Date.now() - 1000),
    });
  });

  const superDb = testEnv.authenticatedContext(ADMIN_UID).firestore();
  const seDb = testEnv.authenticatedContext(DEPT_ADMIN_SE_UID).firestore();
  const csDb = testEnv.authenticatedContext(DEPT_ADMIN_CS_UID).firestore();
  const stuDb = testEnv.authenticatedContext(STU_CS).firestore();
  const unauthDb = testEnv.unauthenticatedContext().firestore();

  // Unauthorized & cross-department student deletes fail
  await assertFails(unauthDb.collection('users').doc(STU_SE_DEL).delete());
  await assertFails(stuDb.collection('users').doc(STU_SE_DEL).delete());
  await assertFails(csDb.collection('users').doc(STU_SE_DEL).delete());
  await assertFails(seDb.collection('users').doc(STU_CS).delete());

  // Neither Super Admin nor Dept Admin can delete a non-student user doc from /users
  await assertFails(superDb.collection('users').doc(ADMIN_UID).delete());
  await assertFails(seDb.collection('users').doc(ADMIN_UID).delete());

  // Dept Admin CAN delete own-department student
  await assertSucceeds(seDb.collection('users').doc(STU_SE_DEL).delete());

  // Super Admin CAN delete eligible student across departments
  await assertSucceeds(superDb.collection('users').doc(STU_SUP_DEL).delete());

  // Dept Admin CANNOT archive cross-department student
  await assertFails(
    csDb.collection('users').doc(STU_SE_ARCH).update({
      isActive: false,
      updatedAt: new Date(Date.now() - 200),
    })
  );

  // Dept Admin CANNOT change other fields while archiving
  await assertFails(
    seDb.collection('users').doc(STU_SE_ARCH).update({
      isActive: false,
      registrationStatus: 'REJECTED',
      updatedAt: new Date(Date.now() - 200),
    })
  );

  // Dept Admin CAN archive (deactivate-only) own-department student
  await assertSucceeds(
    seDb.collection('users').doc(STU_SE_ARCH).update({
      isActive: false,
      updatedAt: new Date(Date.now() - 200),
    })
  );

  // Dept Admin CANNOT reactivate an archived student
  await assertFails(
    seDb.collection('users').doc(STU_SE_ARCH).update({
      isActive: true,
      updatedAt: new Date(Date.now() - 100),
    })
  );

  // Evaluations and audit logs remain strictly immutable
  await assertFails(superDb.collection('evaluations').doc(EVAL_ID).delete());
  await assertFails(seDb.collection('evaluations').doc(EVAL_ID).delete());
  await assertFails(superDb.collection('audit_logs').doc(AUDIT_ID).delete());
});

test('31. Admin, Faculty, and Department deletion rules protect Super Admins and enforce role-only access', async () => {
  const SECOND_SUPER_UID = 'del_super_002';
  const DEPT_ADMIN_SE_UID = 'del_dept_se_002';
  const DEPT_ADMIN_OTHER_UID = 'del_dept_cs_002';
  const EMPTY_FAC = 'fac_empty_001';
  const EMPTY_DEPT = 'dep_empty_001';

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection('admins').doc(ADMIN_UID).set({
      uid: ADMIN_UID,
      fullName: 'Primary Super Admin',
      email: 'super1@wcu.edu.et',
      role: 'super_admin',
      isActive: true,
      createdBy: 'system_bootstrap',
      createdAt: new Date(Date.now() - 2000),
      updatedAt: new Date(Date.now() - 2000),
    });
    await db.collection('admins').doc(SECOND_SUPER_UID).set({
      uid: SECOND_SUPER_UID,
      fullName: 'Secondary Super Admin',
      email: 'super2@wcu.edu.et',
      role: 'super_admin',
      isActive: true,
      createdBy: 'system_bootstrap',
      createdAt: new Date(Date.now() - 2000),
      updatedAt: new Date(Date.now() - 2000),
    });
    await db.collection('admins').doc(DEPT_ADMIN_SE_UID).set({
      uid: DEPT_ADMIN_SE_UID,
      fullName: 'SE Admin',
      email: 'se2@wcu.edu.et',
      role: 'department_admin',
      facultyId: 'fac_eng_tech',
      departmentId: 'dep_se',
      isActive: true,
      createdBy: ADMIN_UID,
      createdAt: new Date(Date.now() - 2000),
      updatedAt: new Date(Date.now() - 2000),
    });
    await db.collection('admins').doc(DEPT_ADMIN_OTHER_UID).set({
      uid: DEPT_ADMIN_OTHER_UID,
      fullName: 'CS Admin',
      email: 'cs2@wcu.edu.et',
      role: 'department_admin',
      facultyId: 'fac_eng_tech',
      departmentId: 'dep_cs',
      isActive: true,
      createdBy: ADMIN_UID,
      createdAt: new Date(Date.now() - 2000),
      updatedAt: new Date(Date.now() - 2000),
    });
    await db.collection('faculties').doc(EMPTY_FAC).set({
      id: EMPTY_FAC,
      name: 'Temporary Faculty',
      description: 'Empty',
      isActive: true,
    });
    await db.collection('departments').doc(EMPTY_DEPT).set({
      id: EMPTY_DEPT,
      name: 'Temporary Department',
      facultyId: EMPTY_FAC,
      description: 'Empty',
      isActive: true,
    });
  });

  const superDb = testEnv.authenticatedContext(ADMIN_UID).firestore();
  const seDb = testEnv.authenticatedContext(DEPT_ADMIN_SE_UID).firestore();
  const unauthDb = testEnv.unauthenticatedContext().firestore();

  // Super Admin CANNOT delete self or another Super Admin (last active Super Admin protection)
  await assertFails(superDb.collection('admins').doc(ADMIN_UID).delete());
  await assertFails(superDb.collection('admins').doc(SECOND_SUPER_UID).delete());

  // Dept Admin CANNOT delete Super Admin or any Department Admin
  await assertFails(seDb.collection('admins').doc(ADMIN_UID).delete());
  await assertFails(seDb.collection('admins').doc(DEPT_ADMIN_OTHER_UID).delete());
  await assertFails(seDb.collection('admins').doc(DEPT_ADMIN_SE_UID).delete());

  // Unauthorized user CANNOT delete admin, faculty, or department
  await assertFails(unauthDb.collection('admins').doc(DEPT_ADMIN_OTHER_UID).delete());
  await assertFails(unauthDb.collection('departments').doc(EMPTY_DEPT).delete());
  await assertFails(unauthDb.collection('faculties').doc(EMPTY_FAC).delete());

  // Dept Admin CANNOT delete faculty or department
  await assertFails(seDb.collection('departments').doc(EMPTY_DEPT).delete());
  await assertFails(seDb.collection('faculties').doc(EMPTY_FAC).delete());

  // Super Admin CAN delete eligible Department Admin, empty department, and empty faculty
  await assertSucceeds(superDb.collection('admins').doc(DEPT_ADMIN_OTHER_UID).delete());
  await assertSucceeds(superDb.collection('departments').doc(EMPTY_DEPT).delete());
  await assertSucceeds(superDb.collection('faculties').doc(EMPTY_FAC).delete());
});

test('32. Role-scoped teacher and course deletion blocks cross-dept/unauthorized deletes and prevents evaluating archived or deleted records', async () => {
  const DEPT_ADMIN_SE_UID = 'del_tc_se_admin';
  const DEPT_ADMIN_CS_UID = 'del_tc_cs_admin';
  const STU_SE_UID = 'del_tc_stu_se';
  const TCH_SE_DEL = 'tch_tc_se_del';
  const TCH_SE_ARCH = 'tch_tc_se_arch';
  const TCH_CS = 'tch_tc_cs_001';
  const TCH_SUP_DEL = 'tch_tc_sup_del';
  const CRS_SE_DEL = 'crs_tc_se_del';
  const CRS_SE_ARCH_TCH = 'crs_tc_se_arch_tch';
  const CRS_SE_ARCH_CRS = 'crs_tc_se_arch_crs';
  const CRS_CS = 'crs_tc_cs_001';
  const CRS_SUP_DEL = 'crs_tc_sup_del';
  const SEM_ID = 'sem_tc_2026_1';

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection('admins').doc(ADMIN_UID).set({
      uid: ADMIN_UID,
      fullName: 'Super Admin',
      email: 'super_tc@wcu.edu.et',
      role: 'super_admin',
      isActive: true,
      createdBy: 'system_bootstrap',
      createdAt: new Date(Date.now() - 2000),
      updatedAt: new Date(Date.now() - 2000),
    });
    await db.collection('admins').doc(DEPT_ADMIN_SE_UID).set({
      uid: DEPT_ADMIN_SE_UID,
      fullName: 'SE Admin',
      email: 'se_tc@wcu.edu.et',
      role: 'department_admin',
      facultyId: 'fac_eng_tech',
      departmentId: 'dep_se',
      isActive: true,
      createdBy: ADMIN_UID,
      createdAt: new Date(Date.now() - 2000),
      updatedAt: new Date(Date.now() - 2000),
    });
    await db.collection('admins').doc(DEPT_ADMIN_CS_UID).set({
      uid: DEPT_ADMIN_CS_UID,
      fullName: 'CS Admin',
      email: 'cs_tc@wcu.edu.et',
      role: 'department_admin',
      facultyId: 'fac_eng_tech',
      departmentId: 'dep_cs',
      isActive: true,
      createdBy: ADMIN_UID,
      createdAt: new Date(Date.now() - 2000),
      updatedAt: new Date(Date.now() - 2000),
    });
    await db.collection('users').doc(STU_SE_UID).set(
      validStudentPayload(STU_SE_UID, {
        departmentId: 'dep_se',
        facultyId: 'fac_eng_tech',
        yearOfStudy: 3,
        semester: 'Semester I',
        registrationStatus: 'APPROVED',
        isActive: true,
      })
    );
    await db.collection('semesters').doc(SEM_ID).set({
      id: SEM_ID,
      name: 'Semester I',
      academicYear: '2026/27',
      isActive: true,
      isEvaluationOpen: true,
    });
    const makeTeacher = (id, dept, isActive = true) => ({
      id,
      fullName: `Dr. ${id}`,
      email: `${id}@wcu.edu.et`,
      profileImage: '',
      facultyId: 'fac_eng_tech',
      departmentId: dept,
      specialization: 'Lecturer',
      isActive,
    });
    await db.collection('teachers').doc(TCH_SE_DEL).set(makeTeacher(TCH_SE_DEL, 'dep_se', true));
    await db.collection('teachers').doc(TCH_SE_ARCH).set(makeTeacher(TCH_SE_ARCH, 'dep_se', false));
    await db.collection('teachers').doc(TCH_CS).set(makeTeacher(TCH_CS, 'dep_cs', true));
    await db.collection('teachers').doc(TCH_SUP_DEL).set(makeTeacher(TCH_SUP_DEL, 'dep_cs', true));

    const makeCourse = (id, teacherId, dept, isActive = true) => ({
      id,
      courseCode: id.slice(0, 8).toUpperCase(),
      courseName: `Course ${id}`,
      teacherId,
      departmentId: dept,
      semesterId: SEM_ID,
      academicYear: '2026/27',
      yearOfStudy: 3,
      semester: 'Semester 1',
      isActive,
    });
    await db.collection('courses').doc(CRS_SE_DEL).set(makeCourse(CRS_SE_DEL, TCH_SE_DEL, 'dep_se', true));
    await db.collection('courses').doc(CRS_SE_ARCH_TCH).set(makeCourse(CRS_SE_ARCH_TCH, TCH_SE_ARCH, 'dep_se', true));
    await db.collection('courses').doc(CRS_SE_ARCH_CRS).set(makeCourse(CRS_SE_ARCH_CRS, TCH_CS, 'dep_se', false));
    await db.collection('courses').doc(CRS_CS).set(makeCourse(CRS_CS, TCH_CS, 'dep_cs', true));
    await db.collection('courses').doc(CRS_SUP_DEL).set(makeCourse(CRS_SUP_DEL, TCH_SUP_DEL, 'dep_cs', true));
  });

  const superDb = testEnv.authenticatedContext(ADMIN_UID).firestore();
  const seDb = testEnv.authenticatedContext(DEPT_ADMIN_SE_UID).firestore();
  const csDb = testEnv.authenticatedContext(DEPT_ADMIN_CS_UID).firestore();
  const stuDb = testEnv.authenticatedContext(STU_SE_UID, { email: 'stu_tc@wcu.edu.et', email_verified: true }).firestore();
  const unauthDb = testEnv.unauthenticatedContext().firestore();

  // Unauthorized & cross-department deletes fail
  await assertFails(unauthDb.collection('teachers').doc(TCH_SE_DEL).delete());
  await assertFails(unauthDb.collection('courses').doc(CRS_SE_DEL).delete());
  await assertFails(stuDb.collection('teachers').doc(TCH_SE_DEL).delete());
  await assertFails(stuDb.collection('courses').doc(CRS_SE_DEL).delete());
  await assertFails(csDb.collection('teachers').doc(TCH_SE_DEL).delete());
  await assertFails(csDb.collection('courses').doc(CRS_SE_DEL).delete());
  await assertFails(seDb.collection('teachers').doc(TCH_CS).delete());
  await assertFails(seDb.collection('courses').doc(CRS_CS).delete());

  // Cannot submit evaluations for archived teacher or archived course
  const evalPayload = (teacherId, courseId) => {
    const q = {};
    for (let i = 1; i <= 18; i++) q[`q_${i}`] = 4;
    const c = {};
    for (let i = 1; i <= 6; i++) c[`cat_${i}`] = 4.0;
    return {
      evaluationId: `${STU_SE_UID}_${teacherId}_${courseId}_${SEM_ID}`,
      studentId: STU_SE_UID,
      teacherId,
      courseId,
      departmentId: 'dep_se',
      facultyId: 'fac_eng_tech',
      semesterId: SEM_ID,
      academicYear: '2026/27',
      categoryRatings: c,
      questionRatings: q,
      overallScore: 4.0,
      comment: 'Should be rejected',
      submittedAt: new Date(Date.now() - 1000),
      status: 'submitted',
    };
  };
  const archTeacherEval = evalPayload(TCH_SE_ARCH, CRS_SE_ARCH_TCH);
  await assertFails(stuDb.collection('evaluations').doc(archTeacherEval.evaluationId).set(archTeacherEval));
  const archCourseEval = evalPayload(TCH_CS, CRS_SE_ARCH_CRS);
  await assertFails(stuDb.collection('evaluations').doc(archCourseEval.evaluationId).set(archCourseEval));

  // Dept Admin CAN delete eligible own-department course & teacher
  await assertSucceeds(seDb.collection('courses').doc(CRS_SE_DEL).delete());
  await assertSucceeds(seDb.collection('teachers').doc(TCH_SE_DEL).delete());

  // Cannot submit evaluation for deleted teacher/course
  const deletedEval = evalPayload(TCH_SE_DEL, CRS_SE_DEL);
  await assertFails(stuDb.collection('evaluations').doc(deletedEval.evaluationId).set(deletedEval));

  // Super Admin CAN delete eligible course & teacher across departments
  await assertSucceeds(superDb.collection('courses').doc(CRS_SUP_DEL).delete());
  await assertSucceeds(superDb.collection('teachers').doc(TCH_SUP_DEL).delete());
});

test('33. End-to-end teacher assignment visibility allows whereIn semester variants and blocks cross-semester/dept/unapproved access', async () => {
  const DEPT_ADMIN_UID = 'vis_dept_cs_admin';
  const STU_S1_UID = 'vis_stu_cs_y3_s1';
  const STU_S2_UID = 'vis_stu_cs_y3_s2';
  const STU_UNAPP_UID = 'vis_stu_cs_unapp';
  const TCH_ID = 'tch_vis_cs_001';
  const CRS_CANON_S1 = 'crs_vis_cs_s1_canon';
  const CRS_LEGACY_S1 = 'crs_vis_cs_s1_legacy';
  const CRS_S2 = 'crs_vis_cs_s2';
  const CRS_Y4 = 'crs_vis_cs_y4';
  const CRS_OTHER_DEPT = 'crs_vis_se_s1';
  const SEM_1 = 'sem_vis_2026_1';
  const SEM_2 = 'sem_vis_2026_2';

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection('admins').doc(DEPT_ADMIN_UID).set({
      uid: DEPT_ADMIN_UID,
      fullName: 'CS Dept Admin',
      email: 'cs.vis.admin@wcu.edu.et',
      role: 'department_admin',
      facultyId: 'fac_eng_tech',
      departmentId: 'dep_cs',
      isActive: true,
      createdBy: ADMIN_UID,
      createdAt: new Date(Date.now() - 2000),
      updatedAt: new Date(Date.now() - 2000),
    });
    await db.collection('semesters').doc(SEM_1).set({
      id: SEM_1,
      name: 'Semester 1',
      academicYear: '2026/27',
      isActive: true,
      isEvaluationOpen: true,
    });
    await db.collection('semesters').doc(SEM_2).set({
      id: SEM_2,
      name: 'Semester 2',
      academicYear: '2026/27',
      isActive: true,
      isEvaluationOpen: true,
    });
    await db.collection('users').doc(STU_S1_UID).set(
      validStudentPayload(STU_S1_UID, {
        facultyId: 'fac_eng_tech',
        departmentId: 'dep_cs',
        yearOfStudy: 3,
        semester: 'Semester 1',
        registrationStatus: 'APPROVED',
        isActive: true,
      })
    );
    await db.collection('users').doc(STU_S2_UID).set(
      validStudentPayload(STU_S2_UID, {
        facultyId: 'fac_eng_tech',
        departmentId: 'dep_cs',
        yearOfStudy: 3,
        semester: 'Semester 2',
        registrationStatus: 'APPROVED',
        isActive: true,
      })
    );
    await db.collection('users').doc(STU_UNAPP_UID).set(
      validStudentPayload(STU_UNAPP_UID, {
        facultyId: 'fac_eng_tech',
        departmentId: 'dep_cs',
        yearOfStudy: 3,
        semester: 'Semester 1',
        registrationStatus: 'PENDING',
        isActive: true,
      })
    );
    // Legacy course created with "Semester I" label
    await db.collection('courses').doc(CRS_LEGACY_S1).set({
      id: CRS_LEGACY_S1,
      courseCode: 'COSC302',
      courseName: 'Operating Systems (Legacy Label)',
      teacherId: TCH_ID,
      departmentId: 'dep_cs',
      semesterId: SEM_1,
      academicYear: '2026/27',
      yearOfStudy: 3,
      semester: 'Semester I',
      isActive: true,
    });
    await db.collection('courses').doc(CRS_Y4).set({
      id: CRS_Y4,
      courseCode: 'COSC401',
      courseName: 'Compiler Design',
      teacherId: TCH_ID,
      departmentId: 'dep_cs',
      semesterId: SEM_1,
      academicYear: '2026/27',
      yearOfStudy: 4,
      semester: 'Semester 1',
      isActive: true,
    });
    await db.collection('courses').doc(CRS_OTHER_DEPT).set({
      id: CRS_OTHER_DEPT,
      courseCode: 'SENG301',
      courseName: 'Software Architecture',
      teacherId: 'tch_other_se',
      departmentId: 'dep_se',
      semesterId: SEM_1,
      academicYear: '2026/27',
      yearOfStudy: 3,
      semester: 'Semester 1',
      isActive: true,
    });
  });

  const deptAdminDb = testEnv.authenticatedContext(DEPT_ADMIN_UID, {
    email: 'cs.vis.admin@wcu.edu.et',
    email_verified: true,
  }).firestore();

  // Dept Admin creates teacher and assigns canonical Semester 1 + Semester 2 courses
  await assertSucceeds(
    deptAdminDb.collection('teachers').doc(TCH_ID).set({
      id: TCH_ID,
      fullName: 'Dr. Abebe Kebede',
      email: 'abebe.kebede@wcu.edu.et',
      profileImage: '',
      facultyId: 'fac_eng_tech',
      departmentId: 'dep_cs',
      specialization: 'Distributed Systems',
      isActive: true,
    })
  );
  await assertSucceeds(
    deptAdminDb.collection('courses').doc(CRS_CANON_S1).set({
      id: CRS_CANON_S1,
      courseCode: 'COSC301',
      courseName: 'Data Structures & Algorithms',
      teacherId: TCH_ID,
      departmentId: 'dep_cs',
      semesterId: SEM_1,
      academicYear: '2026/27',
      yearOfStudy: 3,
      semester: 'Semester 1',
      isActive: true,
    })
  );
  await assertSucceeds(
    deptAdminDb.collection('courses').doc(CRS_S2).set({
      id: CRS_S2,
      courseCode: 'COSC304',
      courseName: 'Computer Networks',
      teacherId: TCH_ID,
      departmentId: 'dep_cs',
      semesterId: SEM_2,
      academicYear: '2026/27',
      yearOfStudy: 3,
      semester: 'Semester 2',
      isActive: true,
    })
  );

  const s1Variants = ['Semester 1', 'Semester I', 'semester 1', 'semester i', '1'];
  const s2Variants = ['Semester 2', 'Semester II', 'semester 2', 'semester ii', '2'];

  const stuS1Db = testEnv.authenticatedContext(STU_S1_UID, {
    email: 'vis_stu_cs_y3_s1@wcu.edu.et',
    email_verified: true,
  }).firestore();
  const stuS2Db = testEnv.authenticatedContext(STU_S2_UID, {
    email: 'vis_stu_cs_y3_s2@wcu.edu.et',
    email_verified: true,
  }).firestore();
  const stuUnappDb = testEnv.authenticatedContext(STU_UNAPP_UID, {
    email: 'vis_stu_cs_unapp@wcu.edu.et',
    email_verified: true,
  }).firestore();

  // Approved Semester 1 student sees assigned teacher and BOTH canonical & legacy Semester 1 courses
  const s1Teachers = await assertSucceeds(
    stuS1Db.collection('teachers')
      .where('departmentId', '==', 'dep_cs')
      .where('isActive', '==', true)
      .get()
  );
  assert.deepStrictEqual(s1Teachers.docs.map((d) => d.id), [TCH_ID]);

  const s1Courses = await assertSucceeds(
    stuS1Db.collection('courses')
      .where('departmentId', '==', 'dep_cs')
      .where('isActive', '==', true)
      .where('yearOfStudy', '==', 3)
      .where('semester', 'in', s1Variants)
      .get()
  );
  assert.deepStrictEqual(
    s1Courses.docs.map((d) => d.id).sort(),
    [CRS_CANON_S1, CRS_LEGACY_S1].sort()
  );

  // Approved Semester 2 student sees ONLY Semester 2 course
  const s2Courses = await assertSucceeds(
    stuS2Db.collection('courses')
      .where('departmentId', '==', 'dep_cs')
      .where('isActive', '==', true)
      .where('yearOfStudy', '==', 3)
      .where('semester', 'in', s2Variants)
      .get()
  );
  assert.deepStrictEqual(s2Courses.docs.map((d) => d.id), [CRS_S2]);

  // Cross-semester, wrong-year, wrong-department, and unapproved queries MUST be denied
  await assertFails(
    stuS1Db.collection('courses')
      .where('departmentId', '==', 'dep_cs')
      .where('isActive', '==', true)
      .where('yearOfStudy', '==', 3)
      .where('semester', 'in', ['Semester 1', 'Semester 2'])
      .get()
  );
  await assertFails(
    stuS1Db.collection('courses')
      .where('departmentId', '==', 'dep_cs')
      .where('isActive', '==', true)
      .where('yearOfStudy', '==', 4)
      .where('semester', 'in', s1Variants)
      .get()
  );
  await assertFails(
    stuS1Db.collection('courses')
      .where('departmentId', '==', 'dep_se')
      .where('isActive', '==', true)
      .where('yearOfStudy', '==', 3)
      .where('semester', 'in', s1Variants)
      .get()
  );
  await assertFails(
    stuUnappDb.collection('courses')
      .where('departmentId', '==', 'dep_cs')
      .where('isActive', '==', true)
      .where('yearOfStudy', '==', 3)
      .where('semester', 'in', s1Variants)
      .get()
  );
});

test('34. Dynamic faculties/departments: unauthenticated active-only reads and student registration validation across all faculties', async () => {
  const FAC_HEALTH = 'fac_health_sci';
  const FAC_CUSTOM = 'fac_arch_custom';
  const FAC_INACTIVE = 'fac_archived_01';
  const DEP_NURSING = 'dep_comp_nursing';
  const DEP_PUBLIC_HEALTH = 'dep_public_health';
  const DEP_CUSTOM = 'dep_urban_custom';
  const DEP_INACTIVE = 'dep_inactive_01';
  const DEP_UNDER_INACTIVE_FAC = 'dep_under_inact_fac';

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection('faculties').doc(FAC_HEALTH).set({
      id: FAC_HEALTH,
      name: 'College of Health Sciences',
      description: 'Health Sciences',
      isActive: true,
    });
    await db.collection('faculties').doc(FAC_CUSTOM).set({
      id: FAC_CUSTOM,
      name: 'School of Architecture and Design',
      description: 'Super Admin custom faculty',
      isActive: true,
    });
    await db.collection('faculties').doc(FAC_INACTIVE).set({
      id: FAC_INACTIVE,
      name: 'Archived Faculty',
      description: 'Inactive faculty',
      isActive: false,
    });
    await db.collection('departments').doc(DEP_NURSING).set({
      id: DEP_NURSING,
      name: 'Comprehensive Nursing',
      facultyId: FAC_HEALTH,
      description: 'Nursing',
      isActive: true,
    });
    await db.collection('departments').doc(DEP_PUBLIC_HEALTH).set({
      id: DEP_PUBLIC_HEALTH,
      name: 'Public Health',
      facultyId: FAC_HEALTH,
      description: 'Public Health',
      isActive: true,
    });
    await db.collection('departments').doc(DEP_CUSTOM).set({
      id: DEP_CUSTOM,
      name: 'Urban Planning',
      facultyId: FAC_CUSTOM,
      description: 'Custom dept',
      isActive: true,
    });
    await db.collection('departments').doc(DEP_INACTIVE).set({
      id: DEP_INACTIVE,
      name: 'Inactive Department',
      facultyId: FAC_HEALTH,
      description: 'Should not be selectable',
      isActive: false,
    });
    await db.collection('departments').doc(DEP_UNDER_INACTIVE_FAC).set({
      id: DEP_UNDER_INACTIVE_FAC,
      name: 'Orphaned Active Dept',
      facultyId: FAC_INACTIVE,
      description: 'Parent faculty is inactive',
      isActive: true,
    });
  });

  // Unauthenticated client CAN list ONLY active faculties & active departments for selected faculty
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const activeFacs = await assertSucceeds(
    unauthDb.collection('faculties').where('isActive', '==', true).get()
  );
  assert.deepStrictEqual(
    activeFacs.docs.map((d) => d.id).sort(),
    ['fac_eng_tech', FAC_HEALTH, FAC_CUSTOM].sort()
  );

  const healthDepts = await assertSucceeds(
    unauthDb.collection('departments')
      .where('facultyId', '==', FAC_HEALTH)
      .where('isActive', '==', true)
      .get()
  );
  assert.deepStrictEqual(
    healthDepts.docs.map((d) => d.id).sort(),
    [DEP_NURSING, DEP_PUBLIC_HEALTH].sort()
  );

  // Unauthenticated client CANNOT get inactive records, run unfiltered list, or write/delete catalog records
  await assertFails(unauthDb.collection('faculties').doc(FAC_INACTIVE).get());
  await assertFails(unauthDb.collection('departments').doc(DEP_INACTIVE).get());
  await assertFails(unauthDb.collection('faculties').get());
  await assertFails(unauthDb.collection('departments').get());
  await assertFails(
    unauthDb.collection('faculties').doc('fac_unauth_new').set({
      id: 'fac_unauth_new',
      name: 'Unauthorized Faculty',
      description: 'Must fail',
      isActive: true,
    })
  );
  await assertFails(
    unauthDb.collection('departments').doc('dep_unauth_new').set({
      id: 'dep_unauth_new',
      name: 'Unauthorized Dept',
      facultyId: FAC_HEALTH,
      description: 'Must fail',
      isActive: true,
    })
  );
  await assertFails(unauthDb.collection('faculties').doc(FAC_HEALTH).delete());
  await assertFails(unauthDb.collection('departments').doc(DEP_NURSING).delete());

  // Students can register across ALL 4 active faculty/department pairs
  const validRegistrations = [
    { uid: 'stu_dyn_cs', email: 'dyn.cs@wcu.edu.et', facultyId: 'fac_eng_tech', departmentId: 'dep_cs' },
    { uid: 'stu_dyn_nursing', email: 'dyn.nursing@wcu.edu.et', facultyId: FAC_HEALTH, departmentId: DEP_NURSING },
    { uid: 'stu_dyn_ph', email: 'dyn.ph@wcu.edu.et', facultyId: FAC_HEALTH, departmentId: DEP_PUBLIC_HEALTH },
    { uid: 'stu_dyn_custom', email: 'dyn.custom@wcu.edu.et', facultyId: FAC_CUSTOM, departmentId: DEP_CUSTOM },
  ];
  for (const reg of validRegistrations) {
    const db = testEnv.authenticatedContext(reg.uid, { email: reg.email, email_verified: true }).firestore();
    await assertSucceeds(
      db.collection('users').doc(reg.uid).set(
        validStudentPayload(reg.uid, {
          email: reg.email,
          facultyId: reg.facultyId,
          departmentId: reg.departmentId,
        })
      )
    );
  }

  // Invalid registrations MUST be rejected
  const invalidRegistrations = [
    { uid: 'stu_bad_mismatch', facultyId: FAC_HEALTH, departmentId: 'dep_cs', label: 'mismatched faculty/department' },
    { uid: 'stu_bad_inact_dept', facultyId: FAC_HEALTH, departmentId: DEP_INACTIVE, label: 'inactive department' },
    { uid: 'stu_bad_inact_fac', facultyId: FAC_INACTIVE, departmentId: DEP_UNDER_INACTIVE_FAC, label: 'inactive faculty' },
    { uid: 'stu_bad_missing_fac', facultyId: 'fac_nonexistent', departmentId: DEP_NURSING, label: 'nonexistent faculty' },
    { uid: 'stu_bad_missing_dept', facultyId: FAC_HEALTH, departmentId: 'dep_nonexistent', label: 'nonexistent department' },
  ];
  for (const bad of invalidRegistrations) {
    const db = testEnv.authenticatedContext(bad.uid, { email: `${bad.uid}@wcu.edu.et`, email_verified: true }).firestore();
    await assertFails(
      db.collection('users').doc(bad.uid).set(
        validStudentPayload(bad.uid, {
          email: `${bad.uid}@wcu.edu.et`,
          facultyId: bad.facultyId,
          departmentId: bad.departmentId,
        })
      ),
      `Expected create to fail for ${bad.label}`
    );
  }

  // Rejected student update changing facultyId/departmentId MUST also satisfy hasActiveMatchingFacultyAndDepartment
  const REJ_UID = 'stu_dyn_rejected';
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection('users').doc(REJ_UID).set(
      validStudentPayload(REJ_UID, {
        email: 'dyn.rejected@wcu.edu.et',
        facultyId: 'fac_eng_tech',
        departmentId: 'dep_cs',
        registrationStatus: 'REJECTED',
        rejectionReason: 'Wrong faculty selected',
      })
    );
  });
  const rejDb = testEnv.authenticatedContext(REJ_UID, {
    email: 'dyn.rejected@wcu.edu.et',
    email_verified: true,
  }).firestore();

  // Mismatched update rejected
  await assertFails(
    rejDb.collection('users').doc(REJ_UID).update({
      facultyId: FAC_HEALTH,
      departmentId: 'dep_cs',
      registrationStatus: 'PENDING',
      rejectionReason: '',
      updatedAt: new Date(Date.now() - 200),
    })
  );
  // Inactive department update rejected
  await assertFails(
    rejDb.collection('users').doc(REJ_UID).update({
      facultyId: FAC_HEALTH,
      departmentId: DEP_INACTIVE,
      registrationStatus: 'PENDING',
      rejectionReason: '',
      updatedAt: new Date(Date.now() - 200),
    })
  );
  // Valid matching active faculty + department update succeeds
  await assertSucceeds(
    rejDb.collection('users').doc(REJ_UID).update({
      facultyId: FAC_HEALTH,
      departmentId: DEP_NURSING,
      registrationStatus: 'PENDING',
      rejectionReason: '',
      updatedAt: new Date(Date.now() - 200),
    })
  );
});
