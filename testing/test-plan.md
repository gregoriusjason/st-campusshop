# Dispatch Manifest Hub test plan

The independent source of expected behaviour is ILP Coursework 2 specification v3. This is retrospective testing of the existing Java 21 service. Q1 and the thresholds are local testing choices.

## Requirements and approach

| ID | Requirement and source | Level, risk and test design | Evidence |
|---|---|---|---|
| R1 | Apply fuel to the whole charge, round each parcel half-up, then sum rated charges (§3.3). | Unit and system. Billing errors can recur on each shipment. Use worked examples and values below, on and above a half-cent, plus per-parcel rounding against final-total rounding. | ChargePolicyTest, RegistrationWorkflowTest, DispatchHttpTest |
| R2 | Reject invalid manifests with 400 before writes (§2.2, §4.0, App. E). | Web integration. Partition syntax, JSON type and invalid fields, with negative/zero/small positive weight boundaries. Check response and absence of registration interactions. | ManifestControllerTest, ManifestInputContractTest |
| R3 | Register once, generate a reference and store original bytes at the prescribed key (§2.1, §3.3, §4.0–4.2). A repeat returns 409 with no extra writes. | Service and system. Create, read and repeat. Assert key, bytes and item. Whitespace and an unknown Unicode field distinguish bytes from reserialization. | RegistrationWorkflowTest, DispatchHttpTest, CloudStorageContractTest |
| R4 | Keep unknown or unavailable tariffs as unrated, retaining order and counting all parcels (§3.2–3.4). | Adapter, service and system. Partition known, missing and unavailable responses on a local HTTP stub. Verify mixed and all-unrated totals and null fields. | TariffHttpContractTest, RegistrationWorkflowTest, DispatchHttpTest |
| R5 | Read by reference, list only the requested carrier oldest first, return 404 for missing shipments, and apply the 204 delete-both policy (§2.1, §4.2). | System and adapter. Register dates in reverse order with a second carrier as control. Verify deletion through the archive interface. | DispatchHttpTest, CloudStorageContractTest |
| R6 | Failed index writes trigger archive removal and a stable 500. Failure diagnostics should carry a reference (§4.0, App. E). | Service and web integration. Inject failures around archival and verify compensation by key, exception precedence and error response. Inspect log statements. | RegistrationWorkflowTest, RegistrationFailureHttpTest, ManifestControllerTest, review.md |
| Q1 | Warm local archived-manifest reads have p95 ≤50 ms and successful statuses in each batch. | System quality attribute. Sequential loopback HTTP with a fixed payload. This is a local smoke threshold for an interactive lookup. The specification gives no production SLA. | ArchiveLatencyProbe, results.md |
| Q2 | Operators can distinguish invalid input, conflicts, missing shipments and internal failures via stable, readable error reports (qualitative, §2.2 and App. E). | Web integration and inspection. Check status, code, path and timestamp. Inspect message/log usefulness. Operator usability would require observation. | ManifestControllerTest, DispatchHttpTest, review.md |

All Java evidence is under src/test/java/de/campusshop/dispatch/. Four regular web contract cases now cover the null body and invalid inbound identifiers. Concurrency is assessed through inspection. The initial commit records the zero-test baseline. The current regression suite checks the selected behaviours on every push to main.

## Execution and instrumentation

1. Build independent pricing oracles, a workflow decision table (new/duplicate, rated/unrated, write succeeds/fails) and fixed failure scenarios.
2. Exercise serialization with MockMvc and the assembled service over a random-port server with in-memory storage. State transitions are absent → registered, registered → registered on duplicate, registered → absent on delete, absent → absent on missing operations, and registered → registered on reads.
3. Capture SDK requests and S3 bodies with Mockito and simulate two Dynamo query pages. For REST tariff responses, use an ephemeral local HTTP server. Fix the existing Clock for timestamp assertions and capture archive/repository call order where needed.
4. Attach JaCoCo at test JVM startup and record line/branch counters. Run seeded faults in a disposable copy. Collect local HTTP latency separately from CI to avoid machine-load flakiness.
5. Run Maven verification on clean and deliberately changed source. In CI, also launch the built JAR and drive the REST tariff client from outside the process. Use one priced parcel and one unavailable tariff, check the archived bytes, then retry and count provider calls. Retain the Maven reports.

## Registration decision table

This table was added during the review to make the implemented scenarios auditable. Rows follow the first condition that determines the outcome. A dash means later conditions do not affect that row. The test names identify the evidence for each expected result.

