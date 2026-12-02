"""Seed and verify five repeatable synthetic cases on the dedicated demo stack."""
import argparse
import hashlib
import io
import json
import os
import zipfile
from datetime import datetime, timedelta, timezone
from pathlib import Path
from urllib.parse import urlencode
from xml.etree import ElementTree as ET

from validate_investigation_modules import Api, csv_rows, new_device

ORIGIN = "http://127.0.0.1:13100"
CASES = (
    ("Warehouse handoff", "North loading gate", 12.9716, 77.5946, "ACTIVE"),
    ("Service handset exchange", "Service pickup desk", 13.0827, 80.2707, "OPEN"),
    ("Weekend access review", "Visitor entrance", 11.0168, 76.9558, "ACTIVE"),
    ("Route checkpoint review", "Transit checkpoint", 17.3850, 78.4867, "ON_HOLD"),
    ("Inventory discrepancy follow-up", "Inventory desk", 18.5204, 73.8567, "CLOSED"),
)


def artifact(root, tag, text=None, **fields):
    element = ET.SubElement(root, tag, {key: str(value) for key, value in fields.items()})
    if text is not None:
        ET.SubElement(element, "body").text = text
    return element


def build_files(index, title, place, latitude, longitude):
    a = ET.Element("UFDR")
    b = ET.Element("UFDR")
    start = datetime(2026, 9, 1, 12, tzinfo=timezone.utc) + timedelta(days=index * 2)
    incident = start + timedelta(days=33)
    handset = f"+120255501{index * 3:02d}"
    dispatch = f"+120255501{index * 3 + 1:02d}"
    field = f"+120255501{index * 3 + 2:02d}"
    burst = 48 + index * 4
    for day in range(34):
        for event in range(burst if day == 33 else 2 + day % 5):
            moment = (start + timedelta(days=day, minutes=event)).isoformat()
            if event == 0:
                artifact(a, "callRecord", sender=handset, receiver=dispatch, direction="outgoing",
                         durationSeconds=30 + (day % 5) * 9, timestamp=moment)
            else:
                body = f"{title}: dispatch acknowledged at {place}." if day == 33 and event == 1 else f"{title}: recorded check-in."
                artifact(a, "telegramMessage", body, sender=dispatch, receiver=handset,
                         direction="incoming", timestamp=moment)
    for minutes, tag, text in ((1, "telegramMessage", f"{title}: dispatch acknowledged at {place}."),
                               (6, "smsMessage", f"{title}: supporting device check-in.")):
        artifact(b, tag, text, sender=dispatch, receiver=field, direction="incoming",
                 timestamp=(incident + timedelta(minutes=minutes)).isoformat())
    artifact(b, "callRecord", sender=field, receiver=dispatch, direction="missed", durationSeconds=0,
             timestamp=(incident + timedelta(minutes=9)).isoformat())

    location_a = artifact(a, "location", lat=latitude, lon=longitude, provider="GPS", accuracyMeters=8,
                          timestamp=incident.isoformat())
    ET.SubElement(location_a, "address").text = place
    photo = artifact(a, "photo", timestamp=(incident + timedelta(minutes=7)).isoformat())
    ET.SubElement(photo, "fileName").text = f"demo-{index:02d}-site-photo.jpg"
    artifact(photo, "gps", lat=latitude + 0.00028, lon=longitude + 0.00025, provider="Reported GPS",
             accuracyMeters=12)
    location_b = artifact(b, "location", lat=latitude + 0.00048, lon=longitude + 0.00048, provider="GPS",
                          accuracyMeters=10, timestamp=(incident + timedelta(minutes=10)).isoformat())
    ET.SubElement(location_b, "address").text = place

    raw_a = ET.tostring(a, encoding="utf-8", xml_declaration=True)
    archive = io.BytesIO()
    with zipfile.ZipFile(archive, "w") as handle:
        entry = zipfile.ZipInfo("report.xml")
        handle.writestr(entry, ET.tostring(b, encoding="utf-8", xml_declaration=True), zipfile.ZIP_DEFLATED)
    return raw_a, archive.getvalue(), incident, 129 + burst + 3


