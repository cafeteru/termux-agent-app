package com.termux.agent

import com.termux.agent.infrastructure.ssh.DirectoryListingSuccess
import com.termux.agent.infrastructure.ssh.DirectoryListingError
import com.termux.agent.infrastructure.ssh.*
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files

class WorkspaceBrowserTest {

    @TempDir
    lateinit var tempFolder: File

    @Test
    fun parentPathHandlesRootNestedAndTrailingSlashes() {
        assertNull(WorkspaceBrowser.parentPath(""))
        assertNull(WorkspaceBrowser.parentPath("/"))
        assertEquals("/", WorkspaceBrowser.parentPath("/data"))
        assertEquals("/", WorkspaceBrowser.parentPath("/data/"))
        assertEquals("/data/data", WorkspaceBrowser.parentPath("/data/data/com.termux"))
        assertEquals("/data/data", WorkspaceBrowser.parentPath("/data/data/com.termux/"))
    }

    @Test
    fun childPathJoinsRootAndNestedPaths() {
        assertEquals("/data", WorkspaceBrowser.childPath("/", "data"))
        assertEquals("/home/termux/repo", WorkspaceBrowser.childPath("/home/termux", "repo"))
        assertEquals("/home/termux/repo", WorkspaceBrowser.childPath("/home/termux/", "repo"))
    }

    @Test
    fun displayNameExtractsFolderOrFallback() {
        assertEquals("Seleccionar proyecto", WorkspaceBrowser.displayName(""))
        assertEquals("Seleccionar proyecto", WorkspaceBrowser.displayName("   "))
        assertEquals("/", WorkspaceBrowser.displayName("/"))
        assertEquals("termux-agent-app", WorkspaceBrowser.displayName("/home/termux/termux-agent-app"))
        assertEquals("termux-agent-app", WorkspaceBrowser.displayName("/home/termux/termux-agent-app/"))
    }

    @Test
    fun parseDirectoryListingOutputParsesNoiseSortedDirsAndEmptyDirs() {
        val raw = "MOTD noise line\n" +
            WorkspaceBrowser.MARKER +
            "/home/termux\u0000zeta\u0000Alpha\u0000.\u0000..\u0000alpha\u0000beta\u0000"
        val result = WorkspaceBrowser.parseDirectoryListingOutput(raw, exitStatus = 0)
        assertTrue(result is DirectoryListingSuccess)
        val success = result as DirectoryListingSuccess
        assertEquals("/home/termux", success.currentPath)
        assertEquals(listOf("Alpha", "alpha", "beta", "zeta"), success.subdirectories)

        val emptyResult = WorkspaceBrowser.parseDirectoryListingOutput(
            WorkspaceBrowser.MARKER + "/home/termux/empty\u0000",
            exitStatus = 0
        )
        assertEquals(
            DirectoryListingSuccess("/home/termux/empty", emptyList()),
            emptyResult
        )
    }

    @Test
    fun parseDirectoryListingOutputMapsErrorsAndMissingMarker() {
        assertEquals(
            DirectoryListingError("No se pudo abrir el directorio."),
            WorkspaceBrowser.parseDirectoryListingOutput("", exitStatus = 1)
        )
        assertEquals(
            DirectoryListingError("Sin permiso de lectura en este directorio."),
            WorkspaceBrowser.parseDirectoryListingOutput("", exitStatus = 2)
        )
        assertEquals(
            DirectoryListingError("Error al listar directorios (código 127)."),
            WorkspaceBrowser.parseDirectoryListingOutput("", exitStatus = 127)
        )
        assertEquals(
            DirectoryListingError("Respuesta inesperada al listar directorios."),
            WorkspaceBrowser.parseDirectoryListingOutput("random output", exitStatus = 0)
        )
    }

    @Test
    fun shellListingCommandHandlesEmptyNormalSpecialCharsHiddenAndSymlinkDirs() {
        HostTestSupport.assumeShellContract(
            WorkspaceBrowser.LIST_DIRECTORIES_COMMAND,
            tempFolder
        )
        HostTestSupport.assumeSymlinkSupport(tempFolder)
        val emptyDir = File(tempFolder, "empty").apply { mkdirs() }
        val emptyResult = runListingScript(emptyDir.absolutePath, homePath = emptyDir.absolutePath)
        assertEquals(
            DirectoryListingSuccess(emptyDir.canonicalPath, emptyList()),
            emptyResult
        )

        val rootDir = File(tempFolder, "workspace").apply { mkdirs() }
        File(rootDir, "alpha").mkdir()
        File(rootDir, "My Project").mkdir()
        File(rootDir, "Bob's App").mkdir()
        File(rootDir, "-dash").mkdir()
        File(rootDir, ".git").mkdir()
        File(rootDir, "..double-dot").mkdir()
        File(rootDir, "readme.txt").writeText("ignore file")

        val symlinkTarget = File(tempFolder, "linked-target").apply { mkdirs() }
        Files.createSymbolicLink(
            File(rootDir, "linked-dir").toPath(),
            symlinkTarget.toPath()
        )

        val listed = runListingScript(rootDir.absolutePath, homePath = rootDir.absolutePath)
        assertTrue(listed is DirectoryListingSuccess, "Expected Success but got $listed")
        val success = listed as DirectoryListingSuccess
        assertEquals(rootDir.canonicalPath, success.currentPath)
        assertEquals(
            listOf("-dash", "..double-dot", ".git", "alpha", "Bob's App", "linked-dir", "My Project"),
            success.subdirectories
        )

        val homeResult = runListingScript("", homePath = rootDir.absolutePath)
        assertTrue(homeResult is DirectoryListingSuccess)
        assertEquals(rootDir.canonicalPath, (homeResult as DirectoryListingSuccess).currentPath)

        val tildeResult = runListingScript("~", homePath = rootDir.absolutePath)
        assertTrue(tildeResult is DirectoryListingSuccess)
        assertEquals(rootDir.canonicalPath, (tildeResult as DirectoryListingSuccess).currentPath)

        val missingResult = runListingScript(
            File(rootDir, "does-not-exist").absolutePath,
            homePath = rootDir.absolutePath
        )
        assertTrue(missingResult is DirectoryListingError)
    }

    private fun runListingScript(requestedPath: String, homePath: String): DirectoryListingResult {
        val process = ProcessBuilder("sh", "-c", WorkspaceBrowser.LIST_DIRECTORIES_COMMAND).apply {
            environment()["HOME"] = homePath
            redirectErrorStream(false)
        }.start()

        process.outputStream.use { out ->
            out.write((WorkspaceBrowser.sanitizeRequestedPath(requestedPath) + "\n").toByteArray(Charsets.UTF_8))
            out.flush()
        }

        val stdout = process.inputStream.readBytes().toString(Charsets.UTF_8)
        val exitCode = process.waitFor()
        return WorkspaceBrowser.parseDirectoryListingOutput(stdout, exitCode)
    }
}
