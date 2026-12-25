# Meeting Recording

端侧会议实时转写（Android）：同一音频时间线 **ASR 出字 + Diar 出人 + Fusion 贴标签**。

## 模块

- `:app` — Compose UI、`microphone` ForegroundService
- `:domain` — 能力接口（`asr` / `diar` / `audio` / `voiceprint` / `offline`）、领域模型、`MeetingSession`、`SpeakerAttribution`
- `:data` — 能力实现与工厂：同一能力包内放流式/离线实现及假引擎回退；录音、`ModelRepository`
- `:feature-insight` — ADK for Android 会议总结 Feature；独立模块，不依赖 `:app` / `:data` / `:domain`
- 能力包按功能划分：`asr`、`diar`、`voiceprint`、`audio` 的接口与实现在同名 Kotlin 包内（接口位于 `:domain`，实现在 `:data`）；离线流水线通过构造函数注入 `OfflineAsrEngine` / `OfflineDiarizationEngine`，不感知模型目录和具体实现。
- ASR 模型列表配置：[asr_models.json](data/src/main/assets/asr_models.json)。界面模型列表、模型选择与离线 ASR 工厂共用这一份配置。

## 当前状态

- **离线会议**：开始=录音；结束= **Silero VAD + Offline ASR + Nemotron offline Diar + Fusion**。
- **识别前预处理**：录音或导入结束后，先去掉较长静音，再按语音段 RMS 写入增益（上限 10 倍）。后续 ASR / Diar / 声纹、导出和评测都把这份预处理音频当作原音频，只关心说话内容，不把时间映射回原始录音。句间短暂停顿会保留。
- **模型获取**：启动时按 Android LiteRT「Get a model」约定，从 HTTPS 下载到 `filesDir/models`，按文件大小校验；**不打进 APK**。
  - Offline ASR：sherpa-onnx GitHub release（tar.bz2，应用内解压）
  - VAD：`silero_vad.onnx`（同 asr-models release）
  - Diar：`litert-community/Nemotron-3-Diarization-LiteRT`（含 offline encoder；HF 失败时试 hf-mirror）
  - FireRedASR2-AED（可选，手工下载）：sherpa-onnx release 的 `sherpa-onnx-fire-red-asr2-zh_en-int8-2026-02-26.tar.bz2`，三件套放到 `files/models/fire-red-asr2/` 后离线 ASR 工厂优先使用它，否则使用 X-ASR

设备路径示例：

```text
/data/data/com.example.meetingrecording/files/models/
  xasr-offline/   # Offline X-ASR 四件套
  fire-red-asr2/  # 可选：FireRedASR2-AED encoder.int8.onnx / decoder.int8.onnx / tokens.txt
  silero-vad/silero_vad.onnx
  nemotron/       # frontend + offline encoder + bin
  cache/          # 临时归档
```

开发机也可手动脚本预置（可选）：

```powershell
powershell -ExecutionPolicy Bypass -File scripts/fetch_xasr_offline_models.ps1
powershell -ExecutionPolicy Bypass -File scripts/fetch_silero_vad.ps1
powershell -ExecutionPolicy Bypass -File scripts/fetch_nemotron_models.ps1
powershell -ExecutionPolicy Bypass -File scripts/push_firered_asr2_models.ps1
```

## 会议智能总结（ADK + DeepSeek）

会议页的“会议总结”面板打开后，ASR 转写完成会调用 ADK Agent 生成结构化摘要，并保存到：

```text
/sdcard/Download/meeting/summary-<meetingId>.json
```

输出结构与 [eval/ref/meeting_long.json](eval/ref/meeting_long.json) 的字段保持一致：`summary`、`action_items`、`open_questions`、`risks`、`schema_version`。

### API Key 配置

Key 直接写在 feature 模块的配置文件中，界面不提供输入：

```text
feature-insight/src/main/assets/deepseek_config.properties
```

按示例文件填写：

```properties
apiKey=sk-xxxxxxxx
```

示例模板：[deepseek_config.properties.example](feature-insight/src/main/assets/deepseek_config.properties.example)。

- 真实配置文件已加入 `.gitignore`，不要提交到 Git。
- Key 会被打进 APK 并可被反编译提取；当前方案用于本地 PoC，正式产品应改为后端代理或 Firebase AI Logic。
- 配置为空或文件缺失时，“总结”开关不可用。

### 实现与依赖

- 使用 ADK Kotlin 2.2.0 的 Android artifact，通过 OpenAI 兼容的 `ChatCompletions` 指向 DeepSeek（`deepseek-chat`、`https://api.deepseek.com`）。
- Agent 使用 3 个 few-shot 示例，只输出 JSON。
- 每次总结使用独立的 `InMemorySessionService` / `InMemoryRunner`，总结结束即丢弃会话。
- 总结失败不影响原 ASR/Diar 流程；失败状态只在 feature 面板显示。
- ADK 2.2.0 要求使用 compileSdk 37；项目相应使用 AGP 8.13.2 + Gradle 8.13。ADK 依赖会明显增加 APK 体积。

## 电脑上查看评测结果

识别结束后，结果会写到应用目录 `eval-runs/<时间>/`。评测指标待定，当前可打开 ASR 文本、Diar 说话人分段，以及最终结构化输出（`summary.json`：`summary`、`action_items`、`open_questions`、`risks`、`schema_version`）。

电脑先启动接收脚本（USB 连接手机）。可在项目根目录双击 `receive-eval.bat`，或执行：

```powershell
powershell -ExecutionPolicy Bypass -File scripts/receive-eval.ps1
```

然后在手机上点：

- **上传全部到电脑**：把设备上每一轮结果都投射到电脑，打开对比列表
- **对比 ASR 结果**：打开全部轮次的 ASR 对比页
- **对比 Diar 结果**：打开全部轮次的 Diar 对比页
- **对比结构化结果**：打开全部轮次的最终结构化输出对比页

脚本通过 `adb reverse tcp:18766` 接收上传，保存到仓库下的 `eval-runs/`。

## 构建

```bash
./gradlew :feature-insight:testDebugUnitTest
./gradlew :app:assembleDebug
```

minSdk 26；compileSdk 37（ADK 2.2.0 要求）；LiteRT 使用 standalone（`litert` + `litert-gpu`），勿混用 `play-services-litert`。
