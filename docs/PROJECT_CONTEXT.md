# BugRepro: complete project context

> **For an LLM reading this file:** this is the single source of truth for the BugRepro project, written so you can
> understand, discuss, debug or extend it without seeing the code. File paths are relative to the repo root.
> Class names, endpoints, env variables, numbers and thresholds are copied from the code as of **2026-12-11**.
> When you change the code, check it against this file; when this file and the code disagree, the code wins.

---

## 1. What it is, in one paragraph

**BugRepro** turns a bug report into a **verified failing JUnit test**. You give it a public GitHub Java repo and an
issue (URL or pasted text). It builds the repo in a throwaway Docker sandbox, builds a **code graph** of the project,
retrieves the code relevant to the report (hybrid search + graph walk), and runs an **agent loop**: an LLM writes one
test method, BugRepro compiles and runs it, checks whether it fails *the way the report describes*, and feeds compiler
errors or test results back to the LLM, up to N attempts. The output is the test file, a `.patch`, and an
explanation. Nothing is written to the user's repo. It runs fully locally with a 7B model (Qwen2.5-Coder-7B via
Docker Model Runner), and also supports hosted models (OpenRouter, DeepSeek, Anthropic Claude, any
OpenAI-compatible endpoint).

**Why it matters:** "reproduce the bug first" is the first step of fixing it; a failing test turns a vague report into
something a developer (or an automated fixer) can work against. This is the research problem known as LIBRO
(ICSE 2023), done here with a small local model plus retrieval and a feedback loop.

**Who it's for / context:** a portfolio project for a fresher / ~1-year-experience Java developer's resume, built in
about 2 days. The only expected users are interviewers. Hence: **no login/auth and no rate limiting, by decision.**

---

## 2. Current status (2026-12-11)

| Area | Status |
|---|---|
| Pipeline (clone, build, index, retrieve, loop, verify) | Built, tested with the local model |
| Web UI (Reproduce, History, Results, Settings, run view with live progress) | Built, tested |
| CLI (`./bugrepro run/index/graph/models/eval/dataset`) | Built, tested |
| Benchmark (38 real bugs, single vs agent; retrieval experiment) | Done; numbers in §12 and `eval/RESULTS.md` |
| Unit tests | 45 pass + 1 end-to-end test (skipped unless `BUGREPRO_E2E=true`; passes when enabled) |
| OpenRouter | Tested with a real key: free `nvidia/nemotron-3-ultra-550b-a55b:free` reproduced demo bug 03 in 1 attempt |
| DeepSeek | Key valid, but the account has no balance (HTTP 402), so not tested end to end |
| Anthropic | Code written (official Java SDK), never tested with a real key |
| Gradle projects | Supported in code, **never tested on a real Gradle repo** |
| GitHub issue URL typed into the web UI | Fetching works (used by the benchmark); not yet tried through the UI |
| GitHub Actions CI | Workflow written; never run (nothing pushed yet) |
| Oracle Cloud public demo | Guide written (`deploy/oracle.md`); not deployed |
| Git | Pushed to https://github.com/Rajan093/BugRepro (`main`). `idea.md` and `docs/archive/` are private planning notes, git-ignored |
| README | Complete with measured results; CI badge points at Rajan093/BugRepro; demo GIF not recorded yet |

### Real open-bug check (2026-12-11, local 7B, through the web API)
`google/gson` issues **#3196** (java.time adapters leak `DateTimeException`) and **#3209** (float double-rounding)
were both marked REPRODUCED (89 s / attempt 2 and 32 s / attempt 1), but **both are false positives**:
#3196's test lets `DateTimeException` propagate, and after the fix Gson throws `JsonSyntaxException`, so the test still
fails (correct test: `assertThrows(JsonSyntaxException.class, …)`, which the prompt currently forbids); #3209's test
does `(float) reader.nextDouble()` itself instead of calling `new Gson().fromJson(…, float.class)`. The static call
graph can't see `Gson.fromJson → adapter.read` (dispatch through a registered `TypeAdapter`), so the entry path
pointed at `JsonReader.nextDouble()`. Getting there required three fixes (JDK fallback, `-fae`, accessible imports).

**Fixed the same day** (then the reproduction benchmark was re-run; retrieval unaffected): (a) "should throw X"
reports, (b) the "never runs the named code" check, (c) common JDK imports. Re-check: #3196 → correct reproduction
(try/fail/catch `JsonSyntaxException`), attempt 1, 24 s; #3209 → the re-implementing test was rejected 3 times,
honest NOT_REPRODUCED.

### Known gaps / next steps (in priority order)
1. **JDK 25 missing in the sandbox.** Projects on Java 22+ get JDK 21 and fail to build ("Repo couldn't be built").
   Fix: add `eclipse-temurin:25` to `docker/runner.Dockerfile`, map `v >= 22 → 25` in `ProjectPreparer.pickJdk`.
2. **Fuzzy exception-name matching** in `SymptomMatcher` (Defects4J Csv-6: report says `ArrayOutOfBoundsException`,
   real one is `ArrayIndexOutOfBoundsException`; a correct test was rejected). `Text.distance` (Levenshtein) exists.
3. **False positives (in-loop precision ~50%)**: the model asserts a wrong expected value; the test fails on buggy
   *and* fixed code. Ideas: ask the model to justify the expected value from the report; reject assertions whose
   expected value appears nowhere in the report when the report states one; run a second model as a judge.
4. **Inverted crash tests get weak feedback.** On demo 03 (2026-12-11, local 7B) the model wrapped the call in
   `assertThrows(NullPointerException.class, …)`, so the test passed on the buggy code. The PASSED feedback only says
   "bug not triggered" and the model never recovered in 5 attempts. Fix: when a PASSED test asserts the very exception
   the report says is the bug, say "your test expects the crash, so it passes on the buggy code; call the code
   directly and let the exception propagate". (Free Nemotron Ultra on OpenRouter reproduced it on attempt 1.)
5. Test Gradle on a real repo; record demo GIF.

---

## 3. Decisions log (what was decided and why)

