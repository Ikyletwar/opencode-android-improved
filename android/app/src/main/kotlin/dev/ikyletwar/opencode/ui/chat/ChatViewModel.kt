package dev.ikyletwar.opencode.ui.chat

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.ikyletwar.opencode.R
import dev.ikyletwar.opencode.api.EngineApi
import dev.ikyletwar.opencode.core.api.ApiResult
import dev.ikyletwar.opencode.core.api.ChatRepository
import dev.ikyletwar.opencode.core.api.ChatState
import dev.ikyletwar.opencode.core.api.dto.SessionInfo
import dev.ikyletwar.opencode.core.engine.EngineState
import dev.ikyletwar.opencode.core.engine.EngineStatus
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import dev.ikyletwar.opencode.core.api.dto.toToolCall
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** What the chat screen renders. */
data class ChatUiState(
    val engineState: EngineState = EngineState.STOPPED,
    val sessionID: String? = null,
    val messages: List<ChatMessage> = emptyList(),
    val busy: Boolean = false,
    val connecting: Boolean = false,
    /** What went wrong, as a value; the screen words it in the app’s language. */
    val failure: ApiResult.Failure? = null,
    /** A message with no failure behind it, e.g. the engine never started. */
    val failureKey: Int? = null,
    /** True while the engine answers requests — `DEGRADED` counts, it keeps its credentials. */
    val workspaceReady: Boolean = false,
    val workspacePath: String? = null,
    val draft: String = "",
    /** Active permission request; the agent is blocked until it is answered. */
    val pendingPermission: dev.ikyletwar.opencode.core.api.dto.PendingPermission? = null,
    /** Selectable agents — the CLI's modes (build, plan, and user-defined ones). */
    val agents: List<dev.ikyletwar.opencode.core.api.dto.AgentInfo> = emptyList(),
    val activeAgent: String? = null,
    val models: List<dev.ikyletwar.opencode.core.api.dto.ModelInfo> = emptyList(),
    val activeModel: dev.ikyletwar.opencode.core.api.dto.ModelRef? = null,
    /** Slash commands offered by the engine and the project's `commands/` folder. */
    val commands: List<dev.ikyletwar.opencode.core.api.dto.CommandInfo> = emptyList(),
    /** Set while the screen shows a subagent's session; back returns to its parent. */
    val parentSessionID: String? = null,
)

/** A single rendered message. */
data class ChatMessage(
    val id: String,
    val role: Role,
    val text: String,
    val streaming: Boolean = false,
    val tools: List<dev.ikyletwar.opencode.core.api.dto.ToolCall> = emptyList(),
    /** Raw identity the engine recorded for this reply; labelled at render time so a
     * catalog that arrives late still produces human names. See [provenanceLabel]. */
    val agent: String? = null,
    val model: dev.ikyletwar.opencode.core.api.dto.ModelRef? = null,
    /** What the turn cost the context window; only assistant messages carry it. */
    val tokens: dev.ikyletwar.opencode.core.api.dto.TokenUsage? = null,
    /** The model's private reasoning, shown in a collapsed block above the answer. */
    val reasoning: String? = null,
    /** True while reasoning still streams, so the block starts open and closes itself. */
    val reasoningStreaming: Boolean = false,
)

/**
 * Drives the chat screen.
 *
 * Owns the [ChatRepository] rather than letting the screen do it, so a rotation
 * does not tear down the event stream and lose in-flight text.
 *
 * A session is created lazily on first send: opening the app should not litter the
 * engine with empty sessions, and the engine only needs a session once there is
 * something to say.
 */
