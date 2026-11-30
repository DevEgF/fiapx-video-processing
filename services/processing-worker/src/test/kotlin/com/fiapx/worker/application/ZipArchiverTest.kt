package com.fiapx.worker.application

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.util.zip.ZipFile
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

class ZipArchiverTest {

	@TempDir
	lateinit var dir: Path

	private fun frame(name: String, content: String): Path = Files.writeString(dir.resolve(name), content)

	@Test
	fun `the zip has one entry per frame, by base name and in the given order`() {
		val files = listOf(frame("frame_0001.png", "a"), frame("frame_0002.png", "bb"), frame("frame_0003.png", "ccc"))
		val target = dir.resolve("frames.zip")

		ZipArchiver().zip(files, target)

		ZipFile(target.toFile()).use { zip ->
			assertEquals(listOf("frame_0001.png", "frame_0002.png", "frame_0003.png"), zip.entries().asSequence().map { it.name }.toList())
			assertContentEquals("bb".toByteArray(), zip.getInputStream(zip.getEntry("frame_0002.png")).readAllBytes())
		}
	}

	@Test
	fun `the order is the one given, not alphabetical`() {
		val target = dir.resolve("frames.zip")

		ZipArchiver().zip(listOf(frame("b.png", "1"), frame("a.png", "2")), target)

		ZipFile(target.toFile()).use { zip -> assertEquals(listOf("b.png", "a.png"), zip.entries().asSequence().map { it.name }.toList()) }
	}

	@Test
	fun `it returns the size of the zip file`() {
		val target = dir.resolve("frames.zip")

		val size = ZipArchiver().zip(listOf(frame("frame_0001.png", "x".repeat(1000))), target)

		assertEquals(Files.size(target), size)
		assertEquals(true, size > 0)
	}

	@Test
	fun `each frame is deleted once it is in the zip, and the zip is still complete`() {
		val files = listOf(frame("frame_0001.png", "a"), frame("frame_0002.png", "bb"))
		val target = dir.resolve("frames.zip")

		ZipArchiver().zip(files, target)

		assertEquals(emptyList(), files.filter { Files.exists(it) })
		ZipFile(target.toFile()).use { zip ->
			assertContentEquals("a".toByteArray(), zip.getInputStream(zip.getEntry("frame_0001.png")).readAllBytes())
			assertContentEquals("bb".toByteArray(), zip.getInputStream(zip.getEntry("frame_0002.png")).readAllBytes())
		}
	}

	@Test
	fun `a frame is deleted before the next one is read, so they never pile up with the zip`() {
		val first = frame("frame_0001.png", "a")
		val second = dir.resolve("frame_0002.png") // não existe: a leitura falha depois de o primeiro entrar no zip

		assertThrows<NoSuchFileException> { ZipArchiver().zip(listOf(first, second), dir.resolve("frames.zip")) }

		assertEquals(false, Files.exists(first))
	}

	@Test
	fun `an empty list is an error and nothing is written`() {
		val target = dir.resolve("frames.zip")

		assertThrows<IllegalArgumentException> { ZipArchiver().zip(emptyList(), target) }

		assertEquals(false, Files.exists(target))
	}

	@Test
	fun `a missing frame is an error`() {
		assertThrows<NoSuchFileException> { ZipArchiver().zip(listOf(dir.resolve("nao-existe.png")), dir.resolve("frames.zip")) }
	}
}
