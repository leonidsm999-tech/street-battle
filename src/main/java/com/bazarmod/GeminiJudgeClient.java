package com.bazarmod;

import com.google.gson.*;

import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

public class GeminiJudgeClient {
    public record JudgeVerdict(
            boolean win,
            int score,
            boolean tabooViolated,
            List<String> usedWords,
            String playerTranscript,
            String bestPunch,
            String judgeComment,
            String mobReaction,
            List<String> nextMobDiss,
            List<String> nextPromptWords
    ) {}

    public record ConnectionTestResult(boolean ok, String message) {}
    private record ModelHttpResult(HttpResponse<String> response, String modelUsed) {}

    private static final Gson GSON = new Gson();

    // Prioritized pool of fast, high-RPM free-tier Gemini models
    public static final List<String> MODEL_POOL = List.of(
            "gemini-3.5-flash-lite",
            "gemini-3.8-flash",
            "gemini-3.6-flash",
            "gemini-3.1-flash-lite",
            "gemini-flash-latest"
    );

    private static final Map<String, HttpClient> CLIENT_CACHE = new ConcurrentHashMap<>();
    private static final Map<String, Long> MODEL_COOLDOWN_UNTIL = new ConcurrentHashMap<>();
    private static volatile String lastWorkingModel = null;

    public static void resetModelCooldowns() {
        MODEL_COOLDOWN_UNTIL.clear();
        lastWorkingModel = null;
    }

    private static HttpClient getOrCreateClient(String proxyHost, int proxyPort) {
        String key = (proxyHost == null ? "" : proxyHost.trim()) + ":" + Math.max(0, proxyPort);
        return CLIENT_CACHE.computeIfAbsent(key, k -> {
            HttpClient.Builder builder = HttpClient.newBuilder()
                    .version(HttpClient.Version.HTTP_1_1)
                    .connectTimeout(Duration.ofSeconds(12));
            if (proxyHost != null && !proxyHost.isBlank() && proxyPort > 0) {
                builder.proxy(ProxySelector.of(new InetSocketAddress(proxyHost.trim(), proxyPort)));
            }
            return builder.build();
        });
    }

    private static boolean isSwitchableStatus(int code) {
        return code == 429 || code == 503 || code == 404 || code == 400 || code == 500 || code == 502 || code == 504;
    }

    private static String extractApiErrorMessage(int statusCode, String body) {
        String msg = "HTTP " + statusCode;
        try {
            JsonObject errJson = JsonParser.parseString(body).getAsJsonObject();
            if (errJson.has("error") && errJson.getAsJsonObject("error").has("message")) {
                msg = statusCode + ": " + errJson.getAsJsonObject("error").get("message").getAsString();
            }
        } catch (Exception ignored) {}
        if (statusCode == 503) {
            return "503 (Все модели временно перегружены)";
        }
        if (statusCode == 429) {
            return "429 (Лимит RPM исчерпан на всех моделях — пауза 15 сек)";
        }
        return msg;
    }

    private static List<String> buildOrderedCandidates(String rawPrimaryModel) {
        long now = System.currentTimeMillis();
        LinkedHashSet<String> all = new LinkedHashSet<>();

        String primary = rawPrimaryModel == null ? "" : rawPrimaryModel.trim();
        boolean isAuto = primary.isEmpty() || "auto".equalsIgnoreCase(primary);

        if (!isAuto) {
            all.add(primary);
        }
        String sticky = lastWorkingModel;
        if (sticky != null && !sticky.isBlank()) {
            all.add(sticky);
        }
        all.addAll(MODEL_POOL);

        List<String> ready = new ArrayList<>();
        List<String> cooling = new ArrayList<>();
        for (String m : all) {
            long until = MODEL_COOLDOWN_UNTIL.getOrDefault(m.toLowerCase(Locale.ROOT), 0L);
            if (now >= until) {
                ready.add(m);
            } else {
                cooling.add(m);
            }
        }

        cooling.sort(Comparator.comparingLong(m -> MODEL_COOLDOWN_UNTIL.getOrDefault(m.toLowerCase(Locale.ROOT), 0L)));

        List<String> ordered = new ArrayList<>(ready);
        ordered.addAll(cooling);
        return ordered;
    }

