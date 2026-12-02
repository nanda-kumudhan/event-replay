# Engine reference

The executable JSON examples keep stdout machine-readable. Their concise progress,
delivery and invariant summaries go to stderr, so `> report.json` remains safe.
`COMPLETED` describes HTTP execution, not a passing business check. Inconclusive
checks and unverified reductions are labelled explicitly. Full evidence remains
in the JSON; terminal summaries bound long text and list at most eight failed
or unattempted delivery details. No packaged CLI or terminal framework is added.

## Local toolchain

Use an existing OpenJDK 21/Maven 3.9+ installation. On this development checkout,
ignored local tools can be selected without changing system packages:

```bash
export JAVA_HOME="$PWD/.tools/jdk-21"
export PATH="$JAVA_HOME/bin:$PWD/.tools/maven/bin:$PATH"
mvn --version
```

Add `-Dmaven.repo.local="$PWD/.tools/m2"` to use the existing project-local Maven
cache. Use an absolute path for the separate sample project. Rootless Testcontainers
configuration is in the [sample guide](../samples/order-service/README.md); its
JUnit extension closes disposable containers even with Ryuk disabled.

## Events and scenarios

`Event` contains a UUID `eventId`, non-blank `type`, caller-supplied `Instant` and string-keyed `payload`. Business IDs belong in the payload. Record equality compares all fields, including numeric types and decimal scale; an event ID alone does not imply equal contents. IDs need not be globally unique at construction.

Payload maps/lists are recursively copied into unmodifiable containers. Supported scalars are strings, booleans, null, standard immutable integer/decimal types and finite floats/doubles. Arrays, sets, arbitrary objects, numeric subclasses and cycles are rejected. Keep input containers stable during construction. Programmatic payloads have no depth/size limit and do not undergo business-schema validation. Missing envelope fields throw `NullPointerException`; invalid content throws `IllegalArgumentException`.

A minimal scenario:

```yaml
name: fictional order
seed: 42
events:
  - eventId: "00000000-0000-4000-8000-000000000001"
    type: order.created
    timestamp: "2026-01-01T12:00:00Z"
    payload: {orderId: order-demo-001}
mutations:
  shuffle: false
  duplicateCount: 0
  maxDelayMillis: 0
invariants: [orders.payment-consistent]
```

All fields are required. Names are non-blank and at most 128 characters; seeds are signed 64-bit integers; events and invariant references are non-empty lists. Timestamps require `Z` or an explicit offset. References start with a letter and contain letters, digits, `.`, `_` or `-`, up to 128 characters. Loading checks syntax, not registration or business rules. Repeated event IDs are allowed for duplicate delivery.

`duplicateCount` is the total number of extra deliveries (0–100), not a per-event multiplier. `maxDelayMillis` bounds each inter-delivery gap (0–60000); `shuffle` is a boolean. Strings are not coerced to numbers/booleans.

`ScenarioLoader.load(path)` accepts one UTF-8 mapping, at most 1 MiB, 32 nesting levels, 65,536 characters per scalar, 128 characters per number and 50,000 YAML parser events. Unknown configuration fields, duplicate/non-string/complex keys, tags, anchors, aliases, merge keys and multiple documents are rejected. Payload property names remain inert data; no polymorphic class loading or expression execution is enabled. Invalid input raises `ScenarioValidationException` with a field or source location where available; file access errors remain `IOException`.

## Generation and saved plans

`SequenceGenerator.generate(scenario)` uses a fresh seeded `java.util.Random` and version `java-random-v1`:

1. Copy originals in order; select extra deliveries uniformly from the original sequence with replacement.
2. If enabled, apply descending Fisher–Yates to originals and copies.
3. Set the first offset to zero, then add inclusive random gaps. Zero gaps consume no random draw.

Changing mutation order or random draws requires a new generator version. Java's specified 48-bit LCG reproduces plans for equal seeds/call sequences; different seeds can still coincide, including equal low 48 bits. Generation never sleeps or consults clocks, random UUIDs or map order. Event timestamps remain business data.

An `ExecutionPlan` stores name, seed, generator version, mutations, full source events, deliveries and invariant references. Each delivery has a final position, source index, occurrence number and absolute offset. Occurrence zero is original; `(sourceEventIndex, occurrence)` identifies a delivery independently of UUID or position. Validation checks references, positions, unique occurrence pairs, original preservation and timing.

Plans allow at most 10,000 deliveries and 24 hours of cumulative offsets. The worst-case duration `(count - 1) * maxDelayMillis` is checked before allocation, with checked arithmetic. The generator rejects a configuration exceeding that bound even if one seed might yield shorter gaps.

For `examples/order-payment.yaml`, seed 42 gives source indices `[0, 1, 1]`, occurrences `[0, 0, 1]` and offsets `[0, 63, 98]` ms. `src/test/resources/generation/seed-42-deliveries.json` freezes a separate shuffled two-copy case. JSON output sorts payload keys and preserves decimal scale on round trip.

