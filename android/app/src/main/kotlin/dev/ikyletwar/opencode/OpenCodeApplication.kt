package dev.ikyletwar.opencode

import android.app.Application
import android.content.Intent
import android.util.Log
import dev.ikyletwar.opencode.core.engine.EngineBinary
import dev.ikyletwar.opencode.core.engine.EngineEnvironment
import dev.ikyletwar.opencode.core.engine.EngineStartupException
import dev.ikyletwar.opencode.core.engine.EngineStatus
import dev.ikyletwar.opencode.core.engine.ProcessManager
import dev.ikyletwar.opencode.service.EngineService
import dev.ikyletwar.opencode.workspace.WorkspaceStore
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

/**
 * Owns the process supervisor for the app's lifetime.
 *
 * The supervisor lives here rather than in the service so that the UI can read
 * engine state without binding, and so that state survives the service being
 * torn down and recreated. [EngineService] is what keeps the process alive
 * across a task swipe; this class only holds the handle.
 */
class OpenCodeApplication : Application() {
    companion object {
        private const val TAG = "OpenCodeApp"
    }

    /** Null until [onCreate] finishes, or when the engine binary is unavailable. */
    var processManager: ProcessManager? = null
        private set

    /** User-facing reason the engine is unavailable, or null when it resolved. */
    var startupFailure: String? = null
        private set

    lateinit var workspaceStore: WorkspaceStore
        private set

    /**
     * The engine's directory layout. Exposed because the config file the app writes
     * lives inside it, and duplicating those paths here would let the two drift.
     */
    lateinit var engineEnvironment: EngineEnvironment
        private set

    /**
     * HTTP/SSE layer for the running engine.
     *
     * Separate from [processManager] because the credentials change on every engine
     * restart: the port is dynamic and the password is re-printed to stdout, so the
     * API handle is rebuilt each time rather than cached across restarts.
     */
    lateinit var engineApi: dev.ikyletwar.opencode.api.EngineApi
        private set

    /** The engine's global config file, shared by providers, device permissions and instructions. */
    lateinit var engineConfig: dev.ikyletwar.opencode.engine.EngineConfigStore
        private set

    lateinit var deviceActions: dev.ikyletwar.opencode.device.DeviceActions
        private set

    lateinit var deviceBridge: dev.ikyletwar.opencode.device.DeviceBridge
        private set

    /** Android UI automation actions; backed by the optional accessibility service. */
    lateinit var uiActions: dev.ikyletwar.opencode.device.DeviceUiActions
        private set

    /** Code server actions (QuickJS, shell, absolute filesystem, templates). */
    lateinit var codeActions: dev.ikyletwar.opencode.code.CodeActions
        private set

    /** Root server actions; probe-backed, never auto-enabled. */
    lateinit var rootActions: dev.ikyletwar.opencode.root.RootActions
        private set

    /** Free web research (`web_*`): search, read a URL, news. */
    lateinit var webBridge: dev.ikyletwar.opencode.web.WebBridge
        private set

    lateinit var pythonActions: dev.ikyletwar.opencode.python.PythonActions
        private set

    /** Aggregates all host MCP servers; the single source for UI status. */
    lateinit var mcpHost: dev.ikyletwar.opencode.mcp.McpHost
        private set

