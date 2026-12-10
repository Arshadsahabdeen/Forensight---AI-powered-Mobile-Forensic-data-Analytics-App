from typing import Literal

from pydantic import BaseModel, ConfigDict, Field


FactCode = Literal[
    "EVIDENCE_RECORDS", "DEVICES", "SOURCE_FILES", "TIMING_OBSERVATIONS",
    "LOCATION_OBSERVATIONS", "PARTICIPANT_OBSERVATIONS", "RELATIONSHIP_OBSERVATIONS",
    "PRIORITY_ARTIFACTS", "RELATED_CASES", "REVIEWED_FINDINGS", "EVIDENCE_LIMITATIONS",
    "SHARED_PHONE", "SHARED_EMAIL", "SHARED_WIFI", "SHARED_IDENTIFIER",
    "POSSIBLE_IDENTITY", "CORROBORATED_COMMUNICATION",
]


class Fact(BaseModel):
    model_config = ConfigDict(extra="forbid")

    code: FactCode
    count: int = Field(ge=0, le=10_000_000)
    secondCount: int | None = Field(default=None, ge=0, le=10_000_000)


class NarrativeRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    kind: Literal["CASE", "COMPARISON"]
    facts: list[Fact] = Field(min_length=1, max_length=14)


class CopilotRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    question: str = Field(min_length=1, max_length=1000)
    previousQuestions: list[str] = Field(default_factory=list, max_length=2)
    observations: list[str] = Field(default_factory=list, max_length=5)


class NarrativePoint(BaseModel):
    model_config = ConfigDict(extra="forbid")

    text: str = Field(min_length=1, max_length=360)
    refs: list[int] = Field(max_length=5)


class NarrativeContent(BaseModel):
    model_config = ConfigDict(extra="forbid")

    points: list[NarrativePoint] = Field(min_length=1, max_length=5)


class NarrativeResponse(BaseModel):
    status: Literal["GEMINI", "LOCAL", "LIMITED"]
    points: list[NarrativePoint] = Field(default_factory=list)
