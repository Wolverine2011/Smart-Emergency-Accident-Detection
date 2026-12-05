const {test} = require('node:test');
const assert = require('node:assert/strict');
const {transition, active} = require('../policy');
const base = {parentId:'parent', childId:'child', status:'active', speedLimit:60};
test('child cannot approve removal; requesting removal preserves protection', () => {
  assert.throws(() => transition(base, 'child', 'approveRemoval'));
  const pending = {...base, ...transition(base, 'child', 'requestRemoval')};
  assert.ok(active(pending));
  assert.equal(transition(pending, 'parent', 'approveRemoval').status, 'removed');
  assert.equal(transition(pending, 'parent', 'denyRemoval').status, 'active');
});
test('third parties cannot mutate links', () => {
  for (const action of ['accept','reject','requestRemoval','approveRemoval','denyRemoval','setLimit'])
    assert.throws(() => transition(base, 'stranger', action, 60));
});
test('parent cannot accept consent for the child', () => {
  const pending = {...base, status:'pending'};
  assert.throws(() => transition(pending, 'parent', 'accept'));
  assert.equal(transition(pending, 'child', 'accept').status, 'active');
});
test('only linked parent can set bounded integer speed limit', () => {
  assert.deepEqual(transition(base, 'parent', 'setLimit', 50), {speedLimit:50});
  for (const value of [0,29,141,NaN,60.5,'60']) assert.throws(() => transition(base,'parent','setLimit',value));
  assert.throws(() => transition(base,'child','setLimit',80));
  assert.throws(() => transition({...base,status:'removed'},'parent','setLimit',80));
});