class ChatViewModel(
    private val api: EngineApi,
    private val workspace: () -> String,
) : ViewModel() {

    private val _state = MutableStateFlow(ChatUiState())
    val state: StateFlow<ChatUiState> = _state.asStateFlow()

    private var repository: ChatRepository? = null
    private var collector: Job? = null
    private var attached: dev.ikyletwar.opencode.core.engine.EngineCredentials? = null

    /**
     * The session a subagent was opened from, while one is open.
     *
     * Kept here rather than in the repository because it is a screen concern: the
     * repository only knows which session it follows, not how the user got there.
     */
    private var parentSessionID: String? = null

    /** The attached handle, or null until the engine reports credentials. */
    private var handle: dev.ikyletwar.opencode.api.EngineApi.Handle? = null

    /** Called by the screen whenever engine status changes. */
    fun onEngineStatus(status: EngineStatus) {
        val previous = _state.value.engineState
        _state.value = _state.value.copy(
            engineState = status.state,
            workspaceReady = status.credentials != null,
        )
        if (status.state != previous) {
            when (status.state) {
                EngineState.FAILED, EngineState.STOPPED -> {
                    repository?.close()
                    repository = null
                    handle = null
                    attached = null
                    parentSessionID = null
                    _state.value = _state.value.copy(
                        sessionID = null,
                        parentSessionID = null,
                        busy = false,
                        failureKey = if (status.state == EngineState.FAILED) {
                            R.string.error_engine_not_running
                        } else {
                            null
                        },
                    )
                }
                else -> Unit
            }
        }
        // Attach whenever credentials exist, not only on a state change: the first
        // status carrying credentials can arrive on a recomposition that does not
        // change the state value.
        status.credentials?.let { attachIfNeeded(it) }
    }

    /**
     * Builds the API handle and repository whenever the credentials move.
     *
     * The base URL and the password both change on every engine restart, so a handle
     * is only reusable while the whole credential matches. Credentials come from the
     * engine status rather than from [EngineApi.handle], which is empty until this
     * method runs.
     */
    private fun attachIfNeeded(credentials: dev.ikyletwar.opencode.core.engine.EngineCredentials) {
        if (!isStale(attached, credentials) && repository != null) return

        repository?.close()
        val attachedHandle = api.attach(credentials)
        handle = attachedHandle
        attached = credentials
        // The header names the folder the engine just started in, so this is the moment
        // to record it: earlier than this the value would be a guess.
        _state.value = _state.value.copy(workspacePath = workspace())
        val repo = ChatRepository(attachedHandle.sessions, attachedHandle.stream, viewModelScope)
        repository = repo

        collector?.cancel()
        collector = viewModelScope.launch {
            repo.state.collect { chat ->
                _state.value = _state.value.copy(
                    sessionID = chat.sessionID,
                    messages = chat.toUiMessages(),
                    busy = chat.busy,
                    failure = chat.lastFailure,
                    pendingPermission = chat.pendingPermission,
                    parentSessionID = parentSessionID,
                )
            }
        }
        loadControls()
    }

    /**
     * Fetches the control lists for a freshly attached engine.
     *
     * These describe the engine, not the session, so one fetch per attach is enough —
     * an engine restart is the only thing that changes them, and that rebuilds the
     * handle anyway. Failures are reported but not fatal: chat works without them.
     */
    private fun loadControls() {
        val h = handle ?: return
        viewModelScope.launch {
            h.agents.list().let { r ->
                when (r) {
                    is ApiResult.Success -> _state.value = _state.value.copy(
                        agents = dev.ikyletwar.opencode.core.api.AgentApi.selectable(r.value),
                    )
                    is ApiResult.Failure -> _state.value = _state.value.copy(failure = r)
                }
            }
            h.models.list().let { r ->
                when (r) {
                    is ApiResult.Success -> _state.value = _state.value.copy(models = r.value)
                    is ApiResult.Failure -> _state.value = _state.value.copy(failure = r)
                }
            }
            h.commands.list().let { r ->
                when (r) {
                    is ApiResult.Success -> _state.value = _state.value.copy(commands = r.value)
                    is ApiResult.Failure -> Unit // commands are optional; an empty set is normal
                }
            }
        }
    }

    /** Switches the session's agent (mode). Applies to the next prompt. */
    fun selectAgent(agentID: String) {
        val sessionID = _state.value.sessionID
        val h = handle ?: return
        _state.value = _state.value.copy(activeAgent = agentID)
        // A mode chosen before the first message has no session to bind to yet;
        // createSession picks it up from activeAgent when the session is made.
        if (sessionID == null) return
        viewModelScope.launch {
            when (val result = h.agents.set(sessionID, agentID)) {
                is ApiResult.Failure -> _state.value = _state.value.copy(failure = result)
                is ApiResult.Success -> Unit
            }
        }
    }

    /** Switches the session's model. */
    fun selectModel(model: dev.ikyletwar.opencode.core.api.dto.ModelRef) {
        val sessionID = _state.value.sessionID
        val h = handle ?: return
        _state.value = _state.value.copy(activeModel = model)
        if (sessionID == null) return
        viewModelScope.launch {
            when (val result = h.sessions.setModel(sessionID, model)) {
                is ApiResult.Failure -> _state.value = _state.value.copy(failure = result)
                is ApiResult.Success -> Unit
            }
        }
    }

    fun onDraftChange(text: String) {
        _state.value = _state.value.copy(draft = text)
    }

    /** Sends the draft, creating a session first if there is none. */
    fun send() {
        val text = _state.value.draft.trim()
        // `busy` only flips once the engine reports it over the stream, and the draft is
        // cleared after the reply, so rapid taps would each start their own send. The
        // in-flight flag is set synchronously on the main thread to close that window.
        if (text.isEmpty() || _state.value.busy || sendInFlight) return
        val repo = repository ?: run {
            _state.value = _state.value.copy(failureKey = R.string.error_engine_not_running)
            return
        }

        sendInFlight = true
        viewModelScope.launch {
            try {
                sendNow(repo, text)
            } finally {
                sendInFlight = false
            }
        }
    }

    private var sendInFlight = false

    private suspend fun sendNow(repo: ChatRepository, text: String) {
        val sessionID = _state.value.sessionID ?: createSession(repo) ?: return
        if (repository?.state?.value?.sessionID != sessionID) {
            repo.open(sessionID)
        }
        // A leading slash is a command, not a prompt. The engine runs it and answers
        // 204; the output arrives over the event stream exactly like a normal turn.
        val result = if (text.startsWith("/")) {
            val name = text.substring(1).substringBefore(' ')
            val args = text.substringAfter(' ', "").trim()
            handle?.commands?.run(sessionID, name, args)
                ?: ApiResult.Failure(code = -1, message = "Engine is not running")
        } else {
            repo.send(text)
        }
        when (result) {
            is ApiResult.Failure -> _state.value = _state.value.copy(failure = result)
            is ApiResult.Success -> clearSentDraft(text)
        }
    }

    /**
     * Empties the composer after the engine accepted the prompt.
     *
     * The draft survives the round trip because the user's bubble only appears once the
     * message comes back from the engine — clearing first made a slow send look like the
     * message had been thrown away. Typing during the send wins instead of being erased.
     */
    private fun clearSentDraft(sent: String) {
        if (_state.value.draft.trim() == sent) {
            _state.value = _state.value.copy(draft = "")
        }
    }

    /** Surfaces a control-API failure instead of swallowing it. */
    private fun reportFailure(result: ApiResult<*>) {
        if (result is ApiResult.Failure) {
            _state.value = _state.value.copy(failure = result)
        }
    }

    private suspend fun createSession(repo: ChatRepository): String? {
        val h = handle ?: return null
        _state.value = _state.value.copy(connecting = true, failure = null, failureKey = null)
        val result = h.sessions.create(workspace())
        _state.value = _state.value.copy(connecting = false)
        return when (result) {
            is ApiResult.Success -> {
                repo.open(result.value.id)
                // A mode or model picked before the first message has no session to bind
                // to at the time it is chosen, so it is applied here instead. Failures are
                // reported: a silently rejected selection would look like it worked while
                // the agent ran on the engine default.
                _state.value.activeAgent?.let {
                    reportFailure(h.agents.set(result.value.id, it))
                }
                _state.value.activeModel?.let {
                    reportFailure(h.sessions.setModel(result.value.id, it))
                }
                result.value.id
            }
            is ApiResult.Failure -> {
                _state.value = _state.value.copy(failure = result)
                null
            }
        }
    }

    fun stop() {
        val repo = repository ?: return
        viewModelScope.launch {
            when (val result = repo.interrupt()) {
                is ApiResult.Failure -> _state.value = _state.value.copy(failure = result)
                is ApiResult.Success -> _state.value = _state.value.copy(busy = false)
            }
        }
    }

    /**
     * Answers the pending permission request.
     *
     * The engine blocks the tool call until this is sent, so every decision path
     * (allow once, allow always, reject) must reach it. A failure leaves the
     * prompt visible so the operator can retry rather than losing the request.
     */
    fun replyPermission(decision: String) {
        val repo = repository ?: return
        viewModelScope.launch {
            when (val result = repo.replyPermission(decision)) {
                is ApiResult.Failure -> _state.value = _state.value.copy(failure = result)
                is ApiResult.Success -> Unit
            }
        }
    }

    /** Starts a fresh conversation. */
    fun newSession() {
        repository?.close()
        collector?.cancel()
        parentSessionID = null
        val attached = handle
        if (attached != null) {
            val repo = ChatRepository(attached.sessions, attached.stream, viewModelScope)
            repository = repo
            collector = viewModelScope.launch {
                repo.state.collect { chat ->
                    _state.value = _state.value.copy(
                        sessionID = chat.sessionID,
                        messages = chat.toUiMessages(),
                        busy = chat.busy,
                        failure = chat.lastFailure,
                        pendingPermission = chat.pendingPermission,
                    )
                }
            }
        }
        _state.value = _state.value.copy(
            sessionID = null,
            messages = emptyList(),
            failure = null,
            failureKey = null,
            parentSessionID = null,
        )
    }

    /** Loads an existing session. */
    fun openSession(session: SessionInfo) {
        // The session remembers the model it last spoke with; the chip and its
        // usage ring need it before the operator picks a different one.
        session.model?.let { _state.value = _state.value.copy(activeModel = it) }
        openSession(session.id)
    }

    /** Loads an existing session by id, from the history list. */
    fun openSession(sessionID: String) {
        val repo = repository ?: return
        // Choosing a session from the drawer leaves any subagent view behind.
        parentSessionID = null
        _state.value = _state.value.copy(parentSessionID = null)
        repo.open(sessionID)
        viewModelScope.launch {
            when (val info = handle?.sessions?.get(sessionID)) {
                is ApiResult.Success -> info.value.model
                    ?.takeIf { _state.value.activeModel == null }
                    ?.let { _state.value = _state.value.copy(activeModel = it) }
                else -> Unit
            }
        }
    }

    /**
     * Opens the session a subagent ran in.
     *
     * Its reasoning never reaches the parent transcript: the engine scopes events
     * by session, so the only way to see it is to follow the child session. The
     * current session is remembered so [backToParent] can return to it.
     */
    fun openSubagent(sessionID: String) {
        val repo = repository ?: return
        val current = _state.value.sessionID
        if (current != null && current != sessionID) {
            parentSessionID = current
            _state.value = _state.value.copy(parentSessionID = current)
        }
        repo.open(sessionID)
    }

    /** Returns from a subagent session to the one it was opened from. */
    fun backToParent() {
        val parent = parentSessionID ?: return
        parentSessionID = null
        _state.value = _state.value.copy(parentSessionID = null)
        repository?.open(parent)
    }

    /**
     * Called when the screen appears.
     *
     * If the engine is already running and the user has an open session, reload its
     * history: the process survives a task swipe, so returning to the app should
     * show the conversation that is still there rather than an empty screen.
     */
    fun onResume(lastSessionID: String?) {
        val repo = repository ?: return
        val target = lastSessionID ?: return
        if (_state.value.messages.isNotEmpty()) return
        repo.open(target)
    }

    /** Remembers the session id so a relaunch can restore it. */
    fun currentSessionID(): String? = _state.value.sessionID

    fun dismissError() {
        _state.value = _state.value.copy(failure = null, failureKey = null)
    }

    override fun onCleared() {
        collector?.cancel()
        repository?.close()
        super.onCleared()
    }
}

