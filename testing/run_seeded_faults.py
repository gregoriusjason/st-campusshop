"""Run five single-fault builds in a temporary copy and print tab-separated results."""

import shutil
import subprocess
import sys
import tempfile
from pathlib import Path
from xml.etree import ElementTree

PROJECT = Path(__file__).resolve().parents[1]
JAVA = Path("src/main/java/de/campusshop/dispatch")
COMMAND = ["./mvnw", "-B", "-ntp", "clean", "verify"]
# Each entry gives the change and the test that should catch it.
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


def failed_assertion(workspace, suite, method):
    report = workspace / "target" / "surefire-reports" / f"TEST-de.campusshop.dispatch.{suite}.xml"
    if not report.exists():
        return False
    return any(test.get("name", "").startswith(method) and test.find("failure") is not None
               for test in ElementTree.parse(report).iter("testcase"))


def main():
    print("fault\tmaven_exit\texpected_assertion\tresult", flush=True)
    all_runs_valid = True
    with tempfile.TemporaryDirectory(prefix="dispatch-faults-") as temporary:
        workspace = Path(temporary)
        for directory in ("src", ".mvn"):
            shutil.copytree(PROJECT / directory, workspace / directory)
        for file in ("pom.xml", "mvnw"):
            shutil.copy2(PROJECT / file, workspace / file)

        for fault, file, before, after, suite, method in FAULTS:
            path = workspace / JAVA / file
            original = path.read_text(encoding="utf-8")
            if original.count(before) != 1:
                raise ValueError(f"{fault}: expected one mutation site in {path.name}")
            try:
                path.write_text(original.replace(before, after), encoding="utf-8")
                run = subprocess.run(COMMAND, cwd=workspace, stdout=subprocess.PIPE,
                                     stderr=subprocess.STDOUT, text=True, timeout=180)
                if run.returncode == 0:
                    result = "survived"
                elif failed_assertion(workspace, suite, method):
                    result = "killed"
                else:
                    result = "inconclusive"
                print(f"{fault}\t{run.returncode}\t{suite}#{method}\t{result}", flush=True)
                if result == "inconclusive":
                    print(run.stdout[-4500:], file=sys.stderr)
                    all_runs_valid = False
            finally:
                # put the source back before trying the next fault
                path.write_text(original, encoding="utf-8")
    return 0 if all_runs_valid else 1


if __name__ == "__main__":
    raise SystemExit(main())