    private static ModelHttpResult sendWithSmartRouting(
            String proxyHost,
            int proxyPort,
            String apiKey,
            String primaryModel,
            String jsonBody,
            int maxDistinctModels,
            Duration requestTimeout
    ) throws Exception {
        List<String> candidates = buildOrderedCandidates(primaryModel);
        int limit = Math.min(candidates.size(), Math.max(2, maxDistinctModels));

        HttpClient client = getOrCreateClient(proxyHost, proxyPort);
        HttpResponse<String> lastResponse = null;
        String lastModelTried = candidates.get(0);
        Exception lastException = null;

        for (int i = 0; i < limit; i++) {
            String currentModel = candidates.get(i);
            lastModelTried = currentModel;
            try {
                String url = "https://generativelanguage.googleapis.com/v1beta/models/"
                        + currentModel + ":generateContent?key=" + apiKey;

                HttpRequest request = HttpRequest.newBuilder()
                        .uri(URI.create(url))
                        .timeout(requestTimeout)
                        .header("Content-Type", "application/json; charset=UTF-8")
                        .POST(HttpRequest.BodyPublishers.ofString(jsonBody, StandardCharsets.UTF_8))
                        .build();

                HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                lastResponse = response;
                int code = response.statusCode();

                if (code == 200) {
                    MODEL_COOLDOWN_UNTIL.remove(currentModel.toLowerCase(Locale.ROOT));
                    lastWorkingModel = currentModel;
                    return new ModelHttpResult(response, currentModel);
                }

                if (code == 401 || code == 403) {
                    return new ModelHttpResult(response, currentModel);
                }

                if (isSwitchableStatus(code) && i + 1 < limit) {
                    long cooldownMs = switch (code) {
                        case 429 -> 40_000L;   // RPM limit -> skip this model for 40s and switch immediately!
                        case 404 -> 600_000L;  // Model unavailable -> skip for 10m
                        case 503 -> 15_000L;   // Overloaded -> skip for 15s
                        default -> 10_000L;
                    };
                    MODEL_COOLDOWN_UNTIL.put(currentModel.toLowerCase(Locale.ROOT), System.currentTimeMillis() + cooldownMs);
                    BazarMod.LOGGER.warn("Model {} returned HTTP {} — switching immediately to {} ({}/{})",
                            currentModel, code, candidates.get(i + 1), i + 2, limit);
                    if (code >= 500) {
                        Thread.sleep(150L);
                    }
                    continue;
                }

                return new ModelHttpResult(response, currentModel);
            } catch (Exception e) {
                lastException = e;
                if (i + 1 < limit) {
                    BazarMod.LOGGER.warn("Network error on {} ({}: {}), trying next model {}...",
                            currentModel, e.getClass().getSimpleName(), e.getMessage(), candidates.get(i + 1));
                    try {
                        Thread.sleep(250L);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw e;
                    }
                }
            }
        }

        if (lastResponse != null) {
            return new ModelHttpResult(lastResponse, lastModelTried);
        }
        throw lastException != null ? lastException : new RuntimeException("Unknown Gemini connection failure");
    }

    public static CompletableFuture<ConnectionTestResult> testConnectionAsync(
            String rawApiKey,
            String rawModel,
            String rawProxyHost,
            int proxyPort
    ) {
        String apiKey = rawApiKey == null ? "" : rawApiKey.trim();
        String model = (rawModel == null || rawModel.isBlank()) ? "auto" : rawModel.trim();
        String proxyHost = rawProxyHost == null ? "" : rawProxyHost.trim();

        if (apiKey.isEmpty()) {
            return CompletableFuture.completedFuture(
                    new ConnectionTestResult(false, "❌ Вставь API ключ в поле выше!")
            );
        }

        resetModelCooldowns();

        return CompletableFuture.supplyAsync(() -> {
            long startMs = System.currentTimeMillis();
            try {
                JsonObject textPart = new JsonObject();
                textPart.addProperty("text", "Ответь одним словом: ОК");

                JsonArray parts = new JsonArray();
                parts.add(textPart);

                JsonObject contentObj = new JsonObject();
                contentObj.add("parts", parts);

                JsonArray contents = new JsonArray();
                contents.add(contentObj);

                JsonObject genConfig = new JsonObject();
                genConfig.addProperty("maxOutputTokens", 16);
                genConfig.addProperty("temperature", 0.1);

                JsonObject requestBody = new JsonObject();
                requestBody.add("contents", contents);
                requestBody.add("generationConfig", genConfig);

                ModelHttpResult res = sendWithSmartRouting(
                        proxyHost,
                        proxyPort,
                        apiKey,
                        model,
                        GSON.toJson(requestBody),
                        5,
                        Duration.ofSeconds(18)
                );
                HttpResponse<String> response = res.response();
                long elapsedMs = System.currentTimeMillis() - startMs;

                if (response.statusCode() == 200) {
                    String reply = "ОК";
                    try {
                        JsonObject respJson = JsonParser.parseString(response.body()).getAsJsonObject();
                        reply = respJson.getAsJsonArray("candidates")
                                .get(0).getAsJsonObject()
                                .getAsJsonObject("content")
                                .getAsJsonArray("parts")
                                .get(0).getAsJsonObject()
                                .get("text").getAsString().trim();
                        if (reply.length() > 16) reply = reply.substring(0, 16) + "...";
                    } catch (Exception ignored) {}
                    return new ConnectionTestResult(true, "✅ " + res.modelUsed() + " (" + elapsedMs + " мс): " + reply);
                }

                String apiErrMsg = extractApiErrorMessage(response.statusCode(), response.body());
                if (apiErrMsg.length() > 64) {
                    apiErrMsg = apiErrMsg.substring(0, 61) + "...";
                }
                return new ConnectionTestResult(false, "❌ Ошибка " + apiErrMsg);

            } catch (Exception e) {
                String reason = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                if (reason.length() > 54) reason = reason.substring(0, 51) + "...";
                return new ConnectionTestResult(false, "❌ Сбой сети/прокси: " + reason);
            }
        });
    }