/**
 * Maps repository state to renderable messages.
 *
 * Completed history and in-flight streaming text are merged here so the screen
 * never has to know that they come from two different sources.
 */
private fun ChatState.toUiMessages(): List<ChatMessage> {
    val result = mutableListOf<ChatMessage>()
    messages.forEach { message ->
        when {
            message.isUser -> result += ChatMessage(
                id = message.id,
                role = Role.USER,
                text = message.text.orEmpty(),
            )
            // A failed run with nothing to show would otherwise be an empty bubble.
            // The model that failed is named too: "which model errored" is the first
            // thing the transcript has to answer after a switch goes wrong.
            message.isAssistant && message.error != null && message.content.isEmpty() ->
                result += ChatMessage(
                    id = message.id,
                    role = Role.ERROR,
                    text = message.error?.message ?: message.error?.type ?: "The agent failed",
                    agent = message.agent,
                    model = message.model,
                )
            message.isAssistant -> result += ChatMessage(
                id = message.id,
                role = Role.ASSISTANT,
                text = message.plainText,
                tools = message.content.mapNotNull { it.toToolCall() },
                agent = message.agent,
                model = message.model,
                tokens = message.tokens,
                // History carries completed reasoning blocks; several parts join as prose.
                reasoning = message.content
                    .mapNotNull { part -> part.text?.takeIf { part.type == "reasoning" && it.isNotBlank() } }
                    .joinToString("\n\n")
                    .ifBlank { null },
            )
            // `idle` markers are engine bookkeeping, not conversation.
        }
    }

    // Append streaming text for messages not yet in history.
    streaming.forEach { (messageID, text) ->
        val existing = result.indexOfFirst { it.id == messageID }
        if (existing >= 0) {
            result[existing] = result[existing].copy(text = text, streaming = true)
        } else {
            result += ChatMessage(id = messageID, role = Role.ASSISTANT, text = text, streaming = true)
        }
    }

    // Live reasoning wins over the history copy: history is written when the run
    // ends, so during a run this is the only place the thinking exists. A message
    // made only of reasoning still needs a bubble to hang off.
    reasoning.forEach { (messageID, text) ->
        val existing = result.indexOfFirst { it.id == messageID }
        if (existing >= 0) {
            val current = result[existing]
            result[existing] = current.copy(
                reasoning = text,
                reasoningStreaming = messageID in reasoningStreaming,
                streaming = current.streaming || messageID in reasoningStreaming,
            )
        } else {
            // A reasoning-only message exists before its text does. Do not force the
            // live flag: once the block ends, its spinner must stop even if no text
            // has started yet.
            val live = messageID in reasoningStreaming
            result += ChatMessage(
                id = messageID,
                role = Role.ASSISTANT,
                text = "",
                streaming = live,
                reasoning = text,
                reasoningStreaming = live,
            )
        }
    }

    // Live tool calls win over history for the same call id; calls for a message
    // that has no text yet still need a message to hang off.
    liveTools.values.groupBy { it.messageID }.forEach { (messageID, live) ->
        var idx = result.indexOfFirst { it.id == messageID }
        if (idx < 0) {
            result += ChatMessage(id = messageID, role = Role.ASSISTANT, text = "", streaming = true)
            idx = result.lastIndex
        }
        val liveCalls = live.map { it.call }
        val liveIds = liveCalls.map { it.id }.toSet()
        result[idx] = result[idx].copy(tools = result[idx].tools.filter { it.id !in liveIds } + liveCalls)
    }
    return result
}
