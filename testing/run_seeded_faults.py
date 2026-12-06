"""Run five single-fault builds in a temporary copy and print tab-separated results."""

import csv
import shutil
import subprocess
import sys
import tempfile
from collections import Counter
from pathlib import Path
from xml.etree import ElementTree

PROJECT = Path(__file__).resolve().parents[1]
JAVA = Path("src/main/java/de/campusshop/dispatch")
COMMAND = ["./mvnw", "-B", "-ntp", "clean", "verify"]
# Each entry gives the code change and the test we expect to catch it.
FAULTS = [
    ("round-down", "service/ChargeCalculator.java",
     "RoundingMode.HALF_UP", "RoundingMode.DOWN",
     "ChargePolicyTest", "calculatesAndRoundsExactly"),
    ("ignore-duplicate", "service/ShipmentRegistrationService.java",
     "if (shipments.manifestExists(manifest.manifestNo())) {", "if (false) {",
     "RegistrationWorkflowTest", "duplicateStopsBeforeArchiveAndTariffLookup"),
    ("discard-archive-bytes", "service/ShipmentRegistrationService.java",
     "archive.archive(manifestKey, rawManifest);", "archive.archive(manifestKey, new byte[0]);",
     "DispatchHttpTest", "registersMixedParcelsAndReadsExactOriginalBytes"),
    ("leave-staged-object", "service/ShipmentRegistrationService.java",
     "archive.remove(manifestKey);", "// Seeded fault: omit cleanup.",
     "RegistrationFailureHttpTest", "returnsStableProblemAndRemovesStagedManifestIfIndexWriteFails"),
    ("reverse-carrier-order", "repository/InMemoryShipmentRepository.java",
     "Comparator.comparing(ShipmentItem::dispatchDate)", "Comparator.comparing(ShipmentItem::dispatchDate).reversed()",
     "DispatchHttpTest", "listsOldestFirstForOnlyTheRequestedCarrier"),
]


def suite_outcomes(workspace):
    outcomes = {}
    for report in (workspace / "target" / "surefire-reports").glob("TEST-*.xml"):
        for case in ElementTree.parse(report).iter("testcase"):
            suite = case.get("classname").rsplit(".", 1)[-1]
            result = "pass"
            for tag in ("failure", "error", "skipped"):
                if case.find(tag) is not None:
                    result = tag
                    break
            outcomes[suite, case.get("name")] = result
    return outcomes


def run_fault(workspace, fault, file, before, after):
    path = workspace / JAVA / file
    original = path.read_text(encoding="utf-8")
    if original.count(before) != 1:
        raise ValueError(f"{fault}: expected one mutation site in {path.name}")
    try:
        path.write_text(original.replace(before, after), encoding="utf-8")
        run = subprocess.run(COMMAND, cwd=workspace, stdout=subprocess.PIPE,
                             stderr=subprocess.STDOUT, text=True, timeout=180)
        return run, suite_outcomes(workspace)
    finally:
        # put the source back before trying the next fault
        path.write_text(original, encoding="utf-8")


def main():
    with (PROJECT / "testing/evidence/regression-cases.tsv").open() as stream:
        expected = {(row["suite"], row["case"]) for row in csv.DictReader(stream, delimiter="\t")}
    suites = sorted({suite for suite, _ in expected})
    writer = csv.writer(sys.stdout, delimiter="\t", lineterminator="\n")
    writer.writerow(["fault", "maven_exit", "expected_assertion", "result", "executed", *suites])
    all_runs_valid = True
    with tempfile.TemporaryDirectory(prefix="dispatch-faults-") as temporary:
        workspace = Path(temporary)
        for directory in ("src", ".mvn"):
            shutil.copytree(PROJECT / directory, workspace / directory)
        for file in ("pom.xml", "mvnw"):
            shutil.copy2(PROJECT / file, workspace / file)

        for fault, file, before, after, suite, method in FAULTS:
            run, cases = run_fault(workspace, fault, file, before, after)
            all_cases_ran = cases.keys() == expected and "skipped" not in cases.values()
            expected_test_failed = any(
                name == suite and case.startswith(method) and outcome == "failure"
                for (name, case), outcome in cases.items()
            )

            # A build error alone doesn’t show that the test caught the fault.
            result = "inconclusive"
            if all_cases_ran and run.returncode == 0:
                result = "survived"
            elif all_cases_ran and expected_test_failed:
                result = "killed"

            counts = Counter(name for (name, _), outcome in cases.items() if outcome in {"error", "failure"})
            executed = sum(outcome != "skipped" for outcome in cases.values())
            writer.writerow([fault, run.returncode, f"{suite}#{method}", result,
                             executed, *(counts[name] for name in suites)])
            sys.stdout.flush()
            if result == "inconclusive":
                print(run.stdout[-4500:], file=sys.stderr)
                all_runs_valid = False
    return 0 if all_runs_valid else 1


if __name__ == "__main__":
    raise SystemExit(main())