def ensure_case(api, index, title, place, status):
    number = f"FX-DEMO-{index:02d}"
    candidates = api.call("/cases?" + urlencode({"search": number, "size": 25}))["items"]
    matches = [item for item in candidates if item["caseNumber"] == number]
    assert len(matches) <= 1
    if matches:
        return matches[0]["id"]
    return api.call("/cases", "POST", {
        "caseNumber": number, "title": title,
        "description": f"Synthetic training case. Compare two devices at {place} and review the recorded activity change.",
        "status": status, "priority": "HIGH" if index == 1 else "MEDIUM",
        "leadInvestigator": "investigator", "category": "Synthetic training", "caseType": "Mobile forensics",
        "location": place,
    })["id"]


def ensure_file(api, case_id, device_id, filename, source):
    expected = hashlib.sha256(source).hexdigest()
    entries = api.call(f"/cases/{case_id}/evidence-files")
    named = next((entry for entry in entries if entry["originalFileName"] == filename), None)
    if named:
        assert named["sha256"] == expected and named["deviceId"] == device_id, f"Fixture conflicts with {filename}"
        assert named["processingStatus"] == "PROCESSED", f"Inspect the processing job for {filename}"
        file_id = named["id"]
    else:
        file_id = api.upload(case_id, device_id, filename, source)["evidenceFileId"]
    assert api.call(f"/evidence-files/{file_id}/verify", "POST")["status"] == "VERIFIED"
    assert api.call(f"/evidence-files/{file_id}/download") == source
    assert api.call(f"/evidence-files/{file_id}/custody")
    return file_id



