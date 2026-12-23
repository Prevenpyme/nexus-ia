"""Aplicación FastAPI (REST + WebSockets) para Nexus IA Bridge."""

from __future__ import annotations

import asyncio
import hashlib
import json
import logging
import secrets
import uuid
from contextlib import asynccontextmanager
from datetime import datetime, timedelta, timezone
from typing import Any

from fastapi import Depends, FastAPI, Header, HTTPException, Query, Request, WebSocket, WebSocketDisconnect, status
from fastapi.responses import FileResponse, HTMLResponse, JSONResponse

from . import __version__
from .attachments import (
    AttachmentValidationError,
    augment_instruction_with_attachments,
    save_validated_image_attachments,
)
from .backends import AcpBackend, AgentBackend, HeadlessStreamBackend
from .cloudflare_auth import AuthRateLimiter, CloudflareAccessVerifier, CloudflareAuthError
from .config import BridgeConfig
from .database import BridgeDatabase
from .explorer import ExplorerError
from .models import (
    ApprovalDecisionRequest,
    ApprovalOut,
    ApprovalPolicyResponse,
    ApprovalPolicyUpdateRequest,
    AuditEntryOut,
    CapabilitiesResponse,
    ConcurrencyUpdateRequest,
    ContinueWithContextRequest,
    ContinueWithContextResponse,
    ContinuityActivateRequest,
    ContinuityActivateResponse,
    ContinuityDeactivateRequest,
    ContinuityDeactivateResponse,
    ContinuityPreviewResponse,
    ContinuityUpdateRequest,
    ContinuityUpdateResponse,
    ConversationHistoryResponse,
    ConversationOut,
    ConversationUpdateRequest,
    CreateConversationRequest,
    CreateProvisioningCodeRequest,
    DeleteConversationResponse,
    DeviceOut,
    DiscoverAcpConversationsResponse,
    EventOut,
    ExplorerEntryOut,
    ExplorerFileResponse,
    ExplorerTreeResponse,
    HealthResponse,
    InstructionAcceptedResponse,
    JobOut,
    MessageSearchHitOut,
    ProjectContinuitySummaryResponse,
    ProjectGitDiffResponse,
    ProjectGitResponse,
    ProjectOut,
    ProjectPreferencesUpdateRequest,
    ProvisioningCodeResponse,
    QueueReorderRequest,
    QueueStateResponse,
    RedeemProvisioningCodeRequest,
    RedeemProvisioningCodeResponse,
    SendInstructionRequest,
    StatusResponse,
)
from .orchestrator import BridgeError, BridgeOrchestrator
from .security import extract_bearer_token, verify_token
from .web_ui import PROVISIONAL_WEB_UI_HTML

logger = logging.getLogger(__name__)


def build_default_backend(config: BridgeConfig) -> AgentBackend:
    if config.backend == "acp":
        return AcpBackend(agy_executable=config.agy_executable, use_sandbox=config.use_sandbox)
    if config.backend == "headless":
        return HeadlessStreamBackend(agy_executable=config.agy_executable, use_sandbox=config.use_sandbox)
    raise ValueError(f"Backend no soportado: {config.backend}")


