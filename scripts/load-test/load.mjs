// Only run via Run.ps1. Its port belongs to an isolated, local Demo instance.
import { randomUUID } from 'node:crypto';
import { writeFile } from 'node:fs/promises';
import { setTimeout as pause } from 'node:timers/promises';
import assert from 'node:assert/strict';

const port = Number(process.argv[2]);
assert(Number.isInteger(port) && port > 1024 && port <= 65535 && port !== 8081);
const api = 'http://127.0.0.1:' + port + '/api';
const now = () => performance.now();
const round = value => Math.round(value * 100) / 100;
function latency(samples) {
  const values = samples.slice().sort((a,b) => a-b);
  const pct = n => round(values[Math.ceil(values.length*n/100)-1]);
  return { count: values.length, p50: pct(50), p95: pct(95), p99: pct(99), max: pct(100) };
}
const report = { started: new Date().toISOString(), node: process.version, reads: [],
  requests: 0, unexpectedHttpOrNetworkErrors: 0, statuses: {}, scorePollMs: 250 };
async function call(user, path, payload = null, expected = [200], samples) {
  const headers = {'X-Interview-Lab':'1'};
  if (user) headers.authorization = 'Bearer ' + user.token;
  if (payload) headers['Content-Type'] = 'application/json';
  const start = now();
  report.requests++;
  try {
    const res = await fetch(api + path, { method: payload ? 'POST' : 'GET', headers,
      redirect: 'error', body: payload ? JSON.stringify(payload) : undefined, signal: AbortSignal.timeout(10000) });
    const result = await res.json();
    report.statuses[res.status] = (report.statuses[res.status] ?? 0) + 1;
    if (!expected.includes(res.status)) throw Error('HTTP ' + res.status + ' at ' + path);
    samples?.push(now() - start);
    return result;
  } catch (error) {
    report.unexpectedHttpOrNetworkErrors++;
    throw error;
  }
}
const status = await call(null,'/status');
assert.equal(status.mode, 'DEMO');
assert.equal(status.aiStorage,'LOCAL');
assert.equal(status.evaluationTransport,'DATABASE');
const users = [];
for (let group=0; group<5; group++) {
  const accounts = await Promise.all(Array.from({length:4}, async () => {
    const data = await call(null,'/auth/register',
      { email:randomUUID()+'@example.test', password:randomUUID(), name:'Load test' },[201]);
    assert(data.accessToken);
    return { token:data.accessToken, ids:[] };
  }));
  users.push(...accounts);
}
console.log('Registered 20 isolated users. No registrations counted in traffic measurements.');
const setup = {role:'Backend developer', focus:'TECHNICAL', questionCount:3,
  resume:'Built Java endpoints with Spring Boot and PostgreSQL and tested concurrent writes with JUnit.',
  jobDescription:'Build transactional REST APIs with Spring Boot and PostgreSQL. Test duplicate requests and handle concurrent inventory reservations.'};