def prepare(api, index, title, place, lat, lon, status):
    case_id = ensure_case(api, index, title, place, status)
    detail = api.call(f"/cases/{case_id}")
    devices = {row["deviceName"]: row["id"] for row in detail["devices"]}
    device_ids = [
        devices.get(name) or new_device(api, case_id, name)
        for name in (f"{place} · primary handset", f"{place} · comparison handset")
    ]
    assert len(devices.keys() - {f"{place} · primary handset", f"{place} · comparison handset"}) == 0
    raw, archive, incident, count = build_files(index, title, place, lat, lon)
    files = [
        ensure_file(api, case_id, device_ids[0], f"fx-demo-{index:02d}-primary.xml", raw),
        ensure_file(api, case_id, device_ids[1], f"fx-demo-{index:02d}-comparison.ufdr", archive),
    ]
    prefix = f"/cases/{case_id}"
    geo = prefix + "/geospatial"
    comm = prefix + "/communications"
    assert len(api.call(prefix + "/evidence-files")) == 2
    original = api.call(geo + "/points")
    ids = {point["evidenceId"] for point in original["items"]}
    assert original["totalElements"] == len(ids) == 3
    assert {point["sourceFileId"] for point in original["items"]} == set(files)
    assert all(point["sourceRecordRef"] and point["accuracyMeters"] for point in original["items"])
    assert api.call(geo + "/movement")["totalDistanceMeters"] > 0
    assert len(api.call(geo + "/clusters?minObservations=2")["items"]) == 1
    matches = api.call(geo + "/co-occurrences")["totalElements"]
    assert matches == 2 and csv_rows(api.call(geo + "/export")) == 4

    stats = api.call(comm + "/stats")
    assert stats["total"] == count and stats["missed"] == 1
    assert sum(cell["count"] for cell in api.call(comm + "/heatmap")) == count
    graph = api.call(comm + "/graph")
    assert graph["edges"] and graph["sharedContacts"]
    assert api.call(prefix + "/correlations")["relationships"]
    timeline = api.call(f"/timeline?caseId={case_id}")
    assert timeline["caseId"] == case_id and timeline["totalDated"] == count + len(ids)
    for evidence_id in ids:
        detail = api.call(f"/evidence/{evidence_id}")["evidence"]
        assert detail["caseId"] == case_id and detail["sourceFileId"] in files
    assistant = api.call(prefix + "/assistant", "POST", {"task": "SEARCH", "question": "dispatch acknowledged"})
    assert assistant["citations"], assistant["status"]
    for citation in assistant["citations"]:
        assert api.call(f"/evidence/{citation['evidenceId']}")["evidence"]["caseId"] == case_id
    assert api.call(comm + "/behavior")["sufficientData"]
    query = urlencode({"incident": incident.isoformat(), "beforeHours": 48, "afterHours": 24})
    compared = api.call(comm + "/incident?" + query)
    assert compared["after"]["total"] > compared["before"]["total"]
    assert csv_rows(api.call(comm + "/export")) == count + 1

    detection = api.call(comm + "/anomalies/detect", "POST")
    finding = next((row for row in detection["anomalies"]
                    if row["deviceId"] == device_ids[0] and "frequency" in row["type"].lower()), None)
    assert detection["sufficientData"] and finding and finding["evidenceIds"], detection
    anomaly = finding["id"]
    if finding["status"] == "NEW":
        api.call(comm + f"/anomalies/{anomaly}", "PATCH", {
            "status": "RELEVANT", "notes": "Synthetic review. Compared the activity spike with the linked source records.",
        })
    assert api.call(comm + f"/anomalies/{anomaly}/reviews")[0]["status"] == "RELEVANT"

    report_title = f"{title} · Synthetic investigation report"
    reports = api.call(f"/reports?caseId={case_id}")
    report = next((item for item in reports if item["title"] == report_title), None)
    report_id = report["id"] if report else api.call(prefix + "/reports", "POST", {"title": report_title})["id"]
    report_detail = api.call(f"/reports/{report_id}")
    analysis = report_detail["snapshot"]["investigationAnalysis"]
    assert report_detail["snapshotVerified"] and analysis["reviewedAnomalyCount"] >= 1
    assert analysis["communicationRecords"] == count and analysis["locationRecords"] == 3
    assert api.call(f"/reports/{report_id}/pdf").startswith(b"%PDF")
    result = {"caseId": case_id, "name": title, "locations": len(ids), "potentialCoOccurrences": matches,
              "communications": count, "anomalyId": anomaly, "reportId": report_id, "files": files,
              "incident": incident.isoformat()}
    print(json.dumps(result), flush=True)
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", required=True, type=Path)
    options = parser.parse_args()
    api = Api(ORIGIN)
    api.login("investigator")
    cases = api.call("/cases?size=100")["items"]
    valid = {f"FX-DEMO-{index:02d}" for index in range(1, len(CASES) + 1)}
    if any(item["caseNumber"] not in valid for item in cases):
        raise SystemExit("This workspace contains cases outside the curated demo. Use its dedicated Compose project.")
    results = [prepare(api, i, *case) for i, case in enumerate(CASES, 1)]
    dashboard = api.call("/dashboard")
    assert dashboard["cases"]["total"] == 5
    assert dashboard["evidence"]["devices"] == 10 and dashboard["evidence"]["files"] == 10
    assert dashboard["evidence"]["locationRecords"] == sum(item["locations"] for item in results)
    assert dashboard["evidence"]["communicationRecords"] == sum(item["communications"] for item in results)
    other = Api(ORIGIN)
    other.login(os.environ.get("FORENSIGHT_QA_OTHER_INVESTIGATOR", "inv01"))
    other.call(f"/cases/{results[0]['caseId']}/geospatial/points", status=403)
    options.output.parent.mkdir(parents=True, exist_ok=True)
    options.output.write_text(json.dumps(results, indent=2) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()
