const {randomBytes,createHash} = require("node:crypto");
const {transition} = require("./policy");
class FamilyError extends Error {
  constructor(status,message) { super(message); this.status = status; }
}
function requireValue(ok, status, message) { if (!ok) throw new FamilyError(status,message); }
const hash = code => createHash("sha256").update(code).digest("hex");
const uuid = value => typeof value === "string" && /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i.test(value);
const range = (x,min,max) => Number.isFinite(x) && x >= min && x <= max;
// Both trip readers use the same indexed, bounded history for each approved driver.
const tripFields = includeCheckIns => `
  (SELECT payload FROM telemetry WHERE driver=l.driver) AS telemetry,
  (SELECT coalesce(jsonb_agg(payload ORDER BY captured_at DESC,id DESC),'[]') FROM
    (SELECT payload,captured_at,id FROM events WHERE driver=l.driver ${includeCheckIns ? "" : "AND payload->>'kind' <> 'check_in'"}
     ORDER BY captured_at DESC,id DESC LIMIT 10) recent) AS events`;

async function readLinks(db, uid, includeTrips) {
  const tripColumn = includeTrips ? `, CASE WHEN me.role='parent' AND l.parent=me.uid
    AND l.status IN ('active','removal_requested') THEN
    (SELECT to_jsonb(trip) FROM (SELECT ${tripFields(true)}) trip) END AS trip` : "";
  const {rows} = await db.query(`SELECT l.id,l.parent AS "parentId",l.driver AS "childId",p.name AS "parentName",
    p.phone AS "parentPhone",d.name AS "childName",d.phone AS "childPhone",l.status,l.speed_limit AS "speedLimit",
    1 AS "consentVersion" ${tripColumn}
    FROM accounts me LEFT JOIN links l ON (l.parent=me.uid OR l.driver=me.uid) AND l.status<>'removed'
    LEFT JOIN accounts p ON p.uid=l.parent LEFT JOIN accounts d ON d.uid=l.driver
    WHERE me.uid=$1 ORDER BY l.id`,[uid]);
  requireValue(rows.length,404,"Register your account first.");
  const result = {links:[]};
  if (includeTrips) result.trips = Object.create(null);
  for (const {trip,...link} of rows) {
    if (!link.id) continue;
    result.links.push(link);
    if (trip) result.trips[link.childId] = trip;
  }
  return result;
}
async function operate(db, user, op, body) {
  const uid = user.uid;
  const rows = async (sql,params) => (await db.query(sql,params)).rows;
  if (op === "finishAccount") {
    requireValue(["login","register"].includes(body.mode),400,"Choose login or registration");
    if (body.mode === "register") {
      requireValue(typeof body.name === "string" && body.name.trim() && body.name.length <= 60 &&
        ["normal","parent"].includes(body.role),400,"Enter a name and account type");
      const phone = user.phone_number || body.phone || "";
      requireValue(typeof phone === "string" && phone.length <= 32,400,"Invalid contact number");
      await rows("INSERT INTO accounts(uid,name,role,phone,email) VALUES ($1,$2,$3,$4,$5) ON CONFLICT(uid) DO NOTHING",
        [uid,body.name.trim(),body.role,phone,user.email || ""]);
    }
    const [me] = await rows("SELECT uid,name,role,email,phone FROM accounts WHERE uid=$1",[uid]);
    requireValue(me,404,"Account not found. Register first.");
    return me;
  }
  if (op === "links") return readLinks(db,uid,body.includeTrips === true);
  const [me] = await rows("SELECT role FROM accounts WHERE uid=$1",[uid]);
  requireValue(me,404,"Register your account first.");
  if (op === "createInvite") {
    requireValue(me.role === "normal",403,"Only a driver can invite a parent");
    const allowed = await rows("UPDATE accounts SET last_invite_at=now() WHERE uid=$1 AND (last_invite_at IS NULL OR last_invite_at <= now()-interval '1 minute') RETURNING uid",[uid]);
    requireValue(allowed.length,429,"Wait one minute before requesting another code");
    const code = randomBytes(8).toString("hex").toUpperCase();
    await rows("INSERT INTO invites VALUES ($1,$2,now()+interval '10 minutes')",[hash(code),uid]);
    return {code};
  }
  if (op === "redeemInvite") {
    requireValue(me.role === "parent",403,"Sign in as a parent");
    const code = String(body.code || "").replace(/[\s-]/g,"").toUpperCase();
    requireValue(/^[0-9A-F]{16}$/.test(code),400,"Invalid invitation code");
    const [invite] = await rows("DELETE FROM invites WHERE digest=$1 AND expires_at>now() RETURNING driver",[hash(code)]);
    requireValue(invite,404,"Invitation expired or already used");
    const [link] = await rows(`INSERT INTO links(parent,driver,status) VALUES ($1,$2,'pending')
      ON CONFLICT(parent,driver) DO UPDATE SET status='pending',speed_limit=60 WHERE links.status='removed' RETURNING id`,[uid,invite.driver]);
    requireValue(link,409,"A family link already exists");
    return link;
  }
  if (op === "changeLink") {
    requireValue(uuid(body.id),400,"Invalid link");
    const [link] = await rows('SELECT parent AS "parentId",driver AS "childId",status FROM links WHERE id=$1 AND (parent=$2 OR driver=$2) FOR UPDATE',[body.id,uid]);
    requireValue(link,404,"Family link unavailable");
    let update;
    try { update = transition(link,uid,body.action,body.value); }
    catch (e) { throw new FamilyError(403,e.message); }
    await rows("UPDATE links SET status=coalesce($2,status),speed_limit=coalesce($3,speed_limit) WHERE id=$1",[body.id,update.status,update.speedLimit]);
    return {ok:true};
  }
  if (op === "trip") {
    const [trip] = await rows(`SELECT ${tripFields(body.includeCheckIns === true)}
      FROM links l WHERE parent=$1 AND driver=$2 AND status IN ('active','removal_requested')`,[uid,body.childId]);
    requireValue(trip,403,"Trip sharing unavailable");
    return trip;
  }
  if (op === "device") {
    requireValue(typeof body.token === "string" && body.token.length > 0 && body.token.length <= 4096,400,"Invalid device token");
    await rows("INSERT INTO devices VALUES ($1,$2) ON CONFLICT(token) DO UPDATE SET owner_uid=excluded.owner_uid",[body.token,uid]);
    return {ok:true};
  }
  requireValue(["telemetry","safe_arrival","sos_alert","overspeed","check_in"].includes(op),404,"Unknown operation");
  const {capturedAt,latitude,longitude,speed,limit,impact,reason} = body;
  requireValue(Number.isSafeInteger(capturedAt) && range(capturedAt,1,Date.now()+300000),400,"Invalid sample time");
  if (op !== "safe_arrival") requireValue(range(latitude,-90,90) && range(longitude,-180,180),400,"Invalid coordinates");
  if (op === "telemetry" || op === "overspeed") {
    requireValue((speed == null && op === "telemetry") || range(speed,0,500),400,"Invalid speed");
    requireValue(Number.isInteger(limit) && range(limit,30,140),400,"Invalid speed limit");
  }
  if (op === "sos_alert") requireValue(range(impact,0,1000) && typeof reason === "string" && reason.length <= 120,400,"Invalid SOS details");
  const payload = {kind:op,capturedAt,latitude,longitude,speed,limit,impact,reason,
    active:op !== "safe_arrival", emergency:op === "sos_alert"};
  if (op !== "telemetry") {
    requireValue(uuid(body.id),400,"Event ID required");
    const inserted = await rows("INSERT INTO events VALUES ($1,$2,$3,$4) ON CONFLICT DO NOTHING RETURNING id",[uid,body.id,capturedAt,payload]);
    if (!inserted.length) return {ok:true,duplicate:true};
  }
  if (op === "overspeed") {
    await rows(`INSERT INTO pending_push(driver,event_id,parent,token)
      SELECT $1,$2,l.parent,d.token FROM links l JOIN devices d ON d.owner_uid=l.parent
      WHERE l.driver=$1 AND l.status IN ('active','removal_requested')`,[uid,body.id]);
  }
  if (op !== "overspeed" && op !== "check_in") await rows(`INSERT INTO telemetry VALUES ($1,$2,$3) ON CONFLICT(driver) DO UPDATE
    SET captured_at=excluded.captured_at,payload=excluded.payload WHERE telemetry.captured_at <= excluded.captured_at`,[uid,capturedAt,payload]);
  return {ok:true};
}
module.exports = {operate,FamilyError};