Prepare `target/runtime-classpath.txt` using the README command. Print a plan with an optional seed override:

```bash
java -cp "target/classes:$(cat target/runtime-classpath.txt)" \
  io.eventreplay.example.SequenceGenerationExample examples/order-payment.yaml 4096
```

## HTTP execution

Start the [correct sample service](../samples/order-service/README.md) with fresh isolated state, then generate once and replay the saved file:

```bash
java -cp "target/classes:$(cat target/runtime-classpath.txt)" \
  io.eventreplay.example.SequenceGenerationExample examples/order-payment-capture.yaml \
  > target/capture-plan.json
java -cp "target/classes:$(cat target/runtime-classpath.txt)" \
  io.eventreplay.example.PlanExecutionExample target/capture-plan.json \
  http://127.0.0.1:8080/events > target/capture-report.json
curl --fail --silent http://127.0.0.1:8080/orders/order-demo-001
curl --fail --silent http://127.0.0.1:8080/payments/payment-demo-001
```

An optional third argument sets the overall timeout in milliseconds. The example prints reports for partial executions too: inspect statuses rather than relying on its exit code. Saved JSON is limited to 8 MiB. Shared Jackson settings reject unknown/missing fields, duplicate keys, trailing data, null primitives, nesting above 64, numbers above 128 characters and strings above 1 MiB.

The capture fixture has source references `[0, 1, 2, 2]` at `[0, 45, 45, 74]` ms. On fresh correct state, four 200 receipts include a duplicate capture; the order is `PAID`, payment `CAPTURED`, both captured amounts 12.50 GBP. The original two-event scenario ends at authorisation. The out-of-order fixture on separate fresh state sends capture, authorisation, creation: `[404, 404, 200]`, order `CREATED`, no payment. Replay the same saved file against a second fresh database to compare business outcomes; timings need not match.

`HttpEventTransport` accepts only explicitly configured numeric loopback HTTP targets (`127.0.0.1` or `[::1]`), not scenario-controlled URLs. Hostnames, user information, query strings and fragments are rejected. Requests bypass proxies, disable redirects and use one HTTP/1.1 POST attempt. Leave `jdk.httpclient.enableAllMethodRetry` absent/false for the JVM lifetime; enabled retry is refused. An uncertain POST is never retried.

Requests are limited to 1 MiB; streaming response capture is bounded to at most 8192 bytes even without content length. The request budget includes serialisation, connection, headers and body. Timeout/interruption cancels the exchange but cannot prove the server did not process it. Close caller-owned transports.

`PlanExecutor.execute` consumes saved occurrences without regeneration. It waits for absolute offsets on a monotonic clock, sends one event, then waits for its result. Slow requests make later deliveries late; no extra relative delay is added. Reports include planned milliseconds and actual start/finish nanoseconds. Tests inject `ExecutionTiming` for clock/wait control.

HTTP 2xx means transport success; other responses are rejection, and execution continues. Transport failure, timeout or interruption stops later attempts, marked `NOT_ATTEMPTED`. `COMPLETED` means all occurrences received responses, including rejections; it does not prove business correctness. Interrupt status and uncertain delivery are retained.

Default connect/request/overall budgets are 2 s / 5 s / 1 minute; maxima are 5 minutes / 5 minutes / 2 days. Each request is capped by the remaining overall budget. At most 10,000 deliveries are allowed. Captured text has a 1 MiB aggregate character threshold; the final body can exceed it by at most 8191 characters before later deliveries are skipped. Custom transports must honour budgets and interruption.

## Invariant evaluation

`Invariant<S>` checks application-specific state through explicit registration. Unknown references reject the run before delivery. `InvariantExecutor` executes the plan, inspects state once and gives that observation to every check. Incomplete execution skips inspection and returns inconclusive. Inspection/check errors cannot become passes. For completed execution, violations take precedence over inconclusive results, then passes.

`InvariantResult` retains status, explanation, expected behaviour, string-valued evidence and a stable rule classification. Classification excludes variable amounts, timestamps and exception text. The sample adapter is outside the generic engine:

| Check | Contract |
| --- | --- |
| `orders.payment-consistent` | Accepted entities exist; order/payment links, currencies and CREATED/AUTHORISED/PAID/CAPTURED states agree; paid amounts equal positive full authorisation. |
| `payments.no-double-capture` | Positive valid authorisation, non-negative capture no greater than authorisation, and sufficient linked evidence for order capture. |

Amounts use `BigDecimal.compareTo`, so 12.5 and 12.50 agree numerically without rounding. Checks report the first confirmed violation in sorted entity order, then unavailable evidence, then pass. Validated absences can pass vacuously when nothing requires an entity. Final-state checks cannot establish all delivery side effects or transient consistency. Inspect isolated, quiescent state: separate GETs are not an atomic snapshot.

