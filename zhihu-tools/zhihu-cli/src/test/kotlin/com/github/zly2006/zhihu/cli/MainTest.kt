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
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MainTest {
    @Test
    fun exportsStdinAsCanonicalJsonWhenTypedSourceMatches() {
        val result = invoke(
            arrayOf("export", "--input", "-", "--url", ANSWER_URL),
            fixtureBytes(),
        )

        assertEquals(0, result.status)
        assertEquals("", result.stderr)
        val document = ZhihuDocuments.decodeInput(result.stdout)
        assertEquals(ANSWER_URL, document.sourceUrl)
        assertTrue(result.stdout.contains("Café answer"))
        assertTrue(result.stdout.contains("\"images\""))
    }

    @Test
    fun rejectsMismatchedTypedSourceWithoutWritingJsonOrEchoingUrl() {
        val privateUrl = "https://www.zhihu.com/question/123/answer/999"
        val result = invoke(
            arrayOf("export", "--input", "-", "--url", privateUrl),
            fixtureBytes(),
        )

        assertEquals(2, result.status)
        assertEquals("", result.stdout)
        assertEquals("error: source URL does not match\n", result.stderr)
        assertFalse(result.stderr.contains(privateUrl))
    }

    @Test
    fun reportsInvalidUtf8ToStderrWithoutPartialStdout() {
        val result = invoke(arrayOf("export", "--input", "-"), byteArrayOf(0xc3.toByte(), 0x28))

        assertEquals(2, result.status)
        assertEquals("", result.stdout)
        assertEquals("error: input is not valid UTF-8\n", result.stderr)
    }

    @Test
    fun leavesExistingOutputUntouchedWhenInputIsInvalid() {
        val directory = Files.createTempDirectory("zhihu-cli-test")
        val input = directory.resolve("invalid.json")
        val output = directory.resolve("existing.json")
        try {
            Files.writeString(input, "{not JSON}", StandardCharsets.UTF_8)
            Files.writeString(output, "existing content", StandardCharsets.UTF_8)

            val result = invoke(
                arrayOf("export", "--input", input.toString(), "--output", output.toString()),
                byteArrayOf(),
            )

            assertEquals(2, result.status)
            assertEquals("", result.stdout)
            assertEquals("error: input is invalid\n", result.stderr)
            assertEquals("existing content", Files.readString(output, StandardCharsets.UTF_8))
            assertNoTemporaryOutput(directory)
        } finally {
            Files.deleteIfExists(input)
            Files.deleteIfExists(output)
            Files.deleteIfExists(directory)
        }
    }

    @Test
    fun replacesOutputWithOneCanonicalJsonDocument() {
        val directory = Files.createTempDirectory("zhihu-cli-test")
        val input = directory.resolve("detail.json")
        val output = directory.resolve("document.json")
        try {
            Files.write(input, fixtureBytes())
            Files.writeString(output, "old content", StandardCharsets.UTF_8)

            val result = invoke(
                arrayOf("export", "--input", input.toString(), "--output", output.toString()),
                byteArrayOf(),
            )

            assertEquals(0, result.status)
            assertEquals("", result.stdout)
            assertEquals("", result.stderr)
            assertEquals(ANSWER_URL, ZhihuDocuments.decodeInput(Files.readString(output)).sourceUrl)
            assertNoTemporaryOutput(directory)
        } finally {
            Files.deleteIfExists(input)
            Files.deleteIfExists(output)
            Files.deleteIfExists(directory)
        }
    }

    @Test
    fun replacesTheFilesystemTargetOfAnOutputPathWithSymlinkAndParentSegments() {
        val directory = Files.createTempDirectory("zhihu-cli-test")
        try {
            if ("posix" !in directory.fileSystem.supportedFileAttributeViews()) return
            val physical = Files.createDirectory(directory.resolve("physical"))
            val child = Files.createDirectory(physical.resolve("child"))
            val link = Files.createSymbolicLink(directory.resolve("link"), child)
            val decoy = Files.writeString(directory.resolve("document.json"), "keep")
            val expectedOutput = physical.resolve("document.json")

            val result = invoke(
                arrayOf("export", "--input", "-", "--output", link.resolve("../document.json").toString()),
                fixtureBytes(),
            )

            assertEquals(0, result.status)
            assertEquals("keep", Files.readString(decoy))
            assertEquals(
                ANSWER_URL,
                ZhihuDocuments.decodeInput(Files.readString(expectedOutput)).sourceUrl,
            )
        } finally {
            Files.walk(directory).use { paths ->
                paths.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
            }
        }
    }

    @Test
    fun printsHelpWithSyntaxAndTypedSourceRule() {
        val result = invoke(arrayOf("export", "--help"), byteArrayOf())

        assertEquals(0, result.status)
        assertEquals("", result.stderr)
        assertTrue(result.stdout.contains("zhihu export --input <path|->"))
        assertTrue(result.stdout.contains("same Zhihu answer or article"))
    }

    @Test
    fun reportsFixedUsageDiagnosticForInvalidArguments() {
        val result = invoke(arrayOf("export", "--input"), byteArrayOf())

        assertEquals(2, result.status)
        assertEquals("", result.stdout)
        assertEquals("error: invalid command line\n", result.stderr)
    }

    private fun fixtureBytes(): ByteArray = checkNotNull(javaClass.getResourceAsStream("/detail-answer.json"))
        .use { it.readBytes() }

    private fun assertNoTemporaryOutput(directory: java.nio.file.Path) {
        assertFalse(
            Files.list(directory).use { paths ->
                paths.anyMatch { it.fileName.toString().startsWith(".zhihu-export-") }
            },
        )
    }

    private fun invoke(args: Array<String>, input: ByteArray): Result {
        val stdout = ByteArrayOutputStream()
        val stderrBytes = ByteArrayOutputStream()
        val stderr = PrintStream(stderrBytes, true, StandardCharsets.UTF_8)
        val status = runCli(args, ByteArrayInputStream(input), stdout, stderr)
        stderr.flush()
        return Result(
            status = status,
            stdout = stdout.toString(StandardCharsets.UTF_8),
            stderr = stderrBytes.toString(StandardCharsets.UTF_8),
        )
    }

    private data class Result(val status: Int, val stdout: String, val stderr: String)

    private companion object {
        const val ANSWER_URL = "https://www.zhihu.com/question/123/answer/456"
    }
}
