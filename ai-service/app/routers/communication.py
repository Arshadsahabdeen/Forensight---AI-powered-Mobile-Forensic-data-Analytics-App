"""Local communication-anomaly scoring. Identifiers are used only to count activity."""

from collections import Counter, defaultdict
from datetime import datetime, time, timedelta, timezone
from statistics import median

from fastapi import APIRouter
from pydantic import AwareDatetime, BaseModel, Field
from sklearn.ensemble import IsolationForest

router = APIRouter(prefix="/v1/communication")
MIN_BASELINE_DAYS = 5
MIN_ACTIVE_DAYS = 3
MODEL_BASELINE_DAYS = 21
WINDOW_DAYS = 7
UTC = timezone.utc


class CommunicationRecord(BaseModel):
    evidenceId: int = Field(gt=0)
    deviceId: int = Field(gt=0)
    timestamp: AwareDatetime
    direction: str | None = Field(default=None, max_length=40)
    contact: str | None = Field(default=None, max_length=300)
    application: str | None = Field(default=None, max_length=150)
    durationSeconds: float | None = Field(default=None, ge=0, le=9_223_372_036_854_775_807)
    type: str | None = Field(default=None, max_length=60)


class AnomalyRequest(BaseModel):
    records: list[CommunicationRecord] = Field(max_length=100_000)
    sensitivity: float = Field(default=0.1, ge=0.01, le=0.5)
    baselineDays: int = Field(default=30, ge=5, le=365)


class Anomaly(BaseModel):
    deviceId: int
    type: str
    windowStart: datetime
    windowEnd: datetime
    score: float
    observedValue: float
    expectedBaseline: float
    explanation: str
    evidenceIds: list[int]


class AnomalyResult(BaseModel):
    method: str
    sufficientData: bool
    anomalies: list[Anomaly]


def _features(records: list[CommunicationRecord], seen: set[str],
              applications: list[str]) -> dict[str, float]:
    contacts = {record.contact for record in records if record.contact}
    directions = Counter(record.direction.lower() for record in records if record.direction)
    durations = [record.durationSeconds for record in records if record.durationSeconds is not None]
    app_counts = Counter(record.application.lower() for record in records if record.application)
    hours = Counter(record.timestamp.astimezone(UTC).hour for record in records)
    direction_count = directions["incoming"] + directions["outgoing"]
    known_app_count = sum(app_counts.values())
    features = {
        "daily communication count": len(records),
        "busiest hour count": max(hours.values(), default=0),
        "unique contact count": len(contacts),
        "new contact count": len(contacts - seen),
        "average call duration (seconds)": sum(durations) / len(durations) if durations else 0,
        "total call duration (seconds)": sum(durations),
        "incoming share of known directions": directions["incoming"] / direction_count if direction_count else 0,
    }
    features.update({f"hour {hour:02d}:00 UTC count": hours[hour] for hour in range(24)})
    features.update({f"{app} usage share": app_counts[app] / known_app_count if known_app_count else 0
                     for app in applications})
    features["other application usage share"] = (
        (known_app_count - sum(app_counts[app] for app in applications)) / known_app_count if known_app_count else 0
    )
    return features


def _baseline_statistics(baseline: list[dict[str, float]]) -> dict[str, tuple[float, float]]:
    statistics = {}
    for feature in baseline[0]:
        values = [day[feature] for day in baseline]
        center = median(values)
        deviation = median(abs(value - center) for value in values)
        floor = 0.15 if "share" in feature else 1.0
        statistics[feature] = center, max(floor, 1.4826 * deviation, abs(center) * 0.1)
    return statistics


def _category(feature: str, observed: float, expected: float) -> str:
    if "duration" in feature:
        return "Unusual call duration"
    if "new contact" in feature:
        return "Change in newly observed contacts"
    if "application" in feature or "usage" in feature:
        return "Application usage change"
    if "direction" in feature:
        return "Communication direction change"
    if feature == "daily communication count":
        return "Elevated communication frequency" if observed > expected else "Reduced communication frequency"
    return "Unusual communication activity"


