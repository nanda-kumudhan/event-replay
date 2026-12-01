# EventReplay

An event-driven failure reproduction framework under development. ER-001 provides
immutable events; ER-002 adds immutable scenario definitions and validated YAML
loading. ER-005 generates deterministic execution plans. ER-006 executes saved
plans sequentially over local HTTP and records delivery reports. ER-007 adds
registered final-state business invariants. ER-008 reduces delivery sequences
while preserving an explicitly selected invariant failure signature.

## Development

Use OpenJDK 21 and Maven 3.9 or later on native Fedora. Check the active tools:

```bash
java -version
javac -version
mvn --version
```

If several JDKs are installed, set `JAVA_HOME` to your JDK 21 installation and put
`$JAVA_HOME/bin` first on `PATH`. Maven's version output should show Java 21.
The POM compiles with `--release 21` and runs JUnit 5 tests through Surefire.

```bash
mvn test
mvn clean verify
```

Production code belongs in `src/main/java`; tests belong in `src/test/java`.
Jackson YAML and Java Time support are aligned using the Jackson 2.23.0 BOM.
SnakeYAML 2.5 supplies low-level YAML syntax checks. Framework tests use local JDK
HTTP servers; the sample's integration tests use disposable real PostgreSQL.

This checkout also has a locally downloaded OpenJDK 21.0.13.1 and Maven 3.9.16
under ignored `.tools/`. To use these without changing Fedora's system tools:

```bash
export JAVA_HOME="$PWD/.tools/jdk-21"
export PATH="$JAVA_HOME/bin:$PWD/.tools/maven/bin:$PATH"
mvn -Dmaven.repo.local=.tools/m2 clean verify
```

The `.tools/` downloads and dependency cache are local to this checkout and are
not included in Git. Other checkouts need their own JDK 21 and Maven installation.

## Event model

`io.eventreplay.core.Event` is a Java record containing:

| Field | Meaning |
| --- | --- |
| `eventId` | Required UUID identifying the event itself. |
| `type` | Required, non-blank string such as `order.created` or `shipment.delivered`. |
| `timestamp` | Required `Instant`, supplied by the caller for repeatability. |
| `payload` | Required map containing structured business data; an empty map is allowed. |

Business identifiers such as `orderId` and `paymentId` live in the payload.
Several events can refer to one order while having different event IDs. Callers
are responsible for assigning IDs; the record does not enforce global uniqueness.
`equals` and `hashCode` compare all four fields. Compare `eventId()` explicitly
when checking event identity; an ID alone does not imply equal event contents.

Construction validates the envelope and recursively copies payload maps and
lists into unmodifiable containers. Later changes to the input containers cannot
change the event or its hash code. Supported values are strings, booleans, null,
`Byte`, `Short`, `Integer`, `Long`, finite `Float`/`Double`, `BigInteger`,
`BigDecimal`, lists, and maps with non-null string keys. Numeric subclasses,
arbitrary objects, arrays, sets and cyclic containers are rejected rather than
retaining potentially mutable data. Numeric equality follows Java's normal
rules: for example, `1` and `1L` are different, as are `BigDecimal` values with
different scales. Missing envelope fields throw `NullPointerException`; blank
types and invalid payload content throw `IllegalArgumentException`.

Input containers must remain stable during construction. Copying is recursive
and intended for ordinary, bounded event payloads; no size or depth limit is
enforced. There is no event-type registry or business-schema validation. Any
non-null `Instant` is accepted, including historical timestamps useful for replay.

## Fictional example

After building, run the fixed order/payment example:

```bash
java -cp target/classes io.eventreplay.example.OrderEventsExample
```

`OrderEventsExample.events()` constructs an `order.created` event containing a
nested item list, then a `payment.authorised` event for the same fictional order.
The events have different event IDs, explicit timestamps and a fictional payment
ID. The example prints the records and performs no external calls.

To explore the identity rules, add an event with a new event ID and the same
`orderId`, then check that the two events are unequal while their order IDs match.

## YAML scenarios

See [examples/order-payment.yaml](examples/order-payment.yaml) for a complete,
fictional example. Every configuration field shown below is required:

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

