package com.bysqh.guru.feature.editor.data.lsp

import android.content.Context
import com.bysqh.guru.feature.agent.domain.container.ContainerInstaller
import com.bysqh.guru.feature.agent.domain.container.ContainerProfile
import com.bysqh.guru.feature.agent.domain.container.LinuxContainerEngine
import com.bysqh.guru.feature.editor.domain.lsp.LspServerSpec
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LspLocalRuntimeMaintenanceTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun `maintenance waits for plugin container operation to finish`() = runTest {
        val context = mockk<Context>(relaxed = true)
        every { context.filesDir } returns temp.newFolder("files-operation")
        val runtime = LspLocalRuntime(
            context = context,
            containerInstaller = mockk<ContainerInstaller>(relaxed = true),
            engine = mockk<LinuxContainerEngine>(relaxed = true),
            serverInstaller = mockk(relaxed = true)
        )
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val operation = async {
            runtime.withContainerOperation {
                entered.complete(Unit)
                release.await()
            }
        }
        entered.await()
        var maintenanceEntered = false
        val maintenance = async {
            runtime.withMaintenance { maintenanceEntered = true }
        }
        yield()
        assertFalse(maintenanceEntered)
        release.complete(Unit)
        operation.await()
        maintenance.await()
        assertTrue(maintenanceEntered)
    }

    @Test
    fun `maintenance rejects new starts and advances generation`() = runTest {
        val context = mockk<Context>(relaxed = true)
        every { context.filesDir } returns temp.newFolder("files")
        val runtime = LspLocalRuntime(
            context = context,
            containerInstaller = mockk<ContainerInstaller>(relaxed = true),
            engine = mockk<LinuxContainerEngine>(relaxed = true),
            serverInstaller = mockk(relaxed = true)
        )
        val before = runtime.maintenanceGeneration.value

        runtime.withMaintenance {
            assertTrue(runtime.maintenanceGeneration.value > before)
            val error = runCatching {
                runtime.start(
                    profile = ContainerProfile.BUILTIN_ALPINE,
                    projectPath = temp.newFolder("workspace").absolutePath,
                    spec = LspServerSpec(
                        id = "demo.python:ty",
                        name = "ty",
                        languageId = "python",
                        extensions = setOf("py"),
                        command = listOf("ty", "server")
                    )
                )
            }.exceptionOrNull()
            assertTrue(error is LspRuntimeException)
            assertEquals(LspRuntimeFailure.FAILED, (error as LspRuntimeException).reason)
        }
    }
}
