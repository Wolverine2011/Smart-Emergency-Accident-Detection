const {getApps,initializeApp,cert} = require("firebase-admin/app");
const {getAuth} = require("firebase-admin/auth");
const {getMessaging} = require("firebase-admin/messaging");
const {database,transaction} = require("../db");
const {operate,FamilyError} = require("../family");

function firebase() {
  if (getApps().length) return getApps()[0];
  // Match the Firebase Auth issuer used by the Android app unless an environment overrides it.
  const projectId = process.env.FIREBASE_PROJECT_ID || "smartaccidentdetectionapp";
  const options = {projectId};
  if (process.env.FIREBASE_SERVICE_ACCOUNT_JSON) {
    options.credential = cert(JSON.parse(process.env.FIREBASE_SERVICE_ACCOUNT_JSON));
  }
  return initializeApp(options);
}

async function notifyParents(uid, event) {
  const retry = await transaction(async client => {
    const args = [uid,event.id];
    const {rows} = await client.query(`SELECT p.token,p.parent,e.captured_at FROM pending_push p
      JOIN events e ON e.driver=p.driver AND e.id=p.event_id
      JOIN devices d ON d.owner_uid=p.parent AND d.token=p.token
      JOIN links l ON l.parent=p.parent AND l.driver=p.driver AND l.status IN ('active','removal_requested')
      WHERE p.driver=$1 AND p.event_id=$2 AND e.captured_at > extract(epoch FROM now())*1000-300000
      LIMIT 500 FOR UPDATE OF p`,args);
    if (!rows.length) {
      await client.query("DELETE FROM pending_push WHERE driver=$1 AND event_id=$2",args);
      return false;
    }
    const result = await getMessaging(firebase()).sendEach(rows.map(({token,parent,captured_at}) => ({
      token, data:{parentId:parent,childId:uid,eventId:event.id,capturedAt:String(captured_at),
        body:"Family speed alert. Open Family to view the latest trip."}, android:{priority:"high",ttl:300000}
    })));
    const done = rows.filter((_,i) => result.responses[i].success ||
      result.responses[i].error?.code === "messaging/registration-token-not-registered");
    await client.query("DELETE FROM pending_push WHERE driver=$1 AND event_id=$2 AND token=ANY($3::text[])",
      [...args,done.map(r=>r.token)]);
    return done.length < rows.length || rows.length === 500;
  });
  if (retry) throw new FamilyError(503,"Speed alert saved; retry notification delivery");

}

module.exports = async (req,res) => {
  res.setHeader("Cache-Control","private, no-store");
  if (req.method !== "POST") return res.status(405).end();
  const token = /^Bearer (\S+)$/i.exec(req.headers.authorization || "")?.[1];
  if (!token) return res.status(401).json({error:"Sign in first"});
  try {
    const auth = getAuth(firebase());
    let user;
    try { user = await auth.verifyIdToken(token); }
    catch { throw new FamilyError(401,"Invalid or expired Firebase token"); }
    if (user.firebase?.sign_in_provider === "anonymous") throw new FamilyError(403,"Sign in with your account");
    const {op,data={}} = req.body || {};
    if (!data || typeof data !== "object" || Array.isArray(data)) throw new FamilyError(400,"Expected an object");
    const result = op === "links" ? await operate(database(),user,op,data)
      : await transaction(client => operate(client,user,op,data));
    if (op === "overspeed") await notifyParents(user.uid,data);
    return res.status(200).json(result);
  } catch (err) {
    if (err instanceof FamilyError) return res.status(err.status).json({error:err.message});
    console.error("Family service failure",err.code || err.name);
    return res.status(503).json({error:"Family service temporarily unavailable"});
  }
};