`name` must be non-blank and at most 128 characters. `seed` is a signed 64-bit
integer. `events` is a non-empty, ordered sequence of the existing `Event` records;
event IDs may repeat for intentional duplicate delivery. Timestamps must be
ISO-8601 strings with `Z` or an explicit UTC offset. Payloads use the event model's
structured maps, lists, scalars and nulls. Decimal values retain their scale.

The only mutation options are `shuffle` (boolean), `duplicateCount` (integer
0–100) and `maxDelayMillis` (integer 0–60000). ER-005 interprets `duplicateCount`
as the total number of additional deliveries for the sequence, selected from the
original events; it is not a per-event multiplier. Use
`false`, `0`, `0` to disable all options. Numeric and boolean strings are rejected
where configuration requires numbers or booleans.

`invariants` is a non-empty list of reference names, each starting with a letter
and containing only letters, digits, `.`, `_` or `-`, up to 128 characters.
References are stored without looking them up or evaluating expressions.

`new ScenarioLoader().load(path)` reads one UTF-8 YAML mapping, validates it and
returns an immutable `Scenario`. Unknown configuration fields (including event
and mutation fields), duplicate keys, tags, anchors, aliases, merge keys, complex
or non-string keys, and multiple documents are rejected. Payload property names
are otherwise unrestricted and remain inert data; no default typing, shell
execution or Java class construction from YAML names is enabled.

Files are limited to 1 MiB, nesting to 32 levels, scalars to 65,536 characters,
numbers to 128 characters and parsing to 50,000 YAML events. These limits apply to
files loaded through `ScenarioLoader`; programmatic `Event` construction keeps
its existing contract. Invalid syntax/configuration throws
`ScenarioValidationException` with a field path or line/column where available;
file access errors remain `IOException`.

To print the parsed example, prepare the runtime classpath and run the example
entry point (add `-Dmaven.repo.local=.tools/m2` to Maven when using the local cache):

```bash
mvn clean verify
mvn org.apache.maven.plugins:maven-dependency-plugin:3.8.1:build-classpath \
  -DincludeScope=runtime -Dmdep.outputFile=target/runtime-classpath.txt
java -cp "target/classes:$(cat target/runtime-classpath.txt)" \
  io.eventreplay.example.ScenarioLoadingExample examples/order-payment.yaml
```

The loading flow is bounded file read → YAML structure check → strict Jackson
binding → record validation and immutable copies. As a small exercise, misspell
`duplicateCount` in a copy of the example and inspect the validation message.

## Deterministic sequence generation

`new SequenceGenerator().generate(scenario)` takes an already validated `Scenario`
and returns an immutable `ExecutionPlan` using the existing `Event` and
`MutationConfig` models. No new runtime dependencies are required.

The plan contains the scenario name, seed, generator version `java-random-v1`,
mutation configuration, full immutable source events, ordered delivery
occurrences and invariant references. A delivery contains its zero-based
`position`, `sourceEventIndex`, `occurrence` and `offsetMillis`. Look up its event
with `plan.sourceEvents().get(delivery.sourceEventIndex())`. Occurrence zero is
the original; copies of each source are numbered 1, 2, etc. The pair
`(sourceEventIndex, occurrence)` identifies an occurrence independently of the
event UUID and its final sequence position. Repeated source event IDs are retained.

Version 1 applies mutations in this exact order, using a fresh `java.util.Random`
seeded with `scenario.seed()` on every call:

1. Copy all original occurrence references in source order. Draw
   `nextInt(originalEventCount)` once for each additional delivery, selecting
   uniformly from the fixed original sequence with replacement, and append it.
2. If `shuffle` is true, run descending Fisher–Yates over originals and copies:
   for `i = size - 1` down to 1, swap with `nextInt(i + 1)`. With shuffle disabled,
   all originals retain their order and selected copies follow them.
3. Assign final positions and timing. The first delivery is at offset zero.
   For each subsequent delivery, draw `nextInt(maxDelayMillis + 1)` and add it to
   the previous offset. When the maximum is zero, assign zero without drawing.

`maxDelayMillis` therefore limits each **gap between deliveries**, inclusively,
not the whole plan. Offsets are non-negative and non-decreasing; generation never
sleeps. Event timestamps are preserved business data and do not schedule delivery.