`OrderServiceInspector` discovers scenario IDs and follows observed links using GET only. It applies the same numeric-loopback/proxy/redirect/body protections, encodes IDs as path segments, and defaults to 2 s connect, 2 s per GET, 30 s total, 200 entities and 8192 bytes per entity. Maxima are 5 minutes per budget, 1000 entities and 8192 bytes. Exceeding a bound is inconclusive. Exact fields, recognised states, matching IDs and numeric money are required. Only the sample's matching `404 NOT_FOUND` establishes absence; malformed JSON, unavailable endpoints or other 404s are missing evidence.

```bash
java -cp "target/classes:$(cat target/runtime-classpath.txt)" \
  io.eventreplay.example.InvariantExecutionExample target/capture-plan.json \
  http://127.0.0.1:8080/ > target/evaluated-report.json
```

The origin must end in `/` and configures delivery and inspection together. Output includes execution, invariants and overall status. Inspect those fields; the example exit code is not the invariant verdict. Correct authorisation, capture, duplicate replay and rejected out-of-order prerequisites pass final-state checks.

Test-only `FaultyFixtureExample` accepts `DUPLICATE_CAPTURE`, `INCONSISTENT_STATES` or `UNAVAILABLE_STATE` followed by a saved plan. Run with `target/test-classes` added to the classpath. The modes deliberately produce excess capture (25.00), paid-with-authorised inconsistency, or 503 inspection respectively. They bind ephemeral loopback ports and close on completion; faults are excluded from the framework JAR and correct service.

## Failure sequence reduction

`FailureSignature` selects invariant ID, rule classification and stable entity evidence. Different rules/entities do not reproduce it; explanations, amounts and timings are not identity. Entity-less signatures are supported, but callers must select available stable keys for entity-specific failures. Matching uses reported evidence and cannot infer unreported additional violations. Partial execution cannot reproduce a target.

`ExecutionPlan.retaining(positions)` preserves metadata, source catalogue, occurrence identities, order and exact absolute offsets, renumbering only positions. Subsets retain a full `originalPlan` for provenance; copies can survive removal of originals, and empty subsets are supported. Removed gaps are not compressed. Legacy seven-field JSON plans remain readable with strict validation.

`SequenceReducer` verifies the original, removes contiguous chunks using complement-based ddmin, then audits single removals and restarts if one succeeds. Empty candidates run on fresh state too. `ONE_MINIMAL_FIXED_TIMING` requires every single removal to be conclusively rejected and requested final verification to pass. Inconclusive, unstable, interrupted or budget-limited verification leaves minimality unverified. It does not minimise payloads, timing or source catalogue, or prove a globally shortest sequence. Actual timing may vary even with fixed offsets.

Every `CandidateEvaluator` invocation owns equivalent fresh state, setup, execution, inspection and cleanup within its budget, and must honour interruption. Never reset development data. The synchronous API cannot forcibly terminate uncooperative evaluators. Defaults: 200 evaluations, 5 minutes overall, 10 s per candidate, two original runs and two extra final runs. Maxima: 10,000 evaluations, 2 days overall, 5 minutes per candidate and ten verification runs at either end; final repeats may be disabled.

Caching is off unless the evaluator supplies an equivalent-state/execution-configuration context. It is appropriate only for controlled deterministic evaluation. Keys include retained positions and actual candidate budget. Only conclusive outcomes are cached, within one run, up to 512 entries/100,000 stored positions. Original/final verification always runs afresh; a changed context stops reduction. Conclusive disagreement means instability; inconclusive evidence is not a different failure.

`ReductionReport` retains original/best confirmed plans, target, retained positions, reduction percentage, evaluation/outcome/cache counts, elapsed time, termination, audit and evidence. If the original fails to establish the target, no reproducer is fabricated. Historical evidence survives later unavailable/unstable verification.

The README's executable demo targets `payments.no-double-capture` / `payments.captured-exceeds-authorised.v1` for `paymentId=payment-demo-001`. Ten deliveries include six unrelated deliveries plus target creation, authorisation and two copies of capture. It retains positions `[1, 3, 6, 9]`, source indices `[1, 3, 6, 6]`, offsets `[5, 15, 30, 45]` ms: 60% fewer deliveries. Every candidate uses a fresh faulty HTTP fixture, the real sequential executor and inspector, then closes resources.

Outputs are `original-plan.json`, `reduced-plan.json`, `reduction-report.json`, `independent-replay.json` and `independent-removals.json`. Independent saved-plan replay and every single-removal check bypass reducer caches; these extra checks are separate from the report's evaluation count. Stderr records fresh fixture count and measured runtime.

To check the correct packaged service on a fresh disposable PostgreSQL database:

```bash
java -cp "target/test-classes:target/classes:$(cat target/runtime-classpath.txt)" \
  io.eventreplay.example.CorrectApplicationReductionCheck \
  target/reduction-demo/original-plan.json http://127.0.0.1:8080/ target/correct-original-report.json
```

It requires a passing original and `ORIGINAL_NOT_REPRODUCED` after one evaluation, refusing a second evaluation against changed state. Repeat with the reduced plan on another fresh database. This verifier is not a general PostgreSQL candidate provisioner.
