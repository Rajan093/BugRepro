# BugRepro

**Turns bug reports into verified failing tests.**

![CI](https://github.com/Rajan093/BugRepro/actions/workflows/ci.yml/badge.svg)

Before anyone can fix a bug, someone has to reproduce it, and that often takes longer than the fix.
BugRepro reads a bug report, finds the relevant code in a Java repository, writes a JUnit test, runs it in a sandbox,
and keeps adjusting until the test fails **because of the bug**. It runs fully on a laptop with a local 7B model.

> A verification layer for AI-generated fixes: a proven failing test is what makes any fix, human or AI, checkable.

**Results:** with a large hosted model (Nemotron Ultra 550B, free on OpenRouter), BugRepro reproduced **9 of 12 real jsoup
bugs fixed in 2025–2026**, and every one of its claims was confirmed against the real fix. A local 7B model on a laptop
reproduces **twice as many bugs with the agent loop as with a single prompt**. [Details](#results)

<!-- Demo GIF: record with Kap (paste URLs -> live attempts -> failing test) and save as docs/demo.gif -->

---

## What you get

Paste a public GitHub repo and an issue (or the issue text). BugRepro:

1. clones and builds the repo in a **fresh sandbox container**, then **cuts its network**,
2. builds a **code graph** of the project (JavaParser: calls, inheritance, which tests call what),
3. finds the code the report is about and **how a test can reach it**,
4. asks the model for **one test method**, compiles and runs it, reads the result, and retries with targeted feedback (up to 5 attempts),
5. gives you the test: **Copy**, **Download .java**, or **Download .patch** (`git apply repro.patch`). Nothing is written to your repo.

If it can't reproduce the bug, it says what the report is missing (an example input, the expected result, ...).

## How it works

```
bug report ──► clue extraction ──► code-graph retrieval ──► agent loop ──────────────────► verified test
               (regex, no LLM)     stack trace  ┐            write ONE test method (LLM)      or "not reproduced
               frames, exceptions  BM25 (Lucene) ├─ fuse ──►  wrap in class template           + what's missing"
               code names, inputs  embeddings   │  (RRF)     compile + run (sandbox, offline)
               expected/actual     repo map     ┘   │        check: right failure?
                                                    ▼        feedback + targeted retrieval
                                          graph walk: callers up to a
                                          public entry point + tests that use it
```

**Why a code graph?** Keyword search and embeddings find *where* the bug probably is. A reproduction test also
needs to know *how to get there*: bugs often sit in private methods a test can't call. The graph walks callers
upward from the suspect method until it reaches a method a test can call, then finds existing tests that already
use that method as a working example.

```
✅ test calls     FineCalculator.fineFor(loan, today)      (public: the way in)
❌ can't call       └─ FineCalculator.daysLate(...)        (private) 🐞 bug is here
```

**Why it works with a small local model:**
- no LLM tool calling (the part small models are worst at): plain code does retrieval and the loop,
- small context (≈1–2k tokens): the report, the call path, suspect code, callable signatures, one example test,
  and how to construct the objects the code needs (interfaces → existing implementations or test helpers),
- the model writes one method; BugRepro wraps it in a class with the right package, imports and JUnit version,
- compile errors come back with the nearest real symbol names from the index (`withHeaders` → did you mean `withHeader`?).

**When is a test accepted?** It must fail with the reported symptom: the exception type named in the report (thrown
from project code, not by the test itself), otherwise an assertion failure. Tests that fail on setup errors, on an
`assertThrows` mismatch, or not every time (run 3×) are rejected. In benchmarks the test must **also pass on the fixed
version**, which is how the false positives this check can't catch are measured.

## Quick start

Needs only **Docker Desktop** (macOS with Apple Silicon recommended for the local model).

```bash
# 1. Local model runner + models (once)
docker desktop enable model-runner --tcp=12434
docker model pull hf.co/bartowski/Qwen2.5-Coder-7B-Instruct-GGUF:Q4_K_M
docker model pull hf.co/nomic-ai/nomic-embed-text-v1.5-GGUF:Q8_0
docker model configure --context-size 16384 hf.co/bartowski/qwen2.5-coder-7b-instruct-gguf:Q4_K_M

# 2. Images (the sandbox image downloads Defects4J; ~10 minutes the first time)
docker compose --profile build-only build runner
docker compose build app

# 3. Web UI on http://localhost:8080
docker compose up -d app
```

Try the bundled demo project from the UI (the three "demo project" links), or from the CLI:

```bash
./bugrepro run --repo examples/library-service \
  --issue-file examples/library-service/issues/03-fine-crash-for-unreturned-loan.md

./bugrepro run --repo https://github.com/owner/repo --issue https://github.com/owner/repo/issues/123
```

Other commands: `./bugrepro index|graph|models|eval|dataset` (run `./bugrepro help`).
`./bugrepro graph --repo <url> --who-calls Class.method --export graph.graphml` prints the callers tree and writes the graph for Gephi/yEd.

### Hosted models

Local models are always listed. In **Settings**, add a DeepSeek, OpenRouter, Anthropic (Claude) or any
OpenAI-compatible key; that provider's models then appear in the model list. Keys are saved only in the app's data
volume, shown masked, and never logged. The UI warns when a model is hosted, because code snippets are then sent
to that provider. Embeddings and the repo-map helper always stay local.

## Results

Measured with the local **Qwen2.5-Coder-7B** model (Q4_K_M) on an M1 Pro, 16 GB.
Every number comes from `eval/run-benchmarks.sh`; the per-bug JSON files are in `eval/results/` and browsable on the
**Results** page. A bug counts as reproduced only if the test **fails on the buggy version and passes on the fixed
version**.

### Reproduction (38 real bugs)

| Set | Bugs | Single prompt | Agent loop (≤5 attempts) |
|---|---|---|---|
| Defects4J Commons CSV | 16 | 2 | **4** |
| Defects4J Commons CLI | 10 | 1 | 1 |
| jsoup, fixed 2025–2026 | 12 | 1 | **3** |
| **Total** | **38** | **4 (11%)** | **8 (21%)** |

- The loop kept all 4 single-prompt successes and added 4 more after compiler or test feedback: Csv-4 and Csv-14 on
  attempt 2, jsoup-2476 on attempt 4, jsoup-2628 on attempt 5.
- Tests that never compiled: **8 with a single prompt, 5 with the loop** (compiler errors go back to the model with
  the nearest real symbols and construction hints).
- The jsoup bugs were fixed after the model's training data and the success rate is similar (3/12 vs 5/26), so these
  aren't memorised answers.
- Cost per bug with the agent: about 9–17k tokens and 1–2 minutes on a laptop.
- **Results move by a few bugs between runs.** An earlier run of the same benchmark got 6 and 10. That run used
  a slightly different system prompt, so the model wrote different tests. The difference is all in jsoup: on 2571 the
  new test expected a wrong value, and on 2578 the model kept calling a method that doesn't exist. The stricter
  checks added since (below) rejected nothing in this run. With 38 bugs, a difference of 1–2 bugs is noise.

### With a larger model (jsoup set, 12 bugs)

| Model | Reproduced | Claims confirmed by the real fix | Attempts per success | Time per bug |
|---|---|---|---|---|
| Qwen2.5-Coder-7B, local (≤5 attempts) | 3 | 33% | 3.3 | 82 s |
| **Nemotron 3 Ultra 550B**, OpenRouter free tier (≤3 attempts) | **9** | **100%** | 1.1 | 176 s |

- Same pipeline, same retrieval and same checks; only the model changes, through Settings.
- 8 of the 9 were reproduced on the first attempt. The 3 misses: two tests that never compiled (jsoup-2578, 2629)
  and one that never triggered the bug (2397).
- The larger model was capped at 3 attempts to stay inside the free tier's 50 requests per day.
- This run also exposed a BugRepro bug. Nemotron is a reasoning model, and its thinking counts toward the reply-length
  limit. At the old 1,500-token limit it sometimes returned no code at all. Hosted models now get 8,000 tokens; the
  local model keeps 1,500.
- Caveat: these bugs were fixed after the 7B model's training data, but possibly not after a 2026 model's, so the
  large-model result may include some memorisation.

### Where it goes wrong

**Half or more of the "reproduced" claims are false (in-loop precision 33–50% with the agent).** Without the fix, the agent can only
check that the test fails with the reported symptom. The most common false positive is a test that asserts a wrong
expected value: it fails on the buggy code, so it looks right, but it also fails on the fixed code. Example: on Csv-10
the model expected `"x\n42"` for output that is really `"42\n"` once fixed. The same happened in the demo project
(issue 02: the test reserved the book for one member and expected another to be notified). The benchmark catches these
because it also runs every accepted test against the fixed version. A user without the fix can't, so the UI tells them to check
the assertion before trusting a result.

**Correct tests are sometimes rejected (one per run).** Csv-6: the JIRA report says `ArrayOutOfBoundsException`, a
typo for `ArrayIndexOutOfBoundsException`, and the exact-name check refused the correct test. Fuzzy exception-name
matching is the obvious next fix. jsoup-2628 (single prompt): the report mentions a `NullPointerException`, the test
failed on a wrong-state assertion instead, and the check refused it even though it was valid. The agent loop
reproduced the same bug with the exception on attempt 5.

**Two checks against fake successes** (found by trying recent Gson issues in the UI, not in the benchmark):
- *"Should throw X instead of Y" reports.* A test that lets the current exception Y escape fails today and will
  still fail after the fix. BugRepro detects this kind of report and only accepts a test that expects X.
- *Tests that re-create the bug.* The model sometimes copied the buggy logic into the test (e.g. computing
  `(float) reader.nextDouble()` itself). BugRepro now records which project classes the test actually loaded
  (`-Xlog:class+load`). If none of the classes the report names was loaded, the test is rejected.

**Not triggered (most CLI misses):** the test compiles and passes because it doesn't hit the buggy path. Commons
CLI reports often describe option-parsing combinations the model doesn't reconstruct.

### Retrieval: is the class the real fix changed among the results? (26 Defects4J bugs)

| Retriever | Top 1 | Top 3 |
|---|---|---|
| BM25 only | 12 | 22 |
| Embeddings only | **15** | 22 |
| Embedding top-1 + its graph neighbours | **15** | 19 |
| Hybrid (stack trace + names + BM25 + embeddings, RRF) + graph walk | 13 | **23** |

The hybrid ranking is best where it matters: the top 3 is what goes into the prompt. Embeddings alone put the right
class first most often. Expanding only the single best embedding hit through the graph does worst, because when that
first hit is wrong, all its neighbours are wrong too. With 26 bugs these differences are small: they show a direction,
not a significant result.

Full tables, including the per-report-type split: [eval/RESULTS.md](eval/RESULTS.md).

## Benchmarks

| Set | What | Size |
|---|---|---|
| Defects4J | Commons CSV (all active bugs) + first 10 Commons CLI bugs, real bug reports from Apache JIRA | 26 bugs |
| GitHub recent | jsoup bugs closed in 2025–2026 (after the model's training data), each validated: the fix's own tests fail before and pass after. 15 candidates, 12 kept (2 didn't build at the buggy commit, 1 fix commit no longer exists) | 12 bugs |
| `examples/library-service` | 3 planted bugs, one per report style (natural language, names code, stack trace) | demos and development only, never in the numbers |

**Leak guards.** Defects4J's buggy checkout already contains the developer's test that exposes the bug: those test
methods are removed (and `.git` deleted) before the agent sees anything. For the GitHub set the buggy commit simply
predates the fix's tests. The fixed version is used only for scoring.

**Comparisons.** Single prompt (one attempt, same model, same context; a LIBRO-style baseline) vs the agent loop.
Retrieval is evaluated offline: does each retriever rank the class the real fix changed in its top 1 / top 3?
LIBRO (ICSE 2023) reported 33% on Defects4J with an older model and many samples per bug; that's background only, not
a like-for-like comparison.

```bash
./eval/run-benchmarks.sh          # resumable; --force redoes finished bugs
./bugrepro eval table             # markdown tables
```

## Security

- One fresh container per run: no access to keys or history, **network disconnected before any generated test runs**,
  CPU/memory/process/time limits, removed afterwards.
- Your repo is only read; the test is handed back as a file or patch.
- Bug reports are untrusted input: they go to the model only as data, and the model can only produce test code,
  which only ever runs inside the sandbox.
- Public demo mode: allowlisted repos only, and visitors' keys stay in their browser.

## Deploy

- **Self-host:** `docker compose up -d app` (above).
- **Public demo on Oracle Cloud Always Free:** see [deploy/oracle.md](deploy/oracle.md) (`docker-compose.demo.yml`).

## Project layout

```
src/main/java/io/bugrepro/
  core/       Pipeline, ReproSession, AgentLoop, TestTemplate, SymptomMatcher
  index/      CodeIndex (JavaParser code graph), Bm25Index (Lucene), EmbeddingIndex
  retrieval/  ClueExtractor, Retriever (signals, RRF fusion, graph walk), ContextPack
  llm/        OpenAI-compatible + Anthropic clients, retry and cache wrappers, provider registry
  sandbox/    RunContainer, ProjectPreparer (Maven/Gradle/Defects4J), TestRunner
  eval/       BenchmarkRunner, RetrievalEval, DatasetBuilder, ResultsSummary
  web/, cli/  Spring Boot API + plain HTML/JS UI, command line
docker/       app and sandbox images
examples/     demo project with planted bugs
eval/         datasets, cached reports, results, scripts
```

## Limitations

- Java only (Maven and Gradle). Repos whose tests need a database or other services can't run in the offline sandbox
  and are reported as setup errors.
- Without the fix, "fails with the reported symptom" is a heuristic: a test with a logic error can still fail the
  right way. The benchmark measures how often that happens (in-loop precision).
- A 7B model's absolute numbers are modest; the design is aimed at making a small model useful, and bigger models plug
  in through Settings.
