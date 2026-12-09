package com.bysqh.guru.feature.plugin.runtime

import android.content.Context
import com.bysqh.guru.R
import com.bysqh.guru.feature.plugin.domain.PluginManager
import com.bysqh.guru.feature.plugin.data.PluginRecord
import dagger.hilt.android.qualifiers.ApplicationContext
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

/** 依赖准备的界面状态；按插件 ID 隔离。 */
data class PluginDependencyUiState(
    val running: Boolean = false,
    val ready: Boolean? = null,
    val message: String? = null
)

internal fun pluginDependencyStateKey(pluginId: String, record: PluginRecord): String =
    "$pluginId:${record.installRevision ?: record.installedAt}"

/**
 * 插件运行时依赖准备的应用级入口。
 *
 * 安装命令由应用级任务在固定的本地 PRoot profile 中执行，本单例负责串联安装与安装记录更新；
 * 离开插件页或设置页后准备流程继续，状态按插件安装 revision 隔离。
 */
@Singleton
class PluginDependencyCoordinator @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val manager: PluginManager
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _states = MutableStateFlow<Map<String, PluginDependencyUiState>>(emptyMap())
    val states: StateFlow<Map<String, PluginDependencyUiState>> = _states.asStateFlow()

    fun start(pluginId: String) {
        if (pluginId.isBlank()) return
        val record = manager.plugins.value.firstOrNull { it.id == pluginId }?.record ?: return
        val stateKey = pluginDependencyStateKey(pluginId, record)
        if (_states.value[stateKey]?.running == true) return
        val activeKeys = manager.plugins.value.map { pluginDependencyStateKey(it.id, it.record) }.toSet()
        _states.update { states -> states.filterKeys { it in activeKeys } + (stateKey to PluginDependencyUiState(running = true)) }
        scope.launch {
            val state = try {
                when (val result = manager.prepareDependencies(pluginId)) {
                    is PluginDependencyResult.Ready -> PluginDependencyUiState(ready = true)
                    is PluginDependencyResult.MissingRuntime ->
                        PluginDependencyUiState(ready = false, message = result.message)
                    is PluginDependencyResult.Failed -> PluginDependencyUiState(
                        ready = false,
                        message = if (result.code == "STATE_NOT_SAVED") {
                            context.getString(R.string.plugins_dependencies_state_not_saved)
                        } else {
                            result.message
                        }
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                PluginDependencyUiState(
                    ready = false,
                    message = e.message ?: "依赖准备失败"
                )
            }
            _states.update { it + (stateKey to state) }
        }
    }
}
