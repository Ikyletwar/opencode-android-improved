package dev.ikyletwar.opencode.ui.providers

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.ikyletwar.opencode.api.EngineApi
import dev.ikyletwar.opencode.R
import dev.ikyletwar.opencode.core.api.ApiResult
import dev.ikyletwar.opencode.core.api.dto.CredentialEntry
import dev.ikyletwar.opencode.core.api.dto.IntegrationInfo
import dev.ikyletwar.opencode.engine.EngineConfigStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Per-gateway connect state, keyed by [GatewayCatalog.Provider.id]. */
data class GatewayConnectState(
    val busy: Boolean = false,
    val error: String? = null,
    val notice: String? = null,
)

data class ProvidersUiState(
    val integrations: List<IntegrationInfo> = emptyList(),
    /** Providers the app wrote to the engine's config file, not from its catalog. */
    val customProviders: List<EngineConfigStore.CustomProvider> = emptyList(),
    /** Every stored credential; [rowsFor] filters these per provider. */
    val credentials: List<CredentialEntry> = emptyList(),
    val loading: Boolean = false,
    /** Provider currently being saved, so only its row shows progress. */
    val busyFor: String? = null,
    /** What went wrong, as a value; the screen words it in the app’s language. */
    val failure: ApiResult.Failure? = null,
    /** A message with no failure behind it, e.g. a config file that would be shadowed. */
    val failureKey: Int? = null,
    /** The new key saved but the old one could not be removed. */
    val staleKeyRemains: Boolean = false,
    /** Name of the provider most recently connected, for a transient confirmation. */
    val connected: String? = null,
    /** Transient result of deleting a key, which may have disconnected the provider. */
    val notice: String? = null,
    /** Public Kenari catalogue, loaded without a key. Null while loading or on failure. */
    val kenari: KenariCatalog.Catalog? = null,
    val kenariLoading: Boolean = false,
    val kenariError: String? = null,
    val kenariBusy: Boolean = false,
    val kenariNotice: String? = null,
    /** AppVerse and TokenPortal connect state, keyed by provider id. */
    val gateways: Map<String, GatewayConnectState> = emptyMap(),
)

/**
 * Lists the engine's providers and stores credentials.
 *
 * Catalog providers go over `POST /api/credential`, which persists them in the engine's
 * own database. The app never writes `auth.json` for this: that file is legacy and the
 * migration importing it has already run on any existing install.
 *
 * Providers outside the catalog — an OpenAI-compatible endpoint with its own base URL —
 * have no credential endpoint at all, so those are written into the engine's config file
 * and need a restart before the engine sees them.
 */
