package ru.yourname.aibot;

import org.bukkit.Bukkit;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Pattern;

public class AIBotPlugin extends JavaPlugin implements Listener {

    // === НАСТРОЙКИ (читаются из переменных окружения) ===
    private String ollamaUrl;
    private String modelName;
    private String systemPrompt;
    private HttpClient httpClient;
    
    // Кэш ответов, чтобы не спамить ИИ одинаковыми вопросами
    private final Map<String, String> responseCache = new HashMap<>();
    private static final long CACHE_TTL_MS = 30000; // 30 секунд
    private final Map<String, Long> cacheTime = new HashMap<>();

    // Простой паттерн для проверки ника (защита от крашей)
    private static final Pattern VALID_NAME = Pattern.compile("^[A-Za-z0-9_]{3,16}$");

    @Override
    public void onEnable() {
        // Читаем настройки из переменных окружения
        ollamaUrl = getEnv("OLLAMA_URL", "http://localhost:11434/api/generate");
        modelName = getEnv("OLLAMA_MODEL", "qwen2:0.5b");
        
        // Настраиваем системный промпт для ИИ
        systemPrompt = """
            Ты — саркастичный бот-поддержка сервера Minecraft.
            ПРАВИЛА:
            1. Отвечай ТОЛЬКО на русском.
            2. Максимум 1-2 коротких предложения.
            3. Тон: едкий, ироничный, но без оскорблений.
            4. НЕ используй кавычки, звёздочки, спецсимволы.
            5. НЕ представляйся, НЕ объясняй правила — сразу отвечай по делу.
            """;

        // Настраиваем HTTP-клиент
        httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();

        // Регистрируем обработчики событий
        Bukkit.getPluginManager().registerEvents(this, this);
        
        getLogger().info("🤖 AIBotSupport загружен! Жду игроков...");
        getLogger().info("🔗 Ollama: " + ollamaUrl + " | Модель: " + modelName);
    }

    @Override
    public void onDisable() {
        getLogger().info("👋 AIBotSupport выключен");
    }

    // === ВСПОМОГАТЕЛЬНЫЕ МЕТОДЫ ===
    
    /** Безопасное чтение переменной окружения */
    private String getEnv(String key, String defaultValue) {
        String value = System.getenv(key);
        return (value != null && !value.isEmpty()) ? value : defaultValue;
    }

    /** Отправка сообщения всем игрокам с префиксом [Поддержка] */
    private void broadcastSupport(String message) {
        if (message == null || message.trim().isEmpty()) return;
        
        // §e = жёлтый цвет, §f = белый, & заменяется на § в Minecraft
        String formatted = "§e[Поддержка] §f" + message.trim();
        Bukkit.broadcastMessage(formatted);
        getLogger().info("[Bot] " + message);
    }

    /** Запрос к Ollama с повторами и обработкой ошибок */
    private String askAI(String prompt) {
        // Проверяем кэш (чтобы не дублировать ответы на одинаковые вопросы)
        String cacheKey = prompt.hashCode() + "_" + modelName;
        if (responseCache.containsKey(cacheKey) && 
            System.currentTimeMillis() - cacheTime.get(cacheKey) < CACHE_TTL_MS) {
            return responseCache.get(cacheKey);
        }

        String jsonBody = String.format("""
            {
                "model": "%s",
                "prompt": "%s",
                "system": "%s",
                "stream": false,
                "options": {
                    "temperature": 0.7,
                    "top_p": 0.9,
                    "num_predict": 150
                }
            }
            """, 
            modelName, 
            escapeJson(prompt), 
            escapeJson(systemPrompt)
        );

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(ollamaUrl))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(jsonBody))
                .timeout(Duration.ofSeconds(60))
                .build();

        try {
            getLogger().info("🧠 Запрос к ИИ: " + prompt.substring(0, Math.min(50, prompt.length())) + "...");
            
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            
            if (response.statusCode() != 200) {
                getLogger().warning("❌ Ошибка HTTP " + response.statusCode() + ": " + response.body());
                return "Сервер поддержки завис. Как и твой интернет.";
            }

            // Парсим простой JSON вручную (без внешних библиотек)
            String body = response.body();
            String answer = extractJsonValue(body, "response");
            
            if (answer == null || answer.trim().isEmpty()) {
                getLogger().warning("⚠️ Пустой ответ от модели");
                return "Мозг перегрелся. Попробуй позже.";
            }

            // Сохраняем в кэш
            responseCache.put(cacheKey, answer);
            cacheTime.put(cacheKey, System.currentTimeMillis());
            
            getLogger().info("✅ Ответ получен (" + answer.length() + " символов)");
            return answer.trim();
            
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            getLogger().severe("⏱️ Прервано ожидание ответа");
            return "Что-то пошло не так. Но ты и так это знал.";
        } catch (IOException e) {
            getLogger().severe("❌ Нет соединения с Ollama: " + e.getMessage());
            return "Сервер поддержки недоступен. Как и твои шансы.";
        } catch (Exception e) {
            getLogger().severe("❌ Неожиданная ошибка: " + e.getMessage());
            return "Ошибка в матрице. Перезагрузи реальность.";
        }
    }

    /** Простая функция для извлечения значения из JSON по ключу */
    private String extractJsonValue(String json, String key) {
        // Очень упрощённый парсер для {"response":"текст"}
        String searchKey = "\"" + key + "\"";
        int keyIndex = json.indexOf(searchKey);
        if (keyIndex == -1) return null;
        
        int colonIndex = json.indexOf(':', keyIndex);
        if (colonIndex == -1) return null;
        
        int startIndex = json.indexOf('"', colonIndex + 1);
        if (startIndex == -1) return null;
        
        int endIndex = startIndex + 1;
        while (endIndex < json.length()) {
            if (json.charAt(endIndex) == '"' && json.charAt(endIndex - 1) != '\\') {
                break;
            }
            endIndex++;
        }
        
        if (endIndex >= json.length()) return null;
        
        return json.substring(startIndex + 1, endIndex)
                .replace("\\\\", "\\")
                .replace("\\\"", "\"")
                .replace("\\n", "\n");
    }

    /** Экранирование спецсимволов для JSON */
    private String escapeJson(String text) {
        if (text == null) return "";
        return text.replace("\\", "\\\\")
                  .replace("\"", "\\\"")
                  .replace("\n", "\\n")
                  .replace("\r", "\\r")
                  .replace("\t", "\\t");
    }

    /** Проверка, валидный ли ник игрока */
    private boolean isValidPlayerName(String name) {
        return name != null && VALID_NAME.matcher(name).matches();
    }

    // === ОБРАБОТЧИКИ СОБЫТИЙ ===

    /** Игрок зашёл — асинхронно, чтобы не тормозить вход */
