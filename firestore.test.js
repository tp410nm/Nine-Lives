const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_123";
const BOB_UID = "bob_456";

const [emulatorHost, emulatorPortStr] = (
  process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085"
).split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

before(async () => {
  const rules = fs.readFileSync("./firestore.rules", "utf8");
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
  if (testEnv) await testEnv.cleanup();
});

beforeEach(async () => {
  if (testEnv) await testEnv.clearFirestore();
});

function pastDate(offsetMs = 5000) {
  return new Date(Date.now() - offsetMs);
}

test("Unauthenticated user cannot read or write any user collection", async () => {
  const db = testEnv.unauthenticatedContext().firestore();
  await assertFails(db.collection("users").doc(ALICE_UID).get());
  await assertFails(
    db.collection("users").doc(ALICE_UID).collection("storageAccounts").get()
  );
  await assertFails(
    db.collection("users").doc(ALICE_UID).collection("files").doc("fil_1").set({
      userId: ALICE_UID,
      storageAccountId: "acc_1",
      providerFileId: "drv_1",
      name: "secret.pdf",
      mimeType: "application/pdf",
      category: "PDF",
      sizeBytes: 1024,
      virtualPath: "/secret.pdf",
      trashed: false,
      createdAt: pastDate(),
      updatedAt: pastDate(),
    })
  );
});

test("UserProfile: owner create, partial update, immutable fields, and cross-user denial", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const created = pastDate(10000);

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).set({
      userId: ALICE_UID,
      email: "alice@example.com",
      displayName: "Alice",
      routingStrategy: "AUTOMATIC",
      createdAt: created,
      updatedAt: created,
    })
  );

  // Update routing strategy
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).update({
      routingStrategy: "MOST_FREE_SPACE",
      updatedAt: pastDate(1000),
    })
  );

  // Reject lowercase strategy (enum mismatch)
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).update({
      routingStrategy: "most_free_space",
      updatedAt: pastDate(500),
    })
  );

  // Reject immutable createdAt change
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).update({
      createdAt: pastDate(500),
      updatedAt: pastDate(500),
    })
  );

  // Reject future timestamp
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).update({
      displayName: "Alice Future",
      updatedAt: new Date(Date.now() + 60000),
    })
  );

  // Cross-user read/write denied
  await assertFails(bobDb.collection("users").doc(ALICE_UID).get());
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).update({
      displayName: "Hijacked",
      updatedAt: pastDate(500),
    })
  );
});

test("StorageAccount: blocks OAuth token injection & supports non-destructive disconnect", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const created = pastDate(10000);

  // Valid create (no tokens, no `id` field)
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("storageAccounts").doc("acc_1").set({
      userId: ALICE_UID,
      googleEmail: "drive1@gmail.com",
      displayName: "Drive One",
      accountColor: "#2563EB",
      status: "READY",
      quotaStatus: "VERIFIED",
      quotaLimitBytes: 15000000000,
      quotaUsageBytes: 2000000000,
      availableBytes: 13000000000,
      syncState: "SYNCED",
      primaryAccount: true,
      createdAt: created,
      updatedAt: created,
    })
  );

  // Reject storing tokens/credentials in Firestore
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("storageAccounts").doc("acc_2").set({
      userId: ALICE_UID,
      googleEmail: "drive2@gmail.com",
      displayName: "Drive Two",
      accountColor: "#059669",
      status: "READY",
      quotaStatus: "VERIFIED",
      quotaLimitBytes: 15000000000,
      quotaUsageBytes: 0,
      availableBytes: 15000000000,
      syncState: "IDLE",
      primaryAccount: false,
      refreshToken: "should-be-blocked",
      createdAt: created,
      updatedAt: created,
    })
  );

  // Reject @DocumentId `id` field in payload
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("storageAccounts").doc("acc_3").set({
      id: "acc_3",
      userId: ALICE_UID,
      googleEmail: "drive3@gmail.com",
      displayName: "Drive Three",
      accountColor: "#7C3AED",
      status: "READY",
      quotaStatus: "UNKNOWN",
      quotaLimitBytes: 0,
      quotaUsageBytes: 0,
      availableBytes: 0,
      syncState: "IDLE",
      primaryAccount: false,
      createdAt: created,
      updatedAt: created,
    })
  );

  // Non-destructive disconnect update succeeds
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("storageAccounts").doc("acc_1").update({
      status: "DISCONNECTED",
      primaryAccount: false,
      syncState: "IDLE",
      updatedAt: pastDate(500),
    })
  );

  // Cross-user list denied
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("storageAccounts").get()
  );
  // Owner list succeeds
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("storageAccounts").get()
  );
});

