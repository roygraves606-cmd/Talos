# LocalMind AI — Offline On-Device AI Workstation for Android

LocalMind AI turns an Android phone or tablet into a self-contained local AI workstation powered by **LiteRT-LM**, **Hugging Face Hub**, a hardware-aware **Model Compatibility Engine**, **9 localhost-only MCP tool servers**, deterministic **Excel/Word/PDF/PowerPoint** generators, and an **Autonomous Agent Mode** with explicit human-in-the-loop safety gates.

---

## Architecture Overview

```
User Request
   │
   ├─► AI Chat ──────────────────────────► LiteRtLmInferenceEngine (Single-Thread Executor, GPU -> CPU fallback)
   │
   └─► Agent Mode (AgentOrchestrator)
          ├─ 1. Pre-flight: DeviceHardwareDetector + ModelCompatibilityManager (physical RAM only)
          ├─ 2. Start required localhost MCP servers (127.0.0.1:<port>, session-token protected)
          └─ 3. Loop: Local LLM ──► JSON Tool Call ──► Loopback MCP Client ──► Local MCP Server ──► Tool Result
                                                                                  │
                                      [Explicit User Approval Gate for Send Email / Delete File / Run Python]
```

### Key Modules (`app/src/main/java/com/example/`)
- `hardware/DeviceHardwareDetector.kt` — Collects SoC, ABI, CPU cores, physical RAM (`ActivityManager.MemoryInfo.totalMem`, never virtual/extended RAM), available RAM, app PSS/heap usage, storage, GPU OpenGL/Vulkan/OpenCL flags, thermal status, and battery telemetry.
- `hardware/ModelCompatibilityManager.kt` — Computes weight footprint, KV cache, runtime overhead, safety margins, storage requirements, `.litertlm` compatibility, and enforces parameter tier policies including the mandatory **>= 40 GB physical RAM** gate for 32B models.
- `huggingface/` — `HuggingFaceApiClient`, `HuggingFaceCompatibilityFilter` (distinguishing directly runnable `.litertlm` artifacts from raw `.safetensors`/`.gguf` needing workstation conversion), and `ModelDownloadManager` + `ModelDownloadWorker` (`WorkManager` HTTP `Range` resumable downloads, SHA-256 verification, duplicate & storage checks).
- `inference/` — `LiteRtLmInferenceEngine` (`com.google.ai.edge.litertlm:litertlm-android:0.18.0`) and `LocalInferenceService` (`foregroundServiceType="dataSync"`).
- `documents/` — Pure-Kotlin OOXML (`ExcelDocumentEngine` `.xlsx`, `WordDocumentEngine` `.docx`, `PowerPointDocumentEngine` `.pptx`), `PdfDocumentEngine` (Android `PdfDocument` + `PDFBox-Android`), `WorkspaceFileManager` (strict canonical path confinement), and `DocumentTemplateEngine` (9 deterministic templates).
- `mcp/` — `LoopbackMcpHttpEndpoint` (`127.0.0.1` JSON-RPC 2.0 + session token), `EmbeddedPythonRuntime`, `LocalMcpServerManager`, and all 9 built-in servers (`filesystem_mcp`, `excel_mcp`, `pdf_mcp`, `word_mcp`, `powerpoint_mcp`, `code_mcp`, `device_mcp`, `search_mcp`, `gmail_mcp`).
- `gmail/` — `GmailOAuthManager` (Google OAuth 2.0 Authorization Code + PKCE, zero embedded secrets) + `GmailApiClient` + `KeystoreCryptoManager` (`AndroidKeyStore` AES-256-GCM).
- `agent/` — `AgentOrchestrator` managing multi-step planning, retries, iteration caps, confirmation prompts, cancellation, and Room persistence.
- `ui/` — Material 3 Jetpack Compose workstation (`Home`, `AI Chat`, `Models`, `Agent Mode`, `MCP Tools`, `Files`, `Device Monitor`, `Settings`) with adaptive `NavigationBar`/`ModalNavigationDrawer`/`NavigationRail`.

---

## Build & APK Installation Instructions

### Prerequisites
- Android Studio Ladybug / Meerkat+ (JDK 11+, Android SDK 36)
- Or CLI Gradle build:

```bash
# 1. Debug APK
./gradlew :app:assembleDebug

# Output APK:
# app/build/outputs/apk/debug/app-debug.apk

# 2. Run local JVM & Robolectric unit tests
./gradlew :app:testDebugUnitTest

# 3. Install onto connected Android device
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

### GitHub Actions Automated APK Builds & Release Assets
- Workflow: `.github/workflows/android-build-release.yml`
- Runs automatically on pushes to `main` / `master`, `v*` tags, or manual **Actions -> Run workflow**.
- Executes `:app:testDebugUnitTest`, builds **`LocalMind-AI-debug.apk`** (plus `LocalMind-AI-release.apk` if optional `ANDROID_KEYSTORE_BASE64`, `STORE_PASSWORD`, and `KEY_PASSWORD` repo secrets are configured), uploads workflow artifacts, and attaches the `.apk` and `SHA256SUMS.txt` directly under **GitHub Releases -> Assets**.

### Optional Configuration (Gmail OAuth & Gated Hugging Face Models)
- **Hugging Face**: Public repositories require no token. For gated repos, add your personal read token in **Settings -> Hugging Face Access Token** (stored encrypted in Android Keystore).
- **Gmail MCP (User-Configured in Settings)**:
  1. In Google Cloud Console, enable the **Gmail API** and create an **OAuth 2.0 Client ID** (Android app for package `com.aistudio.localmind.x7k9m2` with redirect URI `com.aistudio.localmind.x7k9m2:/oauth2redirect`).
  2. In LocalMind AI, open **Settings -> Gmail MCP · Google OAuth 2.0**, paste your Client ID, tap **Save Client ID**, and tap **Authorize Gmail**.
