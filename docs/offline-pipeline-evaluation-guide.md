# 离线转写链路评测：指标说明与分步实现

本文记录离线流水线（VAD + ASR、Diar、声纹、Fusion）的评测方法和从零开始的实现步骤。目标是先在一段短录音上得到可信的 **CER** 和 **DER**，再逐步扩展到声纹、Fusion、端到端指标和性能。

当前状态：本文中的 trace 导出、评分脚本和 `scripts/eval/` 尚未实现；先记录方案，不改生产识别算法。OOM 相关的实现背景见 [offline-pipeline-heap-oom.md](./offline-pipeline-heap-oom.md)。

评测里始终只有两个角色：

- **reference**：人工标注的参考结果
- **hypothesis**：系统输出

所有指标比较的都是这两者。区别只在于：CER 比较文字，DER 比较“谁在什么时候说话”，端到端指标比较文字、说话人和时间是否同时正确。

---

## 一、当前链路和基本对象

```text
WAV ─┬─ Silero VAD ─ Offline X-ASR ─┐
     └─ Nemotron Diar ──────────────┼─ Fusion ─ 结果
                  └─ Voiceprint ────┘
```

- Silero VAD 只影响 ASR 切句，不参与 Diar。
- Diar 独立运行，不依赖 ASR 结果。
- Voiceprint 和 Fusion 都依赖 Diar 的 turn。
- 因此，VAD 的效果不能只看 VAD 指标，还要看它对 ASR CER 的影响。

### turn 和 utterance

- **turn**：Diar 输出的一个说话人连续片段，例如“A 从 0 秒到 2.3 秒”。
- **utterance**：ASR 输出的一句话。当前 App 中通常对应一个 VAD 切出的 ASR 段，例如“[0.1–2.3 秒] 大家好”。

当前 Fusion 给每条 ASR utterance 只贴一个说话人。如果 VAD 把两个人的话合在同一个 5 秒段里，这条 utterance 不可能完全贴对。因此后面要单独统计“句子跨多个说话人”的比例。

### RTTM

RTTM 每行一个说话人 turn：

```text
SPEAKER meeting01 1 0.000 2.300 <NA> <NA> A <NA> <NA>
```

评测时主要使用：

- 第 4 列：开始时间（秒）
- 第 5 列：持续时长（秒），注意不是结束时间
- 第 8 列：说话人 ID

### STM

STM 记录“谁在什么时候说了什么”，做 tcpWER 等端到端评估时用：

```text
meeting01 1 A 0.000 2.300 大 家 好
```

中文按字做 token 时，字之间用空格分开。

### 说话人 ID 是局部编号

Diar 输出中的 `spk0`、`spk1` 是每场会议内部的编号，和参考标注里的 `A`、`B` 不一定能直接对应。计算 DER 时，工具会自动寻找最优映射；自己做 Fusion 准确率对比时必须先映射，否则即使结果完全正确也会显示错误。

---

## 二、指标是什么意思

### 1. VAD：检不检得出有人说话

参考里有人说话的时间段叫 speech，系统 VAD 输出也是一些时间段。

- **Miss（漏检）**：人确实说话了，但 VAD 没检出来
- **FA（False Alarm，虚警）**：没人说话，但 VAD 认为有
- **Detection Error Rate**：`(Miss 秒数 + FA 秒数) / 参考语音总秒数`
- **DCF（可选）**：`0.25 × 虚警率 + 0.75 × 漏检率`

其中虚警率是“虚警时长 / 非语音时长”，漏检率是“漏检时长 / 语音时长”。

