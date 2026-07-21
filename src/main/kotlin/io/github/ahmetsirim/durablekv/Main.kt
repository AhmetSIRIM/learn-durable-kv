package io.github.ahmetsirim.durablekv

import java.nio.file.Path

fun main(args: Array<String>) {
    val dataDir = Path.of(args.firstOrNull() ?: "data")
    println("learn-durable-kv, data dir: $dataDir (set/get/quit)")
    DurableKv(dataDir).use { store ->
        print("> ")
        generateSequence(::readLine)
            .map(Command::parse)
            .takeWhile { command -> command != Command.Quit }
            .forEach { command ->
                when (command) {
                    is Command.Set -> {
                        store.put(command.key, command.value)
                        println("OK")
                    }
                    is Command.Get -> println(store.get(command.key) ?: "(nil)")
                    is Command.Malformed -> println(command.reason)
                    Command.Quit -> error("unreachable, takeWhile stops on Quit")
                }
                print("> ")
            }
    }
}
