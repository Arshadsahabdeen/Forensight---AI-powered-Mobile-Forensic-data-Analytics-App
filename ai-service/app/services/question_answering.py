"""Answers evidence questions with the record fields and quoted text available locally."""

import re
from datetime import datetime, timezone

from app.schemas.assist import AssistResponse, Citation, EvidenceRecord, Statement
from app.services.text import tokens

MAX_ANSWER_RECORDS = 8

_RECORD_REFERENCE = re.compile(
    r"\b(?:evidence(?:\s+(?:item|record))?|record|artifact)\s+"
    r"(?:(?:id|number|no\.)\s*)?[:#]?\s*([0-9]{1,18})\b|(?<![\w#])#([0-9]{1,18})\b",
    re.IGNORECASE,
)
_FOCUS = {
    "time": re.compile(r"\b(?:when|what (?:date|time)|timestamps?|time of day)\b"),
    "location": re.compile(r"\b(?:where|coordinates?|latitude|longitude|what location)\b"),
    "people": re.compile(r"\b(?:who|whom|sender|recipient|participants?)\b"),
}
_ORGANIZED = re.compile(r"\borgani[sz]ed\b")
_ROLE = re.compile(r"\b(?:responsible|behind|involved|owner|owns|belong|belongs|suspect|guilty)\b")
_QUESTION_WORDS = frozenset(
    "artifact artifacts attached contain contains content date detail details evidence event events "
    "file files found get give happen happened happening item items latitude location longitude mention mentions "
    "message occurred occur organised organized participant participants place provide receive received recipient "
    "record recorded recording say says send sender sent take tell time timestamp timestamps coordinates "
    "responsible behind involved owner owns belong belongs suspect guilty via".split()
)
_CITATION_LIKE = re.compile(r"\[(\d{1,12})\]")


def referenced_ids(question: str) -> list[int]:
    return list(dict.fromkeys(int(named or bare) for named, bare in _RECORD_REFERENCE.findall(question)))


def topic_terms(question: str) -> list[str]:
    return [term for term in tokens(question) if term not in _QUESTION_WORDS]


def _display(value: str, limit: int = 240) -> str:
    text = " ".join(value.split())
    text = _CITATION_LIKE.sub(r"［\1］", text)
    return text if len(text) <= limit else text[: limit - 1] + "…"


def _timestamp(label: str, time: str | None, status: str | None, original: str | None, zone: str | None) -> str:
    if status == "DATE_ONLY":
        date = original or (time.split("T", 1)[0] if time else None)
        return f"Recorded {label} is {_display(date)} (date only)" if date else f"Recorded {label} has date-only precision"
    if status == "UNPARSEABLE":
        value = f" ({_display(original)})" if original else ""
        return f"Recorded {label} could not be parsed{value}"
    if status == "MISSING" or not time:
        return f"No usable {label} was supplied"
    detail = {
        "EXACT": "explicit source timezone or epoch",
        "ASSUMED_UTC": "UTC assumed because the source timezone was unspecified",
        "LEGACY_IMPORT": "timestamp derivation is unknown for this legacy import",
    }.get(status, "timestamp derivation was not supplied")
    pieces = [f"Recorded {label} is {_display(time)} ({detail})"]
    if original and original != time:
        pieces.append(f"source value {_display(original)}")
    if zone:
        pieces.append(f"source timezone {_display(zone)}")
    return ", ".join(pieces)


def _short_time(label: str, time: str | None, status: str | None, original: str | None) -> str:
    if not time or status in {"DATE_ONLY", "UNPARSEABLE", "MISSING"}:
        return _timestamp(label, time, status, original, None)
    try:
        value = datetime.fromisoformat(time.replace("Z", "+00:00"))
    except ValueError:
        return _timestamp(label, time, status, original, None)
    if value.tzinfo is None:
        return _timestamp(label, time, status, original, None)
    utc = value.astimezone(timezone.utc)
    qualifier = {
        "ASSUMED_UTC": " (timezone assumed)",
        "LEGACY_IMPORT": " (source timezone unknown)",
    }.get(status, "")
    return f"{label.capitalize()}: {utc.day} {utc:%b %Y at %H:%M:%S} UTC{qualifier}"


def _location(record: EvidenceRecord) -> str:
    location = []
    if record.location and record.location.strip():
        location.append(f"place {_display(record.location)}")
    if (record.latitude is not None and -90 <= record.latitude <= 90
            and record.longitude is not None and -180 <= record.longitude <= 180):
        location.append(f"latitude/longitude {record.latitude}, {record.longitude}")
    if not location:
        return ""
    if record.locationSource:
        location.append(f"source {_display(record.locationSource)}")
    if record.locationAccuracyMeters is not None and 0 <= record.locationAccuracyMeters < float("inf"):
        location.append(f"reported accuracy {record.locationAccuracyMeters:g} m")
    return "Recorded location (" + ", ".join(location) + ")"


def _fields(values: tuple[tuple[str, str | None], ...]) -> str:
    return ", ".join(f"{label} {_display(value)}" for label, value in values if value and value.strip())


