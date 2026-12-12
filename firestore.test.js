const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_uid_001";
const BOB_UID = "bob_uid_002";
const CAROL_UID = "carol_uid_003";

const [emulatorHost, emulatorPortStr] = (process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085").split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

function pastTimestamp(offsetMs = 2000) {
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
  if (testEnv) {
    await testEnv.cleanup();
  }
});

beforeEach(async () => {
  if (testEnv) {
    await testEnv.clearFirestore();
  }
});

test("Unauthenticated users cannot read or write any collection", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  await assertFails(unauthDb.collection("families").where("memberUids", "array-contains", ALICE_UID).get());
  await assertFails(unauthDb.collection("invite_codes").doc("ABC123").get());
  await assertFails(
    unauthDb.collection("users").doc(ALICE_UID).set({
      uid: ALICE_UID,
      profileId: "ALIC-1122AA",
      username: "Alice",
      createdAt: pastTimestamp(),
      updatedAt: pastTimestamp(),
    })
  );
});

test("Users collection isolates reads/writes to own UID", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();

  const created = pastTimestamp(5000);
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).set({
      uid: ALICE_UID,
      profileId: "ALIC-1122AA",
      username: "Alice",
      createdAt: created,
      updatedAt: created,
    })
  );

  // Partial update allowed
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).update({
      username: "Alice Rossi",
      activeFamilyId: "fam_1",
      updatedAt: pastTimestamp(),
    })
  );

  // Cross-user read & write rejected
  await assertFails(bobDb.collection("users").doc(ALICE_UID).get());
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).update({
      username: "Hacked",
      updatedAt: pastTimestamp(),
    })
  );

  // Ghost field injection rejected
  await assertFails(
    bobDb.collection("users").doc(BOB_UID).set({
      uid: BOB_UID,
      profileId: "BOB-1122BB",
      username: "Bob",
      isAdmin: true,
      createdAt: created,
      updatedAt: created,
    })
  );
});

test("Family lifecycle, remote invite join, items sync, and outsider denial", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const carolDb = testEnv.authenticatedContext(CAROL_UID).firestore();
  const t0 = pastTimestamp(10000);

  // Alice creates family & active invite code
  await assertSucceeds(
    aliceDb.collection("families").doc("fam_1").set({
      name: "Casa Rossi",
      inviteCode: "CASA99",
      ownerUid: ALICE_UID,
      ownerProfileId: "ALIC-1122AA",
      memberUids: [ALICE_UID],
      deleted: false,
      createdAt: t0,
      updatedAt: t0,
    })
  );

  await assertSucceeds(
    aliceDb.collection("invite_codes").doc("CASA99").set({
      familyId: "fam_1",
      familyName: "Casa Rossi",
      ownerUid: ALICE_UID,
      ownerProfileId: "ALIC-1122AA",
      active: true,
      createdAt: t0,
      updatedAt: t0,
    })
  );

  await assertSucceeds(
    aliceDb.collection("families").doc("fam_1").collection("members").doc(ALICE_UID).set({
      uid: ALICE_UID,
      familyId: "fam_1",
      profileId: "ALIC-1122AA",
      username: "Alice",
      role: "OWNER",
      removed: false,
      memberUids: [ALICE_UID],
      createdAt: t0,
      updatedAt: t0,
    })
  );

  // Listing invite codes is forbidden (no scraping)
  await assertFails(bobDb.collection("invite_codes").get());

  // Bob looks up exact invite code and joins remotely
  await assertSucceeds(bobDb.collection("invite_codes").doc("CASA99").get());
  await assertSucceeds(
    bobDb.collection("families").doc("fam_1").update({
      memberUids: [ALICE_UID, BOB_UID],
      updatedAt: pastTimestamp(),
    })
  );
  await assertSucceeds(
    bobDb.collection("families").doc("fam_1").collection("members").doc(BOB_UID).set({
      uid: BOB_UID,
      familyId: "fam_1",
      profileId: "BOB-3344CC",
      username: "Bob",
      role: "MEMBER",
      removed: false,
      memberUids: [ALICE_UID, BOB_UID],
      createdAt: t0,
      updatedAt: pastTimestamp(),
    })
  );

  // Bob cannot self-escalate to OWNER on create or overwrite family owner
  await assertFails(
    carolDb.collection("families").doc("fam_1").update({
      ownerUid: CAROL_UID,
      memberUids: [ALICE_UID, BOB_UID, CAROL_UID],
      updatedAt: pastTimestamp(),
    })
  );

  // Bob adds an item & activity over cellular from afar
  await assertSucceeds(
    bobDb.collection("families").doc("fam_1").collection("items").doc("item_1").set({
      familyId: "fam_1",
      name: "Latte Intero",
      quantity: 2,
      unit: "L",
      category: "Latticini & Uova",
      note: "Parzialmente scremato",
      checked: false,
      addedByProfileId: "BOB-3344CC",
      addedByName: "Bob",
      deleted: false,
      memberUids: [ALICE_UID, BOB_UID],
      updatedByUid: BOB_UID,
      createdAt: t0,
      updatedAt: t0,
    })
  );

  await assertSucceeds(
    bobDb.collection("families").doc("fam_1").collection("activities").doc("act_1").set({
      familyId: "fam_1",
      itemId: "item_1",
      itemName: "Latte Intero",
      action: "ADDED",
      actorProfileId: "BOB-3344CC",
      actorName: "Bob",
      memberUids: [ALICE_UID, BOB_UID],
      createdByUid: BOB_UID,
      createdAt: t0,
    })
  );

  // Alice reads items & activities via memberUids-aligned query and toggles item checked
  await assertSucceeds(
    aliceDb.collection("families").doc("fam_1").collection("items")
      .where("memberUids", "array-contains", ALICE_UID)
      .get()
  );
  await assertSucceeds(
    aliceDb.collection("families").doc("fam_1").collection("items").doc("item_1").update({
      checked: true,
      checkedByProfileId: "ALIC-1122AA",
      checkedByName: "Alice",
      updatedByUid: ALICE_UID,
      updatedAt: pastTimestamp(),
    })
  );

  // Carol (not a member) cannot list or read family or items, and unfiltered/forged queries fail
  await assertFails(carolDb.collection("families").get());
  await assertFails(carolDb.collection("families").doc("fam_1").get());
  await assertFails(carolDb.collection("families").doc("fam_1").collection("items").get());
  await assertFails(carolDb.collection("families").doc("fam_1").collection("items").doc("item_1").get());
  await assertFails(
    carolDb.collection("families").doc("fam_1").collection("items")
      .where("memberUids", "array-contains", ALICE_UID)
      .get()
  );
  const carolOwnFiltered = await assertSucceeds(
    carolDb.collection("families").doc("fam_1").collection("items")
      .where("memberUids", "array-contains", CAROL_UID)
      .get()
  );
  if (!carolOwnFiltered.empty) {
    throw new Error("Expected 0 items visible to non-member Carol");
  }
});
