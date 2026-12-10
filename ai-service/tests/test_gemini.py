from contextlib import closing
import json
from types import SimpleNamespace

import httpx
import pytest
from pydantic import ValidationError

from app.config.settings import Settings
from app.schemas.narrative import CopilotRequest, NarrativeRequest
from app.services import gemini


FACTS = NarrativeRequest(kind="COMPARISON", facts=[{"code": "SHARED_PHONE", "count": 1, "secondCount": 5}])


def configuration(tmp_path):
    return Settings(gemini_key_resource="projects/1234/locations/global/keys/key",
                    gemini_credentials_file="test-reader", gemini_state_file=str(tmp_path / "quota.sqlite3"))


def fake_google(monkeypatch, billed=False, reference=1, limited=False, expected_chat=None):
    calls = []
    real_client = httpx.Client

    def respond(request):
        calls.append(request.url.host)
        if request.url.host == "cloudbilling.googleapis.com":
            return httpx.Response(200, json={"billingEnabled": billed, "name": "projects/example-project/billingInfo"})
        if request.url.host == "apikeys.googleapis.com":
            return httpx.Response(200, json={"keyString": "test-token"})
        assert request.url.path.endswith("/gemini-3.1-flash-lite:generateContent")
        assert request.headers["x-goog-api-key"] == "test-token"
        payload = json.loads(request.content)
        assert set(payload) == {"systemInstruction", "contents", "generationConfig"}
        sent = json.loads(payload["contents"][0]["parts"][0]["text"])
        if expected_chat:
            assert sent == expected_chat
            assert "conversational" in payload["systemInstruction"]["parts"][0]["text"]
        else:
            assert sent["facts"] == [{"ref": 1, "code": "SHARED_PHONE", "count": 1, "secondCount": 5}]
        if limited:
            return httpx.Response(429)
        output = json.dumps({"points": [{"text": "A recorded phone appears in both cases.", "refs": [reference]}]})
        return httpx.Response(200, json={"candidates": [
            {"finishReason": "STOP", "content": {"parts": [{"text": output}]}}
        ]})

    monkeypatch.setattr(gemini.google.auth, "load_credentials_from_file", lambda *args, **kwargs: (
        SimpleNamespace(token="oauth-test", refresh=lambda request: None), None
    ))
    monkeypatch.setattr(gemini.httpx, "Client", lambda **kwargs: real_client(transport=httpx.MockTransport(respond), **kwargs))
    return calls


def test_verified_unbilled_project_uses_one_model_and_caches(monkeypatch, tmp_path):
    calls = fake_google(monkeypatch)
    settings = configuration(tmp_path)
    result = gemini.generate(FACTS, settings)
    assert result.status == "GEMINI" and result.points[0].refs == [1]
    assert gemini.generate(FACTS, settings) == result
    assert calls == ["cloudbilling.googleapis.com", "apikeys.googleapis.com", "generativelanguage.googleapis.com"]


def test_billing_enabled_never_reads_key_or_generates(monkeypatch, tmp_path):
    calls = fake_google(monkeypatch, billed=True)
    assert gemini.generate(FACTS, configuration(tmp_path)).status == "LOCAL"
    assert calls == ["cloudbilling.googleapis.com"]


def test_missing_credentials_and_unknown_facts_fail_closed():
    assert gemini.generate(FACTS, Settings()).status == "LOCAL"
    with pytest.raises(ValidationError):
        NarrativeRequest.model_validate({"kind": "CASE", "facts": [
            {"code": "EVIDENCE_RECORDS", "count": 1, "message": "private source text"}
        ]})


def test_rejects_unknown_references(monkeypatch, tmp_path):
    fake_google(monkeypatch, reference=70)
    assert gemini.generate(FACTS, configuration(tmp_path)).status == "LOCAL"


def test_429_pauses_project_without_generation_retries(monkeypatch, tmp_path):
    calls = fake_google(monkeypatch, limited=True)
    settings = configuration(tmp_path)
    assert gemini.generate(FACTS, settings).status == "LIMITED"
    assert gemini.generate(FACTS, settings).status == "LIMITED"
    assert calls.count("generativelanguage.googleapis.com") == 1


def test_limits_persist_across_connections(tmp_path):
    path = str(tmp_path / "quota.sqlite3")
    with closing(gemini.open_ledger(path)) as db:
        for _ in range(gemini.REQUESTS_PER_MINUTE):
            assert gemini.reserve(db, "1234", 400, 1000)
    with closing(gemini.open_ledger(path)) as db:
        assert not gemini.reserve(db, "1234", 400, 1059)
        for i in range(gemini.REQUESTS_PER_DAY - gemini.REQUESTS_PER_MINUTE):
            assert gemini.reserve(db, "1234", 400, 1061 + i * 61)
        assert not gemini.reserve(db, "1234", 400, 5000)


def test_copilot_requires_opt_in_and_verifies_billing_for_each_turn(monkeypatch, tmp_path):
    request = CopilotRequest(question="Why?", previousQuestions=["Which records show a link?"],
                             observations=["One phone identifier appears in both cases."])
    with monkeypatch.context() as mocks:
        calls = fake_google(mocks, expected_chat={
            "question": "Why?", "previousQuestions": ["Which records show a link?"],
            "observations": [{"ref": 1, "text": "One phone identifier appears in both cases."}],
        })
        settings = configuration(tmp_path)
        assert gemini.chat(request, settings).status == "LOCAL"
        assert calls == []
        settings.gemini_copilot_enabled = True
        assert gemini.chat(request, settings).points[0].refs == [1]
        assert gemini.chat(request, settings).status == "GEMINI"
        assert calls.count("cloudbilling.googleapis.com") == 2
        assert calls.count("generativelanguage.googleapis.com") == 2

    blocked = fake_google(monkeypatch, billed=True)
    assert gemini.chat(request, settings).status == "LOCAL"
    assert blocked == ["cloudbilling.googleapis.com"]


def test_operator_confirmed_key_is_scoped_to_copilot(monkeypatch, tmp_path):
    local_key = "fictional-test-key-fixture"
    key_file = tmp_path / "key"
    key_file.write_text(local_key, encoding="utf-8")
    settings = Settings(gemini_unbilled_project_key_file=str(key_file),
                        gemini_state_file=str(tmp_path / "quota.sqlite3"))
    request = CopilotRequest(question="How are these cases connected?", observations=["A phone appears in both cases."])
    calls = []
    real_client = httpx.Client

    def respond(outgoing):
        calls.append(outgoing.url.host)
        assert outgoing.headers["x-goog-api-key"] == local_key
        return httpx.Response(200, json={"candidates": [{"finishReason": "STOP", "content": {"parts": [
            {"text": json.dumps({"points": [{"text": "They share a recorded phone number.", "refs": [1]}]})}
        ]}}]})

    monkeypatch.setattr(gemini.httpx, "Client", lambda **kwargs: real_client(
        transport=httpx.MockTransport(respond), **kwargs))
    assert gemini.chat(request, settings).status == "LOCAL"
    settings.gemini_copilot_enabled = True
    assert gemini.generate(FACTS, settings).status == "LOCAL"
    for _ in range(gemini.REQUESTS_PER_MINUTE):
        assert gemini.chat(request, settings).status == "GEMINI"
    assert gemini.chat(request, settings).status == "LIMITED"
    assert calls == ["generativelanguage.googleapis.com"] * gemini.REQUESTS_PER_MINUTE
