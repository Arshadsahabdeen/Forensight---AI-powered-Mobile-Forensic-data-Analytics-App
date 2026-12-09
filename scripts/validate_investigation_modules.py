"""Run the investigation validation against a seeded, isolated Forensight stack."""
import argparse
import csv
import io
import json
import os
import time
import uuid
import zipfile
from datetime import datetime, timedelta, timezone
from pathlib import Path
from urllib.error import HTTPError
from urllib.parse import urlencode
from urllib.request import Request, urlopen

ROOT = Path(__file__).resolve().parents[1]


class Api:
    def __init__(self, origin):
        self.base = origin.rstrip("/") + "/api/v1"
        self.token = None

    def call(self, route, method="GET", body=None, status=200, media="application/json"):
        headers = {"Authorization": f"Bearer {self.token}"} if self.token else {}
        if body is not None:
            headers["Content-Type"] = media
            if not isinstance(body, bytes):
                body = json.dumps(body).encode()
        try:
            response = urlopen(Request(self.base + route, data=body, headers=headers, method=method), timeout=90)
        except HTTPError as error:
            response = error
        with response:
            data = response.read()
            if response.status != status:
                raise AssertionError(f"{method} {route}: expected HTTP {status}, got {response.status} {data[:300]!r}")
            return json.loads(data) if data and "json" in response.headers.get_content_type() else data

    def login(self, username, password=None):
        password = password if password is not None else os.environ["FORENSIGHT_QA_INVESTIGATOR_PASSWORD"]
        self.token = self.call("/auth/login", "POST", {"username": username, "password": password})["accessToken"]

    def upload(self, case_id, device_id, name, data, status=202):
        boundary = uuid.uuid4().hex
        body = (f'--{boundary}\r\nContent-Disposition: form-data; name="file"; filename="{name}"\r\n'
                'Content-Type: application/octet-stream\r\n\r\n').encode() + data + f"\r\n--{boundary}--\r\n".encode()
        result = self.call(f"/cases/{case_id}/evidence-files?deviceId={device_id}", "POST", body, status,
                           f"multipart/form-data; boundary={boundary}")
        return self.wait(result) if status == 202 else result

    def wait(self, accepted):
        job_id = accepted["job"]["id"]
        for _ in range(120):
            job = self.call(f"/processing/jobs/{job_id}")["job"]
            if job["status"] == "SUCCEEDED":
                return job
            if job["status"] == "FAILED":
                raise AssertionError(f"Processing job {job_id}: {job['errorMessage']}")
            time.sleep(0.5)
        raise AssertionError(f"Processing job {job_id} did not finish")


def build_scenario():
    start = datetime(2026, 9, 1, 12, tzinfo=timezone.utc)
    elements = []
    for day in range(34):
        for event in range(56 if day == 33 else 2 + day % 5):
            moment = (start + timedelta(days=day, minutes=event)).isoformat()
            if event == 0:
                elements.append(f'<callRecord sender="qa-device" receiver="+1 202 555 0105" direction="outgoing" '
                                f'durationSeconds="{day % 4 + 2}" timestamp="{moment}"/>')
            else:
                elements.append(f'<telegramMessage direction="incoming" sender="+1 202 555 0105" receiver="qa-device" '
                                f'timestamp="{moment}"><body>Synthetic test fixture</body></telegramMessage>')
    return ("<UFDR>" + "".join(elements) + "</UFDR>").encode(), len(elements)


def new_case(api, username):
    return api.call("/cases", "POST", {
        "caseNumber": f"QA-{uuid.uuid4().hex[:10]}", "title": "Modules 3 and 4 synthetic validation",
        "description": "Synthetic XML and UFDR wrapper for software validation.", "status": "ACTIVE", "priority": "MEDIUM",
        "leadInvestigator": username, "category": "Software validation", "caseType": "Digital forensics",
    })["id"]


def new_device(api, case_id, name, imei=None):
    return api.call("/devices", "POST", {
        "caseId": case_id, "manufacturer": "Synthetic", "model": "Validation", "deviceName": name,
        "operatingSystem": "Synthetic", "imei": imei, "acquisitionMethod": "IMPORTED_UFDR",
        "acquisitionStatus": "EXTRACTION_COMPLETED",
    })["id"]



