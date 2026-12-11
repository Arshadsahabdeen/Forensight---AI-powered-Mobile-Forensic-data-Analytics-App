"""Local embedding retrieval. The model is downloaded at image build time."""

from collections import OrderedDict
from functools import lru_cache
from hashlib import sha256
from threading import Lock
from time import monotonic

from app.schemas.assist import SemanticMatch, SemanticRequest

MODEL = "BAAI/bge-small-en-v1.5"
MODEL_CACHE = "/app/models"
QUERY_PREFIX = "Represent this sentence for searching relevant passages: "
MIN_SCORE = 0.50
MAX_MATCHES = 12
MAX_CACHE_SIZE = 8192
_vectors = OrderedDict()
_lock = Lock()


def prepare_model() -> None:
    from fastembed import TextEmbedding

    list(TextEmbedding(model_name=MODEL, cache_dir=MODEL_CACHE, threads=2).embed(["Initialize model"]))


@lru_cache(maxsize=1)
def _model():
    from fastembed import TextEmbedding

    return TextEmbedding(model_name=MODEL, cache_dir=MODEL_CACHE, threads=2, local_files_only=True)


def rank(request: SemanticRequest) -> list[SemanticMatch]:
    """Rank the records supplied by the case-authorizing backend."""
    keyed = [(record.id, sha256(record.text.encode()).digest(), record.text) for record in request.records]
    deadline = monotonic() + 12
    if not _lock.acquire(timeout=1):
        raise TimeoutError("Embedding service is busy")
    try:
        model = _model()
        query = next(model.embed([QUERY_PREFIX + request.question]))
        missing = list({key: value for _, key, value in keyed if key not in _vectors}.items())
        for start in range(0, len(missing), 32):
            if monotonic() > deadline:
                raise TimeoutError("Embedding search timed out")
            batch = missing[start:start + 32]
            for (key, _), vector in zip(batch, model.embed([value for _, value in batch], batch_size=32), strict=True):
                _vectors[key] = vector
        matches = []
        for record_id, key, _ in keyed:
            _vectors.move_to_end(key)
            # BGE supplies normalized vectors, so the dot product is cosine similarity.
            score = float(query @ _vectors[key])
            if score >= MIN_SCORE:
                matches.append(SemanticMatch(id=record_id, score=score))
        return sorted(matches, key=lambda match: (-match.score, match.id))[:MAX_MATCHES]
    finally:
        while len(_vectors) > MAX_CACHE_SIZE:
            _vectors.popitem(last=False)
        _lock.release()