| Topic | Decision | Reason |
|---|---|---|
| Language | Java 21 + Spring Boot 3.4.1, plain HTML/JS UI (no build step) | User is a Java developer; target repos are Java |
| Everything in Docker | Nothing installed on the host except Docker Desktop | User wanted a clean machine |
| Default model | Local **Qwen2.5-Coder-7B-Instruct Q4_K_M** (bartowski GGUF, single file) via Docker Model Runner, context 16384 | Free, private, no API keys needed |
| Embeddings | Local **nomic-embed-text-v1.5** (`huggingface.co/nomic-ai/nomic-embed-text-v1.5-gguf:Q8_0`, via Docker Model Runner), with `search_document:` / `search_query:` prefixes | Free, good for code+text |
| Hosted providers | local, DeepSeek, OpenRouter, Anthropic, custom OpenAI-compatible | Flexibility; keys added later in Settings |
| Retrieval | Code-graph RAG: stack trace + names + BM25 + embeddings (+ repo map) → RRF fusion → graph propagation → entry-path walk | Bug reports are often natural language with no method names |
| Data | Defects4J Commons CSV (all 16 active) + first 10 Commons CLI; 12 recent jsoup bugs (2025–26); `examples/library-service` demo | Small, fast, real; jsoup is after the model's training cutoff |
| Out of scope | The user's e-commerce / old projects ("off the track") | — |
| Output | A+B: show the test + Copy / Download `.java` / Download `.patch`; never write to the user's repo | Safe, simple |
| Concurrency | One run at a time, FIFO queue; batch = several issue URLs, one run each | A 16 GB laptop runs one 7B model |
| Persistence | SQLite run history (survives restart); keys in `settings.json` in a Docker volume | "Should survive refresh/restart" |
| Results page | Read-only view of benchmark results | Interviewers can see the measured numbers |
| Sandbox | Fresh container per run, **network disconnected before any generated test runs** | Generated code is untrusted |
| Auth / rate limit | **None** | Only interviewers will use it |
| Deploy | A) self-host with compose (localhost only), B) Oracle Cloud Always Free public demo; HF Spaces as backup | Free |
| Quality | Unit tests + E2E with a fake LLM + GitHub Actions + README with real numbers + demo GIF | Resume credibility |

---

## 4. Architecture

```
Browser (index.html + app.js)            CLI (./bugrepro …  = docker compose run app …)
        │  REST + SSE                                │
        ▼                                            ▼
┌──────────────────────── app container (bugrepro-app, Java 21, Spring Boot) ───────────────────────┐
│ web/  RunController, SettingsController, ResultsController, ExamplesController, RunService(queue) │
│ core/ Pipeline → ReproSession → AgentLoop → TestTemplate, SymptomMatcher, FailureReason            │
│ index/ CodeIndex (JavaParser graph), Bm25Index (Lucene), EmbeddingIndex                            │
│ retrieval/ ClueExtractor → Retriever → ContextBuilder/ContextPack                                  │
│ llm/  ProviderRegistry → Caching(Retrying(OpenAiCompatible | Anthropic))                           │
│ store/ RunStore (SQLite), SettingsStore (settings.json)                                            │
│ sandbox/ RunContainer (docker CLI via /var/run/docker.sock), ProjectPreparer, TestRunner           │
└───────────────┬─────────────────────────────────────────────┬──────────────────────────────────────┘
                │ docker run/exec/cp                          │ HTTP (OpenAI format)
                ▼                                             ▼
   Sandbox container per run (bugrepro-runner)     Docker Model Runner on the host
   JDK 8/11/17/21, Maven, Gradle 8.10.2,           http://host.docker.internal:12434/engines/v1
   JUnit console launcher, Defects4J (optional)    (or hosted: OpenRouter, DeepSeek, Anthropic, custom)
```

- The app container talks to the host's Docker daemon through the mounted socket and starts **sibling** sandbox
  containers (not docker-in-docker).
- Source code is **copied out** of the sandbox into a temp dir in the app container for indexing; tests are
  **written into** the sandbox and run there.

---

## 5. End-to-end pipeline (one run)

`web/RunService.submit` → queue → `core/Pipeline.run(RunRequest, EventSink)`:

1. **Validate** repo (demo allowlist), build the chat model (`ProviderRegistry.chatModel`), log a note if hosted.
2. **Load issue** (`issue-fetch` step): GitHub issue URL → `GitHubClient.fetchIssue` (title + body; optional
   `GITHUB_TOKEN`), or pasted text → `Issue.fromText` (first line = title).
3. **Start sandbox** `RunContainer.start(runId)` (`prepare` step): `docker run -d --memory 3g --cpus 2
   --pids-limit 2048` with Maven/Gradle cache volumes `bugrepro-m2`, `bugrepro-gradle`.
   - `examples/<name>` → copied in from `/app/examples/<name>`; otherwise `git clone` of the public repo.