def _quote(record: EvidenceRecord, terms: list[str]) -> str:
    body = " ".join((record.content or record.title or "").split())
    if len(body) > 240:
        topic = set(terms)
        match = next((word for word in re.finditer(r"[\w@.+-]+", body) if topic.intersection(tokens(word.group()))), None)
        if match and match.start() > 160:
            start = body.rfind(" ", 0, match.start() - 60) + 1
            body = "…" + body[start:] if start > 0 else body
    return f"Record text “{_display(body)}”" if body else ""


def answer_question(question: str, records: list[EvidenceRecord], terms: list[str], limitations: list[str],
                    missing_ids: list[int], *, concise: bool = False) -> AssistResponse:
    if missing_ids:
        missing = ", ".join(str(value) for value in missing_ids)
        limitations.append(f"The requested record IDs {missing} were outside the supplied evidence.")
    if not records:
        if missing_ids:
            answer = "The requested evidence is outside the supplied records."
        elif not terms:
            answer = "Name a topic, identifier, or record ID to anchor the question."
        else:
            answer = "I could not find a supplied record for that topic."
        return AssistResponse(engine="extractive", task="ask", answer=answer, limitations=limitations)

    question = question.lower()
    focus = {name for name, pattern in _FOCUS.items() if pattern.search(question)}
    overview = not focus
    intro = []
    if "people" in focus:
        organized = _ORGANIZED.search(question)
        if organized:
            intro.append(f"The supplied records do not establish who {organized.group()} the event.")
        elif _ROLE.search(question):
            intro.append("The supplied records do not establish a person's identity or role in the event.")
        limitations.append("Source, target, and contact fields report identifiers as recorded. "
                           "They do not verify identity, device use, or responsibility.")
    if "time" in focus:
        limitations.append("An artifact timestamp may differ from the time of the event described in its text.")
    if "location" in focus:
        if not any(_location(record) for record in records[:MAX_ANSWER_RECORDS]):
            intro.append("There are no location fields in the records cited below. "
                         "Any place mentioned in a quote is recorded text.")
        else:
            limitations.append("A recorded location alone does not verify that a person was there.")
    if len(records) > MAX_ANSWER_RECORDS:
        limitations.append(f"Showing {MAX_ANSWER_RECORDS} of {len(records)} matching supplied records.")

    statements = []
    citations = []
    highlights = []
    for record in records[:MAX_ANSWER_RECORDS]:
        parts = [f"{_display(record.type, 100)} artifact" if record.type else "Evidence artifact"]
        artifact = _fields((
            ("source extraction", record.sourceFileName), ("title", record.title),
            ("file", record.fileName), ("record reference", record.sourceRecordRef),
            ("application", record.applicationSource), ("device", record.device),
        ))
        if artifact:
            parts.append(artifact)
        relevant = []
        if "time" in focus or (overview and (record.time or record.timestampStatus)):
            if concise and "time" in focus and (record.time or not record.locationEventTime):
                relevant.append(_short_time("record time", record.time, record.timestampStatus, record.originalTimestamp))
            parts.append(_timestamp("artifact timestamp", record.time, record.timestampStatus,
                                    record.originalTimestamp, record.originalTimezone))
        if overview or "location" in focus:
            if location := _location(record):
                parts.append(location)
                if "location" in focus:
                    relevant.append(location)
        if (overview or focus & {"location", "time"}) and (record.locationEventTime or record.locationTimestampStatus):
            parts.append(_timestamp("location timestamp", record.locationEventTime, record.locationTimestampStatus,
                                    record.locationOriginalTimestamp, record.locationOriginalTimezone))
            if concise and "time" in focus:
                relevant.append(_short_time("location time", record.locationEventTime, record.locationTimestampStatus,
                                            record.locationOriginalTimestamp))
        if overview or "people" in focus:
            people = _fields((
                ("source", record.source), ("target", record.target), ("phone", record.phoneNumber),
                ("contact name", record.contactName), ("group", record.communicationGroup),
                ("direction", record.communicationDirection),
            ))
            if people:
                parts.append("Recorded participants and communication fields (" + people + ")")
                if "people" in focus:
                    relevant.append("Recorded participants: " + people)
            elif "people" in focus:
                parts.append("No participant fields were supplied")
        if overview and record.callDurationSeconds is not None:
            parts.append(f"Recorded call duration {record.callDurationSeconds} seconds")
        if quote := _quote(record, terms):
            parts.append(quote)
        if concise and len(highlights) < 2:
            highlight = _display(". ".join(relevant) or quote or f"Matching record: {record.title or record.type or 'evidence artifact'}", 300)
            if highlight not in highlights:
                highlights.append(highlight)
        text = ". ".join(parts) + "."
        statements.append(Statement(text=text, kind="RECORD_FACT", evidenceIds=[record.id]))
        citations.append(Citation(evidenceId=record.id, reason="Supplies the artifact fields or quoted text."))

    paragraphs = highlights if concise else [f"{statement.text} [{statement.evidenceIds[0]}]" for statement in statements]
    if concise:
        if "location" in focus and not intro:
            intro.append("Device locations give leads about where to look for corroboration.")
        if "time" in focus:
            paragraphs.append("Record times may differ from the event time.")
        if "people" in focus and not intro:
            paragraphs.append("The recorded identifiers need independent confirmation.")
    answer = "\n\n".join(intro + paragraphs)
    return AssistResponse(engine="extractive", task="ask", answer=answer, statements=statements,
                          citations=citations, limitations=limitations)