    public static CompletableFuture<JudgeVerdict> evaluateRoundAsync(
            String mobTypeKey,
            String mobName,
            String mobClaim,
            List<String> requiredWords,
            int effectiveWinThreshold,
            int roundNumber,
            int maxRounds,
            boolean isDuo,
            String speakerName,
            String ruleId,
            String tabooWord,
            String playerStateNote,
            String playerInventoryRoast,
            String environmentContext,
            String bribeContext,
            boolean isRaidRound,
            List<String> conversationHistory,
            byte[] wavDataOrNull,
            String chatTextOrNull
    ) {
        BazarConfig cfg = BazarConfig.get();

        if (cfg.mockMode || cfg.apiKey == null || cfg.apiKey.isBlank()) {
            return CompletableFuture.completedFuture(
                    buildFallbackVerdict(cfg, effectiveWinThreshold, mobName, requiredWords, tabooWord, chatTextOrNull)
            );
        }

        if (chatTextOrNull == null && (wavDataOrNull == null || wavDataOrNull.length <= 4000)) {
            return CompletableFuture.completedFuture(new JudgeVerdict(
                    false,
                    10,
                    false,
                    List.of(),
                    "[Микрофон не записал звук — проверь устройство или пиши в чат T]",
                    "Тишина в эфире",
                    "Ты вообще ничего не сказал или микрофон молчит! Пиши в чат [T] или говори громче.",
                    "Чё язык проглотил, фраер? Проваливай!",
                    List.of(
                            "Ты чё молчишь, как рыба об лёд, " + speakerName + "?!",
                            "Нечего ответить по фактам — значит ты пустозвон, блядь!",
                            "Даю последний шанс вывезти этот базар, иначе летишь на спавн!"
                    ),
                    BazarDictionary.pickFreshWords(null, 2, requiredWords, 4)
            ));
        }

        String historyBlock = conversationHistory.isEmpty()
                ? "Это 1-й раунд стрелки, предыдущих реплик ещё не было."
                : "История предыдущих раундов этой стрелки:\n" + String.join("\n", conversationHistory);

        String duoContext = isDuo
                ? "Это ДУО-БАТТЛ (двое кентов против моба). В этом раунде слово держит: " + speakerName + "."
                : "Игрок (" + speakerName + ") баттлится один на один.";

        boolean isGearRoast = "GEAR_ROAST".equals(ruleId);
        boolean isT9Glitch = "T9_GLITCH".equals(ruleId);
        String ruleContext = switch (ruleId) {
            case "BLITZ" -> "ОСОБОЕ ПРАВИЛО РАУНДА: БЛИЦ (7 секунд) — оценивай скорость, резкость и напор.";
            case "TABOO" -> "ОСОБОЕ ПРАВИЛО РАУНДА: ЗАПРЕЩЁННОЕ СЛОВО (ТАБУ) = «" + tabooWord + "». Если игрок произнёс или написал это слово (в любой форме), ОБЯЗАТЕЛЬНО поставь `taboo_violated: true` и сними 25 баллов за косяк!";
            case "FREESTYLE" -> "ОСОБОЕ ПРАВИЛО РАУНДА: ФРИСТАЙЛ БЕЗ СУФЛЁРА — обязательных слов нет, оценивай чистый импровиз и юмор.";
            case "GEAR_ROAST" -> "ОСОБОЕ ПРАВИЛО РАУНДА: СПРОС ЗА ШМОТ — моб стебёт шмот и инвентарь игрока (" + playerInventoryRoast + "), а игрок должен оправдаться или унизить моба в ответ.";
            case "T9_GLITCH" -> "ОСОБОЕ ПРАВИЛО РАУНДА: СЛОМАННЫЙ ТЕЛЕФОН / ГЛЮК T9 НА NOKIA — в поле `player_transcript` намеренно исковеркай 1-2 слова игрока под смешную автозамену T9 (например, «авторитет» -> «паштет», «базар» -> «банан», «уважение» -> «увлажнение», «поясни» -> «понюхай»), а в `next_mob_diss` и `mob_reaction` моб обязан жёстко высмеять эту дурацкую оговорку!";
            default -> "Стандартные уличные правила.";
        };

        String envAndBribeBlock = "";
        if (environmentContext != null && !environmentContext.isBlank()) {
            envAndBribeBlock += "Обстановка вокруг (погода/время/состояние): " + environmentContext + "\n";
        }
        if (bribeContext != null && !bribeContext.isBlank()) {
            envAndBribeBlock += "СОБЫТИЕ ВЗЯТКИ НА ГЛАЗАХ У ВСЕХ: " + bribeContext + "\n";
        }
        if (isRaidRound) {
            envAndBribeBlock += "ОБЛАВА НА РАЙОНЕ: В спор вмешался патруль / железный голем! Игрок отбивается сразу от двоих.\n";
        }

        String stateAndGearBlock = (isGearRoast
                ? "Состояние и экипировка игрока: " + playerInventoryRoast + ". " + (playerStateNote == null || playerStateNote.isBlank() ? "" : playerStateNote)
                : (playerStateNote == null || playerStateNote.isBlank() ? "" : "Состояние игрока: " + playerStateNote))
                + (envAndBribeBlock.isEmpty() ? "" : "\n" + envAndBribeBlock.trim());

        String dissTargetInstruction = isT9Glitch
                ? "- В `next_mob_diss` моб ОБЯЗАН высмеять автозамену T9 из `player_transcript` и подколоть игрока за кривой язык!\n"
                : (isGearRoast
                        ? "- В этом раунде моб может подколоть игрока за его шмот/экипировку (" + playerInventoryRoast + ") или зацепиться за его слова!\n"
                        : "- Моб ОБЯЗАН зацепиться за смысл слов игрока (и при желании подколоть за текущую погоду/время суток/обстановку вокруг, если она указана)!\n");

        String wordsInstruction = requiredWords.isEmpty()
                ? "Обязательных слов нет (свободный фристайл)."
                : "Обязательные слова из суфлера на этот раунд: [" + String.join(", ", requiredWords) + "].";

        String inputSourceInstruction = (chatTextOrNull != null)
                ? "Игрок ответил текстом в чат: «" + chatTextOrNull + "»."
                : "Прослушай прикреплённую аудиозапись голоса игрока.";

        boolean isBabyMob = mobName != null && (mobName.contains("Шкет") || mobName.contains("Малой") || mobName.contains("Мелкий")
                || mobName.contains("Шнырь") || mobName.contains("Телёнок") || mobName.contains("Поросёнок")
                || mobName.contains("Ягнёнок") || mobName.contains("Цыплёнок") || mobName.contains("Щенок")
                || mobName.contains("Котёнок") || mobName.contains("Жеребёнок") || mobName.contains("Кабанчик") || mobName.contains("Карась"));
        String babyPersonaNote = isBabyMob
                ? "ВАЖНО: Оппонент игрока — МОБ-РЕБЁНОК (дворовая шпана, мелкий шкет), поэтому его ответки (`next_mob_diss` и `mob_reaction`) должны звучать как борзый, дерзкий мелкий пацан со двора (обращается к игроку «дядя», «верзила», «переросток», угрожает позвать старшего брата или рассказать мамке).\n"
                : "";

        String prompt = String.format(
                "Ты — жёсткий, харизматичный «Смотрящий» (судья дворовых и блатных разборок) в мире Minecraft, а также сценарист живых ответов моба.\n" +
                "Стрелка против моба: %s. Сейчас идёт РАУНД %d из %d.\n" +
                babyPersonaNote +
                "%s\n" +
                "%s\n" +
                "%s\n" +
                "%s\n\n" +
                "Текущая предъява моба, на которую отвечал игрок: «%s»\n" +
                "%s\n" +
                "%s\n\n" +
                "Правила оценки раунда:\n" +
                "1. Смысловая связка: ответил ли игрок по существу на предъяву моба (за бессмысленное «ты блядь нет ты блядь» без аргументов ставь 15-35 баллов!).\n" +
                "2. Напор, уверенность, юмор и креатив.\n" +
                "3. Использование слов из суфлера (если они есть) и соблюдение запретного слова (если правило TABOO).\n\n" +
                "Также придумай живую контратаку моба (`next_mob_diss` — массив ровно из 3 коротких строк) для следующего раунда:\n" +
                "%s" +
                "- Никаких «ну ладно, понял, ухожу» в `next_mob_diss` — моб упирается и давит до конца!\n" +
                "- Придумай 4 СОВЕРШЕННО НОВЫХ ярких русских слова для суфлера (`next_prompt_words`), подходящих под продолжение спора (ЗАПРЕЩЕНО повторять слова из текущего раунда: [" + String.join(", ", requiredWords) + "])!\n\n" +
                "Стиль: сочный дворовый, пацанский и блатной слэнг с матом (бля, нахуй, сука, пиздец, фраер, терпила, зашквар, баклан) для угара.\n" +
                "Верни ответ СТРОГО в формате JSON:\n" +
                "{\n" +
                "  \"win\": boolean (true если score >= %d, иначе false),\n" +
                "  \"score\": integer (0-100),\n" +
                "  \"taboo_violated\": boolean (true только если игрок сказал запретное слово «%s»),\n" +
                "  \"player_transcript\": \"%s\",\n" +
                "  \"used_words\": [\"слова из суфлера, которые игрок реально употребил\"],\n" +
                "  \"best_punch\": \"Самая сильная фраза игрока в этом раунде (или причина провала)\",\n" +
                "  \"judge_comment\": \"Оценка раунда от Смотрящего (1-2 предложения с матом/слэнгом)\",\n" +
                "  \"mob_reaction\": \"Финальная фраза моба, если этот раунд окажется последним (1 предложение)\",\n" +
                "  \"next_mob_diss\": [\"строка 1 ответа моба\", \"строка 2\", \"строка 3\"],\n" +
                "  \"next_prompt_words\": [\"слово1\", \"слово2\", \"слово3\", \"слово4\"]\n" +
                "}",
                mobName,
                roundNumber,
                maxRounds,
                duoContext,
                ruleContext,
                stateAndGearBlock,
                historyBlock,
                mobClaim,
                wordsInstruction,
                inputSourceInstruction,
                dissTargetInstruction,
                effectiveWinThreshold,
                tabooWord == null ? "" : tabooWord,
                chatTextOrNull != null
                        ? "[Чат: " + speakerName + "] " + chatTextOrNull.replace("\"", "'")
                        : "Точная расшифровка того, что сказал " + speakerName + " в микрофон (если тишина — '[Тишина / неразборчиво]')"
        );

        String base64Audio = (wavDataOrNull != null) ? Base64.getEncoder().encodeToString(wavDataOrNull) : null;
        String fallbackTranscript = (chatTextOrNull != null) ? "[Чат: " + speakerName + "] " + chatTextOrNull : null;
        return sendGeminiRequest(cfg, prompt, base64Audio, fallbackTranscript, effectiveWinThreshold, mobTypeKey, mobName, requiredWords, ruleId, tabooWord, bribeContext, chatTextOrNull);
    }