| Valid input | Duplicate | Archive write | Tariff outcome | Index write | Expected response or observable effect | Check |
|---|---|---|---|---|---|---|
| No | – | – | – | – | 400, no call to registration for invalid fields | ManifestControllerTest.validatesFieldBeforeRegistration |
| Yes | Yes | – | – | – | 409, original archive and listing retained | DispatchHttpTest.duplicateLeavesOriginalEvidenceAndListingUnchanged |
| Yes | No | Fails | – | – | Failure propagates before pricing or indexing | RegistrationWorkflowTest.failedArchiveWriteStopsBeforePricingOrIndexing |
| Yes | No | Succeeds | All known | Succeeds | 201, parcel charges sum to 16.99 in the worked example | DispatchHttpTest.twoKnownTariffsProduceThePublishedWorkedTotal |
| Yes | No | Succeeds | Mixed | Succeeds | 201, missing tariff gives a null charge, every parcel counts | DispatchHttpTest.registersMixedParcelsAndReadsExactOriginalBytes |
| Yes | No | Succeeds | All unknown | Succeeds | 201, zero total with both parcels retained | DispatchHttpTest.allUnratedParcelsStillRegisterWithZeroTotal |
| Yes | No | Succeeds | Known | Fails | 500, remove the staged archive key | RegistrationFailureHttpTest.returnsStableProblemAndRemovesStagedManifestIfIndexWriteFails |
| Yes | No | Succeeds | Unknown | Fails, cleanup fails too | Preserve the original exception with the cleanup failure suppressed | RegistrationWorkflowTest.failedCleanupPreservesThePrimaryErrorAndAddsContext |

Inspection split the first row into invalid fields within an object, absence of the root object, and malformed identifier structure. Four new cases first failed on the existing implementation and now run in CI after repair. See [expected and observed outcomes](results.md#validation-defects-before-and-after-repair).

## Targets set before execution

| Measure | Target and rationale |
|---|---|
| Regression gate | All default cases pass, with zero skipped. Every planned requirement has an executed check or inspection. |
| State model | Execute all five preselected transitions, including duplicate and the missing-operation self-loop. |
| Structure | ≥85% lines and ≥85% branches over all production classes. Branch coverage guards against execution of success paths alone. |
| Fault detection | At least four of five hand-selected faults affecting pricing, the duplicate guard, archival, compensation and ordering. |
| Local latency | 500 successful measured reads across five batches, following warm-up. Nearest-rank p95 ≤50 ms in every batch. |
| CI | Exact job command passes the baseline, rejects at least one seeded regression and generates JUnit and JaCoCo reports on a green build. Hosted execution is separate evidence. |

## Execution priorities and stopping point

Billing and recovery had priority because a plausible total can still be wrong by a cent, and a failed index write can leave stored customer data behind. Each has a direct state or value oracle. Validation followed once a check of null input exposed an error that the field-level partitions had missed. The service was already implemented when the suite was designed. For the repair, the new assertions were run on the original code first and then on the corrected code. The current exit checks are a clean 59-case run, a passing packaged HTTP scenario, inspection of both store effects in the recovery case, and traceable results for each requirement. Real-provider consistency and recovery during deletion remain follow-up work under the shared time ceiling.

## Plan appraisal and effort ceiling

Fast layers isolate causes and the HTTP suite checks customer-visible behaviour. The doubles allow controlled failure injection. They leave real storage visibility and distributed failure unmeasured. Coverage and seeded faults address different limitations of a passing run. The latency probe excludes production load.

| Budget allocation | Maximum hours |
|---|---:|
| Requirements and traceability | 5 |
| Planning, fixtures and instrumentation | 7 |
| Test implementation, validation fixes and regression runs | 12 |
| Coverage, fault detection, latency analysis and reporting | 5 |
| Inspection, CI and packaged-service check | 4 |
| Portfolio writing, formatting, self-grading and final file checks | 5 |
| Reserve | 2 |
| **Total ceiling** | **40** |

The six work areas total 38 hours. The two-hour reserve brings the combined ceiling to 40 hours. It covers follow-up and rework within the same budget. These amounts are planning limits. No personal timesheet was collected. The application was already written when this testing coursework began.

## Follow-up checks within the existing reserve

The first two checks below were planned for the original 55 cases. The final repeat includes the four validation regressions.

1. Repeat the five seeded builds and record which of the seven suites reports a failure or error for each fault. Confirm that each build ran the same 55 cases. Use the resulting matrix to decide where unit, workflow and HTTP checks provide complementary evidence.
2. Repeat the archive-read probe in eight fresh test JVMs on the same machine. Run four adjacent pairs in on/off, off/on, off/on, on/off order for JaCoCo. Each JVM gets 50 warm-ups and five batches of 100 reads. Before examining outcomes, retain the original 50 ms per-batch p95 target. Compare paired run p95s and the spread across processes. Four pairs provide a descriptive check of instrumentation sensitivity and repeatability.

After the validation repair, repeat the five faults with all eight suites and 59 cases, and retain the new matrix alongside the four before/after input observations.
