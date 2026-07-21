package io.github.ahmetsirim.durablekv

data class CompactionResult(
    val segmentsCompacted: Int,
    val bytesBefore: Long,
    val bytesAfter: Long,
)
