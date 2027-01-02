package dev.vis.ark.browser

import dev.vis.ark.data.Prefs
import dev.vis.ark.data.Secrets
import dev.vis.ark.t
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.EOFException
import java.io.IOException
import java.io.InputStreamReader
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.URL
import javax.net.ssl.SSLException

/**
 * The AI behind Summarize and Browse for me. Free Kilo or AI Horde by default (no account, no key);
 * or the user's own OpenAI, Gemini, Claude, OpenRouter, NVIDIA or any OpenAI-compatible service, with their
 * key kept encrypted on the phone. Pages are only ever sent when the user asks, and never from private tabs.
 */
object Ai {
    data class Provider(val id: String, val name: String, val defaultModel: String, val needsKey: Boolean, val keyHint: String = "")
    data class ChatMessage(val role: String, val content: String)

    /** The default free service. Pollinations had this place until it shut its free text API; a saved "pollinations" lands here too. */
    const val FREE = "kilo"
    internal const val DEFAULT_KILO_MODEL = "kilo-auto/free"
    internal const val KILO_BASE_URL = "https://api.kilo.ai/api/gateway/chat/completions"
    internal const val KILO_MODELS_URL = "https://api.kilo.ai/api/gateway/models"
    internal const val AI_HORDE_ANON_KEY = "0000000000"
    internal const val AI_HORDE_BASE_URL = "https://oai.aihorde.net/v1/chat/completions"
    internal const val AI_HORDE_MODELS_URL = "https://oai.aihorde.net/v1/models"

    private const val CONNECT_TIMEOUT_MS = 12_000
    private const val STREAM_READ_TIMEOUT_MS = 35_000
    private const val HORDE_READ_TIMEOUT_MS = 60_000
    private const val POST_READ_TIMEOUT_MS = 45_000
    private const val GET_READ_TIMEOUT_MS = 15_000
    private const val HORDE_MODEL_CACHE_MS = 120_000L

    @Volatile
    private var cachedHordeModels: List<String> = emptyList()
    @Volatile
    private var cachedHordeModelsAtMs: Long = 0L
    @Volatile
    private var cachedKiloModels: List<String> = emptyList()
    @Volatile
    private var cachedKiloModelsAtMs: Long = 0L
    private val cachedProviderModels = java.util.concurrent.ConcurrentHashMap<String, Pair<List<String>, Long>>()

    val providers get() = listOf(
        Provider(FREE, "Free (Kilo)".t, DEFAULT_KILO_MODEL, needsKey = false),
        Provider("aihorde", "Free (AI Horde)".t, "", needsKey = false, keyHint = "Optional (blank = anonymous)".t),
        Provider("openai", "OpenAI", "gpt-5-mini", needsKey = true, keyHint = "sk-…"),
        Provider("gemini", "Google Gemini", "gemini-2.5-flash", needsKey = true, keyHint = "AIza…"),
        Provider("anthropic", "Claude (Anthropic)", "claude-opus-5-5", needsKey = true, keyHint = "sk-ant-…"),
        Provider("openrouter", "OpenRouter", "openrouter/auto", needsKey = true, keyHint = "sk-or-…"),
        Provider("nvidia", "NVIDIA", "meta/llama-3.3-70b-instruct", needsKey = true, keyHint = "nvapi-…"),
        Provider("custom", "Other (OpenAI-compatible)".t, "", needsKey = false, keyHint = "Optional".t),
    )

    val provider: Provider get() = providers.firstOrNull { it.id == Prefs.aiProvider } ?: providers[0]
    val model: String get() = saved().model
    val isFree get() = provider.id == FREE || provider.id == "aihorde"

    /** Whether the chosen provider is set up enough to be called. */
    fun ready(): Boolean = when (provider.id) {
        FREE, "aihorde" -> true
        "custom" -> Prefs.aiBaseUrl.trim().startsWith("http") && model.isNotBlank()
        else -> Secrets.has(keyName())
    }

    /** Each provider has its own saved key, so one is never sent to another. */
    fun keyName(id: String = provider.id) = "aiKey.$id"

    /** "gpt-5-mini via OpenAI", for the small print under an answer. */
    fun label(model: String): String = when (provider.id) {
        FREE -> "%s via Kilo".t(model)
        "aihorde" -> "%s via AI Horde".t(model)
        else -> "%s via %s".t(model, provider.name)
    }

    enum class ThinkingMode { Off, Low, Medium, Auto }

    class Reply(
        val text: String,
        val model: String,
        val thinkingText: String = "",
        val finishReason: String = "",
    )

    /** Everything one request needs: the saved choice, or one being tried in Settings before it's saved. */
    class Setup(val id: String, val key: String, val base: String, model: String) {
        val provider = providers.firstOrNull { it.id == id } ?: providers[0]
        val free get() = provider.id == FREE || provider.id == "aihorde"
        val kiloFree get() = provider.id == FREE
        val model = if (id != provider.id && kiloFree) provider.defaultModel else model.trim().ifBlank { provider.defaultModel }
    }

    internal class HttpStatusException(
        val code: Int,
        val retryAfterMs: Long?,
        override val message: String,
    ) : Exception(message)

    private fun saved(modelOverride: String? = null): Setup {
        val chosen = Prefs.modelForProvider(provider.id)
        val effective = if (modelOverride != null) modelOverride.trim() else chosen
        return Setup(provider.id, Secrets.get(keyName()), Prefs.aiBaseUrl, effective)
    }

    /** Builds the prompt language rule from Settings › AI › Reply language (preserving English parser prefixes). */
    fun replyLanguageInstruction(forPage: Boolean): String {
        val pref = if (Prefs.isReady) Prefs.aiReplyLanguage else 0
        if (pref == 1) {
            val langName = dev.vis.ark.Lang.NAMES[dev.vis.ark.Lang.code] ?: "English"
            return if (forPage) {
                "Write the entire response in $langName, even if the page is in another language. Keep exact structural line prefixes (CATEGORY:, TLDR:, FACT:, ##, TOPICS:, QUESTIONS:) in English."
            } else {
                "Write the entire response in $langName, even if the question is in another language. Keep exact structural line prefixes (CATEGORY:, TLDR:, FACT:, ##, TOPICS:, QUESTIONS:) in English."
            }
        }
        return if (forPage) {
            "Write in the exact same language as the webpage."
        } else {
            "Write in the same language as the user's question/query."
        }
    }

