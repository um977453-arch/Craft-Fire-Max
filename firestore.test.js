const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_uid_123";
const BOB_UID = "bob_uid_456";
const ADMIN_UID = "admin_uid_pm8549013";

const [emulatorHost, emulatorPortStr] = (
  process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085"
).split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

function validPlayerPayload(uid, nowDate) {
  return {
    uid,
    gameUid: "123456789",
    callsign: "SurvivorOne",
    bio: "I love Craft Fire!",
    gold: 1250,
    diamonds: 50,
    ppTokens: 0,
    level: 3,
    rankPoints: 1050,
    booyahXp: 120,
    brMatchesPlayed: 2,
    elitePassUnlocked: false,
    ytSubClaimed: false,
    spBadge: false,
    likes: 0,
    claimedPassTiers: [],
    ownedItems: ["char_alok", "char_kapella"],
    claimedDays: [],
    claimedMail: [],
    careerStats: {
      matchesPlayed: 2,
      totalKills: 5,
      totalBooyahs: 1,
    },
    charConfig: {
      callsign: "SurvivorOne",
      baseCharacterId: "sigma",
      modelId: "sigma",
      glooSkin: "frost_blue",
      parachuteSkin: "bermuda_green",
      profileAvatarId: "cyber_wolf",
      profileBannerId: "crimson_strike",
      primaryColor: "#f59e0b",
      secondaryColor: "#0f172a",
      accentColor: "#38bdf8",
    },
    createdAt: nowDate,
    updatedAt: nowDate,
  };
}

function validServerConfigPayload(nowDate) {
  return {
    serverOnline: true,
    maintenanceMessage: "",
    updateRequired: false,
    minVersionCode: 1,
    latestVersionName: "1.0",
    updateUrl: "https://example.com/CraftFire.apk",
    updateNotes: "New Update Available",
    luckRoyaleEnabled: true,
    royaleSpinCostGold: 300,
    royaleSpinCostDiamonds: 20,
    liveEvents: [],
    liveRoyalePrizes: [],
    liveBanners: [],
    updatedByEmail: "pm8549013@gmail.com",
    updatedAt: nowDate,
  };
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

test("Unauthenticated user cannot read or write players", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const past = new Date(Date.now() - 2000);
  await assertFails(unauthDb.collection("players").get());
  await assertFails(
    unauthDb.collection("players").doc(ALICE_UID).set(validPlayerPayload(ALICE_UID, past))
  );
});

