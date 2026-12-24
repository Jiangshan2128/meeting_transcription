# Meeting Recording

端侧会议实时转写（Android）：同一音频时间线 **ASR 出字 + Diar 出人 + Fusion 贴标签**。

## 模块

- `:app` — Compose UI、`microphone` ForegroundService
- `:domain` — 能力接口（`asr` / `diar` / `audio` / `voiceprint` / `offline`）、领域模型、`MeetingSession`、`SpeakerAttribution`
- `:data` — 能力实现与工厂：同一能力包内放流式/离线实现及假引擎回退；录音、`ModelRepository`
- 能力包按功能划分：`asr`、`diar`、`voiceprint`、`audio` 的接口与实现在同名 Kotlin 包内（接口位于 `:domain`，实现在 `:data`）；离线流水线通过构造函数注入 `OfflineAsrEngine` / `OfflineDiarizationEngine`，不感知模型目录和具体实现。

## 当前状态

- **离线会议**：开始=录音；结束= **Silero VAD + Offline X-ASR + Nemotron offline Diar + Fusion**。
- **模型获取**：启动时按 Android LiteRT「Get a model」约定，从 HTTPS 下载到 `filesDir/models`，按文件大小校验；**不打进 APK**。
  - Offline ASR：sherpa-onnx GitHub release（tar.bz2，应用内解压）
  - VAD：`silero_vad.onnx`（同 asr-models release）
  - Diar：`litert-community/Nemotron-3-Diarization-LiteRT`（含 offline encoder；HF 失败时试 hf-mirror）

设备路径示例：

```text
/data/data/com.example.meetingrecording/files/models/
  xasr-offline/   # Offline X-ASR 四件套
  silero-vad/silero_vad.onnx
  nemotron/       # frontend + offline encoder + bin
  cache/          # 临时归档
```

开发机也可手动脚本预置（可选）：

```powershell
powershell -ExecutionPolicy Bypass -File scripts/fetch_xasr_offline_models.ps1
powershell -ExecutionPolicy Bypass -File scripts/fetch_silero_vad.ps1
powershell -ExecutionPolicy Bypass -File scripts/fetch_nemotron_models.ps1
```

## 构建

```bash
./gradlew :app:assembleDebug
```

minSdk 26；LiteRT 使用 standalone（`litert` + `litert-gpu`），勿混用 `play-services-litert`。
