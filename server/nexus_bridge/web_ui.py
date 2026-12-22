"""Interfaz web provisional de pruebas remotas (Fase 3) para Nexus IA.

Características de seguridad y diseño:
- 100% autocontenida (sin CDNs ni peticiones externas).
- Adaptada a pantalla de móvil Android (4G/5G sobre red privada Tailscale).
- Sin credenciales en HTML, sin tokens en URLs, sin tokens en consola ni logs.
- Token guardado solo en sessionStorage durante la sesión del navegador.
- Autenticación WebSocket por primer frame JSON (`type: "auth"`) con replay (`since_seq`).
- Deduplicación real con `client_request_id` persistido hasta confirmación del servidor.
"""

from __future__ import annotations

PROVISIONAL_WEB_UI_HTML = """<!DOCTYPE html>
<html lang="es">
<head>
  <meta charset="utf-8" />
  <meta name="viewport" content="width=device-width, initial-scale=1, maximum-scale=1" />
  <title>Nexus IA — Consola Provisional</title>
  <style>
    :root {
      --bg: #0b1020;
      --card: #141b31;
      --card-2: #1c2542;
      --border: #2a355c;
      --text: #eef2ff;
      --muted: #9aa7c7;
      --accent: #3b82f6;
      --accent-hover: #2563eb;
      --ok: #22c55e;
      --warn: #f59e0b;
      --danger: #ef4444;
      --radius: 12px;
    }
    * { box-sizing: border-box; }
    body {
      margin: 0;
      font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
      background: var(--bg);
      color: var(--text);
      line-height: 1.45;
      min-height: 100vh;
    }
    .container {
      max-width: 760px;
      margin: 0 auto;
      padding: 12px;
      display: flex;
      flex-direction: column;
      gap: 12px;
    }
    header {
      background: var(--card);
      border: 1px solid var(--border);
      border-radius: var(--radius);
      padding: 12px 14px;
    }
    .header-top {
      display: flex;
      align-items: center;
      justify-content: space-between;
      gap: 8px;
      flex-wrap: wrap;
    }
    h1 {
      margin: 0;
      font-size: 1.2rem;
      letter-spacing: 0.02em;
    }
    .subtitle {
      font-size: 0.78rem;
      color: var(--muted);
      margin-top: 2px;
    }
    .status-row {
      display: flex;
      gap: 8px;
      flex-wrap: wrap;
      margin-top: 10px;
    }
    .pill {
      display: inline-flex;
      align-items: center;
      gap: 6px;
      padding: 5px 10px;
      border-radius: 999px;
      background: var(--card-2);
      border: 1px solid var(--border);
      font-size: 0.8rem;
    }
    .dot {
      width: 9px;
      height: 9px;
      border-radius: 50%;
      background: var(--muted);
      flex-shrink: 0;
    }
    .dot.ok { background: var(--ok); }
    .dot.warn { background: var(--warn); }
    .dot.err { background: var(--danger); }
    .card {
      background: var(--card);
      border: 1px solid var(--border);
      border-radius: var(--radius);
      padding: 12px 14px;
    }
    .card h2 {
      margin: 0 0 8px 0;
      font-size: 0.95rem;
      color: var(--muted);
      font-weight: 600;
      text-transform: uppercase;
      letter-spacing: 0.04em;
    }
    .row {
      display: flex;
      gap: 8px;
      flex-wrap: wrap;
      align-items: center;
    }
    label {
      display: block;
      font-size: 0.82rem;
      color: var(--muted);
      margin-bottom: 4px;
    }
    input, select, textarea {
      width: 100%;
      padding: 10px 12px;
      border-radius: 9px;
      border: 1px solid var(--border);
      background: var(--card-2);
      color: var(--text);
      font-size: 0.95rem;
      font-family: inherit;
    }
    textarea {
      min-height: 82px;
      resize: vertical;
    }
    button {
      padding: 10px 14px;
      border-radius: 9px;
      border: 1px solid transparent;
      font-size: 0.92rem;
      font-weight: 600;
      cursor: pointer;
      color: #fff;
      background: var(--accent);
      transition: opacity 0.15s;
    }
    button:hover { background: var(--accent-hover); }
    button:disabled { opacity: 0.45; cursor: not-allowed; }
    .btn-secondary {
      background: var(--card-2);
      border-color: var(--border);
      color: var(--text);
    }
    .btn-secondary:hover { background: #263258; }
    .btn-ok { background: #16a34a; }
    .btn-ok:hover { background: #15803d; }
    .btn-danger { background: var(--danger); }
    .btn-danger:hover { background: #dc2626; }
    .btn-sm { padding: 6px 10px; font-size: 0.8rem; }
    .hidden { display: none !important; }
    .alert-box {
      border: 1px solid var(--warn);
      background: rgba(245, 158, 11, 0.12);
      border-radius: 10px;
      padding: 12px;
      margin-bottom: 8px;
    }
    .alert-title {
      font-weight: 700;
      color: #fde68a;
      margin-bottom: 4px;
    }
    .code-pre {
      background: #070b16;
      border: 1px solid var(--border);
      border-radius: 8px;
      padding: 8px;
      font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
      font-size: 0.78rem;
      white-space: pre-wrap;
      word-break: break-word;
      max-height: 140px;
      overflow-y: auto;
      margin: 6px 0;
    }
    .job-bar {
      display: flex;
      align-items: center;
      justify-content: space-between;
      gap: 8px;
      flex-wrap: wrap;
      padding: 8px 10px;
      border-radius: 9px;
      background: var(--card-2);
      border: 1px solid var(--border);
    }
    .messages {
      display: flex;
      flex-direction: column;
      gap: 8px;
      max-height: 46vh;
      overflow-y: auto;
      padding-right: 4px;
    }
    .msg {
      padding: 10px 12px;
      border-radius: 10px;
      border: 1px solid var(--border);
      white-space: pre-wrap;
      word-break: break-word;
      font-size: 0.92rem;
    }
    .msg.user {
      background: #1d3557;
      border-color: #2b4c7e;
      align-self: flex-end;
      max-width: 92%;
    }
    .msg.assistant {
      background: var(--card-2);
      align-self: flex-start;
      max-width: 96%;
    }
    .msg.live {
      border-style: dashed;
      border-color: var(--accent);
    }
    .msg-meta {
      font-size: 0.72rem;
      color: var(--muted);
      margin-bottom: 4px;
    }
    .tool-log {
      font-size: 0.78rem;
      color: var(--muted);
      margin-top: 6px;
      max-height: 90px;
      overflow-y: auto;
    }
    .toast {
      font-size: 0.84rem;
      padding: 8px 10px;
      border-radius: 8px;
      background: #1e293b;
      border: 1px solid var(--border);
      color: #cbd5e1;
    }
    .toast.err {
      border-color: var(--danger);
      color: #fecaca;
      background: rgba(239, 68, 68, 0.14);
    }
    .grow { flex: 1 1 180px; }
  </style>
</head>
<body>
  <div class="container">
    <header>
      <div class="header-top">
        <div>
          <h1>Nexus IA</h1>
          <div class="subtitle">Consola provisional de pruebas remotas · Red privada Tailscale</div>
        </div>
        <button id="btnLogout" class="btn-secondary btn-sm hidden" type="button">Cerrar sesión</button>
      </div>
      <div class="status-row">
        <span class="pill" id="pillWindows">
          <span class="dot" id="dotWindows"></span>
          <span id="txtWindows">Windows: Sin autenticar</span>
        </span>
        <span class="pill" id="pillAg">
          <span class="dot" id="dotAg"></span>
          <span id="txtAg">Antigravity: Sin verificar</span>
        </span>
      </div>
    </header>

    <div id="toast" class="toast hidden" role="status"></div>

    <!-- Acceso autenticado (sin guardar token en HTML ni URL) -->
    <section id="loginCard" class="card">
      <h2>Acceso seguro</h2>
      <label for="tokenInput">Token de acceso de Nexus IA Bridge</label>
      <div class="row">
        <div class="grow">
          <input id="tokenInput" type="password" autocomplete="off" spellcheck="false" placeholder="Introduce tu token seguro..." />
        </div>
        <button id="btnLogin" type="button">Conectar</button>
      </div>
      <p class="subtitle" style="margin-top:8px;">
        El token se conserva solo en la memoria de sesión del navegador (sessionStorage) y nunca viaja en la URL.
      </p>
    </section>

    <!-- Panel principal -->
    <main id="appPanel" class="hidden" style="display:flex;flex-direction:column;gap:12px;">
      <!-- Selección de proyecto y conversación -->
      <section class="card">
        <h2>Proyecto y conversación</h2>
        <div class="row" style="margin-bottom:8px;">
          <div class="grow">
            <label for="projectSelect">Proyecto autorizado</label>
            <select id="projectSelect"></select>
          </div>
          <div style="align-self:flex-end;">
            <button id="btnRefreshProjects" class="btn-secondary" type="button">Actualizar</button>
          </div>
        </div>
        <div class="row">
          <div class="grow">
            <label for="convSelect">Conversación</label>
            <select id="convSelect"></select>
          </div>
          <div class="row" style="align-self:flex-end;">
            <button id="btnNewConv" type="button">Nueva</button>
            <button id="btnReloadHistory" class="btn-secondary" type="button">Historial</button>
          </div>
        </div>
      </section>

      <!-- Estado del trabajo y botón Cancelar -->
      <section class="card">
        <h2>Estado del trabajo</h2>
        <div class="job-bar">
          <div>
            <strong id="jobStatusLabel">Inactivo</strong>
            <div class="subtitle" id="jobDetailLabel">Listo para enviar instrucciones.</div>
          </div>
          <button id="btnCancelJob" class="btn-danger hidden" type="button">Cancelar</button>
        </div>
        <div id="toolLog" class="tool-log hidden"></div>
      </section>

      <!-- Autorizaciones interactivas pendientes -->
      <section id="approvalsCard" class="card hidden">
        <h2>Autorización requerida</h2>
        <div id="approvalsList"></div>
      </section>

      <!-- Historial de mensajes y respuesta en tiempo real -->
      <section class="card">
        <h2>Conversación y respuestas en tiempo real</h2>
        <div id="messagesList" class="messages"></div>
      </section>

      <!-- Envío de instrucciones -->
      <section class="card">
        <h2>Enviar instrucción</h2>
        <label for="instructionInput">Instrucción para Antigravity</label>
        <textarea id="instructionInput" placeholder="Escribe una instrucción para el proyecto seleccionado..."></textarea>
        <div class="row" style="margin-top:8px;justify-content:space-between;">
          <span class="subtitle" id="reqIdLabel"></span>
          <button id="btnSend" type="button">Enviar</button>
        </div>
      </section>
    </main>
  </div>

  <script>
  (() => {
    const STORAGE_TOKEN_KEY = "nexus_ia_session_token";
    const STORAGE_SEQ_KEY = "nexus_ia_last_seq";
    const STORAGE_CONV_KEY = "nexus_ia_active_conv";
    const STORAGE_PENDING_REQ_KEY = "nexus_ia_pending_req";

    const state = {
      token: sessionStorage.getItem(STORAGE_TOKEN_KEY) || "",
      lastSeq: Number(sessionStorage.getItem(STORAGE_SEQ_KEY) || "0"),
      projects: [],
      conversations: [],
      activeConvId: sessionStorage.getItem(STORAGE_CONV_KEY) || "",
      activeJobId: null,
      activeJobStatus: "idle",
      liveText: "",
      approvals: new Map(),
      ws: null,
      wsRetryTimer: null,
      statusTimer: null,
      pendingClientReqId: sessionStorage.getItem(STORAGE_PENDING_REQ_KEY) || "",
    };

    const $ = (id) => document.getElementById(id);

    function genUuid() {
      if (window.crypto && typeof window.crypto.randomUUID === "function") {
        return window.crypto.randomUUID();
      }
      return "req-" + Date.now() + "-" + Math.random().toString(16).slice(2, 10);
    }

    function showToast(msg, isError = false) {
      const el = $("toast");
      el.textContent = msg;
      el.classList.toggle("err", isError);
      el.classList.remove("hidden");
      clearTimeout(el._t);
      el._t = setTimeout(() => el.classList.add("hidden"), 5000);
    }

    function setWindowsIndicator(kind, text) {
      $("dotWindows").className = "dot " + kind;
      $("txtWindows").textContent = "Windows: " + text;
    }

    function setAgIndicator(kind, text) {
      $("dotAg").className = "dot " + kind;
      $("txtAg").textContent = "Antigravity: " + text;
    }

    async function apiFetch(path, options = {}) {
      const headers = Object.assign(
        { "Authorization": "Bearer " + state.token },
        options.body ? { "Content-Type": "application/json" } : {},
        options.headers || {}
      );
      const resp = await fetch(path, Object.assign({}, options, { headers, cache: "no-store" }));
      if (resp.status === 401) {
        logout("Sesión expirada o token inválido.");
        throw new Error("No autorizado");
      }
      if (!resp.ok) {
        let detail = "Error HTTP " + resp.status;
        try {
          const j = await resp.json();
          if (j && j.detail) detail = typeof j.detail === "string" ? j.detail : JSON.stringify(j.detail);
        } catch (_) {}
        throw new Error(detail);
      }
      return await resp.json();
    }

    function saveSeq(seq) {
      if (typeof seq === "number" && seq > state.lastSeq) {
        state.lastSeq = seq;
        sessionStorage.setItem(STORAGE_SEQ_KEY, String(seq));
      }
    }

    function setJobUI(status, detail, jobId = null) {
      state.activeJobStatus = status;
      if (jobId !== null) state.activeJobId = jobId;
      const labels = {
        idle: "Inactivo",
        queued: "En cola",
        running: "Ejecutando",
        waiting_approval: "Esperando autorización",
        cancelling: "Cancelando…",
        completed: "Completado",
        cancelled: "Cancelado",
        failed: "Error",
        interrupted: "Interrumpido",
      };
      $("jobStatusLabel").textContent = labels[status] || status;
      $("jobDetailLabel").textContent = detail || "";
      const active = ["queued", "running", "waiting_approval", "cancelling"].includes(status);
      $("btnCancelJob").classList.toggle("hidden", !active || !state.activeJobId);
      $("btnSend").disabled = active;
      if (!active) state.activeJobId = null;
    }

    function appendToolLog(line) {
      const box = $("toolLog");
      box.classList.remove("hidden");
      const div = document.createElement("div");
      div.textContent = "• " + line;
      box.appendChild(div);
      box.scrollTop = box.scrollHeight;
    }

    function clearToolLog() {
      const box = $("toolLog");
      box.innerHTML = "";
      box.classList.add("hidden");
    }

    function renderMessages(messages) {
      const list = $("messagesList");
      list.innerHTML = "";
      if (!messages || messages.length === 0) {
        const empty = document.createElement("div");
        empty.className = "subtitle";
        empty.textContent = "Aún no hay mensajes en esta conversación.";
        list.appendChild(empty);
      } else {
        for (const m of messages) {
          const card = document.createElement("div");
          card.className = "msg " + (m.role === "user" ? "user" : "assistant");
          const meta = document.createElement("div");
          meta.className = "msg-meta";
          meta.textContent = (m.role === "user" ? "Tú" : "Antigravity") + " · " + (m.created_at || "");
          const body = document.createElement("div");
          body.textContent = m.content || "";
          card.appendChild(meta);
          card.appendChild(body);
          list.appendChild(card);
        }
      }
      if (state.liveText) {
        renderLiveBubble(state.liveText);
      }
      list.scrollTop = list.scrollHeight;
    }

    function renderLiveBubble(text) {
      const list = $("messagesList");
      let bubble = $("liveAssistantBubble");
      if (!bubble) {
        bubble = document.createElement("div");
        bubble.id = "liveAssistantBubble";
        bubble.className = "msg assistant live";
        const meta = document.createElement("div");
        meta.className = "msg-meta";
        meta.textContent = "Antigravity · En tiempo real…";
        const body = document.createElement("div");
        body.id = "liveAssistantBody";
        bubble.appendChild(meta);
        bubble.appendChild(body);
        list.appendChild(bubble);
      }
      $("liveAssistantBody").textContent = text;
      list.scrollTop = list.scrollHeight;
    }

    function renderApprovals(scrollIntoView = false) {
      const card = $("approvalsCard");
      const list = $("approvalsList");
      list.innerHTML = "";
      const pending = Array.from(state.approvals.values()).filter((a) => a.status === "pending");
      if (pending.length === 0) {
        card.classList.add("hidden");
        return;
      }
      card.classList.remove("hidden");
      for (const app of pending) {
        const box = document.createElement("div");
        box.className = "alert-box";

        const title = document.createElement("div");
        title.className = "alert-title";
        title.textContent = "Herramienta: " + app.tool_name + " — " + app.title;
        box.appendChild(title);

        const exp = document.createElement("div");
        exp.className = "subtitle";
        exp.textContent = "Expira (denegación automática): " + app.expires_at;
        box.appendChild(exp);

        const pre = document.createElement("pre");
        pre.className = "code-pre";
        pre.textContent = JSON.stringify(app.args || {}, null, 2);
        box.appendChild(pre);

        const actions = document.createElement("div");
        actions.className = "row";

        const btnAllow = document.createElement("button");
        btnAllow.className = "btn-ok";
        btnAllow.type = "button";
        btnAllow.textContent = "Autorizar";
        btnAllow.onclick = () => sendApprovalDecision(app.id, "allow_once");

        const btnReject = document.createElement("button");
        btnReject.className = "btn-danger";
        btnReject.type = "button";
        btnReject.textContent = "Rechazar";
        btnReject.onclick = () => sendApprovalDecision(app.id, "reject");

        actions.appendChild(btnAllow);
        actions.appendChild(btnReject);
        box.appendChild(actions);
        list.appendChild(box);
      }
      if (scrollIntoView) {
        card.scrollIntoView({ behavior: "smooth", block: "center" });
      }
    }

    async function syncPendingApprovals(scrollIfNew = false) {
      const prevCount = state.approvals.size;
      const apps = await apiFetch("/api/v1/approvals?pending_only=true");
      state.approvals.clear();
      for (const a of apps || []) {
        state.approvals.set(a.id, a);
      }
      renderApprovals(scrollIfNew && state.approvals.size > prevCount);
      if (state.approvals.size > 0 && state.activeJobId) {
        setJobUI("waiting_approval", "Esperando tu autorización…", state.activeJobId);
      }
    }

    async function sendApprovalDecision(approvalId, decision) {
      try {
        await apiFetch("/api/v1/approvals/" + encodeURIComponent(approvalId) + "/decision", {
          method: "POST",
          body: JSON.stringify({
            decision,
            reason: decision === "allow_once" ? "Autorizado desde consola móvil" : "Rechazado desde consola móvil",
          }),
        });
        state.approvals.delete(approvalId);
        renderApprovals();
        showToast(decision === "allow_once" ? "Operación autorizada (1 vez)." : "Operación rechazada.");
      } catch (err) {
        showToast("Error enviando decisión: " + err.message, true);
      }
    }

    async function refreshStatus() {
      try {
        const st = await apiFetch("/api/v1/status");
        const wsOk = state.ws && state.ws.readyState === WebSocket.OPEN;
        setWindowsIndicator(wsOk ? "ok" : "warn", wsOk ? "Conectado (WS)" : "API OK (reconectando WS…)");
        if (st.antigravity_connected) {
          setAgIndicator("ok", "Conectado (" + (st.antigravity_version || st.backend_name) + ")");
        } else {
          setAgIndicator("err", st.antigravity_detail || "Desconectado");
        }
        // Sincronizar aprobaciones pendientes por REST como red de seguridad ante cortes de 4G/5G
        if (st.pending_approvals_count > 0 || state.approvals.size > 0) {
          await syncPendingApprovals(true);
        }
        // Si el servidor ya no tiene trabajos activos pero la UI seguía en estado activo, recargar historial
        if (st.active_jobs_count === 0 && state.activeJobId && state.activeConvId) {
          await loadHistory(state.activeConvId);
        }
      } catch (err) {
        setWindowsIndicator("err", "Sin conexión");
        setAgIndicator("err", "No verificable");
      }
    }

    async function loadProjects() {
      const projects = await apiFetch("/api/v1/projects");
      state.projects = projects;
      const sel = $("projectSelect");
      const prev = sel.value;
      sel.innerHTML = "";
      for (const p of projects) {
        const opt = document.createElement("option");
        opt.value = p.id;
        opt.textContent = p.name + (p.busy ? " [Ocupado]" : "");
        sel.appendChild(opt);
      }
      if (prev && projects.some((p) => p.id === prev)) {
        sel.value = prev;
      }
      await loadConversations();
    }

    async function loadConversations() {
      const projectId = $("projectSelect").value;
      if (!projectId) return;
      const convs = await apiFetch("/api/v1/conversations?project_id=" + encodeURIComponent(projectId));
      state.conversations = convs;
      const sel = $("convSelect");
      sel.innerHTML = "";
      for (const c of convs) {
        const opt = document.createElement("option");
        opt.value = c.id;
        opt.textContent = c.title + " (" + c.id.slice(0, 8) + ")";
        sel.appendChild(opt);
      }
      if (state.activeConvId && convs.some((c) => c.id === state.activeConvId)) {
        sel.value = state.activeConvId;
      } else if (convs.length > 0) {
        state.activeConvId = convs[0].id;
        sel.value = state.activeConvId;
        sessionStorage.setItem(STORAGE_CONV_KEY, state.activeConvId);
      } else {
        state.activeConvId = "";
        sessionStorage.removeItem(STORAGE_CONV_KEY);
        renderMessages([]);
        setJobUI("idle", "Crea una conversación para comenzar.");
        return;
      }
      await loadHistory(state.activeConvId);
      subscribeWsConversation();
    }

    async function loadHistory(convId) {
      if (!convId) return;
      const hist = await apiFetch("/api/v1/conversations/" + encodeURIComponent(convId) + "/history");
      // Solo fijar lastSeq inicial si aún es 0; los eventos reales lo avanzan en handleServerEvent
      if (state.lastSeq === 0 && hist.latest_event_seq) {
        saveSeq(hist.latest_event_seq);
      }
      state.liveText = "";
      renderMessages(hist.messages);

      // Fusionar aprobaciones pendientes sin borrar las ya recibidas por WebSocket
      const serverIds = new Set();
      for (const a of hist.pending_approvals || []) {
        serverIds.add(a.id);
        state.approvals.set(a.id, a);
      }
      renderApprovals(serverIds.size > 0);

      const latestJob = (hist.jobs || [])[0];
      if (latestJob) {
        const active = ["queued", "running", "waiting_approval", "cancelling"].includes(latestJob.status);
        setJobUI(
          latestJob.status,
          active ? "Trabajo " + latestJob.id.slice(0, 8) + " en curso" : "Último trabajo: " + latestJob.status,
          active ? latestJob.id : null
        );
      } else {
        setJobUI("idle", "Conversación lista.");
      }
    }

    async function createConversation() {
      const projectId = $("projectSelect").value;
      if (!projectId) {
        showToast("Selecciona un proyecto autorizado primero.", true);
        return;
      }
      try {
        const conv = await apiFetch("/api/v1/conversations", {
          method: "POST",
          body: JSON.stringify({ project_id: projectId }),
        });
        state.activeConvId = conv.id;
        sessionStorage.setItem(STORAGE_CONV_KEY, conv.id);
        clearToolLog();
        await loadConversations();
        showToast("Conversación creada.");
      } catch (err) {
        showToast("No se pudo crear la conversación: " + err.message, true);
      }
    }

    async function sendInstruction() {
      const text = $("instructionInput").value.trim();
      if (!text) return;
      if (!state.activeConvId) {
        await createConversation();
        if (!state.activeConvId) return;
      }

      if (!state.pendingClientReqId) {
        state.pendingClientReqId = genUuid();
        sessionStorage.setItem(STORAGE_PENDING_REQ_KEY, state.pendingClientReqId);
      }
      $("reqIdLabel").textContent = "ID solicitud: " + state.pendingClientReqId.slice(0, 8);

      try {
        const res = await apiFetch(
          "/api/v1/conversations/" + encodeURIComponent(state.activeConvId) + "/instructions",
          {
            method: "POST",
            body: JSON.stringify({
              text,
              client_request_id: state.pendingClientReqId,
              input_source: "text",
            }),
          }
        );
        // Confirmada por el servidor: limpiar borrador e ID de idempotencia
        $("instructionInput").value = "";
        state.pendingClientReqId = "";
        sessionStorage.removeItem(STORAGE_PENDING_REQ_KEY);
        $("reqIdLabel").textContent = res.deduplicated ? "Solicitud deduplicada (sin repetir)" : "";

        state.liveText = "";
        clearToolLog();
        setJobUI(res.job.status, "Trabajo " + res.job.id.slice(0, 8), res.job.id);
        await loadHistory(state.activeConvId);
      } catch (err) {
        showToast("Error enviando instrucción (puedes reintentar sin duplicar): " + err.message, true);
      }
    }

    async function cancelActiveJob() {
      if (!state.activeJobId) return;
      try {
        await apiFetch("/api/v1/jobs/" + encodeURIComponent(state.activeJobId) + "/cancel", {
          method: "POST",
        });
        setJobUI("cancelling", "Solicitando cancelación a Antigravity…", state.activeJobId);
      } catch (err) {
        showToast("Error cancelando trabajo: " + err.message, true);
      }
    }

    function subscribeWsConversation() {
      if (state.ws && state.ws.readyState === WebSocket.OPEN) {
        state.ws.send(JSON.stringify({
          type: "subscribe",
          since_seq: state.lastSeq,
          conversation_id: state.activeConvId || null,
        }));
      }
    }

    function handleServerEvent(ev) {
      saveSeq(ev.seq);
      if (ev.conversation_id && state.activeConvId && ev.conversation_id !== state.activeConvId) {
        // Aun así mostrar aprobaciones globales si requieren acción
        if (ev.event_type === "approval_requested" && ev.payload && ev.payload.approval) {
          state.approvals.set(ev.payload.approval.id, ev.payload.approval);
          renderApprovals();
        }
        return;
      }

      switch (ev.event_type) {
        case "job_started":
          state.liveText = "";
          clearToolLog();
          setJobUI("running", "Ejecutando en Antigravity…", ev.job_id);
          break;
        case "text_delta":
          state.liveText += (ev.payload && ev.payload.text) ? ev.payload.text : "";
          renderLiveBubble(state.liveText);
          break;
        case "thought_delta":
          setJobUI("running", "Antigravity está razonando…", ev.job_id);
          break;
        case "tool_update": {
          const p = ev.payload || {};
          appendToolLog((p.tool_name || "tool") + ": " + (p.title || "") + " [" + (p.status || "") + "]");
          break;
        }
        case "approval_requested":
          if (ev.payload && ev.payload.approval) {
            state.approvals.set(ev.payload.approval.id, ev.payload.approval);
            renderApprovals(true);
            setJobUI("waiting_approval", "Esperando tu autorización…", ev.job_id);
          }
          break;
        case "approval_resolved":
          if (ev.payload && ev.payload.approval) {
            state.approvals.delete(ev.payload.approval.id);
            renderApprovals();
          }
          break;
        case "job_cancelling":
          setJobUI("cancelling", "Cancelando trabajo…", ev.job_id);
          break;
        case "job_completed":
        case "job_cancelled":
        case "job_failed":
          state.liveText = "";
          loadHistory(state.activeConvId).catch(() => {});
          break;
      }
    }

    function connectWebSocket() {
      if (!state.token) return;
      clearTimeout(state.wsRetryTimer);
      if (state.ws && (state.ws.readyState === WebSocket.OPEN || state.ws.readyState === WebSocket.CONNECTING)) {
        return;
      }

      const proto = window.location.protocol === "https:" ? "wss:" : "ws:";
      const wsUrl = proto + "//" + window.location.host + "/api/v1/ws";
      setWindowsIndicator("warn", "Conectando…");
      const ws = new WebSocket(wsUrl);
      state.ws = ws;

      ws.onopen = () => {
        ws.send(JSON.stringify({
          type: "auth",
          token: state.token,
          since_seq: state.lastSeq,
          conversation_id: state.activeConvId || null,
        }));
      };

      ws.onmessage = (evt) => {
        let msg = null;
        try { msg = JSON.parse(evt.data); } catch (_) { return; }
        if (msg.type === "ready") {
          setWindowsIndicator("ok", "Conectado (WS)");
          for (const a of msg.pending_approvals || []) {
            state.approvals.set(a.id, a);
          }
          renderApprovals();
          if (state.activeConvId) {
            loadHistory(state.activeConvId).catch(() => {});
          }
        } else if (msg.type === "event" && msg.event) {
          handleServerEvent(msg.event);
        }
      };

      ws.onclose = (evt) => {
        if (evt.code === 4401) {
          logout("Token rechazado por el servidor.");
          return;
        }
        if (evt.code === 4403) {
          setWindowsIndicator("err", "Dispositivo no autorizado");
          showToast("Acceso denegado: dispositivo fuera de la lista autorizada.", true);
          return;
        }
        setWindowsIndicator("warn", "Desconectado · Reintentando…");
        if (state.token) {
          state.wsRetryTimer = setTimeout(connectWebSocket, 2500);
        }
      };
    }

    async function startAuthenticatedSession() {
      try {
        await refreshStatus();
        $("loginCard").classList.add("hidden");
        $("appPanel").classList.remove("hidden");
        $("btnLogout").classList.remove("hidden");
        await loadProjects();
        connectWebSocket();
        clearInterval(state.statusTimer);
        state.statusTimer = setInterval(refreshStatus, 4000);
      } catch (err) {
        showToast("No se pudo conectar: " + err.message, true);
      }
    }

    function logout(reason = "") {
      state.token = "";
      sessionStorage.removeItem(STORAGE_TOKEN_KEY);
      clearTimeout(state.wsRetryTimer);
      clearInterval(state.statusTimer);
      if (state.ws) {
        try { state.ws.close(); } catch (_) {}
        state.ws = null;
      }
      $("appPanel").classList.add("hidden");
      $("btnLogout").classList.add("hidden");
      $("loginCard").classList.remove("hidden");
      $("tokenInput").value = "";
      setWindowsIndicator("", "Sin autenticar");
      setAgIndicator("", "Sin verificar");
      if (reason) showToast(reason, true);
    }

    $("btnLogin").onclick = async () => {
      const tok = $("tokenInput").value.trim();
      if (!tok) {
        showToast("Introduce el token de acceso.", true);
        return;
      }
      state.token = tok;
      sessionStorage.setItem(STORAGE_TOKEN_KEY, tok);
      $("tokenInput").value = "";
      await startAuthenticatedSession();
    };

    $("btnLogout").onclick = () => logout("Sesión cerrada y token borrado del navegador.");
    $("btnRefreshProjects").onclick = () => loadProjects().catch((e) => showToast(e.message, true));
    $("projectSelect").onchange = () => loadConversations().catch((e) => showToast(e.message, true));
    $("convSelect").onchange = async () => {
      state.activeConvId = $("convSelect").value;
      sessionStorage.setItem(STORAGE_CONV_KEY, state.activeConvId);
      await loadHistory(state.activeConvId);
      subscribeWsConversation();
    };
    $("btnNewConv").onclick = createConversation;
    $("btnReloadHistory").onclick = () => loadHistory(state.activeConvId).catch((e) => showToast(e.message, true));
    $("btnSend").onclick = sendInstruction;
    $("btnCancelJob").onclick = cancelActiveJob;

    // Reconexión inmediata cuando el móvil recupera datos 4G/5G
    window.addEventListener("online", () => {
      if (state.token) {
        showToast("Conexión recuperada. Sincronizando estado…");
        refreshStatus();
        connectWebSocket();
      }
    });

    if (state.token) {
      startAuthenticatedSession();
    }
  })();
  </script>
</body>
</html>
"""
