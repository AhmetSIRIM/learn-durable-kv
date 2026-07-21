package io.github.ahmetsirim.durablekv

sealed interface Command {

    data class Set(val key: String, val value: String) : Command

    data class Get(val key: String) : Command

    data class Delete(val key: String) : Command

    data object Compact : Command

    data object Checkpoint : Command

    data object Quit : Command

    data class Malformed(val reason: String) : Command

    companion object {
        // limit = 3 keeps everything after "set <key> " as one value token,
        // so values may contain spaces without any quoting syntax.
        fun parse(line: String): Command {
            val parts = line.trim().split(" ", limit = 3)
            return when (parts.first().lowercase()) {
                "set" -> when (parts.size) {
                    3 -> Set(key = parts[1], value = parts[2])
                    else -> Malformed("usage: set <key> <value>")
                }
                "get" -> when (parts.size) {
                    2 -> Get(key = parts[1])
                    else -> Malformed("usage: get <key>")
                }
                "del" -> when (parts.size) {
                    2 -> Delete(key = parts[1])
                    else -> Malformed("usage: del <key>")
                }
                "compact" -> when (parts.size) {
                    1 -> Compact
                    else -> Malformed("usage: compact")
                }
                "checkpoint" -> when (parts.size) {
                    1 -> Checkpoint
                    else -> Malformed("usage: checkpoint")
                }
                "quit", "exit" -> Quit
                else -> Malformed("unknown command, try: set/get/del/compact/checkpoint/quit")
            }
        }
    }
}
