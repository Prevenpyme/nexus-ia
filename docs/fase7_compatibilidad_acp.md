# Informe de Compatibilidad Real — Antigravity CLI / ACP (`agy` v1.6.1)

**Fecha de verificación en vivo:** 20 de diciembre de 2026  
**Binario verificado:** `agy.EXE` v1.6.1 (`Antigravity ACP Server 1.6.1`)  
**Protocolo verificado:** ACP JSON-RPC 2.0 sobre stdio (`agy acp --process-per-session`, `protocolVersion: 1`)

---

## 1. Matriz de capacidades verificadas en vivo

Todas las entradas de esta tabla fueron comprobadas mediante llamadas reales a `agy acp` y subcomandos oficiales de `agy` v1.6.1; **no se ha inventado ni simulado ninguna capacidad**.

| Capacidad | Interfaz oficial verificada | Soporte real | Uso en Nexus IA (Fase 7) |
| :--- | :--- | :---: | :--- |
| Handshake y metadatos del agente | ACP `initialize` | ✅ Sí | Verificación de versión y capacidades reales |
| Creación de sesión por proyecto | ACP `session/new` (`cwd`) | ✅ Sí | Conversaciones nuevas dentro de proyectos autorizados |
| Continuación / carga de sesión ACP | ACP `session/load` (`loadSession: true`) | ✅ Sí | Reanudar conversaciones de Nexus IA y CLI/ACP |
| Listado de conversaciones CLI/ACP | ACP `session/list` (`cwd`) | ✅ Sí | Descubrir/importar conversaciones CLI/ACP del proyecto autorizado |
| Bifurcación (fork) de conversaciones | ACP `session/fork` (`sessionId`, `cwd`) | ✅ Sí | Bifurcar una conversación existente conservando el contexto |
| Catálogo dinámico de modelos | ACP `session/new` → `configOptions[id=model]` y `models.availableModels` | ✅ Sí | Selector dinámico de modelos (sin listas hardcodeadas) |
| Nivel de razonamiento (*Thinking Level*) | ACP `session/set_config_option` (`configId="thought_level"`) | ✅ Sí | Selección dinámica (`low`, `medium`, `high`, `xhigh` según modelo) |
| Cambio de modelo en sesión | ACP `session/set_config_option` (`configId="model"`) | ✅ Sí | Cambio de modelo por conversación |
| Modo planificación (`plan`) | ACP `session/set_config_option` (`configId="mode"`, `value="plan"`) | ✅ Sí | Habilitado en Nexus IA |
| Modo ejecución con autorizaciones (`default`) | ACP `session/set_config_option` (`configId="mode"`, `value="default"`) | ✅ Sí | Habilitado y predeterminado en Nexus IA |
| Modos `accept-edits` / `auto` / `--dangerously-skip-permissions` | ACP `modes` / flag CLI | ⚠️ Existen en CLI | **BLOQUEADOS deliberadamente** por política de seguridad de Nexus IA |
| Consulta oficial de cuotas de cuenta | Subcomando oficial `agy usage` | ✅ Sí | Exposición de cuotas restantes y fechas de reinicio (`GET /api/v1/capabilities`) |
| Nivel de suscripción (`tier`) | ACP `session/new` → `_meta.antigravity.tier` | ✅ Sí | Mostrado de forma informativa (`Google AI Pro`) |
| Conversaciones de **Antigravity Desktop** (GUI) | Sin interfaz ACP oficial | ❌ No accesible | Diferenciado explícitamente en UI y API (`source_origin`: `nexus_ia` / `acp_cli`, nunca Desktop) |

---

## 2. Política de seguridad aplicada sobre capacidades ACP

1. **Filtrado estricto de modos:** Aunque `agy acp` reporta cuatro modos (`default`, `plan`, `accept-edits`, `auto`), **Nexus IA Bridge filtra y rechaza cualquier modo que reduzca o elimine confirmaciones** (`accept-edits`, `auto`, `yolo`, `bypassPermissions`, `dontAsk`). Solo se aceptan y exponen **`default`** (*Ejecución con autorizaciones*) y **`plan`** (*Modo planificación*).
2. **Restricción estricta de rutas (`cwd`):** Tanto `session/new`, `session/load`, `session/list` como `session/fork` se ejecutan exclusivamente contra rutas previamente autorizadas en `config.tailscale.json` / `config.local.json`.
3. **Diferenciación honesta de origen de conversaciones:**
   - `nexus_ia`: conversaciones creadas desde Nexus IA Mobile o la consola web.
   - `acp_cli`: conversaciones previas de `agy` CLI/ACP descubiertas mediante `session/list` dentro de un proyecto autorizado e importadas de forma explícita.
   - Las conversaciones privadas de **Antigravity Desktop** no son accesibles mediante ACP y la interfaz lo comunica con claridad al usuario.
