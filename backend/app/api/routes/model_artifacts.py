from typing import Any

from fastapi import APIRouter, Depends, HTTPException, Request, Response, status
from fastapi.responses import FileResponse, JSONResponse

from app.core.deps import can_run_design_workshops, get_current_user
from app.services import asr_artifacts
from app.services.asr_artifacts import ArtifactVerdict, FileVerdict, ModelArtifact

router = APIRouter(prefix="/model-artifacts", tags=["model-artifacts"])

_FILE_ROUTE = "model_artifact_file"


def _visible_to(user: Any, artifact: ModelArtifact) -> bool:
    return artifact.kind != "speech" or can_run_design_workshops(user)


def _offered(user: Any) -> list[ModelArtifact]:
    return [a for a in asr_artifacts.offered_artifacts() if _visible_to(user, a)]


def _not_found(artifact_id: str) -> HTTPException:
    return HTTPException(
        status_code=status.HTTP_404_NOT_FOUND,
        detail=f"There is no model called “{artifact_id}”.",
    )


def _resolve(user: Any, artifact_id: str) -> ModelArtifact:
    artifact = asr_artifacts.offered_artifact_by_id(artifact_id)
    if artifact is None:
        raise _not_found(artifact_id)
    if not _visible_to(user, artifact):
        raise HTTPException(
            status_code=status.HTTP_403_FORBIDDEN,
            detail=(
                "The offline speech model is part of running a design workshop, so it needs a "
                "Designer, Admin or Master Admin account."
            ),
        )
    return artifact


def _file_payload(request: Request, verdict: FileVerdict) -> dict[str, Any]:
    return {
        "fileName": verdict.spec.file_name,
        "url": request.url_for(
            _FILE_ROUTE,
            artifact_id=verdict.artifact.artifact_id,
            file_name=verdict.spec.file_name,
        ).path,
        "mediaType": verdict.spec.media_type,
        "pinnedBytes": verdict.spec.bytes,
        "pinnedSha256": verdict.spec.sha256,
        "bytes": verdict.stat.st_size if verdict.ready and verdict.stat else None,
        "sha256": verdict.sha256 if verdict.ready else None,
        "available": verdict.ready,
        "unavailableReason": verdict.refusal.value if verdict.refusal else None,
        "detail": verdict.detail or None,
    }


def _kind_fields(artifact: ModelArtifact) -> dict[str, Any]:
    if isinstance(artifact, asr_artifacts.ImageModelArtifact):
        return {
            "role": artifact.role,
            "precision": artifact.precision,
            "minDeviceClass": artifact.min_device_class,
            "requiredAbis": list(artifact.required_abis),
            "web": {
                "minDeviceMemoryGb": artifact.web_min_device_memory_gb,
                "requiresWebGpu": artifact.web_requires_webgpu,
            },
            "licence": artifact.licence,
        }
    return {
        "quantisation": artifact.quantisation,
        "languages": list(artifact.languages),
        "languageNote": artifact.language_note,
    }


def _artifact_payload(request: Request, verdict: ArtifactVerdict) -> dict[str, Any]:
    artifact = verdict.artifact
    blocked = verdict.first_refusal
    return {
        "artifactId": artifact.artifact_id,
        "kind": artifact.kind,
        "version": artifact.version,
        **_kind_fields(artifact),
        "upstreamVersion": artifact.upstream_version,
        "provenance": artifact.provenance,
        "available": verdict.ready,
        "unavailableReason": blocked.refusal.value if blocked and blocked.refusal else None,
        "detail": blocked.detail if blocked else None,
        "pinnedTotalBytes": artifact.total_bytes,
        "totalBytes": verdict.total_bytes,
        "files": [_file_payload(request, f) for f in verdict.files],
    }


def _no_store(payload: dict[str, Any]) -> JSONResponse:
    return JSONResponse(payload, headers={"Cache-Control": "no-store, max-age=0"})


@router.get("")
async def list_model_artifacts(
    request: Request, current_user: Any = Depends(get_current_user)
) -> JSONResponse:
    verdicts = [await asr_artifacts.verify_artifact(a) for a in _offered(current_user)]
    return _no_store(
        {
            "artifacts": [_artifact_payload(request, v) for v in verdicts],
            "digestSource": (
                "Every sha256 here is computed from the bytes this endpoint serves, on each change "
                "to the file. It is not a signature, and a client must verify against the digest "
                "compiled into its own build rather than against this one."
            ),
        }
    )


@router.get("/{artifact_id}")
async def read_model_artifact(
    artifact_id: str, request: Request, current_user: Any = Depends(get_current_user)
) -> JSONResponse:
    artifact = _resolve(current_user, artifact_id)
    return _no_store(_artifact_payload(request, await asr_artifacts.verify_artifact(artifact)))


@router.get("/{artifact_id}/files/{file_name}", name=_FILE_ROUTE)
@router.head("/{artifact_id}/files/{file_name}", name=_FILE_ROUTE, include_in_schema=False)
async def download_model_artifact_file(
    artifact_id: str,
    file_name: str,
    current_user: Any = Depends(get_current_user),
) -> Response:
    artifact = _resolve(current_user, artifact_id)
    spec = artifact.file(file_name)
    if spec is None:
        raise HTTPException(
            status_code=status.HTTP_404_NOT_FOUND,
            detail=f"The {artifact_id} model has no file called “{file_name}”.",
        )

    verdict = await asr_artifacts.verify_file(artifact, spec)
    if not verdict.ready or verdict.path is None or verdict.stat is None or verdict.sha256 is None:
        raise HTTPException(status_code=status.HTTP_503_SERVICE_UNAVAILABLE, detail=verdict.detail)

    return FileResponse(
        path=verdict.path,
        stat_result=verdict.stat,
        media_type=spec.media_type,
        filename=spec.file_name,
        headers={
            "etag": f'"{verdict.sha256}"',
            "cache-control": "private, no-transform",
        },
    )