The Java algorithm is the specified 48-bit linear congruential generator. Equal
seeds and random-call sequences reproduce mutations; different seeds need not
produce different results, including seeds with the same low 48 bits. The
generator uses no wall clock, random UUIDs or map iteration to choose mutations.
Changing mutation order or random draws requires a new generator version.

Limits are 10,000 total deliveries and 24 hours of cumulative offsets. Before
allocation, the generator checks the count and worst-case duration
`(deliveryCount - 1) * maxDelayMillis`, rejecting configurations above either
limit even if a particular seed could produce a shorter plan. Count addition is
checked for integer overflow; duration arithmetic uses checked `long` operations.
Plan construction also validates positions, references, unique occurrence pairs,
original preservation and timing. Empty sequences remain invalid under the
existing `Scenario` contract. A single event with no copies runs once at offset
zero, regardless of its delay maximum.

Source events and occurrence data are retained in the plan so the ER-006 executor
can follow it directly without running the random generator again. Generation
does not evaluate invariants or reduce sequences.

Print a complete JSON plan for the existing YAML example (prepare
`target/runtime-classpath.txt` with the dependency command above):

```bash
java -cp "target/classes:$(cat target/runtime-classpath.txt)" \
  io.eventreplay.example.SequenceGenerationExample examples/order-payment.yaml
# Optional seed override, without changing the YAML file:
java -cp "target/classes:$(cat target/runtime-classpath.txt)" \
  io.eventreplay.example.SequenceGenerationExample examples/order-payment.yaml 4096
```

Seed 42 produces source indices `[0, 1, 1]`, occurrences `[0, 0, 1]` and offsets
`[0, 63, 98]` milliseconds for this example. Both originals remain, followed by
one extra payment delivery. Redirecting the JSON output records all source event
data, occurrence references and timings; no regeneration is needed to interpret
it. Payload map keys are sorted when printing for stable output. The data model
has a tested JSON round trip and the saved-plan execution example below consumes
this output directly.

`src/test/resources/generation/seed-42-deliveries.json` separately freezes a
shuffled two-copy example. Tests compare actual mutation data across representative
seeds without assuming that every pair differs. As an exercise, trace the
`(sourceEventIndex, occurrence)` pairs through that fixture's Fisher–Yates swaps.

## HTTP execution

ER-006's `EventTransport` performs one attempt and `HttpEventTransport` uses Java
21 `HttpClient` to POST the existing immutable event envelope. It shares the
JSON settings used by the plan example: ISO timestamps, exact decimal parsing
and sorted payload keys. No new external dependency is required.

Construct the HTTP transport with an explicit `http://127.0.0.1:<port>/<path>` or
`http://[::1]:<port>/<path>` endpoint and `ExecutionOptions`. Hostnames, other
addresses, user information, queries and fragments are rejected. The URI comes
from execution configuration, never from scenario content. Connections bypass
proxies, redirects are never followed and HTTP/1.1 POST is used. Leave
`jdk.httpclient.enableAllMethodRetry` absent or false for the entire JVM lifetime;
the transport refuses an enabled value. It never retries an uncertain POST.

Connection, request and overall budgets are configured separately. Requests are
limited to 1 MiB; captured response bodies are limited to at most 8192 bytes,
including chunked responses without a content length. The per-request budget
covers serialisation, connection, response headers and the entire body. Timeout
or interruption cancels the pending exchange; this cannot guarantee that the
application has not already processed it. Close owned transports after use.

HTTP 2xx is transport success; other statuses are HTTP rejection with the captured
body. Neither outcome proves any business invariant. I/O failure, response-size
failure and timeouts are reported separately from HTTP rejection.

`PlanExecutor.execute(plan, transport, options)` consumes the saved occurrence
list directly, including its duplicates; it never invokes the generator. It
waits for each absolute scheduled offset using `System.nanoTime`, then sends one
event and waits for its result before proceeding. A slow request makes later
deliveries late; it does not change the plan or add another relative delay.
`ExecutionTiming` allows tests to control the monotonic clock and interruptible
waits without real sleeps. Actual start and finish offsets are recorded in
nanoseconds alongside the original planned millisecond offsets.

HTTP rejection is a known response, so execution continues. Transport failure,
timeout or interruption stops further attempts. The immutable report contains
the complete input plan, endpoint, options and one result per occurrence,
including `NOT_ATTEMPTED` entries after termination. `COMPLETED` means every
occurrence received a response, including any HTTP rejections. Interrupt status
is preserved; an interrupted in-flight attempt is explicitly uncertain.

