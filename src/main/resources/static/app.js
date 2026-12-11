// BugRepro UI: plain JS, no build step.
const $ = (s, el = document) => el.querySelector(s);
const esc = (s) => String(s ?? "").replace(/[&<>"']/g, c => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" }[c]));
const api = async (path, opts = {}) => {
  const r = await fetch(path, { headers: { "Content-Type": "application/json" }, ...opts });
  if (!r.ok) {
    let msg = r.status + " " + r.statusText;
    try { msg = (await r.json()).error || msg; } catch (_) { /* keep status */ }
    throw new Error(msg);
  }
  return r.status === 204 ? null : r.json();
};

// ---------- ⓘ tooltips: info("text") renders a small i that explains a term on hover or keyboard focus ----------
const info = (text) => `<span class="info" tabindex="0" role="img" aria-label="${esc(text)}" data-tip="${esc(text)}">i</span>`;
const tipEl = document.createElement("div"); tipEl.id = "tip"; tipEl.hidden = true; document.body.appendChild(tipEl);
function showTip(e) {
  const t = e.target.closest?.(".info"); if (!t) return;
  tipEl.textContent = t.dataset.tip; tipEl.hidden = false;
  const r = t.getBoundingClientRect(), w = tipEl.offsetWidth, h = tipEl.offsetHeight;
  const left = Math.max(8, Math.min(r.left + r.width / 2 - w / 2, innerWidth - w - 8));
  const top = r.bottom + 8 + h > innerHeight ? r.top - h - 8 : r.bottom + 8;
  tipEl.style.left = left + "px"; tipEl.style.top = top + "px";
}
const hideTip = (e) => { if (e.target.closest?.(".info")) tipEl.hidden = true; };
document.addEventListener("mouseover", showTip); document.addEventListener("focusin", showTip);
document.addEventListener("mouseout", hideTip); document.addEventListener("focusout", hideTip);
addEventListener("scroll", () => tipEl.hidden = true, true);

// What each failure label means and what to try next.
const FAILURE_HINTS = {
  "Rate limited": "The model's provider is limiting requests. Free models share a limit: wait a minute or pick another model.",
  "No credits": "The provider account has no balance for this model. Add credit there, or pick a free or local model.",
  "API key rejected": "The provider refused the API key. Check it in Settings.",
  "Model not available": "The provider doesn't serve this model any more. Pick another one.",
  "Provider error": "The model's provider had an internal error. Try again, or pick another model.",
  "Network error": "The model couldn't be reached. Check the internet connection, or that Docker Model Runner is on for the local model.",
  "Model error": "The model request failed. The message below has the details.",
  "Test didn't compile": "Every test the model wrote had compile errors against this repo. A larger model usually does better.",
  "Bug not triggered": "The test ran and passed, so it never hit the buggy code. Reports with concrete inputs or steps help.",
  "Failed for another reason": "The test failed, but not with the symptom the report describes, so it was not accepted.",
  "Test timed out": "The test ran too long and was stopped.",
  "Flaky test": "The test failed only some of the time, so it was not accepted. A reproduction must fail the same way 3 times.",
  "Repo couldn't be built": "The sandbox couldn't build the repo. It runs offline and supports Maven and Gradle only.",
  "Couldn't read the issue": "The issue couldn't be fetched. Check the URL, or paste the issue text instead.",
  "Couldn't clone the repo": "The repo couldn't be cloned: check the URL. Only public GitHub repos work (a private or missing repo looks the same).",
  "Interrupted": "The app restarted while this run was in progress. Run it again.",
  "No test produced": "The model never produced a test.",
};

let settings = { demoMode: false, providers: [] };
let models = [];
let source = null;

// ---------- browser-held keys (demo mode only) ----------
const localKeys = () => JSON.parse(localStorage.getItem("bugrepro.keys") || "{}");
const setLocalKey = (p, k) => { const all = localKeys(); if (k) all[p] = k; else delete all[p]; localStorage.setItem("bugrepro.keys", JSON.stringify(all)); };

