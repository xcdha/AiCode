package com.bysqh.guru.feature.agent.domain.container

import android.content.Context
import com.bysqh.guru.feature.settings.data.repository.ContainerSettingsRepository
import com.bysqh.guru.feature.workspace.domain.PathHomeResolver
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.flowOf
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ContainerRuntimeTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun containerProfile_legacyJsonWithoutRuntime_defaultsToProot() {
        val raw = """
            {
              "id": "custom-1",
              "name": "Debian",
              "rootfsSource": {"type": "com.bysqh.guru.feature.agent.domain.container.RootfsSource.LocalFile", "uri": "file:///tmp/debian.tar.gz"},
              "shellPath": "/bin/bash",
              "isBuiltin": false
            }
        """.trimIndent()

        val decoded = json.decodeFromString(ContainerProfile.serializer(), raw)
        assertEquals(ContainerRuntime.PROOT, decoded.runtime)
    }

    @Test
    fun containerProfile_withTawcrootRuntime_roundTrips() {
        val profile = ContainerProfile(
            id = "custom-tawc",
            name = "Arch",
            rootfsSource = RootfsSource.LocalFile("file:///tmp/arch.tar.gz"),
            shellPath = "/bin/bash",
            isBuiltin = false,
            runtime = ContainerRuntime.TAWCROOT
        )

        val encoded = json.encodeToString(ContainerProfile.serializer(), profile)
        val decoded = json.decodeFromString(ContainerProfile.serializer(), encoded)
        assertEquals(ContainerRuntime.TAWCROOT, decoded.runtime)
    }

    @Test
    fun explicitProfileBuildProotInvocationDoesNotUseCurrentProfile() {
        val activeRootfs = tempFolder.newFolder("active-rootfs")
        val targetRootfs = tempFolder.newFolder("target-rootfs")
        val guruDir = tempFolder.newFolder("guru")
        val nativeDir = tempFolder.newFolder("native")
        val prootBin = File(nativeDir, "libproot.so").apply { writeText("") }
        val loader = File(nativeDir, "libproot-loader.so").apply { writeText("") }
        val loader32 = File(nativeDir, "libproot-loader32.so").apply { writeText("") }
        val context = mockk<Context>(relaxed = true)
        val installer = mockk<ContainerInstaller>(relaxed = true)
        val detector = mockk<ContainerOsDetector>(relaxed = true)
        val settingsRepo = mockk<ContainerSettingsRepository>(relaxed = true)
        val homeResolver = mockk<PathHomeResolver>(relaxed = true)
        val activeProfile = ContainerProfile.BUILTIN_ALPINE
        val targetProfile = activeProfile.copy(id = "local-target")

        every { settingsRepo.activeProfileFlow } returns flowOf(activeProfile)
        every { installer.rootfsDirFor(activeProfile) } returns activeRootfs
        every { installer.rootfsDirFor(targetProfile) } returns targetRootfs
        every { installer.prootTmpDirFor(any()) } answers { File(installer.rootfsDirFor(firstArg()), "tmp") }
        every { installer.guruDir } returns guruDir
        every { installer.prootBin } returns prootBin
        every { installer.prootLoader } returns loader
        every { installer.prootLoader32 } returns loader32
        every { installer.tawcrootBin } returns File(nativeDir, "libtawcroot.so")

        val engine = LinuxContainerEngine(context, installer, detector, settingsRepo, homeResolver)
        val invocation = engine.buildProotInvocation("echo pinned", projectPath = null, profile = targetProfile)

        assertTrue(invocation.argv.contains(targetRootfs.absolutePath))
        assertFalse(invocation.argv.contains(activeRootfs.absolutePath))
    }

    @Test
    fun resolveEffectiveRuntime_withoutTawcrootBinaryOrQ_fallsBackToProot() {
        val rootfs = tempFolder.newFolder("rootfs")
        val guruDir = tempFolder.newFolder("guru")
        val nativeDir = tempFolder.newFolder("native")
        val prootBin = File(nativeDir, "libproot.so").apply { writeText("") }
        val loader = File(nativeDir, "libproot-loader.so").apply { writeText("") }
        val loader32 = File(nativeDir, "libproot-loader32.so").apply { writeText("") }

        val context = mockk<Context>(relaxed = true)
        val installer = mockk<ContainerInstaller>(relaxed = true)
        val detector = mockk<ContainerOsDetector>(relaxed = true)
        val settingsRepo = mockk<ContainerSettingsRepository>(relaxed = true)
        val homeResolver = mockk<PathHomeResolver>(relaxed = true)

        every { settingsRepo.activeProfileFlow } returns flowOf(ContainerProfile.BUILTIN_ALPINE)
        every { installer.rootfsDirFor(any()) } returns rootfs
        every { installer.prootTmpDirFor(any()) } returns File(rootfs, "tmp")
        every { installer.guruDir } returns guruDir
        every { installer.prootBin } returns prootBin
        every { installer.prootLoader } returns loader
        every { installer.prootLoader32 } returns loader32
        every { installer.tawcrootBin } returns File(nativeDir, "libtawcroot.so")

        val engine = LinuxContainerEngine(context, installer, detector, settingsRepo, homeResolver)
        val tawcProfile = ContainerProfile.BUILTIN_ALPINE.copy(runtime = ContainerRuntime.TAWCROOT)

        assertEquals(ContainerRuntime.PROOT, engine.resolveEffectiveRuntime(tawcProfile))

        val invocation = engine.buildProotInvocation("echo ok", projectPath = null)
        assertEquals(prootBin.absolutePath, invocation.executable)
        assertTrue(invocation.argv.contains("--link2symlink"))
        assertTrue(invocation.env.containsKey("PROOT_LOADER"))
        assertFalse(invocation.argv.contains("--"))
    }
}