def run(api, origin, output, username):
    prior_dashboard = api.call("/dashboard")["evidence"]
    case_id = new_case(api, username)
    device_a = new_device(api, case_id, "Synthetic Android sample", "356789012345671")
    device_b = new_device(api, case_id, "Synthetic iPhone sample", "356789012345672")
    device_c = new_device(api, case_id, "Synthetic communications baseline")
    print(f"Fixture case {case_id}, devices {device_a}, {device_b}, {device_c}", flush=True)
    samples = ROOT / "datasets" / "samples"
    data_a = (samples / "device-a-android.xml").read_bytes()
    archive = io.BytesIO()
    with zipfile.ZipFile(archive, "w", zipfile.ZIP_DEFLATED) as wrapped:
        wrapped.writestr("report.xml", (samples / "device-b-iphone.xml").read_bytes())
    job_a = api.upload(case_id, device_a, "device-a-android.xml", data_a)
    job_b = api.upload(case_id, device_b, "device-b-iphone.ufdr", archive.getvalue())
    scenario, count = build_scenario()
    job_c = api.upload(case_id, device_c, "synthetic-activity.xml", scenario)
    api.upload(case_id, device_a, "device-a-duplicate.xml", data_a, status=409)
    file_id = job_a["evidenceFileId"]
    assert api.call(f"/evidence-files/{file_id}/verify", "POST")["status"] == "VERIFIED"
    print("Imports, duplicate rejection and original SHA-256 verification passed.", flush=True)

    geo = f"/cases/{case_id}/geospatial"
    points = api.call(geo + "/points")
    assert points["totalElements"] == 3 and all(item["sourceRecordRef"] for item in points["items"])
    assert api.call(geo + f"/points?deviceId={device_a}&size=1")["totalElements"] == 2
    assert api.call(geo + "/points?artifactType=PHOTO")["totalElements"] == 1
    assert api.call(geo + "/movement")["totalDistanceMeters"] > 0
    assert len(api.call(geo + "/clusters?minObservations=2")["items"]) == 1
    assert api.call(geo + "/co-occurrences")["totalElements"] == 2
    totals = api.call(geo + "/analytics")
    assert totals["locationCount"] == 3 and totals["deviceCount"] == 2
    assert csv_rows(api.call(geo + "/export")) == 4
    api.call(geo + "/points?size=0", status=400)
    print("Geo counts, pagination, movement, cluster and co-occurrence thresholds, and CSV passed.", flush=True)

    comm = f"/cases/{case_id}/communications"
    stats = api.call(comm + "/stats")
    assert stats["total"] == 9 + count, stats["total"]
    dashboard = api.call("/dashboard")["evidence"]
    assert dashboard["communicationRecords"] == prior_dashboard["communicationRecords"] + stats["total"]
    assert dashboard["locationRecords"] == prior_dashboard["locationRecords"] + totals["locationCount"]
    assert api.call(comm + f"/records?deviceId={device_a}")["totalElements"] == 6
    assert sum(cell["count"] for cell in api.call(comm + "/heatmap")) < stats["total"]
    graph = api.call(comm + "/graph")
    assert graph["nodes"] and graph["edges"] and graph["sharedContacts"]
    assert api.call(comm + "/behavior")["sufficientData"]
    query = urlencode({"incident": "2026-10-04T12:00:00Z", "beforeHours": 48, "afterHours": 24})
    assert api.call(comm + "/incident?" + query)["after"]["total"] > 0
    assert csv_rows(api.call(comm + "/export")) == stats["total"] + 1
    detection = api.call(comm + "/anomalies/detect", "POST")
    assert detection["sufficientData"] and "isolation_forest" in detection["method"], detection
    anomaly = next(finding for finding in detection["anomalies"] if finding["deviceId"] == device_c)
    anomaly_id = anomaly["id"]
    assert anomaly["evidenceIds"]
    review = api.call(comm + f"/anomalies/{anomaly_id}", "PATCH", {
        "status": "RELEVANT", "notes": "Synthetic test: supporting records verified.",
    })
    assert review["status"] == "RELEVANT" and review["reviewedBy"] == username
    assert api.call(comm + f"/anomalies/{anomaly_id}/reviews")[0]["status"] == "RELEVANT"
    assert anomaly_id in {item["id"] for item in api.call(comm + "/anomalies/detect", "POST")["anomalies"]}
    print("Communication counts, graph, heatmap, incident, behavior, real FastAPI scoring, review and CSV passed.", flush=True)

    for _ in range(2):
        api.wait(api.call(f"/evidence-files/{file_id}/reprocess", "POST", status=202))
    assert api.call(geo + "/points")["items"] == points["items"]
    assert api.call(comm + "/stats")["total"] == stats["total"]
    assert api.call(f"/evidence-files/{file_id}/download") == data_a
    assert any(row["action"] == "EVIDENCE_REPROCESSED" for row in api.call(f"/evidence-files/{file_id}/custody"))
    assert api.call(f"/cases/{case_id}/correlations")
    report_id = api.call(f"/cases/{case_id}/reports", "POST", {"title": "Module 3 and 4 QA report"})["id"]
    detail = api.call(f"/reports/{report_id}")
    analysis = detail["snapshot"]["investigationAnalysis"]
    assert detail["snapshotVerified"] and analysis["locationRecords"] == 3
    assert analysis["communicationRecords"] == stats["total"] and analysis["reviewedAnomalyCount"] == 1
    report_pdf = api.call(f"/reports/{report_id}/pdf")
    assert report_pdf.startswith(b"%PDF")
    output.mkdir(parents=True, exist_ok=True)
    (output / "synthetic-investigation-report.pdf").write_bytes(report_pdf)
    print("Reprocessing idempotency, custody, existing correlation and report export passed.", flush=True)

    other = Api(origin)
    other.login(os.environ["FORENSIGHT_QA_OTHER_INVESTIGATOR"])
    other.call(geo + "/points", status=403)
    other.call(comm + "/stats", status=403)
    other.call(comm + f"/anomalies/{anomaly_id}", "PATCH", {"status": "DISMISSED"}, status=403)
    other.call(f"/evidence-files/{file_id}/reprocess", "POST", status=403)
    print("Unauthorized investigator access was denied.", flush=True)
    result = {"caseId": case_id, "deviceIds": [device_a, device_b, device_c],
              "jobIds": [job["id"] for job in (job_a, job_b, job_c)],
              "locations": totals["locationCount"], "potentialCoOccurrences": totals["coOccurrenceCount"],
              "communications": stats["total"], "anomalyId": anomaly_id, "scoringMethod": detection["method"],
              "reviewStatus": review["status"], "reportId": report_id, "reportBytes": len(report_pdf), "fileId": file_id}
    (output / "synthetic-validation.json").write_text(json.dumps(result, indent=2), encoding="utf-8")
    print(json.dumps(result, indent=2))