    /** Application-scoped so the bridge outlives the UI, like the engine itself. */
    private val deviceScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() +
            kotlinx.coroutines.Dispatchers.Main.immediate,
    )

    /**
     * Session the user was last looking at.
     *
     * Held in memory rather than on disk: the engine owns session persistence, and
     * this is only a hint for restoring the screen after the activity is recreated.
     * Writing it to `SharedPreferences` would survive a reboot but point at a
     * session the engine may no longer have.
     */
    var lastSessionID: String? = null

    /** Fallback status published when the binary never resolved. */
    private val unavailableStatus = MutableStateFlow(EngineStatus())

    /**
     * Single source of truth for engine state, read by both the service and the
     * UI. Never null: a broken install reports FAILED with the reason attached
     * instead of forcing every caller to handle absence.
     */
    val engineStatus: StateFlow<EngineStatus>
        get() = processManager?.status ?: unavailableStatus

    override fun onCreate() {
        super.onCreate()

        // A released install cannot be shelled into (`run-as` refuses), so a crash
        // stacktrace would vanish with the process. Leave it on disk instead.
        CrashLog.install(File(filesDir, "crash"))

        val nativeLibraryDir = File(applicationInfo.nativeLibraryDir)
        workspaceStore = WorkspaceStore(this)
        engineApi = dev.ikyletwar.opencode.api.EngineApi { workspaceStore.resolve().absolutePath }

        // The environment reads the workspace through this lambda on every access,
        // so changing the project does not require a new supervisor or a new
        // engine home. The engine's own state must not live inside the project.
        engineEnvironment = EngineEnvironment(filesDir, cacheDir) { workspaceStore.resolve() }
        val environment = engineEnvironment

        engineConfig = dev.ikyletwar.opencode.engine.EngineConfigStore(engineEnvironment.configHome)
        dev.ikyletwar.opencode.code.CodeAudit.configure(filesDir)
        deviceActions = dev.ikyletwar.opencode.device.DeviceActions(this)
        val registry = dev.ikyletwar.opencode.device.DeviceToolRegistry(deviceActions)
        deviceBridge = dev.ikyletwar.opencode.device.DeviceBridge(registry, deviceScope)
        uiActions = dev.ikyletwar.opencode.device.DeviceUiActions()
        codeActions = dev.ikyletwar.opencode.code.CodeActions(
            runtime = dev.ikyletwar.opencode.code.CodeRuntime(
                File(engineEnvironment.root, "tools/bin"), filesDir,
            ),
            workspace = { workspaceStore.resolve() },
        )
        rootActions = dev.ikyletwar.opencode.root.RootActions {
            dev.ikyletwar.opencode.code.CodeRuntime(
                File(engineEnvironment.root, "tools/bin"), filesDir,
            ).probeSu()
        }
        webBridge = dev.ikyletwar.opencode.web.WebBridge(
            dev.ikyletwar.opencode.web.WebToolRegistry(dev.ikyletwar.opencode.web.WebFetch()),
            deviceScope,
        )
        val pythonOutput = dev.ikyletwar.opencode.python.PythonOutput.directory(this)
        pythonActions = dev.ikyletwar.opencode.python.PythonActions(
            runtime = dev.ikyletwar.opencode.python.PythonRuntime(this, pythonOutput),
            defaultOutputDir = pythonOutput,
        )
        mcpHost = dev.ikyletwar.opencode.mcp.McpHost(
            bridges = listOf(
                deviceBridge,
                dev.ikyletwar.opencode.mcp.ClientMcpBridge(
                    dev.ikyletwar.opencode.mcp.McpServers.ANDROID_UI,
                    "Android UI automation",
                    dev.ikyletwar.opencode.device.UiToolRegistry(uiActions),
                    deviceScope,
                ),
                dev.ikyletwar.opencode.mcp.ClientMcpBridge(
                    dev.ikyletwar.opencode.mcp.McpServers.CODE,
                    "Code interpreter",
                    dev.ikyletwar.opencode.code.CodeToolRegistry(codeActions),
                    deviceScope,
                ),
                webBridge,
                dev.ikyletwar.opencode.mcp.ClientMcpBridge(
                    dev.ikyletwar.opencode.mcp.McpServers.PYTHON,
                    "Python interpreter",
                    dev.ikyletwar.opencode.python.PythonToolRegistry(pythonActions),
                    deviceScope,
                ),
                dev.ikyletwar.opencode.mcp.ClientMcpBridge(
                    dev.ikyletwar.opencode.mcp.McpServers.ROOT,
                    "Root passthrough (optional)",
                    dev.ikyletwar.opencode.root.RootToolRegistry(rootActions),
                    deviceScope,
                ),
            ),
            scope = deviceScope,
        )

        // Written before the service starts so the engine reads them on its first
        // launch, not after a restart. Every call merges into the user's config.
        runCatching {
            dev.ikyletwar.opencode.device.DeviceInstructions.install(engineConfig)
            dev.ikyletwar.opencode.web.WebInstructions.install(engineConfig)
            dev.ikyletwar.opencode.python.PythonInstructions.install(engineConfig)
            engineConfig.setPermission(
                "android_*",
                dev.ikyletwar.opencode.device.DeviceSettings.trusted(this),
            )
            engineConfig.setPermission(
                "android_ui_*",
                dev.ikyletwar.opencode.device.DeviceSettings.uiTrusted(this),
            )
            engineConfig.setPermission(
                "code_*",
                dev.ikyletwar.opencode.device.DeviceSettings.codeTrusted(this),
            )
            engineConfig.setPermission(
                "web_*",
                dev.ikyletwar.opencode.web.WebSettings.trusted(this),
            )
            engineConfig.setPermission(
                "python_*",
                dev.ikyletwar.opencode.python.PythonSettings.trusted(this),
            )
        }.onFailure { Log.w(TAG, "could not install device config: ${it.message}") }

        deviceScope.launch {
            engineStatus.collect { status -> syncDeviceBridge(status.credentials) }
        }

        try {
            val binary = EngineBinary.resolve(nativeLibraryDir, filesDir)
            processManager = ProcessManager(binary, environment)
            Log.i(TAG, "engine resolved at ${binary.executable.absolutePath}")
            Log.i(TAG, "workspace: ${environment.workspace.absolutePath}")
        } catch (e: EngineStartupException) {
            // Keep the app usable so a diagnostics screen can explain the problem
            // instead of the process dying on launch.
            startupFailure = e.message
            unavailableStatus.value = EngineStatus(lastError = e.message)
            Log.e(TAG, "engine unavailable: ${e.message}")
        }
    }

    /**
     * Asks the foreground service to bring the engine up.
     *
     * Returns false when the binary is missing, so the caller can show the reason
     * instead of starting a service that can only fail.
     */
    fun startEngine(): Boolean = sendToService(EngineService.ACTION_START)

    /** Asks the foreground service to stop the engine and itself. */
    fun stopEngine(): Boolean = sendToService(EngineService.ACTION_STOP)

    /**
     * Points the engine at a different project directory and restarts it.
     *
     * The engine takes its working directory at process start, so storing the new
     * path is not enough: without the restart the agent keeps editing the previous
     * project, which is the worst kind of bug because nothing looks wrong.
     *
     * The restart goes through the foreground service, so the notification stays
     * up and the process is never left without a supervisor.
     */
    fun switchWorkspace(dir: File): Boolean {
        if (!workspaceStore.isAcceptableWorkspace(dir)) {
            Log.w(TAG, "refusing workspace: ${dir.absolutePath}")
            return false
        }
        val previous = workspaceStore.selectedPath
        if (previous == dir.absolutePath) {
            Log.i(TAG, "workspace already ${dir.absolutePath}")
            return true
        }
        workspaceStore.selectedPath = dir.absolutePath
        Log.i(TAG, "workspace switched to ${dir.absolutePath}, restarting engine")
        sendToService(EngineService.ACTION_RESTART)
        return true
    }

    /**
     * Restarts the engine so it re-reads its own config.
     *
     * Provider entries are resolved at startup, so writing the config file does
     * nothing until the process comes back — the same class of trap as a workspace
     * change that skips its restart.
     */
    fun restartEngine() {
        Log.i(TAG, "restarting engine for config change")
        sendToService(EngineService.ACTION_RESTART)
    }

    /** Turns the device bridge on or off; no engine restart needed, the socket is the capability. */
    fun setDeviceEnabled(enabled: Boolean) {
        dev.ikyletwar.opencode.device.DeviceSettings.setEnabled(this, enabled)
        syncDeviceBridge()
    }

    /** Turns the `android_ui` server on or off without touching the other sockets. */
    fun setUiEnabled(enabled: Boolean) {
        dev.ikyletwar.opencode.device.DeviceSettings.setUiEnabled(this, enabled)
        syncDeviceBridge()
    }

    /** Turns the `code` server on or off without touching the other sockets. */
    fun setCodeEnabled(enabled: Boolean) {
        dev.ikyletwar.opencode.device.DeviceSettings.setCodeEnabled(this, enabled)
        syncDeviceBridge()
    }

    /** Turns the `web` server on or off without touching the other sockets. */
    fun setWebEnabled(enabled: Boolean) {
        dev.ikyletwar.opencode.web.WebSettings.setEnabled(this, enabled)
        syncDeviceBridge()
    }

    /**
     * Grants or revokes a tool prefix permission rule.
     *
     * The engine resolves permissions at plugin load, so a restart is what makes the
     * new rule take effect for the next session. Bridge reconnects by itself. `root_*`
     * is never passed here: root never gets an allow rule.
     */
    private fun setPermission(action: String, trusted: Boolean) {
        runCatching { engineConfig.setPermission(action, trusted) }
            .onFailure { Log.e(TAG, "could not write permission rule for $action", it) }
        restartEngine()
    }

    /** Grants or revokes the blanket `android_*` permission rule. */
    fun setDeviceTrusted(trusted: Boolean) {
        dev.ikyletwar.opencode.device.DeviceSettings.setTrusted(this, trusted)
        setPermission("android_*", trusted)
    }

    fun setUiTrusted(trusted: Boolean) {
        dev.ikyletwar.opencode.device.DeviceSettings.setUiTrusted(this, trusted)
        setPermission("android_ui_*", trusted)
    }

    fun setCodeTrusted(trusted: Boolean) {
        dev.ikyletwar.opencode.device.DeviceSettings.setCodeTrusted(this, trusted)
        setPermission("code_*", trusted)
    }

    /** Grants or revokes the blanket `web_*` permission rule. */
    fun setWebTrusted(trusted: Boolean) {
        dev.ikyletwar.opencode.web.WebSettings.setTrusted(this, trusted)
        setPermission("web_*", trusted)
    }

    private fun enabledServers(): Map<String, Boolean> = mapOf(
        dev.ikyletwar.opencode.mcp.McpServers.ANDROID to
            dev.ikyletwar.opencode.device.DeviceSettings.enabled(this),
        dev.ikyletwar.opencode.mcp.McpServers.ANDROID_UI to
            dev.ikyletwar.opencode.device.DeviceSettings.uiEnabled(this),
        dev.ikyletwar.opencode.mcp.McpServers.CODE to
            dev.ikyletwar.opencode.device.DeviceSettings.codeEnabled(this),
        dev.ikyletwar.opencode.mcp.McpServers.WEB to
            dev.ikyletwar.opencode.web.WebSettings.enabled(this),
        dev.ikyletwar.opencode.mcp.McpServers.PYTHON to
            dev.ikyletwar.opencode.python.PythonSettings.enabled(this),
        // Root is always off in Phase 1 and never auto-allowed.
        dev.ikyletwar.opencode.mcp.McpServers.ROOT to false,
    )

    fun syncDeviceBridge() = syncDeviceBridge(engineStatus.value.credentials)

    private fun syncDeviceBridge(credentials: dev.ikyletwar.opencode.core.engine.EngineCredentials?) {
        mcpHost.update(
            credentials = credentials,
            workspace = workspaceStore.resolve().absolutePath,
            enabled = enabledServers(),
        )
    }

    /** Opens the system folder picker. The result arrives in the activity. */
    fun requestWorkspaceFolder() {
        workspaceFolderRequest.value = System.currentTimeMillis()
    }

    /** Opens the all-files-access settings screen. */
    fun requestAllFilesAccess() {
        allFilesAccessRequest.value = System.currentTimeMillis()
    }

    /**
     * Signals that the UI wants a system dialog.
     *
     * A counter rather than a boolean: repeated taps must re-trigger the flow, and
     * a boolean would need resetting by the observer.
     */
    val workspaceFolderRequest = MutableStateFlow(0L)
    val allFilesAccessRequest = MutableStateFlow(0L)

    /**
     * Delivers a command to [EngineService].
     *
     * `startForegroundService` is used for both actions, not just start: the
     * service must call `startForeground` within five seconds of being started,
     * and going through the same entry point keeps that obligation in one place
     * instead of depending on which action arrived. `minSdk` is 29, so the API
     * needs no version branch.
     */
    private fun sendToService(action: String): Boolean {
        if (processManager == null) {
            Log.w(TAG, "engine command $action ignored: ${startupFailure ?: "supervisor not initialised"}")
            return false
        }
        startForegroundService(Intent(this, EngineService::class.java).setAction(action))
        return true
    }
}