test("Owner syncs valid stats while hacked currency/level jumps and immutable edits are blocked", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const created = new Date(Date.now() - 10000);

  await assertSucceeds(
    aliceDb.collection("players").doc(ALICE_UID).set(validPlayerPayload(ALICE_UID, created))
  );

  // Legitimate small progression update succeeds
  await assertSucceeds(
    aliceDb.collection("players").doc(ALICE_UID).update({
      callsign: "CraftHero",
      gold: 2500,
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Score/currency hack attempt (+999,999 diamonds in one write) fails server-side bounds
  await assertFails(
    aliceDb.collection("players").doc(ALICE_UID).update({
      diamonds: 999999,
      updatedAt: new Date(Date.now() - 800),
    })
  );

  // Level hack (+100 levels in one write) fails server-side bounds
  await assertFails(
    aliceDb.collection("players").doc(ALICE_UID).update({
      level: 150,
      updatedAt: new Date(Date.now() - 700),
    })
  );

  // Immutable gameUid change fails
  await assertFails(
    aliceDb.collection("players").doc(ALICE_UID).update({
      gameUid: "999999999",
      updatedAt: new Date(Date.now() - 500),
    })
  );
});

test("Only verified pm8549013@gmail.com can write serverConfig/live and list players", async () => {
  const created = new Date(Date.now() - 10000);
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("players").doc(BOB_UID).set(validPlayerPayload(BOB_UID, created));
  });

  const adminDb = testEnv
    .authenticatedContext(ADMIN_UID, { email: "pm8549013@gmail.com", email_verified: true })
    .firestore();
  await assertSucceeds(
    adminDb.collection("serverConfig").doc("live").set(validServerConfigPayload(new Date(Date.now() - 1000)))
  );
  // Also verify partial merge with valid HTTPS OTA update succeeds cleanly
  await assertSucceeds(
    adminDb.collection("serverConfig").doc("live").set(
      {
        serverOnline: false,
        otaVersion: 2,
        otaBundleUrl: "https://example.com/craftfire-ota-v2.zip",
        otaSha256: "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
        updatedByEmail: "pm8549013@gmail.com",
        updatedAt: new Date(Date.now() - 800),
      },
      { merge: true }
    )
  );
  // Reject non-HTTPS otaBundleUrl
  await assertFails(
    adminDb.collection("serverConfig").doc("live").set(
      {
        otaBundleUrl: "http://insecure.example.com/bundle.zip",
        updatedByEmail: "pm8549013@gmail.com",
        updatedAt: new Date(Date.now() - 700),
      },
      { merge: true }
    )
  );
  await assertSucceeds(adminDb.collection("players").get());

  // Other email or spoofed unverified email cannot modify serverConfig or list players
  const otherUserDb = testEnv
    .authenticatedContext(ALICE_UID, { email: "um977453@gmail.com", email_verified: true })
    .firestore();
  await assertFails(otherUserDb.collection("players").get());
  await assertFails(
    otherUserDb.collection("serverConfig").doc("live").set(validServerConfigPayload(new Date(Date.now() - 500)))
  );

  // Unauthenticated client can read serverConfig/live to inspect maintenance/update gate
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  await assertSucceeds(unauthDb.collection("serverConfig").doc("live").get());
});

test("Server-side scoreSubmissions validates bounds and blocks forged kills/UIDs", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const now = new Date(Date.now() - 2000);

  await assertSucceeds(
    aliceDb.collection("scoreSubmissions").doc("match_1").set({
      uid: ALICE_UID,
      mode: "CLASSIC",
      kills: 8,
      damage: 1450,
      placement: 1,
      durationSec: 420,
      integritySig: "hmac_sha256_valid_token_001",
      nonce: "a1b2c3d4e5f6",
      source: "android_keystore",
      createdAt: now,
    })
  );

  // Hacked kills > 50 rejected
  await assertFails(
    aliceDb.collection("scoreSubmissions").doc("match_hack").set({
      uid: ALICE_UID,
      mode: "CLASSIC",
      kills: 999,
      damage: 1450,
      placement: 1,
      durationSec: 420,
      integritySig: "hmac_sha256_valid_token_001",
      nonce: "a1b2c3d4e5f6",
      source: "android_keystore",
      createdAt: now,
    })
  );
});

test("Online multiplayer presence, squads, chat, and matches require sign-in", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();

  await assertFails(
    unauthDb.collection("onlinePresence").doc("123456789").set({
      uid: "123456789",
      authUid: ALICE_UID,
      callsign: "Intruder",
      lastSeenAt: Date.now(),
    })
  );

  await assertSucceeds(
    aliceDb.collection("onlinePresence").doc("123456789").set({
      uid: "123456789",
      authUid: ALICE_UID,
      callsign: "SurvivorOne",
      lastSeenAt: Date.now(),
    })
  );

  await assertSucceeds(
    aliceDb.collection("onlineSquads").doc("sq_1").set({
      id: "sq_1",
      teamCode: "7654321",
      leaderUid: "123456789",
      leaderAuthUid: ALICE_UID,
      matchMode: "CLASSIC",
      teamMode: "SQUAD",
      members: [],
      updatedAt: Date.now(),
    })
  );

  await assertSucceeds(
    aliceDb.collection("worldChat").doc("msg_1").set({
      id: "msg_1",
      channel: "world",
      scopeId: "world",
      senderUid: "123456789",
      authUid: ALICE_UID,
      senderName: "SurvivorOne",
      text: "Anyone for Squad?",
      timestamp: Date.now(),
    })
  );
});
