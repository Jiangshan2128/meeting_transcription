package com.example.meetingrecording.domain.port

/**
 * 声纹登记库端口：持久化「名字 → embedding」。与存储实现解耦。
 */
interface VoiceprintStore {
  /** 已登记声纹的名字列表（有序）。 */
  suspend fun listNames(): List<String>

  /** 保存/覆盖一个声纹。 */
  suspend fun save(name: String, embedding: FloatArray)

  /** 读取声纹向量；不存在返回 null。 */
  suspend fun load(name: String): FloatArray?

  /** 删除声纹。 */
  suspend fun delete(name: String)
}
