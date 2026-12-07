# Testing results and adequacy

## Reproduction

Use Java 21 and the Maven wrapper from the root. The regression gate uses local doubles and runs without provisioned AWS infrastructure. Surefire discovers all 59 regression cases, including four input-contract cases. A separate system check starts the packaged JAR and a local tariff server. The latency probe also runs separately.

| Task | Command | Output |
|---|---|---|
| Default gate | `./mvnw -B -ntp clean verify` | Suite XML in `target/surefire-reports/`, line and branch reports in `target/site/jacoco/`. |
| Packaged HTTP scenario | After the default gate, run `python3 testing/check_packaged_service.py` | Starts the JAR with in-memory stores, checks registration, raw retrieval and a duplicate over loopback HTTP, then closes both processes. |
| Focused specification checks | `./mvnw -B -ntp -Dtest=ManifestInputContractTest test` | Four regression cases for the repaired validation paths. Each checks HTTP 400, a field-specific violation and zero registration calls. |
| Seeded faults | `python3 testing/run_seeded_faults.py` | Five full gate executions on disposable copies. The TSV records the expected failing assertion, number of executed cases and failing or errored cases per suite. |
| Read latency | `./mvnw -B -ntp -Dtest=ArchiveLatencyProbe test` | `target/archive-read-latency.csv`; time the probe separately from other builds. |

For the follow-up timing comparison, run `python3 testing/compare_latency.py`. To recompute the published figures without another benchmark, run `python3 testing/compare_latency.py --summarise testing/evidence/latency-pairs.csv`.

## Regression and requirement coverage

The baseline commit had zero tests. The replacement gate executed 59 cases on local macOS arm64 / Java 21 and GitHub's Ubuntu runner, with 59 passes, zero failures, zero errors and zero skipped on each. The requirement map has executed evidence for all eight planned items (R1–R6 and Q1–Q2). This measures whether each item was addressed. It allows several independent scenarios per requirement and does not establish every input combination. [Baseline](evidence/zero-test-baseline.txt) · [Regression cases](evidence/regression-cases.tsv) · [Requirement map](test-plan.md)

| Preselected state transition | Observation in DispatchHttpTest |
|---|---|
| Absent → registered | POST 201, stored record and raw archive retrieved by reference. |
| Registered → registered, read | Summary/manifest reads return 200. The same reference appears in the carrier listing. |
| Registered → registered, repeat | Duplicate POST returns 409. The listing still has one entry and original bytes remain. |
| Registered → absent | DELETE returns 204. Both storage lookups then return empty. |
| Absent → absent | GET summary, GET manifest and repeat DELETE return 404 once deleted. |

All **5/5** planned transitions were exercised. Validation partitions covered wrong data and malformed input, including negative, zero and small-positive weights. Regrouping repeated or mixed outcomes required more service tests than a single end-to-end journey. The applied design combined boundary analysis, equivalence partitions, a workflow decision table, state transitions, adapter contracts and fault injection.

## Structure, fault detection and issue yield

| Measure | Target | Observed |
|---|---:|---:|
| All-production JaCoCo lines | ≥85% | 345/369, **93.50%** |
| All-production JaCoCo branches | ≥85% | 32/32, **100.00%** |
| Seeded faults detected | ≥4/5 | **5/5** with expected failing assertions |
| Requirements addressed | 8/8 | **8/8** |
| Stateful transitions exercised | 5/5 | **5/5** |
| Successful latency observations | 500/500 | **500/500** |
| Archive read p95 in each batch | ≤50 ms | **1.041–1.625 ms** |

JaCoCo included all 40 production classes. The service package reached 99/99 lines and 10/10 branches. Configuration reached 7/28 lines (25%), accounting for 21 of the 24 misses, mainly setup for external dependencies. The downloadable report contains the package, class and line views from the hosted Maven run plus CSV and XML. Extract the archive and open `jacoco/index.html`. The separate packaged-JAR check runs after Maven and contributes no coverage counts. [Full JaCoCo report](evidence/jacoco.zip) JaCoCo's branch denominator counts explicit decisions. Exceptional paths still require deliberate tests, and a suite can execute every counted branch with weak assertions. The five changes challenged independent outcomes: half-cent rounding, the early duplicate guard, byte preservation, index-failure cleanup and carrier ordering. Each full Maven gate exited 1 with the predicted assertion in Surefire XML. The selected changes establish detection for those specific regressions. [JaCoCo counts](evidence/coverage.tsv) · [Fault results](evidence/seeded-faults.tsv)