// ---------- routing ----------
function route() {
  const h = location.hash.slice(1) || "reproduce";
  const [tab, id] = h.split("/");
  document.querySelectorAll(".tab").forEach(t => t.hidden = true);
  document.querySelectorAll("nav a").forEach(a => a.classList.toggle("active", a.dataset.tab === (tab === "run" ? "history" : tab)));
  if (source) { source.close(); source = null; }
  if (tab === "run" && id) { $("#tab-run").hidden = false; showRun(id); return; }
  const el = $("#tab-" + tab) || $("#tab-reproduce");
  el.hidden = false;
  if (tab === "history") loadHistory();
  if (tab === "results") loadResults();
  if (tab === "settings") loadSettings();
}
window.addEventListener("hashchange", route);

// ---------- reproduce form ----------
document.querySelectorAll('input[name="imode"]').forEach(r => r.addEventListener("change", () => {
  const text = $('input[name="imode"]:checked').value === "text";
  $("#l-urls").hidden = text; $("#l-text").hidden = !text;
}));

document.querySelectorAll("[data-demo]").forEach(b => b.addEventListener("click", async () => {
  $("#f-repo").value = "examples/library-service";
  $('input[name="imode"][value="text"]').checked = true;
  $("#l-urls").hidden = true; $("#l-text").hidden = false;
  try {
    const r = await fetch("/api/examples/library-service/issues/" + b.dataset.demo + ".md");
    $("#f-text").value = await r.text();
  } catch (e) { $("#form-error").textContent = e.message; }
}));

async function loadModels() {
  const sel = $("#f-model");
  try {
    models = await api("/api/models", { method: "POST", body: JSON.stringify(settings.demoMode ? localKeys() : {}) });
  } catch (e) { models = []; }
  if (!models.length) { sel.innerHTML = '<option value="">No models available. Is Docker Model Runner on?</option>'; return; }
  renderModels();
}

// One section per provider. OpenRouter lists hundreds of models: show its free ones (":free") unless asked otherwise.
function renderModels() {
  const sel = $("#f-model"), previous = sel.value, showPaid = $("#f-paid").checked;
  const isFree = m => m.id.endsWith(":free");
  $("#paid-toggle").hidden = !models.some(m => m.provider === "openrouter");
  const groups = new Map();
  for (const m of models) {
    if (m.provider === "openrouter" && !showPaid && !isFree(m)) continue;
    const [group, ...rest] = m.label.split(" · ");
    if (!groups.has(group)) groups.set(group, []);
    groups.get(group).push({ ...m, name: rest.join(" · ") || m.label });
  }
  sel.innerHTML = [...groups].map(([group, list]) => {
    if (group.startsWith("OpenRouter")) {
      list.sort((a, b) => (isFree(b) - isFree(a)) || a.name.localeCompare(b.name));
      group += showPaid ? "" : " (free)";
    }
    return `<optgroup label="${esc(group)}">` + list.map(m =>
      `<option value="${esc(m.id)}" data-remote="${m.remote}">${esc(m.name)}</option>`).join("") + `</optgroup>`;
  }).join("");
  if (previous && [...sel.options].some(o => o.value === previous)) sel.value = previous;
  sel.dispatchEvent(new Event("change"));
}
$("#f-paid").addEventListener("change", renderModels);
$("#f-mode").addEventListener("change", () => { $("#l-attempts").hidden = $("#f-mode").value === "single"; });
$("#f-model").addEventListener("change", e => {
  const opt = e.target.selectedOptions[0];
  $("#remote-warning").hidden = !(opt && opt.dataset.remote === "true");
});

$("#run-form").addEventListener("submit", async e => {
  e.preventDefault();
  $("#form-error").textContent = "";
  const textMode = $('input[name="imode"]:checked').value === "text";
  const body = {
    repo: $("#f-repo").value.trim(),
    issues: textMode ? [] : $("#f-issues").value.split("\n").map(s => s.trim()).filter(Boolean),
    issueText: textMode ? $("#f-text").value : null,
    model: $("#f-model").value || null,
    mode: $("#f-mode").value,
    attempts: $("#f-mode").value === "single" ? 1 : Number($("#f-attempts").value) || 5,
    keys: settings.demoMode ? localKeys() : null,
  };
  const btn = $("#submit-btn");
  btn.disabled = true;
  try {
    const { ids } = await api("/api/runs", { method: "POST", body: JSON.stringify(body) });
    location.hash = ids.length === 1 ? "run/" + ids[0] : "history";
  } catch (err) {
    $("#form-error").textContent = err.message;
  } finally { btn.disabled = false; }
});

