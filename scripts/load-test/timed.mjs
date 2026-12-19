import { readFile, writeFile, unlink } from 'node:fs/promises';
import { setTimeout as pause } from 'node:timers/promises';
import assert from 'node:assert/strict';

const [port, plan, followUp, feedback, count, workers] = process.argv.slice(2).map(Number);
const delays = {plan,followUp,feedback};
assert(Object.values(delays).every(n=>Number.isInteger(n) && n>0 && n<=5000));
assert(Number.isInteger(port) && port > 1024 && port <= 65535 && port !== 8081);
assert(Number.isInteger(count) && count >= 1 && count <= 1000);
assert(Number.isInteger(workers) && workers >= 1 && workers <= 10);
const api = 'http://127.0.0.1:' + port + '/api';
const now = () => performance.now();
const round = value => Math.round(value * 100) / 100;
function latency(samples) {
  const values = samples.slice().sort((a,b) => a-b);
  const pct = n => round(values[Math.ceil(values.length*n/100)-1]);
  return { count: values.length, p50: pct(50), p95: pct(95), p99: pct(99), max: pct(100) };
}
const report = { started: new Date().toISOString(), node: process.version, delaysMs: delays,
  users: count, workers, refreshes: 0,
  requests: 0, unexpectedHttpOrNetworkErrors: 0, statuses: {}, scorePollMs: 1000 };
async function call(user, path, payload = null, expected = [200], samples) {
  // Each simulated user makes requests sequentially. Rotate their real session before JWT expiry.
  const refreshing = path === '/auth/refresh';
  const headers = {'X-Interview-Lab':'1'};
  if (refreshing) {
    headers.cookie = 'interview_refresh=' + user.refresh;
  } else if (user) {
    if (now() >= user.renewAt) await call(user, '/auth/refresh', {});
    headers.authorization = 'Bearer ' + user.token;
  }
  if (payload) headers['Content-Type'] = 'application/json';
  const start = now();
  report.requests++;
  try {
    const res = await fetch(api + path, { method: payload ? 'POST' : 'GET', headers,
      redirect: 'error', body: payload ? JSON.stringify(payload) : undefined, signal: AbortSignal.timeout(60000) });
    const result = await res.json();
    report.statuses[res.status] = (report.statuses[res.status] ?? 0) + 1;
    if (!expected.includes(res.status)) throw Error('HTTP ' + res.status + ' at ' + path);
    if (refreshing) {
      const cookie = res.headers.get('set-cookie')?.match(/^interview_refresh=([^;]+)/);
      if (!cookie || !result.accessToken) throw Error('Session renewal failed');
      user.token = result.accessToken;
      user.refresh = cookie[1];
      user.renewAt = now() + 12 * 60_000;
      report.refreshes++;
    }
    samples?.push(now() - start);
    return result;
  } catch (error) {
    report.unexpectedHttpOrNetworkErrors++;
    throw error;
  }
}
const status = await call(null,'/status');
assert.equal(status.mode, 'GEMINI');
assert.equal(status.aiStorage,'LOCAL');
assert.equal(status.evaluationTransport,'DATABASE');
const credentials = (await readFile('sessions.ready','utf8')).trim().split(/\r?\n/);
await unlink('sessions.ready');
assert.equal(credentials.length,count);
const users = credentials.map(line=>{
  const [token,refresh] = line.split(',');
  if (!token || !refresh) throw Error('Incomplete fixture');
  return {token, refresh, renewAt: now() + 12 * 60_000};
});
assert.equal(new Set(users.map(u=>u.token)).size,count);
const plans=[], followUps=[], advances=[], finals=[], polls=[], observed=[], dashboard=[], trace=[];
const setup={role:'Backend developer', focus:'TECHNICAL', questionCount:3,
  resume:'Built Java endpoints with Spring Boot and PostgreSQL and tested concurrent writes with JUnit.',
  jobDescription:'Build transactional REST APIs with Spring Boot and PostgreSQL. Test duplicate requests and handle concurrent inventory reservations.'};
