const {Pool} = require("pg");
let pool;
function database() {
  if (!process.env.DATABASE_URL) throw Error("Database configuration missing");
  return pool ||= new Pool({connectionString:process.env.DATABASE_URL, max:3, connectionTimeoutMillis:8000,
    idleTimeoutMillis:10000, allowExitOnIdle:true});
}
async function transaction(work) {
  const client = await database().connect();
  try {
    await client.query("BEGIN");
    const result = await work(client);
    await client.query("COMMIT");
    return result;
  } catch (err) {
    await client.query("ROLLBACK");
    throw err;
  } finally { client.release(); }
}
module.exports = {database, transaction};