def csv_rows(data):
    return sum(1 for _ in csv.reader(io.StringIO(data.decode("utf-8-sig"))))


def verify_restart(api, result):
    case_id = result["caseId"]
    assert api.call(f"/cases/{case_id}/geospatial/analytics")["locationCount"] == result["locations"]
    assert api.call(f"/cases/{case_id}/communications/stats")["total"] == result["communications"]
    reviewed = api.call(f"/cases/{case_id}/communications/anomalies?reviewedOnly=true")["content"]
    assert any(f["id"] == result["anomalyId"] and f["status"] == result["reviewStatus"] for f in reviewed)
    assert api.call(f"/reports/{result['reportId']}")["snapshotVerified"]
    assert api.call(f"/evidence-files/{result['fileId']}/verify", "POST")["status"] == "VERIFIED"
    print("Restart check passed for evidence integrity, locations, communications, review status and report snapshot.")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--origin", default="http://127.0.0.1:13000")
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--verify-restart", action="store_true")
    options = parser.parse_args()
    api = Api(options.origin)
    username = os.environ["FORENSIGHT_QA_INVESTIGATOR"]
    api.login(username)
    if options.verify_restart:
        verify_restart(api, json.loads((options.output / "synthetic-validation.json").read_text(encoding="utf-8")))
    else:
        run(api, options.origin, options.output, username)
