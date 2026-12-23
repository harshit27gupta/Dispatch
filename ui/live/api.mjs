export async function request(path, method = 'GET', body) {
  const options = { method, headers: { Accept: 'application/json' } };
  if (body !== undefined) {
    options.headers['Content-Type'] = 'application/json';
    options.body = JSON.stringify(body);
  }
  const response = await fetch(path, options);
  const text = await response.text();
  let value;
  if (text) {
    try { value = JSON.parse(text); } catch { value = null; }
  }
  if (!response.ok) {
    const error = new Error(value?.error || value?.message || ('Request failed: HTTP ' + response.status));
    error.status = response.status;
    error.activeJobId = value?.activeJobId;
    throw error;
  }
  return value;
}

export const STATES = ['scheduled', 'queued', 'running', 'retrying', 'cancelling', 'succeeded', 'dead', 'cancelled'];
export const ACTIVE = ['scheduled', 'queued', 'running', 'retrying', 'cancelling'];
export const HEARTBEAT_TTL = 8000;
export const jobId = id => id == null ? null : 'job-' + id;
export const numericId = id => Number(id.replace(/^job-/, ''));
const timestamp = value => value == null ? null : new Date(value).getTime();

export function normalizeJob(job, detail, reportable = []) {
  const attempts = (detail?.attempts || []).map((attempt, index) => ({
    number: index + 1,
    token: attempt.leaseNumber,
    worker: attempt.workerId,
    incarnation: attempt.workerId.slice(0, 8),
    start: timestamp(attempt.startedAt),
    end: timestamp(attempt.finishedAt),
    result: attempt.state,
    error: attempt.error,
    canReport: reportable.some(r => r.leaseNumber === attempt.leaseNumber)
  }));
  return {
    ...job, id: jobId(job.id),
    due: timestamp(job.dueAt), created: timestamp(job.createdAt),
    plannedAt: timestamp(job.plannedAt),
    failures: job.failureCount, crashes: job.crashCount,
    replayOf: jobId(job.replayOf), replayRoot: jobId(job.replayRoot),
    attempts, events: (detail?.events || []).map(e => ({
      at: timestamp(e.createdAt), title: e.type.replaceAll('_', ' '),
      detail: JSON.stringify(e.details),
      kind: e.type === 'result_rejected' ? 'reject' : e.type === 'succeeded' ? 'success' : 'info'
    }))
  };
}

export function normalizeSnapshot(snapshot, detail, reportable) {
  const selected = detail?.job;
  const jobs = snapshot.jobs.jobs.map(job =>
    job.id === selected?.id ? normalizeJob(selected, detail, reportable) : normalizeJob(job));
  if (selected && !jobs.some(job => job.id === jobId(selected.id))) {
    jobs.push(normalizeJob(selected, detail, reportable));
  }
  return {
    jobs, total: snapshot.jobs.total, now: timestamp(snapshot.now),
    workers: snapshot.workers.map(w => ({
      ...w, zone: 'local', incarnation: w.id.slice(0, 8),
      mode: w.mode === 'paused' ? 'pause' : w.mode === 'killed' ? 'kill' : null,
      jobId: jobId(w.jobId), expires: timestamp(w.leaseExpiresAt),
      lastHeartbeat: timestamp(w.lastHeartbeat)
    })),
    schedules: snapshot.schedules.map(s => ({
      ...s, interval: s.intervalSeconds * 1000, next: timestamp(s.nextPlannedAt)
    }))
  };
}

export function currentAttempt(job) {
  if (!job) return undefined;
  return job.attempts.at(-1) || (job.workerId ? { worker: job.workerId, token: job.leaseNumber } : undefined);
}
export const workerJob = (data, worker) => data.jobs.find(j => j.id === worker?.jobId);
export function replayActive(data, job) {
  const root = job.replayRoot || job.id;
  return data.jobs.find(j => j.replayRoot === root && ACTIVE.includes(j.state));
}
