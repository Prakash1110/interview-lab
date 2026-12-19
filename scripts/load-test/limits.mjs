import assert from 'node:assert/strict';
import { readFile, unlink, writeFile } from 'node:fs/promises';
import { setTimeout as pause } from 'node:timers/promises';

const port = Number(process.argv[2]);
assert(Number.isInteger(port) && port > 1024 && port <= 65535 && port !== 8081);
const users = (await readFile('sessions.ready','utf8')).trim().split(/\r?\n/).map(line => ({
  token: line.split(',')[0],
}));
await unlink('sessions.ready');
assert.equal(users.length, 2);
const setup = {
  role:'Backend developer', focus:'TECHNICAL', questionCount:3,
  resume:'Built REST services using Spring Boot and tested PostgreSQL transactions.',
  jobDescription:'Develop Java backend services and implement transaction safety for concurrent clients.',
};

async function call(user, path, payload, allowed = [200]) {
  const res = await fetch('http://127.0.0.1:' + port + '/api' + path, {
    method: payload ? 'POST' : 'GET', redirect:'error', signal: AbortSignal.timeout(15000),
    headers:{Authorization:'Bearer ' + user.token, 'X-Interview-Lab':'1', 'Content-Type':'application/json'},
    body:payload && JSON.stringify(payload),
  });
  const body = await res.json();
  assert(allowed.includes(res.status), 'Unexpected HTTP ' + res.status + ' at ' + path);
  if (res.status === 429 || res.status === 503) {
    const delay = Number(res.headers.get('Retry-After'));
    assert(Number.isInteger(delay) && delay > 0 && delay <= 60, 'Expected Retry-After');
    assert.match(body.detail, /Try again in/);
    return {retrySeconds:delay};
  }
  return body;
}

await Promise.all(users.map(u => call(u, '/dashboard')));
const batch = await Promise.all(users.map(u => call(u, '/interviews', setup, [201,503])));
assert.equal(batch.filter(x => x.id).length, 1);
const rejected = batch.findIndex(x => x.retrySeconds);
assert.notEqual(rejected, -1);
const bulkheadRetry = batch[rejected].retrySeconds;
console.log('One live request admitted. The other returned 503 with retry delay',bulkheadRetry);
await pause(bulkheadRetry * 1000);
batch[rejected] = await call(users[rejected], '/interviews', setup, [201]);
for (const [index, user] of users.entries()) {
  let interview = batch[index];
  user.path = '/interviews/' + interview.id;
  for (let i = 0; i < 5; i++) {
    interview = await call(user, user.path + '/answers', {
      turnId:interview.turns.at(-1).id, text:'I checked the affected row count and ran concurrent tests. Step ' + i,
    });
  }
  user.final = {turnId:interview.turns.at(-1).id, text:'I verified the transaction with an integration test.'};
}
await Promise.all(users.map(u => call(u, u.path + '/answers', u.final, [202])));
const start = Date.now();
let rateRetry;
while (Date.now() - start < 90000) {
  await pause(500);
  const states = await Promise.all(users.map(u => call(u, u.path + '/evaluation')));
  const done = states.filter(s => s.evaluation === 'COMPLETED').length;
  assert(!states.some(s => s.evaluation === 'FAILED'));
  if (done === 2) break;
  if (done === 1 && !rateRetry) {
    // Two plans + six follow-ups + one score used all nine requests. The other score must survive.
    const refusal = await call(users[0], '/interviews', setup, [429]);
    rateRetry = refusal.retrySeconds;
    console.log('Shared quota returned 429. Waiting for the new window, retry delay',rateRetry);
  }
}
assert(rateRetry, 'Did not observe the rate limit');
for (const user of users) {
  const saved = await call(user, user.path);
  assert.equal(saved.turns.length,6);
  assert.equal(saved.turns.at(-1).answer,user.final.text);
  assert.equal(saved.feedback?.overallScore,8);
}
const calls = (await readFile('timing.csv','utf8')).trim().split('\n').map(line => line.split(','));
assert.equal(calls.length,10);
const peak = Math.max(...calls.map(row => Number(row[4])));
assert.equal(peak,1);
const report = {bulkheadStatus:503, bulkheadRetry, rateStatus:429, rateRetry, simulatedCalls:calls.length,
  peakFeedbackInFlight:peak, bothScoredAfterMs:Date.now()-start};
await writeFile('sample.json', JSON.stringify(report), {flag:'wx'});
console.log('Both scores recovered. No extra calls reached the simulated provider.');
