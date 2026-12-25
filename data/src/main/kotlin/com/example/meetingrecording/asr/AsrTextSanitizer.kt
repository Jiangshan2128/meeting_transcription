package com.example.meetingrecording.asr

/**
 * 清掉 sherpa-onnx 模型可能直接放进结果文本里的特殊 token。
 * FireRedASR2-AED 的 <sil>、<unk>、<zh> 等都会出现在 text 中，需要作为模型元信息过滤。
 */
private val ASR_SPECIAL_TOKEN = Regex("""<[^<>\s]+>""")
private val ASR_WHITESPACE = Regex("""\s+""")

internal fun sanitizeAsrText(raw: String): String {
  return raw.replace(ASR_SPECIAL_TOKEN, " ").replace(ASR_WHITESPACE, " ").trim()
}
