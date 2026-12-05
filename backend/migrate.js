const fs = require("node:fs/promises");
const path = require("node:path");
const {database, transaction} = require("./db");
async function migrate(client) {
  await client.query("SELECT pg_advisory_xact_lock(638217)");
  await client.query("CREATE TABLE IF NOT EXISTS schema_migrations (name text PRIMARY KEY, applied_at timestamptz DEFAULT now())");
  const dir = path.join(__dirname,"migrations");
  for (const name of (await fs.readdir(dir)).filter(n => n.endsWith(".sql")).sort()) {
    if ((await client.query("SELECT 1 FROM schema_migrations WHERE name=$1",[name])).rows.length) continue;
    await client.query(await fs.readFile(path.join(dir,name),"utf8"));
    await client.query("INSERT INTO schema_migrations(name) VALUES ($1)",[name]);
  }
}
if (require.main === module) transaction(migrate).then(() => database().end()).catch(e => {
  console.error("Migration failed", e.code || e.name); process.exitCode = 1;
});
module.exports = {migrate};
