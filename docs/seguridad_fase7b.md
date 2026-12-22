# Informe de Seguridad — Fase 7B (Auto-descubrimiento y Explorador Solo Lectura)

## 1. Confinamiento estricto de rutas y protección contra escapes en Windows 11

- **Validación por segmento (`resolve_confined_path`):** cada petición al explorador rechaza bytes nulos, rutas absolutas (`C:`, `\\UNC`), segmentos `..` y verifica que `os.path.realpath(target).is_relative_to(project_root)`.
- **Protección contra enlaces simbólicos y NTFS Junctions (`is_reparse_or_symlink`):** además de `os.path.islink`, inspecciona `FILE_ATTRIBUTE_REPARSE_POINT` en `os.lstat` de Windows en cada segmento de la ruta y durante el descubrimiento de proyectos, bloqueando tanto symlinks como junctions (`mklink /J`) que intenten escapar fuera de `authorized_roots`.
- **Prohibición de raíz del sistema:** `BridgeConfig` rechaza autorizar `C:\` o `/`.

## 2. Defensa multicapa contra exposición de secretos (no solo por extensión)

1. **Capa 1 — Bloqueo de rutas y nombres sensibles:** bloquea en listado, lectura, recientes, descargas y Git las carpetas `.git`, `.ssh`, `.gnupg`, `.aws`, `.azure`, `.kube`, `.terraform`, `secrets`, `credentials`, `private_keys` y archivos `.env*`, `*.pem`, `*.key`, `*.p12`, `*.pfx`, `*.jks`, `*.keystore`, `*.kdbx`, `*.token`, `bridge.token`, `id_rsa*`, `id_ed25519*`, `credentials.json`, `*service-account*.json`, `*firebase-adminsdk*.json`, `secrets.*`, etc.
2. **Capa 2 — Inspección de contenido (incluso en extensiones inocuas como `.txt`):**
   - **Bloqueo total (`HTTP 403`)** en vistas previas y descargas si el archivo contiene cabeceras de clave privada (`-----BEGIN ... PRIVATE KEY-----`), el token activo de Nexus IA Bridge o un volcado tipo `.env` de variables secretas.
   - **Redacción automática (`[REDACTED_SECRET]`)** en vistas previas de texto, commits y **Git diffs** para claves Google (`AIza...`), tokens GitHub (`ghp_...`, `github_pat_...`), AWS (`AKIA...`), OpenAI/Stripe (`sk-...`), Slack (`xox...`), Tailscale (`tskey-...`), JWTs, cabeceras `Bearer` y asignaciones de `api_key`/`password`/`secret`/`token`.
3. **Capa 3 — Solo lectura y límites estrictos:**
   - Cero endpoints `PUT`/`POST`/`DELETE` sobre el explorador de archivos (las modificaciones solo pasan por Antigravity con aprobaciones manuales).
   - Límites máximos: vista previa texto/diff `512 KB`, vista previa imagen `10 MB`, descarga segura `50 MB`.
   - Auditoría en `audit_log` de lecturas, descargas y bloqueos **sin registrar nunca contenidos de archivos ni secretos**.
