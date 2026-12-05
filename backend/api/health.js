const {database} = require("../db");
module.exports = async (req,res) => {
  res.setHeader("Cache-Control","no-store");
  if (req.method !== "GET") return res.status(405).end();
  try {
    const result = await database().query("SELECT 1 FROM schema_migrations WHERE name='002_push_receipts.sql'");
    if (result.rowCount !== 1) throw Error("Schema unavailable");
    return res.status(200).json({status:"ok"});
  } catch { return res.status(503).json({status:"unavailable"}); }
};
