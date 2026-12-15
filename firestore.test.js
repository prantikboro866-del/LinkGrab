const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_user_123";
const BOB_UID = "bob_user_456";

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
  if (testEnv) {
    await testEnv.cleanup();
  }
});

beforeEach(async () => {
  if (testEnv) {
    await testEnv.clearFirestore();
  }
});

function validSettings() {
  return {
    themeMode: "DARK",
    defaultFormat: "MP4",
    defaultQuality: "720p",
    backendBaseUrl: "",
  };
}

function validUserPayload(uid, now) {
  return {
    userId: uid,
    displayName: "Alice Tester",
    email: "alice@example.com",
    legalAccepted: true,
    settings: validSettings(),
    createdAt: now,
    updatedAt: now,
  };
}

function validDownloadPayload(uid, now) {
  return {
    userId: uid,
    url: "https://commondatastorage.googleapis.com/gtv-videos-bucket/sample/BigBuckBunny.mp4",
    title: "Big Buck Bunny",
    uploader: "Blender Foundation",
    thumbnail: "https://commondatastorage.googleapis.com/gtv-videos-bucket/sample/images/BigBuckBunny.jpg",
    format: "MP4",
    quality: "720p",
    status: "queued",
    progress: 0,
    createdAt: now,
    updatedAt: now,
  };
}

test("Unauthenticated user: denied all reads and writes", async () => {
  const unauth = testEnv.unauthenticatedContext().firestore();
  const past = new Date(Date.now() - 2000);

  await assertFails(unauth.collection("users").doc(ALICE_UID).get());
  await assertFails(
    unauth.collection("users").doc(ALICE_UID).set(validUserPayload(ALICE_UID, past))
  );
  await assertFails(
    unauth.collection("users").doc(ALICE_UID).collection("downloads").get()
  );
  await assertFails(unauth.collection("rateLimits").doc(ALICE_UID).get());
});

test("User profile: owner create, partial update, and ghost/cross-user denial", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const past = new Date(Date.now() - 5000);

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).set(validUserPayload(ALICE_UID, past))
  );

  // Partial update on settings & legalAccepted succeeds
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).update({
      "settings.themeMode": "LIGHT",
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Immutable createdAt cannot be modified
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).update({
      createdAt: new Date(Date.now() - 500),
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Ghost field is rejected
  await assertFails(
    aliceDb.collection("users").doc(BOB_UID + "_extra").set({
      ...validUserPayload(ALICE_UID, past),
      isAdmin: true,
    })
  );

  // Cross-user read/write is rejected
  await assertFails(bobDb.collection("users").doc(ALICE_UID).get());
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).update({
      displayName: "Hijacked",
      updatedAt: new Date(Date.now() - 500),
    })
  );
});

test("Downloads subcollection: lifecycle transitions, terminal lock, and list isolation", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const past = new Date(Date.now() - 5000);

  const jobRef = aliceDb
    .collection("users")
    .doc(ALICE_UID)
    .collection("downloads")
    .doc("job_1");

  // Create starts in queued
  await assertSucceeds(jobRef.set(validDownloadPayload(ALICE_UID, past)));

  // Reject creating directly in ready state
  await assertFails(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("downloads")
      .doc("job_bad")
      .set({
        ...validDownloadPayload(ALICE_UID, past),
        status: "ready",
      })
  );

  // Reject including @DocumentId `id` inside payload
  await assertFails(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("downloads")
      .doc("job_with_id")
      .set({
        id: "job_with_id",
        ...validDownloadPayload(ALICE_UID, past),
      })
  );

  // Transition queued -> processing -> ready
  await assertSucceeds(
    jobRef.update({
      status: "processing",
      progress: 45,
      updatedAt: new Date(Date.now() - 2000),
    })
  );

  await assertSucceeds(
    jobRef.update({
      status: "ready",
      progress: 100,
      localUri: "content://media/external/downloads/123",
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Terminal state lock: cannot update after ready
  await assertFails(
    jobRef.update({
      status: "processing",
      progress: 10,
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Owner list query ordered by createdAt succeeds (matches DownloadRepository)
  await assertSucceeds(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("downloads")
      .orderBy("createdAt", "desc")
      .get()
  );

  // Cross-user list and delete fail
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("downloads").get()
  );
  await assertFails(
    bobDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("downloads")
      .doc("job_1")
      .delete()
  );

  // Owner delete succeeds
  await assertSucceeds(jobRef.delete());
});

test("RateLimits: owner read/write within bounds, deny listing and overflow", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const past = new Date(Date.now() - 5000);

  await assertSucceeds(
    aliceDb.collection("rateLimits").doc(ALICE_UID).set({
      userId: ALICE_UID,
      count: 1,
      windowStart: past,
      updatedAt: past,
    })
  );

  // Increment within limit succeeds
  await assertSucceeds(
    aliceDb.collection("rateLimits").doc(ALICE_UID).update({
      count: 10,
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Exceeding max 10 fails
  await assertFails(
    aliceDb.collection("rateLimits").doc(ALICE_UID).update({
      count: 11,
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Tampered future timestamp fails
  await assertFails(
    aliceDb.collection("rateLimits").doc(ALICE_UID).update({
      count: 2,
      updatedAt: new Date(Date.now() + 60000),
    })
  );

  // Listing rateLimits collection is forbidden
  await assertFails(aliceDb.collection("rateLimits").get());
  await assertFails(bobDb.collection("rateLimits").doc(ALICE_UID).get());
});
