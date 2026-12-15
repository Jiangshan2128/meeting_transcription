# 离线转写堆内存 OOM：调查与修复计划

录音 `meeting-bf3d699b-9fbe-476b-8a6b-6b994e9aebf7.wav` 在会后转写时发生 Java 堆 OOM。本文分两部分：**一、调查**（分配失败的含义、堆上同时活着的几份数据、释放时机、上游做法）；**二、修复计划**（阶段 1/2/3 的递进方案）。代码尚未按本文修改。

---

## 一、调查

### 现象

```text
Failed to allocate a 98304016 byte allocation
with 25165824 free bytes and 78MB until OOM,
target footprint 345351128, growth limit 402653184
```

| 日志 | 含义 |
| --- | --- |
| `98304016` byte | 这次要的数组，约 93.75MB |
| free `25165824` | 当前堆里只剩 24MB 空闲 |
| target footprint `345351128` | 堆已经长到约 329MB |
| growth limit `402653184` | 这台设备的 Java 堆上限 384MB |
| 78MB until OOM | 离上限还剩约 78MB，小于要的 94MB |

64 位 Android 上数组对象头是 16 字节，剩下的正好是 **24,576,000 个 float**：

```text
16 + 24,576,000 × 4 = 98,304,016
```

这次失败发生在说话人分离还在计算的中途。那几块大数组都还有引用，垃圾回收腾不出一块连续的 94MB。

### 录音在哪

应用私有目录，不在公共存储：

```text
/data/user/0/com.example.meetingrecording/files/recordings/meeting-<UUID>.wav
```

本次文件名是 `meeting-bf3d699b-9fbe-476b-8a6b-6b994e9aebf7.wav`。由 `WavPcmRecorder` 在 `context.filesDir/recordings/` 下创建，格式为 16 kHz、单声道、16-bit PCM WAV。

普通文件管理器看不到。可用：

```bash
adb shell run-as com.example.meetingrecording ls -l files/recordings
```

时长可用 `(文件字节数 - 44) / 32000` 秒估算。调查时这台电脑上的 adb 设备没有安装该包，没有读到文件长度。下面的 16 分钟阈值来自分配大小本身，不依赖这次文件有多少字节。

### 当前走的是离线整文件

结束录音后，`MeetingForegroundService` 调用 `DefaultOfflineMeetingPipeline`。离线 encoder 文件存在时，`OfflineDiarBatch` 使用 `StreamConfig.OFFLINE` 和 `Nemotron3Diarizer.runFile`：

1. `readWavAsFloatPcm` 把整段 WAV 读成一块 `FloatArray`。
2. ASR 和 Diar 共用这块 PCM。
3. `runFile` 把整段 PCM 再送进 `MelFrontend`，然后按块跑 offline 图。

模型内部大约 27 秒一块往下算，但第一块开始之前，整场录音已经在堆里。工程里另有 `low_latency` 流式引擎（约 0.72 秒一步）。这条会后转写不用它。只有离线模型文件缺失时，才会退回流式图，并且仍然是先读完整文件再批量推进去。

### 这 94MB 是什么

这个长度在本路径里对应 mel 缓存翻倍。

`MelFrontend` 把算过的每一帧 log-mel 按顺序留在 `cache` 里。一帧 10 毫秒、128 个数。缓存从 `128 × 3000`（30 秒）起，不够就 `copyOf` 翻倍：

```text
30 秒 → 1 分钟 → 2 分钟 → 4 分钟 → 8 分钟 → 16 分钟 → 32 分钟容量
```

第 96,000 帧（正好 16:00）还塞得进 12,288,000 个 float 的旧数组，约 47MB。下一帧要换成 24,576,000 个 float 的新数组，也就是日志里的 94MB。`copyOf` 完成之前，旧数组不能扔。

因此只要会议长过 16 分钟，离线 Diar 就会走到这一次分配。若某次分配的 float 数组长度恰好也是 24,576,000（1536 秒 = 25 分 36 秒的 16 kHz 采样），读 WAV 或预加重拷贝会要同一块大小。本次堆已经到约 329MB，更符合「旧缓存还在，又要新的 94MB」这一刻，而不是读文件的第一下。

### 堆上同时有哪些大块

神经网络自己的状态并不随会议变长。模型卡里 speaker cache 固定 264 帧，FIFO 有上限，流式图 B 的 T 固定 541，离线图 B 的 T 固定 684。撑满 384MB 的是宿主把整段历史留在 Java 堆上。

#### 原始 PCM

波形就是麦克风记下的幅度，按时间排成的一串数。WAV 里每个采样 2 字节；读进程序后除以 32768，变成大约 -1 到 1 的 float，每个 4 字节。

`readWavAsFloatPcm` 先 `readBytes()` 得到整文件 `byte[]`，再分配 `FloatArray` 逐个填入。25 分钟大约：

| 数组 | 大小 |
| --- | --- |
| `byte[]` | 约 48MB |
| `FloatArray` | 约 96MB |