// ---------- run detail ----------
const STEP_LABELS = { "issue-fetch": "Issue", prepare: "Clone & build", index: "Code graph", issue: "Read issue",
  retrieve: "Retrieve context", loop: "Generate & verify", error: "Error" };

function badge(status, verdict) {
  if (verdict === "REPRODUCED") return '<span class="badge b-good">REPRODUCED</span>';
  if (status === "QUEUED") return '<span class="badge b-muted">QUEUED</span>';
  if (status === "RUNNING") return '<span class="badge b-run">RUNNING</span>';
  if (verdict) return `<span class="badge b-bad">${esc(verdict.replace("_", " "))}</span>`;
  return `<span class="badge b-muted">${esc(status || "")}</span>`;
}

async function showRun(id) {
  $("#run-steps").innerHTML = ""; $("#run-attempts").innerHTML = ""; $("#run-result").innerHTML = ""; $("#run-details").innerHTML = "";
  let run;
  try { run = await api("/api/runs/" + id); } catch (e) { $("#run-head").innerHTML = `<p class="error">${esc(e.message)}</p>`; return; }
  renderHead(run);
  const steps = {};
  source = new EventSource(`/api/runs/${id}/events`);
  source.onmessage = async msg => {
    const e = JSON.parse(msg.data);
    if (e.type === "step") {
      let li = steps[e.name];
      if (!li) { li = document.createElement("li"); steps[e.name] = li; $("#run-steps").appendChild(li); }
      li.className = e.status;
      li.innerHTML = `<span class="name">${esc(STEP_LABELS[e.name] || e.name)}</span>${esc(e.detail || "")}`;
    } else if (e.type === "log") {
      const li = document.createElement("li"); li.className = "log"; li.textContent = e.message; $("#run-steps").appendChild(li);
    } else if (e.type === "queued") {
      $("#run-head .sub").textContent = `Queued, position ${e.position}. Runs go one at a time.`;
    } else if (e.type === "status") {
      run.status = e.status; renderHead(run);
    } else if (e.type === "attempt") {
      $("#run-attempts").appendChild(attemptEl(e));
    } else if (e.type === "result") {
      source.close(); source = null;
      run = await api("/api/runs/" + id);
      renderHead(run); renderResult(run);
    }
  };
  source.onerror = () => { /* the browser reconnects; stored events replay */ };
  if (run.status === "DONE" || run.status === "FAILED") renderResult(run);
}

function attemptEl(a) {
  const d = document.createElement("details");
  d.className = "attempt";
  const ok = a.outcome === "REPRODUCED";
  const secs = a.llmMillis != null ? ` <span class="muted">(model ${(a.llmMillis / 1000).toFixed(1)}s, test ${(a.runMillis / 1000).toFixed(1)}s)</span>` : "";
  d.innerHTML = `<summary>${ok ? "✅" : "❌"} <b>Attempt ${a.n}</b>: ${esc(a.outcome.replace("_", " ").toLowerCase())}${secs}
      <div class="muted">${esc(a.summary || "")}</div></summary>${a.code ? `<pre>${esc(a.code)}</pre>` : ""}`;
  return d;
}

function renderHead(r) {
  $("#run-head").innerHTML = `<h1>${esc(r.issueTitle || r.issueUrl || "Run " + r.runId)} ${badge(r.status, r.verdict)}</h1>
    <p class="lead sub">${esc(r.repo)}${r.model ? " · " + esc(r.model.replace("::", " · ")) : ""}${r.mode ? " · " + esc(r.mode) : ""}
    ${r.issueUrl && r.issueUrl.startsWith("http") ? ` · <a href="${esc(r.issueUrl)}" target="_blank" rel="noopener">issue</a>` : ""}</p>`;
}