    private static CompletableFuture<JudgeVerdict> sendGeminiRequest(
            BazarConfig cfg,
            String prompt,
            String base64AudioOrNull,
            String fallbackTranscriptOrNull,
            int effectiveWinThreshold,
            String mobTypeKey,
            String mobName,
            List<String> currentWords,
            String ruleId,
            String tabooWord,
            String bribeContext,
            String rawChatTextOrNull
    ) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                JsonObject textPart = new JsonObject();
                textPart.addProperty("text", prompt);

                JsonArray parts = new JsonArray();
                parts.add(textPart);

                if (base64AudioOrNull != null) {
                    JsonObject inlineData = new JsonObject();
                    inlineData.addProperty("mime_type", "audio/wav");
                    inlineData.addProperty("data", base64AudioOrNull);

                    JsonObject audioPart = new JsonObject();
                    audioPart.add("inline_data", inlineData);
                    parts.add(audioPart);
                }

                JsonObject contentObj = new JsonObject();
                contentObj.add("parts", parts);

                JsonArray contents = new JsonArray();
                contents.add(contentObj);

                JsonObject thinkingConfig = new JsonObject();
                thinkingConfig.addProperty("thinkingBudget", 0);

                JsonObject genConfig = new JsonObject();
                genConfig.addProperty("responseMimeType", "application/json");
                genConfig.addProperty("temperature", 0.9);
                genConfig.addProperty("maxOutputTokens", 1200);
                genConfig.add("thinkingConfig", thinkingConfig);

