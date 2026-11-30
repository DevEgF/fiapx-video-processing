package com.fiapx.worker.infrastructure

import com.fiapx.worker.support.LogCapture
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class WorkDirCleanerTest {

	@TempDir
	lateinit var root: Path

	@Test
	fun `folders and files left by a killed run are removed, and the root stays`() {
		val stale = Files.createDirectories(root.resolve("e1b0-123/frames"))
		Files.writeString(stale.resolve("frame_0001.png"), "x")
		Files.writeString(root.resolve("e1b0-123/source"), "y")
		Files.writeString(root.resolve("solto.tmp"), "z")

		LogCapture.capturing(WorkDirCleaner::class.java.name) { WorkDirCleaner(root).clean() }

		assertTrue(Files.isDirectory(root))
		assertEquals(emptyList(), Files.list(root).use { it.toList() })
	}

	@Test
	fun `an empty or missing work directory is not an error`() {
		WorkDirCleaner(root).clean()
		WorkDirCleaner(root.resolve("nao-existe")).clean()

		assertEquals(false, Files.exists(root.resolve("nao-existe")))
	}

	@Test
	fun `a symlink inside the work directory is removed as a link and its target is untouched`() {
		val outside = Files.createDirectories(root.resolve("fora"))
		val outsideFile = Files.writeString(outside.resolve("importante.txt"), "x")
		val work = Files.createDirectories(root.resolve("work"))
		Files.createSymbolicLink(work.resolve("atalho"), outside)

		WorkDirCleaner(work).clean()

		assertEquals(emptyList(), Files.list(work).use { it.toList() })
		assertTrue(Files.isDirectory(outside))
		assertTrue(Files.exists(outsideFile))
	}

	@Test
	fun `a nested symlink is removed as a link and its target is untouched`() {
		val outside = Files.createDirectories(root.resolve("fora"))
		val outsideFile = Files.writeString(outside.resolve("importante.txt"), "x")
		val work = Files.createDirectories(root.resolve("work"))
		val nested = Files.createDirectories(work.resolve("job/frames"))
		Files.createSymbolicLink(nested.resolve("atalho"), outside)

		WorkDirCleaner(work).clean()

		assertEquals(emptyList(), Files.list(work).use { it.toList() })
		assertTrue(Files.isDirectory(outside))
		assertTrue(Files.exists(outsideFile))
	}
}