function renderResult(r) {
  if (!$("#run-attempts").children.length) (r.attempts || []).forEach(a => $("#run-attempts").appendChild(attemptEl(a)));
  const good = r.verdict === "REPRODUCED";
  let html = `<div class="card result ${good ? "good" : "bad"}">`;
  if (good) {
    html += `<h3>✅ Reproduced in ${r.attempts.length} attempt${r.attempts.length > 1 ? "s" : ""}</h3><div class="muted">${esc(r.reason)}</div>`;
    html += `<p class="muted"><b>Check the assertion before trusting it.</b> The test fails the way the report describes, but
      without the fix that can't be proven: in our benchmark about half of these were tests expecting a wrong value.</p>`;
  } else {
    const label = r.failure || (r.verdict || "Not reproduced").replace("_", " ");
    html += `<h3>❌ Not reproduced: ${esc(label)}</h3>`;
    if (FAILURE_HINTS[r.failure]) html += `<p class="hint">${esc(FAILURE_HINTS[r.failure])}</p>`;
    html += `<div class="muted">${esc(r.reason || "")}</div>`;
    if (r.missing) html += `<p><b>What's missing:</b> ${esc(r.missing)}</p>`;
  }
  if (r.testCode) {
    html += `<div class="btns">
        <button id="copy-btn">Copy</button>
        <a href="/api/runs/${r.runId}/test.java"><button>Download .java</button></a>
        <a href="/api/runs/${r.runId}/repro.patch"><button>Download .patch</button></a></div>
      <dl class="kv"><dt>Put it at</dt><dd><code>${esc(r.testPath)}</code></dd>
        <dt>Run</dt><dd><code>${esc(r.runCommand)}</code></dd>
        <dt>Or</dt><dd><code>git apply repro.patch</code></dd></dl>
      ${good ? "" : '<p class="warn">This is the last test tried; it did not reproduce the bug.</p>'}
      <pre id="final-code">${esc(r.testCode)}</pre>`;
  }
  html += "</div>";
  $("#run-result").innerHTML = html;
  const copy = $("#copy-btn");
  if (copy) copy.onclick = async () => { await navigator.clipboard.writeText(r.testCode); copy.textContent = "Copied"; };

  const rows = [
    ["Report type", r.reportType], ["Build", r.buildTool], ["Code graph", r.indexMethods ? `${r.indexClasses} classes, ${r.indexMethods} methods, ${r.indexEdges} call edges` : null],
    ["Suspects", (r.seeds || []).join("\n")], ["Call path", (r.entryPaths || []).join("\n")],
    ["Example tests", (r.exampleTests || []).join("\n")], ["Signals", (r.signalsSummary || []).join("\n")],
    ["Context", r.contextTokens ? r.contextTokens + " tokens" : null],
    ["Tokens", r.inputTokens ? `${r.inputTokens} in / ${r.outputTokens} out` : null],
    ["Time", r.totalMillis ? Math.round(r.totalMillis / 1000) + "s" : null],
  ].filter(([, v]) => v);
  let det = `<h2>How it got there</h2><div class="card"><dl class="kv">${rows.map(([k, v]) => `<dt>${esc(k)}</dt><dd style="white-space:pre-line">${esc(v)}</dd>`).join("")}</dl>`;
  if (r.contextText) det += `<details><summary class="muted" style="cursor:pointer;margin-top:10px">What the model saw</summary><pre>${esc(r.contextText)}</pre></details>`;
  det += "</div>";
  $("#run-details").innerHTML = det;
}