当前 [SherpaVadOfflineAsr.kt](../data/src/main/kotlin/com/example/meetingrecording/data/offline/asr/SherpaVadOfflineAsr.kt#L134-L141) 的设置是：最小语音 0.25 秒、最小静音 0.25 秒、最长 5 秒。它会把非常短的“嗯、对”丢掉，也会把长段话切成多句，这些都需要观察。

VAD 的价值主要看它对 ASR 文本的影响：用理想 VAD 切句和当前 VAD 切句分别跑同一个 ASR，比较 CER 的差。Diar 自己也会做语音/非语音判断，不要用 Silero VAD 去代替 Diar 的语音判断。

### 2. ASR：文字对不对

中文主要看 **CER（字错误率）**：

```text
CER = (替换 S + 删除 D + 插入 I) / 参考总字数
```

例如：

- 参考：`今天天气很好`（6 个字）
- 系统：`今天天汽很好啊`（7 个字）
- 1 个替换（气→汽），1 个插入（多了一个“啊”）
- CER = (1 + 0 + 1) / 6 = 33.3%

要点：

- **S/D/I 分解**能说明问题类型：替换多通常是识别错了；删除多可能是漏词或 VAD 切掉了；插入多可能是噪声或幻觉。
- **WER** 的定义相同但以词为单位。中文一般用 CER，避免不同分词器导致 WER 不可比。
- 中文主要指标通常先去掉标点和空白，并统一全角/半角；规则要固定。标点准确率和数字/英文 ITN 可以单独统计。
- ASR 的文字质量应在**整场会议拼接后的文本**上比较，不要“参考第 1 句 vs 系统第 1 句”。参考标注的句子边界和 VAD 切出的句子边界不一样，按句比会把切句差异误算成听写错误。WER/CER 的对齐和错误统计可参考 [NIST sclite](https://raw.githubusercontent.com/usnistgov/SCTK/88ca3a8377faf0d7fce1708c8438a1b4b4c2d316/doc/sclite.htm)。

### 3. Diar：谁在什么时候说话

最常用的是 **DER（Diarization Error Rate）**：

```text
DER = (Miss + FA + Speaker Confusion) / 被评分的参考语音总时长
```

- **Miss**：参考里有人说话，系统没检出来
- **FA**：参考里没人说话，系统却输出了一段
- **Speaker Confusion**：两边都有说话，但系统贴错了人

例如参考语音总长 100 秒，系统漏了 5 秒、虚警 3 秒、贴错人 2 秒，DER = 10%。DER 可以超过 100%，因为虚警可能比参考语音还多。

几个容易混淆的概念：

- **collar（容差）**：评测时把参考边界前后的一小段排除在评分外，用来容忍人工标注的边界误差。常见的是参考边界前后各 0.25 秒，也就是通常说的 ±0.25 秒。**`pyannote.metrics` 的 `collar` 参数是总宽度，±0.25 秒要写 0.5；NIST 的 0.25 通常指前后各 0.25 秒。** 不同工具必须先确认。
- **collar 不是 Diar 的合并间隔**。Diar 的 0.25 秒“同一说话人短空隙并段”是后处理参数，collar 是评分规则，两者无关。
- **是否包含重叠语音**：包含时，重叠段会同时算进两个说话人的语音时长，指标通常更严格、更接近真实会议；忽略时更容易得到好看的数字。建议两种都报。
- **JER**：按说话人分别算 Jaccard 相似度再平均，相对更不偏袒话多的人，可作为 DER 的补充。
- **说话人数是否正确**：系统输出几个 speakerId，参考有几个说话人。
- **短 turn 比例和每个说话人的召回率**：DER 是按时长加权的，一个只说两句话的人即使输出错误，对 DER 影响也可能很小，但对 Fusion 和声纹很明显。

当前 Diar 每 10ms 一帧，阈值 0.5，同一说话人的空洞小于 0.25 秒就合并，见 [Nemotron3Diarizer.kt](../data/src/main/kotlin/com/example/meetingrecording/data/diar/nemotron/Nemotron3Diarizer.kt#L335)。如果以后要比较 0.25 秒和 0.15 秒，只导出最终 turn 不够，需要额外保留每帧的 speaker 概率。

### 4. 声纹：识别这个人是谁

流程：

1. 每个人登记一段音频，提取一条声纹向量（enrollment）
2. 会议中某段音频提取向量，与登记库比较余弦相似度
3. 超过阈值就标成对应名字，否则保持未知

当前 [VoiceprintAttribution.kt](../domain/src/main/kotlin/com/example/meetingrecording/domain/voiceprint/VoiceprintAttribution.kt#L18-L24) 的策略：

- 登记时通常录制 3 秒
- 对每个 Diar 说话人只取**最长的一条 turn**
- turn 不足 0.5 秒就跳过
- 最多用 3 秒
- 余弦相似度阈值 0.6

相关指标：

- **覆盖率 coverage**：Diar 检出的说话人中，有多少拿到了名字
- **识别准确率**：拿到名字的人中，有多少名字是正确的
- **未知说话人**：真实说话人没有登记在库里，系统应该保持“未知”
- **FAR（False Accept Rate）**：未知说话人被错误认证成某个已登记的人
- **FRR（False Reject Rate）**：已登记的人被系统拒绝，没给出名字
- **EER（Equal Error Rate）**：调整阈值时，FAR 和 FRR 相等那一点的错误率，用来衡量声纹模型本身的好坏

实际会议通常是**开集识别**：并不是所有人都登记过。不能只统计“已命名部分的准确率”，还要同时报告覆盖率、未知人误认比例。评测时保证登记音频和测试音频来自不同录音，并使用与 App 相同的 3 秒登记流程；用干净的 10 秒音频评测，而产品实际只用一条最长 3 秒的 turn，结果会虚高。

### 5. Fusion：把文字和说话人贴在一起

当前 Fusion 的规则大致是：

- 对每条 ASR 句子，找与它重叠时间最长的 Diar turn
- 如果最大重叠占句子时长的比例不到 15%，就改为找最近的 turn（中点距离不超过 0.4 秒）
- 如果还不够，就用最后一个说话人兜底
- 否则标为未知

见 [SpeakerAttribution.kt](../domain/src/main/kotlin/com/example/meetingrecording/domain/fusion/SpeakerAttribution.kt#L99-L135)。

要看这些指标：

- **每句说话人归属准确率**：最终每条 utterance 的说话人是否正确
- **按字数加权的归属准确率**：长句子权重更大，更贴近用户实际看到的文本
- **未知率**：最终有多少句子没有贴到说话人。未知不能从准确率里直接排除，否则指标会虚高
- **ASR 句子跨多个参考说话人的比例**：这是单标签 Fusion 的结构性上限，必须单独统计
- **各分支的命中率和错误率**：分别由“15% 重叠”“0.4 秒吸附”“末尾兜底”“未知”处理了多少句、各错了多少

如果 ASR 段跨两个人，这条 utterance 无论贴谁都不可能完整正确，此时要归因到 VAD/ASR 切句或 Fusion 设计，不能只看 Diar。

### 6. 端到端：文字、说话人和时间一起评

- **cpWER**：把每个说话人的所有词拼起来，尝试所有说话人排列，取 WER 最小的一种。它同时把“说错字”和“贴错人”都算进错误。
- **tcpWER**：在 cpWER 上加入时间约束，词的时间差太远也不能算对，防止系统把很早和很晚的词都塞给同一个说话人。中文把每个汉字当 token 时，可以称 **cpCER**、**tcpCER**。
- 工具推荐 [MeetEval](https://github.com/fgnt/meeteval)，支持 cpWER、tcpWER 和错误可视化。

注意：tcpWER 的时间容差（collar）和 DER 的 250ms collar 不是一回事；MeetEval 文档给出的建议是在 LibriCSS 上用 2–5 秒，具体要按数据和时间戳质量来定。这个指标先放在第二轮，第一轮不用急着做。

### 7. 性能指标

- **RTF（实时率）**：处理耗时 / 音频时长。1 分钟音频用 30 秒处理完，RTF = 0.5。越小越好；离线处理虽然可以大于 1，但用户会等更久。
- **p50/p95**：多次运行的耗时统计。只看一次容易受 CPU 负载和温控影响。
- **峰值内存**：Android 上可看 PSS、Java/Native heap，或进程的 VmHWM（历史最高 RSS）。OOM 文档里的 16、25、60 分钟录音可以作为性能回归用例。

Microsoft 的嵌入式语音性能文档也建议在真实设备、真实负载下多次测量，并看 RTF 的分位数（[Embedded Speech 性能评测](https://learn.microsoft.com/en-us/azure/ai-services/speech-service/embedded-speech-performance-evaluations)）。

---

## 三、分步实现

第一轮目标只做：**一段 2–5 分钟、2–3 个说话人的会议，人工标注，算 CER 和 DER**。声纹、Fusion、tcpWER 和性能放到后面。

### 第 1 步：做一份最小参考集

1. 用 App 录一段 **2–5 分钟、2–3 人**的对话，最好有一次被打断或几个人同时说话。
2. 建一个 CSV，例如 `eval/ref/meeting01.csv`：

```csv
meetingId,speaker,startSec,endSec,text
meeting01,A,0.00,2.30,大家好
meeting01,B,2.30,4.10,开始吧
```

- `speaker` 可以先写 A/B
- 每换一个说话人或一个语义段记一行
- 有重叠就写两条时间重叠的行
- 时间从 WAV 的 0 秒开始，单位是秒

3. 用 Audacity 等工具听录音、定位时间。先标 10–20 行即可，不需要一上来标完整场。
4. 这段 CSV 就是真值来源。可以让 ASR 输出当听写草稿，但必须逐字核对，不能把当前模型输出直接当真值。

有了 CSV，后面可以转换成：

- RTTM：`SPEAKER meeting01 1 <start> <end-start> <NA> <NA> A <NA> <NA>`
- STM：`meeting01 1 A <start> <end> 大 家 好`（做 tcpWER 时再用）

第一轮验收标准：时间能对上 WAV，说话人没有混乱，去掉标点和空白后的参考文本完整。

### 第 2 步：给流水线加一个可选的中间结果导出

目前 [DefaultOfflineMeetingPipeline.kt](../data/src/main/kotlin/com/example/meetingrecording/data/offline/DefaultOfflineMeetingPipeline.kt#L32-L128) 只把最终结果给调用方；日志不是结构化数据，无法做可靠评测。建议加一个**调试时启用的 trace 导出**，不改变识别算法：

```json
{
  "meetingId": "meeting01",
  "durationSec": 63.2,
  "asr": [
    {"startSec": 0.10, "endSec": 2.30, "text": "大家好"}
  ],
  "turns": [
    {"speakerId": 0, "startSec": 0.00, "endSec": 2.40}
  ],
  "utterances": [
    {"startSec": 0.10, "endSec": 2.30, "speakerId": 0, "text": "大家好"}
  ],
  "timingsMs": {"asr": 1200, "diar": 5600, "voiceprint": 250, "fusion": 10}
}
```

第一轮先存这些：

- ASR 的 `AsrDelta` 列表
- Diar 的 `SpeakerTurn` 列表
- 最终 `Utterance` 列表
- 各阶段耗时

后续再增加：

- VAD 段
- 声纹每个 speaker 的分数、实际使用的 turn 时长
- Fusion 的决策分支
- Diar 每帧概率（只想研究 0.25 秒间隔和阈值时再加）

当前代码中各阶段的信息位置：

- VAD 段目前在 `SherpaVadOfflineAsr` 内部产生，需要增加一个回调才能拿到
- `OfflineDiarBatch.diarize` 已经直接返回 `List<SpeakerTurn>`
- `VoiceprintAttribution.labelTurns` 目前只返回 `speakerId → 名字`，要拿分数需要扩展
- `SpeakerAttribution` 的选择逻辑是 private，要记录分支也需要扩展

可以复用现有调试入口：`MeetingForegroundService` 里已有 `ACTION_DIAG_DIAR`（见 [MeetingForegroundService.kt](../app/src/main/kotlin/com/example/meetingrecording/service/MeetingForegroundService.kt#L73-L122)），再加一个 `DIAG_EVAL`，用同样的模型加载流程跑指定 WAV，把 JSON 写到 `filesDir/eval/`。使用可选回调/观察者，不要影响正常录音转写流程。

验收标准：在 App 里跑一个 WAV，拿到 JSON；ASR 文本和导出的 `asr-*.txt` 一致；所有时间都在 `[0, durationSec]` 范围内。

### 第 3 步：先跑 CER 和 DER

**CER** 最简单。把 ASR 的 `text` 按时间顺序拼起来，和参考 CSV 的文字按同一规则规范化（去标点、去空白、统一全角/半角），然后：

```python
import jiwer
print(jiwer.cer(ref_text, hyp_text))
```

不要“参考第 1 句 vs 系统第 1 句”比较，因为 VAD 切句和人工分段本来就不一样；第一轮比较整场拼接文本。

快速起步：即使还没有 trace，也可以先用 App 已导出的 `asr-<meetingId>.txt`（见 [AsrResultFileWriter.kt](../data/src/main/kotlin/com/example/meetingrecording/data/offline/AsrResultFileWriter.kt#L42-L48)）先算 CER；DER 还需要导出 Diar turns。

**DER** 需要先把 Diar turns 转成 RTTM，一份参考、一份系统输出。用 `pyannote.metrics` 的 Python API 最方便（不需要配置它的 database protocol）：

```python
from pyannote.core import Annotation, Segment
from pyannote.metrics.diarization import DiarizationErrorRate

def load_rttm(path):
    ann = Annotation()
    with open(path, encoding="utf-8") as f:
        for line in f:
            p = line.split()
            if len(p) < 8 or p[0] != "SPEAKER":
                continue
            start = float(p[3])
            dur = float(p[4])
            speaker = p[7]
            ann[Segment(start, start + dur), speaker] = True
    return ann

ref = load_rttm("meeting01.ref.rttm")
hyp = load_rttm("meeting01.hyp.rttm")

for collar in (0.0, 0.5):   # pyannote 的 0.5 等于 ±0.25s
    metric = DiarizationErrorRate(collar=collar)
    print("collar", collar, "DER", metric(ref, hyp))
    print(metric.compute_components(ref, hyp))
```

`compute_components` 会给出 `missed detection`、`false alarm`、`confusion`、`total` 等组成项，正好用来判断 DER 主要来自哪里。一次只读一场会议，并保证参考和系统 RTTM 里的 File ID 一致。

环境方面，先装纯 Python 的两个包：

```powershell
python -m venv .venv-eval
.\.venv-eval\Scripts\python.exe -m pip install pyannote.metrics jiwer
```

建议把 `.venv-eval/` 加到 [.gitignore](../.gitignore)，不要提交虚拟环境。第一轮不用 MeetEval；它需要编译 Cython 扩展，在 Windows + Python 3.13 上可能遇到 C++ 编译问题，等做端到端评分时再换 Python 3.11 或 3.12，或在 WSL 里安装。dscore 的 md-eval 依赖 Perl，第一轮用 `pyannote.metrics` 就够。

### 第 4 步：用 oracle 替换做诊断

有了 baseline 后，逐个把某一阶段替换成真值，观察指标变化：

| 想定位的环节 | 对比实验 |
| --- | --- |
| VAD | 理想 VAD 段 + 当前 ASR，对比当前 VAD + 当前 ASR 的 CER |
| Diar | 理想 turns + 当前 ASR/Fusion，对比预测 turns + 当前 ASR/Fusion |
| 声纹 | 理想 turns + 声纹，对比预测 turns + 声纹；再看“未登记”和“未过阈值”的区别 |
| Fusion 规则 | 理想 turns + 理想 ASR 段，看当前 Fusion 规则本身 |

这样得到的差值是诊断工具，不要简单相加成“总误差”。

### 第 5 步：看结果后按现象判断

| 现象 | 先检查 |
| --- | --- |
| 理想 VAD 下 CER 仍高 | ASR 模型、录音质量、口音、噪声 |
| CER 正常，但 DER 高 | 看 DER 组成：Miss 多、FA 多还是 Confusion 多；再看短 turn 比例 |
| ASR 和 Diar 都不错，但最终说话人不准 | 检查 ASR 句是否跨多个说话人、Fusion 走了哪个分支 |
| 声纹覆盖低、漏名字 | 检查有多少 speaker 因最长 turn 不足 0.5 秒被跳过、Diar 是否把一个人切成多段 |
| 声纹错认多 | 检查分数分布、阈值为 0.6 是否合适、登记音频与会议环境是否差异过大 |
| 长录音慢或内存涨 | 记录 16、25、60 分钟的阶段耗时和峰值内存 |

每次只改一个变量，在开发集上调整，在测试集上验证。记录每次结果的版本、数据、参数和代码 commit，不要只记一个指标数字。

---

## 四、常见错误

1. **把 speakerId 直接和参考名字比较**：先做说话人映射。
2. **collar 单位用错**：`pyannote.metrics` 中 `collar=0.5` 才等于 ±0.25 秒；其他工具先确认是单边还是双边。
3. **文本规范化不一致**：两边必须使用同一套去标点、去空白规则。
4. **按 ASR 句子边界比较 CER**：VAD 边界不同不等于听写错误，先按整场拼接比。
5. **把 `tokenStartsSec` 当成真实词时间**：当前它是按字数均匀分配的。
6. **用同一批数据调参又报结果**：调参看开发集，最终只在测试集上报。
7. **只看总数**：小数据集上 0.5% 的差异可能没有意义，必须同时看错误类型和具体例子。

---

## 五、最小闭环验收与后续

第一轮最小闭环：

1. 一段 2–5 分钟的 WAV + 一份 10–20 行的参考 CSV
2. 给离线流水线加可选的 trace 导出
3. 用 `jiwer` 算 CER、用 `pyannote.metrics` 算 DER（0 和 ±0.25 秒两种 collar）
4. 看一眼 DER 的三个组成项和 ASR 的前几个错误

后续再按需要扩展：

- 声纹覆盖率、开集 FAR/FRR、阈值扫描
- Fusion 分支统计、跨说话人句子比例
- oracle 替换实验
- MeetEval 的 cpWER/tcpWER
- 16/25/60 分钟录音的 RTF 和峰值内存

如果要做外部对比，可以参考中文会议语料 [AISHELL-4](https://github.com/felixfuyihui/AISHELL-4)、[AliMeeting](https://www.openslr.org/119/) 和中文声纹语料 [CN-Celeb](https://www.openslr.org/82)；这些数据用于模型层面对比，最终 App 效果仍应以真机录音为准，并注意麦克风条件和数据许可证。

参考：

- [pyannote.metrics 评测指标文档](https://pyannote.github.io/pyannote-metrics/reference.html)
- [dscore：DER/JER 与 RTTM 说明](https://github.com/nryant/dscore)
- [MeetEval：cpWER/tcpWER](https://github.com/fgnt/meeteval)
- [NIST SCTK sclite](https://raw.githubusercontent.com/usnistgov/SCTK/88ca3a8377faf0d7fce1708c8438a1b4b4c2d316/doc/sclite.htm)
- [Microsoft 嵌入式语音性能评测](https://learn.microsoft.com/en-us/azure/ai-services/speech-service/embedded-speech-performance-evaluations)
