package com.bysqh.guru.feature.editor.data.lsp

import com.bysqh.guru.feature.agent.domain.container.CommandResult
import com.bysqh.guru.feature.agent.domain.container.ContainerInstaller
import com.bysqh.guru.feature.agent.domain.container.ContainerProfile
import com.bysqh.guru.feature.agent.domain.container.ExecutionBackend
import com.bysqh.guru.feature.agent.domain.container.ExecutionBackendRegistry
import com.bysqh.guru.feature.agent.domain.container.LinuxContainerEngine
import com.bysqh.guru.feature.settings.data.repository.ContainerSettingsRepository
import com.bysqh.guru.feature.settings.data.repository.ExecutionMode
import com.bysqh.guru.feature.settings.data.repository.ExecutionModeHolder
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LanguageServerInstallerTest {

    private fun installer(
        engine: LinuxContainerEngine,
        installed: Boolean = true,
        settings: ContainerSettingsRepository = mockk(relaxed = true),
        modeHolder: ExecutionModeHolder = mockk(relaxed = true)
    ): LanguageServerInstaller {
        val containerInstaller = mockk<ContainerInstaller>(relaxed = true)
        every { containerInstaller.isInstalledFor(any()) } returns installed
        val backend = mockk<ExecutionBackend> {
            every { id } returns ExecutionBackendRegistry.BUILTIN_LOCAL_PROOT_ID
        }
        every { modeHolder.currentBackend() } returns backend
        return LanguageServerInstaller(
            engine = engine,
            containerInstaller = containerInstaller,
            containerSettingsRepository = settings,
            executionModeHolder = modeHolder
        )
    }

    @Test
    fun `quotes every argument and executes in the selected profile`() = runTest {
        val engine = mockk<LinuxContainerEngine>()
        val command = slot<String>()
        val profile = ContainerProfile.BUILTIN_ALPINE
        coEvery {
            engine.runCommandSyncWithExitForProfile(profile, capture(command), null, any())
        } returns CommandResult("", 0)

        val result = installer(engine).install(
            listOf("npm", "install", "-g", "it's"),
            profile
        )

        assertTrue(result.success)
        assertTrue(command.captured.startsWith("PATH=/root/go/bin:"))
        assertTrue(command.captured.contains("'npm' 'install' '-g' 'it'\\''s'"))
        coVerify(exactly = 1) {
            engine.runCommandSyncWithExitForProfile(profile, any(), null, any())
        }
    }

    @Test
    fun `reports exit code and output tail`() = runTest {
        val engine = mockk<LinuxContainerEngine>()
        val profile = ContainerProfile.BUILTIN_ALPINE
        coEvery {
            engine.runCommandSyncWithExitForProfile(profile, any(), null, any())
        } returns CommandResult("line-1\nline-2", 127)

        val result = installer(engine).install(
            listOf("go", "install", "example.com/tool@latest"),
            profile
        )

        assertFalse(result.success)
        assertTrue(result.message.orEmpty().contains("退出码 127"))
        assertTrue(result.message.orEmpty().contains("line-2"))
    }

    @Test
    fun `rejects non local proot profiles without running commands`() = runTest {
        val engine = mockk<LinuxContainerEngine>(relaxed = true)
        val remote = ContainerProfile.BUILTIN_ALPINE.copy(mode = ExecutionMode.REMOTE_SSH)

        val result = installer(engine).install(listOf("npm", "install", "-g", "x"), remote)

        assertFalse(result.success)
        coVerify(exactly = 0) {
            engine.runCommandSyncWithExitForProfile(any(), any(), any(), any())
        }
    }

    @Test
    fun `plugin install is pinned to the resolved local profile and keeps state`() = runTest {
        val engine = mockk<LinuxContainerEngine>()
        val profile = ContainerProfile.BUILTIN_ALPINE
        val settings = mockk<ContainerSettingsRepository>()
        coEvery { settings.resolveRuntimeProfile(false) } returns profile
        coEvery {
            engine.runCommandSyncWithExitForProfile(profile, any(), null, any())
        } returns CommandResult("", 0)

        val installer = installer(engine, settings = settings)
        val operationGateUsed = java.util.concurrent.atomic.AtomicBoolean(false)
        installer.start(
            "demo:server",
            "demo",
            listOf("npm", "install", "-g", "x"),
            "X",
            containerOperation = { action ->
                operationGateUsed.set(true)
                action()
            }
        )

        val state = withContext(Dispatchers.Default) {
            withTimeout(10_000) {
                installer.states.first { it["demo:server"]?.running == false }
            }
        }
        assertTrue(state.getValue("demo:server").ready == true)
        assertTrue(operationGateUsed.get())
        coVerify(exactly = 1) {
            engine.runCommandSyncWithExitForProfile(profile, any(), null, any())
        }
    }

    @Test
    fun `rejects not ready container`() = runTest {
        val engine = mockk<LinuxContainerEngine>(relaxed = true)

        val result = installer(engine, installed = false).install(
            listOf("npm", "install", "-g", "x"),
            ContainerProfile.BUILTIN_ALPINE
        )

        assertFalse(result.success)
        assertTrue(result.message.orEmpty().isNotEmpty())
        coVerify(exactly = 0) {
            engine.runCommandSyncWithExitForProfile(any(), any(), any(), any())
        }
    }
}