                JsonObject requestBody = new JsonObject();
                requestBody.add("contents", contents);
                requestBody.add("generationConfig", genConfig);

                String model = (cfg.model == null || cfg.model.isBlank()) ? "auto" : cfg.model.trim();
                ModelHttpResult routed = sendWithSmartRouting(
                        cfg.proxyHost,
                        cfg.proxyPort,
                        cfg.apiKey.trim(),
                        model,
                        GSON.toJson(requestBody),
                        5,
                        Duration.ofSeconds(15)
                );
                // Fallback if a model rejects thinkingConfig with HTTP 400
                if (routed.response().statusCode() == 400) {
                    genConfig.remove("thinkingConfig");
                    routed = sendWithSmartRouting(
                            cfg.proxyHost,
                            cfg.proxyPort,
                            cfg.apiKey.trim(),
                            model,
                            GSON.toJson(requestBody),
                            5,
                            Duration.ofSeconds(15)
                    );
                }
                HttpResponse<String> response = routed.response();

                if (response.statusCode() != 200) {
                    BazarMod.LOGGER.error("Gemini API error ({}): {}", response.statusCode(), response.body());
                    String errDetail = extractApiErrorMessage(response.statusCode(), response.body());
                    return new JudgeVerdict(
                            false,
                            0,
                            false,
                            List.of(),
                            fallbackTranscriptOrNull != null ? fallbackTranscriptOrNull : "[Ошибка сети]",
                            "Нет связи с судьёй",
                            "Смотрящий не дозвонился до центра (" + errDetail + "). Попробуй ещё раз через пару секунд!",
                            "Чё, связь отрубили? Расходимся нахуй!",
                            List.of("Связь оборвалась, бля, но разговор не окончен!", "Повтори свой расклад по новой!", "Не тормози, фраер!"),
                            BazarDictionary.pickFreshWords(null, 2, currentWords, 4)
                    );
                }

                JsonObject respJson = JsonParser.parseString(response.body()).getAsJsonObject();
                String rawText = respJson.getAsJsonArray("candidates")
                        .get(0).getAsJsonObject()
                        .getAsJsonObject("content")
                        .getAsJsonArray("parts")
                        .get(0).getAsJsonObject()
                        .get("text").getAsString();