On the repeat, each faulty build executed the same 59 named cases as the corrected green suite. The workflow suite detected four of five faults. DispatchHttpTest detected three, including reversed carrier ordering, which every other suite missed. Four pricing cases and one workflow case detected downward rounding, while the lifecycle suite passed. This supports keeping both the narrow half-cent inputs and the multi-shipment ordering scenario. The rollback HTTP test detected the staged archive left behind even though the endpoint still returned 500. The SDK contract suite stayed green throughout: none of these five changes altered its adapters. Counts in the final eight columns are failing or errored test cases, so multiple failures on one mutation count as one detected fault. [Per-suite fault observations](evidence/seeded-faults.tsv)

### Representative cases and observed outcomes

The [case register](evidence/regression-cases.tsv) records the requirement, level, input, expected behaviour and JUnit result for all 59 cases. The examples below connect a requirement, an input and an independently checkable expected result. Test names locate the assertions in the [Java suite](../src/test/java/de/campusshop/dispatch).

| Requirement and level | Case and input | Expected result | Observed |
|---|---|---|---|
| R1, unit | ChargePolicyTest: base 1.00, price/kg 1, no surcharge, weight 0.0050 | 1.01 at scale two (half-up) | 1.01, pass |
| R1/R4, service | RegistrationWorkflowTest: two parcels at the half-cent and one missing tariff | Round each known parcel separately and keep the unrated parcel | Total 2.02, count 3, pass |
| R2, web integration | ManifestInputContractTest: JSON null, malformed manifest number, shortened number, malformed carrier ID | 400 VALIDATION_FAILED with the offending field, zero registration calls | 4/4 pass after repair |
| R3/R4, HTTP | DispatchHttpTest: mixed known and unknown tariffs, unknown UTF-8 field in body | 201, two parcels, total 8.25, archived bytes match input | All assertions passed |
| R5, HTTP | DispatchHttpTest: delete a registered shipment, then repeat deletion | 204 then 404, index and archived object absent | Both responses and both storage checks passed |
| R6/Q2, HTTP + injected failure | RegistrationFailureHttpTest: index rejects a write after archival | 500 INTERNAL_ERROR, the staged key is absent | Both response and stored-state checks passed |

### Packaged service over HTTP

After Maven built the JAR, a separate Python process launched it with in-memory storage and the production REST tariff client. A local provider returned a known tariff for the first parcel and HTTP 503 for the second. The same scenario passed locally and on Ubuntu in GitHub Actions. It exercises application startup, HTTP routing and tariff configuration across process boundaries. Deployed storage and a real tariff provider remain outside its scope. This scenario is additional to the 59 JUnit cases. [Runnable scenario](check_packaged_service.py) · [Hosted result](evidence/hosted-ci.txt)

| Request or observation | Expected | Observed |
|---|---|---|
| Read health, then submit a two-parcel manifest | 200 UP, then 201 with two parcels | Both statuses matched. The first parcel was RATED at 8.25, the second UNRATED with null charge, total 8.25. |
| Retrieve the raw manifest | 200 and the exact original bytes | Whitespace, unknown field and UTF-8 content matched byte for byte. |
| Repeat the POST | 409 DUPLICATE_MANIFEST and no further provider call | The conflict code matched. The provider recorded just the two original lookups. |

### Validation defects before and after repair

The same four checks were run first against production code before the validation fix and again after the repair. The null body previously reached the validator and returned 500. The other three inputs passed the blank-only field checks and registered (201). The reader now rejects a parsed null and both incoming identifier fields share the canonical UUID constraint. All four now return the specified 400 with a field-specific violation before any registration call. These cases cover two distinct defects. They are selected examples and cannot estimate a population defect rate. [Before/after observations](evidence/specification-gaps.tsv) · [Contract test](../src/test/java/de/campusshop/dispatch/ManifestInputContractTest.java)

