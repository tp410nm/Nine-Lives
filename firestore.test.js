const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");
const firebase = require("firebase/compat/app");
require("firebase/compat/firestore");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_123";
const BOB_UID = "bob_456";
const ANON_UID = "anon_789";

const [emulatorHost, emulatorPortStr] = (
  process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085"
).split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

function serverTs() {
  return firebase.firestore.FieldValue.serverTimestamp();
}

function pastDate(offsetMs = 5000) {
  return new Date(Date.now() - offsetMs);
}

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
      createdAt: serverTs(),
      updatedAt: serverTs(),
    })
  );
});

test("UserProfile: verified email binding, anonymous guest linking, immutable fields, and cross-user denial", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID, {
    email: "alice@example.com",
    email_verified: true,
    firebase: { sign_in_provider: "google.com" },
  }).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID, {
    email: "bob@example.com",
    email_verified: true,
    firebase: { sign_in_provider: "google.com" },
  }).firestore();
  const anonDb = testEnv.authenticatedContext(ANON_UID, {
    firebase: { sign_in_provider: "anonymous" },
  }).firestore();

  // Reject spoofed email for verified Google user
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).set({
      userId: ALICE_UID,
      email: "spoofed@example.com",
      displayName: "Alice",
      routingStrategy: "AUTOMATIC",
      createdAt: serverTs(),
      updatedAt: serverTs(),
    })
  );

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).set({
      userId: ALICE_UID,
      email: "alice@example.com",
      displayName: "Alice",
      routingStrategy: "AUTOMATIC",
      createdAt: serverTs(),
      updatedAt: serverTs(),
    })
  );

  // Anonymous guest onboarding succeeds with guest-<uid>@local.invalid
  await assertSucceeds(
    anonDb.collection("users").doc(ANON_UID).set({
      userId: ANON_UID,
      email: `guest-${ANON_UID}@local.invalid`,
      displayName: "Guest",
      routingStrategy: "AUTOMATIC",
      createdAt: serverTs(),
      updatedAt: serverTs(),
    })
  );
  // Anonymous guest cannot spoof a non-guest email
  await assertFails(
    anonDb.collection("users").doc(ANON_UID).update({
      email: "someone@example.com",
      updatedAt: serverTs(),
    })
  );
  // Linking anonymous UID to verified Google account can update email
  const linkedAnonDb = testEnv.authenticatedContext(ANON_UID, {
    email: "linked@example.com",
    email_verified: true,
    firebase: { sign_in_provider: "google.com" },
  }).firestore();
  await assertSucceeds(
    linkedAnonDb.collection("users").doc(ANON_UID).update({
      email: "linked@example.com",
      displayName: "Linked User",
      updatedAt: serverTs(),
    })
  );

  // Update routing strategy
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).update({
      routingStrategy: "MOST_FREE_SPACE",
      updatedAt: serverTs(),
    })
  );

  // Reject lowercase strategy (enum mismatch)
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).update({
      routingStrategy: "most_free_space",
      updatedAt: serverTs(),
    })
  );

  // Reject immutable createdAt change
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).update({
      createdAt: pastDate(500),
      updatedAt: serverTs(),
    })
  );

  // Reject future / non-server timestamp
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
      updatedAt: serverTs(),
    })
  );
});

