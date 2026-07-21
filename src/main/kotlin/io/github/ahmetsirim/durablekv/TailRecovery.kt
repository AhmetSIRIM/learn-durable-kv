package io.github.ahmetsirim.durablekv

data class TailRecovery(val lastGoodOffset: Long, val discardedBytes: Long)
