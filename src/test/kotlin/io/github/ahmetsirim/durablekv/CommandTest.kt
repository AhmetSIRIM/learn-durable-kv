package io.github.ahmetsirim.durablekv

import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.jupiter.api.Test

/**
 * Pure parsing tests; the REPL loop itself stays a thin untested shell
 * around this function plus the already-tested store.
 */
class CommandTest {

    @Test
    fun `parses set with the rest of the line as the value`() {
        Command.parse("set greeting hello brave new world") shouldBe
            Command.Set(key = "greeting", value = "hello brave new world")
    }

    @Test
    fun `parses get`() {
        Command.parse("get greeting") shouldBe Command.Get(key = "greeting")
    }

    @Test
    fun `parses quit and exit case-insensitively`() {
        Command.parse("QUIT") shouldBe Command.Quit
        Command.parse("exit") shouldBe Command.Quit
    }

    @Test
    fun `parses del`() {
        Command.parse("del greeting") shouldBe Command.Delete(key = "greeting")
    }

    @Test
    fun `parses compact`() {
        Command.parse("compact") shouldBe Command.Compact
    }

    @Test
    fun `parses checkpoint`() {
        Command.parse("checkpoint") shouldBe Command.Checkpoint
    }

    @Test
    fun `set without a value is malformed`() {
        Command.parse("set lonely-key").shouldBeInstanceOf<Command.Malformed>()
    }

    @Test
    fun `get with extra arguments is malformed`() {
        Command.parse("get too many").shouldBeInstanceOf<Command.Malformed>()
    }

    @Test
    fun `unknown command is malformed`() {
        Command.parse("delete key").shouldBeInstanceOf<Command.Malformed>()
    }

    @Test
    fun `blank line is malformed`() {
        Command.parse("   ").shouldBeInstanceOf<Command.Malformed>()
    }
}
