/*
 * Zhihu++ - Free & Ad-Free Zhihu client for all platforms.
 * Copyright (C) 2024-2026, zly2006 <i@zly2006.me>
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation (version 3 only).
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.github.zly2006.zhihu.cli

import com.github.zly2006.zhihu.core.ZhihuDocuments
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.PrintStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import kotlin.system.exitProcess

private const val MAX_DOCUMENT_BYTES = 64 * 1024 * 1024

private const val HELP = """
Usage:
  zhihu export --input <path|-> [--url <expected-url>] [--output <path|->]

Read version-1 GUI export JSON or authorized narrow detail JSON and emit one
canonical JSON document. Input `-` reads stdin; output `-` or an omitted
`--output` writes JSON to stdout. This command does not fetch URLs.

When `--url` is supplied, it must identify the same Zhihu answer or article as
the input document's canonical source URL.
Input and output are limited to 64 MiB of UTF-8 JSON.

Options:
  --input <path|->       Required JSON input file, or `-` for stdin.
  --url <expected-url>   Require the document source to identify this target.
  --output <path|->      Write atomically to a file, or `-` for stdout.
  -h, --help             Show this help.
"""

private enum class Failure(val diagnostic: String) {
    USAGE("error: invalid command line"),
    INPUT_READ("error: input could not be read"),
    INPUT_TOO_LARGE("error: input exceeds 64 MiB limit"),
    INPUT_ENCODING("error: input is not valid UTF-8"),
    INPUT_INVALID("error: input is invalid"),
    URL_MISMATCH("error: source URL does not match"),
    OUTPUT_TOO_LARGE("error: output exceeds 64 MiB limit"),
    OUTPUT_WRITE("error: output could not be written"),
}

private sealed interface Arguments {
    data object Help : Arguments
    data class Export(
        val input: String,
        val expectedUrl: String?,
        val output: String,
    ) : Arguments

    data object Invalid : Arguments
}

fun main(args: Array<String>) {
    val status = runCli(args, System.`in`, System.out, System.err)
    if (status != 0) exitProcess(status)
}

internal fun runCli(
    args: Array<String>,
    stdin: InputStream,
    stdout: OutputStream,
    stderr: PrintStream,
): Int {
    when (val parsed = parseArguments(args)) {
        Arguments.Help -> return writeHelp(stdout, stderr)
        Arguments.Invalid -> return fail(Failure.USAGE, stderr)
        is Arguments.Export -> return export(parsed, stdin, stdout, stderr)
    }
}

private fun parseArguments(args: Array<String>): Arguments {
    val tokens = args.toList()
    if (tokens == listOf("--help") || tokens == listOf("-h") || tokens == listOf("export", "--help") ||
        tokens == listOf("export", "-h")
    ) {
        return Arguments.Help
    }
    if (tokens.firstOrNull() != "export") return Arguments.Invalid

    var input: String? = null
    var expectedUrl: String? = null
    var output: String? = null
    var index = 1
    while (index < tokens.size) {
        val option = tokens[index]
        if (index + 1 >= tokens.size) return Arguments.Invalid
        val value = tokens[index + 1]
        when (option) {
            "--input" -> {
                if (input != null) return Arguments.Invalid
                input = value
            }

            "--url" -> {
                if (expectedUrl != null) return Arguments.Invalid
                expectedUrl = value
            }

            "--output" -> {
                if (output != null) return Arguments.Invalid
                output = value
            }

            else -> return Arguments.Invalid
        }
        index += 2
    }

    return if (input == null) {
        Arguments.Invalid
    } else {
        Arguments.Export(input, expectedUrl, output ?: "-")
    }
}

private fun export(
    arguments: Arguments.Export,
    stdin: InputStream,
    stdout: OutputStream,
    stderr: PrintStream,
): Int {
    val inputBytes = try {
        if (arguments.input == "-") {
            readBounded(stdin)
        } else {
            Files.newInputStream(Paths.get(arguments.input)).use(::readBounded)
        }
    } catch (_: InputTooLargeException) {
        return fail(Failure.INPUT_TOO_LARGE, stderr)
    } catch (_: IOException) {
        return fail(Failure.INPUT_READ, stderr)
    } catch (_: SecurityException) {
        return fail(Failure.INPUT_READ, stderr)
    } catch (_: IllegalArgumentException) {
        return fail(Failure.INPUT_READ, stderr)
    }

    val json = try {
        decodeUtf8(inputBytes)
    } catch (_: CharacterCodingException) {
        return fail(Failure.INPUT_ENCODING, stderr)
    }

    val document = try {
        ZhihuDocuments.decodeInput(json)
    } catch (_: IllegalArgumentException) {
        return fail(Failure.INPUT_INVALID, stderr)
    } catch (_: RuntimeException) {
        return fail(Failure.INPUT_INVALID, stderr)
    }

    if (arguments.expectedUrl != null) {
        val matches = try {
            val expected = ZhihuDocuments.parseUrl(arguments.expectedUrl)
            val source = ZhihuDocuments.parseUrl(document.sourceUrl)
            expected != null && source != null && expected == source
        } catch (_: RuntimeException) {
            false
        }
        if (!matches) return fail(Failure.URL_MISMATCH, stderr)
    }

    val encoded = try {
        ZhihuDocuments.encode(document).toByteArray(StandardCharsets.UTF_8)
    } catch (_: RuntimeException) {
        return fail(Failure.INPUT_INVALID, stderr)
    }
    if (encoded.size > MAX_DOCUMENT_BYTES) return fail(Failure.OUTPUT_TOO_LARGE, stderr)

    return if (arguments.output == "-") {
        writeStdout(encoded, stdout, stderr)
    } else {
        writeFileAtomically(arguments.output, encoded, stderr)
    }
}

private fun readBounded(input: InputStream): ByteArray {
    val result = ByteArrayOutputStream()
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    var total = 0
    while (true) {
        val count = input.read(buffer)
        if (count < 0) break
        if (count == 0) {
            val next = input.read()
            if (next < 0) break
            if (total == MAX_DOCUMENT_BYTES) throw InputTooLargeException()
            result.write(next)
            total++
            continue
        }
        if (count > MAX_DOCUMENT_BYTES - total) throw InputTooLargeException()
        result.write(buffer, 0, count)
        total += count
    }
    return result.toByteArray()
}

private fun decodeUtf8(bytes: ByteArray): String = StandardCharsets.UTF_8.newDecoder()
    .onMalformedInput(CodingErrorAction.REPORT)
    .onUnmappableCharacter(CodingErrorAction.REPORT)
    .decode(ByteBuffer.wrap(bytes))
    .toString()

private fun writeStdout(bytes: ByteArray, stdout: OutputStream, stderr: PrintStream): Int = try {
    stdout.write(bytes)
    stdout.flush()
    if (stdout is PrintStream && stdout.checkError()) {
        fail(Failure.OUTPUT_WRITE, stderr)
    } else {
        0
    }
} catch (_: IOException) {
    fail(Failure.OUTPUT_WRITE, stderr)
}

private fun writeFileAtomically(path: String, bytes: ByteArray, stderr: PrintStream): Int {
    var temporary: Path? = null
    return try {
        val destination = Paths.get(path).toAbsolutePath()
        val parent = destination.parent ?: throw IOException()
        temporary = Files.createTempFile(parent, ".zhihu-export-", ".tmp")
        Files.newOutputStream(temporary, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING).use {
            it.write(bytes)
        }
        Files.move(
            temporary,
            destination,
            StandardCopyOption.ATOMIC_MOVE,
            StandardCopyOption.REPLACE_EXISTING,
        )
        temporary = null
        0
    } catch (_: Exception) {
        fail(Failure.OUTPUT_WRITE, stderr)
    } finally {
        temporary?.let { temp ->
            try {
                Files.deleteIfExists(temp)
            } catch (_: Exception) {
                // The destination was never replaced; a temporary file may remain on cleanup failure.
            }
        }
    }
}

private fun writeHelp(stdout: OutputStream, stderr: PrintStream): Int = try {
    stdout.write(HELP.toByteArray(StandardCharsets.UTF_8))
    stdout.flush()
    if (stdout is PrintStream && stdout.checkError()) fail(Failure.OUTPUT_WRITE, stderr) else 0
} catch (_: IOException) {
    fail(Failure.OUTPUT_WRITE, stderr)
}

private fun fail(failure: Failure, stderr: PrintStream): Int {
    stderr.print("${failure.diagnostic}\n")
    return 2
}

private class InputTooLargeException : IOException()