填数时两块叠在一起。函数返回后 `byte[]` 不再被引用，float 这份留下。`MeetingForegroundService` 把它交给整条流水线，ASR、Diar、声纹标注共用，直到这次转写协程结束。

#### 预加重波形

预加重是算频谱之前对波形做的固定加工，不是又录了一次：

```text
y[0] = x[0]
y[n] = x[n] - 0.97 × x[n-1]
```

人声低频能量大、高频能量小。相邻采样差不多时，减完靠近 0；突然变化会更明显。这个模型训练用的系数就是 0.97，端上必须按同一公式算。

`runFile` 调用 `mel.append(整段 PCM)`，把每个采样抄进 `MelFrontend.y` 并做上述运算。`y` 和原始 PCM 等长。25 分钟再占约 96MB。算某一帧频谱时，实际只用该帧中心前后各 256 个已经预加重的采样，一共 512 点。

#### mel 缓存

存的是已经算好的频谱，不是波形。每帧算完就写入 `cache`，容量翻倍增长。16 分钟时旧缓存约 47MB，新缓存要 94MB，抄写期间两本都在。

离线 `runFile` 按 104 帧一块调用 `frames(0)`、`frames(104)`、`frames(208)`……每帧只算一次。模型要的 104×128 个数已经在 `melBuf` 里并送进图 A。这本越记越厚的缓存没有第二次读者。

流式 `push` 不同：下一块会回头读刚算过的大约 32 帧重叠，所以流式路径仍需要一小段缓存。会后转写走的是离线路径。

#### 其他随时长增长的对象

- `runFile` 按全文件分配 `embeds`（隐藏维 512）。16 分钟大约再占 25MB，录音越长越大。
- 全部 logits 放进 `ArrayList<Float>`。logit 是模型每 10 毫秒给 8 个说话人打的原始分，之后再换成概率。25 分钟大约 120 万个数。装箱后每个数是一个小对象加一个地址；紧凑的 `FloatArray` 大约只要 5MB。这不是那次 94MB 失败本身，但会抬高已经占用的 329MB。

官方验证用的是 21.5 秒和 97.6 秒的片段，Android 演示约 78 秒。97.6 秒的 mel 缓存大约 5MB，样例看不出 16 分钟这次翻倍。样例里的 `MelFrontend` 同样是「每帧算一次并永久缓存」。

### 堆内存什么时候释放

Java 堆不是用完立刻还回去。没有变量再指向这块数组之后，下一次垃圾回收才把空间还回堆。大数组分配失败前，运行时会先尝试回收；仍然被引用的对象收不掉。

| 对象 | 何时不再被引用 |
| --- | --- |
| WAV `byte[]` | `readWavAsFloatPcm` 返回之后。填 float 的那一会儿它还活着 |
| 原始 PCM | 服务里这次 `runCatching` 结束。ASR、Diar、声纹全程握着它 |
| ASR 各段采样 | `asr.transcribe` 返回之后，早于 Diar。是否已经还回堆，取决于其间有没有发生垃圾回收 |
| `y`、mel 缓存、整段 embeds、装箱 logits | `diarize` / `runFile` 结束、`Nemotron3Diarizer` 不再被引用。缓存翻倍发生在 `runFile` 正中间，新数组还没分配成功时旧 `cache` 仍被字段指着 |
| LiteRT 图 | `diarize` 的 `finally` 里 `close`。这主要是原生内存，不是上面几块 Java 数组 |

### 上游对大文件流水线怎么控堆

原则：堆上只留当前这一步还要用的窗口，加上最终要交出去的小结果。会议变长，增加的是文字和时间戳，不是又一份波形。

#### sherpa-onnx

