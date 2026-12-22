# Nexus IA — Descubrimiento Automático de Proyectos y Explorador Solo Lectura (Fase 7B)

## 1. Descubrimiento automático de proyectos (`authorized_roots`)

En `server/config.tailscale.json` y `server/config.local.json`, Nexus IA Bridge admite ahora:

```json
"authorized_roots": [
  "C:/Users/emilio/Desktop/PROYECTOS"
],
"excluded_projects": []
```

- **Cómo añadir nuevas carpetas raíz desde el PC:** añade nuevas rutas absolutas en `authorized_roots` (o mediante `NEXUS_IA_AUTHORIZED_ROOTS` separadas por `;`) y reinicia la tarea `NexusIABridge`. No se permite autorizar la raíz completa de un disco (`C:\` o `/`).
- **Cómo excluir proyectos concretos:** añade el nombre de la carpeta, su `id` o su ruta absoluta en `excluded_projects`.
- **Detección universal (con Git y sin Git):** detecta automáticamente cualquier subcarpeta real no oculta dentro de `authorized_roots`, indicando si dispone de repositorio Git (`has_git`, rama, cambios) o si todavía no utiliza Git (`Sin Git`).
- **Deduplicación y refresco en vivo:** deduplica por ruta canónica real; al crear un proyecto nuevo en Windows y pulsar **Refrescar (`↻`)** en **Proyectos** de Nexus IA Mobile (`GET /api/v1/projects?refresh=true`), aparece automáticamente sin configurar nada.

---

## 2. Explorador integrado de solo lectura (`v0.7.5-beta`)

Los archivos se consultan **directamente desde Windows 11 sobre HTTPS privado**, sin duplicar proyectos ni sincronizarlos con servicios externos:

- **Pestaña Archivos:** navegación por carpetas y subcarpetas con ruta actual, botón **Subir**, tamaños, fechas de modificación e indicador de elementos sensibles ocultados por seguridad.
- **Visores integrados:**
  - **Código fuente:** resaltado de sintaxis nativo en tema oscuro (Kotlin, Python, Java, JS/TS, JSON, YAML, XML, SQL, Shell, PowerShell).
  - **Markdown:** renderizado legible con bloques de código copiables.
  - **Imágenes:** carga autenticada directa en memoria (`PNG`, `JPG`, `WebP`, `GIF`).
  - **Documentos PDF:** renderizado nativo página a página con `android.graphics.pdf.PdfRenderer` (sin librerías externas ni servicios web).
  - **Descargas seguras:** guarda archivos generados (APKs, PDFs, informes, imágenes) directamente en **`Descargas/NexusIA/`** del teléfono usando `MediaStore.Downloads`.
- **Pestaña Recientes:** últimos archivos modificados del proyecto en Windows 11.
- **Pestaña Git:** rama actual, lista de ramas, archivos modificados (pulsables para ver el **diff coloreado** verde/rojo) y últimos commits.
- **Integración directa con Antigravity:** barra superior con **Abrir chat** y **Dictar / Enviar** sobre el proyecto que estás explorando.