// ---------- history ----------
async function loadHistory() {
  const t = $("#history-table");
  const rows = await api("/api/runs?limit=200");
  const canDelete = !settings.demoMode;
  const finished = r => r.status !== "QUEUED" && r.status !== "RUNNING";
  $("#clear-history").hidden = !canDelete || !rows.some(finished);
  if (!rows.length) { t.innerHTML = '<tr><td class="empty">No runs yet.</td></tr>'; return; }
  t.innerHTML = `<tr><th>When</th><th>Issue</th><th>Repo</th><th>Model</th>
      <th>Mode ${info("Agent loop: retries with compiler and test feedback, up to the attempt limit. Single prompt: one attempt, no feedback.")}</th>
      <th>Result ${info("Reproduced: a test that fails the way the report describes. Otherwise, the main reason it didn't work; hover a reason for details.")}</th>
      ${canDelete ? "<th></th>" : ""}</tr>` + rows.map(r => `
    <tr class="click" data-id="${esc(r.id)}"><td class="muted">${new Date(r.createdAt).toLocaleString()}</td>
      <td>${esc(r.title || r.issue || "")}</td><td class="muted">${esc((r.repo || "").replace("https://github.com/", ""))}</td>
      <td class="muted">${esc((r.model || "").split("::").pop().split("/").pop())}</td><td>${esc(r.mode || "")}</td>
      <td>${badge(r.status, r.verdict)}${r.failure && r.verdict !== "REPRODUCED"
        ? `<span class="why">${esc(r.failure)} ${info((FAILURE_HINTS[r.failure] || "") + (r.reason ? "\n" + r.reason : ""))}</span>` : ""}</td>
      ${canDelete ? `<td>${finished(r) ? `<button class="del" type="button" title="Delete this run" aria-label="Delete this run" data-del="${esc(r.id)}">✕</button>` : ""}</td>` : ""}</tr>`).join("");
  t.querySelectorAll("tr.click").forEach(tr => tr.onclick = e => {
    if (e.target.closest(".del, .info")) return;
    location.hash = "run/" + tr.dataset.id;
  });
  t.querySelectorAll("[data-del]").forEach(b => b.onclick = async () => {
    if (!confirm("Delete this run from the history?")) return;
    try { await api("/api/runs/" + b.dataset.del, { method: "DELETE" }); loadHistory(); } catch (err) { alert(err.message); }
  });
}

$("#clear-history").onclick = async () => {
  if (!confirm("Delete every finished run from the history? Benchmark results are kept.")) return;
  try { await api("/api/runs", { method: "DELETE" }); loadHistory(); } catch (err) { alert(err.message); }
};

