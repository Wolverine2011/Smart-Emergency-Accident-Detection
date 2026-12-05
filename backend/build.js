const {mkdirSync} = require("node:fs");
const {execFileSync} = require("node:child_process");

// Only the API functions are public. Keep backend source outside the static output.
mkdirSync("public", {recursive: true});
if (process.env.DATABASE_URL) {
  execFileSync(process.execPath, ["migrate.js"], {stdio: "inherit"});
} else {
  console.warn("DATABASE_URL is missing. The health endpoint will report unavailable until configured.");
}
