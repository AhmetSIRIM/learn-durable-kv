package io.github.ahmetsirim.durablekv

data class LogPosition(val segmentId: Int, val offset: Long)
