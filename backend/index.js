"use strict";
const {initializeApp} = require("firebase-admin/app");
const {getFirestore, FieldValue, Timestamp} = require("firebase-admin/firestore");
const {getMessaging} = require("firebase-admin/messaging");
const {onCall, HttpsError} = require("firebase-functions/v2/https");
const {onDocumentCreated} = require("firebase-functions/v2/firestore");
const {randomBytes, createHash} = require("node:crypto");
const {active, transition} = require("./policy");
initializeApp();
const db = getFirestore();
const options = {region: "asia-south1", maxInstances: 5};
function identity(req) {
  if (!req.auth?.uid || req.auth.token.firebase?.sign_in_provider === "anonymous") throw new HttpsError("unauthenticated", "Please sign in first");
  const phone = req.auth.token.phone_number || req.data?.phone || "";
  const email = req.auth.token.email || req.data?.email || "";
  return {uid: req.auth.uid, phone, email};
}
const hash = value => createHash("sha256").update(value).digest("hex");
async function profile(uid) {
  const doc = await db.doc(`users/${uid}`).get();
  if (!doc.exists) throw new HttpsError("failed-precondition", "Finish account registration first");
  return doc.data();
}
exports.finishAccount = onCall(options, async req => {
  const {uid, phone, email} = identity(req);
  const {mode, name, role} = req.data || {};
  if (!["login", "register"].includes(mode)) throw new HttpsError("invalid-argument", "Choose login or registration");
  return db.runTransaction(async tx => {
    const ref = db.doc(`users/${uid}`);
    const existing = await tx.get(ref);
    if (mode === "register" && existing.exists) return existing.data();
    if (mode === "login" && !existing.exists) throw new HttpsError("not-found", "Account not found. Please register first.");
    if (existing.exists) return existing.data();
    if (!["normal", "parent"].includes(role) || typeof name !== "string" || !name.trim() || name.length > 60)
      throw new HttpsError("invalid-argument", "Enter your name and account type");
    const data = {uid, name: name.trim(), role, createdAt: FieldValue.serverTimestamp()};
    if (phone) data.phone = phone;
    if (email) data.email = email;
    tx.set(ref, data, {merge: true});
    if (phone) {
      const number = db.doc(`phoneOwners/${hash(phone)}`);
      tx.set(number, {uid});
    }
    return {uid, phone, email, name: data.name, role};
  });
});
exports.createInvite = onCall(options, async req => {
  const {uid} = identity(req);
  const me = await profile(uid);
  if (me.role !== "normal") throw new HttpsError("permission-denied", "Create the invitation on the normal-user phone");
  const code = randomBytes(8).toString("hex").toUpperCase();
  await db.runTransaction(async tx => {
    const ref = db.doc(`inviteRate/${uid}`);
    const last = await tx.get(ref);
    if (last.exists && Date.now() - last.data().at.toMillis() < 60000) throw new HttpsError("resource-exhausted", "Wait one minute before making a new invitation");
    tx.set(ref, {at: Timestamp.now()});
    tx.create(db.doc(`invites/${hash(code)}`), {childId: uid, expiresAt: Timestamp.fromMillis(Date.now() + 600000)});
  });
  return {code};
});
exports.redeemInvite = onCall(options, async req => {
  const {uid} = identity(req);
  const me = await profile(uid);
  if (me.role !== "parent") throw new HttpsError("permission-denied", "Use a family account to link a normal user");
  const code = String(req.data?.code || "").replace(/\s/g, "").toUpperCase();
  if (!/^[A-F0-9]{16}$/.test(code)) throw new HttpsError("invalid-argument", "Enter the complete invitation code");
  return db.runTransaction(async tx => {
    const ref = db.doc(`invites/${hash(code)}`);
    const invite = await tx.get(ref);
    if (!invite.exists || invite.data().expiresAt.toMillis() < Date.now()) throw new HttpsError("not-found", "Invitation expired or already used");
    const childId = invite.data().childId;
    if (childId === uid) throw new HttpsError("invalid-argument", "Cannot link yourself");
    const child = await tx.get(db.doc(`users/${childId}`));
    const linkRef = db.doc(`links/${uid}_${childId}`);
    const existing = await tx.get(linkRef);
    if (existing.exists && existing.data().consentVersion === 1 && existing.data().status !== "removed") throw new HttpsError("already-exists", "A family link already exists");
    tx.set(linkRef, {parentId: uid, childId, parentName: me.name || "Parent", parentPhone: me.phone || "", consentVersion: 1,
      childName: child.data().name || "Driver", childPhone: child.data().phone || "", status: "pending", speedLimit: 60,
      updatedAt: FieldValue.serverTimestamp()});
    tx.delete(ref);
    return {id: linkRef.id};
  });
});
exports.changeLink = onCall(options, async req => {
  const {uid} = identity(req);
  const {id, action, value} = req.data || {};
  if (typeof id !== "string" || !/^[A-Za-z0-9_-]{1,260}$/.test(id)) throw new HttpsError("invalid-argument", "Invalid link");
  await db.runTransaction(async tx => {
    const ref = db.doc(`links/${id}`);
    const doc = await tx.get(ref);
    if (!doc.exists) throw new HttpsError("not-found", "Family link not found");
    if (doc.data().consentVersion !== 1) throw new HttpsError("failed-precondition", "Reconnect using a new invitation");
    let update;
    try { update = transition(doc.data(), uid, action, value); }
    catch (error) { throw new HttpsError("permission-denied", error.message); }
    tx.update(ref, {...update, updatedAt: FieldValue.serverTimestamp()});
  });
  return {ok: true};
});
// Clients can only create their own validated events. Recipient selection remains server-side.
exports.notifyOverspeed = onDocumentCreated({...options, document: "users/{uid}/events/{eventId}", retry: true}, async event => {
  const data = event.data.data();
  if (data.kind !== "overspeed") return;
  const links = await db.collection("links").where("childId", "==", event.params.uid).get();
  for (const doc of links.docs) {
    const link = doc.data();
    if (!active(link) || link.consentVersion !== 1 || doc.id !== `${link.parentId}_${link.childId}`) continue;
    const receipt = db.doc(`notificationReceipts/${event.params.eventId}_${link.parentId}`);
    if ((await receipt.get()).exists) continue;
    const tokens = await db.collection(`users/${link.parentId}/devices`).get();
    const valid = tokens.docs.filter(d => typeof d.data().token === "string");
    let retry = false;
    for (let offset = 0; offset < valid.length; offset += 500) {
      const chunk = valid.slice(offset, offset + 500);
      const result = await getMessaging().sendEachForMulticast({tokens: chunk.map(d => d.data().token),
        data: {eventId: event.params.eventId, title: "Family speed alert", parentId: link.parentId, childId: event.params.uid,
          body: `${link.childName} exceeded the ${data.limit} km/h limit. Open Family to review the latest trip.`,
          capturedAt: String(data.capturedAt)},
        android: {priority: "high", ttl: 300000}});
      for (let i = 0; i < result.responses.length; i++) {
        const response = result.responses[i];
        if (!response.success) {
          if (["messaging/registration-token-not-registered", "messaging/invalid-registration-token"].includes(response.error?.code)) await chunk[i].ref.delete();
          else retry = true;
        }
      }
    }
    if (retry) throw new Error("Temporary push delivery failure; retry requested");
    await receipt.set({at: FieldValue.serverTimestamp()});
  }
});