test("Folders, Files, UploadSessions & Append-Only AuditLogs enforce parity and ownership", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const created = pastDate(10000);

  // Folder create & rename
  const folderRef = aliceDb.collection("users").doc(ALICE_UID).collection("folders").doc("fld_abc");
  await assertSucceeds(
    folderRef.set({
      userId: ALICE_UID,
      storageAccountId: "acc_1",
      providerFolderId: "drv_folder_1",
      name: "Projects",
      virtualPath: "/Projects",
      trashed: false,
      createdAt: created,
      updatedAt: created,
    })
  );
  await assertSucceeds(
    folderRef.update({ name: "Work Projects", virtualPath: "/Work Projects", updatedAt: pastDate(500) })
  );

  // File create & trash update
  const fileRef = aliceDb.collection("users").doc(ALICE_UID).collection("files").doc("fil_abc");
  await assertSucceeds(
    fileRef.set({
      userId: ALICE_UID,
      storageAccountId: "acc_1",
      providerFileId: "drv_file_1",
      name: "spec.pdf",
      mimeType: "application/pdf",
      category: "PDF",
      sizeBytes: 4096,
      folderId: "fld_abc",
      providerParentId: "drv_folder_1",
      virtualPath: "/Work Projects/spec.pdf",
      trashed: false,
      driveModifiedEpochMs: Date.now() - 10000,
      createdAt: created,
      updatedAt: created,
    })
  );
  // Reject changing providerFileId (immutable)
  await assertFails(
    fileRef.update({ providerFileId: "tampered", updatedAt: pastDate(500) })
  );
  // Valid trash toggle
  await assertSucceeds(
    fileRef.update({ trashed: true, trashedAt: pastDate(500), updatedAt: pastDate(500) })
  );

  // UploadSession create & progress update
  const upRef = aliceDb.collection("users").doc(ALICE_UID).collection("uploadSessions").doc("up_123");
  await assertSucceeds(
    upRef.set({
      userId: ALICE_UID,
      fileName: "video.mp4",
      mimeType: "video/mp4",
      totalBytes: 10000,
      uploadedBytes: 0,
      status: "QUEUED",
      retryCount: 0,
      dedupeKey: "upl_abc",
      createdAt: created,
      updatedAt: created,
    })
  );
  await assertSucceeds(
    upRef.update({ uploadedBytes: 5000, status: "UPLOADING", updatedAt: pastDate(500) })
  );
  // Owner query matching Kotlin repository orderBy
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("uploadSessions")
      .orderBy("updatedAt", "desc")
      .get()
  );

  // AuditLog is append-only (update denied)
  const logRef = aliceDb.collection("users").doc(ALICE_UID).collection("auditLogs").doc("log_1");
  await assertSucceeds(
    logRef.set({
      userId: ALICE_UID,
      action: "ACCOUNT_CONNECTED",
      severity: "INFO",
      message: "Connected Drive account.",
      accountId: "acc_1",
      createdAt: created,
    })
  );
  await assertFails(logRef.update({ message: "Tampered log" }));
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("auditLogs")
      .orderBy("createdAt", "desc")
      .limit(150)
      .get()
  );
});