def create_app(config: BridgeConfig, backend: AgentBackend | None = None) -> FastAPI:
    """Crea la instancia FastAPI de Nexus IA Bridge con inyección de dependencias."""
    db = BridgeDatabase(config.database_path)
    chosen_backend = backend if backend is not None else build_default_backend(config)
    orchestrator = BridgeOrchestrator(config=config, db=db, backend=chosen_backend)

    @asynccontextmanager
    async def lifespan(_app: FastAPI):
        await orchestrator.startup()
        try:
            yield
        finally:
            await orchestrator.shutdown()

    app = FastAPI(
        title="Nexus IA Bridge",
        version=__version__,
        description="Servidor intermediario seguro en Windows 11 para Nexus IA.",
        docs_url=None,
        redoc_url=None,
        openapi_url=None,
        lifespan=lifespan,
    )
    app.state.config = config
    app.state.orchestrator = orchestrator

    allowed_ip_set = set(config.allowed_client_ips)
    allowed_ts_user_set = {u.lower() for u in config.allowed_tailscale_users}
    auth_rate_limiter = AuthRateLimiter(max_failures=10, window_seconds=60, lockout_seconds=120)
    cf_verifier: CloudflareAccessVerifier | None = None
    if config.cloudflare_enabled:
        cf_verifier = CloudflareAccessVerifier(
            team_domain=config.cloudflare_team_domain,
            allowed_audiences=config.cloudflare_allowed_audiences,
            allowed_emails=config.cloudflare_allowed_emails,
            allowed_service_token_ids=config.cloudflare_allowed_service_token_ids,
            jwks_url=config.cloudflare_jwks_url or None,
            static_jwks=config.cloudflare_static_jwks,
        )

    def _hash_secret(raw: str) -> str:
        return hashlib.sha256(raw.encode("utf-8")).hexdigest()

    async def _authenticate_bearer_token(token: str | None) -> tuple[bool, str | None, str | None]:
        """Devuelve (ok, actor_label, device_id). Soporta tokens por dispositivo revocables y token primario."""
        if not token:
            return False, None, None
        dev = await db.verify_device_token_hash(_hash_secret(token))
        if dev is not None:
            return True, f"device:{dev['id']}:{dev['name']}", dev["id"]
        if verify_token(token, config.api_token):
            return True, "primary_token", None
        return False, None, None

    def _resolve_verified_client(peer_ip: str, headers: Any) -> tuple[bool, str, str, str]:
        """Separación estricta de transportes: Cloudflare Access JWT vs Tailscale Serve vs Local.
        Devuelve (allowed, effective_actor_ip, reason, transport_detected).
        """
        is_loopback = peer_ip in ("127.0.0.1", "::1")
        cf_jwt = str(headers.get("cf-access-jwt-assertion") or "").strip()

        # Ruta A: Cloudflare Tunnel + Zero Trust Access (siempre sobre loopback y con JWT RS256 verificado)
        if cf_jwt:
            if not (config.cloudflare_enabled and cf_verifier is not None and is_loopback):
                return False, peer_ip, "cloudflare_not_enabled_or_non_loopback", "cloudflare"
            try:
                ident = cf_verifier.verify_jwt(cf_jwt)
                cf_ip = str(headers.get("cf-connecting-ip") or peer_ip).strip()
                return True, f"cf:{ident.subject}@{cf_ip}", "cloudflare_jwt_ok", "cloudflare"
            except CloudflareAuthError as exc:
                return False, peer_ip, f"cloudflare_jwt_denied:{exc}", "cloudflare"

        # Anti-suplantación: rechazar cabeceras Cloudflare sueltas sin JWT verificado
        if headers.get("cf-access-authenticated-user-email") or headers.get("cf-connecting-ip"):
            if config.cloudflare_enabled:
                return False, peer_ip, "cloudflare_missing_verified_jwt", "cloudflare"

        # Ruta B: Tailscale Serve (proxy local confiable, conservando 100% las restricciones previas)
        effective_ip = peer_ip
        via_local_ts_proxy = (
            config.trust_local_tailscale_proxy
            and is_loopback
            and bool(headers.get("tailscale-user-login") or headers.get("x-forwarded-for"))
        )

        if via_local_ts_proxy:
            xff = str(headers.get("x-forwarded-for") or "").strip()
            if not xff:
                return False, peer_ip, "proxy_missing_xff", "tailscale"
            effective_ip = xff.split(",")[-1].strip()
            if allowed_ts_user_set:
                ts_user = str(headers.get("tailscale-user-login") or "").strip().lower()
                if ts_user not in allowed_ts_user_set:
                    return False, effective_ip, "tailscale_user_denied", "tailscale"
            if allowed_ip_set and effective_ip not in allowed_ip_set:
                return False, effective_ip, "ip_not_allowed", "tailscale"
            return True, effective_ip, "ok", "tailscale"

        if allowed_ip_set and effective_ip not in allowed_ip_set:
            return False, effective_ip, "ip_not_allowed", "local"

        transport = "tailscale" if effective_ip.startswith("100.") else "local"
        return True, effective_ip, "ok", transport

    @app.middleware("http")
    async def security_and_ip_middleware(request: Request, call_next: Any) -> Any:
        peer_ip = request.client.host if request.client else "unknown"
        allowed, effective_ip, reason, transport = _resolve_verified_client(peer_ip, request.headers)
        request.state.verified_actor = effective_ip
        request.state.transport_detected = transport
        if not allowed:
            await db.record_audit(
                "client_ip_denied",
                "denied",
                actor=effective_ip,
                resource_type="http",
                resource_id=request.url.path,
                details={"method": request.method, "peer_ip": peer_ip, "reason": reason, "transport": transport},
            )
            return JSONResponse(
                status_code=status.HTTP_403_FORBIDDEN,
                content={"detail": "Acceso denegado: dispositivo o transporte no autorizado."},
            )

        response = await call_next(request)
        response.headers["X-Content-Type-Options"] = "nosniff"
        response.headers["X-Frame-Options"] = "DENY"
        response.headers["Referrer-Policy"] = "no-referrer"
        response.headers["Cache-Control"] = "no-store"
        return response

    async def require_auth(
        request: Request,
        authorization: str | None = Header(default=None),
    ) -> str:
        rate_key = str(getattr(request.state, "verified_actor", None) or (request.client.host if request.client else "unknown"))
        blocked, retry_after = auth_rate_limiter.is_blocked(rate_key)
        if blocked:
            await db.record_audit(
                "auth_rate_limited",
                "denied",
                actor=rate_key,
                resource_type="http",
                resource_id=request.url.path,
                details={"retry_after": retry_after},
            )
            raise HTTPException(
                status_code=status.HTTP_429_TOO_MANY_REQUESTS,
                detail=f"Demasiados intentos de autenticación fallidos. Reintenta en {retry_after}s.",
                headers={"Retry-After": str(retry_after)},
            )

        token = extract_bearer_token(authorization)
        ok, token_actor, _device_id = await _authenticate_bearer_token(token)
        if not ok:
            auth_rate_limiter.record_failure(rate_key)
            await db.record_audit(
                "auth_failed",
                "denied",
                actor=rate_key,
                resource_type="http",
                resource_id=request.url.path,
                details={"method": request.method, "transport": getattr(request.state, "transport_detected", "local")},
            )
            raise HTTPException(
                status_code=status.HTTP_401_UNAUTHORIZED,
                detail="Autenticación requerida o token inválido/revocado.",
                headers={"WWW-Authenticate": "Bearer"},
            )
        auth_rate_limiter.record_success(rate_key)
        return f"{token_actor}@{rate_key}"

    def _raise_http(exc: BridgeError | ExplorerError) -> None:
        raise HTTPException(status_code=exc.status_code, detail=str(exc)) from exc

    # --- Interfaz web provisional (solo red privada, sin credenciales en HTML/URL) ---

    if config.enable_web_ui:
        _csp = (
            "default-src 'self'; "
            "script-src 'self' 'unsafe-inline'; "
            "style-src 'self' 'unsafe-inline'; "
            "connect-src 'self' ws: wss:; "
            "img-src 'self' data:; "
            "frame-ancestors 'none'"
        )

        @app.get("/", response_class=HTMLResponse, include_in_schema=False)
        @app.get("/ui", response_class=HTMLResponse, include_in_schema=False)
        async def provisional_web_ui() -> HTMLResponse:
            return HTMLResponse(
                content=PROVISIONAL_WEB_UI_HTML,
                headers={"Content-Security-Policy": _csp},
            )

    # --- Salud básica (sin información sensible) ---

    @app.get("/health", response_model=HealthResponse)
    async def health() -> HealthResponse:
        return HealthResponse(version=__version__)

    # --- API REST v1 autenticada ---

    @app.get("/api/v1/status", response_model=StatusResponse)
    async def get_status(request: Request, _actor: str = Depends(require_auth)) -> StatusResponse:
        data = await orchestrator.get_status()
        data["transport_detected"] = str(getattr(request.state, "transport_detected", "local"))
        return StatusResponse(**data)

    # --- Dispositivos revocables y aprovisionamiento de un solo uso (Fase 9) ---

    @app.get("/api/v1/devices", response_model=list[DeviceOut])
    async def list_devices(_actor: str = Depends(require_auth)) -> list[DeviceOut]:
        return [DeviceOut(**d) for d in await db.list_devices()]

    @app.post("/api/v1/devices/provisioning-code", response_model=ProvisioningCodeResponse, status_code=status.HTTP_201_CREATED)
    async def create_provisioning_code(
        body: CreateProvisioningCodeRequest,
        actor: str = Depends(require_auth),
    ) -> ProvisioningCodeResponse:
        raw_code = secrets.token_urlsafe(32)
        expires_at = (
            (datetime.now(timezone.utc) + timedelta(seconds=body.ttl_seconds))
            .isoformat(timespec="seconds")
            .replace("+00:00", "Z")
        )
        await db.create_provisioning_code(
            code_hash=_hash_secret(raw_code),
            device_name=body.device_name.strip(),
            allowed_transport=body.allowed_transport,
            expires_at=expires_at,
        )
        await db.record_audit(
            "device_provisioning_code_created",
            "ok",
            actor=actor,
            resource_type="device",
            details={"device_name": body.device_name.strip(), "allowed_transport": body.allowed_transport, "expires_at": expires_at},
        )
        qr_payload = json.dumps(
            {
                "type": "nexus_ia_provision_v1",
                "code": raw_code,
                "device_name": body.device_name.strip(),
                "transport": body.allowed_transport,
                "expires_at": expires_at,
            },
            ensure_ascii=False,
        )
        return ProvisioningCodeResponse(
            provisioning_code=raw_code,
            device_name=body.device_name.strip(),
            allowed_transport=body.allowed_transport,
            expires_at=expires_at,
            qr_payload=qr_payload,
        )

    @app.post("/api/v1/devices/provision/redeem", response_model=RedeemProvisioningCodeResponse, status_code=status.HTTP_201_CREATED)
    async def redeem_provisioning_code(
        request: Request,
        body: RedeemProvisioningCodeRequest,
    ) -> RedeemProvisioningCodeResponse:
        rate_key = str(getattr(request.state, "verified_actor", None) or (request.client.host if request.client else "unknown"))
        blocked, retry_after = auth_rate_limiter.is_blocked(rate_key)
        if blocked:
            raise HTTPException(
                status_code=status.HTTP_429_TOO_MANY_REQUESTS,
                detail=f"Demasiados intentos fallidos. Reintenta en {retry_after}s.",
            )
        redeemed = await db.redeem_provisioning_code(_hash_secret(body.provisioning_code.strip()))
        if redeemed is None:
            auth_rate_limiter.record_failure(rate_key)
            await db.record_audit("device_provision_redeem_failed", "denied", actor=rate_key, resource_type="device")
            raise HTTPException(
                status_code=status.HTTP_401_UNAUTHORIZED,
                detail="Código de aprovisionamiento inválido, ya utilizado o caducado.",
            )
        auth_rate_limiter.record_success(rate_key)
        device_id = f"dev-{uuid.uuid4().hex[:12]}"
        device_token = f"nxdev_{secrets.token_urlsafe(36)}"
        final_name = (body.device_name or redeemed["device_name"]).strip()
        dev = await db.create_device(
            device_id=device_id,
            name=final_name,
            token_hash=_hash_secret(device_token),
            transport=redeemed["allowed_transport"],
        )
        await db.record_audit(
            "device_provisioned",
            "ok",
            actor=rate_key,
            resource_type="device",
            resource_id=device_id,
            details={"name": final_name, "transport": redeemed["allowed_transport"]},
        )
        return RedeemProvisioningCodeResponse(device=DeviceOut(**dev), device_token=device_token)

    @app.post("/api/v1/devices/{device_id}/revoke", response_model=DeviceOut)
    async def revoke_device(
        device_id: str,
        actor: str = Depends(require_auth),
    ) -> DeviceOut:
        revoked = await db.revoke_device(device_id)
        if revoked is None:
            raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Dispositivo no encontrado.")
        await db.record_audit(
            "device_revoked",
            "ok",
            actor=actor,
            resource_type="device",
            resource_id=device_id,
            details={"name": revoked["name"]},
        )
        return DeviceOut(**revoked)

    @app.get("/api/v1/capabilities", response_model=CapabilitiesResponse)
    async def get_capabilities(_actor: str = Depends(require_auth)) -> CapabilitiesResponse:
        data = await orchestrator.get_capabilities()
        return CapabilitiesResponse(**data)

    @app.get("/api/v1/projects", response_model=list[ProjectOut])
    async def list_projects(
        refresh: bool = Query(default=False),
        _actor: str = Depends(require_auth),
    ) -> list[ProjectOut]:
        return [ProjectOut(**p) for p in await orchestrator.list_projects(force_refresh=refresh)]

    # --- Explorador de proyectos de SOLO LECTURA y Git (Fase 7B) ---

    @app.get("/api/v1/projects/{project_id}/tree", response_model=ExplorerTreeResponse)
    async def get_project_tree(
        project_id: str,
        path: str = Query(default="", max_length=1024),
        include_hidden: bool = Query(default=False),
        actor: str = Depends(require_auth),
    ) -> ExplorerTreeResponse:
        try:
            data = await orchestrator.get_project_tree(
                project_id, rel_path=path, include_hidden=include_hidden, actor=actor
            )
            return ExplorerTreeResponse(**data)
        except (BridgeError, ExplorerError) as exc:
            _raise_http(exc)

    @app.get("/api/v1/projects/{project_id}/file", response_model=ExplorerFileResponse)
    async def get_project_file(
        project_id: str,
        path: str = Query(..., min_length=1, max_length=1024),
        actor: str = Depends(require_auth),
    ) -> ExplorerFileResponse:
        try:
            data = await orchestrator.read_project_file(project_id, rel_path=path, actor=actor)
            return ExplorerFileResponse(**data)
        except (BridgeError, ExplorerError) as exc:
            _raise_http(exc)

    @app.get("/api/v1/projects/{project_id}/download")
    async def download_project_file(
        project_id: str,
        path: str = Query(..., min_length=1, max_length=1024),
        actor: str = Depends(require_auth),
    ) -> FileResponse:
        try:
            file_path, filename, mime = await orchestrator.prepare_project_download(
                project_id, rel_path=path, actor=actor
            )
            return FileResponse(path=str(file_path), filename=filename, media_type=mime)
        except (BridgeError, ExplorerError) as exc:
            _raise_http(exc)

    @app.get("/api/v1/projects/{project_id}/recent-files", response_model=list[ExplorerEntryOut])
    async def get_project_recent_files(
        project_id: str,
        limit: int = Query(default=25, ge=1, le=100),
        _actor: str = Depends(require_auth),
    ) -> list[ExplorerEntryOut]:
        try:
            rows = await orchestrator.get_project_recent_files(project_id, limit=limit)
            return [ExplorerEntryOut(**r) for r in rows]
        except (BridgeError, ExplorerError) as exc:
            _raise_http(exc)

    @app.get("/api/v1/projects/{project_id}/git", response_model=ProjectGitResponse)
    async def get_project_git(
        project_id: str,
        actor: str = Depends(require_auth),
    ) -> ProjectGitResponse:
        try:
            data = await orchestrator.get_project_git(project_id, actor=actor)
            return ProjectGitResponse(**data)
        except (BridgeError, ExplorerError) as exc:
            _raise_http(exc)

    @app.get("/api/v1/projects/{project_id}/git/diff", response_model=ProjectGitDiffResponse)
    async def get_project_git_diff(
        project_id: str,
        path: str | None = Query(default=None, max_length=1024),
        actor: str = Depends(require_auth),
    ) -> ProjectGitDiffResponse:
        try:
            data = await orchestrator.get_project_git_diff(project_id, rel_path=path, actor=actor)
            return ProjectGitDiffResponse(**data)
        except (BridgeError, ExplorerError) as exc:
            _raise_http(exc)

    @app.patch("/api/v1/projects/{project_id}/preferences", response_model=ProjectOut)
    async def update_project_preferences(
        project_id: str,
        body: ProjectPreferencesUpdateRequest,
        actor: str = Depends(require_auth),
    ) -> ProjectOut:
        try:
            updated = await orchestrator.update_project_preferences(
                project_id,
                alias=body.alias,
                favorite=body.favorite,
                mark_accessed=body.mark_accessed,
                actor=actor,
            )
            return ProjectOut(**updated)
        except BridgeError as exc:
            _raise_http(exc)

    @app.post(
        "/api/v1/projects/{project_id}/discover-acp-conversations",
        response_model=DiscoverAcpConversationsResponse,
    )
    async def discover_acp_conversations(
        project_id: str,
        import_missing: bool = Query(default=True),
        actor: str = Depends(require_auth),
    ) -> DiscoverAcpConversationsResponse:
        try:
            res = await orchestrator.discover_acp_conversations(
                project_id,
                import_missing=import_missing,
                actor=actor,
            )
            return DiscoverAcpConversationsResponse(**res)
        except BridgeError as exc:
            _raise_http(exc)

    @app.post("/api/v1/conversations", response_model=ConversationOut, status_code=status.HTTP_201_CREATED)
    async def create_conversation(
        body: CreateConversationRequest,
        actor: str = Depends(require_auth),
    ) -> ConversationOut:
        try:
            conv = await orchestrator.create_conversation(
                body.project_id,
                title=body.title,
                model=body.model,
                mode=body.mode,
                reasoning_effort=body.reasoning_effort,
                actor=actor,
            )
            return ConversationOut(**conv)
        except BridgeError as exc:
            _raise_http(exc)

    # --- Continuidad bidireccional Desktop <-> Nexus IA (Fase 8) ---

    @app.get("/api/v1/projects/{project_id}/continuity", response_model=ProjectContinuitySummaryResponse)
    async def get_project_continuity(
        project_id: str,
        _actor: str = Depends(require_auth),
    ) -> ProjectContinuitySummaryResponse:
        try:
            data = await orchestrator.get_project_continuity_summary(project_id)
            return ProjectContinuitySummaryResponse(**data)
        except BridgeError as exc:
            _raise_http(exc)

    @app.get("/api/v1/projects/{project_id}/continuity/preview", response_model=ContinuityPreviewResponse)
    async def preview_project_continuity(
        project_id: str,
        install_workspace_hook: bool = Query(default=True),
        _actor: str = Depends(require_auth),
    ) -> ContinuityPreviewResponse:
        try:
            data = await orchestrator.preview_project_continuity(
                project_id,
                install_workspace_hook=install_workspace_hook,
            )
            return ContinuityPreviewResponse(**data)
        except BridgeError as exc:
            _raise_http(exc)

    @app.post("/api/v1/projects/{project_id}/continuity/activate", response_model=ContinuityActivateResponse)
    async def activate_project_continuity(
        project_id: str,
        body: ContinuityActivateRequest | None = None,
        actor: str = Depends(require_auth),
    ) -> ContinuityActivateResponse:
        try:
            req = body or ContinuityActivateRequest()
            data = await orchestrator.activate_project_continuity(
                project_id,
                install_workspace_hook=req.install_workspace_hook,
                actor=actor,
            )
            return ContinuityActivateResponse(**data)
        except BridgeError as exc:
            _raise_http(exc)

    @app.post("/api/v1/projects/{project_id}/continuity/deactivate", response_model=ContinuityDeactivateResponse)
    async def deactivate_project_continuity(
        project_id: str,
        body: ContinuityDeactivateRequest | None = None,
        actor: str = Depends(require_auth),
    ) -> ContinuityDeactivateResponse:
        try:
            req = body or ContinuityDeactivateRequest()
            data = await orchestrator.deactivate_project_continuity(
                project_id,
                restore_backup=req.restore_backup,
                remove_context_files=req.remove_context_files,
                actor=actor,
            )
            return ContinuityDeactivateResponse(**data)
        except BridgeError as exc:
            _raise_http(exc)

    @app.post("/api/v1/projects/{project_id}/continuity/update", response_model=ContinuityUpdateResponse)
    async def update_project_continuity(
        project_id: str,
        body: ContinuityUpdateRequest,
        actor: str = Depends(require_auth),
    ) -> ContinuityUpdateResponse:
        try:
            data = await orchestrator.update_project_continuity(
                project_id,
                origin=body.origin,
                expected_revision=body.expected_revision,
                current_objective=body.current_objective,
                work_status=body.work_status,
                completed_tasks=body.completed_tasks,
                pending_tasks=body.pending_tasks,
                technical_decisions=body.technical_decisions,
                known_errors=body.known_errors,
                test_status=body.test_status,
                next_step=body.next_step,
                recent_change_note=body.recent_change_note,
                actor=actor,
            )
            return ContinuityUpdateResponse(**data)
        except BridgeError as exc:
            _raise_http(exc)

    @app.post(
        "/api/v1/projects/{project_id}/continuity/continue",
        response_model=ContinueWithContextResponse,
        status_code=status.HTTP_202_ACCEPTED,
    )
    async def continue_project_with_context(
        project_id: str,
        body: ContinueWithContextRequest,
        actor: str = Depends(require_auth),
    ) -> ContinueWithContextResponse:
        try:
            data = await orchestrator.continue_project_with_context(
                project_id,
                instruction=body.instruction,
                input_source=body.input_source,
                client_request_id=body.client_request_id,
                model=body.model,
                mode=body.mode,
                reasoning_effort=body.reasoning_effort,
                allow_despite_activity_warning=body.allow_despite_activity_warning,
                actor=actor,
            )
            return ContinueWithContextResponse(**data)
        except BridgeError as exc:
            _raise_http(exc)

    @app.get("/api/v1/conversations", response_model=list[ConversationOut])
    async def list_conversations(
        project_id: str | None = Query(default=None),
        include_archived: bool = Query(default=False),
        favorite_only: bool = Query(default=False),
        query: str | None = Query(default=None),
        search_messages: bool = Query(default=False),
        limit: int = Query(default=50, ge=1, le=200),
        _actor: str = Depends(require_auth),
    ) -> list[ConversationOut]:
        try:
            rows = await orchestrator.list_conversations(
                project_id=project_id,
                include_archived=include_archived,
                favorite_only=favorite_only,
                query=query,
                search_messages=search_messages,
                limit=limit,
            )
            return [ConversationOut(**r) for r in rows]
        except BridgeError as exc:
            _raise_http(exc)

    @app.get("/api/v1/conversations/{conversation_id}", response_model=ConversationOut)
    async def get_conversation(
        conversation_id: str,
        _actor: str = Depends(require_auth),
    ) -> ConversationOut:
        try:
            conv = await orchestrator.get_conversation(conversation_id)
            return ConversationOut(**conv)
        except BridgeError as exc:
            _raise_http(exc)

    @app.patch("/api/v1/conversations/{conversation_id}", response_model=ConversationOut)
    async def update_conversation(
        conversation_id: str,
        body: ConversationUpdateRequest,
        actor: str = Depends(require_auth),
    ) -> ConversationOut:
        try:
            conv = await orchestrator.update_conversation(
                conversation_id,
                title=body.title,
                favorite=body.favorite,
                archived=body.archived,
                model=body.model,
                mode=body.mode,
                reasoning_effort=body.reasoning_effort,
                actor=actor,
            )
            return ConversationOut(**conv)
        except BridgeError as exc:
            _raise_http(exc)

    @app.post(
        "/api/v1/conversations/{conversation_id}/fork",
        response_model=ConversationOut,
        status_code=status.HTTP_201_CREATED,
    )
    async def fork_conversation(
        conversation_id: str,
        title: str | None = Query(default=None, max_length=200),
        actor: str = Depends(require_auth),
    ) -> ConversationOut:
        try:
            conv = await orchestrator.fork_conversation(conversation_id, title=title, actor=actor)
            return ConversationOut(**conv)
        except BridgeError as exc:
            _raise_http(exc)

    @app.delete("/api/v1/conversations/{conversation_id}", response_model=DeleteConversationResponse)
    async def delete_conversation(
        conversation_id: str,
        confirm: bool = Query(default=False),
        actor: str = Depends(require_auth),
    ) -> DeleteConversationResponse:
        try:
            res = await orchestrator.delete_conversation(conversation_id, confirm=confirm, actor=actor)
            return DeleteConversationResponse(**res)
        except BridgeError as exc:
            _raise_http(exc)

    @app.get("/api/v1/conversations/{conversation_id}/history", response_model=ConversationHistoryResponse)
    async def get_conversation_history(
        conversation_id: str,
        _actor: str = Depends(require_auth),
    ) -> ConversationHistoryResponse:
        try:
            hist = await orchestrator.get_conversation_history(conversation_id)
            return ConversationHistoryResponse(**hist)
        except BridgeError as exc:
            _raise_http(exc)

    @app.get("/api/v1/messages/search", response_model=list[MessageSearchHitOut])
    async def search_messages(
        q: str = Query(..., min_length=1, max_length=200),
        project_id: str | None = Query(default=None),
        conversation_id: str | None = Query(default=None),
        limit: int = Query(default=30, ge=1, le=100),
        _actor: str = Depends(require_auth),
    ) -> list[MessageSearchHitOut]:
        try:
            hits = await orchestrator.search_messages(
                q,
                project_id=project_id,
                conversation_id=conversation_id,
                limit=limit,
            )
            return [MessageSearchHitOut(**h) for h in hits]
        except BridgeError as exc:
            _raise_http(exc)

    @app.post(
        "/api/v1/conversations/{conversation_id}/instructions",
        response_model=InstructionAcceptedResponse,
        status_code=status.HTTP_202_ACCEPTED,
    )
    async def submit_instruction(
        conversation_id: str,
        body: SendInstructionRequest,
        actor: str = Depends(require_auth),
    ) -> InstructionAcceptedResponse:
        try:
            prompt_text = body.text
            display_text: str | None = None
            if body.attachments:
                conv = await orchestrator.get_conversation(conversation_id)
                project = orchestrator._resolve_authorized_project(conv["project_id"])
                try:
                    saved_atts = save_validated_image_attachments(project.path, body.attachments)
                except AttachmentValidationError as exc:
                    raise HTTPException(
                        status_code=status.HTTP_400_BAD_REQUEST,
                        detail={"error": "invalid_attachment", "message": str(exc)},
                    ) from exc
                prompt_text, display_text = augment_instruction_with_attachments(body.text, saved_atts)

            job, deduplicated, queued = await orchestrator.submit_instruction(
                conversation_id,
                prompt_text,
                client_request_id=body.client_request_id,
                input_source=body.input_source,
                model=body.model,
                mode=body.mode,
                reasoning_effort=body.reasoning_effort,
                enqueue_if_busy=body.enqueue_if_busy,
                allow_despite_activity_warning=body.allow_despite_activity_warning,
                actor=actor,
                display_text=display_text,
            )
            return InstructionAcceptedResponse(job=JobOut(**job), deduplicated=deduplicated, queued=queued)
        except BridgeError as exc:
            _raise_http(exc)

    @app.get("/api/v1/jobs", response_model=list[JobOut])
    async def list_jobs(
        conversation_id: str | None = Query(default=None),
        project_id: str | None = Query(default=None),
        active_only: bool = Query(default=False),
        limit: int = Query(default=50, ge=1, le=200),
        _actor: str = Depends(require_auth),
    ) -> list[JobOut]:
        try:
            rows = await orchestrator.list_jobs(
                conversation_id=conversation_id,
                project_id=project_id,
                active_only=active_only,
                limit=limit,
            )
            return [JobOut(**r) for r in rows]
        except BridgeError as exc:
            _raise_http(exc)

    @app.get("/api/v1/jobs/{job_id}", response_model=JobOut)
    async def get_job(
        job_id: str,
        _actor: str = Depends(require_auth),
    ) -> JobOut:
        try:
            job = await orchestrator.get_job(job_id)
            return JobOut(**job)
        except BridgeError as exc:
            _raise_http(exc)

    @app.post("/api/v1/jobs/{job_id}/cancel", response_model=JobOut)
    async def cancel_job(
        job_id: str,
        actor: str = Depends(require_auth),
    ) -> JobOut:
        try:
            job = await orchestrator.cancel_job(job_id, actor=actor)
            return JobOut(**job)
        except BridgeError as exc:
            _raise_http(exc)

    @app.post("/api/v1/jobs/{job_id}/acknowledge-recovery", response_model=JobOut)
    async def acknowledge_job_recovery(
        job_id: str,
        resume_if_paused: bool = Query(default=False),
        actor: str = Depends(require_auth),
    ) -> JobOut:
        try:
            job = await orchestrator.acknowledge_job_recovery(
                job_id,
                resume_if_paused=resume_if_paused,
                actor=actor,
            )
            return JobOut(**job)
        except BridgeError as exc:
            _raise_http(exc)

    @app.get("/api/v1/queue", response_model=QueueStateResponse)
    async def get_queue(_actor: str = Depends(require_auth)) -> QueueStateResponse:
        data = await orchestrator.get_queue_state()
        return QueueStateResponse(**data)

    @app.post("/api/v1/queue/reorder", response_model=QueueStateResponse)
    async def reorder_queue(
        body: QueueReorderRequest,
        actor: str = Depends(require_auth),
    ) -> QueueStateResponse:
        data = await orchestrator.reorder_queue(body.job_ids, actor=actor)
        return QueueStateResponse(**data)

    @app.patch("/api/v1/settings/concurrency", response_model=QueueStateResponse)
    async def update_concurrency(
        body: ConcurrencyUpdateRequest,
        actor: str = Depends(require_auth),
    ) -> QueueStateResponse:
        try:
            data = await orchestrator.update_max_concurrent_jobs(body.max_concurrent_jobs, actor=actor)
            return QueueStateResponse(**data)
        except BridgeError as exc:
            _raise_http(exc)

    @app.patch("/api/v1/settings/approval-policy", response_model=ApprovalPolicyResponse)
    async def update_approval_policy(
        body: ApprovalPolicyUpdateRequest,
        actor: str = Depends(require_auth),
    ) -> ApprovalPolicyResponse:
        try:
            data = await orchestrator.update_approval_policy(body.approval_policy, actor=actor)
            return ApprovalPolicyResponse(**data)
        except BridgeError as exc:
            _raise_http(exc)

    @app.get("/api/v1/approvals", response_model=list[ApprovalOut])
    async def list_approvals(
        pending_only: bool = Query(default=True),
        conversation_id: str | None = Query(default=None),
        _actor: str = Depends(require_auth),
    ) -> list[ApprovalOut]:
        rows = await orchestrator.list_approvals(
            pending_only=pending_only,
            conversation_id=conversation_id,
        )
        return [ApprovalOut(**r) for r in rows]

    @app.post("/api/v1/approvals/{approval_id}/decision", response_model=ApprovalOut)
    async def decide_approval(
        approval_id: str,
        body: ApprovalDecisionRequest,
        actor: str = Depends(require_auth),
    ) -> ApprovalOut:
        try:
            resolved = await orchestrator.decide_approval(
                approval_id,
                body.decision,
                reason=body.reason,
                actor=actor,
            )
            return ApprovalOut(**resolved)
        except BridgeError as exc:
            _raise_http(exc)

    @app.get("/api/v1/events", response_model=list[EventOut])
    async def list_events(
        since_seq: int = Query(default=0, ge=0),
        conversation_id: str | None = Query(default=None),
        limit: int = Query(default=200, ge=1, le=500),
        _actor: str = Depends(require_auth),
    ) -> list[EventOut]:
        rows = await orchestrator.list_events_since(
            since_seq,
            conversation_id=conversation_id,
            limit=limit,
        )
        return [EventOut(**r) for r in rows]

    @app.get("/api/v1/audit", response_model=list[AuditEntryOut])
    async def list_audit(
        limit: int = Query(default=100, ge=1, le=500),
        _actor: str = Depends(require_auth),
    ) -> list[AuditEntryOut]:
        rows = await orchestrator.list_audit(limit=limit)
        return [AuditEntryOut(**r) for r in rows]

    # --- WebSocket en tiempo real con recuperación tras desconexión ---

    @app.websocket("/api/v1/ws")
    async def websocket_stream(websocket: WebSocket) -> None:
        await websocket.accept()
        peer_ip = websocket.client.host if websocket.client else "unknown"
        allowed, client_ip, reason, transport = _resolve_verified_client(peer_ip, websocket.headers)

        if not allowed:
            await db.record_audit(
                "ws_client_ip_denied",
                "denied",
                actor=client_ip,
                resource_type="ws",
                details={"peer_ip": peer_ip, "reason": reason, "transport": transport},
            )
            await websocket.close(code=4403, reason="Dispositivo o transporte no autorizado")
            return

        blocked, _retry = auth_rate_limiter.is_blocked(client_ip)
        if blocked:
            await websocket.close(code=4429, reason="Demasiados intentos fallidos")
            return

        header_token = extract_bearer_token(websocket.headers.get("authorization"))
        authenticated, _ws_actor, _ws_dev_id = await _authenticate_bearer_token(header_token)
        since_seq: int | None = None
        filter_conv_id: str | None = None

        if not authenticated:
            try:
                raw_first = await asyncio.wait_for(websocket.receive_text(), timeout=10.0)
                first_msg = json.loads(raw_first)
            except Exception:
                await websocket.close(code=4401, reason="Autenticación requerida")
                return

            if not isinstance(first_msg, dict) or first_msg.get("type") != "auth":
                await websocket.close(code=4401, reason="Se esperaba mensaje inicial de autenticación")
                return

            ok_ws, _ws_actor, _ws_dev_id = await _authenticate_bearer_token(str(first_msg.get("token", "")))
            if not ok_ws:
                auth_rate_limiter.record_failure(client_ip)
                await db.record_audit("ws_auth_failed", "denied", actor=client_ip, resource_type="ws")
                await websocket.close(code=4401, reason="Token inválido o revocado")
                return

            auth_rate_limiter.record_success(client_ip)
            authenticated = True
            if first_msg.get("since_seq") is not None:
                since_seq = max(0, int(first_msg["since_seq"]))
            if first_msg.get("conversation_id"):
                filter_conv_id = str(first_msg["conversation_id"])

        queue = orchestrator.subscribe()
        try:
            active_jobs = await orchestrator.list_jobs(active_only=True)
            pending_approvals = await orchestrator.list_approvals(pending_only=True)
            latest_seq = await db.get_latest_event_seq()

            await websocket.send_json(
                {
                    "type": "ready",
                    "latest_event_seq": latest_seq,
                    "active_jobs": active_jobs,
                    "pending_approvals": pending_approvals,
                }
            )

            last_sent_seq = 0
            if since_seq is not None:
                missed = await orchestrator.list_events_since(
                    since_seq, conversation_id=filter_conv_id
                )
                for ev in missed:
                    await websocket.send_json({"type": "event", "event": ev})
                    last_sent_seq = max(last_sent_seq, int(ev["seq"]))

            async def _sender() -> None:
                nonlocal last_sent_seq
                while True:
                    try:
                        ev = await asyncio.wait_for(queue.get(), timeout=25.0)
                    except asyncio.TimeoutError:
                        # Heartbeat periódico (<100s) para evitar cortes de Cloudflare WebSocket idle
                        await websocket.send_json({"type": "ping"})
                        continue
                    if int(ev["seq"]) <= last_sent_seq:
                        continue
                    if filter_conv_id and ev.get("conversation_id") not in (None, filter_conv_id):
                        continue
                    await websocket.send_json({"type": "event", "event": ev})
                    last_sent_seq = int(ev["seq"])

            async def _receiver() -> None:
                nonlocal filter_conv_id, last_sent_seq
                while True:
                    raw = await websocket.receive_text()
                    try:
                        msg = json.loads(raw)
                    except json.JSONDecodeError:
                        continue
                    mtype = msg.get("type")
                    if mtype == "ping":
                        await websocket.send_json({"type": "pong"})
                    elif mtype == "subscribe":
                        filter_conv_id = msg.get("conversation_id") or None
                        if msg.get("since_seq") is not None:
                            replay_from = max(0, int(msg["since_seq"]))
                            missed = await orchestrator.list_events_since(
                                replay_from, conversation_id=filter_conv_id
                            )
                            for ev in missed:
                                if int(ev["seq"]) > last_sent_seq:
                                    await websocket.send_json({"type": "event", "event": ev})
                                    last_sent_seq = int(ev["seq"])

            send_task = asyncio.create_task(_sender())
            recv_task = asyncio.create_task(_receiver())
            done, pending = await asyncio.wait(
                {send_task, recv_task}, return_when=asyncio.FIRST_COMPLETED
            )
            for t in pending:
                t.cancel()
                try:
                    await t
                except asyncio.CancelledError:
                    pass
            for t in done:
                exc = t.exception()
                if exc and not isinstance(exc, WebSocketDisconnect):
                    logger.debug("Conexión WebSocket cerrada: %s", exc)
        except WebSocketDisconnect:
            pass
        finally:
            orchestrator.unsubscribe(queue)

    return app