@EventHandler
public void onPlayerJoin(PlayerJoinEvent event) {
    String player = event.getPlayer().getName();
    if (!isValidPlayerName(player)) return;
    
    getLogger().info("👤 " + player + " зашёл на сервер");
    
    // Запускаем ИИ в фоне
    Bukkit.getScheduler().runTaskAsynchronously(this, () -> {
        String prompt = "Игрок " + player + " зашёл на сервер. Короткое саркастичное приветствие.";
        String response = askAI(prompt);
        
        // Возвращаемся в главный поток для отправки
        Bukkit.getScheduler().runTask(this, () -> {
            if (response != null && !response.trim().isEmpty()) {
                broadcastSupport(response);
            }
        });
    });
}

    /** Игрок пишет в чат — асинхронная обработка */
@EventHandler
public void onPlayerChat(AsyncPlayerChatEvent event) {
    String message = event.getMessage();
    String player = event.getPlayer().getName();
    
    if (!isValidPlayerName(player)) return;

    if (message.toLowerCase().startsWith("\\поддержка")) {
        event.setCancelled(true);
        
        String question = message.substring("\\поддержка".length()).trim();
        getLogger().info("💬 " + player + " вызвал поддержку: '" + question + "'");
        
        String prompt;
        if (question.isEmpty()) {
            prompt = "Игрок " + player + " позвал поддержку, но промолчал. Съязви по этому поводу.";
        } else {
            prompt = "Игрок " + player + " спрашивает: '" + question + "'. Ответь в своём стиле.";
        }
        
        // === Асинхронный запрос к ИИ ===
        Bukkit.getScheduler().runTaskAsynchronously(this, () -> {
            String response = askAI(prompt);
            
            Bukkit.getScheduler().runTask(this, () -> {
                if (response != null && !response.trim().isEmpty()) {
                    broadcastSupport(response);
                }
            });
        });
    }
}

   /** Игрок умер — НЕ блокируем главный поток! */
@EventHandler
public void onPlayerDeath(PlayerDeathEvent event) {
    String player = event.getEntity().getName();
    if (!isValidPlayerName(player)) return;
    
    String deathMessage = event.getDeathMessage();
    if (deathMessage == null || deathMessage.isEmpty()) return;
    
    getLogger().info("💀 " + player + " умер: " + deathMessage);
    
    // === КЛЮЧЕВОЕ: запускаем ИИ в отдельном потоке ===
    Bukkit.getScheduler().runTaskAsynchronously(this, () -> {
        String prompt = "Игрок " + player + " умер. Сообщение: '" + deathMessage + "'. Короткий едкий комментарий.";
        String response = askAI(prompt);
        
        // === Возвращаемся в главный поток для отправки в чат ===
        Bukkit.getScheduler().runTask(this, () -> {
            if (response != null && !response.trim().isEmpty()) {
                broadcastSupport(response);
            }
        });
    });
    
    // === Событие завершается СРАЗУ, игрок не ждёт! ===
}

    /** Команда /aibot для теста (опционально) */
    @EventHandler
    public void onCommand(org.bukkit.event.player.PlayerCommandPreprocessEvent event) {
        String cmd = event.getMessage().toLowerCase();
        if (cmd.startsWith("/aibot ")) {
            event.setCancelled(true);
            String player = event.getPlayer().getName();
            String question = event.getMessage().substring(7).trim();
            
            String prompt = "Тест от " + player + ": '" + question + "'. Ответь кратко.";
            String response = askAI(prompt);
            event.getPlayer().sendMessage("§e[Поддержка] §f" + response);
        }
    }
}