// ---------- results ----------
// "defects4j-csv-agent-<model>" -> "Defects4J CSV · agent loop" with the model underneath.
function runName(label) {
  const m = /^(?:defects4j-([a-z0-9]+)|(github))-(agent|single)-(.+)$/i.exec(label || "");
  if (!m) return esc(label);
  const set = m[2] ? "jsoup (GitHub, 2025–26)" : "Defects4J " + (m[1].length <= 4 ? m[1].toUpperCase() : m[1]);
  return `<span class="run-name">${esc(set)} · ${m[3] === "agent" ? "agent loop" : "single prompt"}<small>${esc(m[4])}</small></span>`;
}
const RETRIEVER_NAMES = {
  BM25_ONLY: ["BM25 only", "Keyword search (Lucene BM25) over method names, strings, comments and code."],
  EMBEDDING_ONLY: ["Embeddings only", "Meaning-based search: the report and each method are turned into vectors and compared."],
  EMBEDDING_TOP1_NEIGHBOURS: ["Embedding top 1 + neighbours", "Take the single best embedding match, then add the methods it calls and that call it."],
  HYBRID_GRAPH: ["Hybrid + graph walk", "Stack trace, names in the report, BM25 and embeddings combined (reciprocal rank fusion), then expanded through the call graph. This is what BugRepro uses."],
};
const REPORT_TYPES = {
  NAMES_CODE: ["Names code", "The report mentions classes or methods by name, but has no stack trace."],
  NATURAL_LANGUAGE: ["Natural language", "Plain description only: no stack trace and no code names."],
  STACK_TRACE: ["Stack trace", "The report includes a Java stack trace."],
};
const named = (map, key) => map[key] ? `${esc(map[key][0])} ${info(map[key][1])}` : esc(key);
const SCORE_TIPS = {
  REPRODUCED: "Fails on the buggy version and passes on the fixed version.",
  WRONG_REASON: "Fails on the buggy version, but also on the fixed one, so it doesn't isolate the bug.",
  NOT_TRIGGERED: "Compiles and passes on the buggy version: it never hits the bug.",
  COMPILE_ERROR: "No attempt produced a test that compiles.",
  SETUP_ERROR: "The project couldn't be built or run.",
  ERROR: "Something else went wrong, e.g. the model provider.",
};
async function loadResults() {
  const el = $("#results");
  const s = await api("/api/results");
  if (!s.runs.length && !s.retrieval.length) { el.innerHTML = '<div class="card empty">No benchmark results yet. Run <code>eval/run-benchmarks.sh</code>.</div>'; return; }
  const pct = (a, b) => b ? ` <span class="muted">(${Math.round(100 * a / b)}%)</span>` : "";
  const th = (label, tip, num = true) => `<th${num ? ' class="num"' : ""}>${label} ${info(tip)}</th>`;
  let h = `<h2>Reproduction</h2><div class="card" style="overflow-x:auto"><table class="table"><tr>
    ${th("Run", "Which bug set, which mode (agent loop or single prompt) and which model.", false)}
    ${th("Bugs", "How many bugs were attempted.")}
    ${th("Reproduced", "The test fails on the buggy version AND passes on the fixed version: it really captures the bug.")}
    ${th("Claimed in loop", "How many times the agent itself said 'reproduced', judging only by the failure it saw. It never sees the fix.")}
    ${th("In-loop precision", "Of the claims, the share that were really right once checked against the fixed version.")}
    ${th("Wrong reason", "The test fails on the buggy version, but also on the fixed one (e.g. it expects a wrong value), so it doesn't isolate the bug.")}
    ${th("Not triggered", "The test compiles and passes on the buggy version: it never hits the buggy code.")}
    ${th("Never compiled", "No attempt produced a test that compiles.")}
    ${th("Setup error", "The project couldn't be built or run; not counted in the percentages.")}
    ${th("Avg attempts", "Average number of attempts on the bugs that were reproduced. Single prompt is always 1.")}
    ${th("Tokens/bug", "Average tokens sent to and received from the model per bug, all attempts together.")}
    ${th("Time/bug", "Average wall-clock time per bug, including building and running tests.")}</tr>`;
  for (const r of s.runs) {
    h += `<tr><td>${runName(r.label)}</td><td class="num">${r.bugs}</td><td class="num"><b>${r.reproduced}</b>${pct(r.reproduced, r.bugs - r.setupError)}</td>
      <td class="num">${r.inLoopClaims}</td><td class="num">${r.inLoopPrecision == null ? "–" : r.inLoopPrecision + "%"}</td>
      <td class="num">${r.wrongReason}</td><td class="num">${r.notTriggered}</td><td class="num">${r.compileError}</td><td class="num">${r.setupError}</td>
      <td class="num">${r.avgAttemptsOnSuccess ?? "–"}</td><td class="num">${r.avgTokens}</td><td class="num">${r.avgSeconds}s</td></tr>`;
  }
  h += `</table><p class="muted" style="font-size:13px">In-loop precision: of the tests the agent accepted without seeing the fix, the share that really pass on the fixed version.
    Percentages exclude setup errors (repos that could not be built).</p></div>`;
  if (s.retrieval.length) {
    h += `<h2 class="section-gap">Retrieval: was the class the real fix changed found?</h2><div class="card"><table class="table">
      <tr>${th("Retriever", "The search method used to pick code for the prompt. Hover each name for details.", false)}${th("Bugs", "Defects4J bugs searched.")}
      ${th("Top 1", "How often the class the real fix changed was the first result.")}
      ${th("Top 3", "How often it was in the first 3 results. These are what go into the prompt.")}
      ${th("Avg context tokens", "Average size of the code context given to the model.")}</tr>`;
    for (const r of s.retrieval) h += `<tr><td>${named(RETRIEVER_NAMES, r.mode)}</td><td class="num">${r.bugs}</td><td class="num">${r.hit1}${pct(r.hit1, r.bugs)}</td>
      <td class="num">${r.hit3}${pct(r.hit3, r.bugs)}</td><td class="num">${r.avgContextTokens}</td></tr>`;
    h += `</table></div><h2 class="section-gap">Retrieval by report type (top 3)</h2><div class="card"><table class="table">
      <tr>${th("Report type", "What the bug report contains, detected automatically.", false)}<th>Retriever</th><th class="num">Bugs</th><th class="num">Top 3</th></tr>`;
    for (const r of s.retrievalByReportType) h += `<tr><td>${named(REPORT_TYPES, r.reportType)}</td><td>${named(RETRIEVER_NAMES, r.mode)}</td><td class="num">${r.bugs}</td><td class="num">${r.hit3}${pct(r.hit3, r.bugs)}</td></tr>`;
    h += "</table></div>";
  }
  if (s.bugs.length) {
    h += `<h2 class="section-gap">Every bug</h2><div class="card"><table class="table"><tr><th>Run</th><th>Bug</th><th>Report</th>
      ${th("Type", "What the bug report contains: a stack trace, code names, or only natural language.", false)}
      ${th("Score", "Checked against the fixed version. Hover a score for its meaning.", false)}${th("Attempts", "Attempts used on this bug.")}</tr>`;
    for (const b of s.bugs) h += `<tr class="click" data-id="${esc(b.runId)}"><td class="muted">${runName(b.label)}</td><td>${esc(b.bugId)}</td><td>${esc(b.title || "")}</td>
      <td class="muted">${esc(b.reportType)}</td><td>${b.score === "REPRODUCED" ? '<span class="badge b-good">REPRODUCED</span>' : `<span class="badge b-bad">${esc(b.score.replace("_", " "))}</span>`} ${SCORE_TIPS[b.score] ? info(SCORE_TIPS[b.score]) : ""}
      ${b.validButRejected ? ' <span class="badge b-muted" title="the last test was valid but the symptom check rejected it">valid, rejected</span>' : ""}</td>
      <td class="num">${b.attempts}</td></tr>`;
    h += "</table></div>";
  }
  el.innerHTML = h;
  el.querySelectorAll("tr.click").forEach(tr => tr.onclick = e => { if (!e.target.closest(".info")) location.hash = "run/" + tr.dataset.id; });
}

