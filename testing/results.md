# Testing results and adequacy

## Reproduction

Use Java 21 and the Maven wrapper from the root. The regression gate uses local doubles and runs without provisioned AWS infrastructure. The two probes are explicitly named so Surefire's default discovery selects the 55 regression cases.

| Task | Command | Output |
|---|---|---|
| Default gate | `./mvnw -B -ntp clean verify` | Suite XML in `target/surefire-reports/`, line and branch reports in `target/site/jacoco/`. |
| Focused specification checks | `./mvnw -B -ntp -Dtest=SpecificationGapProbe test` | Two current specification deviations. Expect a nonzero exit on the audited revision. |
| Seeded faults | `python3 testing/run_seeded_faults.py` | Five full gate executions on single-edit, disposable copies and a TSV of triggering assertions. |
| Read latency | `./mvnw -B -ntp -Dtest=ArchiveLatencyProbe test` | `target/archive-read-latency.csv`; time the probe separately from other builds. |

## Regression and requirement coverage

The baseline commit had zero tests. The replacement gate executed 55 cases on local macOS arm64 / Java 21 and GitHub's Ubuntu runner, with 55 passes, zero failures, zero errors and zero skipped on each. The requirement map has executed evidence for all eight planned items (R1–R6 and Q1–Q2). This measures whether each item was addressed. It allows several independent scenarios per requirement and does not establish every input combination. [Baseline](evidence/zero-test-baseline.txt) · [Regression cases](evidence/regression-cases.tsv) · [Requirement map](test-plan.md)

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
| All-production JaCoCo lines | ≥85% | 343/367, **93.46%** |
| All-production JaCoCo branches | ≥85% | 30/30, **100.00%** |
| Seeded faults detected | ≥4/5 | **5/5** with expected failing assertions |
| Requirements addressed | 8/8 | **8/8** |
| Stateful transitions exercised | 5/5 | **5/5** |
| Successful latency observations | 500/500 | **500/500** |
| Archive read p95 in each batch | ≤50 ms | **1.041–1.625 ms** |

Line coverage includes all 40 classes. The configuration package accounted for 21 of the 24 uncovered lines, mainly startup paths for real external dependencies. JaCoCo's branch denominator counts explicit decisions. Exceptional paths still require deliberate tests, and a suite can execute every counted branch with weak assertions. The five changes challenged independent outcomes: half-cent rounding, the early duplicate guard, byte preservation, index-failure cleanup and carrier ordering. Each full Maven gate exited 1 with the predicted assertion in Surefire XML. The selected changes establish detection for those specific regressions. [JaCoCo counts](evidence/coverage.tsv) · [Fault results](evidence/seeded-faults.tsv)

Two specification probes reproduced two distinct input issues. A JSON null manifest yielded HTTP 500 where 400 was expected, and a noncanonical manifest number yielded 201 despite §2 requiring canonical UUIDs. The two probes were selected from inspection findings, so this yield gives no estimate of the residual defect rate. [Probe outcomes](evidence/specification-gaps.tsv) · [Inspection notes](review.md)

## Local latency and statistical limits

The probe used 50 warm-up reads, then five sequential batches of 100 requests in the same JVM against the in-memory profile. A monotonic client clock measured elapsed time through complete HTTP response body receipt. The probe checked status and exact archived bytes each time. Expected assertions ran after collecting each elapsed time. The p95 is the nearest-rank 95th observation of each sorted batch of 100.

| Batch | n | Median (ms) | p95 (ms) | Maximum (ms) |
|---|---:|---:|---:|---:|
| 1 | 100 | 1.293 | 1.625 | 2.670 |
| 2 | 100 | 1.012 | 1.214 | 1.393 |
| 3 | 100 | 0.939 | 1.229 | 1.520 |
| 4 | 100 | 0.874 | 1.101 | 1.368 |
| 5 | 100 | 0.797 | 1.041 | 4.041 |
| Pooled | 500 | 0.949 | 1.433 | 4.041 |

All batches stayed under the local target. The median dropped while the largest observation came in the last batch, showing why a single mean obscures the spread. The five batches reuse the client, application and host, so their observations can be dependent and are sensitive to warm-up and scheduler load. A production inference would require fresh processes, realistic payloads and concurrent workloads against a representative storage/network configuration. [Raw measurements](evidence/archive-read-latency.csv)

## Remaining test work and CI evidence

The highest-priority gaps are real AWS integration, delayed index visibility during repeats, and failures during deletion and recovery. The local AWS contract check verifies requests and pagination tokens; a disposable LocalStack run would exercise service wiring and AWS-compatible responses. Concurrent duplicate tests need synchronized requests and direct checks of both stores. A staging workload with independent repetitions would establish a new latency target before measuring it.

GitHub Actions used an Ubuntu runner, Temurin 21 and the same Maven wrapper command. The verified artifact contains seven Surefire suites and the matching JaCoCo XML. Controlled negative runs used the exact same command locally. They demonstrate the Maven gate's failure behavior for assertion failures. Hosted availability was checked on the pushed green revision. [Workflow](../.github/workflows/verify.yml) · [Hosted summary](evidence/hosted-ci.txt) · [GitHub Actions run](https://github.com/gregoriusjason/st-campusshop/actions/runs/47588663697)

## Effort and provenance

The testing and write-up were bounded together by the 40-hour allocation in the [test plan](test-plan.md). The figures there are time ceilings. The histories and measurements in this evidence use their recorded execution dates. Codex assisted with the tests, analysis and draft portfolio.
