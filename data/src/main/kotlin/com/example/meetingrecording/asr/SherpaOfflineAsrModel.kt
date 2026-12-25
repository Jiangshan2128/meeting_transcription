package com.example.meetingrecording.asr

/**
 * sherpa-onnx OfflineRecognizer 支持的模型家族。
 * 不同模型只是配置和文件不同，VAD 切段与结果转换可共用。
 */
enum class SherpaOfflineAsrModel(val requiredFiles: List<String>) {
  XASR(
    listOf(
      "encoder-epoch-99-avg-1.int8.onnx",
      "decoder-epoch-99-avg-1.onnx",
      "joiner-epoch-99-avg-1.int8.onnx",
      "tokens.txt",
    ),
  ),
  FIRE_RED_ASR2_AED(
    listOf(
      "encoder.int8.onnx",
      "decoder.int8.onnx",
      "tokens.txt",
    ),
  ),
}
