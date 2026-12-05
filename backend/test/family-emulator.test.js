const {test} = require("node:test");
const assert = require("node:assert/strict");
const {initializeApp, deleteApp} = require("firebase/app");
const {getAuth, connectAuthEmulator, createUserWithEmailAndPassword} = require("firebase/auth");
const {getFunctions, connectFunctionsEmulator, httpsCallable} = require("firebase/functions");
const {getFirestore, connectFirestoreEmulator, doc, setDoc, getDocFromServer, serverTimestamp} = require("firebase/firestore");

// Run under firebase emulators:exec --project demo-family. Never target a live project.
test("driver consent gates trip reads, parent controls and removal", {
  skip: !process.env.FIRESTORE_EMULATOR_HOST || !process.env.FIREBASE_AUTH_EMULATOR_HOST
}, async t => {
  async function account(role) {
    const id = require("node:crypto").randomUUID();
    const app = initializeApp({projectId: "demo-family", apiKey: "demo-key"}, id);
    t.after(() => deleteApp(app));
    const auth = getAuth(app);
    connectAuthEmulator(auth, "http://127.0.0.1:9099", {disableWarnings: true});
    const store = getFirestore(app);
    connectFirestoreEmulator(store, "127.0.0.1", 8080);
    const functions = getFunctions(app, "asia-south1");
    connectFunctionsEmulator(functions, "127.0.0.1", 5001);
    const call = async (name, data = {}) => (await httpsCallable(functions, name)(data)).data;
    const {user} = await createUserWithEmailAndPassword(auth, id + "@example.test", id);
    await call("finishAccount", {mode: "register", name: role, role});
    return {uid: user.uid, store, call};
  }
  const driver = await account("normal");
  const parent = await account("parent");
  const {code} = await driver.call("createInvite");
  const {id} = await parent.call("redeemInvite", {code});
  const familyTrip = doc(parent.store, "telemetry", driver.uid);
  const publish = active => setDoc(doc(driver.store, "telemetry", driver.uid),
    {active, receivedAt: serverTimestamp()});
  await publish(true);
  await assert.rejects(getDocFromServer(familyTrip), {code: "permission-denied"});
  await driver.call("changeLink", {id, action: "accept"});
  assert.equal((await getDocFromServer(familyTrip)).get("active"), true);
  await parent.call("changeLink", {id, action: "setLimit", value: 48});
  assert.equal((await getDocFromServer(doc(driver.store, "links", id))).get("speedLimit"), 48);
  await publish(false);
  assert.equal((await getDocFromServer(familyTrip)).get("active"), false);
  await driver.call("changeLink", {id, action: "requestRemoval"});
  await parent.call("changeLink", {id, action: "approveRemoval"});
  await assert.rejects(getDocFromServer(familyTrip), {code: "permission-denied"});
});
