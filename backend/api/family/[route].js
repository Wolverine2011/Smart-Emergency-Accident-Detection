const family = require("../family");

// All named endpoints share the Firebase verification and Neon transaction
// boundary of /api/family. A URL with a fixed action cannot be repurposed
// by passing a different action or operation in the request body.
const routes = new Map([
  ["contact-phone", ["contactPhone"]], ["account", ["finishAccount"]],
  ["invite", ["createInvite"]],
  ["redeem", ["redeemInvite"]],
  ["approve", ["changeLink", "accept"]],
  ["remove-access", ["changeLink", "remove"]],
  ["change-link", ["changeLink"]],
  ["links", ["links"]],
  ["trip", ["trip"]],
  ["trip-update", ["telemetry"]],
  ["check-in", ["check_in"]],
  ["trip-end", ["safe_arrival"]],
  ["sos", ["sos_alert"]],
  ["overspeed", ["overspeed"]],
  ["device", ["device"]]
]);

module.exports = (req, res) => {
  const route = routes.get(req.query.route);
  if (!route) return res.status(404).json({error: "Unknown family endpoint"});
  const data = req.body ?? {};
  if (typeof data !== "object" || Array.isArray(data))
    return res.status(400).json({error: "Expected a JSON object"});
  const [op, action] = route;
  req.body = {op, data: action ? {...data, action} : data};
  return family(req, res);
};
