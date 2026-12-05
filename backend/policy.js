"use strict";
const active = link => ["active", "removal_requested"].includes(link.status);
function transition(link, uid, action, value) {
  const parent = uid === link.parentId;
  const child = uid === link.childId;
  if (!parent && !child) throw new Error("Not a member of this family link");
  if (action === "accept" && child && link.status === "pending") return {status: "active"};
  if (action === "reject" && child && link.status === "pending") return {status: "removed"};
  if (action === "requestRemoval" && child && active(link)) return {status: "removal_requested"};
  if (action === "remove" && parent && active(link)) return {status: "removed"};
  if (action === "approveRemoval" && parent && link.status === "removal_requested") return {status: "removed"};
  if (action === "denyRemoval" && parent && link.status === "removal_requested") return {status: "active"};
  if (action === "setLimit" && parent && active(link) && Number.isInteger(value) && value >= 30 && value <= 140)
    return {speedLimit: value};
  throw new Error("This action is not allowed for this account or link state");
}
module.exports = {active, transition};
