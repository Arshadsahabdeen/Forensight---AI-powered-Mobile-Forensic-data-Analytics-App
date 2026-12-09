"""Install and verify the fictional Coimbatore investigations on an isolated workspace."""
import argparse
import hashlib
import io
import json
import os
import zipfile
from datetime import datetime, timedelta, timezone
from pathlib import Path
from urllib.parse import urlencode, urlsplit
from xml.etree import ElementTree as ET

from validate_investigation_modules import Api, csv_rows

IST = timezone(timedelta(hours=5, minutes=30))
CASES = (
    {
        "number": "CBR-26-014", "title": "R.S. Puram Bank Robbery", "type": "Robbery",
        "area": "R.S. Puram", "position": (11.0118, 76.9495), "status": "ACTIVE",
        "incident": "2026-11-10T18:42:00+05:30",
        "caseFile": "Four suspected participants in the robbery of the fictional Marudham Cooperative Bank branch: Arvind Velan, Kavin Elango, Naveen Selvan and Suresh Ilango. An employee reported seeing four people leave shortly before 18:45 IST. The four seized phones contain interlinked calls, shared conversations, and location observations around the incident window. Independent footage and witness statements are pending.",
        "people": ("Arvind Velan", "Kavin Elango", "Naveen Selvan", "Suresh Ilango"),
        "brands": (("Samsung", "Galaxy A54", "Android"), ("Apple", "iPhone 12", "iOS"), ("Motorola", "Moto G84", "Android"), ("OnePlus", "Nord CE 3", "Android")),
        "thread": "branch-incident",
        "messages": (
            "I heard the branch staff already gave a statement. The timestamp they mentioned was 18:42.",
            "The four names are in the statement. I do not agree with the time it gives.",
            "Save the call history. My phone clock looked a few minutes different.",
            "The photo timestamp is earlier than the interview note. Please compare the two records.",
        ),
        "photos": (("incident-inventory.png", "Synthetic exhibit image of a sealed recovery pouch and an inventory tag."),),
        "match": "Branch vicinity", "finding": "Four handsets and the incident window",
        "assessment": "Multiple seized handsets recorded nearby points around 18:42 IST. The contact and call records establish communication among the four identifiers. The points describe device positions and require independent corroboration of the occupants and branch incident time.",
        "question": "branch staff already gave a statement",
        "search": "branch staff",
    },
    {
        "number": "CBH-26-021", "title": "Peelamedu Homicide Investigation", "type": "Homicide",
        "area": "Peelamedu", "position": (11.0290, 77.0036), "status": "OPEN",
        "incident": "2026-11-15T20:26:00+05:30",
        "caseFile": "Fictional victim Meera Anandan was reported deceased in Peelamedu. Handsets attributed in seizure paperwork to Pranav Maran and Jaya Vetrivel, and a handset supplied by witness Tharani Nilan, contain messages referencing a previously agreed meeting, call records, and GPS observations. Investigators are examining earlier knowledge of the meeting and discrepancies in accounts of its timing. The devices cannot establish the cause of death or the identity of an assailant.",
        "people": ("Pranav Maran", "Jaya Vetrivel", "Tharani Nilan"),
        "brands": (("Google", "Pixel 7a", "Android"), ("Apple", "iPhone 13", "iOS"), ("Samsung", "Galaxy S21", "Android")),
        "thread": "meeting-account",
        "messages": (
            "Meera Anandan had already agreed to the meeting. I saved her original message before the call.",
            "The meeting was discussed earlier that day. My first statement used the wrong time.",
            "I heard Meera Anandan on the call before the line went quiet. I cannot say who else was present.",
            "Please preserve the complete thread. The forwarded screenshot does not include the earlier replies.",
        ),
        "photos": (("witness-exhibit.png", "Synthetic exhibit image of an interview exhibit envelope and timestamp card."),),
        "match": "Reported meeting vicinity", "finding": "Meeting references and conflicting timestamps",
        "assessment": "The seized material includes a prior reference to the meeting, subsequent calls, and device observations in the same vicinity. This supports a comparison of the witness accounts and device clocks. Medical findings and independent records are still needed to narrow the time of death.",
        "question": "Meera Anandan had already agreed",
        "search": "Meera Anandan",
    },
    {
        "number": "CBN-26-033", "title": "Singanallur Narcotics Network Inquiry", "type": "Narcotics",
        "area": "Singanallur", "position": (10.9990, 77.0324), "status": "ACTIVE",
        "incident": "2026-11-22T17:18:00+05:30",
        "caseFile": "Fictional network inquiry concerning Dinesh Muthu, a suspected member of a narcotics distribution group. Devices associated with Dinesh, Roopa Ilan and Senthil Nalan contain recurring calls, shared contacts, a group thread and two preserved images. Repeated device observations near a fictional storage annex are an investigative lead for a possible coordination site. Site control, substance identification and attribution remain unverified.",
        "people": ("Dinesh Muthu", "Roopa Ilan", "Senthil Nalan"),
        "brands": (("Xiaomi", "Redmi Note 12", "Android"), ("Apple", "iPhone SE", "iOS"), ("Samsung", "Galaxy M34", "Android")),
        "thread": "annex-inquiry",
        "messages": (
            "The annex photo was included in the conversation export. I do not know who took it.",
            "Roopa is in the address book under the same number as on the call log.",
            "Two devices list the annex in their location history. The photos have different timestamps.",
            "The evidence label in the photograph is unreadable. Wait for the laboratory report.",
        ),
        "photos": (("annex-side-view.png", "Synthetic exterior illustration of the fictional storage annex, used as an image comparison exhibit."),
                   ("sealed-container.png", "Synthetic exhibit image showing a sealed container with an unreadable label.")),
        "match": "Fictional storage annex vicinity", "finding": "Repeated visits near the possible coordination site",
        "assessment": "Several location observations group near the fictional storage annex. Calls, chat records and two preserved exhibits support a lead for further review. They do not independently establish a headquarters, prove who was present, or identify any substance.",
        "question": "annex photo was included",
        "search": "storage annex",
    },
    {
        "number": "CBD-26-041", "title": "Ganapathy Handset Recovery", "type": "Recovered property",
        "area": "Ganapathy", "position": (11.0472, 76.9904), "status": "OPEN",
        "incident": "2026-11-26T16:20:00+05:30",
        "caseFile": "Two handsets were submitted to a fictional property desk following a recovered-property report. The primary handset contains one missed call from a number also recorded in the Singanallur inquiry. The circumstances of the call and the identity of the caller are unverified.",
        "people": ("Ilan Nandhan", "Nila Arasu"),
        "brands": (("Samsung", "Galaxy A34", "Android"), ("Apple", "iPhone 11", "iOS")),
        "thread": "property-desk",
        "messages": (
            "The property desk receipt is in the conversation export. Keep the full thread for the owner.",
            "The recovered handset has an unread missed call with an unsaved number.",
            "The property desk logged both items separately. Compare the receipt timestamps.",
            "The person who reported the handsets could not identify the missed caller.",
        ),
        "photos": (),
        "linked_number": "+12025550130",
        "match": "Property intake vicinity", "finding": "Recovered handsets and a shared phone number",
        "assessment": "The receipt and device records support a recovered-property inquiry. One missed call references a number present in the Singanallur case. This is a shared identifier for follow-up, and the caller and relevance of the call still require confirmation.",
        "question": "property desk receipt is in the conversation export",
        "search": "property desk",
    },
)


