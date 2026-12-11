from fastapi import APIRouter, HTTPException

from app.config.settings import settings
from app.schemas.assist import AssistRequest, AssistResponse, ConfigResponse, SemanticMatch, SemanticRequest
from app.schemas.narrative import CopilotRequest, NarrativeRequest, NarrativeResponse
from app.services.ai_placeholder_service import assist, describe_config
from app.services import extractive, semantic
from app.services.gemini import chat, generate
from app.services.grounding import ground

router = APIRouter(prefix="/v1", tags=["Assistant"])


@router.get("/config", response_model=ConfigResponse)
def config() -> ConfigResponse:
    """Engine status. Never returns secrets."""
    return describe_config(settings)


@router.post("/assist", response_model=AssistResponse)
def assist_endpoint(request: AssistRequest) -> AssistResponse:
    return assist(request, settings)


@router.post("/assist/local", response_model=AssistResponse)
def local_assist_endpoint(request: AssistRequest) -> AssistResponse:
    return ground(extractive.run(request, concise=True), request.records)


@router.post("/assist/semantic", response_model=list[SemanticMatch])
def semantic_endpoint(request: SemanticRequest) -> list[SemanticMatch]:
    try:
        return semantic.rank(request)
    except (TimeoutError, ImportError, OSError, ValueError, RuntimeError):
        raise HTTPException(503, "Local semantic search is unavailable") from None


@router.post("/copilot", response_model=NarrativeResponse)
def copilot_endpoint(request: CopilotRequest) -> NarrativeResponse:
    return chat(request, settings)


@router.post("/narrative", response_model=NarrativeResponse)
def narrative_endpoint(request: NarrativeRequest) -> NarrativeResponse:
    return generate(request, settings)