class ProvidersViewModel(
    private val api: EngineApi,
    private val configStore: EngineConfigStore,
    private val restartEngine: () -> Unit,
) : ViewModel() {

    private val _state = MutableStateFlow(ProvidersUiState())
    val state: StateFlow<ProvidersUiState> = _state.asStateFlow()

    fun refresh() {
        // Read the config first and independently: it is on disk, so it is worth showing
        // even while the engine is down.
        _state.value = _state.value.copy(
            customProviders = runCatching { configStore.customProviders() }.getOrDefault(emptyList()),
        )
        loadKenari()
        val h = api.handle() ?: return
        _state.value = _state.value.copy(loading = true, failure = null, failureKey = null)
        viewModelScope.launch { reload(h) }
    }

    /** Stores [key] for a catalog provider and re-reads so its row updates. */
    fun saveKey(integrationID: String, key: String) {
        if (key.isBlank()) return
        val h = api.handle() ?: return
        _state.value = _state.value.copy(busyFor = integrationID, failure = null, failureKey = null, connected = null, notice = null)
        viewModelScope.launch {
            when (val result = h.credentialStore.createKey(integrationID, key.trim())) {
                is ApiResult.Failure -> _state.value = _state.value.copy(
                    busyFor = null,
                    failure = result,
                )
                is ApiResult.Success -> {
                    val name = providerName(integrationID)
                    reload(h)
                    _state.value = _state.value.copy(busyFor = null, connected = name)
                }
            }
        }
    }

    /**
     * Removes one stored key.
     *
     * A provider can hold several keys with only one active, so deleting a key is not
     * the same as disconnecting a provider — but it becomes that when it was the last
     * one, which is why the count is re-read from the engine instead of decremented.
     */
    fun deleteCredential(integrationID: String, credentialID: String) {
        val h = api.handle() ?: return
        val name = providerName(integrationID)
        _state.value = _state.value.copy(busyFor = credentialID, failure = null, failureKey = null, connected = null, notice = null)
        viewModelScope.launch {
            when (val result = h.credentialStore.remove(credentialID)) {
                is ApiResult.Failure -> _state.value = _state.value.copy(
                    busyFor = null,
                    failure = result,
                )
                is ApiResult.Success -> {
                    reload(h)
                    _state.value = _state.value.copy(
                        busyFor = null,
                        notice = afterDeleteNotice(rowsFor(_state.value.credentials, integrationID).size, name),
                    )
                }
            }
        }
    }

    /**
     * Stores a new key for a provider and drops [credentialID] once the new one exists.
     *
     * The order is the point: creating first means a rejected key leaves the working
     * one in place, while deleting first can end with the provider holding nothing.
     */
    fun replaceCredential(integrationID: String, credentialID: String, key: String) {
        if (key.isBlank()) return
        val h = api.handle() ?: return
        val name = providerName(integrationID)
        _state.value = _state.value.copy(busyFor = credentialID, failure = null, failureKey = null, connected = null, notice = null)
        viewModelScope.launch {
            when (val created = h.credentialStore.createKey(integrationID, key.trim())) {
                is ApiResult.Failure -> _state.value = _state.value.copy(
                    busyFor = null,
                    failure = created,
                )
                is ApiResult.Success -> {
                    // The old key outliving the new one is a warning, not a failure: the new
                    // key did save. Remembered separately so the screen can say both.
                    val stale = (h.credentialStore.remove(credentialID) as? ApiResult.Failure)
                    reload(h)
                    _state.value = _state.value.copy(
                        busyFor = null,
                        connected = name,
                        failure = _state.value.failure,
                        staleKeyRemains = stale != null,
                    )
                }
            }
        }
    }

    /**
     * Writes a custom OpenAI-compatible provider, then restarts the engine.
     *
     * The restart is not optional: providers are resolved at startup, so without it the
     * form appears to succeed while the model never reaches the picker.
     */
    fun saveCustomProvider(name: String, baseURL: String, apiKey: String, modelsText: String) {
        val trimmedName = name.trim()
        val id = EngineConfigStore.slug(trimmedName)
        val models = EngineConfigStore.parseModels(modelsText)
        _state.value = _state.value.copy(busyFor = id, failure = null, failureKey = null, connected = null, notice = null)

        val outcome = runCatching {
            configStore.putOpenAICompatible(id, trimmedName, baseURL.trim(), apiKey.trim(), models)
        }
        val written = outcome.getOrNull()
        if (written == null) {
            _state.value = _state.value.copy(
                busyFor = null,
                failureKey = R.string.providers_config_write_failed,
            )
            return
        }
        _state.value = _state.value.copy(
            busyFor = null,
            connected = trimmedName,
            failureKey = if (written is EngineConfigStore.WriteResult.Shadowed) {
                R.string.providers_config_shadowed
            } else {
                null
            },
        )
        refresh()
        restartEngine()
    }

    private fun loadKenari() {
        if (_state.value.kenariLoading) return
        _state.value = _state.value.copy(kenariLoading = true, kenariError = null)
        viewModelScope.launch {
            KenariCatalog.fetch()
                .onSuccess { _state.value = _state.value.copy(kenari = it, kenariLoading = false) }
                .onFailure {
                    _state.value = _state.value.copy(
                        kenariLoading = false,
                        kenariError = it.message ?: "Could not load the Kenari catalogue",
                    )
                }
        }
    }

    /**
     * Connects Kenari with one `kn-` key. Free and paid models share that key; the
     * switch only decides which default model and which subset of the catalogue the
     * fallback config keeps.
     */
    fun connectKenari(key: String, freeOnly: Boolean) {
        val trimmed = key.trim()
        if (trimmed.isBlank()) return
        val catalog = _state.value.kenari
        val modelId = if (freeOnly) {
            catalog?.freeModels?.firstOrNull { it.reasoning && it.tools }?.id
                ?: catalog?.freeModels?.firstOrNull()?.id
                ?: "glm-4-7-flash:free"
        } else {
            catalog?.defaultModel?.id ?: "deepseek-v4-1-flash"
        }

        _state.value = _state.value.copy(kenariBusy = true, kenariError = null, kenariNotice = null)
        viewModelScope.launch {
            when (val check = KenariCatalog.validate(trimmed, modelId)) {
                is KenariCatalog.SaveResult.InvalidKey ->
                    _state.value = _state.value.copy(kenariBusy = false, kenariError = check.message)
                is KenariCatalog.SaveResult.Failed ->
                    _state.value = _state.value.copy(kenariBusy = false, kenariError = check.message)
                is KenariCatalog.SaveResult.Saved -> {
                    var stored = false
                    val h = api.handle()
                    if (h != null) {
                        stored = h.credentialStore.createKey("kenari", trimmed, "Kenari") is ApiResult.Success
                    }
                    if (!stored) {
                        // Older engines may not list Kenari as an integration yet. The
                        // OpenAI-compatible entry is the same API and always works.
                        val models = (if (freeOnly) catalog?.freeModels else catalog?.models)
                            ?.map { EngineConfigStore.ModelSpec(it.id, it.name) }
                            ?: listOf(EngineConfigStore.ModelSpec(modelId))
                        runCatching {
                            configStore.putOpenAICompatible(
                                id = "kenari",
                                name = "Kenari",
                                baseURL = KenariCatalog.BASE_URL,
                                apiKey = trimmed,
                                models = models,
                            )
                        }.onFailure {
                            _state.value = _state.value.copy(
                                kenariBusy = false,
                                kenariError = it.message ?: "Could not write the Kenari provider",
                            )
                            return@launch
                        }
                    }
                    runCatching { configStore.setDefaultModel("kenari", modelId) }
                    _state.value = _state.value.copy(
                        kenariBusy = false,
                        kenariNotice = "Kenari connected · default $modelId",
                        connected = "Kenari",
                    )
                    refresh()
                    restartEngine()
                }
            }
        }
    }

    private fun updateGateway(id: String, transform: (GatewayConnectState) -> GatewayConnectState) {
        val current = _state.value.gateways[id] ?: GatewayConnectState()
        _state.value = _state.value.copy(gateways = _state.value.gateways + (id to transform(current)))
    }

    /**
     * Loads the provider's catalogue with the key, proves the key with a one-token
     * completion, then writes a normal OpenAI-compatible provider and restarts the
     * engine. AppVerse registers every model the endpoint returns; TokenPortal has
     * already been filtered to the Unlimited whitelist by [GatewayCatalog.parse].
     */
    fun connectGateway(providerID: String, key: String) {
        val provider = GatewayCatalog.providers.firstOrNull { it.id == providerID } ?: return
        val trimmed = key.trim()
        if (trimmed.isBlank()) return
        _state.value = _state.value.copy(failure = null, failureKey = null, connected = null, notice = null)
        updateGateway(providerID) { it.copy(busy = true, error = null, notice = null) }
        viewModelScope.launch {
            when (val result = GatewayCatalog.connect(provider, trimmed)) {
                is GatewayCatalog.ConnectOutcome.Failure ->
                    updateGateway(providerID) { it.copy(busy = false, error = result.message) }
                is GatewayCatalog.ConnectOutcome.Success -> {
                    val write = runCatching {
                        configStore.putOpenAICompatible(
                            id = provider.id,
                            name = provider.name,
                            baseURL = provider.baseURL,
                            apiKey = trimmed,
                            models = result.value.models.map { EngineConfigStore.ModelSpec(it.id, it.name) },
                        )
                    }
                    val written = write.getOrNull()
                    if (written == null) {
                        updateGateway(providerID) {
                            it.copy(
                                busy = false,
                                error = write.exceptionOrNull()?.message
                                    ?: "Could not write the ${provider.name} provider",
                            )
                        }
                        return@launch
                    }
                    runCatching { configStore.setDefaultModel(provider.id, result.value.defaultModelID) }
                    updateGateway(providerID) {
                        it.copy(
                            busy = false,
                            error = null,
                            notice = "${provider.name} connected · ${result.value.models.size} models " +
                                "· default ${result.value.defaultModelID}",
                        )
                    }
                    _state.value = _state.value.copy(
                        connected = provider.name,
                        failureKey = if (written is EngineConfigStore.WriteResult.Shadowed) {
                            R.string.providers_config_shadowed
                        } else {
                            null
                        },
                    )
                    refresh()
                    restartEngine()
                }
            }
        }
    }

    private fun providerName(integrationID: String): String =
        _state.value.integrations.firstOrNull { it.id == integrationID }?.name ?: integrationID

    /**
     * Re-reads both lists. Deleting a key can disconnect a provider, and adding one can
     * reconnect it, so the catalog status and the stored keys only ever make sense
     * together.
     */
    private suspend fun reload(h: EngineApi.Handle) {
        when (val result = h.integrations.list()) {
            is ApiResult.Success -> _state.value = _state.value.copy(
                integrations = result.value.sortedWith(
                    compareBy<IntegrationInfo> { !it.connected }.thenBy { it.name.lowercase() },
                ),
                loading = false,
            )
            is ApiResult.Failure -> _state.value = _state.value.copy(
                loading = false,
                failure = result,
            )
        }
        when (val result = h.credentialStore.list()) {
            is ApiResult.Success -> _state.value = _state.value.copy(credentials = result.value, loading = false)
            // Only reported when it is the first failure, so it does not hide the
            // catalog error that already explains an unreachable engine.
            is ApiResult.Failure -> if (_state.value.failure == null && _state.value.failureKey == null) {
                _state.value = _state.value.copy(loading = false, failure = result)
            }
        }
    }
}
