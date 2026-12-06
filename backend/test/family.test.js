const test = require("node:test");
const assert = require("node:assert/strict");
const {randomUUID} = require("node:crypto");
const {PGlite} = require("@electric-sql/pglite");
const {migrate} = require("../migrate");
const {operate} = require("../family");

test("accounts, single-use invitations, consent, trip events and removal",async t => {
  const pg = new PGlite();
  t.after(()=>pg.close());
  // pg supports a multi-statement SQL migration, PGlite uses exec for that operation.
  const migrateOnce = () => pg.transaction(tx=>migrate({query:(sql,params)=>
    sql.trimStart().startsWith("CREATE TABLE ") && !sql.includes("schema_migrations") ? tx.exec(sql) : tx.query(sql,params)}));
  await migrateOnce();
  await migrateOnce();
  const run = (uid,op,data={}) => pg.transaction(tx=>operate(tx,{uid},op,data));
  for (const [uid,role] of [["driver","normal"],["parent","parent"],["other","parent"]])
    await run(uid,"finishAccount",{mode:"register",role,name:uid});
  assert.equal((await run("driver","finishAccount",{mode:"login"})).role,"normal");
  await assert.rejects(run("driver","contactPhone",{phone:"+91"}),{status:400});
  await run("driver","contactPhone",{phone:"+919876543210",uid:"parent"});
  assert.equal((await run("parent","finishAccount",{mode:"login"})).phone,"");
  const {code} = await run("driver","createInvite");
  await assert.rejects(run("driver","createInvite"),{status:429});
  const {id} = await run("parent","redeemInvite",{code});
  await assert.rejects(run("other","redeemInvite",{code}),{status:404});
  const read = uid=>run(uid,"trip",{childId:"driver"});
  const overview = uid=>run(uid,"links",{includeTrips:true});
  await assert.rejects(overview("unregistered"),{status:404});
  assert.equal((await overview("parent")).links[0].status,"pending");
  assert.deepEqual(Object.keys((await overview("parent")).trips),[]);
  await assert.rejects(read("parent"),{status:403});
  await assert.rejects(run("parent","changeLink",{id,action:"accept"}),{status:403});
  await run("driver","changeLink",{id,action:"accept"});
  await run("parent","changeLink",{id,action:"setLimit",value:55});
  assert.equal((await run("driver","links")).links[0].speedLimit,55);
  const fix = {latitude:22,longitude:70,speed:65,limit:55,capturedAt:Date.now()};
  await run("driver","telemetry",fix);
  assert.equal((await read("parent")).telemetry.speed,65);
  const checkIn = {id:randomUUID(),capturedAt:fix.capturedAt,latitude:22,longitude:70};
  await run("driver","check_in",checkIn);
  await run("driver","check_in",checkIn);
  const dashboard = await run("parent","trip",{childId:"driver",includeCheckIns:true});
  assert.deepEqual(dashboard.events.map(e=>e.kind),["check_in"]);
  assert.deepEqual((await overview("parent")).trips.driver,dashboard);
  assert.deepEqual(Object.keys((await overview("driver")).trips),[]);
  assert.deepEqual(Object.keys((await overview("other")).trips),[]);
  assert.equal((await run("parent","links")).trips,undefined);
  await run("second","finishAccount",{mode:"register",role:"normal",name:"Second driver"});
  const secondInvite = await run("second","createInvite");
  const secondLink = await run("parent","redeemInvite",secondInvite);
  assert.deepEqual(Object.keys((await overview("parent")).trips),["driver"]);
  await run("second","changeLink",{id:secondLink.id,action:"accept"});
  const combined = await overview("parent");
  assert.deepEqual(combined.trips.second,{events:[],telemetry:null});
  assert.deepEqual(combined.trips.driver,dashboard);
  assert.equal(dashboard.telemetry.speed,65);
  assert.equal((await read("parent")).events.length,0); // Older clients only understand speed, SOS and arrival.
  await assert.rejects(run("other","trip",{childId:"driver",includeCheckIns:true}),{status:403});
  await run("parent","device",{token:"test-parent-device"});
  await run("other","device",{token:"test-unrelated-device"});
  for (const kind of ["overspeed","sos_alert","safe_arrival"]) {
    const event = {...fix,id:randomUUID(),reason:"SOS",impact:4,capturedAt:fix.capturedAt+1};
    await run("driver",kind,event);
    await run("driver",kind,event);
  }
  const endedAt = fix.capturedAt + 2000;
  assert.deepEqual((await pg.query("SELECT parent,token FROM pending_push")).rows,
    [{parent:"parent",token:"test-parent-device"}]);
  assert.ok((await overview("parent")).trips.driver.events.some(e=>e.kind==="overspeed" && e.limit===55 && e.speed===65));
  await run("driver","safe_arrival",{id:randomUUID(),capturedAt:endedAt});
  await run("driver","telemetry",fix);
  const ended = (await overview("parent")).trips.driver.telemetry;
  assert.equal(ended.active,false);
  assert.equal(ended.latitude,fix.latitude);
  assert.equal(ended.locationCapturedAt,fix.capturedAt+1);
  assert.equal((await overview("parent")).links.find(l=>l.childId==="driver").childPhone,"+919876543210");
  assert.equal((await read("parent")).events.length,4);
  await assert.rejects(read("other"),{status:403});
  await run("driver","changeLink",{id,action:"requestRemoval"});
  assert.equal((await overview("parent")).trips.driver.telemetry.active,false);
  await run("parent","changeLink",{id,action:"approveRemoval"});
  assert.deepEqual(Object.keys((await overview("parent")).trips),["second"]);
  await assert.rejects(read("parent"),{status:403});
});
