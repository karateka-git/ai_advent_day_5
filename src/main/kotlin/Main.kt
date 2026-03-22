import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.time.Instant
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.serialization.json.Json
import models.ChatCompletionRequest
import models.ChatCompletionResponse
import models.ChatMessage
import models.ChatRole

private const val CONFIG_FILE = "config/app.properties"
private const val MAX_TOKENS = 400
private const val COMPARISON_MAX_TOKENS = 700
private const val TEMPERATURE = 0.7
private const val API_URL = "https://router.huggingface.co/v1/chat/completions"

private val json = Json { ignoreUnknownKeys = true }
private val consoleReader = BufferedReader(
    InputStreamReader(System.`in`, detectConsoleCharset())
)
private val systemConsole = System.console()

fun main() {
    val config = loadConfig()
    val models = config.getRequiredModels("MODELS")
    val token = resolveHfToken(config)
    val httpClient = HttpClient.newHttpClient()

    println("Чат готов. Введите 'exit' или 'quit', чтобы завершить работу.")
    println("Активные модели:")
    models.forEach { println("- $it") }

    while (true) {
        print("${ChatRole.USER.displayName}: ")
        val prompt = readConsoleLine()?.trim() ?: break

        if (prompt.isEmpty()) {
            continue
        }

        if (prompt.equals("exit", ignoreCase = true) || prompt.equals("quit", ignoreCase = true)) {
            println("Чат завершён.")
            break
        }

        try {
            val loading = LoadingIndicator()
            loading.start()

            val replies = try {
                requestAllModels(
                    httpClient = httpClient,
                    models = models,
                    token = token,
                    prompt = prompt
                )
            } finally {
                loading.stop()
            }

            printReplies(replies)
            val successfulReplies = replies.filter { !it.isError }
            printComparison(
                replies = successfulReplies,
                comparisonSummary = compareReplies(
                    httpClient = httpClient,
                    token = token,
                    strongModel = models.last(),
                    prompt = prompt,
                    replies = successfulReplies
                )
            )
        } catch (error: Exception) {
            println("Не удалось выполнить запрос: ${error.message}")
        }
    }
}

private fun printReplies(replies: List<ModelReply>) {
    println()
    replies.forEachIndexed { index, reply ->
        println("=".repeat(72))
        println("Модель: ${reply.model}")
        println("Время ответа: ${reply.durationMillis?.let { "${it}ms" } ?: "недоступно"}")

        val usage = reply.usage
        if (usage == null) {
            println("Токены: недоступно")
        } else {
            println(
                "Токены: prompt=${usage.promptTokens ?: "?"}, " +
                    "completion=${usage.completionTokens ?: "?"}, " +
                    "total=${usage.totalTokens ?: "?"}"
            )
        }

        println("-".repeat(72))
        println(reply.content)

        if (index == replies.lastIndex) {
            println("=".repeat(72))
        } else {
            println()
        }
    }
    println()
}

private fun printComparison(
    replies: List<ModelReply>,
    comparisonSummary: String
) {
    println("#".repeat(72))
    println("Сравнение")
    println("#".repeat(72))
    println(
        comparisonSummary.ifBlank {
            "Недостаточно данных для содержательного сравнения моделей."
        }
    )
    println("#".repeat(72))
    println()
}

private fun requestAllModels(
    httpClient: HttpClient,
    models: List<String>,
    token: String,
    prompt: String
): List<ModelReply> {
    val messages = listOf(
        ChatMessage(
            role = ChatRole.USER.apiValue,
            content = prompt
        )
    )

    val futures = models.map { model ->
        CompletableFuture.supplyAsync {
            ModelReply(
                model = model,
                response = requestCompletion(
                    httpClient = httpClient,
                    model = model,
                    token = token,
                    conversation = messages
                )
            )
        }.exceptionally { error ->
            ModelReply(
                model = model,
                response = CompletionResult(
                    content = "Ошибка запроса: ${error.cause?.message ?: error.message}",
                    usage = null,
                    durationMillis = null
                )
            )
        }
    }

    return futures.map { it.join() }
}

private fun compareReplies(
    httpClient: HttpClient,
    token: String,
    strongModel: String,
    prompt: String,
    replies: List<ModelReply>
): String {
    if (replies.size < 2) {
        return "Недостаточно успешных ответов для сравнения моделей."
    }

    val comparisonPrompt = buildString {
        appendLine("Сравни результаты разных моделей на один и тот же запрос.")
        appendLine("Учитывай три критерия: качество ответа, скорость, ресурсоёмкость.")
        appendLine("Скорость оценивай по времени ответа в миллисекундах.")
        appendLine("Ресурсоёмкость оценивай по total tokens: чем меньше, тем экономнее.")
        appendLine("Верни компактный, но содержательный ответ строго в таком формате:")
        appendLine("Качество: <лучшая модель> — <короткое объяснение>")
        appendLine("Скорость: <лучшая модель> — <короткое объяснение>")
        appendLine("Ресурсоёмкость: <лучшая модель> — <короткое объяснение>")
        appendLine("Итог: <1-2 предложения о компромиссах между моделями>")
        appendLine("Не оставляй пункты пустыми.")
        appendLine()
        appendLine("Запрос пользователя:")
        appendLine(prompt)
        appendLine()
        appendLine("Результаты моделей:")
        replies.forEach { reply ->
            appendLine("Модель: ${reply.model}")
            appendLine("Время ответа (ms): ${reply.durationMillis ?: "недоступно"}")
            appendLine("Total tokens: ${reply.usage?.totalTokens ?: "недоступно"}")
            appendLine("Ответ: ${reply.content}")
            appendLine()
        }
    }

    return try {
        requestCompletion(
            httpClient = httpClient,
            model = strongModel,
            token = token,
            maxTokens = COMPARISON_MAX_TOKENS,
            conversation = listOf(
                ChatMessage(
                    role = ChatRole.USER.apiValue,
                    content = comparisonPrompt
                )
            )
        ).content.trim().ifBlank {
            "Сильная модель не вернула содержательное текстовое сравнение."
        }
    } catch (error: Exception) {
        "Сравнение недоступно: ${error.message}"
    }
}

