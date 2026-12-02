from datetime import datetime, timedelta, timezone

from fastapi.testclient import TestClient

from app.main import app

client = TestClient(app)
START = datetime(2026, 9, 1, 12, tzinfo=timezone.utc)


def series(days: int, spike: int, device: int = 1) -> list[dict]:
    records = []
    for day in range(days):
        count = spike if day == days - 1 else 2 + day % 5
        for event in range(count):
            records.append({
                "evidenceId": 10_000 * device + len(records) + 1,
                "deviceId": device,
                "timestamp": (START + timedelta(days=day, minutes=event)).isoformat(),
                "direction": "incoming",
                "contact": "opaque-contact-1",
                "application": "SMS",
            })
    return records


def test_rejects_invalid_input_and_checks_data_coverage():
    assert client.post("/v1/communication/anomalies", json={"sensitivity": 0.9, "records": []}).status_code == 422
    payload = {"records": series(3, 10) + series(2, 1, device=2)}
    response = client.post("/v1/communication/anomalies", json=payload)
    assert response.status_code == 200
    assert response.json() == {"method": "insufficient_data", "sufficientData": False, "anomalies": []}


def test_statistical_fallback_cites_recent_evidence_without_contact_payload():
    records = series(12, 42)
    payload = {"records": records + records[:3], "baselineDays": 7}
    result = client.post("/v1/communication/anomalies", json=payload).json()
    assert result["method"] == "statistical_fallback"
    finding = result["anomalies"][0]
    assert finding["type"] == "Elevated communication frequency"
    assert finding["observedValue"] == 42
    assert finding["observedValue"] > finding["expectedBaseline"]
    assert finding["score"] > 0.5
    assert set(finding["evidenceIds"]) == {record["evidenceId"] for record in records[-42:]}
    assert "opaque-contact" not in finding["explanation"]


def test_isolation_forest_is_deterministic_on_reordered_inputs():
    records = series(34, 56)
    result = client.post("/v1/communication/anomalies", json={"records": records}).json()
    reordered = client.post("/v1/communication/anomalies", json={"records": list(reversed(records))}).json()
    assert result == reordered
    assert result["method"] == "isolation_forest"
    assert result["anomalies"]
    assert result["anomalies"][0]["deviceId"] == 1
    assert 0 <= result["anomalies"][0]["score"] <= 1
