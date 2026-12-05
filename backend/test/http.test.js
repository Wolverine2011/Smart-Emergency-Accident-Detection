const test = require("node:test");
const assert = require("node:assert/strict");
const family = require("../api/family");
const health = require("../api/health");
const namedFamily = require("../api/family/[route]");

test("named routes use the shared authentication boundary and bind approval and removal actions", async () => {
  for (const [route,op,action] of [
    ["invite","createInvite"], ["redeem","redeemInvite"], ["approve","changeLink","accept"],
    ["trip-update","telemetry"], ["trip-end","safe_arrival"], ["remove-access","changeLink","remove"]
  ]) {
    const req = {method:"POST",headers:{},query:{route},body:{id:"test",action:"override"}};
    const res = response();
    await namedFamily(req,res);
    assert.equal(res.code,401);
    assert.equal(req.body.op,op);
    if (action) assert.equal(req.body.data.action,action);
  }
  const res = response();
  await namedFamily({query:{route:"unsupported"}},res);
  assert.equal(res.code,404);
});

function response() {
  return {setHeader() {}, status(code) { this.code=code; return this; },
    json(body) { this.body=body; }, end() {}};
}
test("family endpoint rejects missing and invalid Firebase tokens before database access",async () => {
  process.env.FIREBASE_PROJECT_ID="demo-family";
  for (const headers of [{},{authorization:"Bearer invalid"}]) {
    const res=response();
    await family({method:"POST",headers,body:{op:"links"}},res);
    assert.equal(res.code,401);
  }
});
test("health reports unavailable when database is unconfigured",async () => {
  const original=process.env.DATABASE_URL;
  delete process.env.DATABASE_URL;
  try {
    const res=response();
    await health({method:"GET"},res);
    assert.equal(res.code,503);
    assert.deepEqual(res.body,{status:"unavailable"});
  } finally { if (original !== undefined) process.env.DATABASE_URL=original; }
});
