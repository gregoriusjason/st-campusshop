# CampusShop Dispatch Manifest Hub

The Software Testing portfolio examines a Java 21 service that registers parcel shipments, calculates charges, archives the original manifest in S3 and indexes shipments in DynamoDB.

## Evidence

| Evidence | What it contains |
|---|---|
| [Performance report](testing/results.md#local-latency-and-statistical-limits) | Median, p95 and maximum for five batches of archive reads and four paired comparisons of JaCoCo on and off. [Original 500 observations](testing/evidence/archive-read-latency.csv) · [4,000 follow-up observations](testing/evidence/latency-pairs.csv) |
| [Regression case register](testing/evidence/regression-cases.tsv) | Requirement, test level, input, expected behaviour and actual JUnit outcome for each of the 59 cases. |
| [Test plan and 40-hour budget](testing/test-plan.md) | Requirements, decision table, targets and the combined allocation for testing, analysis, portfolio and self-grading. |
| [Full JaCoCo report](testing/evidence/jacoco.zip) | Hosted coverage by package, class and source line, plus XML and CSV. Extract and open `jacoco/index.html`. |
| [Fault detection](testing/evidence/seeded-faults.tsv) and [inspection findings](testing/review.md) | Per-suite results for five seeded faults and before/after evidence for two input-validation fixes. |
| [GitHub Actions verification](testing/evidence/hosted-ci.txt) | Link to the run, packaged-service result, and JUnit and coverage counts verified from its artifact. |


## Reproduce the tests

From the repository root, use Java 21 and Python 3.

```bash
./mvnw -B -ntp clean verify
python3 testing/check_packaged_service.py
```

Maven writes JUnit XML to `target/surefire-reports/` and JaCoCo to `target/site/jacoco/`. The second command starts the built JAR with in-memory storage and drives the real HTTP tariff client against a local provider. The [results](testing/results.md#reproduction) include commands for the latency and seeded-fault experiments.

To run the service locally with simulated tariffs, use `./mvnw spring-boot:run -Dspring-boot.run.profiles=inmemory -Dspring-boot.run.arguments=--tariff-service.mode=simulation`. The [HTTP examples](http/dispatch-manifest-hub.http) exercise its endpoints. [Docker Compose](docker-compose.yml) describes the external service configuration.