def artifact(root, tag, text=None, **fields):
    element = ET.SubElement(root, tag, {key: str(value) for key, value in fields.items()})
    if text is not None:
        ET.SubElement(element, "body").text = text
    return element


def field(node, name, value):
    ET.SubElement(node, name).text = value


def photo_archive(root, images):
    archive = io.BytesIO()
    with zipfile.ZipFile(archive, "w", zipfile.ZIP_DEFLATED) as handle:
        handle.writestr(zipfile.ZipInfo("report.xml"), ET.tostring(root, encoding="utf-8", xml_declaration=True))
        for name in images:
            file = Path(__file__).with_name("investigation_exhibits") / name
            handle.writestr(zipfile.ZipInfo("media/" + name), file.read_bytes())
    return archive.getvalue()


def build_files(scenario_index, scenario):
    names = scenario["people"]
    people = tuple((name, f"+120255501{scenario_index * 10 + i:02d}", name.lower().replace(" ", ".") + "@example.com")
                   for i, name in enumerate(names))
    incident = datetime.fromisoformat(scenario["incident"])
    lat, lon = scenario["position"]
    label = scenario["match"] + " · " + scenario["area"] + ", Coimbatore"
    for index, (owner, number, email) in enumerate(people):
        root = ET.Element("UFDR")
        before = incident - timedelta(days=33)
        for day in range(33):
            for event in range(2 + day % 3 if index == 0 else int(day % 3 == index - 1)):
                peer = people[(event + day + index + 1) % len(people)][1]
                if peer == number:
                    peer = people[(index + 1) % len(people)][1]
                timestamp = (before + timedelta(days=day, minutes=event * 4)).isoformat()
                artifact(root, "callRecord", sender=number, receiver=peer, direction="outgoing",
                         durationSeconds=24 + ((day * 13 + event) % 97), timestamp=timestamp)
        for contact_name, phone, address in people:
            record = artifact(root, "contact", phone=phone, timestamp=before.isoformat())
            field(record, "name", contact_name)
            field(record, "email", address)

        account = artifact(root, "account", timestamp=before.isoformat())
        field(account, "displayName", owner)
        field(account, "service", "Telegram")
        field(account, "username", owner.lower().replace(" ", "."))
        field(account, "email", email)
        if index < 2 and scenario_index < 4:
            shared = artifact(root, "contact", phone="+12025550199", timestamp=before.isoformat())
            field(shared, "name", "Common handset repair desk")
            field(shared, "email", "repair.desk@example.com")

        for event in range(32 if index == 0 else 7):
            peer = people[(index + 1 + event % (len(people) - 1)) % len(people)][1]
            time = incident + timedelta(minutes=event - 14)
            if event % 3 == 0:
                artifact(root, "callRecord", sender=number, receiver=peer, direction="outgoing",
                         durationSeconds=19 + event * 3, timestamp=time.isoformat())
            else:
                artifact(root, "telegramMessage", scenario["messages"][event % 4], sender=peer, receiver=number,
                         groupId=scenario["thread"], direction="incoming", timestamp=time.isoformat())
        other = people[1][1]
        if index < 2:
            artifact(root, "smsMessage", scenario["messages"][0], sender=people[0][1], receiver=other,
                     direction="outgoing" if index == 0 else "incoming",
                     timestamp=(incident + timedelta(seconds=index * 22)).isoformat())
        artifact(root, "callRecord", sender=people[(index + 1) % len(people)][1], receiver=number,
                 direction="missed", durationSeconds=0, timestamp=(incident + timedelta(minutes=31)).isoformat())
        if index == 0 and scenario.get("linked_number"):
            artifact(root, "callRecord", sender=scenario["linked_number"], receiver=number, direction="missed",
                     durationSeconds=0, timestamp=(incident + timedelta(minutes=3)).isoformat())

        for minutes, shift_lat, shift_lon, source in (
            (-88, 0.0064 + index * 0.0008, -0.0053 + index * 0.0013, "GPS"),
            (-5, 0.00010, 0.00018, "GPS"), (0, 0, 0, "GPS"),
            (6, -0.00015, 0.00017, "GPS"),
            (36, -0.0056 - index * 0.0012, 0.0045 + index * 0.0012, "GPS"),
        ):
            point = artifact(root, "location", lat=f"{lat + shift_lat + index * 0.00012:.6f}",
                             lon=f"{lon + shift_lon + index * 0.00011:.6f}",
                             provider=source, accuracyMeters=8 + index * 3,
                             timestamp=(incident + timedelta(minutes=minutes, seconds=index * 34)).isoformat())
            field(point, "address", label if -5 <= minutes <= 6 else scenario["area"] + ", Coimbatore")
        wifi = artifact(root, "wifiNetwork", timestamp=(incident + timedelta(minutes=3, seconds=index * 29)).isoformat())
        field(wifi, "ssid", f"CB-{scenario['type'].upper()}-ARCHIVE")
        field(wifi, "bssid", f"02:00:00:26:{scenario_index:02d}:01")
        field(wifi, "address", label)
        artifact(wifi, "gps", lat=lat + index * 0.00012, lon=lon + index * 0.00011,
                 provider="Wi-Fi", accuracyMeters=36)

        if index == 0:
            for img_index, (filename, caption) in enumerate(scenario["photos"]):
                photo = artifact(root, "photo", timestamp=(incident + timedelta(minutes=2 + img_index)).isoformat())
                field(photo, "fileName", filename)
                field(photo, "caption", caption)
                field(photo, "address", label)
                artifact(photo, "gps", lat=lat + 0.00021, lon=lon - 0.00019, provider="Photo GPS", accuracyMeters=12)
            yield owner, "ufdr", photo_archive(root, [name for name, _ in scenario["photos"]])
        else:
            yield owner, "xml", ET.tostring(root, encoding="utf-8", xml_declaration=True)