The request budget is capped by the remaining overall budget. The default
budgets are 2 seconds to connect, 5 seconds per request and 1 minute overall.
Options permit at most 5 minutes for connection/request and 2 days overall.
Plans exceeding the configured delivery limit are rejected before sending
anything (maximum 10,000). Captured response text has a 1 MiB aggregate character
threshold: once reached, subsequent deliveries are skipped; the final captured
body can exceed that threshold by at most 8191 characters. Custom transports
must honour their supplied budget and interruption contract. The caller owns
and closes the transport.

Start the sample and PostgreSQL using the [sample instructions](samples/order-service/README.md).
Use a fresh, isolated database for each independent scenario: these fictional
fixtures deliberately reuse business and event IDs. Generate once, save, then
execute the saved JSON (prepare the runtime classpath as above):

```bash
java -cp "target/classes:$(cat target/runtime-classpath.txt)" \
  io.eventreplay.example.SequenceGenerationExample examples/order-payment-capture.yaml \
  > target/capture-plan.json
java -cp "target/classes:$(cat target/runtime-classpath.txt)" \
  io.eventreplay.example.PlanExecutionExample target/capture-plan.json \
  http://127.0.0.1:8080/events > target/capture-report.json
# Optional third argument: overall execution timeout in milliseconds.
curl --fail --silent http://127.0.0.1:8080/orders/order-demo-001
curl --fail --silent http://127.0.0.1:8080/payments/payment-demo-001
```

`PlanExecutionExample` reads at most 8 MiB of JSON and validates the existing plan
records before sending. Shared Jackson settings reject unknown/missing fields,
duplicate keys, trailing values, null primitives, nesting above 64, numbers above
128 characters and strings above 1 MiB. There is no polymorphic type loading or
executable configuration. The endpoint is a separate required argument; it is
not read from the plan. The example prints a report even for partial execution;
inspect `status` and individual outcomes rather than relying on its exit code.

The capture fixture with seed 42 has source references `[0, 1, 2, 2]` at planned
offsets `[0, 45, 45, 74]` ms. A fresh sample returns four HTTP 200 responses; the
last receipt has `duplicate: true`. The final order is `PAID`, the payment is
`CAPTURED`, and each captured amount is exactly 12.50 GBP. The original
`examples/order-payment.yaml` ends at `PAYMENT_AUTHORISED`, including a duplicate
authorisation. On separate fresh state,
`examples/order-payment-out-of-order.yaml` produces `[capture, authorisation,
order]`: HTTP statuses `[404, 404, 200]`, final order `CREATED`, no payment.

To check replay, save the capture plan once, run it against one fresh sample
database, then stop the application and configure a second fresh database. Run
the **same JSON file** again and compare order/payment GET responses and event
receipts. Keep the first database intact. Business outcomes should match;
observed timings include JVM, database and HTTP overhead and are not expected to
match, or to equal the scheduled offsets. The delivery-only example above retains
its ER-006 report format; use the evaluated workflow below to check invariants.

As an exercise, use the fake clock in `PlanExecutorTest` to trace why a 15 ms
request scheduled at 0 ms makes deliveries at 10 and 20 ms start at 15 and 30 ms.

## Invariant evaluation

`io.eventreplay.invariant` adds an explicitly registered `Invariant<S>` interface,
stable string identifiers and immutable `InvariantResult` values. A result is
`PASS`, `VIOLATION` or `INCONCLUSIVE`, with an explanation, expected behaviour,
string-valued evidence and a stable rule classification for non-passes.
Classifications do not embed variable amounts, timestamps or exception messages.

`InvariantExecutor` resolves every plan reference before calling `PlanExecutor`,
then inspects application state once and supplies that observation to each check.
Unknown identifiers reject the run before any delivery. Implementations and
inspection remain application-specific; the execution engine has no business
rules. Scenario loading still validates reference syntax without registration.

Incomplete executions are conservatively inconclusive and skip inspection,
because an uncertain request may still be changing state. Inspection failures,
interruption and check exceptions cannot become passes. For completed execution,
confirmed violations take precedence over inconclusive checks, which take
precedence over passes. HTTP rejection alone is never a business violation.