const answer = i => 'I implemented a conditional database update, verified the affected row count and tested 10 concurrent requests. Step ' + i;
async function submit(user, samples, race = false) {
  let session = await call(user, '/interviews', setup, [201], samples);
  const id = session.id;
  const path = '/interviews/' + id;
  assert.equal(session.mode,'DEMO');
  user.ids.push(id);
  const submitted = [];
  for (let i=0; i<6; i++) {
    assert.equal(session.turns.length,i+1);
    const turn = session.turns[i];
    assert.equal(turn.number, 1+Math.floor(i/2));
    assert.equal(turn.followUp, Boolean(i%2));
    const body = {turnId:turn.id, text:answer(i)};
    submitted.push(turn.id);
    const copies = race && (i===0 || i===5) ? 20 : 1;
    const codes = copies > 1 ? [200,202] : i===5 ? [202] : [200];
    const replies = await Promise.all(Array.from({length:copies}, () =>
      call(user, path+'/answers', body, codes, samples)));
    session = replies[0];
    if (copies>1 && i===0) {
      session = await call(user,path);
      assert.equal(session.turns.length,2);
      for (const r of replies) if (r.turns[1]) assert.equal(r.turns[1].id,session.turns[1].id);
    }
    assert.equal(session.turns[i].answer,body.text);
  }
  return { user, path, submitted, accepted:now() };
}
async function checkScore({user,path,submitted,accepted}) {
  while (now()-accepted < 30000) {
    const job = await call(user,path+'/evaluation');
    if (job.evaluation==='FAILED') throw Error('Scoring failed');
    if (job.evaluation==='COMPLETED') {
      const elapsed = now()-accepted;
      const saved = await call(user,path);
      assert.deepEqual(saved.turns.map(t=>t.id),submitted);
      assert.deepEqual(saved.turns.map(t=>t.answer),Array.from({length:6},(_,i)=>answer(i)));
      assert.equal(new Set(submitted).size,6);
      assert.deepEqual(saved.feedback.questions.map(q=>q.number).sort(),[1,2,3]);
      assert(Number.isFinite(saved.feedback.overallScore));
      return elapsed;
    }
    await pause(report.scorePollMs);
  }
  throw Error('Timeout awaiting score');
}
async function batch(rounds) {
  const samples = [], jobs = [];
  const start=now();
  await Promise.all(users.map(async user => {
    for(let r=0; r<rounds; r++) jobs.push(await submit(user,samples));
  }));
  const seconds=(now()-start)/1000;
  const observed=await Promise.all(jobs.map(checkScore));
  return {interviews:jobs.length, seconds:round(seconds), rps:round(samples.length/seconds),
    httpMs:latency(samples), observedScoreMs:latency(observed), totalSeconds:round((now()-start)/1000)};
}
await batch(1);
console.log('Warm-up complete. All 20 scores verified.');
report.burst=await batch(3);
console.log('Write burst',JSON.stringify(report.burst));

async function read(user,step,times) {
  const path='/interviews/'+user.ids[step%4];
  const index=step%5;
  if(index===0 || index===2) {
    const dash=await call(user,'/dashboard',null,[200],times.dashboard);
    assert.equal(dash.completed,4);
    assert.equal(dash.scored,4);
  } else if(index===1) {
    const history=await call(user,'/interviews',null,[200],times.history);
    assert.equal(history.length,4);
    assert(history.every(h=>user.ids.includes(h.id)));
  } else if(index===3) {
    const details=await call(user,path,null,[200],times.detail);
    assert.equal(details.turns.length,6);
    assert.equal(details.evaluation,'COMPLETED');
  } else {
    const state=await call(user,path+'/evaluation',null,[200],times.evaluation);
    assert.equal(state.evaluation,'COMPLETED');
  }
}
async function readStage(clients, ms) {
  const times={dashboard:[],history:[],detail:[],evaluation:[]};
  const start=now();
  await Promise.all(users.slice(0,clients).map(async (user,idx) => {
    let n=idx;
    while(now()-start<ms) await read(user,n++,times);
  }));
  const seconds=(now()-start)/1000;
  const all=Object.values(times).flat();
  return { clients, seconds:round(seconds), rps:round(all.length/seconds), httpMs:latency(all),
    byRouteMs:Object.fromEntries(Object.entries(times).map(([name,values])=>[name,latency(values)])) };
}
await readStage(5,3000);
for (const clients of [1,5,10,20]) {
  const stage=await readStage(clients,8000);
  report.reads.push(stage);
  console.log('Reads',clients,stage.rps,'req/s',JSON.stringify(stage.httpMs));
}
const concurrent=[];
const duplicateJob=await submit(users[0],concurrent,true);
await checkScore(duplicateJob);
report.duplicateTest={firstAnswerCopies:20,finalAnswerCopies:20,turns:6,followUps:3};
for(const user of users) {
  const dash=await call(user,'/dashboard?source=DEMO');
  assert.equal(dash.scored,user.ids.length);
  assert.equal(dash.completed,user.ids.length);
}
report.finished=new Date().toISOString();
await writeFile('sample.json', JSON.stringify(report,null,2)+'\n',{flag:'wx'});
console.log('All 81 interviews verified including concurrent duplicate submissions. Requests:',report.requests);