def ensure_file(api, case_id, device_id, filename, source):
    expected = hashlib.sha256(source).hexdigest()
    entries = api.call(f"/cases/{case_id}/evidence-files")
    stored = next((entry for entry in entries if entry["originalFileName"] == filename), None)
    if stored:
        assert stored["sha256"] == expected and stored["deviceId"] == device_id, f"Fixture conflicts with {filename}"
        file_id = stored["id"]
    else:
        file_id = api.upload(case_id, device_id, filename, source)["evidenceFileId"]
    assert api.call(f"/evidence-files/{file_id}/verify", "POST")["status"] == "VERIFIED"
    assert api.call(f"/evidence-files/{file_id}/download") == source
    custody = f"/evidence-files/{file_id}/custody"
    if not any(event["action"] == "EVIDENCE_CUSTODY_TRANSFER" for event in api.call(custody)):
        api.call(custody + "/transfers", "POST", {
            "recipient": "Coimbatore Digital Evidence Unit",
            "reference": f"{filename} / forensic intake",
        }, status=204)
    return file_id


def prepare(api, reviewer, scenario_index, scenario, existing):
    number, title = scenario["number"], scenario["title"]
    case_id = existing.get(number)
    if case_id is None:
        case_id = api.call("/cases", "POST", {
            "caseNumber": number, "title": title,
            "description": scenario["caseFile"] + " All people, incidents, premises and device records in this investigation are fictional.",
            "status": scenario["status"], "priority": "HIGH", "leadInvestigator": "investigator",
            "category": scenario["type"], "caseType": "Mobile forensics",
            "location": scenario["area"] + ", Coimbatore, Tamil Nadu",
        })["id"]
    prefix = f"/cases/{case_id}"
    devices = {row["deviceName"]: row["id"] for row in api.call(prefix)["devices"]}
    file_ids = set()
    for index, ((owner, extension, source), (make, model, system)) in enumerate(zip(build_files(scenario_index, scenario), scenario["brands"]), 1):
        name = f"{owner} · {make} {model}"
        device_id = devices.get(name)
        if device_id is None:
            device_id = api.call("/devices", "POST", {
                "caseId": case_id, "manufacturer": make, "model": model, "deviceName": name,
                "operatingSystem": system, "acquisitionMethod": "IMPORTED_UFDR",
                "acquisitionStatus": "EXTRACTION_COMPLETED",
            })["id"]
        file_ids.add(ensure_file(api, case_id, device_id, f"{number.lower()}-handset-{index:02d}.{extension}", source))

    geo, comm, work = prefix + "/geospatial", prefix + "/communications", prefix + "/workspace"
    points = api.call(geo + "/points")["items"]
    assert {point["sourceFileId"] for point in points} == file_ids
    assert all(point["sourceRecordRef"] and point["accuracyMeters"] for point in points)
    assert api.call(geo + "/movement")["totalDistanceMeters"] > 0
    assert api.call(geo + "/clusters?minObservations=3")["items"]
    matches = api.call(geo + "/co-occurrences")
    assert matches["items"]
    assert csv_rows(api.call(geo + "/export")) == len(points) + 1
    stats = api.call(comm + "/stats")
    assert stats["total"] > 80 and stats["missed"] == len(file_ids) + int("linked_number" in scenario)
    assert sum(cell["count"] for cell in api.call(comm + "/heatmap")) == stats["total"]
    graph = api.call(comm + "/graph")
    assert graph["edges"] and graph["sharedContacts"]
    relationships = api.call(prefix + "/correlations")["relationships"]
    assert {"EXACT_SHARED_IDENTIFIER", "POSSIBLE_IDENTITY_LINK", "CORROBORATED_BY"} <= {row["type"] for row in relationships}
    timeline = api.call(f"/timeline?caseId={case_id}")
    assert timeline["totalDated"] > stats["total"]
    assert api.call(comm + "/behavior")["sufficientData"]
    query = urlencode({"incident": scenario["incident"], "beforeHours": 24, "afterHours": 24})
    assert api.call(comm + "/incident?" + query)["after"]["total"] > 0
    assert csv_rows(api.call(comm + "/export")) == stats["total"] + 1

    detection = api.call(comm + "/anomalies/detect", "POST")
    assert detection["sufficientData"]
    anomaly = next(row for row in detection["anomalies"]
                   if any(word in row["type"].lower() for word in ("frequency", "activity")) and row["evidenceIds"])
    if anomaly["status"] == "NEW":
        api.call(comm + f"/anomalies/{anomaly['id']}", "PATCH", {
            "status": "RELEVANT", "notes": "Activity changed near the incident window. Compare source records and check device clock differences.",
        })
    assert api.call(comm + f"/anomalies/{anomaly['id']}/reviews")[0]["status"] == "RELEVANT"

    observed = [point["evidenceId"] for point in points if point["artifactType"] == "PHOTO"]
    assert len(observed) == len(scenario["photos"])
    for evidence_id in observed:
        record = api.call(f"/evidence/{evidence_id}")["evidence"]
        image = Path(__file__).with_name("investigation_exhibits") / record["title"]
        assert api.call(f"/evidence/{evidence_id}/photo") == image.read_bytes()
    ids = observed + [point["evidenceId"] for point in points if point["artifactType"] == "LOCATION"][:3]
    workspace = api.call(work)
    if not workspace["notes"]:
        api.call(work + "/notes", "POST", {"title": "Investigation brief", "body": scenario["caseFile"]})
    if not workspace["bookmarks"]:
        for evidence_id in observed:
            api.call(work + "/bookmarks", "POST", {"evidenceId": evidence_id, "label": "Photographic exhibit"})
    finding = next((item for item in workspace["findings"] if item["title"] == scenario["finding"]), None)
    if finding is None:
        finding = api.call(work + "/findings", "POST", {
            "title": scenario["finding"], "description": scenario["assessment"], "evidenceIds": ids,
            "basis": "INFERENCE", "significance": "HIGH", "includeInReport": True,
        })
    path = work + f"/findings/{finding['id']}"
    if finding["reviewStatus"] == "DRAFT":
        finding = api.call(path + "/submit", "POST")
    if finding["reviewStatus"] == "NEEDS_REVIEW":
        finding = reviewer.call(path + "/review", "POST", {"decision": "REVIEWED", "comment": "Source records checked. Keep the stated attribution limits."})
    assert finding["reviewStatus"] == "REVIEWED"

    report_title = f"{title} · Mobile Evidence Report"
    reports = api.call(f"/reports?caseId={case_id}")
    report = next((item for item in reports if item["title"] == report_title), None)
    report = report or api.call(prefix + "/reports", "POST", {"title": report_title})
    report_detail = api.call(f"/reports/{report['id']}")
    analysis = report_detail["snapshot"]["investigationAnalysis"]
    assert report_detail["snapshotVerified"] and analysis["reviewedAnomalyCount"] >= 1
    assert analysis["communicationRecords"] == stats["total"]
    assert api.call(f"/reports/{report['id']}/pdf").startswith(b"%PDF")

    assistant = api.call(prefix + "/assistant", "POST", {"task": "SEARCH", "question": scenario["question"]})
    assert assistant["citations"] and api.call(prefix + "/assistant/analysis")["sections"]
    for citation in assistant["citations"]:
        assert api.call(f"/evidence/{citation['evidenceId']}")["evidence"]["caseId"] == case_id
    result = {"caseId": case_id, "name": title, "devices": len(file_ids), "locations": len(points),
              "coOccurrences": matches["totalElements"], "communications": stats["total"], "photos": len(observed),
              "reportId": report["id"], "incident": scenario["incident"]}
    print(json.dumps(result), flush=True)
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--origin", default="http://127.0.0.1:13100")
    parser.add_argument("--output", type=Path)
    options = parser.parse_args()
    if urlsplit(options.origin).hostname not in {"127.0.0.1", "localhost"}:
        parser.error("Use a dedicated local investigation workspace.")
    admin = Api(options.origin)
    admin.login("admin", os.environ["FORENSIGHT_QA_ADMIN_PASSWORD"])
    known = {case["number"] for case in CASES}
    existing = {item["caseNumber"]: item["id"] for item in admin.call("/cases?size=100")["items"]}
    if set(existing) - known:
        parser.error("This workspace has other investigations. Start a fresh isolated Compose project.")
    api = Api(options.origin)
    api.login("investigator")
    results = [prepare(api, admin, i, case, existing) for i, case in enumerate(CASES, 1)]
    dashboard = api.call("/dashboard")
    assert dashboard["cases"]["total"] == len(CASES)
    assert dashboard["evidence"]["devices"] == dashboard["evidence"]["files"] == sum(row["devices"] for row in results)
    assert dashboard["evidence"]["locationRecords"] == sum(row["locations"] for row in results)
    assert dashboard["evidence"]["communicationRecords"] == sum(row["communications"] for row in results)
    comparison = api.call(f"/cases/{results[0]['caseId']}/correlations?compareCaseIds={results[1]['caseId']}")
    assert any(row["type"] == "EXACT_SHARED_IDENTIFIER" for row in comparison["relationships"])
    linked = api.call(f"/cases/{results[3]['caseId']}/correlations?compareCaseIds={results[2]['caseId']}")
    summary, = linked["comparisons"]
    assert summary["totalSignals"] == 1 and summary["signals"][0]["label"] == CASES[3]["linked_number"]
    independent = api.call(f"/cases/{results[3]['caseId']}/correlations?compareCaseIds={results[0]['caseId']}")
    assert independent["comparisons"][0]["totalSignals"] == 0
    other = Api(options.origin)
    other.login(os.environ.get("FORENSIGHT_QA_OTHER_INVESTIGATOR", "inv01"))
    other.call(f"/cases/{results[0]['caseId']}/geospatial/points", status=403)
    if options.output:
        options.output.parent.mkdir(parents=True, exist_ok=True)
        options.output.write_text(json.dumps(results, indent=2) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()