test("StorageAccount: blocks token injection, enforces immutable googleEmail, supports disconnect", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();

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
      createdAt: serverTs(),
      updatedAt: serverTs(),
    })
  );

  // Reject mutating googleEmail on existing accountId
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("storageAccounts").doc("acc_1").update({
      googleEmail: "different@gmail.com",
      updatedAt: serverTs(),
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
      createdAt: serverTs(),
      updatedAt: serverTs(),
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
      createdAt: serverTs(),
      updatedAt: serverTs(),
    })
  );

  // Non-destructive disconnect update succeeds
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("storageAccounts").doc("acc_1").update({
      status: "DISCONNECTED",
      primaryAccount: false,
      syncState: "IDLE",
      updatedAt: serverTs(),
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

test("Folders, Files, UploadSessions & Append-Only AuditLogs enforce parity, integrity, and state machine", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();

  // Seed parent account before creating folders/files (required by existsAfter)
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("storageAccounts").doc("acc_1").set({
      userId: ALICE_UID,
      googleEmail: "drive1@gmail.com",
      displayName: "Drive One",
      accountColor: "#2563EB",
      status: "READY",
      quotaStatus: "VERIFIED",
      quotaLimitBytes: 15000000000,
      quotaUsageBytes: 0,
      availableBytes: 15000000000,
      syncState: "IDLE",
      primaryAccount: true,
      createdAt: serverTs(),
      updatedAt: serverTs(),
    })
  );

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
      createdAt: serverTs(),
      updatedAt: serverTs(),
    })
  );
  // Reject self-parenting folder
  await assertFails(
    folderRef.update({ parentFolderId: "fld_abc", updatedAt: serverTs() })
  );
  await assertSucceeds(
    folderRef.update({ name: "Work Projects", virtualPath: "/Work Projects", updatedAt: serverTs() })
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
      webViewLink: "https://drive.google.com/file/d/drv_file_1/view",
      trashed: false,
      driveModifiedEpochMs: Date.now() - 10000,
      createdAt: serverTs(),
      updatedAt: serverTs(),
    })
  );
  // Reject non-HTTPS webViewLink
  await assertFails(
    fileRef.update({ webViewLink: "javascript:alert(1)", updatedAt: serverTs() })
  );
  // Reject changing providerFileId (immutable)
  await assertFails(
    fileRef.update({ providerFileId: "tampered", updatedAt: serverTs() })
  );
  // Valid trash toggle
  await assertSucceeds(
    fileRef.update({ trashed: true, trashedAt: serverTs(), updatedAt: serverTs() })
  );

  // Reject unverified email claim (fail closed)
  const unverifiedDb = testEnv.authenticatedContext("unv_1", {
    email: "unverified@example.com",
    email_verified: false,
    firebase: { sign_in_provider: "password" },
  }).firestore();
  await assertFails(
    unverifiedDb.collection("users").doc("unv_1").set({
      userId: "unv_1",
      email: "unverified@example.com",
      displayName: "Unverified",
      routingStrategy: "AUTOMATIC",
      createdAt: serverTs(),
      updatedAt: serverTs(),
    })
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
      targetAccountId: "acc_1",
      status: "QUEUED",
      retryCount: 0,
      dedupeKey: "upl_abc",
      createdAt: serverTs(),
      updatedAt: serverTs(),
    })
  );
  // Reject uploadedBytes > totalBytes
  await assertFails(
    upRef.update({ uploadedBytes: 10001, status: "UPLOADING", updatedAt: serverTs() })
  );
  await assertSucceeds(
    upRef.update({ uploadedBytes: 5000, status: "UPLOADING", updatedAt: serverTs() })
  );
  // Reject COMPLETED before uploadedBytes == totalBytes
  await assertFails(
    upRef.update({ uploadedBytes: 5000, status: "COMPLETED", updatedAt: serverTs() })
  );
  await assertSucceeds(
    upRef.update({ uploadedBytes: 10000, status: "COMPLETED", updatedAt: serverTs() })
  );
  // Reject transitioning out of COMPLETED
  await assertFails(
    upRef.update({ status: "QUEUED", updatedAt: serverTs() })
  );
  // Reject transitioning out of CANCELLED
  const upCancelRef = aliceDb.collection("users").doc(ALICE_UID).collection("uploadSessions").doc("up_456");
  await assertSucceeds(
    upCancelRef.set({
      userId: ALICE_UID,
      fileName: "draft.pdf",
      mimeType: "application/pdf",
      totalBytes: 2048,
      uploadedBytes: 0,
      status: "QUEUED",
      retryCount: 0,
      dedupeKey: "upl_def",
      createdAt: serverTs(),
      updatedAt: serverTs(),
    })
  );
  await assertSucceeds(
    upCancelRef.update({ status: "CANCELLED", updatedAt: serverTs() })
  );
  await assertFails(
    upCancelRef.update({ status: "QUEUED", updatedAt: serverTs() })
  );
  // Owner query matching Kotlin repository orderBy
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("uploadSessions")
      .orderBy("updatedAt", "desc")
      .get()
  );

  // AuditLog is append-only (update denied, owner delete allowed for Clear Logs)
  const logRef = aliceDb.collection("users").doc(ALICE_UID).collection("auditLogs").doc("log_1");
  await assertSucceeds(
    logRef.set({
      userId: ALICE_UID,
      action: "ACCOUNT_CONNECTED",
      severity: "INFO",
      message: "Connected Drive account.",
      accountId: "acc_1",
      createdAt: serverTs(),
    })
  );
  await assertFails(logRef.update({ message: "Tampered log" }));
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("auditLogs")
      .orderBy("createdAt", "desc")
      .limit(150)
      .get()
  );
  await assertSucceeds(logRef.delete());
});
