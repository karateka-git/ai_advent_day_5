# ai_advent_day_5

Минимальный консольный эксперимент на Kotlin для сравнения ответов моделей одной линейки через Hugging Face OpenAI-compatible API.

## Настройка

1. Создайте файл `config/app.properties` на основе `config/app.properties.example`.
2. Укажите список моделей и токен Hugging Face:

```properties
MODELS=deepseek-ai/DeepSeek-R1-Distill-Qwen-1.5B,deepseek-ai/DeepSeek-R1-Distill-Qwen-7B,deepseek-ai/DeepSeek-R1
HF_TOKEN=your-huggingface-token
```

Токен можно хранить и в переменной окружения `HF_TOKEN`. Если она задана, приложение возьмёт токен оттуда.

## Что использует проект

- endpoint: `https://router.huggingface.co/v1/chat/completions`
- формат запросов: OpenAI-compatible chat completions
- модели задаются через поле `MODELS`
- для серии DeepSeek R1 приложение отправляет только `user`-сообщение без `system prompt`

## Сборка

```powershell
.\gradlew.bat build
```

## Рекомендуемый запуск

Для интерактивной работы на Windows используйте launcher из `installDist`:

```powershell
.\gradlew.bat build
.\gradlew.bat installDist
.\build\install\ai_advent_day_5\bin\ai_advent_day_5.bat
```

## Сценарий работы

- приложение запускает простой консольный эксперимент;
- каждое сообщение пользователя независимо отправляется сразу в три модели DeepSeek одной линейки;
- для каждой модели выводятся ответ, время ответа и токены, если API вернул `usage`;
- после этого сильная модель формирует единое сравнение по качеству ответов, скорости и ресурсоёмкости на основе фактических метрик;
- для выхода можно ввести `exit` или `quit`.

## Структура проекта

- `src/main/kotlin/Main.kt` - основная логика чата
- `src/main/kotlin/models/ChatCompletionRequest.kt` - модель запроса к API
- `src/main/kotlin/models/ChatCompletionResponse.kt` - модель ответа API
- `src/main/kotlin/models/ChatRole.kt` - роли сообщений
- `config/app.properties.example` - пример локальной конфигурации
