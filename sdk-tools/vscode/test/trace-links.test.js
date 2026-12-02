'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const { locations } = require('../src/trace-links');

test('trace step locations are clickable and use relative S++ paths', () => {
  const trace = `{
  "version" : 1,
  "steps" : [ {
    "location" : "petshop/receive.spp:4",
    "facts" : {
      "location" : "reply.spp:2"
    }
  }, {
    "location" : "../outside.spp:3"
  }, {
    "location" : "/absolute.spp:3"
  } ]
}`;
  const [step, ...other] = locations(trace);
  assert.deepEqual(other, []);
  assert.equal(step.file, 'petshop/receive.spp');
  assert.equal(step.sourceLine, 4);
  assert.equal(trace.split('\n')[step.index].slice(step.start, step.end), 'petshop/receive.spp:4');
  assert.deepEqual(locations(trace.replace('1,', '2,')), []);
});
