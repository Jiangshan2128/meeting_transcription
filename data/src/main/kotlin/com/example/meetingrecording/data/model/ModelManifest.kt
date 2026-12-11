package com.example.meetingrecording.data.model

import com.example.meetingrecording.domain.model.ModelArchive
import com.example.meetingrecording.domain.model.ModelArtifact

/**
 * 当前产品只用：offline ASR + Silero VAD + Nemotron offline Diar。
 * 下载约定参考 Android LiteRT「Get a model」：HTTPS → filesDir，按大小校验。
 * URL 优先国内镜像，失败再回落官方源。
 */
object ModelManifest {
  private const val HF_NEMO =
    "https://huggingface.co/litert-community/Nemotron-3-Diarization-LiteRT/resolve/main"
  private const val HF_NEMO_MIRROR =
    "https://hf-mirror.com/litert-community/Nemotron-3-Diarization-LiteRT/resolve/main"

  private const val SHERPA_VAD =
    "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx"
  private const val SHERPA_XASR_OFFLINE_TAR =
    "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/" +
      "sherpa-onnx-x-asr-zipformer-transducer-zh-en-punct-int8-2026-06-03.tar.bz2"
  private const val SHERPA_CAMPPUS =
    "https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-recongition-models/" +
      "3dspeaker_speech_campplus_sv_zh_en_16k-common_advanced.onnx"

  /** GitHub → 国内常用代理（按序尝试）。 */
  private fun githubMirrors(originUrl: String): List<String> = listOf(
    "https://gh-proxy.com/$originUrl",
    originUrl,
  )

  /** Hugging Face：镜像优先。 */
  private fun hfUrls(filePath: String): List<String> = listOf(
    "$HF_NEMO_MIRROR/$filePath",
    "$HF_NEMO/$filePath",
  )

  /** 直接文件（VAD + Diar）。 */
  val files: List<ModelArtifact> = listOf(
    ModelArtifact(
      id = "silero-vad",
      relativePath = "silero-vad/silero_vad.onnx",
      downloadUrls = githubMirrors(SHERPA_VAD),
      expectedBytes = 643_854L,
    ),
    ModelArtifact(
      id = "nemo-frontend",
      relativePath = "nemotron/nemotron3_diar_frontend.tflite",
      downloadUrls = hfUrls("nemotron3_diar_frontend.tflite"),
      expectedBytes = 2_098_556L,
    ),
    ModelArtifact(
      id = "nemo-encoder-offline",
      relativePath = "nemotron/nemotron3_diar_encoder_offline_fp16.tflite",
      downloadUrls = hfUrls("nemotron3_diar_encoder_offline_fp16.tflite"),
      expectedBytes = 198_694_768L,
    ),
    ModelArtifact(
      id = "nemo-mel",
      relativePath = "nemotron/frontend_mel128_257.bin",
      downloadUrls = hfUrls("assets/frontend_mel128_257.bin"),
      expectedBytes = 131_584L,
    ),
    ModelArtifact(
      id = "nemo-hann",
      relativePath = "nemotron/hann400.bin",
      downloadUrls = hfUrls("assets/hann400.bin"),
      expectedBytes = 1_600L,
    ),
    ModelArtifact(
      id = "nemo-silence",
      relativePath = "nemotron/silence_embeds.bin",
      downloadUrls = hfUrls("assets/silence_embeds.bin"),
      expectedBytes = 2_048L,
    ),
    ModelArtifact(
      id = "voiceprint-campplus",
      relativePath = "voiceprint/3dspeaker_speech_campplus_sv_zh_en_16k-common_advanced.onnx",
      downloadUrls = githubMirrors(SHERPA_CAMPPUS),
      expectedBytes = 28_281_165L,
    ),
  )

  /** Offline X-ASR：官方 tar.bz2，应用内解压。 */
  val archives: List<ModelArchive> = listOf(
    ModelArchive(
      id = "xasr-offline-bundle",
      archiveRelativePath = "cache/xasr-offline.tar.bz2",
      downloadUrls = githubMirrors(SHERPA_XASR_OFFLINE_TAR),
      expectedArchiveBytes = 136_396_739L,
      members = listOf(
        ModelArtifact(
          id = "xasr-offline-encoder",
          relativePath = "xasr-offline/encoder-epoch-99-avg-1.int8.onnx",
          expectedBytes = 161_015_713L,
        ),
        ModelArtifact(
          id = "xasr-offline-decoder",
          relativePath = "xasr-offline/decoder-epoch-99-avg-1.onnx",
          expectedBytes = 11_309_084L,
        ),
        ModelArtifact(
          id = "xasr-offline-joiner",
          relativePath = "xasr-offline/joiner-epoch-99-avg-1.int8.onnx",
          expectedBytes = 2_581_422L,
        ),
        ModelArtifact(
          id = "xasr-offline-tokens",
          relativePath = "xasr-offline/tokens.txt",
          expectedBytes = 58_806L,
        ),
      ),
    ),
  )

  val artifacts: List<ModelArtifact>
    get() = files + archives.flatMap { it.members }
}