                rawText = stripMarkdownFences(rawText);
                JsonObject verdictJson;
                try {
                    verdictJson = JsonParser.parseString(rawText).getAsJsonObject();
                } catch (Exception parseEx) {
                    BazarMod.LOGGER.warn("Truncated/malformed JSON from Gemini, attempting auto-repair: {}", parseEx.getMessage());
                    verdictJson = JsonParser.parseString(repairTruncatedJson(rawText)).getAsJsonObject();
                }

                int score = verdictJson.has("score") ? verdictJson.get("score").getAsInt() : 0;
                boolean tabooViolated = verdictJson.has("taboo_violated") && verdictJson.get("taboo_violated").getAsBoolean();

                String transcript = verdictJson.has("player_transcript")
                        ? verdictJson.get("player_transcript").getAsString()
                        : (fallbackTranscriptOrNull != null ? fallbackTranscriptOrNull : "[Расшифровка недоступна]");

                // Double-check taboo word locally on transcript/chat text too!
                if (tabooWord != null && !tabooWord.isBlank()) {
                    String tabooRoot = tabooWord.toLowerCase(Locale.ROOT);
                    if (tabooRoot.length() > 4) tabooRoot = tabooRoot.substring(0, tabooRoot.length() - 1);
                    String checkStr = (transcript + " " + (rawChatTextOrNull == null ? "" : rawChatTextOrNull)).toLowerCase(Locale.ROOT);
                    if (checkStr.contains(tabooRoot)) {
                        tabooViolated = true;
                    }
                }
                if ("T9_GLITCH".equals(ruleId)) {
                    transcript = applyT9AutocorrectIfNeeded(transcript);
                }

                String combinedSpeech = (transcript + " " + (rawChatTextOrNull == null ? "" : rawChatTextOrNull)).toLowerCase(Locale.ROOT);
                String weakSpotHit = detectMobWeakSpot(mobTypeKey, mobName, combinedSpeech);
                if (weakSpotHit != null) {
                    score = Math.min(100, score + 20);
                }

                int bribeBonus = 0;
                if (bribeContext != null && !bribeContext.isBlank()) {
                    if (bribeContext.startsWith("GOOD:")) {
                        bribeBonus = 15;
                        score = Math.min(100, score + 15);
                    } else if (bribeContext.startsWith("TRASH:")) {
                        bribeBonus = -15;
                        score = Math.max(5, score - 15);
                    }
                }

                if (tabooViolated) {
                    score = Math.max(5, score - 25);
                }

                boolean win = score >= effectiveWinThreshold;

                List<String> used = new ArrayList<>();
                if (verdictJson.has("used_words") && verdictJson.get("used_words").isJsonArray()) {
                    verdictJson.getAsJsonArray("used_words").forEach(el -> used.add(el.getAsString()));
                }

                String bestPunch = verdictJson.has("best_punch")
                        ? verdictJson.get("best_punch").getAsString()
                        : "Без ярких панчей";
                String comment = verdictJson.has("judge_comment")
                        ? verdictJson.get("judge_comment").getAsString()
                        : "Базар принят по понятиям.";
                if (weakSpotHit != null) {
                    comment = "🎯 ПОПАДАНИЕ В БОЛЬНОЕ МЕСТО (" + weakSpotHit + ", +20 баллов)! " + comment;
                }
                if (bribeBonus > 0) {
                    comment = "💰 ЗАНОС В ОБЩАК ЗАСЧИТАН (+15 баллов)! " + comment;
                } else if (bribeBonus < 0) {
                    comment = "💩 ПОЗОРНЫЙ ПОДКУП ДЕШЁВКОЙ (-15 баллов)! " + comment;
                }
                if (tabooViolated && tabooWord != null && !tabooWord.isBlank()) {
                    comment = "⚠ КОСЯК! Сказал запретное слово «" + tabooWord.toUpperCase(Locale.ROOT) + "» (-25 баллов)! " + comment;
                }

                String reaction = verdictJson.has("mob_reaction")
                        ? verdictJson.get("mob_reaction").getAsString()
                        : (win ? "Всё-всё, братан, рамсы попутал, съёбываю..." : "Слабовато кукарекаешь, держи в ебало!");

                List<String> parsedDiss = new ArrayList<>();
                if (verdictJson.has("next_mob_diss") && verdictJson.get("next_mob_diss").isJsonArray()) {
                    for (JsonElement el : verdictJson.getAsJsonArray("next_mob_diss")) {
                        String s = el.getAsString().trim();
                        if (!s.isEmpty()) parsedDiss.add(s);
                    }
                }
                List<String> nextDiss = parsedDiss.isEmpty()
                        ? List.of(
                                "Ты думаешь, этими словами меня пробил, фраер?!",
                                "Я тебя насквозь вижу, аргументы у тебя дырявые, блядь!",
                                "Давай по существу отвечай, пока я тебя не зарыл!"
                        )
                        : parsedDiss;