4. **Prepare** `ProjectPreparer.prepare`: detect Maven/Gradle; detect Java version (`detectMavenJava` /
   `detectGradleJava`, default 17) → `pickJdk` (≤8→8, ≤11→11, ≤17→17, else 21). **JDK fallback**
   (`buildWithFallback`): the declared version is what the code *targets*, which can be lower than what the build
   needs (Gson targets 8 but its `.mvn/jvm.config` passes Java 9+ options), so when the build output matches
   `JDK_TOO_OLD` ("Unrecognized option: --add-", "invalid target release", "release version N not supported",
   "compiled by a more recent version", …) it retries with each newer JDK (8 → 11 → 17 → 21). Maven runs with
   **`-fae`** (fail at end): if at least one module produced a classpath, broken side modules (e.g. Gson's `test-jpms`)
   are skipped and logged instead of failing the run. Build with tests skipped
   (`MVN_SKIPS`: checkstyle, spotbugs, rat, enforcer, javadoc, gpg, japicmp, …); write the full test classpath to
   `.bugrepro-cp.txt` (Gradle: injected init script with a `bugreproClasspath` task; uses `./gradlew` if present);
   detect JUnit flavor from the classpath (`junit-jupiter`→5, `junit-4`→4, `junit-3`→3); revision = git HEAD or md5
   of the `.java` files.
5. **Cut the network**: `RunContainer.disconnectNetwork()` disconnects every network. Everything after this is offline.
6. **Index** (`ReproSession.index`): copy `src/main/java`, `src/test/java` (or detected dirs) out; build
   `CodeIndex` (classes, methods, call graph), `Bm25Index`, `EmbeddingIndex` (cached on disk by revision + model).
7. **Read issue** `ClueExtractor.extract(title, body)` → `Clues`.
8. **Retrieve** `Retriever.retrieve(clues, HYBRID_GRAPH)` → `RetrievalResult`; build `ContextPack` with token budget
   `min(max(modelContext/2, 4000), 16000)` (local 16384 → 8192; hosted assumed 64000 → 16000).
9. **Agent loop** `AgentLoop.run(...)` (§9).
10. **Result**: `RunResult` with verdict, reason, test code, test path, `repro.patch`, run command, attempts, tokens,
    timings, what the model saw (`contextText`), seeds, call path, example tests. Container removed (`docker rm -f`).

Errors: `SandboxException` → verdict `SETUP_ERROR`; any other exception → `ERROR`; both `status=FAILED`.
`FailureReason.of(result)` gives a short label (§10).

---

## 6. Code graph and indexing (`src/main/java/io/bugrepro/index/`)

- **`CodeIndex.build(List<SourceRoot>)`**: JavaParser 3.26.2 with symbol solver (reflection + JavaParser type
  solvers over the source roots). Symbol resolution for up to 2500 files; beyond that or on failure, **fallback
  matching by method name + argument count**.
  - `MethodNode`: id, name, signature, class FQCN, class simple name, start/end line, body, javadoc, string
    literals, `isConstructor`, `isTest`, `inTestFile`, visibility.
  - `ClassNode`: fqcn, simpleName, methodIds, javadoc, `inTestFile`, `isNested`, `fixture` (setUp/@Before code and
    fields of test classes), `source` (full source of test classes ≤ 40 lines, used for test helpers),
    `heavyTestSetup` (framework-booting tests), `extendsTestCase` (JUnit 3).
  - Edges: call edges in **both directions** (`callersOf`, `calleesOf`), plus **interface/abstract →
    implementation** edges so walks pass through interfaces.
  - Helpers: `isHub(id)` (very high fan-in methods are not expanded), `callableFromTest(m)` (public, non-test,
    reachable without private access), `classesBySimpleName`, `methodsNamed`, `productionMethods`, `testMethods`,
    `edgeCount`, `productionClassCount`.
- **`IdentifierSplitter`**: splits `camelCase`, `snake_case`, digits; `expandQuery` adds abbreviation synonyms
  (col ↔ column, idx ↔ index, str → string, msg → message, num ↔ number, blank ↔ empty, …).
- **`Bm25Index`** (Lucene 9.12.1, `EnglishAnalyzer` stemming): fields **name ×3, strings ×2, doc ×1, body ×0.4**;
  identifiers are split before indexing; `search(text, "prod"|"test", k)`.
- **`EmbeddingIndex.build(index, model, cacheDir, repoKey)`**: one vector per method (`search_document:` + signature,
  the split method name, javadoc, and source truncated to 900 chars; the embedder sends batches of 16 and truncates
  inputs to 1500 chars; vectors normalized). Queries: `search_query:` + report text truncated to 1400 chars; cached under `data/index-cache` keyed by repoKey + model id.
- `CodeGraphTools`: CLI `index` (stats) and `graph --who-calls X` / `--export file.graphml`.

---

## 7. Retrieval (`src/main/java/io/bugrepro/retrieval/`)

### 7.1 Clues (`ClueExtractor` → `Clues`)
Regexes extract: stack **frames** (`cls#method:line`), **exception types**, camelCase / dotted **code names**,
calls like `foo(…)`, **quoted inputs**, code blocks, **expected/actual** values, and **crash words** (crash, throws,
exception, NPE…). `fullText()` = title + body.

### 7.2 Report type (`ReportType`)
`STACK_TRACE` if a frame resolves to a project class; else `NAMES_CODE` if code names resolve; else
`NATURAL_LANGUAGE`.

### 7.3 Signals → fusion → graph (`Retriever`, mode `HYBRID_GRAPH`)
| Signal | How | RRF weight |
|---|---|---|
| stack | frames → method containing that line | 2.0 |
| names | `Class.method` matches, then bare method names, then top-5 BM25 methods of named classes | 1.5 |
| bm25 | top 30 production methods | 1.0 |
| embeddings | top 30 by cosine | 1.0 |
| repoMap | only when no stack, no names and top BM25 score < 8: the **local helper model** picks 2 classes from a one-line-per-class map (≤120 classes); their top-4 BM25 methods | 1.0 |

- **Reciprocal rank fusion**: `score += weight / (60 + rank + 1)`.
- **Propagation**: for the top 15 fused methods, spread `score × 0.5^distance × 0.5` to neighbours within 2 hops
  (callers + callees, skipping hubs and test code). Methods near several hits rise.
- **Seeds** = top 5 production methods.
- **Entry paths**: for the top 3 seeds, BFS **up the callers** (max 400 expansions) until a method a test can call
  (`callableFromTest`); the chain is shown as "call path; the first method is the one to call". Paths with more
  existing test callers are preferred.
  *Why walk up:* the buggy method is often private or deep; the test must enter through a public method.
- **Example tests**: existing tests that call the entry point (weight 3) or anything on the path/seeds (1), plus
  BM25 over tests; tests booting frameworks or longer than 40 lines are demoted; top 2 kept.
- Other modes (for the experiment only): `BM25_ONLY`, `EMBEDDING_ONLY`, `EMBEDDING_TOP1_NEIGHBOURS` (best embedding
  hit + its direct callers/callees; the user's idea).

### 7.4 Prompt context (`ContextBuilder` → `ContextPack.render()`)
Sections, in order, within the token budget (tokens ≈ chars/4):
1. `### Bug report`
2. `### How a test can reach the suspect code (call path; the first method is the one to call)`
3. `### Suspect code` (method bodies)
4. `### Methods you may call` (public signatures of involved classes)
5. `### How to create the objects these methods need` (constructors, factories; **implementations of
   interfaces/abstract types, test helpers first, with full source**)
6. `### Example test from this project (copy its setup and style)` (+ that class's fixture/setUp)
7. `### More related code` (added by `widen(n)` when a test PASSED)

Also carries: `targetPackage`, `targetClass`, `testRoot`, `junit`, `imports`, `entryHint`, `construction`.
Imports are only added for classes the test can access (public, not a private nested class): before 2026-12-11 a
private nested suspect class (Gson's `TypeAdapters.FloatAdapter`) was imported and every attempt failed to compile.

---

## 8. LLM layer (`src/main/java/io/bugrepro/llm/`)

- Model ids are `provider::model`, e.g. `local::huggingface.co/bartowski/qwen2.5-coder-7b-instruct-gguf:Q4_K_M`,
  `openrouter::nvidia/nemotron-3-ultra-550b-a55b:free`, `deepseek::deepseek-flash`, `anthropic::claude-opus-5-5`.
- **`ProviderRegistry`**: providers `local` (`BUGREPRO_LOCAL_LLM_URL`, default
  `http://host.docker.internal:12434/engines/v1`), `deepseek` (`https://api.deepseek.com/v1`), `openrouter`
  (`https://openrouter.ai/api/v1`), `anthropic`, `custom` (base URL from settings `custom.baseUrl`).
  - `listModels(keys)`: local always; others only with a key; ids containing "embed" hidden.
  - `chatModel(id, keys)` → `CachingChatModel(RetryingChatModel(base, 4 retries))`. Empty id → first local
    non-embedding model (`BUGREPRO_LOCAL_MODEL` overrides).
  - Context: local `BUGREPRO_LOCAL_CONTEXT` (default 16384); hosted assumed 64000.
  - `helperModel()` (repo map) is **always local** so it never costs money. `embedder()` is always local
    (`BUGREPRO_EMBED_MODEL` or first local model with "embed" in its id).
- **`OpenAiCompatibleChatModel`**: POST `/chat/completions`, `stream:false`, 10-min timeout. HTTP errors (and
  `{"error":…}` in a 200 body) become readable messages via `friendlyError(status, body)`: 401/403 key rejected,
  402 no credits, 404 model not available, 429 busy/rate-limited, 5xx provider error.
- **`AnthropicChatModel`**: official SDK `com.anthropic:anthropic-java:3.16.0`; for `claude-fable-5-2`,
  `claude-fable-5-1`, `claude-opus-5-5`, `claude-opus-5`, `claude-sonnet-5-5` it uses the beta endpoint with
  server-side fallbacks (`AnthropicBeta.SERVER_SIDE_FALLBACK_2026_07_01`); no temperature; `maxTokens ≥ 16000`;
  model list via `client.models().list().autoPager()`. Default Claude model: `claude-opus-5-5`.
- **`RetryingChatModel`**: retries `LlmException.retryable()` (status 0 = network, 429, ≥500) with backoff
  2s, 4s, 8s, 16s. 401/402/404 fail immediately.
- **`CachingChatModel`**: on-disk cache `data/llm-cache`, key = sha256(model id + options + messages). Makes
  benchmarks resumable/repeatable (agent attempt 1 = same prompt as single mode, so it's a cache hit).
- **`CodeExtractor`**: strips `<think>…</think>`, takes the largest ```` ```java ```` block (or the raw text).

---

## 9. Agent loop (`core/AgentLoop`), template and verifier

### 9.1 Loop
For attempt `n = 1..max` (`max` = 1 in SINGLE mode, else the user's value; default 5, allowed 1–10):
1. Prompt = system prompt (+ JUnit rule) and user message = `ContextPack.render()` + task + feedback.
2. `ChatOptions(maxTokens 1500, temperature = min(0.8, 0.2 × (n−1)))` → 0.0, 0.2, 0.4, 0.6, 0.8.
3. Extract code → `TestTemplate.wrap` → `TestRunner.run` (timeout 120 s).
4. `SymptomMatcher.judge`. If it matches, **re-run twice**; it must fail with the same exception type every time,
   else `FLAKY`. Stable → `REPRODUCED`, stop.
5. Otherwise outcome ∈ `COMPILE_ERROR`, `PASSED`, `NO_TESTS`, `TIMEOUT`, `WRONG_FAILURE`; build feedback; next attempt.
6. `LLM_ERROR` (provider error after retries) stops the loop.

**System prompt (verbatim rules):** reply with exactly one java code block; ONE test method (+ small private
helpers), no package/imports/class; must FAIL on the buggy code because of the bug and PASS once fixed; use only
classes/methods shown; reach suspect code through the call path; wrong result → assert the CORRECT expected value;
crash (throws but shouldn't) → let the exception propagate (no catch, no `assertThrows`, no `@Test(expected=…)`);
wrong exception (report expects a different one) → `assertThrows(Expected.class, …)` (JUnit 5) or
`try { …; fail(); } catch (Expected e) {}` (JUnit 3/4); call the project's own code, never re-create the buggy logic;
short, deterministic. Plus a JUnit 3/4/5 rule. When `Clues.expectedException` is set, the task text also says
"the report says the code should throw X…".

**Reached-code check:** `SymptomMatcher.namedProjectClasses(clues, index)` = production classes named in the report
(stack frames, `Class.method`, class names; exception classes excluded). Test runs use
`-Xlog:class+load=info:file=<workDir>/classes.txt:none` (Java 9+; skipped on JDK 8), and `TestRunner.loadedClasses`
reads the project classes loaded. If the report names classes and the failing test loaded none of them (or their
nested classes), the attempt is rejected as WRONG_FAILURE: "the test never runs X, where the report says the bug is;
call the project's code instead of re-creating its logic".

**Feedback by outcome:**
- `COMPILE_ERROR`: first 15 lines of javac output + `symbolHelp`: for "cannot find symbol" the nearest real
  classes/methods by Levenshtein distance; for "X is abstract; cannot be instantiated" the construction hints
  (implementations, test helpers with source); hints for shadowed project types and private access.
- `PASSED`: "did not trigger the bug", the report's quoted inputs, "assert the CORRECT behaviour"; context widened
  by 3 more related methods.
- `WRONG_FAILURE`: the failure type/message/trace + why it was rejected + "let <reported exception> propagate" or
  "fail on an assertion".
- `NO_TESTS`, `TIMEOUT`, `FLAKY`: short specific instructions.
- Always: the list of earlier attempts and the last attempt's code; "Tip: the simplest way in is to call
  <entryHint> directly…".

### 9.2 `TestTemplate`
Wraps the model's output into `public class <TargetClass>BugReproTest` in the target's package. Accepts a bare
method or a whole class. Fixes: lifecycle methods (`setUp`/`tearDown` get `@Before`/`@BeforeEach`/`@After`/
`@AfterEach` and are never marked `@Test`); removes `protected`, makes methods public; adds `@Test` to test-like
methods; adds `throws Exception`; strips `expected=`. Imports: JUnit base + `org.junit.*` or
`org.junit.jupiter.api.*`, `java.util.*`, `java.io.*`, `java.time.*`, `java.math.*`, `java.nio.charset.*`,
`java.util.function.*`, `java.util.stream.*` (on-demand imports never shadow project classes), the context's imports, the model's imports, deduped by simple
name.

### 9.3 `TestRunner`
- Compile: `$JAVA_HOME/bin/javac -nowarn -encoding UTF-8 -proc:none -cp "$(cat cpfile)" -d out Test.java`.
- JUnit 3/4: `org.junit.runner.JUnitCore` (JUnit 3: `junit.textui.TestRunner`); output parsed by
  `parseJUnit4Failure`.
- JUnit 5: `java -jar /opt/junit-console.jar execute --select-class … --reports-dir …`; XML parsed by
  `parseJupiterReport`.
- Runs via `docker exec -i <name> timeout --kill-after=10 N bash -s`.
- `TestResult(status COMPILE_ERROR|PASSED|FAILED|NO_TESTS|TIMEOUT, failureType, failureMessage, trace, output,
  millis)`.

### 9.4 `SymptomMatcher` (in-loop verdict, without the fix)
- Not FAILED → no match.
- Setup errors (`NoClassDefFoundError`, `NoSuchMethodError`, `ExceptionInInitializerError`, …) → no match.
- Assertion failure whose message looks like an exception expectation ("expected exception", "nothing was thrown",
  …) → no match (the model used assertThrows).
- Report names exception types → the failure type must be one of them **exactly** and must not originate in the
  test's own code (`origin()` walks the trace: first frame in the test → "test", in project code → "project").
- **Report expects a different exception X** (`Clues.expectedException`, from "should throw X" or an "Expected
  behavior" section naming X while "Actual behavior" names another): failing *with* X → no match; test source doesn't
  mention X → no match ("must assert that X is thrown"); assertion failure → match; another exception from project
  code (JUnit 4 try/catch(X) lets it escape) → match. Checked before the rules below.
- Otherwise an assertion failure matches; a crash in project code matches if the report uses crash words.

### 9.5 Benchmark verdict (with the fix): `BenchmarkRunner.score`
The final (or last) test runs on the **fixed** version: fails on buggy + **passes on fixed** → `REPRODUCED`;
claimed but also fails on fixed → `WRONG_REASON`; last outcome PASSED → `NOT_TRIGGERED`; never compiled →
`COMPILE_ERROR`; `SETUP_ERROR`; `ERROR` (e.g. LLM error). `validButRejected` = the last test was rejected in the loop
(WRONG_FAILURE/FLAKY) but would pass on the fixed version.

---

## 10. Failure labels (`core/FailureReason`)

Shown in History and the run page (with a hint on what to try). Order of checks: reason contains "git clone
failed" → **Couldn't clone the repo**; verdict SETUP_ERROR → **Repo couldn't be built**; reason starts with
"Interrupted" → **Interrupted**; then by the **last attempt's outcome**: LLM_ERROR → by HTTP status (**Rate
limited** 429, **No credits** 402, **API key rejected** 401/403, **Model not available** 404, **Provider error**
5xx, **Network error** no status, else **Model error**); COMPILE_ERROR → **Test didn't compile**; PASSED/NO_TESTS →
**Bug not triggered**; WRONG_FAILURE → **Failed for another reason**; TIMEOUT → **Test timed out**; FLAKY → **Flaky
test**; no attempts → **Couldn't read the issue** / **Error** / **No test produced**. Stored in the `failure`
column; old rows are backfilled at startup.

---

## 11. Data, storage, configuration

### 11.1 Storage
- `BUGREPRO_DATA` (default `data`, `/data` in Docker = volume `bugrepro-data`):
  - `bugrepro.db` (SQLite, WAL): table `runs(id, created_at, repo, issue, title, model, mode, status, verdict,
    set_name, bug_id, result_json, failure, reason)`, table `events(run_id, seq, json)` (SSE replay).
  - `settings.json` (permissions 600): API keys and `custom.baseUrl`. Keys fall back to env `<PROVIDER>_API_KEY`.
    Keys are **never logged or returned unmasked** (first 3 + last 4 characters, e.g. `sk-••••ab12`).
  - `llm-cache/`, `index-cache/`.
- `BUGREPRO_EVAL` (`/app/eval`, bind-mounted `./eval`): datasets, cached reports, results, logs.
- `BUGREPRO_EXAMPLES` (`/app/examples`, read-only mount of `./examples`).
- CLI output: `out/<runId>/` (test file, `repro.patch`, `context.md`).
- Run statuses: `QUEUED → RUNNING → DONE | FAILED`. Runs left RUNNING/QUEUED by a restart are marked FAILED /
  "Interrupted" at startup (`RunStore.failInterrupted`).

### 11.2 Environment variables
| Variable | Default | Meaning |
|---|---|---|
| `BUGREPRO_LOCAL_LLM_URL` | `http://host.docker.internal:12434/engines/v1` | Docker Model Runner (OpenAI API) |
| `BUGREPRO_LOCAL_MODEL` | first local chat model | Force the local chat model |
| `BUGREPRO_EMBED_MODEL` | first local model with "embed" | Force the embedding model |
| `BUGREPRO_LOCAL_CONTEXT` | 16384 | Local model context size |
| `BUGREPRO_RUNNER_IMAGE` | `bugrepro-runner:latest` | Sandbox image |
| `BUGREPRO_RUN_MEMORY` / `BUGREPRO_RUN_CPUS` | `3g` / `2` | Sandbox limits (demo: 4g) |
| `BUGREPRO_DEMO` | false | Public demo mode (keys stay in the browser, allowlist enforced, delete disabled) |
| `BUGREPRO_ALLOWED_REPOS` | empty | Comma list of allowed repo URLs (demo: jsoup) |
| `BUGREPRO_DATA` / `BUGREPRO_EVAL` / `BUGREPRO_EXAMPLES` | `data` / `eval` / `examples` | Paths |
| `GITHUB_TOKEN` | — | Optional; raises the GitHub API limit (60/h without). Put in `.env` (git-ignored), never in chat |
| `PORT` | 8080 | HTTP port (`application.properties`) |
| `BUGREPRO_E2E` | — | `true` enables the end-to-end test |

`src/main/resources/application.properties`: `server.port=${PORT:8080}`, banner off,
`spring.mvc.async.request-timeout=-1`, compression on. (It was misplaced under `src/main/java/resources/` until
2026-12-11 and therefore not loaded; moved.)

---

## 12. Evaluation and measured results

### 12.1 Datasets
- **Defects4J** (in the sandbox image at `/opt/defects4j`): Commons **CSV** all 16 active bugs + **CLI** first 10
  (Cli-6 is deprecated, so 1–5, 7–11). Reports fetched from Apache JIRA (`defects4j query -p X -q "report.url"`),
  cached in `eval/reports/` (4 retries).
  **Leak guards:** trigger test methods removed with JavaParser (`TriggerTestRemover`) and `.git` deleted before the
  agent sees the code; the fixed version is used only for scoring. Defects4J checkouts get
  `junit-4.12-hamcrest-1.3.jar` prepended when they only have JUnit 3.8.
- **GitHub recent** (`eval/datasets/github.json`): **jsoup** issues fixed in 2025–2026, after the model's training
  data. 15 candidates (`eval/add-github-set.sh`), **12 kept**: 2638, 2631, 2629, 2628, 2627, 2619, 2578, 2571, 2503,
  2476, 2475, 2397. Dropped: 2594 and 2573 (didn't build at the buggy commit), 2395 (fix commit no longer exists).
  Validation rule (`DatasetBuilder`): the fix's own tests fail before and pass after.
- **Demo** `examples/library-service` (JUnit 5, Java 17): 3 planted bugs, one per report style, **never in the
  numbers**:
  1. `01-overdue-shows-books-not-late.md` (natural language): `LibraryService.isOverdue` uses `||` instead of `&&`.
  2. `02-reservation-not-notified.md` (names code): `handOverToNextReservation` never calls
     `notifier.notifyMember`. (`Notifier` is an interface; `RecordingNotifier` test helper has field `sent`.)
  3. `03-fine-crash-for-unreturned-loan.md` (stack trace): `FineCalculator.daysLate` dereferences a null
     `getReturnedOn()` (NPE).
  All 3 reproduced with the local 7B; checked against hand-fixed code, **2 of 3 were genuine**: issue 02's test was
  a false positive (reserved the book for one member, expected another to be notified).

### 12.2 Reproduction results (local Qwen2.5-Coder-7B Q4_K_M, M1 Pro 16 GB, `--force` on final code, 2026-12-11)
| Set | Bugs | Single prompt | Agent loop (≤5) |
|---|---|---|---|
| Defects4J Commons CSV | 16 | 2 | **4** |
| Defects4J Commons CLI | 10 | 1 | 1 |
| jsoup 2025–26 | 12 | 1 | **3** |
| **Total** | **38** | **4 (11%)** | **8 (21%)** |

- Agent kept all 4 single-prompt successes (Csv-5, Csv-13, Cli-5, jsoup-2475) and added 4: Csv-4 and Csv-14 on
  attempt 2, jsoup-2476 on attempt 4, jsoup-2628 on attempt 5.
- Never-compiled tests: **8 single → 5 agent** (Csv-1, Cli-8 unclosed string literal, Cli-11 `new Parser()` on an
  abstract class, jsoup-2397 wrong `Parser` constructor, jsoup-2578 non-existent `Entities.escape` overload).
- In-loop precision (claims that were really right): agent CSV 50%, CLI 50%, jsoup 33.3%; single CSV 50%, CLI 50%,
  jsoup 14.3%. Valid but rejected: Csv-6 (agent), jsoup-2628 (single).
- Cost per bug: agent ~8.6–17.2k tokens, 66–120 s; single ~2.4–3.0k tokens, 36–74 s.
- Per bug (agent): CSV reproduced 4, 5, 13, 14; WRONG_REASON 2, 3, 6 (valid but rejected), 7, 8, 10, 15, 16;
  NOT_TRIGGERED 9, 11, 12; COMPILE_ERROR 1. CLI reproduced 5; WRONG_REASON 1, 3, 9, 10; NOT_TRIGGERED 2, 4, 7;
  COMPILE_ERROR 8, 11. jsoup reproduced 2475, 2476, 2628; WRONG_REASON 2503, 2571, 2619, 2627, 2631, 2638;
  NOT_TRIGGERED 2629; COMPILE_ERROR 2397, 2578.
- **Run-to-run variation.** The previous run (before the expected-exception, reached-code and JDK-import changes,
  which also changed the system prompt) got 6 / 10. CSV and CLI totals were identical. All of the drop was in
  jsoup: 2571 (single and agent) now expects a wrong value, 2578 (agent) never compiles, and 2628 (single) was a
  valid test rejected by the symptom check. The new reached-code and expected-exception checks **rejected nothing**
  in this run (grep of the log). Attempt 1 runs at temperature 0, so any prompt change changes the tests;
  ±1–2 bugs is noise at n=38.

### 12.2b Larger model (jsoup set only, 2026-12-11)
`./bugrepro eval --set github --mode agent --model openrouter::nvidia/nemotron-3-ultra-550b-a55b:free --attempts 3`
(free tier: 50 requests per day, so ≤3 attempts). **9/12 reproduced, in-loop precision 100%** (all 9 claims passed on the
fixed version), 1.1 attempts per success, ~8.5k tokens and 176 s per bug. Reproduced: 2475, 2476, 2503, 2571, 2619,
2627, 2628 (attempt 2), 2631, 2638. Missed: 2578 and 2629 COMPILE_ERROR, 2397 NOT_TRIGGERED.
- Harness fix found by this run: reasoning tokens count against `max_tokens`. At 1500, jsoup-2629 got an empty reply 3
  times (empty class → NO_TESTS). `AgentLoop.maxReplyTokens`: hosted 8000, local 1500 (local results unchanged).
  Test: `ReplyTokensTest`.
- First attempt crashed with exit 137: Docker (7.7 GB) ran out of memory when the bulwark stack (~2.4 GB) started
  alongside the app, the CLI JVM and the 3 GB sandbox. Resumed with the web app stopped. Runs are resumable.
- Caveat: the 2026 model may have seen these fixes (memorisation not ruled out).

### 12.3 Retrieval experiment (26 Defects4J bugs; "is the class the real fix changed in the top k?")
| Retriever | Top 1 | Top 3 | Avg context tokens |
|---|---|---|---|
| BM25 only | 12 | 22 | 2292 |
| Embeddings only | **15** | 22 | 2278 |
| Embedding top-1 + neighbours | **15** | 19 | 1993 |
| Hybrid + graph (BugRepro) | 13 | **23** | 2422 |

By report type (top 3, hybrid): names code 18/20, natural language 2/3, stack trace 3/3. Small sample, so it shows a
direction, not significance. The user's idea (top-1 + neighbours) is worst at top 3: a wrong first hit makes all its
neighbours wrong.

### 12.4 Failure analysis
- **Wrong expected values** (main false positive): e.g. Csv-10 expected `"x\n42"` where the fixed output is
  `"42\n"`. The UI warns: "Check the assertion before trusting it".
- **Exact exception-name check** rejected a correct test (Csv-6 typo in the report). jsoup-2628 single: report
  mentions an NPE, the valid test failed on an assertion instead, so it was rejected (the agent got it on attempt 5).
- **Not triggered**: mostly Commons CLI option-parsing combinations the model doesn't reconstruct.
- Comparison context: LIBRO (ICSE 2023) reported 33% on Defects4J with an older model and many samples per bug;
  background only, not like-for-like.

### 12.5 Running the evaluation
```bash
./eval/run-benchmarks.sh            # Csv (all) + Cli --limit 10 in single & agent; retrieval; github; table
./eval/run-benchmarks.sh --force    # redo finished bugs
./bugrepro eval table > eval/RESULTS.md
```
Results: `eval/results/<label>/<bugId>.json`, label = `<set>[-<pid>]-<mode>-<model-slug>`, e.g.
`defects4j-csv-agent-qwen2.5-coder-7b-instruct-gguf_q4_k_m`; retrieval in `eval/results/retrieval-<pid>/`. Logs in
`eval/logs/` (git-ignored). Resumable; benchmark runs are also stored in SQLite with `set_name`.

---

## 13. Interfaces

### 13.1 REST API (Spring, port 8080)
| Method & path | Purpose |
|---|---|
| `POST /api/runs` | Body `{repo, issues: [url…], issueText, model, mode: "agent"\|"single", attempts: 1–10, keys}` → `{ids: [...]}` (one run per issue URL). 400 with `{error}` on bad input |
| `GET /api/runs?limit=100&benchmarks=false` | History rows `{id, createdAt, repo, issue, title, model, mode, status, verdict, set, bugId, failure, reason}` |
| `GET /api/runs/{id}` | Full `RunResult` |
| `DELETE /api/runs/{id}` | Delete one finished, non-benchmark run (409 if running/benchmark, 403 in demo) |
| `DELETE /api/runs` | Delete all finished non-benchmark runs → `{deleted: n}` |
| `GET /api/runs/{id}/events` | SSE: replays stored events, then live. Types: `queued{position}`, `status`, `step{name,status,detail}` (names: issue-fetch, prepare, index, issue, retrieve, loop, error), `log{message}`, `attempt{n,outcome,summary,code,llmMillis,runMillis}`, `result{status,verdict,reason}` |
| `GET /api/runs/{id}/test.java`, `/repro.patch` | Downloads |
| `GET /api/settings` | `{demoMode, providers:[{id,label,key(masked)}], customBaseUrl}` |
| `PUT /api/settings/keys/{provider}`, `DELETE …` | Body `{key, baseUrl}`; providers deepseek, openrouter, anthropic, custom (baseUrl only for custom). 403 in demo mode |
| `POST /api/models` | Body = browser keys in demo mode, `{}` otherwise → `[{id, provider, label, remote}]` |
| `GET /api/results` | Benchmark summary: `runs`, `retrieval`, `retrievalByReportType`, `bugs` |
| `GET /api/examples/{name}/issues/{file}` | Demo issue text |

### 13.2 Web UI (`src/main/resources/static/`: `index.html`, `app.js`, `style.css`; ~620 lines, no framework)
- **Reproduce**: repo URL; demo buttons (natural-language report · report naming code · stack trace); radio "Issue
  URL(s)" (one per line, each its own run) / "Paste issue text"; **Model** dropdown grouped by provider
  (`<optgroup>`), OpenRouter shows only `:free` models unless "Show paid OpenRouter models" is ticked; **Mode** (Agent
  loop / Single prompt); **Max attempts** 1–10 (hidden for single); warning when the model is hosted.
- **Run view**: live steps, each attempt (outcome, summary, code, timings), result card (✅ Reproduced in N attempts +
  "Check the assertion before trusting it" warning, or ❌ Not reproduced: <failure label> + hint + reason + "what's
  missing"), Copy / Download .java / Download .patch, where to put the file, the command to run it, "How it got there"
  (report type, build, graph size, suspects, call path, example tests, signals, tokens, time) and "What the model saw".
- **History**: table with result badge, failure label + ⓘ (hint + full reason), ✕ delete per finished run, "Clear
  history" (both confirm; hidden in demo mode).
- **Results**: read-only benchmark tables with ⓘ tooltips on every column, readable run names ("Defects4J CSV ·
  agent loop" + model), retriever and report-type explanations, every-bug table linking to the run view.
- **Settings**: per-provider key fields (masked), custom base URL. In demo mode keys live only in the browser
  (`localStorage["bugrepro.keys"]`) and are sent with each run.
- Tooltips: `info(text)` renders a focusable ⓘ; one floating `#tip` element positioned on hover/focus.

### 13.3 CLI (`./bugrepro <cmd>` = `docker compose run --rm -T app <cmd>`)
- `run --repo <url|examples/name> (--issue <url> | --issue-file f | --issue-text t) [--model provider::model]
  [--mode agent|single] [--attempts N] [--out dir]` → writes `out/<runId>/` (test, `repro.patch`, `context.md`).
- `index --repo …` / `graph --repo … --who-calls Name | --export file.graphml`
- `models`: list model ids.
- `eval --project Csv|Cli [--bugs 1,3,5-8 | --limit N] [--mode agent|single] [--model …] [--attempts N] [--force]`
  (Defects4J), `eval --set github [--mode …] [--model …] [--force]`, `eval retrieval --project Csv|Cli [--limit N]`,
  `eval table` (markdown). Defaults: mode agent, attempts 5, model = default local.
- `dataset add --repo <url> --issue <n> --fix-commit <sha>` (validates and appends to `github.json`).

---

## 14. Docker, deploy, CI

- **`docker/runner.Dockerfile`** (sandbox): multi-stage copy of JDK 8/17/21 to `/opt/jdk/{8,17,21}`, base
  `eclipse-temurin:11-jdk-jammy` (`/opt/jdk/11` symlink), Maven at `/opt/maven`, Gradle 8.10.2 at `/opt/gradle`,
  `/opt/junit-console.jar` (1.11.4), Defects4J at `/opt/defects4j` behind `ARG WITH_DEFECTS4J=true` (CI and demo use
  false), `TZ=America/Los_Angeles` (Defects4J needs it), `CMD sleep infinity`. Works on ARM (verified on M1).
- **`docker/app.Dockerfile`**: build with `maven:3.9-eclipse-temurin-21`; docker CLI copied from `docker:27-cli`;
  `ENTRYPOINT java -XX:MaxRAMPercentage=60 -jar /app/bugrepro.jar`.
- **`docker-compose.yml`**: `app` on **`127.0.0.1:8080`** only (not reachable from the LAN, since there's no auth),
  `extra_hosts host.docker.internal:host-gateway`, volumes: docker.sock, `bugrepro-data:/data`, `./eval`,
  `./examples:ro`, `./out`. `runner` service has profile `build-only` (built, never started).
- **`docker-compose.demo.yml`** (overlay): port 80, `BUGREPRO_DEMO=true`, allowlist jsoup, 4g runs,
  `restart: unless-stopped`, runner without Defects4J.
- **Local setup**: Docker Desktop → `docker desktop enable model-runner --tcp=12434`; `docker model pull
  hf.co/bartowski/Qwen2.5-Coder-7B-Instruct-GGUF:Q4_K_M` and `hf.co/nomic-ai/nomic-embed-text-v1.5-GGUF:Q8_0`; `docker model configure
  --context-size 16384 <model>`; `docker compose build`; `docker compose up -d app`.
- **Deploy B**: `deploy/oracle.md` (Oracle A1.Flex 4 OCPU / 24 GB Ubuntu, firewall, Docker, `docker compose -f
  docker-compose.yml -f docker-compose.demo.yml up -d`).
- **CI** `.github/workflows/ci.yml`: ubuntu, Temurin 21 + Maven cache, build runner without Defects4J,
  `mvn -B test` with `BUGREPRO_E2E=true`.

---

## 15. Tests (`src/test/java/io/bugrepro/`)
`IdentifierSplitterTest`, `CodeIndexTest`, `ClueExtractorTest`, `RetrieverTest`, `TestTemplateTest` (incl. JUnit 3
style setUp under JUnit 4, `throws Exception`), `SymptomMatcherTest`, `TestRunnerParseTest`, `FailureReasonTest`,
`FriendlyErrorTest`, plus `TestFixtures` and `FakeChatModel`. **`EndToEndTest`** (needs Docker + runner image +
`BUGREPRO_E2E=true`): fake model first answers with a typo (`fineFour`) then a correct test; expects attempts
`COMPILE_ERROR` then `REPRODUCED`, and that prompt 2 contains "did not compile" and the real name "fineFor".
Run: `docker run --rm -v "$PWD":/w -v bugrepro-m2:/root/.m2 -w /w maven:3.9-eclipse-temurin-21 mvn -q -B test`.

---

## 16. Security model
- One fresh container per run; **network disconnected before generated code runs**; memory/CPU/PID/time limits;
  removed afterwards. The sandbox never sees API keys or history.
- Bug reports are untrusted input: they reach the model only as data; the model's only output is test code, which
  only runs in the sandbox.
- The user's repo is only read; results are handed back as files.
- Keys: masked in the UI and API, never logged; `settings.json` mode 600; `.env` git-ignored.
- Local mode binds to localhost only. Demo mode: repo allowlist, keys only in the visitor's browser, deletion off.
- Hosted models receive code snippets from the repo (the UI warns).

---

## 17. Problems hit during the build, and fixes (useful for debugging)
| Problem | Fix |
|---|---|
| `enable model-runner --tcp 12434` failed | needs `--tcp=12434` |
| Official Qwen GGUF is split in 3 files ("invalid split file name") | use bartowski single-file GGUF |
| Containers couldn't resolve `model-runner.docker.internal` | `extra_hosts: host.docker.internal:host-gateway` |
| Model instantiated the `Notifier` interface | construction hints (implementations, helpers) in context and compile feedback |
| Verifier accepted an assertThrows mismatch | `EXCEPTION_ASSERT` rule in SymptomMatcher |
| Template added `@Test` to `setUp`; model invented `notifier.getMessages()` | lifecycle detection, helper source in context, per-class fixtures, entry hint, rising temperature |
| `unreported exception IOException` | template adds `throws Exception` |
| "illegal combination of modifiers: public and protected" | remove `protected`, add `@Before` |
| Cli: `package org.junit does not exist` (only JUnit 3.8.1) | prepend Defects4J's junit-4.12-hamcrest jar |
| JIRA fetch flaky | 4 retries + cache |
| `docker compose run` swallowed heredoc stdin in a loop | `</dev/null` |
| UI port reachable from the LAN with no auth | bind `127.0.0.1:8080` |
| OpenRouter key field contained a URL | user re-entered an `sk-or-v1-…` key |
| Raw provider JSON shown to users | `friendlyError` + failure labels |
| Interrupted runs showed RUNNING forever | `get()` trusts status/verdict columns; "Interrupted" reason |
| `application.properties` not loaded | moved to `src/main/resources/` |
| Gson: JDK 8 chosen, build needs 9+ (`--add-exports`) | retry with newer JDKs on JDK-too-old errors |
| Gson: side module `test-jpms` failed, whole run failed | Maven `-fae`, use modules that built |
| Gson: private nested suspect class imported, 5/5 compile errors | import only accessible classes |

---

## 18. Repository layout
```
pom.xml                         Spring Boot 3.4.1, Java 21; javaparser-symbol-solver-core 3.26.2; lucene 9.12.1;
                                sqlite-jdbc 3.47.1.0; anthropic-java 3.16.0; finalName bugrepro
bugrepro                        CLI wrapper script
docker/ app.Dockerfile, runner.Dockerfile
docker-compose.yml, docker-compose.demo.yml
deploy/oracle.md
.github/workflows/ci.yml        (.github/modernize/ is from a VS Code extension, self-ignored, not part of the project)
src/main/java/io/bugrepro/
  BugReproApplication           CLI dispatch or Spring start; silences a Lucene vectorization warning
  cli/Cli
  core/ AppContext, Pipeline, ReproSession, AgentLoop, TestTemplate, SymptomMatcher, FailureReason, RunResult,
        AttemptRecord, EventSink, PatchBuilder, CodeGraphTools
  index/ CodeIndex, MethodNode, ClassNode, Bm25Index, EmbeddingIndex, IdentifierSplitter, Scored
  retrieval/ ClueExtractor, Clues, ReportType, Retriever, RetrievalResult, ContextBuilder, ContextPack
  llm/ ProviderRegistry, ChatModel, OpenAiCompatibleChatModel, AnthropicChatModel, RetryingChatModel,
       CachingChatModel, OpenAiCompatibleEmbedder, EmbeddingModel, CodeExtractor, ChatMessage/Options/Result,
       LlmException
  sandbox/ RunContainer, ProjectPreparer, ProjectInfo, TestRunner, TestResult, SandboxException
  store/ RunStore, SettingsStore
  github/ GitHubClient, Issue
  eval/ BenchmarkRunner, RetrievalEval, ResultsSummary, ReportFetcher, TriggerTestRemover, DatasetBuilder, DatasetEntry
  web/ WebConfig, RunService, RunController, SettingsController, ResultsController, ExamplesController
  util/ Shell, ExecResult, Text, Json
src/main/resources/ application.properties, static/{index.html, app.js, style.css}
src/test/java/io/bugrepro/      (see §15)
examples/library-service/       demo project + issues/
eval/ run-benchmarks.sh, add-github-set.sh, datasets/github.json, reports/, results/, RESULTS.md
idea.md                         full build spec; docs/archive/idea-v1.md = original idea
README.md                       public-facing description with results
```
Size: ~5,900 lines of Java (main), ~550 lines of tests, ~620 lines of UI.

---

## 19. Glossary
- **Reproduced (benchmark)**: fails on the buggy version and passes on the fixed version.
- **Reproduced (in the loop / UI)**: fails the way the report describes, 3 times in a row. Not proof without the fix.
- **In-loop precision**: of the in-loop "reproduced" claims, the share that are real (checked against the fix).
- **Wrong reason**: fails on buggy *and* fixed. **Not triggered**: passes on buggy. **Valid but rejected**: the loop
  rejected a test that is actually correct.
- **Single prompt**: one attempt, same model and context, no feedback (LIBRO-style baseline). **Agent loop**: retries
  with compiler/test feedback.
- **Seed**: a top-ranked suspect method. **Entry path**: caller chain from a seed up to a method a test can call.
  **Hub**: a method with so many callers that walking through it adds noise.
- **RRF**: reciprocal rank fusion, combining ranked lists by `Σ weight/(60+rank)`.
- **Repo map**: one line per class shown to the local helper model when the report names no code.
- **Docker Model Runner**: Docker Desktop's built-in local LLM server with an OpenAI-compatible API.

---

## 20. Pitch (for interviews)
"BugRepro reads a bug report and produces a JUnit test that fails because of that bug, running a 7B model on a
laptop. It builds a call graph of the repo with JavaParser, finds the suspect code with hybrid search plus a graph
walk to a public entry point, and runs a generate-compile-run-check loop in an offline Docker sandbox. On 38 real
bugs (Defects4J and post-training jsoup bugs) the loop reproduced twice as many bugs as a single prompt with a
local 7B model, and with a large hosted model it reproduced 9 of 12 recent jsoup bugs, every claim confirmed by the
real fix. I also measured its weak spot: half or more of its own 'reproduced' claims were
wrong-expected-value tests, which the benchmark exposes by running every test against the fixed version."