def _score_device(device_id: int, records: list[CommunicationRecord], sensitivity: float,
                  baseline_days: int) -> tuple[str | None, list[Anomaly]]:
    by_day: dict[datetime, list[CommunicationRecord]] = defaultdict(list)
    for record in records:
        day = datetime.combine(record.timestamp.astimezone(UTC).date(), time.min, UTC)
        by_day[day].append(record)
    last_day = max(by_day)
    earliest = min(by_day)
    calendar_days = (last_day - earliest).days + 1
    evaluation_days = min(WINDOW_DAYS, max(1, calendar_days // 4))
    recent_start = last_day - timedelta(days=evaluation_days - 1)
    baseline_start = max(earliest, recent_start - timedelta(days=baseline_days))
    if (recent_start - baseline_start).days < MIN_BASELINE_DAYS:
        return None, []
    baseline_records = [record for day, events in by_day.items() if baseline_start <= day < recent_start
                        for record in events]
    if len({record.timestamp.astimezone(UTC).date() for record in baseline_records}) < MIN_ACTIVE_DAYS:
        return None, []
    baseline_records.sort(key=lambda record: (record.timestamp, record.evidenceId))
    application_counts = Counter(record.application.lower() for record in baseline_records if record.application)
    applications = sorted(application_counts, key=lambda app: (-application_counts[app], app))[:8]
    seen = {record.contact for day, events in by_day.items() if day < baseline_start
            for record in events if record.contact}
    baseline = []
    recent = []
    for offset in range((last_day - baseline_start).days + 1):
        day = baseline_start + timedelta(days=offset)
        events = by_day.get(day, [])
        features = _features(events, seen, applications)
        seen.update(record.contact for record in events if record.contact)
        if day < recent_start:
            baseline.append(features)
        else:
            recent.append((day, events, features))

    statistics = _baseline_statistics(baseline)
    model = None
    if len(baseline) >= MODEL_BASELINE_DAYS and len({tuple(day.values()) for day in baseline}) >= 5:
        model = IsolationForest(n_estimators=100, contamination=sensitivity, random_state=42, n_jobs=1)
        model.fit([list(day.values()) for day in baseline])
    method = "isolation_forest" if model is not None else "statistical_fallback"
    model_scores = (model.decision_function([list(features.values()) for _, _, features in recent])
                    if model is not None else [0.0] * len(recent))
    anomalies = []
    for (day, events, features), model_score in zip(recent, model_scores, strict=True):
        feature = max(features, key=lambda key: abs(features[key] - statistics[key][0]) / statistics[key][1])
        observed = features[feature]
        expected, scale = statistics[feature]
        deviation = abs(observed - expected) / scale
        threshold = max(2.0, 4.5 - 5.0 * sensitivity)
        model_flagged = model is not None and model_score < -1e-8 and deviation >= 1.5
        if not model_flagged and deviation < threshold:
            continue
        # Tree leaves cannot distinguish a value just outside the training range from a much
        # larger burst in the same leaf. Keep a robust-deviation check even when the model fits.
        score = min(1.0, 0.5 + abs(float(model_score))) if model_flagged else deviation / (deviation + threshold)
        # A quiet day has no contemporaneous evidence. Cite representative baseline records explicitly.
        selected = events if events else baseline_records[-10:]
        references = [r.evidenceId for r in sorted(selected, key=lambda r: (r.timestamp, r.evidenceId))[:100]]
        explanation = (f"On this UTC day the {feature} was {observed:.2f}; the median across "
                       f"{len(baseline)} historical UTC days was {expected:.2f}. "
                       "Scores describe unusual recorded activity. Missing collection can mimic changes.")
        if model is not None and not model_flagged:
            explanation += " A robust deviation check identified an extreme feature value."
        if not events:
            explanation += " The linked records are historical baseline examples."
        anomalies.append(Anomaly(deviceId=device_id, type=_category(feature, observed, expected), windowStart=day,
                                 windowEnd=day+timedelta(days=1), score=round(score, 6), observedValue=observed,
                                 expectedBaseline=expected, explanation=explanation, evidenceIds=references))
    return method, anomalies


@router.post("/anomalies", response_model=AnomalyResult)
def detect_anomalies(request: AnomalyRequest) -> AnomalyResult:
    by_device: dict[int, list[CommunicationRecord]] = defaultdict(list)
    seen_ids = set()
    for record in sorted(request.records, key=lambda r: (r.timestamp, r.evidenceId)):
        if record.evidenceId not in seen_ids:
            by_device[record.deviceId].append(record)
            seen_ids.add(record.evidenceId)

    methods = set()
    findings = []
    for device_id, records in sorted(by_device.items()):
        method, anomalies = _score_device(device_id, records, request.sensitivity, request.baselineDays)
        if method is not None:
            methods.add(method)
        findings.extend(anomalies)
    findings.sort(key=lambda finding: (-finding.score, finding.deviceId, finding.windowStart))
    return AnomalyResult(method="+".join(sorted(methods)) if methods else "insufficient_data",
                         sufficientData=bool(methods), anomalies=findings[:100])