## Local latency and statistical limits

These timings were collected before the input-validation repair. Registration sets up the workload and is outside the measured interval. The read path did not change. The probe used 50 warm-up reads, then five sequential batches of 100 requests in the same JVM against the in-memory profile. A monotonic client clock measured elapsed time through complete HTTP response body receipt. The probe checked status and exact archived bytes each time. Expected assertions ran after collecting each elapsed time. The p95 is the nearest-rank 95th observation of each sorted batch of 100.

| Batch | n | Median (ms) | p95 (ms) | Maximum (ms) |
|---|---:|---:|---:|---:|
| 1 | 100 | 1.293 | 1.625 | 2.670 |
| 2 | 100 | 1.012 | 1.214 | 1.393 |
| 3 | 100 | 0.939 | 1.229 | 1.520 |
| 4 | 100 | 0.874 | 1.101 | 1.368 |
| 5 | 100 | 0.797 | 1.041 | 4.041 |
| Pooled | 500 | 0.949 | 1.433 | 4.041 |

All batches stayed under the local target. The median dropped while the largest observation came in the last batch, showing why a single mean obscures the spread. The five batches reuse the client, application and host, so their observations can be dependent and are sensitive to warm-up and scheduler load. A production inference would require fresh processes, realistic payloads and concurrent workloads against a representative storage/network configuration. [Raw measurements](evidence/archive-read-latency.csv)

### Fresh-process and instrumentation comparison

Four adjacent on/off pairs used eight fresh JVMs on the same host, each with the original warm-up and 500 status- and byte-checked reads. JaCoCo was enabled first in pairs 1 and 4, and second in pairs 2 and 3. A distinct recording file confirmed the agent produced data only in the enabled runs. The table uses the nearest-rank p95 of each process's 500 requests; the target is evaluated separately on its batches of 100. Differences use unrounded values.

| Pair | Coverage order | p95 on (ms) | p95 off (ms) | On minus off (ms) |
|---|---|---:|---:|---:|
| 1 | on, off | 2.999 | 1.321 | +1.678 |
| 2 | off, on | 1.872 | 2.296 | -0.423 |
| 3 | off, on | 1.770 | 1.335 | +0.435 |
| 4 | on, off | 3.772 | 3.353 | +0.420 |

All 4,000 measured reads returned the expected bytes. All 40 batch p95s met the 50 ms target, ranging from 0.985 to 9.866 ms. One uninstrumented read took 71.941 ms. A per-request limit of 50 ms would therefore have failed. The median paired p95 difference was +0.427 ms, with one negative pair. Recording coverage preserved the target decision on this workload. Four pairs on a shared laptop give limited precision for an overhead estimate. Comparing fresh processes reduces dependence on one JVM's warm-up history. The 4,000 reads remain clustered within eight processes. [Raw observations](evidence/latency-pairs.csv) · [Runner and calculation](compare_latency.py)

## Remaining test work and CI evidence

The highest-priority gaps are real AWS integration, delayed index visibility during repeats, and failures during deletion and recovery. The local AWS contract check verifies requests and pagination tokens; a disposable LocalStack run would exercise service wiring and AWS-compatible responses. Concurrent duplicate tests need synchronized requests and direct checks of both stores. A staging workload with independent repetitions would establish a new latency target before measuring it.

GitHub Actions used an Ubuntu runner, Temurin 21 and the same Maven wrapper command. The packaged HTTP check passed. The downloaded artifact contains eight Surefire suites and the matching JaCoCo report. Controlled negative runs used the exact same command locally. They demonstrate the Maven gate's failure behavior for assertion failures. Hosted availability was checked on the pushed green revision. [Workflow](../.github/workflows/verify.yml) · [Hosted summary](evidence/hosted-ci.txt) · [GitHub Actions run](https://github.com/gregoriusjason/st-campusshop/actions/runs/47895432830)

## Effort and provenance

The [test plan](test-plan.md#plan-appraisal-and-effort-ceiling) allocates a maximum of 40 hours across the whole coursework. It includes the performance report, portfolio, self-grading and final file checks. The figures are planning limits. The histories and measurements in this evidence use their recorded execution dates. Codex assisted with the tests, analysis and draft portfolio.