The fictional-service adapter lives in `io.eventreplay.example.orders`, outside
the generic invariant and execution packages. It reuses GET `/orders/{id}` and
`/payments/{id}`; no sample application endpoint or database schema was changed.
Inspection starts with scenario business IDs, follows observed links and uses
the same explicit numeric-loopback restriction, proxy bypass, disabled redirects
and streaming body bound as event transport. IDs are encoded as individual path
segments. Defaults: 2 seconds to connect, 2 seconds per GET, 30 seconds total,
200 entities and 8192 response bytes per entity. Options allow at most 5 minutes
per budget, 1000 entities and 8192 bytes; exceeding a bound is inconclusive.

Snapshots must have the exact expected fields, recognised states, matching IDs
and numeric monetary values parsed as `BigDecimal`. Missing fields, malformed
JSON, unrecognised 404s, response limits and I/O failures are unavailable evidence.
Only the sample's matching `404 NOT_FOUND` response establishes absence. A valid
200 event receipt identifies accepted entities; missing entities after acceptance
are different from entities absent after correctly rejected events.

| Identifier | What final-state checking establishes |
| --- | --- |
| `orders.payment-consistent` | Accepted entities exist. `CREATED` has no payment link, currency or capture. An authorised order links to an authorised payment with zero capture. A paid order links to a captured payment whose positive full authorisation equals both captured amounts. Existing payment/order links agree in both directions; currencies match and use three uppercase letters. Amounts are valid for the sample's exact decimal range. |
| `payments.no-double-capture` | Each observed payment has a positive, valid authorisation and non-negative captured amount no greater than that authorisation. Each observed order's captured amount is valid and does not exceed its linked payment's authorisation. Missing evidence for a positive order capture or an accepted payment is inconclusive. |

Comparisons use `BigDecimal.compareTo`, so `12.5` and `12.50` agree numerically;
no floating-point conversion or rounding occurs. Results retain entity IDs,
states, currencies and decimal evidence. Each check reports its first confirmed
violation in sorted entity order, then considers unavailable evidence before
passing. Rule classifications such as `payments.captured-exceeds-authorised.v1`
and `orders.paid-without-captured-payment.v1` remain independent of observed
amounts; entity IDs are separate evidence for later reproduction.

These checks can detect excessive final captured amounts after duplicate or
rejected events, but cannot attribute every effect to an individual delivery.
They do not prove the absence of extra notifications, ledger entries or other
unexposed duplicate side effects. Validated absences can pass vacuously when no
accepted event or observed link requires the entity. Unavailable or incomplete
evidence cannot produce a pass. Checking only final state can miss transient
violations. Run against isolated, quiescent state: separate GETs do not provide
an atomic snapshot across concurrent writers.

For the evaluated saved-plan workflow, start PostgreSQL and the packaged sample
as described in its README, using a fresh isolated database. Prepare the runtime
classpath as above, then:

```bash
java -cp "target/classes:$(cat target/runtime-classpath.txt)" \
  io.eventreplay.example.SequenceGenerationExample examples/order-payment-capture.yaml \
  > target/capture-plan.json
java -cp "target/classes:$(cat target/runtime-classpath.txt)" \
  io.eventreplay.example.InvariantExecutionExample target/capture-plan.json \
  http://127.0.0.1:8080/ > target/evaluated-report.json
```

The required origin ends in `/` and configures both delivery and inspection for
the same application. The combined JSON contains `execution` (the unchanged
delivery report and complete saved plan), `invariants` and overall `status`.
Inspect result statuses rather than the example process's exit code. The
original order/payment scenario passes at authorisation; the complete scenario
passes at capture, including duplicate capture. Re-running the saved complete
plan on the same database should still pass with all receipts marked duplicate.
Run the out-of-order fixture on a separate fresh database: its correctly rejected
prerequisites and resulting created order pass both final-state checks.

Deliberate fault fixtures are under `src/test/java` only and are excluded from
the framework JAR and normal sample application. After `mvn verify`, execute
them against the same saved plan to inspect real HTTP-based detection:

```bash
java -cp "target/test-classes:target/classes:$(cat target/runtime-classpath.txt)" \
  io.eventreplay.example.orders.FaultyFixtureExample DUPLICATE_CAPTURE target/capture-plan.json
java -cp "target/test-classes:target/classes:$(cat target/runtime-classpath.txt)" \
  io.eventreplay.example.orders.FaultyFixtureExample INCONSISTENT_STATES target/capture-plan.json
java -cp "target/test-classes:target/classes:$(cat target/runtime-classpath.txt)" \
  io.eventreplay.example.orders.FaultyFixtureExample UNAVAILABLE_STATE target/capture-plan.json
```

The first deliberately increases captured amount to 25.00 after duplicate
delivery; it yields a violation classified `payments.captured-exceeds-authorised.v1`.
The second deliberately leaves a paid order's payment authorised; it yields
`orders.paid-without-captured-payment.v1`. The third processes events but returns
503 from state endpoints; both checks are inconclusive. Each fixture binds an
ephemeral loopback port and closes it on completion. These are constructed test
faults, not defects discovered in the normal service.

Exercise: add a unit fixture with matching `PAID`/`CAPTURED` states but different
currencies, predict its classification, then run `OrderInvariantsTest` to check.

## Failure sequence reduction

`FailureSignature` identifies an explicitly selected violation by invariant ID,
rule classification and caller-selected entity evidence (for example,
`paymentId`). Amounts, explanations and timings are not identity. An entity-less
signature is supported for application rules without entity evidence; callers
must select available stable entity keys when the failure concerns one entity.
`CandidateResult.from` distinguishes reproduction, non-reproduction and
inconclusive evidence using the existing invariant report. A different rule or
entity does not reproduce the target. Partial execution never reproduces it.
Matching uses reported invariant evidence: existing checks return their first
violation, so additional unreported violations are not inferred.

`ExecutionPlan.retaining(positions)` creates a validated occurrence subset.
Generated plans retain their original validation. Subsets carry a full,
non-reduced `originalPlan` as provenance and must retain its metadata, source
catalogue, occurrence identities, relative order and exact absolute offsets.
Only delivery positions are renumbered. Copies can remain after their original
delivery is removed, and the empty subset is supported. Removed gaps are not
compressed: the first remaining delivery can have a non-zero offset and gaps
can exceed the original mutation's per-gap limit. Mutation settings describe
original generation, not the number of deliveries left after reduction.

Shared JSON configuration reads legacy plans without an additional field and
round-trips subset provenance, including exact decimal scale. It still rejects
unknown/missing original fields, malformed plans and trailing documents.

`SequenceReducer.reduce(original, target, evaluator, options)` requires an explicit
target, including when several invariants fail. It first verifies the original,
then partitions surviving delivery occurrences into contiguous chunks and tries
removing each chunk in order. A confirmed target accepts the smaller sequence
and restarts with coarser partitions; otherwise partition granularity increases.
It then audits every single-occurrence removal, restarting that audit if another
removal succeeds. The empty candidate is evaluated normally against fresh state;
an initial-state failure may have an empty reproducer. No random mutations run.

`ONE_MINIMAL_FIXED_TIMING` means every single removal from the final sequence was
conclusively rejected, with any requested final verification also passing.
Inconclusive single-removal checks, an unstable reproducer or interrupted/budgeted
verification leave minimality `UNVERIFIED`. This is not a globally shortest
sequence, and it does not minimise timing, payloads or the retained source
catalogue. Preserving absolute offsets also means removing an early event does
not remove its initial waiting time; changed processing costs may change actual
delivery times even though planned offsets are unchanged.

`CandidateEvaluator` owns application isolation: every call must create equivalent
fresh state, include setup/execution/inspection/cleanup in its supplied timeout,
honour interruption and release resources before returning. It must not reset
development data. The generic reducer contains no HTTP, Spring or database code.
Its deadlines use an injectable monotonic clock. Defaults allow 200 actual
evaluations, 5 minutes total, 10 seconds per candidate, two original runs and two
additional final runs. Limits are at most 10,000 evaluations, 2 days total,
5 minutes per candidate and 10 verification runs at either end. Final repeated
verification can be disabled. Budgeted, cancelled or interrupted attempts cannot
confirm a reduction. Uncooperative evaluator code cannot safely be forcibly
terminated by this synchronous API; budget compliance is an evaluator contract.