    /** Returns cached or freshly fetched free Kilo models (always starting with [DEFAULT_KILO_MODEL]). */
    suspend fun availableKiloModels(force: Boolean = false): List<String> = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val cached = cachedKiloModels
        if (!force && cached.isNotEmpty() && now - cachedKiloModelsAtMs < HORDE_MODEL_CACHE_MS) {
            return@withContext cached
        }
        val setup = Setup(FREE, "", "", DEFAULT_KILO_MODEL)
        val fetched = runCatching { models(setup) }
            .onFailure { if (it is CancellationException) throw it }
            .getOrDefault(emptyList())
        if (fetched.isNotEmpty()) fetched else cached.ifEmpty { listOf(DEFAULT_KILO_MODEL) }
    }

    /** Returns cached or freshly fetched chat models for any provider (Kilo, AI Horde, or user-keyed). */
    suspend fun availableModels(setup: Setup, force: Boolean = false): List<String> = withContext(Dispatchers.IO) {
        if (setup.kiloFree) return@withContext availableKiloModels(force)
        val now = System.currentTimeMillis()
        if (setup.provider.id == "aihorde") {
            val cached = cachedHordeModels
            if (!force && cached.isNotEmpty() && now - cachedHordeModelsAtMs < HORDE_MODEL_CACHE_MS) {
                return@withContext cached
            }
            val fetched = runCatching { models(setup) }.getOrElse { err ->
                if (err is CancellationException) throw err
                if (cached.isNotEmpty()) return@withContext cached
                throw err
            }
            return@withContext fetched.ifEmpty { cached }
        }
        val cacheKey = providerModelCacheKey(setup)
        val cached = cachedProviderModels[cacheKey]
        if (!force && cached != null && cached.first.isNotEmpty() && now - cached.second < HORDE_MODEL_CACHE_MS) {
            return@withContext cached.first
        }
        val fetched = runCatching { models(setup) }.getOrElse { err ->
            if (err is CancellationException) throw err
            if (cached != null && cached.first.isNotEmpty()) return@withContext cached.first
            throw err
        }
        fetched.ifEmpty { cached?.first.orEmpty() }
    }

    private fun providerModelCacheKey(setup: Setup): String =
        "${setup.provider.id}|${setup.base.trim()}|${setup.key.hashCode()}"

    internal fun isAutoFallbackEnabled(): Boolean =
        runCatching { if (Prefs.isReady) Prefs.aiAutoFallback else false }.getOrDefault(false)

    /**
     * Determines a safe fallback setup when a user-selected model fails before emitting any text.
     * Strictly disabled unless [enabled] (Settings › AI provider › Auto fallback to another model) is ON.
     * Never falls back on auth errors (401/403). Free auto-routed providers (Kilo, AI Horde) fall
     * back to Auto on other failures; OpenRouter skips 429 rate-limit fallback; direct paid
     * providers fall back to their default model only on HTTP 404 (missing/removed model).
     */
    internal fun fallbackSetupFor(
        s: Setup,
        error: Throwable,
        enabled: Boolean = isAutoFallbackEnabled(),
    ): Setup? {
        if (!enabled) return null
        val httpCode = (error as? HttpStatusException)?.code
        if (httpCode == 401 || httpCode == 403) return null
        return when {
            s.kiloFree && s.model != DEFAULT_KILO_MODEL ->
                Setup(FREE, "", "", DEFAULT_KILO_MODEL)
            s.provider.id == "aihorde" && s.model.isNotBlank() ->
                Setup("aihorde", s.key, "", "")
            s.provider.id == "openrouter" &&
                httpCode != 429 &&
                s.provider.defaultModel.isNotBlank() &&
                s.model != s.provider.defaultModel ->
                Setup("openrouter", s.key, s.base, s.provider.defaultModel)
            s.provider.defaultModel.isNotBlank() &&
                s.model != s.provider.defaultModel &&
                httpCode == 404 ->
                Setup(s.provider.id, s.key, s.base, s.provider.defaultModel)
            else -> null
        }
    }

    private fun applyAnthropicFallback(body: JSONObject, headers: MutableMap<String, String>) {
        if (isAutoFallbackEnabled()) {
            body.put("fallbacks", "default")
            headers["anthropic-beta"] = "server-side-fallback-2026-07-01"
        }
    }

    /**
     * One request: a system prompt, one user message, the model's text back. Call off the main thread.
     * Uses SSE streaming under the hood (with automatic retries on 503/5xx/429/timeouts and a
     * non-streaming fallback for quirky servers) so long or thinking responses don't hit silent read timeouts.
     */
    suspend fun chat(
        system: String,
        user: String,
        maxTokens: Int = 1800,
        thinking: ThinkingMode = ThinkingMode.Auto,
        jsonObject: Boolean = false,
        modelOverride: String? = null,
    ): Reply = chatStream(system, user, maxTokens, thinking = thinking, jsonObject = jsonObject, modelOverride = modelOverride, onDelta = {})

    internal val supportsAgentVision: Boolean
        get() = provider.id in setOf("openai", "gemini", "openrouter", "anthropic") && ready()

    internal enum class AgentProgress { CONNECTING, REASONING, RECEIVING, RETRYING }

    /** Agent turns require complete JSON. Use text alone if the provider cannot handle the image. */
    internal suspend fun chatWithVisionFallback(
        system: String,
        user: String,
        jpegBase64: String? = null,
        maxTokens: Int = 1800,
        thinking: ThinkingMode = ThinkingMode.Auto,
        jsonObject: Boolean = false,
        onProgress: (AgentProgress) -> Unit,
    ): Reply = withContext(Dispatchers.IO) {
        if (!ready()) error("Set up your AI provider in Settings › AI".t)
        val s = saved()
        if (s.provider.id == "nvidia") {
            return@withContext agentStream(s, system, trimPromptToBudget(system, user, false), maxTokens, jsonObject, onProgress)
        }
        val effectiveThinking = if (s.free) ThinkingMode.Off else thinking
        // The planner consumes only complete objects and owns the one regeneration attempt.
        // Avoid cascading stream, reasoning and non-stream retries for each invalid action.
        suspend fun textPlan(setup: Setup): Reply = executeWithRetry(maxRetries = 1, providerName = setup.provider.name) {
            try {
                send(setup, system, trimPromptToBudget(system, user, setup.free), maxTokens,
                    exact = false, thinking = effectiveThinking, jsonObject = jsonObject)
            } catch (_: org.json.JSONException) {
                // Some proxies return an invalid envelope with HTTP 200. Let the planner recover.
                Reply("", setup.model)
            }
        }
        if (jpegBase64.isNullOrBlank() || !supportsAgentVision) {
            return@withContext textPlan(s)
        }
        val trimmed = trimPromptToBudget(system, user, free = false)
        try {
            val reply = executeWithRetry(maxRetries = 1, providerName = s.provider.name) {
                if (s.provider.id == "anthropic") {
                    val parts = JSONArray()
                        .put(
                            JSONObject()
                                .put("type", "image")
                                .put("source", JSONObject().put("type", "base64").put("media_type", "image/jpeg").put("data", jpegBase64)),
                        )
                        .put(JSONObject().put("type", "text").put("text", trimmed))
                    executeAnthropicUserContent(s, system, parts, maxTokens, exact = false)
                } else {
                    val parts = JSONArray()
                        .put(JSONObject().put("type", "text").put("text", trimmed))
                        .put(
                            JSONObject()
                                .put("type", "image_url")
                                .put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$jpegBase64")),
                        )
                    val messagesJson = JSONArray()
                        .put(JSONObject().put("role", "system").put("content", system))
                        .put(JSONObject().put("role", "user").put("content", parts))
                    executeOpenAiMessages(s, messagesJson, maxTokens, exact = false, thinking = effectiveThinking, jsonObject = jsonObject)
                }
            }
            if (reply.text.isNotBlank()) return@withContext reply
        } catch (ce: CancellationException) {
            throw ce
        } catch (error: HttpStatusException) {
            if (error.code !in setOf(400, 413, 415, 422)) throw error
        }
        textPlan(s)
    }

    /**
     * Single-turn streaming request with non-streaming fallback and thinking-model recovery.
     * Emits reasoning deltas via [onReasoningDelta] and answer tokens live via [onDelta].
     */
    suspend fun chatStream(
        system: String,
        user: String,
        maxTokens: Int = 2400,
        thinking: ThinkingMode = ThinkingMode.Auto,
        jsonObject: Boolean = false,
        modelOverride: String? = null,
        onReasoningDelta: (String) -> Unit = {},
        onDelta: (String) -> Unit,
    ): Reply = withContext(Dispatchers.IO) {
        if (!ready()) error("Set up your AI provider in Settings › AI".t)
        val s = saved(modelOverride)
        val msg = trimPromptToBudget(system, user, s.free)
        val messages = listOf(ChatMessage("user", msg))

        var emittedAnyOuter = false
        val outerOnDelta: (String) -> Unit = { delta ->
            if (delta.isNotEmpty()) {
                emittedAnyOuter = true
                onDelta(delta)
            }
        }

        suspend fun runStreamingAttempt(
            setup: Setup,
            attemptMaxTokens: Int,
            attemptThinking: ThinkingMode,
            trackDelta: (String) -> Unit,
        ): Reply {
            return if (setup.provider.id == "anthropic") {
                streamAnthropic(setup, system, messages, attemptMaxTokens, trackDelta)
            } else {
                streamOpenAiStyle(setup, system, messages, attemptMaxTokens, attemptThinking, onReasoningDelta, trackDelta, jsonObject = jsonObject)
            }
        }

        suspend fun trySetup(setup: Setup): Reply {
            var emittedAny = false
            val trackingOnDelta: (String) -> Unit = { delta ->
                if (delta.isNotEmpty()) {
                    emittedAny = true
                    outerOnDelta(delta)
                }
            }
            var firstStreamed: Reply? = null
            try {
                firstStreamed = executeWithRetry(maxRetries = 2, providerName = setup.provider.name, canRetry = { !emittedAny }) {
                    runStreamingAttempt(setup, maxTokens, thinking, trackingOnDelta)
                }
                if (firstStreamed.text.isNotBlank()) return firstStreamed
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: HttpStatusException) {
                if (emittedAny || (e.code != 400 && e.code != 422)) throw e
            } catch (e: Throwable) {
                if (emittedAny || isRetryableException(e) || e.cause is SocketTimeoutException) throw e
            }

            // If a thinking model consumed the entire token budget in reasoning or ended with blank content,
            // retry once cleanly with ThinkingMode.Off and a boosted token ceiling before failing.
            val shouldRetryThinkingOff = !emittedAny && (
                thinking != ThinkingMode.Off ||
                    maxTokens < 3_600 ||
                    firstStreamed?.finishReason == "length" ||
                    firstStreamed?.thinkingText?.isNotBlank() == true
                )
            if (shouldRetryThinkingOff) {
                val boostedTokens = maxOf(maxTokens * 2, 3_600)
                val recovered = runCatching {
                    executeWithRetry(maxRetries = 1, providerName = setup.provider.name, canRetry = { !emittedAny }) {
                        runStreamingAttempt(setup, boostedTokens, ThinkingMode.Off, trackingOnDelta)
                    }
                }.onFailure { if (it is CancellationException) throw it }.getOrNull()
                if (recovered != null && recovered.text.isNotBlank()) return recovered
                if (emittedAny) return Reply("", setup.model)
            }

            if (emittedAny) return Reply("", setup.model)
            val fallbackTokens = maxOf(maxTokens, 3_200)
            val fallback = executeWithRetry(maxRetries = 1, providerName = setup.provider.name) {
                send(setup, system, msg, fallbackTokens, exact = false, thinking = ThinkingMode.Off, jsonObject = jsonObject)
            }
            if (fallback.text.isNotBlank()) outerOnDelta(fallback.text)
            return fallback
        }

        return@withContext try {
            trySetup(s)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Throwable) {
            val fallback = if (!emittedAnyOuter) fallbackSetupFor(s, e) else null
            if (fallback != null) {
                trySetup(fallback)
            } else {
                throw e
            }
        }
    }

    /**
     * Multi-turn streaming chat. Emits incremental reasoning via [onReasoningDelta] and text deltas via [onDelta],
     * returning the complete [Reply]. Automatically retries transient 503/5xx/429/timeout failures, recovers when
     * reasoning consumes the token budget, and falls back to non-streaming if SSE is empty.
     */
    suspend fun streamChat(
        system: String,
        messages: List<ChatMessage>,
        maxTokens: Int = 2400,
        thinking: ThinkingMode = ThinkingMode.Auto,
        modelOverride: String? = null,
        onReasoningDelta: (String) -> Unit = {},
        onDelta: (String) -> Unit,
    ): Reply = withContext(Dispatchers.IO) {
        if (!ready()) error("Set up your AI provider in Settings › AI".t)
        val s = saved(modelOverride)
        val trimmed = fitToBudget(system, messages, if (s.free) FREE_PROMPT_CHARS else promptChars)
        var emittedAny = false
        val trackingOnDelta: (String) -> Unit = { delta ->
            if (delta.isNotEmpty()) {
                emittedAny = true
                onDelta(delta)
            }
        }
        suspend fun runFor(setup: Setup): Reply {
            val streamed = executeWithRetry(maxRetries = 2, providerName = setup.provider.name, canRetry = { !emittedAny }) {
                if (setup.provider.id == "anthropic") streamAnthropic(setup, system, trimmed, maxTokens, trackingOnDelta)
                else streamOpenAiStyle(setup, system, trimmed, maxTokens, thinking, onReasoningDelta, trackingOnDelta)
            }
            if (streamed.text.isNotBlank() || emittedAny) return streamed

            if (thinking != ThinkingMode.Off || streamed.finishReason == "length" || streamed.thinkingText.isNotBlank()) {
                val boosted = maxOf(maxTokens * 2, 4_000)
                val retried = runCatching {
                    executeWithRetry(maxRetries = 1, providerName = setup.provider.name, canRetry = { !emittedAny }) {
                        if (setup.provider.id == "anthropic") streamAnthropic(setup, system, trimmed, boosted, trackingOnDelta)
                        else streamOpenAiStyle(setup, system, trimmed, boosted, ThinkingMode.Off, onReasoningDelta, trackingOnDelta)
                    }
                }.onFailure { if (it is CancellationException) throw it }.getOrNull()
                if (retried != null && (retried.text.isNotBlank() || emittedAny)) return retried
            }

            val lastUser = trimmed.lastOrNull { it.role == "user" }?.content.orEmpty()
            if (lastUser.isBlank()) return streamed
            val fallback = executeWithRetry(maxRetries = 1, providerName = setup.provider.name) {
                send(setup, system, lastUser, maxOf(maxTokens, 3_600), exact = false, thinking = ThinkingMode.Off)
            }
            if (fallback.text.isNotBlank()) trackingOnDelta(fallback.text)
            return fallback
        }

        try {
            runFor(s)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Throwable) {
            val fallback = if (!emittedAny) fallbackSetupFor(s, e) else null
            if (fallback != null) {
                runFor(fallback)
            } else {
                throw e
            }
        }
    }

    private fun trimPromptToBudget(system: String, user: String, free: Boolean): String =
        if (free && system.length + user.length > FREE_PROMPT_CHARS) {
            user.take((FREE_PROMPT_CHARS - system.length).coerceAtLeast(1_000))
        } else if (!free && system.length + user.length > promptChars) {
            user.take((promptChars - system.length).coerceAtLeast(4_000))
        } else {
            user
        }

    internal fun isRetryableHttpCode(code: Int): Boolean =
        code == 429 || code == 500 || code == 502 || code == 503 || code == 504 || code == 520 || code == 522 || code == 524

    internal fun isRetryableException(t: Throwable): Boolean = when (t) {
        is HttpStatusException -> isRetryableHttpCode(t.code)
        is SocketTimeoutException, is ConnectException, is EOFException, is SocketException, is SSLException -> true
        is IOException -> {
            val msg = t.message.orEmpty().lowercase()
            msg.contains("timeout") || msg.contains("reset") || msg.contains("broken pipe") || msg.contains("unexpected end")
        }
        else -> false
    }

    internal fun parseRetryAfterMs(header: String?): Long? {
        val secs = header?.trim()?.toLongOrNull() ?: return null
        if (secs <= 0L) return null
        return (secs * 1_000L).coerceIn(500L, 10_000L)
    }

    internal fun retryDelayMs(attempt: Int, retryAfterMs: Long? = null): Long {
        if (retryAfterMs != null) return retryAfterMs.coerceIn(500L, 10_000L)
        return when (attempt) {
            0 -> 1_200L
            1 -> 2_800L
            else -> 5_000L
        }
    }

    internal suspend fun <T> executeWithRetry(
        maxRetries: Int,
        providerName: String = provider.name,
        canRetry: () -> Boolean = { true },
        sleep: suspend (Long) -> Unit = { delay(it) },
        block: suspend () -> T,
    ): T {
        var attempt = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            try {
                return block()
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Throwable) {
                if (attempt >= maxRetries || !canRetry() || !isRetryableException(e)) {
                    throw wrapFriendlyError(e, providerName)
                }
                val retryAfter = (e as? HttpStatusException)?.retryAfterMs
                sleep(retryDelayMs(attempt, retryAfter))
                attempt++
            }
        }
    }

    private fun wrapFriendlyError(e: Throwable, providerName: String): Throwable = when (e) {
        is SocketTimeoutException -> IOException(
            "%s took too long to respond. Try again or pick a faster model in Settings › AI.".t(providerName),
            e,
        )
        else -> e
    }

    private fun fitToBudget(system: String, messages: List<ChatMessage>, maxChars: Int): List<ChatMessage> {
        val budget = (maxChars - system.length - 400).coerceAtLeast(1_500)
        var used = 0
        val kept = ArrayList<ChatMessage>(messages.size)
        for (i in messages.lastIndex downTo 0) {
            val m = messages[i]
            val len = m.content.length + 24
            if (kept.isEmpty() && len > budget) {
                kept += m.copy(content = m.content.take(budget))
                break
            }
            if (used + len > budget) break
            kept += m
            used += len
        }
        return kept.asReversed()
    }

    private suspend fun send(
        s: Setup,
        system: String,
        user: String,
        maxTokens: Int,
        exact: Boolean,
        thinking: ThinkingMode = ThinkingMode.Auto,
        jsonObject: Boolean = false,
        allowFallback: Boolean = true,
    ): Reply =
        if (s.provider.id == "anthropic") anthropic(s, system, user, maxTokens, exact, allowFallback = allowFallback)
        else openAiStyle(s, system, user, maxTokens, exact, thinking, jsonObject = jsonObject)

    class Check(val ok: Boolean, val message: String)

    // Exercise the production action format with a synthetic prompt only. Never run the answer.
    internal suspend fun checkAgentResponse(setup: Setup): Boolean {
        val plan = AgentPlanner.plan { retry ->
            agentStream(setup, "Reply with only the requested JSON object.",
                """Return exactly {"action":"wait"}""", 512, jsonObject = !retry) {}
        }
        return plan?.steps?.singleOrNull()?.action == AgentPolicy.ActionType.WAIT
    }

    /**
     * Tries a setup with one tiny request (a few tokens), so a wrong key, address or model shows up in Settings
     * rather than the first time Summarize is used.
     */
    suspend fun check(s: Setup): Check = withContext(Dispatchers.IO) {
        if (s.provider.id == "custom" && !s.base.trim().startsWith("http")) return@withContext Check(false, "Enter the server's address, starting with https://".t)
        if (s.provider.needsKey && s.key.isBlank()) return@withContext Check(false, "Enter your API key".t)
        if (s.provider.id == "custom" && s.model.isBlank()) return@withContext Check(false, "Enter a model name".t)
        try {
            if (s.provider.id == "nvidia") {
                return@withContext if (checkAgentResponse(s)) Check(true, "NVIDIA returned a valid browser action.")
                else Check(false, "NVIDIA connected but returned no usable action. Try another model.")
            }
            val r = executeWithRetry(maxRetries = 1, providerName = s.provider.name) {
                send(s, "Reply with the single word OK.", "OK?", 32, exact = true, allowFallback = false)
            }
            Check(true, "Connected · %s answered".t(r.model.ifBlank { s.model.ifBlank { "Auto".t } }))
        } catch (e: CancellationException) {
            throw e
        } catch (_: AgentPlanner.DeadlineExceeded) {
            Check(false, "NVIDIA did not finish in 35s. Try a faster model.")
        } catch (e: HttpStatusException) {
            Check(false, when (e.code) {
                401, 403 -> "Check your API key and model access."
                429 -> "Rate limit reached. Wait and try again."
                else -> "HTTP " + e.code + ". Check your model and provider settings."
            })
        } catch (e: IOException) {
            if (e.cause is SocketTimeoutException) {
                Check(false, e.message ?: "%s took too long to respond. Try again or pick another model.".t(s.provider.name))
            } else {
                Check(false, "Couldn't reach %s: %s".t(s.provider.name, e.message ?: e.javaClass.simpleName))
            }
        } catch (e: Exception) {
            Check(false, e.message ?: "%s didn't answer".t(s.provider.name))
        }
    }

    /** Words in the ids of models that can't chat (embeddings, speech, images, video). */
    private val NOT_CHAT = listOf("embed", "tts", "whisper", "transcribe", "dall-e", "gpt-image", "-image", "imagen", "veo", "sora", "audio", "realtime", "moderation", "davinci", "babbage", "aqa", "flux", "kontext", "wan", "seedance")

    internal fun modelsUrl(s: Setup): String? = when (s.provider.id) {
        FREE -> KILO_MODELS_URL
        "aihorde" -> AI_HORDE_MODELS_URL
        "openai" -> "https://api.openai.com/v1/models"
        "gemini" -> "https://generativelanguage.googleapis.com/v1beta/openai/models"
        "anthropic" -> "https://api.anthropic.com/v1/models?limit=1000"
        "openrouter" -> "https://openrouter.ai/api/v1/models"
        "nvidia" -> "https://integrate.api.nvidia.com/v1/models"
        "custom" -> s.base.trim().trimEnd('/').removeSuffix("/chat/completions") + "/models"
        else -> null
    }

    private fun isZeroPrice(value: Any?): Boolean = when (value) {
        is Number -> value.toDouble() == 0.0
        is String -> value.trim().toDoubleOrNull()?.let { it == 0.0 } == true
        else -> false
    }

    /** Filters Kilo's model catalog down to chat-capable free models, keeping [DEFAULT_KILO_MODEL] first. */
    internal fun parseKiloFreeModelIds(raw: String): List<String> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return listOf(DEFAULT_KILO_MODEL)
        val items: List<*> = when {
            trimmed.startsWith("[") -> MiniJson.parseArray(trimmed)
            trimmed.startsWith("{") -> MiniJson.parseObject(trimmed)?.get("data") as? List<*>
            else -> null
        } ?: return listOf(DEFAULT_KILO_MODEL)
        val out = LinkedHashSet<String>()
        out += DEFAULT_KILO_MODEL
        val extras = ArrayList<String>()
        for (item in items) {
            val obj = item as? Map<*, *> ?: continue
            val modalities = obj["output_modalities"] as? List<*>
            if (!modalities.isNullOrEmpty()) {
                val hasText = modalities.any { (it as? String).equals("text", ignoreCase = true) }
                if (!hasText) continue
            }
            val id = ((obj["id"] as? String)?.trim().orEmpty())
                .ifBlank { (obj["name"] as? String)?.trim().orEmpty() }
                .trim()
            if (id.isBlank() || NOT_CHAT.any { id.contains(it, ignoreCase = true) }) continue
            val pricing = obj["pricing"] as? Map<*, *>
            val freeByPricing = pricing != null && isZeroPrice(pricing["prompt"]) && isZeroPrice(pricing["completion"])
            val freeById = id.equals(DEFAULT_KILO_MODEL, ignoreCase = true) ||
                id.contains(":free", ignoreCase = true) ||
                id.endsWith("/free", ignoreCase = true)
            if (freeById || freeByPricing) {
                if (!id.equals(DEFAULT_KILO_MODEL, ignoreCase = true)) extras += id
            }
        }
        extras.distinct().sorted().forEach { out += it }
        return out.toList()
    }

    /** Parses model IDs from both OpenAI `{"data":[{"id":"..."}]}` objects and flat JSON arrays. */
    internal fun parseModelIds(raw: String): List<String> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return emptyList()
        val items: List<*> = when {
            trimmed.startsWith("[") -> MiniJson.parseArray(trimmed)
            trimmed.startsWith("{") -> MiniJson.parseObject(trimmed)?.get("data") as? List<*>
            else -> null
        } ?: return emptyList()
        val out = ArrayList<String>(items.size)
        for (item in items) {
            val obj = item as? Map<*, *> ?: continue
            // Skip explicitly non-text models when a provider includes output_modalities metadata.
            val modalities = obj["output_modalities"] as? List<*>
            if (!modalities.isNullOrEmpty()) {
                val hasText = modalities.any { (it as? String).equals("text", ignoreCase = true) }
                if (!hasText) continue
            }
            val id = ((obj["id"] as? String)?.trim().orEmpty())
                .ifBlank { (obj["name"] as? String)?.trim().orEmpty() }
                .removePrefix("models/")
                .trim()
            if (id.isNotBlank() && NOT_CHAT.none { id.contains(it, ignoreCase = true) }) {
                out += id
            }
        }
        return out.distinct().sorted()
    }

    /** The models a provider offers, for picking one from a list (including free Kilo and AI Horde). */
    suspend fun models(s: Setup): List<String> = withContext(Dispatchers.IO) {
        val url = modelsUrl(s) ?: return@withContext emptyList()
        val headers = modelHeaders(s)
        val raw = executeWithRetry(maxRetries = 1, providerName = s.provider.name) {
            requestRaw(s, url, null, headers)
        }
        val list = if (s.kiloFree) parseKiloFreeModelIds(raw) else parseModelIds(raw)
        if (s.provider.id == "aihorde" && list.isNotEmpty()) {
            cachedHordeModels = list
            cachedHordeModelsAtMs = System.currentTimeMillis()
        } else if (s.kiloFree && list.isNotEmpty()) {
            cachedKiloModels = list
            cachedKiloModelsAtMs = System.currentTimeMillis()
        } else if (list.isNotEmpty()) {
            cachedProviderModels[providerModelCacheKey(s)] = list to System.currentTimeMillis()
        }
        list
    }

    private fun modelHeaders(s: Setup): Map<String, String> = when {
        s.provider.id == "anthropic" -> mapOf("x-api-key" to s.key, "anthropic-version" to ANTHROPIC_VERSION)
        s.provider.id == "aihorde" -> mapOf("Authorization" to "Bearer ${s.key.ifBlank { AI_HORDE_ANON_KEY }}")
        s.key.isNotBlank() -> mapOf("Authorization" to "Bearer ${s.key}")
        else -> emptyMap()
    }

    private val HORDE_GENERAL_FAMILIES = listOf("llama-3", "llama3", "mistral", "qwen", "gemma", "phi-", "deepseek", "mixtral", "hermes", "command-r")
    private val HORDE_ROLEPLAY_HINTS = listOf("rp", "roleplay", "mythomax", "fimbulvetr", "noromaid", "stheno", "lyra", "magnum", "cydonia", "lumimaid", "wayfarer", "erotica", "nsfw", "uncensored", "story")

    /**
     * Ranks live AI Horde models so Auto mode prefers fast general-purpose instruct models
     * (Llama / Mistral / Qwen / Gemma) over roleplay fine-tunes, while still falling back to
     * any online worker if needed.
     */
    internal fun rankHordeAutoModels(models: List<String>, limit: Int = 5): List<String> {
        if (models.isEmpty()) return emptyList()
        fun score(id: String): Int {
            val lower = id.lowercase()
            val isRp = HORDE_ROLEPLAY_HINTS.any { lower.contains(it) }
            val isGeneral = HORDE_GENERAL_FAMILIES.any { lower.contains(it) }
            val isInstruct = lower.contains("instruct") || lower.contains("chat")
            return when {
                isGeneral && isInstruct && !isRp -> 0
                isGeneral && !isRp -> 1
                !isRp -> 2
                else -> 3
            }
        }
        return models.distinct().sortedWith(compareBy<String>({ score(it) }, { it.lowercase() })).take(limit)
    }

    private suspend fun resolveHordeAutoModels(s: Setup): List<String> {
        val now = System.currentTimeMillis()
        val cached = cachedHordeModels
        if (cached.isNotEmpty() && now - cachedHordeModelsAtMs < HORDE_MODEL_CACHE_MS) {
            return rankHordeAutoModels(cached)
        }
        val fresh = runCatching { models(s) }
            .onFailure { if (it is CancellationException) throw it }
            .getOrDefault(emptyList())
        return rankHordeAutoModels(fresh)
    }

    /**
     * How much text one request may carry, system prompt included. Free services get less so small/shared
     * models answer quickly and stay inside worker context limits; user-keyed providers get generous room.
     */
    const val FREE_PROMPT_CHARS = 13_500
    val promptChars: Int get() = if (isFree) FREE_PROMPT_CHARS else 96_000

    private const val ANTHROPIC_VERSION = "2026-10-21"

    internal fun base(s: Setup): String = when (s.provider.id) {
        FREE -> KILO_BASE_URL
        "aihorde" -> AI_HORDE_BASE_URL
        "openai" -> "https://api.openai.com/v1/chat/completions"
        "gemini" -> "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions"
        "openrouter" -> "https://openrouter.ai/api/v1/chat/completions"
        "nvidia" -> "https://integrate.api.nvidia.com/v1/chat/completions"
        else -> s.base.trim().trimEnd('/').let { if (it.endsWith("/chat/completions")) it else "$it/chat/completions" }
    }

    internal fun openAiHeaders(s: Setup): Map<String, String> = buildMap {
        when {
            s.kiloFree -> Unit
            s.provider.id == "aihorde" -> put("Authorization", "Bearer ${s.key.ifBlank { AI_HORDE_ANON_KEY }}")
            s.key.isNotBlank() -> put("Authorization", "Bearer ${s.key}")
        }
        if (s.provider.id == "openrouter") {
            put("HTTP-Referer", "https://github.com/jmm1112/Ark-Search")
            put("X-Title", "Ark")
        }
    }

    internal fun resolveTokenBudget(providerId: String, maxTokens: Int, exact: Boolean): Int = when {
        exact -> maxTokens
        providerId == "aihorde" -> maxTokens.coerceIn(512, 1_800)
        else -> maxTokens.coerceIn(512, 14_000)
    }

    internal fun isLikelyThinkingModel(model: String): Boolean {
        val m = model.lowercase()
        return m.contains("nemotron") ||
            m.contains("qwen") ||
            m.contains("deepseek") ||
            m.contains("qwq") ||
            m.contains("thinking") ||
            m.contains("reasoner") ||
            Regex("""(?:^|[/-])r1(?:$|[/-])""").containsMatchIn(m)
    }

    internal fun isOpenAiReasoningModel(model: String): Boolean {
        val m = model.lowercase()
        return m.contains("gpt-5") || Regex("""^(?:openai/)?o\d""").containsMatchIn(m)
    }

    internal fun hasThinkingHints(body: JSONObject): Boolean =
        body.has("reasoning_effort") || body.has("reasoning") || body.has("chat_template_kwargs") || body.has("response_format")

    internal suspend fun buildOpenAiBody(
        s: Setup,
        messagesJson: JSONArray,
        maxTokens: Int,
        exact: Boolean,
        stream: Boolean,
        thinking: ThinkingMode = ThinkingMode.Auto,
        includeThinkingHints: Boolean = true,
        jsonObject: Boolean = false,
    ): JSONObject {
        val body = JSONObject().put("messages", messagesJson)
        if (s.provider.id == "aihorde" && s.model.isBlank()) {
            val autoModels = resolveHordeAutoModels(s)
            if (autoModels.isEmpty()) error("No online AI Horde models found right now. Try Find models or try again shortly.".t)
            body.put("model", autoModels.first())
            body.put("models", JSONArray(autoModels))
        } else {
            body.put("model", s.model)
        }
        if (stream) body.put("stream", true)
        val tokens = resolveTokenBudget(s.provider.id, maxTokens, exact)
        when {
            s.provider.id == "openai" -> body.put("max_completion_tokens", tokens)
            else -> body.put("max_tokens", tokens)
        }
        if (!exact && includeThinkingHints && !s.free) {
            applyThinkingHints(body, s, thinking)
        }
        if (!exact && jsonObject && includeThinkingHints && s.provider.id != "aihorde") {
            body.put("response_format", JSONObject().put("type", "json_object"))
        }
        return body
    }

    private fun applyThinkingHints(body: JSONObject, s: Setup, thinking: ThinkingMode) {
        when (s.provider.id) {
            "openai" -> if (isOpenAiReasoningModel(s.model)) {
                val effort = when (thinking) {
                    ThinkingMode.Off -> if (s.model.contains("gpt-5", ignoreCase = true)) "minimal" else "low"
                    ThinkingMode.Low -> "low"
                    ThinkingMode.Medium, ThinkingMode.Auto -> "medium"
                }
                body.put("reasoning_effort", effort)
            }
            "gemini" -> if (
                s.model.contains("2.5", ignoreCase = true) ||
                s.model.contains("gemini-3", ignoreCase = true) ||
                s.model.contains("thinking", ignoreCase = true)
            ) {
                val effort = when (thinking) {
                    ThinkingMode.Off -> if (s.model.contains("pro", ignoreCase = true)) "low" else "none"
                    ThinkingMode.Low -> "low"
                    ThinkingMode.Medium, ThinkingMode.Auto -> "medium"
                }
                body.put("reasoning_effort", effort)
            }
            "openrouter" -> when (thinking) {
                ThinkingMode.Off -> body.put("reasoning", JSONObject().put("effort", "none").put("exclude", true))
                ThinkingMode.Low -> body.put("reasoning", JSONObject().put("effort", "low"))
                ThinkingMode.Medium -> body.put("reasoning", JSONObject().put("effort", "medium"))
                ThinkingMode.Auto -> Unit
            }
            "nvidia", "custom" -> if (s.model.contains("kimi", ignoreCase = true) && thinking == ThinkingMode.Off) {
                body.put("chat_template_kwargs", JSONObject().put("thinking", false))
            } else if (isLikelyThinkingModel(s.model)) {
                val enable = thinking != ThinkingMode.Off
                body.put("chat_template_kwargs", JSONObject().put("enable_thinking", enable))
            }
        }
    }

    private fun extractPartsText(arr: JSONArray, acceptTypes: Set<String>): String = buildString {
        for (i in 0 until arr.length()) {
            when (val part = arr.opt(i)) {
                is String -> append(part)
                is JSONObject -> {
                    val type = part.optText("type")
                    if (type in acceptTypes) {
                        append(
                            part.optText("text")
                                .ifEmpty { part.optText("summary") }
                                .ifEmpty { part.optText("content") },
                        )
                    }
                }
                else -> Unit
            }
        }
    }

    internal fun extractChoiceReasoningText(choiceOrMsg: JSONObject?): String {
        if (choiceOrMsg == null) return ""
        for (key in listOf("reasoning_content", "reasoning")) {
            when (val raw = choiceOrMsg.opt(key)) {
                is String -> if (raw.isNotEmpty()) return raw
                is JSONArray -> {
                    val joined = extractPartsText(raw, setOf("", "text", "reasoning", "thinking"))
                    if (joined.isNotEmpty()) return joined
                }
            }
        }
        val details = choiceOrMsg.opt("reasoning_details")
        if (details is JSONArray) {
            val joined = extractPartsText(details, setOf("", "text", "reasoning", "thinking", "reasoning.text", "reasoning.summary"))
            if (joined.isNotEmpty()) return joined
        }
        val content = choiceOrMsg.opt("content")
        if (content is JSONArray) {
            val joined = extractPartsText(content, setOf("reasoning", "thinking"))
            if (joined.isNotEmpty()) return joined
        }
        return ""
    }

    internal fun extractChoiceMessageText(choiceOrMsg: JSONObject?): String {
        if (choiceOrMsg == null) return ""
        val raw = choiceOrMsg.opt("content")
        val text = when (raw) {
            is String -> raw
            is JSONArray -> extractPartsText(raw, setOf("", "text", "output_text"))
            else -> ""
        }
        if (text.isNotEmpty()) return text
        return choiceOrMsg.optText("text")
    }

    internal fun extractChoiceMessageText(choiceOrMsg: Map<*, *>?): String {
        if (choiceOrMsg == null) return ""
        val raw = choiceOrMsg["content"]
        val text = when (raw) {
            is String -> raw
            is List<*> -> buildString {
                for (part in raw) {
                    when (part) {
                        is String -> append(part)
                        is Map<*, *> -> {
                            val type = (part["type"] as? String).orEmpty()
                            if (type.isBlank() || type == "text" || type == "output_text") {
                                append((part["text"] as? String).orEmpty())
                            }
                        }
                        else -> Unit
                    }
                }
            }
            else -> ""
        }
        if (text.isNotEmpty()) return text
        return (choiceOrMsg["text"] as? String).orEmpty()
    }

    internal suspend fun <T> executeWithThinkingHintFallback(
        hasHints: Boolean,
        canRetryWithoutHints: () -> Boolean = { true },
        block: suspend (includeThinkingHints: Boolean) -> T,
    ): T = try {
        block(true)
    } catch (ce: CancellationException) {
        throw ce
    } catch (e: HttpStatusException) {
        if (hasHints && (e.code == 400 || e.code == 422) && canRetryWithoutHints()) {
            block(false)
        } else {
            throw e
        }
    }

    /** NVIDIA uses different template switches for Kimi and Nemotron. Request direct actions
     * even on reflection turns, and keep that switch when JSON mode is rejected. */
    internal suspend fun agentStream(
        s: Setup, system: String, user: String, maxTokens: Int,
        jsonObject: Boolean = true, onProgress: (AgentProgress) -> Unit,
    ): Reply {
        val messages = JSONArray()
            .put(JSONObject().put("role", "system").put("content", system))
            .put(JSONObject().put("role", "user").put("content", user))
        val body = buildOpenAiBody(s, messages, maxTokens, exact = false, stream = true,
            thinking = ThinkingMode.Off, jsonObject = jsonObject)
        val headers = openAiHeaders(s) + ("Accept" to "text/event-stream")
        suspend fun sendAction() = readResponse(s, base(s), body, headers) { reader, checkActive ->
            parseOpenAiSseStream(reader, s.model, strict = true, checkActive = checkActive,
                onReasoningDelta = { onProgress(AgentProgress.REASONING) },
                onDelta = { onProgress(AgentProgress.RECEIVING) })
        }
        return executeWithThinkingHintFallback(hasHints = body.has("chat_template_kwargs")) { includeTemplate ->
            if (!includeTemplate) {
                onProgress(AgentProgress.RETRYING)
                body.remove("chat_template_kwargs")
            }
            executeWithThinkingHintFallback(hasHints = body.has("response_format")) { includeFormat ->
                if (!includeFormat) {
                    onProgress(AgentProgress.RETRYING)
                    body.remove("response_format")
                }
                sendAction()
            }
        }
    }

    internal fun parseOpenAiSseStream(
        reader: BufferedReader,
        defaultModel: String,
        strict: Boolean = false,
        checkActive: () -> Unit = {},
        onReasoningDelta: (String) -> Unit = {},
        onDelta: (String) -> Unit = {},
    ): Reply {
        val sb = StringBuilder()
        val reasoningSb = StringBuilder()
        var usedModel = defaultModel
        var finishReason = ""
        val rawFallback = StringBuilder()
        var sawSse = false
        var done = false
        while (true) {
            checkActive()
            val line = reader.readLine() ?: break
            if (line.isBlank()) continue
            if (line.startsWith("data:")) {
                sawSse = true
                val payload = line.removePrefix("data:").trim()
                if (payload == "[DONE]") {
                    done = true
                    break
                }
                val obj = runCatching { JSONObject(payload) }.getOrNull()
                if (strict && (obj == null || obj.has("error"))) return Reply("", usedModel)
                if (obj == null) continue
                obj.optText("model").takeIf { it.isNotBlank() }?.let { usedModel = it }
                val choice = obj.optJSONArray("choices")?.optJSONObject(0) ?: continue
                choice.optText("finish_reason").takeIf { it.isNotBlank() }?.let { finishReason = it }
                val deltaObj = choice.optJSONObject("delta") ?: choice.optJSONObject("message")
                val rDelta = extractChoiceReasoningText(deltaObj)
                if (rDelta.isNotEmpty()) {
                    if (!strict) reasoningSb.append(rDelta)
                    onReasoningDelta(rDelta)
                }
                val delta = extractChoiceMessageText(deltaObj)
                if (delta.isNotEmpty()) {
                    sb.append(delta)
                    onDelta(delta)
                }
            } else if (!sawSse) {
                rawFallback.append(line)
            }
        }
        if (strict && sawSse && !done && finishReason.isEmpty()) return Reply("", usedModel)
        if (!sawSse && rawFallback.isNotEmpty()) {
            val json = runCatching { JSONObject(rawFallback.toString()) }.getOrNull()
            if (json != null) {
                val choice = json.optJSONArray("choices")?.optJSONObject(0)
                val msg = choice?.optJSONObject("message")
                val rMsg = extractChoiceReasoningText(msg)
                if (rMsg.isNotEmpty()) {
                    if (!strict) reasoningSb.append(rMsg)
                    onReasoningDelta(rMsg)
                }
                val text = extractChoiceMessageText(msg)
                choice?.optText("finish_reason")?.takeIf { it.isNotBlank() }?.let { finishReason = it }
                usedModel = json.optText("model").ifBlank { defaultModel }
                if (text.isNotEmpty()) {
                    sb.append(text)
                    onDelta(text)
                }
            }
        }
        return Reply(sb.toString(), usedModel, reasoningSb.toString(), finishReason)
    }

    private suspend fun openAiStyle(
        s: Setup,
        system: String,
        user: String,
        maxTokens: Int,
        exact: Boolean,
        thinking: ThinkingMode = ThinkingMode.Auto,
        jsonObject: Boolean = false,
    ): Reply {
        val messagesJson = JSONArray()
            .put(JSONObject().put("role", "system").put("content", system))
            .put(JSONObject().put("role", "user").put("content", user))
        return executeOpenAiMessages(s, messagesJson, maxTokens, exact, thinking, jsonObject = jsonObject)
    }

    private suspend fun executeOpenAiMessages(
        s: Setup,
        messagesJson: JSONArray,
        maxTokens: Int,
        exact: Boolean,
        thinking: ThinkingMode = ThinkingMode.Auto,
        jsonObject: Boolean = false,
    ): Reply {
        val firstBody = buildOpenAiBody(s, messagesJson, maxTokens, exact, stream = false, thinking = thinking, includeThinkingHints = true, jsonObject = jsonObject)
        val json = executeWithThinkingHintFallback(hasHints = hasThinkingHints(firstBody)) { includeHints ->
            val reqBody = if (includeHints) {
                firstBody
            } else {
                buildOpenAiBody(s, messagesJson, maxTokens, exact, stream = false, thinking = thinking, includeThinkingHints = false, jsonObject = jsonObject)
            }
            request(s, base(s), reqBody, openAiHeaders(s))
        }
        val choice = json.optJSONArray("choices")?.optJSONObject(0)
        val msg = choice?.optJSONObject("message")
        return Reply(
            text = extractChoiceMessageText(msg),
            model = json.optText("model").ifBlank { s.model },
            thinkingText = extractChoiceReasoningText(msg),
            finishReason = choice.optText("finish_reason"),
        )
    }

    private suspend fun streamOpenAiStyle(
        s: Setup,
        system: String,
        messages: List<ChatMessage>,
        maxTokens: Int,
        thinking: ThinkingMode = ThinkingMode.Auto,
        onReasoningDelta: (String) -> Unit = {},
        onDelta: (String) -> Unit,
        jsonObject: Boolean = false,
    ): Reply {
        val arr = JSONArray().put(JSONObject().put("role", "system").put("content", system))
        messages.forEach { arr.put(JSONObject().put("role", it.role).put("content", it.content)) }
        val firstBody = buildOpenAiBody(s, arr, maxTokens, exact = false, stream = true, thinking = thinking, includeThinkingHints = true, jsonObject = jsonObject)
        val headers = openAiHeaders(s) + ("Accept" to "text/event-stream")
        var emittedContent = false
        return executeWithThinkingHintFallback(
            hasHints = hasThinkingHints(firstBody),
            canRetryWithoutHints = { !emittedContent },
        ) { includeHints ->
            val body = if (includeHints) {
                firstBody
            } else {
                buildOpenAiBody(s, arr, maxTokens, exact = false, stream = true, thinking = thinking, includeThinkingHints = false, jsonObject = jsonObject)
            }
            streamRequest(s, base(s), body, headers) { reader, contentType ->
                if (contentType.contains("application/json", ignoreCase = true)) {
                    val raw = reader.readText()
                    val json = JSONObject(raw)
                    val choice = json.optJSONArray("choices")?.optJSONObject(0)
                    val msgObj = choice?.optJSONObject("message")
                    val rMsg = extractChoiceReasoningText(msgObj)
                    if (rMsg.isNotEmpty()) onReasoningDelta(rMsg)
                    val msg = extractChoiceMessageText(msgObj)
                    val usedModel = json.optText("model").ifBlank { s.model }
                    val finishReason = choice.optText("finish_reason")
                    if (msg.isNotEmpty()) {
                        emittedContent = true
                        onDelta(msg)
                    }
                    return@streamRequest Reply(msg, usedModel, rMsg, finishReason)
                }
                val context = currentCoroutineContext()
                parseOpenAiSseStream(reader, s.model, checkActive = { context.ensureActive() }, onReasoningDelta = onReasoningDelta) { delta ->
                    emittedContent = true
                    onDelta(delta)
                }
            }
        }
    }

    private suspend fun anthropic(
        s: Setup,
        system: String,
        user: String,
        maxTokens: Int,
        exact: Boolean,
        allowFallback: Boolean = true,
    ): Reply = executeAnthropicUserContent(s, system, user, maxTokens, exact, allowFallback = allowFallback)

    private suspend fun executeAnthropicUserContent(
        s: Setup,
        system: String,
        userContent: Any,
        maxTokens: Int,
        exact: Boolean,
        allowFallback: Boolean = true,
    ): Reply {
        val body = JSONObject()
            .put("model", s.model)
            .put("max_tokens", resolveTokenBudget("anthropic", maxTokens, exact))
            .put("system", system)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", userContent)))
        val headers = mutableMapOf(
            "x-api-key" to s.key,
            "anthropic-version" to ANTHROPIC_VERSION,
        )
        if (allowFallback) applyAnthropicFallback(body, headers)
        val json = request(s, "https://api.anthropic.com/v1/messages", body, headers)
        val stopReason = json.optText("stop_reason")
        if (stopReason == "refusal") error("The AI declined to answer this one".t)
        val content = json.optJSONArray("content") ?: JSONArray()
        val text = (0 until content.length()).map { content.getJSONObject(it) }
            .filter { it.optText("type") == "text" }.joinToString("") { it.optText("text") }
        val normalizedFinish = if (stopReason == "max_tokens") "length" else stopReason
        return Reply(text, json.optText("model").ifBlank { s.model }, finishReason = normalizedFinish)
    }

    private suspend fun streamAnthropic(
        s: Setup,
        system: String,
        messages: List<ChatMessage>,
        maxTokens: Int,
        onDelta: (String) -> Unit,
    ): Reply {
        val arr = JSONArray()
        messages.forEach { arr.put(JSONObject().put("role", it.role).put("content", it.content)) }
        val body = JSONObject()
            .put("model", s.model)
            .put("max_tokens", resolveTokenBudget("anthropic", maxTokens, exact = false))
            .put("system", system)
            .put("messages", arr)
            .put("stream", true)
        val headers = mutableMapOf(
            "x-api-key" to s.key,
            "anthropic-version" to ANTHROPIC_VERSION,
            "Accept" to "text/event-stream",
        )
        applyAnthropicFallback(body, headers)
        return streamRequest(s, "https://api.anthropic.com/v1/messages", body, headers) { reader, contentType ->
            val sb = StringBuilder()
            var usedModel = s.model
            var stopReason = ""
            if (contentType.contains("application/json", ignoreCase = true)) {
                val json = JSONObject(reader.readText())
                stopReason = json.optText("stop_reason")
                if (stopReason == "refusal") error("The AI declined to answer this one".t)
                val content = json.optJSONArray("content") ?: JSONArray()
                val text = (0 until content.length()).map { content.getJSONObject(it) }
                    .filter { it.optText("type") == "text" }.joinToString("") { it.optText("text") }
                usedModel = json.optText("model").ifBlank { s.model }
                if (text.isNotEmpty()) { sb.append(text); onDelta(text) }
                val normalized = if (stopReason == "max_tokens") "length" else stopReason
                return@streamRequest Reply(sb.toString(), usedModel, finishReason = normalized)
            }
            while (true) {
                currentCoroutineContext().ensureActive()
                val line = reader.readLine() ?: break
                if (!line.startsWith("data:")) continue
                val payload = line.removePrefix("data:").trim()
                val obj = runCatching { JSONObject(payload) }.getOrNull() ?: continue
                when (obj.optText("type")) {
                    "message_start" -> obj.optJSONObject("message").optText("model").takeIf { it.isNotBlank() }?.let { usedModel = it }
                    "content_block_delta" -> {
                        val d = obj.optJSONObject("delta")
                        if (d.optText("type") == "text_delta") {
                            val t = d.optText("text")
                            if (t.isNotEmpty()) { sb.append(t); onDelta(t) }
                        }
                    }
                    "message_delta" -> {
                        val sr = obj.optJSONObject("delta").optText("stop_reason")
                        if (sr.isNotBlank()) stopReason = sr
                        if (sr == "refusal") {
                            error("The AI declined to answer this one".t)
                        }
                    }
                    "error" -> {
                        val msg = obj.optJSONObject("error").optText("message")
                        error(msg.ifBlank { "AI streaming error".t })
                    }
                }
            }
            val normalized = if (stopReason == "max_tokens") "length" else stopReason
            Reply(sb.toString(), usedModel, finishReason = normalized)
        }
    }

    private suspend fun streamRequest(
        s: Setup,
        url: String,
        body: JSONObject,
        headers: Map<String, String>,
        consume: suspend (BufferedReader, String) -> Reply,
    ): Reply {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = if (s.provider.id == "aihorde") HORDE_READ_TIMEOUT_MS else STREAM_READ_TIMEOUT_MS
            setRequestProperty("User-Agent", "Ark/${dev.vis.ark.BuildConfig.VERSION_NAME}")
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
        }
        val handle = currentCoroutineContext().job.invokeOnCompletion { cause ->
            if (cause is CancellationException) runCatching { conn.disconnect() }
        }
        try {
            conn.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = conn.responseCode
            checkHttpError(s, conn, code)
            val contentType = conn.contentType.orEmpty()
            return BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { reader ->
                consume(reader, contentType)
            }
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            throw e
        } finally {
            handle.dispose()
            runCatching { conn.disconnect() }
        }
    }

    /** The reason in an error answer: {"error": {"message": …}} for most services, {"error": "…", "message": "…"} for Kilo. */
    internal fun errorDetail(body: String): String? = runCatching {
        val o = JSONObject(body)
        val nested = o.optJSONObject("error")
        if (nested != null) nested.optText("message").ifBlank { o.optText("message") }
        else o.optText("message").ifBlank { o.optText("error") }
    }.getOrNull()?.takeIf { it.isNotBlank() }

    private fun checkHttpError(s: Setup, conn: HttpURLConnection, code: Int) {
        val retryAfterMs = parseRetryAfterMs(conn.getHeaderField("Retry-After"))
        if (code == 429 || (s.free && code == 503)) {
            val msg = if (s.free) "The free AI service is busy. Try again in a few seconds".t else "Rate limited by %s. Try again shortly".t(s.provider.name)
            throw HttpStatusException(code, retryAfterMs, msg)
        }
        if (!s.free && (code == 401 || code == 403)) {
            throw HttpStatusException(code, null, "%s didn't accept your API key".t(s.provider.name))
        }
        if (code !in 200..299) {
            val detail = runCatching { conn.errorStream?.bufferedReader()?.use { it.readText() } }.getOrNull()?.let(::errorDetail)
            val msg = if (code == 502 || code == 503 || code == 504 || code == 522 || code == 524) {
                "%s is temporarily busy (HTTP %s). Try again in a moment.".t(s.provider.name, code)
            } else {
                "AI service error (HTTP %s)".t(code)
            } + (detail?.let { ": ${it.take(120)}" } ?: "")
            throw HttpStatusException(code, retryAfterMs, msg)
        }
    }

    /** POSTs [body] as JSON, or GETs when it's null; returns the raw response string. */
    private suspend fun requestRaw(s: Setup, url: String, body: JSONObject?, headers: Map<String, String>): String =
        readResponse(s, url, body, headers) { reader, _ -> reader.readText() }

    // A blocking socket may ignore coroutine cancellation. Only the I/O worker owns the
    // reader. Cancellation releases the caller immediately and closes the socket off Main.
    private suspend fun <T> readResponse(
        s: Setup, url: String, body: JSONObject?, headers: Map<String, String>,
        consume: (BufferedReader, () -> Unit) -> T,
    ): T = suspendCancellableCoroutine { continuation ->
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            if (body != null) { requestMethod = "POST"; doOutput = true; setRequestProperty("Content-Type", "application/json") }
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = if (body != null) POST_READ_TIMEOUT_MS else GET_READ_TIMEOUT_MS
            setRequestProperty("User-Agent", "Ark/${dev.vis.ark.BuildConfig.VERSION_NAME}")
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
        }
        continuation.invokeOnCancellation {
            Dispatchers.IO.dispatch(continuation.context, Runnable { runCatching { conn.disconnect() } })
        }
        Dispatchers.IO.dispatch(continuation.context, Runnable {
            val checkActive = { continuation.context.ensureActive() }
            val result = runCatching {
                checkActive()
                if (body != null) conn.outputStream.use { it.write(body.toString().toByteArray()) }
                checkActive()
                checkHttpError(s, conn, conn.responseCode)
                conn.inputStream.bufferedReader().use { consume(it, checkActive) }
            }
            runCatching { conn.disconnect() }
            continuation.resumeWith(result)
        })
    }

    /** POSTs [body] as JSON, or GETs when it's null; the answer as JSON, or an error in plain words. */
    private suspend fun request(s: Setup, url: String, body: JSONObject?, headers: Map<String, String>): JSONObject =
        JSONObject(requestRaw(s, url, body, headers))

    private fun JSONObject?.optText(key: String): String =
        if (this == null || isNull(key)) "" else optString(key, "")
}
