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
const CHARLIE_UID = "charlie_789";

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

test("Unauthenticated user: cannot read or write any collection", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).get());
  await assertFails(unauthDb.collection("families").get());
  await assertFails(unauthDb.collection("family_invites").doc("ABC123").get());
  await assertFails(
    unauthDb.collection("families").doc("fam_1").collection("items").get()
  );
});

test("UserProfile: strict owner isolation and partial update", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const now = new Date(Date.now() - 2000);

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).set({
      userId: ALICE_UID,
      displayName: "Alice Rossi",
      email: "alice@example.com",
      createdAt: now,
      updatedAt: now,
    })
  );

  // Bob cannot read or overwrite Alice's PII profile
  await assertFails(bobDb.collection("users").doc(ALICE_UID).get());
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).update({ displayName: "Hacked" })
  );

  // Alice can update activeFamilyId without touching createdAt
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).update({
      activeFamilyId: "fam_1",
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Reject immutable createdAt tamper
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).update({
      createdAt: new Date(Date.now() - 100),
      updatedAt: new Date(Date.now() - 100),
    })
  );
});

test("Family creation, invite code lookup, join flow, and shopping items parity", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const charlieDb = testEnv.authenticatedContext(CHARLIE_UID).firestore();
  const created = new Date(Date.now() - 5000);

  // 1. Alice creates family + invite + member in batch
  const batch = aliceDb.batch();
  const famRef = aliceDb.collection("families").doc("fam_1");
  batch.set(famRef, {
    name: "Famiglia Rossi",
    inviteCode: "FAM123",
    ownerId: ALICE_UID,
    memberUids: [ALICE_UID],
    createdAt: created,
    updatedAt: created,
  });
  batch.set(aliceDb.collection("family_invites").doc("FAM123"), {
    familyId: "fam_1",
    familyName: "Famiglia Rossi",
    ownerId: ALICE_UID,
    createdAt: created,
  });
  batch.set(famRef.collection("members").doc(ALICE_UID), {
    userId: ALICE_UID,
    familyId: "fam_1",
    displayName: "Alice",
    role: "OWNER",
    memberUids: [ALICE_UID],
    createdAt: created,
    updatedAt: created,
  });
  await assertSucceeds(batch.commit());

  // Invite list scraping is blocked
  await assertFails(bobDb.collection("family_invites").get());

  // Bob can look up exact invite code
  await assertSucceeds(bobDb.collection("family_invites").doc("FAM123").get());

  // 2. Alice adds a shopping item (no @DocumentId `id` field, optional note omitted)
  await assertSucceeds(
    famRef.collection("items").doc("item_1").set({
      familyId: "fam_1",
      name: "Latte Intero",
      quantity: 2,
      unit: "L",
      category: "Latticini",
      checked: false,
      addedByUid: ALICE_UID,
      addedByName: "Alice",
      memberUids: [ALICE_UID],
      createdAt: created,
      updatedAt: created,
    })
  );

  // Reject payload containing `id` field
  await assertFails(
    famRef.collection("items").doc("item_bad").set({
      id: "item_bad",
      familyId: "fam_1",
      name: "Pane",
      quantity: 1,
      unit: "pz",
      category: "Panetteria",
      checked: false,
      addedByUid: ALICE_UID,
      addedByName: "Alice",
      memberUids: [ALICE_UID],
      createdAt: created,
      updatedAt: created,
    })
  );

  // 3. Bob joins fam_1 via invite code in atomic batch
  const joinBatch = bobDb.batch();
  const bobFamRef = bobDb.collection("families").doc("fam_1");
  joinBatch.update(bobFamRef, {
    memberUids: [ALICE_UID, BOB_UID],
    updatedAt: new Date(Date.now() - 1000),
  });
  joinBatch.set(bobFamRef.collection("members").doc(BOB_UID), {
    userId: BOB_UID,
    familyId: "fam_1",
    displayName: "Bob",
    role: "MEMBER",
    memberUids: [ALICE_UID, BOB_UID],
    createdAt: new Date(Date.now() - 1000),
    updatedAt: new Date(Date.now() - 1000),
  });
  await assertSucceeds(joinBatch.commit());

  // Charlie (non-member) cannot read family, item doc, or query Alice's items
  await assertFails(charlieDb.collection("families").doc("fam_1").get());
  await assertFails(
    charlieDb
      .collection("families")
      .doc("fam_1")
      .collection("items")
      .doc("item_1")
      .get()
  );
  await assertFails(
    charlieDb
      .collection("families")
      .doc("fam_1")
      .collection("items")
      .where("memberUids", "array-contains", ALICE_UID)
      .get()
  );

  // Alice syncs memberUids onto existing item_1
  await assertSucceeds(
    famRef.collection("items").doc("item_1").update({
      memberUids: [ALICE_UID, BOB_UID],
      updatedAt: new Date(Date.now() - 800),
    })
  );

  // Bob can now list items with aligned query and check off item_1
  await assertSucceeds(
    bobFamRef
      .collection("items")
      .where("memberUids", "array-contains", BOB_UID)
      .get()
  );
  // Unfiltered list query without memberUids must fail
  await assertFails(bobFamRef.collection("items").get());

  await assertSucceeds(
    bobFamRef.collection("items").doc("item_1").update({
      checked: true,
      checkedByUid: BOB_UID,
      checkedByName: "Bob",
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Activity feed write by Bob succeeds
  await assertSucceeds(
    bobFamRef.collection("activity").doc("act_1").set({
      familyId: "fam_1",
      itemId: "item_1",
      itemName: "Latte Intero",
      action: "CHECKED",
      actorUid: BOB_UID,
      actorName: "Bob",
      memberUids: [ALICE_UID, BOB_UID],
      createdAt: new Date(Date.now() - 400),
    })
  );

  // Shadow update with ghost field must fail
  await assertFails(
    bobFamRef.collection("items").doc("item_1").update({
      checked: false,
      checkedByUid: BOB_UID,
      checkedByName: "Bob",
      ghostAdmin: true,
      updatedAt: new Date(Date.now() - 300),
    })
  );
});