Caching is disabled unless the evaluator supplies an explicit equivalent-state
and execution-configuration context. Use it only for deterministic controlled
evaluators. Cache keys include retained occurrence positions and the actual
candidate budget; the target is fixed within a run. Conclusive outcomes alone are
cached, within that run, with a bound of 512 entries and 100,000 stored position
references. Original/final verification always runs afresh. A changed context
stops reduction. Repeated conclusive disagreement reports instability; an
inconclusive verification is not treated as evidence of a different failure.

The immutable `ReductionReport` retains the original and best confirmed plan,
target signature, retained input positions, reduction percentage, actual
evaluation/outcome counts, cache hits, elapsed time, termination reason,
single-removal audit and reproducer evidence. No reproducer is fabricated when
the original does not establish the target. Historical confirmed evidence remains
available if later verification becomes unavailable or unstable.

Run the executable reduction example after building the framework and preparing
`target/runtime-classpath.txt` as above:

```bash
mvn verify
java -cp "target/test-classes:target/classes:$(cat target/runtime-classpath.txt)" \
  io.eventreplay.example.orders.FailureReductionExample target/reduction-example \
  > target/reduction-example-stdout.json
```

This example and its infrastructure are test-only. It reuses ER-007's explicitly
faulty duplicate-capture fixture, extended to hold independent orders/payments.
Every evaluator call constructs and checks a fresh empty fixture, runs the real
sequential HTTP engine and invariant inspector, then closes all clients and the
server. No Spring application or database is reset or made deliberately faulty.

The controlled original has ten deliveries: six irrelevant deliveries for two
other orders/payments, plus target order creation, authorisation and two delivery
occurrences of the same capture event. It explicitly targets
`payments.no-double-capture` / `payments.captured-exceeds-authorised.v1` for
`paymentId=payment-demo-001`, despite the simultaneous consistency violation.
The four retained input positions are `[1, 3, 6, 9]`, with source indices
`[1, 3, 6, 6]` and preserved offsets `[5, 15, 30, 45]` ms: a 60% reduction.

The output directory contains `original-plan.json`, `reduced-plan.json`,
`reduction-report.json`, `independent-replay.json` and `independent-removals.json`.
After reduction, the example independently replays the saved reproducer and
executes every single-removal candidate afresh, bypassing reducer caches. Those
additional checks are separate from `candidateEvaluations` in the report; its
counter includes the original, search and configured final verification runs.
The stderr summary reports total fresh fixture instances and measured runtime.
The reduced JSON can be read by the existing saved-plan execution examples;
its source catalogue is retained for provenance, but only retained deliveries run.

`CorrectApplicationReductionCheck` is a separate test-only live verifier for the
packaged correct service. Start that service on a fresh disposable PostgreSQL
database, then run:

```bash
java -cp "target/test-classes:target/classes:$(cat target/runtime-classpath.txt)" \
  io.eventreplay.example.CorrectApplicationReductionCheck \
  target/reduction-example/original-plan.json http://127.0.0.1:8080/ target/correct-original-report.json
```

It requires a passing original and verifies `ORIGINAL_NOT_REPRODUCED`, one actual
evaluation and no failing reproducer. It refuses a second evaluation rather than
reuse changed database state. Repeat with `reduced-plan.json` on another fresh
database. This helper is not a PostgreSQL candidate provisioner for reducing
failing database-backed applications; such an evaluator must supply fresh state
on every call through the generic interface.

Exercise: trace the reducer's partitions for a six-event fake sequence whose
failure requires events at positions 1 and 4. Predict each accepted removal,
then compare with the evaluator calls in `SequenceReducerTest`.

## Sample application

ER-003 adds an isolated [fictional order service](samples/order-service/README.md)
under `samples/order-service`, with its own Maven POM and Spring Boot dependencies.
The framework's POM, source code and test configuration remain independent of
Spring. Build the framework and sample separately. The sample listens on
`127.0.0.1:8080` and processes order creation, payment authorisation and full payment
capture events. ER-004 persists orders, payments and accepted event identities in
PostgreSQL using JPA transactions and Flyway migrations. Its README documents
rootless Podman setup, transitions, transaction/concurrency decisions, test
isolation and restart verification. The reusable framework remains independent
of Spring Boot and JPA.