// ---------- settings ----------
async function loadSettings() {
  settings = await api("/api/settings");
  $("#settings-note").textContent = settings.demoMode
    ? "Public demo: your API keys are kept only in this browser and sent with each run; the server never stores them."
    : "Local models (Docker Model Runner) are always available. Keys are saved on this machine (in the app's data volume), shown masked, and never logged.";
  const keys = localKeys();
  $("#providers").innerHTML = settings.providers.map(p => {
    const current = settings.demoMode ? (keys[p.id] ? "saved in this browser" : "") : (p.key || "");
    return `<div class="provider" data-p="${esc(p.id)}">
      <div><b>${esc(p.label)}</b><div class="muted" style="font-size:12px">${current ? esc(current) : "no key"}</div></div>
      <div>${p.id === "custom" ? `<input class="base" placeholder="Base URL, e.g. http://my-vllm:8000/v1" value="${esc(settings.customBaseUrl || "")}" style="margin-bottom:6px">` : ""}
        <input class="key" type="password" placeholder="API key" autocomplete="off"></div>
      <button class="save">Save</button><button class="remove">Remove</button></div>`;
  }).join("");
  document.querySelectorAll(".provider").forEach(row => {
    const p = row.dataset.p;
    row.querySelector(".save").onclick = async () => {
      const key = row.querySelector(".key").value.trim();
      const base = row.querySelector(".base") ? row.querySelector(".base").value.trim() : null;
      try {
        if (settings.demoMode) setLocalKey(p, key);
        else await api("/api/settings/keys/" + p, { method: "PUT", body: JSON.stringify({ key, baseUrl: base }) });
        await loadSettings(); loadModels();
      } catch (e) { alert(e.message); }
    };
    row.querySelector(".remove").onclick = async () => {
      if (settings.demoMode) setLocalKey(p, null);
      else await api("/api/settings/keys/" + p, { method: "DELETE" });
      await loadSettings(); loadModels();
    };
  });
}

// ---------- start ----------
(async () => {
  try { settings = await api("/api/settings"); } catch (_) { /* defaults */ }
  route();
  loadModels();
})();
