package com.example.meetingrecording.data.model

import android.util.Log
import com.example.meetingrecording.domain.model.ModelArtifact
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

/** 从 sherpa offline tar.bz2 解出指定成员到 models 根目录。 */
object TarBz2Extractor {
  private const val TAG = "AdaTest"

  fun extractMembers(archive: File, modelsRoot: File, members: List<ModelArtifact>) {
    check(archive.isFile) { "归档不存在: ${archive.absolutePath}" }
    val want = members.associateBy { File(it.relativePath).name }
    val found = HashSet<String>()
    FileInputStream(archive).use { fis ->
      BufferedInputStream(fis).use { bis ->
        BZip2CompressorInputStream(bis).use { bz ->
          TarArchiveInputStream(bz).use { tar ->
            var entry = tar.nextEntry
            while (entry != null) {
              if (!entry.isDirectory) {
                val name = File(entry.name).name
                val artifact = want[name]
                if (artifact != null && name !in found) {
                  val out = File(modelsRoot, artifact.relativePath)
                  out.parentFile?.mkdirs()
                  FileOutputStream(out).use { output ->
                    tar.copyTo(output)
                  }
                  if (artifact.expectedBytes > 0 &&
                    !HttpModelDownloader.sizeOk(out.length(), artifact.expectedBytes)
                  ) {
                    out.delete()
                    error("解压后大小不符: ${out.name} ${out.length()} vs ${artifact.expectedBytes}")
                  }
                  found += name
                  Log.i(TAG, "解压 ${out.relativeTo(modelsRoot)} bytes=${out.length()}")
                }
              }
              entry = tar.nextEntry
            }
          }
        }
      }
    }
    val missing = want.keys - found
    check(missing.isEmpty()) { "归档缺少文件: $missing" }
  }
}