const answer = i => 'I implemented a conditional database update, verified the affected row count and tested 10 concurrent requests. Step ' + i;
let start;
let submitted=0;
async function run(user) {
  let session=await call(user,'/interviews',setup,[201],plans);
  assert.equal(session.mode,'GEMINI');
  const path='/interviews/'+session.id;
  user.path=path;
  const ids=[];
  for (let i=0; i<6; i++) {
    assert.equal(session.turns.length,i+1);
    const turn=session.turns[i];
    assert.equal(turn.number, 1+Math.floor(i/2));
    assert.equal(turn.followUp,Boolean(i%2));
    ids.push(turn.id);
    const times=i===5 ? finals : i%2 ? advances : followUps;
    session=await call(user,path+'/answers',{turnId:turn.id,text:answer(i)},[i===5?202:200],times);
    assert.equal(session.turns[i].answer,answer(i));
  }
  const accepted=now();
  if (++submitted===count) {
    report.allSubmittedMs=round(accepted-start);
    console.log(count,'complete submissions accepted in',report.allSubmittedMs,'ms');
  }
  while (now()-accepted < Math.ceil(count/workers)*(feedback+150)+120000) {
    await pause(report.scorePollMs);
    const job=await call(user,path+'/evaluation',null,[200],polls);
    assert.notEqual(job.evaluation,'FAILED');
    if(job.evaluation!=='COMPLETED')continue;
    const seen=now();
    observed.push(seen-accepted);
    trace.push({acceptedMs:round(accepted-start),observedMs:round(seen-start),waitMs:round(seen-accepted)});
    if(observed.length===1 || observed.length%Math.ceil(count/10)===0)
      console.log('Scores observed',observed.length,'of',count,'at',round((seen-start)/1000),'s');
    const saved=await call(user,path);
    assert.deepEqual(saved.turns.map(t=>t.id),ids);
    assert.equal(new Set(ids).size,6);
    assert.deepEqual(saved.turns.map(t=>t.answer),ids.map((_,i)=>answer(i)));
    assert.equal(saved.feedback.questions.length,3);
    assert.equal(saved.feedback.overallScore,8);
    const summary=await call(user,'/dashboard?source=AI',null,[200],dashboard);
    assert.equal(summary.completed,1);
    assert.equal(summary.scored,1);
    assert.equal(summary.average,8);
    return;
  }
  throw Error('Score did not arrive within the test deadline');
}
// Verify all synthetic sessions before the simultaneous start. No load traffic targets a live app.
await Promise.all(users.map(async u=>assert.equal((await call(u,'/dashboard')).completed,0)));
// Smoke-test actual rotation even in runs shorter than the 15-minute access token lifetime.
await call(users[0], '/auth/refresh', {});
start=now();
console.log('Launching',count,'distinct users together with',workers,'scoring worker(s)');
await Promise.all(users.map(run));
report.totalMs=round(now()-start);
report.latencyMs={planning:latency(plans),followUp:latency(followUps),localAdvance:latency(advances),
  finalSubmission:latency(finals),status:latency(polls),dashboard:latency(dashboard),scoreWait:latency(observed)};
report.observations=trace;
const samples=(await readFile('timing.csv','utf8')).trim().split('\n').map(s=>s.split(','));
report.simulatedCalls={};
for(const [op,expected] of Object.entries({plan:count,followUp:count*3,feedback:count})){
  const matching=samples.filter(row=>row[0]===op);
  assert.equal(matching.length,expected);
  assert(matching.every(row=>Number(row[3])===delays[op]));
  report.simulatedCalls[op]=matching.length;
}
assert.equal(samples.length,count*5);
report.peakInFlight=Math.max(...samples.map(row=>Number(row[2])));
report.peakFeedbackInFlight=Math.max(...samples.map(row=>Number(row[4])));
assert(report.peakFeedbackInFlight>0 && report.peakFeedbackInFlight<=workers);
console.log('Peak overlapping feedback calls', report.peakFeedbackInFlight);
// Renew idle sessions before starting the separate read timer.
await Promise.all(users.filter(u=>now()+30000>=u.renewAt).map(u=>call(u,'/auth/refresh',{})));
console.log('Mixed read test with',count,'clients on completed accounts');
const reads={dashboard:[],history:[],detail:[],status:[]};
const readStart=now();
await Promise.all(users.map(async (user,idx)=>{
  let n=idx;
  while(now()-readStart<8000) {
    const phase=(n++)%5;
    if(phase===0 || phase===2) assert.equal((await call(user,'/dashboard',null,[200],reads.dashboard)).completed,1);
    if(phase===1) assert.equal((await call(user,'/interviews',null,[200],reads.history)).length,1);
    if(phase===3) assert.equal((await call(user,user.path,null,[200],reads.detail)).turns.length,6);
    if(phase===4) assert.equal((await call(user,user.path+'/evaluation',null,[200],reads.status)).evaluation,'COMPLETED');
  }
}));
const readMs=now()-readStart;
const allReads=Object.values(reads).flat();
report.readStage={durationMs:round(readMs), rps:round(1000*allReads.length/readMs),httpMs:latency(allReads),
  routeMs:Object.fromEntries(Object.entries(reads).map(([name,values])=>[name,latency(values)]))};
report.finished=new Date().toISOString();
await writeFile('sample.json',JSON.stringify(report,null,2)+'\n',{flag:'wx'});
console.log('Total requests',report.requests,'p95 wait ms',report.latencyMs.scoreWait.p95,
  'read req/s',report.readStage.rps,'read p95 ms',report.readStage.httpMs.p95);
