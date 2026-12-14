"""Read-only check of the two-image workbench exercise in docs/local-stack.md."""

import argparse
import hashlib
import json
import sys
from getpass import getpass
from pathlib import Path
from uuid import UUID

from staff_smoke import BASE_URL, StaffSession


def check(condition, message):
    if not condition:
        raise AssertionError(message)


def verify(session, case_id, samples):
    base = f"/api/v1/cases/{case_id}"

    def get(path):
        status, _, result = session.request_json(base + path)
        check(status == 200, f"GET {path} returned {status}")
        return result

    attachments = get("/evidence")
    check(sorted(item["filename"] for item in attachments) == ["device.png", "order.png"], "Unexpected files")
    ids = {item["id"] for item in attachments}
    for item in attachments:
        with session.request(f"{base}/evidence/{item['id']}") as response:
            check(response.read() == (samples / item["filename"]).read_bytes(), "Original bytes differ")

    tasks = get("/evidence-extractions")
    check(len(tasks) == 2 and {t["evidenceId"] for t in tasks if t["state"] == "SUCCEEDED"} == ids,
          "Both OCR tasks must succeed")
    runs = get("/investigation-runs")["items"]
    snapshot = [r for r in runs if r["evidenceSetVersion"] == 2]
    check(len(snapshot) == 1 and snapshot[0]["status"] == "SUCCEEDED", "Expected a completed two-image run")
    run_id = snapshot[0]["id"]
    path = f"/investigation-runs/{run_id}"
    report = get(path + "/report")
    claims = report["claims"]
    for serial in ("ZX802", "ZX805"):
        check(any(serial in c["text"] for c in claims), f"Missing {serial}")
    check(any("序列号不一致" in c["text"] and
              {(ref["evidenceId"], ref["version"]) for ref in c["citations"]} == {(i, 1) for i in ids}
              for c in claims), "Missing comparison with both original citations")
    review = get(path + "/review")
    check(review["status"] == "APPROVED" and review["reviewedBy"] == "local-reviewer"
          and review["reportVersion"] == report["version"], "Missing approval of this report")
    data = json.dumps([run_id, report, review], sort_keys=True).encode()
    return hashlib.sha256(data).hexdigest()


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("case", type=UUID)
    parser.add_argument("samples", type=Path)
    parser.add_argument("--expected", help="Digest printed before restarting")
    args = parser.parse_args()
    check(BASE_URL == "http://127.0.0.1:18027", "Set PROOFFLOW_SMOKE_URL to the local stack")
    staff = StaffSession()
    staff.login("reviewer", getpass() if sys.stdin.isatty() else sys.stdin.readline().strip())
    try:
        digest = verify(staff, args.case, args.samples)
        if args.expected:
            check(args.expected == digest, "Run, report or review changed")
        print(digest)
    finally:
        staff.logout()