                List<String> parsedWords = new ArrayList<>();
                if (verdictJson.has("next_prompt_words") && verdictJson.get("next_prompt_words").isJsonArray()) {
                    for (JsonElement el : verdictJson.getAsJsonArray("next_prompt_words")) {
                        String w = el.getAsString().trim();
                        if (!w.isEmpty()) parsedWords.add(w);
                    }
                }
                Set<String> prevLower = new HashSet<>();
                if (currentWords != null) {
                    for (String cw : currentWords) prevLower.add(cw.toLowerCase(Locale.ROOT).trim());
                }
                parsedWords.removeIf(w -> prevLower.contains(w.toLowerCase(Locale.ROOT).trim()));
                if (parsedWords.size() < 4) {
                    List<String> extra = BazarDictionary.pickFreshWords(null, 2, prevLower, 4 - parsedWords.size());
                    for (String ex : extra) {
                        if (!parsedWords.contains(ex)) parsedWords.add(ex);
                    }
                }
                List<String> nextWords = parsedWords;

                return new JudgeVerdict(win, score, tabooViolated, used, transcript, bestPunch, comment, reaction, nextDiss, nextWords);

            } catch (Exception e) {
                BazarMod.LOGGER.error("Failed to call Gemini API", e);
                String detail = e.getMessage() != null ? (e.getClass().getSimpleName() + ": " + e.getMessage()) : e.getClass().getSimpleName();
                return new JudgeVerdict(
                        false,
                        0,
                        false,
                        List.of(),
                        fallbackTranscriptOrNull != null ? fallbackTranscriptOrNull : "[Ошибка запроса]",
                        "Сбой связи",
                        "Сбой связи со Смотрящим (" + detail + "). Проверь интернет или прокси!",
                        "Технические шоколадки, братан!",
                        List.of("Связь лагает, но я всё ещё жду ответку!", "Поясни за базар по новой!", "Не сливайся!"),
                        BazarDictionary.pickFreshWords(null, 2, currentWords, 4)
                );
            }
        });
    }

    private static JudgeVerdict buildFallbackVerdict(BazarConfig cfg, int threshold, String mobName, List<String> words, String tabooWord, String typedTextOrNull) {
        if (!cfg.mockMode) {
            return new JudgeVerdict(
                    false,
                    0,
                    false,
                    List.of(),
                    typedTextOrNull != null ? "[Чат] " + typedTextOrNull : "[API ключ не задан]",
                    "Нет ключа",
                    "Не задан api_key! Нажми [K] в игре и впиши ключ Gemini (или включи тестовый режим).",
                    "Без ключа базар не принимается, фраер!",
                    List.of("Вставь API ключ в настройках [K], фраер!"),
                    words
            );
        }
        int score = 48 + new Random().nextInt(45);
        boolean tabooViolated = false;
        if (tabooWord != null && !tabooWord.isBlank() && typedTextOrNull != null
                && typedTextOrNull.toLowerCase(Locale.ROOT).contains(tabooWord.toLowerCase(Locale.ROOT))) {
            tabooViolated = true;
            score = Math.max(10, score - 25);
        }
        boolean win = score >= threshold;
        List<String> used = words.isEmpty() ? List.of() : words.subList(0, Math.min(2, words.size()));
        String transcript = typedTextOrNull != null
                ? "[Чат] " + typedTextOrNull
                : "[Тестовый режим — голос не отправлялся в API]";
        List<String> nextDiss = List.of(
                "Ого, дерзко задвигаешь, но " + mobName + " так просто не сдаётся, бля!",
                "На словах ты лев толстой, а на деле щас проверим!",
                "Отвечай на второй заход, если духу хватит!"
        );
        return new JudgeVerdict(
                win,
                score,
                tabooViolated,
                used,
                transcript,
                typedTextOrNull != null ? "«" + typedTextOrNull + "»" : "«Поясни за свой биом, бля, пока я тут порядок не навёл!»",
                "[ТЕСТ] Раунд плотный, слова вплёл по красоте, предъяву отбил чётко.",
                win ? "Всё-всё, понял, ухожу без вопросов..." : "Не вывез ты базар, сука, держи леща!",
                nextDiss,
                BazarDictionary.pickFreshWords(null, 2, words, 4)
        );
    }

    private static String detectMobWeakSpot(String mobTypeKey, String mobName, String lowerSpeech) {
        String key = (mobTypeKey == null ? "" : mobTypeKey).toLowerCase(Locale.ROOT);
        String name = (mobName == null ? "" : mobName).toLowerCase(Locale.ROOT);

        if (key.contains("creeper") || name.contains("крипер") || name.contains("тротил")) {
            if (containsAny(lowerSpeech, "кот", "кошк", "оцелот", "зажигалк", "огнив", "порох")) {
                return "страх котов и зажигалки";
            }
        }
        if (key.contains("enderman") || name.contains("эндер") || name.contains("смотрящий")) {
            if (containsAny(lowerSpeech, "вод", "дожд", "тыкв", "луж", "ведр")) {
                return "водобоязнь и тыква";
            }
        }
        if (key.contains("skeleton") || key.contains("stray") || name.contains("скелет") || name.contains("костляв")) {
            if (containsAny(lowerSpeech, "волк", "собак", "кост", "щит", "солнц")) {
                return "страх волков и солнца";
            }
        }
        if (key.contains("zombie") || key.contains("husk") || key.contains("drowned") || name.contains("зомби") || name.contains("пахан")) {
            if (containsAny(lowerSpeech, "солнц", "рассвет", "золот", "яблок", "леч", "мозг")) {
                return "солнце и лечение";
            }
        }
        if (key.contains("piglin") || name.contains("пиглин") || name.contains("барыга")) {
            if (containsAny(lowerSpeech, "зомби", "тряс", "верхн", "золот", "свин")) {
                return "зомбификация и жадность до золота";
            }
        }
        if (key.contains("blaze") || key.contains("magma") || name.contains("ифрит") || name.contains("огнен")) {
            if (containsAny(lowerSpeech, "снеж", "вод", "холод", "лёд", "лед", "огнестойк")) {
                return "снежки и ледяная вода";
            }
        }
        if (key.contains("spider") || name.contains("паук") || name.contains("восьмилап")) {
            if (containsAny(lowerSpeech, "тапок", "тапк", "членистоног", "дихлофос", "утр")) {
                return "тапок и бич членистоногих";
            }
        }
        if (key.contains("witch") || name.contains("ведьм") || name.contains("бабк")) {
            if (containsAny(lowerSpeech, "молок", "коров", "бородавк", "нос")) {
                return "ведро молока против зелий";
            }
        }
        if (key.contains("villager") || name.contains("жител") || name.contains("носат")) {
            if (containsAny(lowerSpeech, "рейд", "разбойник", "изумруд", "налог", "зомби")) {
                return "угроза рейда и налоги";
            }
        }
        if (key.contains("iron_golem") || name.contains("голем") || name.contains("вышибал")) {
            if (containsAny(lowerSpeech, "три блок", "столб", "лав", "ржав", "мак")) {
                return "три блока вверх";
            }
        }
        if (key.contains("warden") || name.contains("варден") || name.contains("хранител") || name.contains("палач")) {
            if (containsAny(lowerSpeech, "шерст", "шифт", "слеп", "глух", "краст")) {
                return "шерсть и полная слепота";
            }
        }
        return null;
    }

    private static boolean containsAny(String text, String... roots) {
        for (String r : roots) {
            if (text.contains(r)) return true;
        }
        return false;
    }

    private static String applyT9AutocorrectIfNeeded(String transcript) {
        if (transcript == null || transcript.isBlank()) return transcript;
        Map<String, String> t9Map = Map.of(
                "авторитет", "паштет",
                "базар", "банан",
                "поясни", "понюхай",
                "уважение", "увлажнение",
                "фраер", "фрау",
                "район", "батон",
                "понятиям", "пельменям",
                "братан", "баклажан"
        );
        String result = transcript;
        int replacements = 0;
        for (Map.Entry<String, String> entry : t9Map.entrySet()) {
            if (result.toLowerCase(Locale.ROOT).contains(entry.getKey())) {
                result = result.replaceAll("(?i)" + entry.getKey(), entry.getValue() + " [T9]");
                replacements++;
                if (replacements >= 2) break;
            }
        }
        return result;
    }

    private static String repairTruncatedJson(String raw) {
        if (raw == null || raw.isBlank()) return "{}";
        String s = raw.trim();
        int firstBrace = s.indexOf('{');
        if (firstBrace > 0) {
            s = s.substring(firstBrace);
        }

        boolean inString = false;
        boolean escaped = false;
        Deque<Character> stack = new ArrayDeque<>();

        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (inString) {
                if (escaped) {
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    inString = false;
                }
            } else {
                if (c == '"') {
                    inString = true;
                } else if (c == '{') {
                    stack.push('}');
                } else if (c == '[') {
                    stack.push(']');
                } else if ((c == '}' || c == ']') && !stack.isEmpty() && stack.peek() == c) {
                    stack.pop();
                }
            }
        }

        StringBuilder sb = new StringBuilder(s);
        if (escaped) {
            sb.setLength(sb.length() - 1);
        }
        if (inString) {
            sb.append('"');
        }
        // Remove trailing comma or colon before closing brackets
        while (sb.length() > 0) {
            char last = sb.charAt(sb.length() - 1);
            if (last == ',' || last == ':' || Character.isWhitespace(last)) {
                sb.setLength(sb.length() - 1);
            } else {
                break;
            }
        }
        while (!stack.isEmpty()) {
            sb.append(stack.pop());
        }
        return sb.toString();
    }

    private static String stripMarkdownFences(String text) {
        String trimmed = text.trim();
        if (trimmed.startsWith("```")) {
            int firstNewline = trimmed.indexOf('\n');
            if (firstNewline > 0) {
                trimmed = trimmed.substring(firstNewline + 1);
            }
            if (trimmed.endsWith("```")) {
                trimmed = trimmed.substring(0, trimmed.length() - 3);
            }
        }
        return trimmed.trim();
    }
}
