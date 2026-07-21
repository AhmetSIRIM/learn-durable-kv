package io.github.ahmetsirim.durablekv

sealed class LogReadException(message: String) : Exception(message)

class CorruptRecordException(message: String) : LogReadException(message)

class TruncatedRecordException(message: String) : LogReadException(message)
