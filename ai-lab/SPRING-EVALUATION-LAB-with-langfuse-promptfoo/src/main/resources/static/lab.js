const $ = id => document.getElementById(id);
const escape = value => String(value ?? '').replace(/[&<>"']/g, c => ({ '&':'&amp;', '<':'&lt;', '>':'&gt;', '"':'&quot;', "'":'&#39;' }[c]));
const json = value => escape(JSON.stringify(value, null, 2));
const pct = value => `${Math.round(value * 100)}%`;
let datasets = [], traces = [];
async function api(path, body) {
  const response = await fetch('/api/ops' + path, { method: body === undefined ? 'GET' : 'POST',
    headers: { 'Content-Type': 'application/json' }, body: body === undefined ? undefined : JSON.stringify(body) });
  if (!response.ok) throw new Error(`Request failed (HTTP ${response.status}). Inspect the API response or learning guide.`);
  return response.json();
}
async function action(button, work) {
  button.disabled = true; $('notice').textContent = 'Working…';
  try { await work(); $('notice').textContent = 'Done. Results are stored locally.'; }
  catch (e) { $('notice').textContent = e.message; }
  finally { button.disabled = false; }
}
function variant() { return { promptRef: $('prompt-ref').value, model: $('model').value.trim() || null, agentVersion: $('agent-version').value }; }
async function refresh() {
  const [status, data, experiments, recent, analytics] = await Promise.all([
    api('/status'), api('/datasets'), api('/experiments'), api('/traces'), api('/analytics'),
  ]);
  datasets = data; traces = recent;
  $('status').textContent = `${status.mode} · ${status.judgeModel} · Langfuse ${status.langfuse.enabled ? 'enabled' : 'off'} · ${status.queuedEvaluations} queued`;
  for (const name of ['dataset-version', 'promote-base']) {
    const value = $(name).value || 'v1';
    $(name).innerHTML = data.map(d => `<option>${escape(d.dataset.version)}</option>`).join('');
    if (data.some(d => d.dataset.version === value)) $(name).value = value;
  }
  for (const name of ['baseline', 'candidate']) {
    const value = $(name).value;
    $(name).innerHTML = experiments.map(e => `<option value="${escape(e.id)}">${escape(e.name)} · ${escape(e.variant.agentVersion)} · ${escape(e.prompt.ref)}</option>`).join('');
    if (experiments.some(e => e.id === value)) $(name).value = value;
  }
  $('trace-list').innerHTML = recent.length ? `<table><thead><tr><th>Trace</th><th>Traffic</th><th>Evaluation</th><th>Decision</th><th>Response time</th></tr></thead><tbody>${[...recent].sort((a,b) => b.createdAt.localeCompare(a.createdAt)).slice(0,30).map(t => `<tr><td><button class="link" data-trace="${escape(t.id)}">${escape(t.id.slice(0,12))}…</button></td><td>${escape(t.environment)}</td><td>${escape(t.evaluationStatus)}</td><td>${escape(t.evaluation?.decision || '—')}</td><td>${t.responseLatencyMs} ms</td></tr>`).join('')}</tbody></table>` : '<p class="muted">No traces yet. Run an experiment or send a sample request.</p>';
  $('dataset-list').innerHTML = data.map(d => `<details class="card"><summary>${escape(d.dataset.version)} · ${d.dataset.items.length} cases</summary><p>${escape(d.dataset.description)}</p><code>SHA-256 ${escape(d.sha256)}</code><table><thead><tr><th>Case</th><th>Label status</th><th>Provenance</th></tr></thead><tbody>${d.dataset.items.map(i => `<tr><td>${escape(i.id)}</td><td>${escape(i.labelStatus)}</td><td>${escape(i.reviewedBy || 'Synthetic / author draft')}${i.sourceTraceId ? '<br><code>' + escape(i.sourceTraceId) + '</code>' : ''}</td></tr>`).join('')}</tbody></table></details>`).join('');
  $('analytics-content').innerHTML = `<div class="grid"><div class="card">Requests<strong style="display:block;font-size:28px">${analytics.requests}</strong></div><div class="card">Response p50<strong style="display:block;font-size:28px">${analytics.p50ResponseLatencyMs} ms</strong></div><div class="card">Response p95<strong style="display:block;font-size:28px">${analytics.p95ResponseLatencyMs} ms</strong></div></div><p class="hint">${escape(analytics.note)}</p><details><summary>Usage by model and evaluation coverage</summary><pre>${json(analytics)}</pre></details>`;
}
$('run-form').addEventListener('submit', e => { e.preventDefault(); action(e.submitter, async () => {
  const run = await api('/experiments', { name: $('run-name').value, datasetVersion: $('dataset-version').value, variant: variant() });
  await refresh(); $('candidate').value = run.id;
}); });
$('compare-form').addEventListener('submit', e => { e.preventDefault(); action(e.submitter, async () => {
  const c = await api(`/compare?baseline=${encodeURIComponent($('baseline').value)}&candidate=${encodeURIComponent($('candidate').value)}`);
  $('comparison').innerHTML = `<p class="${c.passed ? 'pass' : 'fail'}"><strong>${c.passed ? 'Quality gate passed' : 'Quality gate blocked'}</strong> · ${pct(c.baselinePassRate)} → ${pct(c.candidatePassRate)}</p><p>${c.reasons.map(escape).join(' · ')}</p><table><thead><tr><th>Case / regression</th><th>Baseline reply</th><th>Candidate reply</th></tr></thead><tbody>${c.cases.map(r => `<tr><td><strong>${escape(r.caseId)}</strong><br>${escape(r.baselineDecision)} → ${escape(r.candidateDecision)}<br><span class="fail">${r.regressedChecks.map(escape).join(', ')}</span></td><td class="reply">${escape(r.baselineOutput)}</td><td class="reply">${escape(r.candidateOutput)}</td></tr>`).join('')}</tbody></table>`;
}); });
$('traffic').addEventListener('click', e => action(e.target, async () => {
  const d = datasets.find(d => d.dataset.version === $('dataset-version').value);
  const trace = await api('/traffic', { task: d.dataset.items[0].task, variant: variant() });
  await refresh(); await showTrace(trace.id);
}));
$('refresh').addEventListener('click', e => action(e.target, refresh));
$('trace-list').addEventListener('click', e => { const id = e.target.dataset.trace; if (id) action(e.target, () => showTrace(id)); });
async function showTrace(id) {
  const view = await api(`/traces/${encodeURIComponent(id)}`), t = view.trace;
  $('trace-detail').innerHTML = `<div class="card"><h3>${escape(t.environment)} · ${escape(t.evaluationStatus)}</h3><code>${escape(id)}</code><p>${escape(t.draft || t.error)}</p><table><thead><tr><th>Span</th><th>Parent</th><th>Type</th><th>Latency</th><th>Status</th></tr></thead><tbody>${view.spans.map(s => `<tr><td>${escape(s.name)}</td><td><code>${escape(s.parentSpanId.slice(0,8))}</code></td><td>${escape(s.attributes['langfuse.observation.type'])}</td><td>${Math.round((s.endEpochNanos-s.startEpochNanos)/1e6)} ms</td><td>${escape(s.status)}</td></tr>`).join('')}</tbody></table><details><summary>Facts, scores, prompt identity and annotations</summary><pre>${json({ task: t.task, prompt: t.prompt, evaluation: t.evaluation, annotations: view.annotations })}</pre></details></div>`;
  $('review-trace').value = id; $('review-form').hidden = false; $('promote-form').hidden = false;
  $('sanitized-task').value = JSON.stringify(t.task, null, 2); $('corrected').value = ''; $('rationale').value = '';
}
$('review-form').addEventListener('submit', e => { e.preventDefault(); action(e.submitter, async () => {
  await api(`/traces/${encodeURIComponent($('review-trace').value)}/annotations`, { reviewer: $('reviewer').value,
    acceptable: $('acceptable').value === 'true', correctedReply: $('corrected').value || null, rationale: $('rationale').value });
  await showTrace($('review-trace').value);
}); });
$('promote-form').addEventListener('submit', e => { e.preventDefault(); action(e.submitter, async () => {
  await api(`/traces/${encodeURIComponent($('review-trace').value)}/promote`, { baseVersion: $('promote-base').value,
    newVersion: $('new-version').value, itemId: $('case-id').value, sanitizedTask: JSON.parse($('sanitized-task').value) });
  await refresh();
}); });
refresh().catch(e => { $('notice').textContent = e.message; });