private fun requestCompletion(
    httpClient: HttpClient,
    model: String,
    token: String,
    maxTokens: Int = MAX_TOKENS,
    conversation: List<ChatMessage>
): CompletionResult {
    val requestBody = json.encodeToString(
        ChatCompletionRequest(
            model = model,
            messages = conversation,
            temperature = TEMPERATURE,
            maxTokens = maxTokens
        )
    )

    val request = HttpRequest.newBuilder()
        .uri(URI.create(API_URL))
        .header("Content-Type", "application/json; charset=UTF-8")
        .header("Authorization", "Bearer $token")
        .POST(HttpRequest.BodyPublishers.ofString(requestBody, StandardCharsets.UTF_8))
        .build()

    val startedAt = Instant.now()
    val response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
    val durationMillis = Duration.between(startedAt, Instant.now()).toMillis()

    if (response.statusCode() !in 200..299) {
        error("API вернул статус ${response.statusCode()}: ${response.body()}")
    }

    val completion = json.decodeFromString<ChatCompletionResponse>(response.body())
    val content = completion.choices.firstOrNull()?.message?.content
        ?: error("Ответ API не содержит choices[0].message.content")

    return CompletionResult(
        content = content,
        usage = completion.usage?.toMetrics(),
        durationMillis = durationMillis
    )
}

private fun detectConsoleCharset(): Charset {
    val nativeEncoding = System.getProperty("native.encoding")
    return if (nativeEncoding.isNullOrBlank()) {
        Charset.defaultCharset()
    } else {
        Charset.forName(nativeEncoding)
    }
}

private fun readConsoleLine(): String? = systemConsole?.readLine() ?: consoleReader.readLine()

private fun loadConfig(): Properties {
    val configPath = Path.of(CONFIG_FILE)
    require(Files.exists(configPath)) {
        "Файл конфигурации $CONFIG_FILE не найден. Создайте его на основе config/app.properties.example."
    }

    return Properties().apply {
        Files.newInputStream(configPath).use(::load)
    }
}

private fun Properties.getRequired(key: String): String =
    getProperty(key)?.takeIf { it.isNotBlank() }
        ?: throw IllegalArgumentException("В $CONFIG_FILE отсутствует обязательное свойство '$key'.")

private fun Properties.getRequiredModels(key: String): List<String> =
    getRequired(key)
        .split(",")
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .ifEmpty {
            throw IllegalArgumentException("В $CONFIG_FILE свойство '$key' не содержит ни одной модели.")
        }

private fun resolveHfToken(config: Properties): String =
    System.getenv("HF_TOKEN")?.takeIf { it.isNotBlank() }
        ?: config.getProperty("HF_TOKEN")?.takeIf { it.isNotBlank() }
        ?: throw IllegalArgumentException(
            "Не найден HF_TOKEN. Укажите его в переменной окружения HF_TOKEN или в $CONFIG_FILE."
        )

private class LoadingIndicator {
    private val running = AtomicBoolean(false)
    private var thread: Thread? = null

    fun start() {
        running.set(true)
        thread = Thread {
            var step = 0
            while (running.get()) {
                val dots = ".".repeat(step % 4)
                val padding = " ".repeat(3 - dots.length)
                print("\rАссистент думает$dots$padding")
                Thread.sleep(350)
                step++
            }
        }.apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        running.set(false)
        thread?.join(500)
        print("\r${" ".repeat(40)}\r")
    }
}

private data class ModelReply(
    val model: String,
    val response: CompletionResult
)

private val ModelReply.content: String
    get() = response.content

private val ModelReply.usage: UsageMetrics?
    get() = response.usage

private val ModelReply.durationMillis: Long?
    get() = response.durationMillis

private val ModelReply.isError: Boolean
    get() = content.startsWith("Ошибка запроса:")

private data class CompletionResult(
    val content: String,
    val usage: UsageMetrics?,
    val durationMillis: Long?
)

private data class UsageMetrics(
    val promptTokens: Int?,
    val completionTokens: Int?,
    val totalTokens: Int?
)

private fun models.Usage.toMetrics(): UsageMetrics =
    UsageMetrics(
        promptTokens = prompt_tokens,
        completionTokens = completion_tokens,
        totalTokens = total_tokens
    )
