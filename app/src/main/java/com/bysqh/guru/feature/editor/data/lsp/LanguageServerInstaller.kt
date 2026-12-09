package com.bysqh.guru.feature.editor.data.lsp

import com.bysqh.guru.core.util.FileLogger
import com.bysqh.guru.feature.agent.domain.container.ContainerInstaller
import com.bysqh.guru.feature.agent.domain.container.ExecutionBackendRegistry
import com.bysqh.guru.feature.agent.domain.container.ContainerProfile
import com.bysqh.guru.feature.agent.domain.container.ContainerRuntime
import com.bysqh.guru.feature.agent.domain.container.LinuxContainerEngine
import com.bysqh.guru.feature.agent.domain.container.RootfsSource
import com.bysqh.guru.feature.settings.data.repository.ContainerSettingsRepository
import com.bysqh.guru.feature.settings.data.repository.ExecutionMode
import com.bysqh.guru.feature.settings.data.repository.ExecutionModeHolder
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** 语言服务器安装结果；失败时 message 只带退出码与截断输出，供 UI 直接展示。 */
data class LanguageServerInstallResult(
    val success: Boolean,
    val message: String? = null
)

/** 按 `<pluginId>:<localId>` 记录的安装状态；放在单例里，离开页面后仍可查询。 */
data class LanguageServerInstallState(
    val running: Boolean = false,
    val ready: Boolean? = null,
    val message: String? = null
)

/**
 * 在本地容器执行插件声明的语言服务器安装命令。
 *
 * 命令来自清单的 `languageServers[].install`，首项已由清单解析限定为包管理器；这里逐项
 * 加单引号后交给固定 shell，不拼接插件提供的脚本文本。安装目录由包管理器决定，宿主只
 * 补充 LSP 进程与常见工具链使用的 PATH。
 */
@Singleton
class LanguageServerInstaller @Inject constructor(
    private val engine: LinuxContainerEngine,
    private val containerInstaller: ContainerInstaller,
    private val containerSettingsRepository: ContainerSettingsRepository,
    private val executionModeHolder: ExecutionModeHolder
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _states = MutableStateFlow<Map<String, LanguageServerInstallState>>(emptyMap())
    val states: StateFlow<Map<String, LanguageServerInstallState>> = _states.asStateFlow()

    /**
     * 安装命令固定在已经校验过的本地 PRoot profile 中执行，不随前台 SSH 后端改变目标。
     */
    fun start(
        key: String,
        pluginId: String,
        command: List<String>?,
        title: String?,
        containerOperation: (suspend (suspend () -> LanguageServerInstallResult) -> LanguageServerInstallResult)? = null
    ) {
        if (command.isNullOrEmpty()) return
        if (_states.value[key]?.running == true) return
        _states.update { it + (key to LanguageServerInstallState(running = true)) }
        scope.launch {
            val result = try {
                val profile = containerSettingsRepository.resolveRuntimeProfile(useDefault = false)
                val unsupported = localProfileError(profile)
                if (unsupported != null) {
                    LanguageServerInstallResult(false, unsupported)
                } else {
                    FileLogger.i(TAG, "安装语言服务器: plugin=$pluginId title=${title.orEmpty()}")
                    val installAction: suspend () -> LanguageServerInstallResult = {
                        install(command, profile)
                    }
                    containerOperation?.invoke(installAction) ?: installAction()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                FileLogger.w(TAG, "安装 LSP server 失败: ${e.javaClass.simpleName}")
                LanguageServerInstallResult(false, "安装失败")
            }
            _states.update {
                it + (
                    key to LanguageServerInstallState(
                        running = false,
                        ready = result.success,
                        message = result.message
                    )
                )
            }
        }
    }

    /** 编辑器安装路径：在容器内同步执行，调用方等待结果后重试启动。 */
    suspend fun install(
        command: List<String>?,
        profile: ContainerProfile? = null
    ): LanguageServerInstallResult {
        if (command.isNullOrEmpty()) {
            return LanguageServerInstallResult(false, "插件未声明语言服务器安装命令")
        }
        val target = profile ?: containerSettingsRepository.resolveRuntimeProfile(useDefault = false)
        if (executionModeHolder.currentBackend().id != ExecutionBackendRegistry.BUILTIN_LOCAL_PROOT_ID ||
            target.mode != ExecutionMode.LOCAL_PROOT ||
            target.runtime != ContainerRuntime.PROOT ||
            target.rootfsSource is RootfsSource.RemoteSsh
        ) {
            return LanguageServerInstallResult(false, "语言服务器安装只支持本机 PRoot 容器")
        }
        if (!containerInstaller.isInstalledFor(target)) {
            return LanguageServerInstallResult(false, "容器尚未就绪，请先在终端完成初始化")
        }
        FileLogger.i(TAG, "安装语言服务器: ${command.first()} (${command.size} 段)")
        val result = engine.runCommandSyncWithExitForProfile(
            profile = target,
            command = buildCommandLine(command),
            projectPath = null,
            timeoutMs = INSTALL_TIMEOUT_MS
        )
        return if (result.exitCode == 0) {
            LanguageServerInstallResult(true)
        } else {
            LanguageServerInstallResult(false, failureMessage(result.exitCode, result.output))
        }
    }

    private fun buildCommandLine(command: List<String>): String {
        val environment = buildList {
            add("PATH=$INSTALL_PATH")
            if (command.firstOrNull() in NPM_PACKAGE_MANAGERS) {
                add("npm_config_prefix=${shellQuote(NPM_GLOBAL_PREFIX)}")
            }
        }
        return (environment + command.map(::shellQuote)).joinToString(" ")
    }

    private suspend fun localProfileError(target: ContainerProfile): String? {
        if (executionModeHolder.currentBackend().id != ExecutionBackendRegistry.BUILTIN_LOCAL_PROOT_ID) {
            return "语言服务器安装只支持本机 PRoot 容器"
        }
        return if (target.mode != ExecutionMode.LOCAL_PROOT ||
            target.runtime != ContainerRuntime.PROOT ||
            target.rootfsSource is RootfsSource.RemoteSsh
        ) {
            "语言服务器安装只支持本机 PRoot 容器"
        } else {
            null
        }
    }

    private fun failureMessage(exitCode: Int?, output: String): String {
        val tail = output.trim().lines().takeLast(MAX_TAIL_LINES)
            .joinToString("\n")
            .take(MAX_TAIL_CHARS)
        val headline = if (exitCode == null) {
            "安装未正常结束"
        } else {
            "安装失败（退出码 $exitCode）"
        }
        return if (tail.isBlank()) headline else "$headline：\n$tail"
    }

    private fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    private companion object {
        const val TAG = "LspInstaller"
        const val INSTALL_TIMEOUT_MS = 10 * 60_000L
        const val MAX_TAIL_LINES = 12
        const val MAX_TAIL_CHARS = 1_200
        const val NPM_GLOBAL_PREFIX = "/root/.local"
        val NPM_PACKAGE_MANAGERS = setOf("npm", "pnpm", "yarn", "bun")
        const val INSTALL_PATH =
            "/root/go/bin:/root/.local/bin:/root/.cargo/bin:/usr/local/go/bin:" +
                "/root/.guru/bin:/usr/local/bin:/usr/bin:/bin:/usr/sbin:/sbin"
    }
}