[`sherpa-onnx-vad-with-offline-asr.cc`](https://github.com/k2-fsa/sherpa-onnx/blob/master/sherpa-onnx/csrc/sherpa-onnx-vad-with-offline-asr.cc)：

- 每次只往 VAD 送一个固定窗口（Silero 为 512 个采样，约 32 毫秒）。
- 切出一段就立刻建识别流、解出文字，然后 `Pop()` 丢掉这段采样。识别流随这次循环结束释放。
- VAD 内部缓冲会把已经划出段落的采样弹掉。
- 留下的是开始时间、结束时间、一句文字。

[issue #1571](https://github.com/k2-fsa/sherpa-onnx/issues/1571) 中维护者说明：不要把长 WAV 整段丢给非流式模型，注意力占用随段长增长；长文件要先切短段。官方这个 C++ 示例开头仍用 `ReadWave` 把整文件读进一个数组，优化的是后面不要再堆所有语音段。按包读盘、连整段 PCM 也不留在内存里的写法，出现在后续的文件示例里。

#### Nemotron-3 Diarization

[litert-community/Nemotron-3-Diarization-LiteRT](https://huggingface.co/litert-community/Nemotron-3-Diarization-LiteRT) 与 transformers 的 `Nemotron3DiarizationProcessor`：

- 图的输入尺寸是固定的。流式 T = 541 行，离线 T = 684 行。每一步填同一块输入。
- speaker cache 最多 264 帧，FIFO 有上限。满了就压缩，只留 264 个位置。会议从 1 分钟到 1 小时，这块大小不变。
- 每一步只交出这一块自己的分数。下一块继续用同一本小本子。
- 公布的离线 `run_file` 会先算整段 mel，测量对象是大约 97 秒的短文件。长音频用的是上面这套有上限的状态。

两级不要叠加大数组。ASR 结束并释放识别器和语音段之后，再让 Diar 分配自己的窗口。两边按窗口从 WAV 读取，避免「全长 `byte[]` + 全长 float + 全长预加重」三份同时在场。

峰值大约是：当前 VAD 窗口或当前一块 mel、一份有上限的说话人缓存、模型的固定输入，再加上句子和 turn 的结果列表。

### 这些做法里，哪些适用于当前的非流式

换成每 0.72 秒一步的流式循环，是另一条路径。留在现在的离线 `runFile` 上，仍然适用、而且更直接的是下面几条。

官方非流式合同是整文件、短音频（他们测的是约 97 秒）。「整文件离线」本身覆盖不了超过 16 分钟、堆上限 384MB 的会议。

留在 offline 图上时，宿主可以不再多抄整场副本。模型和图的分块方式可以不动：

- **mel 不留历史。** 给 `MelFrontend` 一个构造期只读参数（`retainFrames`），离线构造时传 `false`。`frames` 仍把当前块算进已有的 `melBuf`，跳过 `cache.copyOf` 和写入缓存。流式 `push` 保持 `true`，继续记住约 32 帧重叠。关掉之后，离线一场会的 mel 只占当前 104×128×4 ≈ 53KB。
- **波形只留当前块还要用的采样。** 预加重只依赖当前采样和前一个采样，可以用原始波形当场计算，不必再存一份等长的 `y`。已经算完的采样，下一块不会再读。
- **特征不要先按整场分配。** 一块大约 27 秒，算完可以丢掉。
- **logits 用一块连续的 `FloatArray`。** 不要用 `ArrayList<Float>` 装箱。
- **ASR 继续按 sherpa 的非流式做法。** 长文件用 VAD 切短句，一句识别完就释放。本工程 `maxSpeechDuration` 为 5 秒，一段大约 320KB。现在是先收集全部语音段再逐段识别，段的采样会在 ASR 这一步里叠在全长 PCM 旁边。

说话人 cache 要跨整场留着，一块接一块传下去。不要把会议切成多段、每段各自 `runFile`。每段都会清空这本小本子，同一个人会被当成新人。

`largeHeap` 只是把上限抬高。下一次缓存翻倍出现在约 32 分钟，新数组约 187MB。堆调大消化不了多份全长拷贝。

### 涉及的代码

| 位置 | 作用 |
| --- | --- |
| `data/.../offline/WavPcmRecorder.kt` `readWavAsFloatPcm` | 整文件 `readBytes` 再转 float |
| `app/.../service/MeetingForegroundService.kt` | 停录后读整段 PCM，交给离线流水线 |
| `data/.../offline/DefaultOfflineMeetingPipeline.kt` | ASR 与 Diar 共用同一块 PCM |
| `data/.../offline/OfflineDiarBatch.kt` | 有离线模型时 `runFile`；logits 用 `ArrayList<Float>` |
| `data/.../diar/nemotron/Nemotron3Diarizer.kt` `runFile` | 整段 `mel.append`，再按 104 帧跑图 A |
| `data/.../diar/nemotron/MelFrontend.kt` `frames` | 每帧写入缓存，不够则 `copyOf` 翻倍 |
| `data/.../offline/asr/SherpaVadOfflineAsr.kt` | VAD 分段后识别；分段采样在识别过程中保留 |

---

## 二、修复计划（阶段 1 / 2 / 3）

### 结论：三步是递进且互补，都要做

OOM 不是一块大对象造成的，而是 **6 块相互独立的大对象叠加**，把 384MB 堆压爆。三个阶段各自去掉不同的大块，互不包含，所以**缺一不可**；「只做阶段三」会让 `y`、mel 缓存、装箱 logits、ASR 分段采样仍在场，OOM 只是被推迟，不是被解决。

| 25 分钟会议 | 大小 | 解决阶段 |
| --- | --- | --- |
| 全长 PCM `FloatArray` | ~96MB | 3.2 |
| 读 WAV 瞬间的 `byte[]` | ~48MB | 3.2 |
| 全长预加重 `y` | ~96MB | 2.1 |
| mel 缓存（仍会翻倍） | ~94MB → 下次 187MB | 1.1 |
| 全长 `embeds` | ~38MB | 3.1 |
| 装箱 logits `ArrayList<Float>` | ~20MB（装箱 + 双份） | 1.2 |
| ASR 分段采样 | 接近说话总时长 | 2.2 |

两处「唯一」：

- **1.1 是唯一能让 mel 缓存停止随会议无限翻倍的改动** —— 不做它，缓存按 30s→1m→2m→4m→8m→16m→32m… 翻倍，最终必然超过任何堆上限。
- **2.1 是唯一能去掉全长预加重副本的改动** —— `y` 和原始 PCM 等长，只做 3 也去不掉它。

执行顺序 1→2→3 是按**风险/依赖**排的，不是「3 包含 1、2」。

### 阶段一 —— 治本：干掉触发 OOM 的那一下 + 装箱开销

目标：**最小改动、最低风险，先让 16 分钟（以及明显更长）的会议不再 OOM。**

#### 1.1 `MelFrontend` 帧保留（构造期只读 `retainFrames`）

**现状**（`data/.../diar/nemotron/MelFrontend.kt`）：

```kotlin
private var cache = FloatArray(N_MELS * 3000)   // :47，128×3000 = 30 秒
private var cachedFrames = 0                    // :48

fun frames(first: Int, count: Int, out: FloatArray, outOffset: Int = 0) {  // :107
  for (j in 0 until count) {
    val i = first + j
    val dst = outOffset + j * N_MELS
    if (i < cachedFrames) {                     // :111 回读缓存
      cache.copyInto(out, dst, i * N_MELS, (i + 1) * N_MELS)
      continue
    }
    check(isFinal(i)) { ... }
    compute(i, out, dst)
    if (i == cachedFrames) {                    // :117 写缓存 + copyOf 翻倍 ← 94MB 在这里
      if ((i + 1) * N_MELS > cache.size) cache = cache.copyOf(maxOf(cache.size * 2, (i + 1) * N_MELS))
      out.copyInto(cache, i * N_MELS, dst, dst + N_MELS)
      cachedFrames++
    }
  }
}
```

**改动**（不用可变开关，按 `StreamConfig` 在构造期只读决定）：

1. `MelFrontend` 构造参数加只读的 `private val retainFrames: Boolean = true`，之后不可变。
2. `frames()` 里 `:117-121` 的「写缓存 + `copyOf`」整段包进 `if (retainFrames)`。
3. `OfflineDiarBatch` 构造 `MelFrontend` 时按模式传入：`OFFLINE`（`mode.useRunFile`）传 `retainFrames = false`，`LOW_LATENCY` 传 `true`。也可以让 `StreamConfig` 暴露只读属性 `retainMelFrames get() = this == OFFLINE`，由 `Nemotron3Diarizer` 统一传给 `MelFrontend`。

**为什么安全**：`runFile` 的 `frames()` 是 `frames(0)`、`frames(104)`、`frames(208)`…… `f0` 单调递增，**从不回读旧帧**，所以缓存没有第二个读者，关掉后 `cachedFrames` 恒为 0、`i < cachedFrames` 恒为假，每帧只 `compute` 一次。流式 `push` 保持 `retainFrames = true`，继续回读 ~32 帧重叠，行为不变。

**为什么不直接一律按 `true`**：一律保留则离线仍走 `copyOf` 翻倍（16 分钟后 94MB，OOM 原样还在）；一律不保留则流式 `push` 的 `i < cachedFrames` 回读失效。两条路径必须区分，只是用构造期只读配置区分，而不是运行时可变的 `var`。

**效果**：离线一场会议的 mel 只占当前 `melBuf`（104×128×4 ≈ 53KB），不再随会议涨到 94MB。**这一条直接去掉触发 OOM 的那次分配。**

**涉及文件**：

- `data/.../diar/nemotron/MelFrontend.kt`（加构造参数 `retainFrames` 并包住写缓存分支）
- `data/.../diar/nemotron/Nemotron3Diarizer.kt`（`StreamConfig.OFFLINE` 对应 `retainMelFrames = false`，传给 `MelFrontend`）
- `data/.../offline/OfflineDiarBatch.kt`（构造 `MelFrontend` 时按 `mode.useRunFile` 传 `retainFrames`）
- `third_party/nemotron3diar-ref/MelFrontend.kt` / `Nemotron3Diarizer.kt`（参考实现，如从 ref 拷贝需同步）

#### 1.2 `OfflineDiarBatch` 装箱 logits → 原生 `FloatArray`

**现状**（`data/.../offline/OfflineDiarBatch.kt`）：

```kotlin
val allLogits = ArrayList<Float>()       // :88
...
if (mode.useRunFile) {
  val steps = diarizer.runFile(pcm)      // :92
  for ((idx, step) in steps.withIndex()) {
    for (v in step.logits) allLogits += v // :94 每个 logit 装箱成一个 Float
    totalFrames += step.numFrames
  }
} else {
  ... for (v in step.logits) allLogits += v // :117 push 回退路径
}
...
val segs = Nemotron3Diarizer.segments(allLogits.toFloatArray(), totalFrames, threshold)  // :137 再转一次
```

**改动**：

1. 先跑完收集 `steps`（`runFile` 已返回 `List<Step>`，`push` 路径也把 step 收进一个 list）。
2. 累加 `totalFrames`，分配 `FloatArray(totalFrames * NUM_SPEAKERS)`（`NUM_SPEAKERS = 8`）。
3. 逐个 step `logits.copyInto(buf, offset)`，`offset += step.logits.size`。
4. `segments(buf, totalFrames, threshold)` 直接用 `buf`，删掉 `toFloatArray()`。

**效果**：25 分钟约 120 万个 logit。装箱 `Float`（16 字节 + 引用 + 列表开销）换成连续 `FloatArray`（4 字节/个），约省 15~20MB，并去掉最后 `toFloatArray()` 造成的双份峰值与 GC 压力。

**涉及文件**：

- `data/.../offline/OfflineDiarBatch.kt` `diarize`（`:88`、`:94`、`:117`、`:137`）

### 阶段二 —— 回收冗余的全长副本

目标：**去掉「原始 PCM 之外」那几份额外全长副本，把堆基线降下来。**

#### 2.1 `MelFrontend` 离线不建全长预加重 `y`

**现状**（`MelFrontend.kt` `append`）：

```kotlin
fun append(x: FloatArray, offset: Int = 0, count: Int = x.size - offset) {  // :87
  check(!closed) { "stream closed" }
  if (numSamples + count > y.size) y = y.copyOf(maxOf(y.size * 2, numSamples + count))  // :89 ← 全长 copyOf
  for (j in 0 until count) {
    val xi = x[offset + j]
    y[numSamples + j] = if (numSamples + j == 0) xi else xi - PREEMPHASIS * lastX  // 预加重写进 y
    lastX = xi
  }
  numSamples += count
}
```

`runFile` 调 `mel.append(整段 PCM)`，`y` 长到和 PCM 等长（25 分钟 ~96MB），而 `compute()` 算某一帧只用该帧窗口内 512 个已预加重的采样。

**改动**（二选一）：

- **(a) 即时预加重（推荐）**：`MelFrontend` 增加「持有原始 `samples` 引用 + 已算游标」的模式；`compute()` 从原始 `samples` 按 `y[n] = x[n] - 0.97*x[n-1]` 即时算该窗口的预加重，**彻底删掉 `y` 数组**。预加重只依赖当前采样和前一个采样，窗口外不需要。
- **(b) 分块 append + 消费即弃（最小改动）**：`runFile` 不 `append(整段)`，改成分块 `append`，`MelFrontend` 增加「已算采样可丢弃」的机制，`y` 只保留当前块 + 一个采样。

**效果**：去掉第二份全长 ~96MB。

**涉及文件**：

- `data/.../diar/nemotron/MelFrontend.kt`（`append` / `compute` / 新增字段）
- `data/.../diar/nemotron/Nemotron3Diarizer.kt` `runFile`（配合改调用方式）
- `third_party/nemotron3diar-ref/`（参考实现同步）

#### 2.2 `SherpaVadOfflineAsr` 边切边识别，不先收集全部段

**现状**（`data/.../offline/asr/SherpaVadOfflineAsr.kt`）：

```kotlin
private fun collectSpeechSegments(vad, samples, sampleRate): List<TimedSegment> {  // :119
  val out = ArrayList<TimedSegment>()
  fun drain() {
    while (!vad.empty()) {
      val segment = vad.front()
      if (isUsableSegment(...)) out += TimedSegment(startSec, endSec, segment.samples)  // :133 存一份采样副本
      vad.pop()
    }
  }
  var offset = 0
  while (offset + windowSize <= samples.size) {
    vad.acceptWaveform(samples.copyOfRange(offset, offset + windowSize))  // :140 512 窗
    drain()
    offset += windowSize
  }
  ...
  return out
}
```

`transcribe`（`:47-64`）先收集**所有** `TimedSegment`（每个带采样副本），再循环 `recognizeSegment`。所有语音段的采样和全长 PCM 同时在场。

**改动**：

1. 把 `drain()` 改成「每切出一段就立刻 `recognizeSegment` 并产出 `AsrDelta`」，不再把采样存进 `TimedSegment` 列表。
2. 对齐 sherpa-onnx 官方 `vad-with-offline-asr.cc`：一句识别完就 `vad.pop()` 丢掉采样，识别流随循环释放。
3. 只保留每句的 `(startSec, endSec, text)`。

**效果**：去掉「所有语音段采样叠加在全长 PCM 旁」的那份副本（`maxSpeechDuration=5s`，段采样累计接近说话总时长）。

**涉及文件**：

- `data/.../offline/asr/SherpaVadOfflineAsr.kt`（`collectSpeechSegments` / `transcribe`）

### 阶段三 —— 结构性：流水线化 + 按窗读盘

目标：**把内存峰值压成「常数 + 结果」，不再随会议时长线性涨波形副本。**

- **3.1** `Nemotron3Diarizer.runFile` 流水线化 —— 去掉全长 `embeds`（16 分钟 ~25MB / 25 分钟 ~38MB），换成 ~0.8MB 滑动窗口。
- **3.2** `MeetingForegroundService` 按窗读 WAV —— 去掉全长 `byte[]` + 全长 `FloatArray`，三个消费者（ASR / Diar / 声纹）各读各的窗口。

#### 3.0 现状回顾

停录后 `MeetingForegroundService.stopMeeting` 走的是整文件路径（`MeetingForegroundService.kt:225`）：

```text
readWavAsFloatPcm(WAV)  →  全长 FloatArray pcm
        │
        └── DefaultOfflineMeetingPipeline.transcribe(meetingId, pcm, …)
                ├── ASR   SherpaVadOfflineAsr.transcribe(pcm)      // VAD 512 窗，但先收集全部段
                ├── Diar  OfflineDiarBatch.diarize(pcm)            // runFile 整段 mel.append
                └── 声纹  VoiceprintAttribution.labelTurns(pcm, …)  // 整段
```

`runFile`（`Nemotron3Diarizer.kt:230`）是两趟结构：

```text
第一趟（frontend）：按 104 帧一块算 mel → graph A → embedding，
                   逐块 copyInto 填进全长 embeds[numEmbeds × 512]
第二趟（graph B）： start 按 chunkFrames 步进，每次 encode 从 embeds
                   按任意偏移取 [start, hi) 跑图 B，更新 speaker cache
```

堆上同时活着：全长 PCM（96MB）+ 全长 `y`（96MB）+ mel 缓存（47→94MB 翻倍）+ 全长 `embeds`（25~38MB）+ 装箱 logits（`ArrayList<Float>`）+ ASR 分段采样。

#### 3.1 `runFile` 流水线化

**为什么能流水线化**：graph B 的 step `k` 只依赖 embedding 区间 `[start_k, start_k + chunkFrames + rightContext)`。比 `start_k` 更早的已被 `cache.update` 折进 speaker cache；比 `start_k + chunkFrames + rightContext` 更晚的这一步还没用到。唯一跨 step 的状态是 speaker cache，它已在 `encode` 里顺序更新。因此每个 step 只需要「自己那一块 + look-ahead」一小段 embedding，不需要全文件。

**OFFLINE 关键数字**（`StreamConfig.OFFLINE`，`Nemotron3Diarizer.kt:48`）：

| 字段 | 值 | 含义 |
| --- | --- | --- |
| `chunkFrames` | 340 | 每个 step 产出 340 个 embedding（= 2720 帧 ≈ 27.2 秒）|
| `rightContext` | 40 | 每个 step 还要多看 40 个 embedding 的 look-ahead |
| `maxRows (t)` | 684 | 离线 graph B 的 T |
| `FRONTEND_FRAMES` | 104 | graph A 一块的 mel 帧数 |
| `blockEmbeds` | 104 / 8 = 13 | 一个 frontend block 产出的 embedding 数 |
| `SUBSAMPLING` / `HIDDEN` | 8 / 512 | 8 帧下采样成 1 个 embedding，每行 512 维 |

窗口大小：

```text
chunkFrames + rightContext + blockEmbeds = 340 + 40 + 13 = 393 个 embedding
393 × 512 × 4 ≈ 0.8MB
```

对比全长 `embeds`：16 分钟 ≈ 25MB，25 分钟 ≈ 38MB。**用 ~0.8MB 窗口替代 25~38MB 全量。**

**目标结构（伪代码）**：

```kotlin
fun runFile(samples: FloatArray): List<Step> {
  check(nextChunk == 0 && !finished) { "runFile needs a fresh diarizer" }
  finished = true
  mel.append(samples)   // 阶段二 2.1 后：不再建全长 y / 不写 mel 缓存
  mel.close()

  val valid = samples.size / MelFrontend.HOP
  val frames = valid + 1
  val numEmbeds = (frames + SUBSAMPLING - 1) / SUBSAMPLING
  val blockEmbeds = FRONTEND_FRAMES / SUBSAMPLING            // 13

  // 小滑动窗口（环形或 compact），容量 = chunk + look-ahead + 一个 block 余量
  val windowCap = config.chunkFrames + config.rightContext + blockEmbeds  // 393
  val window = FloatArray(windowCap * HIDDEN)
  val windowValid = BooleanArray(windowCap)

  var base = 0      // 窗口内第 0 个 embedding 的绝对下标
  var len = 0       // 窗口内已产出 embedding 数（= produced - base）
  var produced = 0  // frontend 已产出的 embedding 总数
  var k = 0         // 下一个待跑 step
  var start = 0     // 下一个 step 的 chunk 起点（绝对 embedding 下标）

  val steps = mutableListOf<Step>()
  var melMs = 0.0; var frontendMs = 0.0

  // 算一个 frontend block（104 帧 → 13 embedding），追加进窗口
  fun produceBlock() {
    val b = produced / blockEmbeds
    val f0 = b * FRONTEND_FRAMES
    val nf = minOf(FRONTEND_FRAMES, frames - f0)
    melBuf.fill(0f)
    val computed = minOf(nf, valid - f0)   // 末尾 masked frame 保持 0
    if (computed > 0) mel.frames(f0, computed, melBuf)
    val emb = engine.frontend(melBuf)
    val ne = minOf(blockEmbeds, numEmbeds - produced)
    // 写入窗口（环形写入 / 或必要时 compact 到头部）
    emb.copyInto(window, (len % windowCap) * HIDDEN, 0, ne * HIDDEN)
    for (j in 0 until ne) {
      windowValid[(len + j) % windowCap] = (produced + j) * SUBSAMPLING < valid
    }
    len += ne; produced += ne
  }

  fun stepReady(): Boolean {
    val hi = minOf(start + config.chunkFrames + config.rightContext, numEmbeds)
    return len >= hi - base       // 所需区间已全部产出
  }

  while (start < numEmbeds) {
    while (!stepReady()) produceBlock()
    val end = minOf(start + config.chunkFrames, numEmbeds)
    val hi  = minOf(end + config.rightContext, numEmbeds)
    val from = start - base       // 窗口内相对偏移
    val count = hi - start
    val lookahead = hi - end
    val step = encode(
      k, start * SUBSAMPLING,
      minOf(frames - start * SUBSAMPLING, (hi - start) * SUBSAMPLING),
      lookahead, window, from, count, end - start, start, windowValid,
      t0, t0, t0,
    )
    steps += if (k == 0) step.withFrontTime(melMs, frontendMs) else step
    // 滑动：丢掉已消费的 chunk，只留 rightContext 的 look-ahead 尾巴
    base = end
    len -= (end - start)
    start = end
    k++
  }
  nextChunk = k
  return steps
}
```

**改动点（逐项）**：

1. **`encode` 签名基本不变** —— 它已经只做 `embeds.copyInto(packed, cached*HIDDEN, from*HIDDEN, (from+count)*HIDDEN)`。把传入的数组从「全量 `embeds`」换成「窗口 `window`」，`from` 换成窗口内相对偏移 `start - base` 即可。`embedValid` 同样换成窗口内的 `BooleanArray`。
2. **`embedValid` 从全长改为窗口内** —— 原 `BooleanArray(numEmbeds) { it*SUBSAMPLING < valid }` 只占 ~numEmbeds 字节（25 分钟约 18KB），内存影响可忽略，但 masked-frame 边界逻辑（`encode` 里 `rowValid`）必须保住。
3. **窗口管理二选一**：
   - 环形缓冲（`(len % windowCap)` 写、`from` 读，需处理读写跨环），或
   - 简单 compact：每跑完一个 step，把保留尾巴 `arraycopy` 到头部。393×512×4 ≈ 0.8MB，每 27 秒才拷贝一次，开销可忽略，逻辑更简单，**推荐先做这版**。
4. **末尾 chunk**：最后一步 `hi = min(end + rightContext, numEmbeds)`，`lookahead < rightContext`，与现有逻辑一致；`computed = minOf(nf, valid - f0)` 保持末尾 masked frame 为零。

**涉及文件**：

| 文件 | 改动 |
| --- | --- |
| `data/.../diar/nemotron/Nemotron3Diarizer.kt` `runFile` | 两趟 → 一趟；全长 `embeds`/`embedValid` → 小窗口 |
| （可能）`data/.../diar/nemotron/Nemotron3Diarizer.kt` `encode` | 入参语义不变，仅确认能接受窗口内偏移 |
| `third_party/nemotron3diar-ref/Nemotron3Diarizer.kt` | 参考实现，若主工程直接从 ref 拷贝，需同步 |

#### 3.2 按窗读 WAV

**现状**：`WavPcmRecorder.readWavAsFloatPcm`（`WavPcmRecorder.kt:139`）：

```kotlin
fun readWavAsFloatPcm(file: File): FloatArray {
  val bytes = file.readBytes()      // 全长 byte[]，~48MB（25 分钟）
  ...
  val out = FloatArray(samples)     // 全长 FloatArray，~96MB
  for (i in 0 until samples) out[i] = bb.short / 32768f
  return out                        // byte[] 返回后释放，float 这份留下
}
```

之后这份全长 `pcm` 被 ASR、Diar、声纹三个消费者共享，直到 `transcribe` 结束才释放。

**目标结构**：把「读整文件」换成「按窗读盘」，三个消费者各自从 WAV 读自己需要的窗口，不再共享一块全长 PCM。引入一个只读的窗口源：

```kotlin
/** 16 kHz 单声道 16-bit PCM WAV 的只读窗口读取器（跳过 44 字节头）。 */
class WavPcmWindowSource(file: File) {
  val sampleCount: Long
  /** 读 [startSample, startSample + dst.size) 到 dst；越界部分补 0。 */
  fun read(startSample: Long, dst: FloatArray)
}
```

内部用 `RandomAccessFile`（或 `FileInputStream` + `skip`）按 `startSample` 定位，一次只读当前窗口的 `short` 转 `float`，不持有全长 `byte[]`。

**三个消费者各自怎么读**：

| 消费者 | 现状 | 3.2 后 |
| --- | --- | --- |
| ASR（`SherpaVadOfflineAsr`） | 拿全长 `pcm`，VAD 512 窗 + 先收集全部段 | 从 `WavPcmWindowSource` 每次读 512 采样喂 VAD，边切边识别（配合阶段二 2.2），只保留句子的 `(startSec, endSec, text)` |
| Diar（`OfflineDiarBatch` / `runFile`） | 拿全长 `pcm`，`mel.append` 整段 | `runFile` 改成接受窗口源，每 104 帧（或 27 秒 chunk）读一块 `append`，配合 3.1 流水线 |
| 声纹（`VoiceprintAttribution.labelTurns`） | 拿全长 `pcm` + turns | 改为按每个 turn 的 `[startSec, endSec]` 时间窗读对应 PCM 段做 CAM++ 提取（需核对 `labelTurns` 实际是否逐 turn 提取） |

**接口改动方向**：`OfflineMeetingPipeline.transcribe` 从「收 `FloatArray`」改为「收 WAV 文件或窗口源」：

```kotlin
override suspend fun transcribe(
  meetingId: String,
  wav: File,              // 或 WavPcmWindowSource
  onProgress: ((Float, String) -> Unit)?,
  runAsr: Boolean,
  runDiar: Boolean,
): OfflineMeetingResult
```

`MeetingForegroundService.stopMeeting` 不再调 `readWavAsFloatPcm`，直接把 `wav` 传进流水线。ASR 与 Diar 的调用点改为各自从窗口源读，避免两份全长副本在 ASR 结束后仍被 Diar 持有。

**涉及文件**：

| 文件 | 改动 |
| --- | --- |
| `data/.../offline/WavPcmRecorder.kt` | 新增 `WavPcmWindowSource`（只读窗口读取）；`readWavAsFloatPcm` 保留给其他调用方或废弃 |
| `app/.../service/MeetingForegroundService.kt` `stopMeeting` | 去掉 `readWavAsFloatPcm`，改传 `wav` |
| `data/.../offline/DefaultOfflineMeetingPipeline.kt` `transcribe` | 签名改 `wav` / 窗口源；ASR、Diar、声纹各读各的窗口 |
| `data/.../offline/asr/SherpaVadOfflineAsr.kt` | 从窗口源按 512 窗读 + 边切边识别 |
| `data/.../offline/OfflineDiarBatch.kt` / `Nemotron3Diarizer.runFile` | 从窗口源按块读，配合 3.1 |
| `data/.../voiceprint/…`（`VoiceprintAttribution`） | 按 turn 时间窗读 PCM 段，不拿全长 |

### 执行顺序与依赖

```text
阶段一（1.1 mel 不保留 → 1.2 logits 原生）
        │  先把触发 OOM 的那一下干掉，可独立验证「16 分钟不再崩」
        ▼
阶段二（2.1 y 不建全长 → 2.2 ASR 边切边识别）
        │  降堆基线
        ▼
阶段三（3.1 runFile 流水线化 → 3.2 按窗读 WAV）
        峰值趋近常数，25 分钟也不涨波形副本
```

- 每步**独立提交**，出问题可单独 revert。
- 3.1 依赖 2.1，3.2 依赖 2.2；1.1、1.2 相对独立可先做。

### 硬约束（任何阶段都不可违反）

- **speaker cache 跨整场保留**：一块接一块传下去，`cache.update` 顺序不变。**不要把会议切成多段、每段各跑一次 `runFile`**，否则 cache 清空、同一个人被当成新人。
- **数值路径不变**：只改「怎么读、怎么存中间特征」，不改 mel / 预加重 / graph 的计算；logits / turns 应与改造前逐位一致。
- **`largeHeap` 治标不治本**：只把下次翻倍推迟到约 32 分钟、变成 187MB，不解决多份全长副本。

### 风险与边界

- **chunk 对齐 / look-ahead 边界**：`rightContext` 跨 chunk 的那 40 个 embedding 必须保留到下一步，滑动窗口的 `base`/`len` 语义要精确。
- **居中首帧与末尾 chunk**：第一个 step 的居中取窗、最后一个 step 的 `lookahead < rightContext`、以及末尾 masked frame（`computed = minOf(nf, valid - f0)`）都要原样保留。
- **`embedValid` 掩码**：从全长 `BooleanArray` 改窗口内后，`encode` 里 `rowValid[r] = r < cached || embedValid[from + r - cached]` 的索引要对应到窗口内偏移。
- **与阶段一/二 的先后**：先做阶段一（mel 不保留、logits 换 `FloatArray`）+ 阶段二（`y` 不建全长、ASR 边切边识别），确认 25 分钟不再 OOM 且结果一致后，再动阶段三，避免一次性改动面过大无法定位回归。

### 验证

1. **单测**：`NemotronTurnGapTest` + 新增窗口化/原生 logits 测试，断言与旧实现逐位一致的 logits / turns。
2. **内存**：25 分钟 WAV 走完整离线流水线，堆峰值应约为「当前 VAD/mel 窗口 + 有界 speaker cache + 模型固定输入 + 结果列表」，不再随会议时长线性涨波形副本。
3. **结果一致性**：同一录音改造前后 `utterances` / `SpeakerTurn` 完全一致。
4. **分阶段回归**：每做完一个阶段跑一次 16 分钟、25 分钟样本，确认该阶段既省内存又不改结果。
