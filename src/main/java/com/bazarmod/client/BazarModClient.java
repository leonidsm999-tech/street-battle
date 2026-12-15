package com.bazarmod.client;

import com.bazarmod.BazarConfig;
import com.bazarmod.BazarNetworking;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.message.v1.ClientSendMessageEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.ingame.InventoryScreen;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.text.OrderedText;
import net.minecraft.text.Text;
import org.lwjgl.glfw.GLFW;

import java.util.*;

public class BazarModClient implements ClientModInitializer {
    private static KeyBinding joinBattleKey;
    private static KeyBinding smokeBreakKey;
    private static KeyBinding openConfigKey;
    private static KeyBinding openHistoryKey;
    private static KeyBinding switchRingtoneKey;
    private static KeyBinding rejectCallKey;
    private static BattleMusicSoundInstance activeMusic;

    private enum BattlePhase {
        NONE,
        VS_INTRO,
        MOB_ROUND,
        PLAYER_ROUND,
        EVALUATING,
        VERDICT
    }

    private static BattlePhase phase = BattlePhase.NONE;
    private static UUID activeShowdownId = null;
    private static int activeMobEntityId = -1;
    private static String currentMobName = "";
    private static String currentMobNickname = "";
    private static String currentTierBadge = "ДВОРОВЫЙ";
    private static List<String> currentMobDissLines = List.of();
    private static List<String> currentWords = List.of();
    private static int playerTurnDurationSec = 15;

    // Multi-round, Duo, Street Rules & Player State
    private static int currentRound = 1;
    private static int maxRounds = 2;
    private static boolean isDuo = false;
    private static String partnerName = "";
    private static boolean isMyTurn = true;
    private static String interRoundJudgeNote = "";

    private static String currentRuleId = "NORMAL";
    private static String currentRuleTitle = "";
    private static String currentTabooWord = "";
    private static String playerStateTag = "NORMAL";
    private static String playerStateLabel = "";

    private static String nudgeBannerText = "";
    private static long nudgeBannerExpireMs = 0L;

    // Prominent visual Event Toast Card (Nokia 3310 style)
    private static String eventToastTitle = "";
    private static String eventToastBody = "";
    private static int eventToastAccent = 0xFFFFD54F;
    private static long eventToastStartMs = 0L;
    private static long eventToastExpireMs = 0L;

    private static void triggerEventToast(String title, String body, int accentColor, long durationMs) {
        long now = System.currentTimeMillis();
        eventToastTitle = title == null ? "" : title;
        eventToastBody = body == null ? "" : body;
        eventToastAccent = accentColor;
        eventToastStartMs = now;
        eventToastExpireMs = now + durationMs;
    }

    private static void triggerEventFromText(String rawText) {
        if (rawText == null || rawText.isBlank()) return;
        String clean = stripFormattingCodes(rawText);
        if (clean.contains("ОБЛАВА")) {
            triggerEventToast("🚨 ОБЛАВА НА РАЙОНЕ!", clean, 0xFFFF5252, 4600L);
        } else if (clean.contains("крыша") || clean.contains("Крыша")) {
            triggerEventToast("🛡 КРЫША ВПИСАЛАСЬ!", clean, 0xFF55FFFF, 4200L);
        } else if (clean.contains("Занос в общак")) {
            triggerEventToast("💰 ЗАНОС В ОБЩАК (+15)", clean, 0xFF69F0AE, 3800L);
        } else if (clean.contains("Позорная взятка")) {
            triggerEventToast("💩 ПОЗОРНАЯ ВЗЯТКА (-15)", clean, 0xFFFF5252, 4000L);
        } else if (clean.contains("перекур")) {
            triggerEventToast("🚬 ПЕРЕКУР НА ТОЧКЕ (+8%)", clean, 0xFF81C784, 3200L);
        } else if (clean.contains("Звонок от") || clean.contains("Вызов от")) {
            triggerEventToast("☎ ВХОДЯЩИЙ ВЫЗОВ NOKIA", clean, 0xFFFFAB40, 3400L);
        } else if (clean.startsWith("🗣")) {
            boolean negative = clean.contains("Фууу") || clean.contains("Слабовато") || clean.contains("закапывает");
            triggerEventToast(negative ? "👎 ТОЛПА ОСВИСТЫВАЕТ" : "🔥 ТОЛПА ТОПИТ ЗА ТЕБЯ", clean.substring(1).trim(), negative ? 0xFFFF6E40 : 0xFF69F0AE, 3200L);
        } else {
            triggerEventToast("⚡ СОБЫТИЕ НА СТРЕЛКЕ", clean, 0xFFFFD54F, 3500L);
        }
    }

    private static void triggerRuleEventToast(String ruleId, String ruleTitle, String tabooWord) {
        if (ruleId == null || "NORMAL".equals(ruleId) || ruleTitle == null || ruleTitle.isBlank()) return;
        switch (ruleId) {
            case "BLITZ" -> triggerEventToast("⚡ ОСОБОЕ ПРАВИЛО: БЛИЦ!", "Всего 7 секунд на ответ • Множитель шкалы x1.5!", 0xFFFFD54F, 4200L);
            case "TABOO" -> triggerEventToast("🚫 ЗАПРЕТНОЕ СЛОВО (ТАБУ)!", "НЕ ГОВОРИ «" + tabooWord.toUpperCase(Locale.ROOT) + "» — иначе штраф -25 баллов!", 0xFFFF5252, 4500L);
            case "T9_GLITCH" -> triggerEventToast("📱 СЛОМАННЫЙ ТЕЛЕФОН (T9)!", "Nokia коверкает слова в СМС — моб будет угорать!", 0xFF40C4FF, 4300L);
            case "FREESTYLE" -> triggerEventToast("🎤 ЧИСТЫЙ ФРИСТАЙЛ!", "Суфлёр отключён — импровизируй без подсказок!", 0xFFB388FF, 4000L);
            case "GEAR_ROAST" -> triggerEventToast("👕 СПРОС ЗА ШМОТ!", "Моб придрался к твоей броне и луту — отбей наезд!", 0xFFFFAB40, 4200L);
            default -> triggerEventToast("⚡ ПРАВИЛО РАУНДА", stripFormattingCodes(ruleTitle), 0xFFFFD54F, 3800L);
        }
    }

    private static int mobCurWins = 0;
    private static int mobReqWins = 3;
    private static String playerRank = "Новичок на районе";
    private static int playerXp = 0;

    private static long phaseStartMs = 0L;
    private static long phaseEndMs = 0L;
    private static boolean micRecordingStarted = false;

    private static float spectatorSupportBase = 0.50f;
    private static long lastSupportTickMs = 0L;

    private static UUID pendingInviteId = null;
    private static String pendingInviteText = "";
    private static long inviteExpireMs = 0L;

    private static BazarNetworking.ShowdownResultPayload lastVerdict = null;

    // Mid-battle incoming distracting call state ("Мама / Брательник звонит")
    private static boolean incomingCallPendingForTurn = false;
    private static String incomingCallCaller = "";
    private static boolean incomingCallActive = false;
    private static long incomingCallDeadlineMs = 0L;

    public static boolean isBattleHudActive() {
        return phase == BattlePhase.VS_INTRO
                || phase == BattlePhase.MOB_ROUND
                || phase == BattlePhase.PLAYER_ROUND
                || phase == BattlePhase.EVALUATING
                || (phase == BattlePhase.VERDICT && lastVerdict != null);
    }

    public static boolean shouldHideChatHud() {
        if (!isBattleHudActive()) return false;
        MinecraftClient mc = MinecraftClient.getInstance();
        return mc == null || mc.currentScreen == null;
    }

    @Override
    public void onInitializeClient() {
        joinBattleKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.bazarmod.join_battle",
                InputUtil.Type.KEYSYM,
                GLFW.GLFW_KEY_G,
                "category.bazarmod"
        ));

        smokeBreakKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.bazarmod.smoke_break",
                InputUtil.Type.KEYSYM,
                GLFW.GLFW_KEY_X,
                "category.bazarmod"
        ));

        openConfigKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.bazarmod.open_config",
                InputUtil.Type.KEYSYM,
                GLFW.GLFW_KEY_K,
                "category.bazarmod"
        ));

        openHistoryKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.bazarmod.open_history",
                InputUtil.Type.KEYSYM,
                GLFW.GLFW_KEY_H,
                "category.bazarmod"
        ));

        switchRingtoneKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.bazarmod.switch_ringtone",
                InputUtil.Type.KEYSYM,
                GLFW.GLFW_KEY_M,
                "category.bazarmod"
        ));

        rejectCallKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.bazarmod.reject_call",
                InputUtil.Type.KEYSYM,
                GLFW.GLFW_KEY_N,
                "category.bazarmod"
        ));

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (openConfigKey.wasPressed()) {
                if (client.currentScreen == null) {
                    client.setScreen(new BazarConfigScreen(null));
                }
            }

            while (openHistoryKey.wasPressed()) {
                if (client.currentScreen == null) {
                    client.setScreen(new BazarHistoryScreen(null));
                }
            }

            while (joinBattleKey.wasPressed()) {
                if (pendingInviteId != null && System.currentTimeMillis() < inviteExpireMs) {
                    ClientPlayNetworking.send(new BazarNetworking.JoinShowdownPayload(pendingInviteId));
                    pendingInviteId = null;
                }
            }

            while (smokeBreakKey.wasPressed()) {
                if ((phase == BattlePhase.MOB_ROUND || phase == BattlePhase.PLAYER_ROUND) && activeShowdownId != null) {
                    ClientPlayNetworking.send(new BazarNetworking.SmokeBreakPayload(activeShowdownId));
                }
            }

            while (switchRingtoneKey.wasPressed()) {
                BazarConfig cfg = BazarConfig.get();
                cfg.ringtoneId = BattleMusicSoundInstance.getNextRingtoneId(cfg.ringtoneId);
                cfg.save();
                BattleMusicSoundInstance.RingtoneOption opt = BattleMusicSoundInstance.getOption(cfg.ringtoneId);
                if (activeMusic != null) {
                    startBattleMusic(client);
                } else {
                    BattleMusicSoundInstance.playPreview(client, cfg.ringtoneId);
                }
                if (client.player != null) {
                    client.player.sendMessage(Text.literal("♪ Мелодия Nokia 3310: §a" + opt.displayName()), true);
                }
            }

            long now = System.currentTimeMillis();

            if (phase == BattlePhase.VS_INTRO && now >= phaseEndMs) {
                startMobRoundPhase();
            }

            while (rejectCallKey.wasPressed()) {
                if (incomingCallActive) {
                    incomingCallActive = false;
                    incomingCallPendingForTurn = false;
                    BattleMusicSoundInstance.stopIncomingCallRingtone(client);
                    nudgeBannerText = "📵 Вызов от «" + incomingCallCaller + "» сброшен вовремя!";
                    nudgeBannerExpireMs = System.currentTimeMillis() + 2500L;
                    triggerEventToast("📵 ВЫЗОВ СБРОШЕН!", "Ты вовремя отбил звонок от «" + incomingCallCaller + "»", 0xFF69F0AE, 2600L);
                    client.getSoundManager().play(net.minecraft.client.sound.PositionedSoundInstance.master(
                            net.minecraft.sound.SoundEvents.UI_BUTTON_CLICK.value(), 1.2f, 0.8f));
                }
            }

            if (phase == BattlePhase.MOB_ROUND && now >= phaseEndMs && !micRecordingStarted) {
                startPlayerRoundPhase(client);
            }

            // Trigger pending incoming call 1.5s after player's speaking turn starts + play Nokia 3310 ringtone!
            if (phase == BattlePhase.PLAYER_ROUND && isMyTurn && incomingCallPendingForTurn && (now - phaseStartMs) >= 1500L) {
                incomingCallPendingForTurn = false;
                incomingCallActive = true;
                incomingCallDeadlineMs = now + 3200L;
                BattleMusicSoundInstance.playIncomingCallRingtone(client);
            }

            if (incomingCallActive) {
                if (phase != BattlePhase.PLAYER_ROUND) {
                    incomingCallActive = false;
                    BattleMusicSoundInstance.stopIncomingCallRingtone(client);
                } else if (now >= incomingCallDeadlineMs) {
                    incomingCallActive = false;
                    BattleMusicSoundInstance.stopIncomingCallRingtone(client);
                    if (activeShowdownId != null) {
                        ClientPlayNetworking.send(new BazarNetworking.CallMissedPayload(activeShowdownId, incomingCallCaller));
                    }
                }
            }
        });

        ClientSendMessageEvents.ALLOW_CHAT.register(message -> {
            if ((phase == BattlePhase.MOB_ROUND || phase == BattlePhase.PLAYER_ROUND) && activeShowdownId != null) {
                if (!isMyTurn) {
                    return true;
                }
                String trimmed = message == null ? "" : message.trim();
                if (!trimmed.isEmpty()) {
                    MicrophoneRecorder.cancel();
                    micRecordingStarted = true;
                    phase = BattlePhase.EVALUATING;
                    phaseStartMs = System.currentTimeMillis();
                    phaseEndMs = phaseStartMs + 70000L;
                    MinecraftClient mc = MinecraftClient.getInstance();
                    stopBattleMusic(mc);
                    ClientPlayNetworking.send(new BazarNetworking.SubmitTextPayload(activeShowdownId, trimmed));
                    return false;
                }
            }
            return true;
        });

        ClientPlayNetworking.registerGlobalReceiver(BazarNetworking.StartShowdownPayload.ID, (payload, context) -> {
            MinecraftClient client = context.client();
            client.execute(() -> {
                activeShowdownId = payload.showdownId();
                activeMobEntityId = payload.mobEntityId();
                currentMobName = payload.mobName();
                currentMobNickname = payload.mobStreetNickname();
                currentTierBadge = payload.tierBadge();
                currentMobDissLines = payload.mobDissLines().isEmpty()
                        ? List.of("Поясни за свой базар, фраер!")
                        : payload.mobDissLines();
                currentWords = payload.promptWords();
                playerTurnDurationSec = payload.durationSec();
                currentRound = payload.roundNumber();
                maxRounds = payload.maxRounds();
                spectatorSupportBase = payload.supportGauge();
                isDuo = payload.isDuo();
                partnerName = payload.partnerName();
                isMyTurn = payload.isMyTurn();
                currentRuleId = payload.ruleId();
                currentRuleTitle = payload.ruleTitle();
                currentTabooWord = payload.tabooWord();
                triggerRuleEventToast(currentRuleId, currentRuleTitle, currentTabooWord);
                playerStateTag = payload.playerStateTag();
                playerStateLabel = payload.playerStateLabel();
                interRoundJudgeNote = "";
                nudgeBannerText = "";
                eventToastExpireMs = 0L;
                triggerRuleEventToast(currentRuleId, currentRuleTitle, currentTabooWord);

                mobCurWins = payload.mobCurrentWins();
                mobReqWins = payload.mobRequiredWins();
                playerRank = payload.playerRank();
                playerXp = payload.playerXp();

                lastVerdict = null;
                incomingCallActive = false;
                incomingCallPendingForTurn = false;
                micRecordingStarted = false;
                lastSupportTickMs = System.currentTimeMillis();

                startBattleMusic(client);

                long now = System.currentTimeMillis();
                phase = BattlePhase.VS_INTRO;
                phaseStartMs = now;
                phaseEndMs = now + 2800L;
            });
        });

        ClientPlayNetworking.registerGlobalReceiver(BazarNetworking.RoundUpdatePayload.ID, (payload, context) -> {
            MinecraftClient client = context.client();
            client.execute(() -> {
                if (!payload.showdownId().equals(activeShowdownId)) return;

                MicrophoneRecorder.cancel();
                currentRound = payload.nextRound();
                maxRounds = payload.maxRounds();
                spectatorSupportBase = payload.newSupportGauge();
                currentMobNickname = payload.newMobNickname();
                currentTierBadge = payload.newTierBadge();
                currentMobDissLines = payload.nextMobDissLines().isEmpty()
                        ? List.of("Думаешь, вывез? Давай второй заход, фраер!")
                        : payload.nextMobDissLines();
                currentWords = payload.nextPromptWords();
                playerTurnDurationSec = payload.durationSec();
                isMyTurn = payload.isMyTurn();
                currentRuleId = payload.ruleId();
                currentRuleTitle = payload.ruleTitle();
                currentTabooWord = payload.tabooWord();
                interRoundJudgeNote = "⚖ Раунд " + (currentRound - 1) + " (" + payload.lastRoundScore() + "/100): " + payload.roundJudgeComment();

                micRecordingStarted = false;
                lastSupportTickMs = System.currentTimeMillis();

                startBattleMusic(client);
                startMobRoundPhase();
            });
        });

        ClientPlayNetworking.registerGlobalReceiver(BazarNetworking.SupportNudgePayload.ID, (payload, context) -> {
            context.client().execute(() -> {
                if (payload.showdownId().equals(activeShowdownId)) {
                    spectatorSupportBase = payload.newSupportGauge();
                    nudgeBannerText = payload.bannerText();
                    nudgeBannerExpireMs = System.currentTimeMillis() + 3500L;
                    triggerEventFromText(payload.bannerText());
                }
            });
        });

        ClientPlayNetworking.registerGlobalReceiver(BazarNetworking.InviteFriendPayload.ID, (payload, context) -> {
            context.client().execute(() -> {
                pendingInviteId = payload.showdownId();
                pendingInviteText = "Кент " + payload.friendName() + " забился с [" + payload.mobName() + "]! Нажми [G], чтобы вписаться!";
                inviteExpireMs = System.currentTimeMillis() + 10000L;
            });
        });

        ClientPlayNetworking.registerGlobalReceiver(BazarNetworking.ShowdownResultPayload.ID, (payload, context) -> {
            MinecraftClient client = context.client();
            client.execute(() -> {
                MicrophoneRecorder.cancel();
                stopBattleMusic(client);
                lastVerdict = payload;
                playerRank = payload.rankTitle();
                playerXp = payload.totalXp();
                mobCurWins = payload.mobWinsAfter();
                mobReqWins = payload.mobWinsRequired();
                spectatorSupportBase = payload.finalSupportGauge();

                BattleHistoryManager.BattleRecord rec = new BattleHistoryManager.BattleRecord();
                rec.mobName = currentMobNickname + " (" + currentMobName + ")";
                rec.mobDissLines = new ArrayList<>(currentMobDissLines);
                rec.promptWords = new ArrayList<>(payload.promptWords());
                rec.usedWords = new ArrayList<>(payload.usedWords());
                rec.playerTranscript = payload.playerTranscript();
                rec.bestPunch = payload.bestPunch();
                rec.judgeComment = payload.judgeComment();
                rec.mobReaction = payload.mobReaction();
                rec.win = payload.win();
                rec.score = payload.score();
                rec.xpGained = payload.xpGained();
                rec.rankTitle = payload.rankTitle();
                BattleHistoryManager.addRecord(rec);

                phase = BattlePhase.VERDICT;
                phaseStartMs = System.currentTimeMillis();
                phaseEndMs = phaseStartMs + 11000L;
            });
        });

        ClientPlayNetworking.registerGlobalReceiver(BazarNetworking.StopMusicPayload.ID, (payload, context) -> {
            MinecraftClient client = context.client();
            client.execute(() -> {
                stopBattleMusic(client);
                if (phase == BattlePhase.MOB_ROUND || phase == BattlePhase.PLAYER_ROUND) {
                    phase = BattlePhase.EVALUATING;
                    phaseStartMs = System.currentTimeMillis();
                    phaseEndMs = phaseStartMs + 70000L;
                }
            });
        });

        ClientPlayNetworking.registerGlobalReceiver(BazarNetworking.OpenScreenPayload.ID, (payload, context) -> {
            MinecraftClient client = context.client();
            client.execute(() -> {
                if ("history".equalsIgnoreCase(payload.screenName())) {
                    client.setScreen(new BazarHistoryScreen(client.currentScreen));
                } else {
                    client.setScreen(new BazarConfigScreen(client.currentScreen));
                }
            });
        });

        ClientPlayNetworking.registerGlobalReceiver(BazarNetworking.IncomingCallPayload.ID, (payload, context) -> {
            context.client().execute(() -> {
                if (payload.showdownId().equals(activeShowdownId)) {
                    incomingCallCaller = payload.callerName();
                    incomingCallPendingForTurn = true;
                    incomingCallActive = false;
                }
            });
        });

        HudRenderCallback.EVENT.register((drawContext, tickCounter) -> renderBattleHud(drawContext));
    }

    private static void startMobRoundPhase() {
        long now = System.currentTimeMillis();
        long mobRoundMs = Math.max(7000L, currentMobDissLines.size() * 2600L);
        phase = BattlePhase.MOB_ROUND;
        phaseStartMs = now;
        phaseEndMs = now + mobRoundMs;
    }

    private static void startPlayerRoundPhase(MinecraftClient client) {
        micRecordingStarted = true;
        long now = System.currentTimeMillis();
        phase = BattlePhase.PLAYER_ROUND;
        phaseStartMs = now;
        phaseEndMs = now + (playerTurnDurationSec * 1000L);

        if (!isMyTurn) {
            return;
        }

        UUID sessionId = activeShowdownId;
        MicrophoneRecorder.recordAsync(playerTurnDurationSec, wavBytes -> {
            client.execute(() -> {
                if (phase == BattlePhase.PLAYER_ROUND) {
                    phase = BattlePhase.EVALUATING;
                    phaseStartMs = System.currentTimeMillis();
                    phaseEndMs = phaseStartMs + 70000L;
                }
                stopBattleMusic(client);
                if (sessionId != null) {
                    ClientPlayNetworking.send(new BazarNetworking.SubmitAudioPayload(sessionId, wavBytes));
                }
            });
        });
    }

    private static void startBattleMusic(MinecraftClient client) {
        stopBattleMusic(client);
        BattleMusicSoundInstance.stopPreview(client);
        String toneId = BazarConfig.get().ringtoneId;
        if ("silent".equals(toneId)) {
            return;
        }
        activeMusic = new BattleMusicSoundInstance(toneId);
        client.getSoundManager().play(activeMusic);
    }

    private static void stopBattleMusic(MinecraftClient client) {
        BattleMusicSoundInstance.stopIncomingCallRingtone(client);
        if (activeMusic != null) {
            activeMusic.stopMusic();
            client.getSoundManager().stop(activeMusic);
            activeMusic = null;
        }
    }


    // =========================================================================
    // NOKIA 3310 AUTHENTIC RETRO LCD THEME PALETTE & HELPERS
    // =========================================================================
    private static final int NOKIA_CASING_DARK  = 0xFF1E2430;
    private static final int NOKIA_CASING_EDGE  = 0xFF526075;
    private static final int NOKIA_SILVER_PLATE = 0xFFA7B3C2;
    private static final int NOKIA_SILVER_SHINE = 0xFFD0DAE6;
    private static final int NOKIA_INNER_BEVEL  = 0xFF14181F;
    private static final int NOKIA_LCD_BG       = 0xEE9BBC0F;
    private static final int NOKIA_LCD_SOLID    = 0xFF9BBC0F;
    private static final int NOKIA_LCD_ALT      = 0xFF8BAC0F;
    private static final int NOKIA_LCD_GRID     = 0x22306230;
    private static final int NOKIA_INK          = 0xFF0F380F;
    private static final int NOKIA_INK_MID      = 0xFF306230;

    private static String getLiveClock() {
        return java.time.LocalTime.now().format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"));
    }

    private static void drawLcdMatrixGrid(DrawContext ctx, int x, int y, int w, int h) {
        // Subtle retro pixel-grid lines inside the green LCD screen
        for (int gy = y + 3; gy < y + h - 1; gy += 3) {
            ctx.fill(x + 1, gy, x + w - 1, gy + 1, NOKIA_LCD_GRID);
        }
    }

    private static void drawNokiaCompactFrame(DrawContext ctx, int x, int y, int w, int h, int lcdBgColor, int accentTrimColor) {
        // Outer dark blue-slate casing with stepped pixel-rounded corners
        ctx.fill(x - 3, y - 4, x + w + 3, y + h + 4, NOKIA_CASING_DARK);
        ctx.fill(x - 5, y - 2, x + w + 5, y + h + 2, NOKIA_CASING_DARK);
        ctx.drawBorder(x - 4, y - 3, w + 8, h + 6, accentTrimColor);

        // Iconic silver Nokia 3310 inner faceplate frame around the screen
        ctx.fill(x - 2, y - 2, x + w + 2, y + h + 2, NOKIA_SILVER_PLATE);
        ctx.fill(x - 2, y - 2, x + w + 2, y - 1, NOKIA_SILVER_SHINE);
        ctx.drawBorder(x - 1, y - 1, w + 2, h + 2, NOKIA_INNER_BEVEL);

        // Monochrome green-yellow LCD screen + pixel scanlines
        ctx.fill(x, y, x + w, y + h, lcdBgColor);
        drawLcdMatrixGrid(ctx, x, y, w, h);
    }

    private static void drawNokiaFullHandset(DrawContext ctx, TextRenderer tr, int x, int y, int w, int h, int lcdBgColor, int alphaSolid) {
        int a24 = (alphaSolid << 24);
        int casing = a24 | 0x1E2430;
        int casingEdge = a24 | 0x5C6B80;
        int silver = a24 | 0xA7B3C2;
        int silverLight = a24 | 0xD5DFEB;
        int innerBevel = a24 | 0x14181F;
        int ink = a24 | 0x0F380F;

        // Stepped rounded Nokia 3310 brick silhouette
        ctx.fill(x - 6, y - 18, x + w + 6, y + h + 22, casing);
        ctx.fill(x - 10, y - 14, x + w + 10, y + h + 18, casing);
        ctx.fill(x - 12, y - 8, x + w + 12, y + h + 12, casing);
        ctx.drawBorder(x - 10, y - 14, w + 20, h + 32, casingEdge);

        // Top speaker grille slots
        int cx = x + w / 2;
        for (int s = -2; s <= 2; s++) {
            ctx.fill(cx + s * 6 - 1, y - 11, cx + s * 6 + 1, y - 9, silverLight);
        }

        // Classic silver Nokia 3310 faceplate surrounding the LCD
        ctx.fill(x - 4, y - 6, x + w + 4, y + h + 4, silver);
        ctx.fill(x - 4, y - 6, x + w + 4, y - 5, silverLight);
        ctx.drawBorder(x - 4, y - 6, w + 8, h + 10, innerBevel);

        // "NOKIA" stamp above screen on the silver trim
        String brand = "NOKIA";
        ctx.drawText(tr, Text.literal(brand), cx - tr.getWidth(brand) / 2, y - 5, a24 | 0x1E2430, false);

        // Green LCD Screen
        ctx.fill(x, y + 3, x + w, y + h, lcdBgColor);
        ctx.drawBorder(x, y + 3, w, h - 3, ink);
        if (alphaSolid > 200) {
            drawLcdMatrixGrid(ctx, x, y + 3, w, h - 3);
        }

        // Bottom Nokia 3310 Navi-Key & Call/Hangup buttons on lower casing
        int keyY = y + h + 7;
        // Left green call button
        ctx.fill(x + 14, keyY + 1, x + 44, keyY + 8, a24 | 0x2E7D32);
        ctx.drawBorder(x + 14, keyY + 1, 30, 7, silverLight);
        // Center iconic wide silver/blue Navi-Key
        ctx.fill(cx - 28, keyY, cx + 28, keyY + 9, silverLight);
        ctx.drawBorder(cx - 28, keyY, 56, 9, a24 | 0x29B6F6);
        ctx.fill(cx - 10, keyY + 4, cx + 10, keyY + 5, a24 | 0x1E2430);
        // Right red end-call button
        ctx.fill(x + w - 44, keyY + 1, x + w - 14, keyY + 8, a24 | 0xC62828);
        ctx.drawBorder(x + w - 44, keyY + 1, 30, 7, silverLight);
    }

    private static void drawNokiaSignalBars(DrawContext ctx, int x, int y, int inkColor) {
        // Vertical antenna line + 4 ascending signal bars
        ctx.fill(x, y + 1, x + 1, y + 8, inkColor);
        ctx.fill(x - 1, y + 1, x + 2, y + 2, inkColor);
        for (int b = 0; b < 4; b++) {
            int barH = 2 + b * 2;
            int bx = x + 3 + b * 3;
            int by = y + (8 - barH);
            ctx.fill(bx, by, bx + 2, by + barH, inkColor);
        }
    }

    private static void drawNokiaBatteryIcon(DrawContext ctx, int x, int y, int levelBars, int inkColor) {
        ctx.drawBorder(x, y + 1, 13, 7, inkColor);
        ctx.fill(x + 13, y + 3, x + 15, y + 6, inkColor);
        for (int b = 0; b < Math.max(0, Math.min(4, levelBars)); b++) {
            int bx = x + 2 + b * 2 + (b > 1 ? 1 : 0);
            ctx.fill(bx, y + 3, bx + 2, y + 6, inkColor);
        }
    }

    private static void drawLcdText(DrawContext ctx, TextRenderer tr, String text, int x, int y, int color) {
        ctx.drawText(tr, Text.literal(text), x, y, color, false);
    }

    private static void drawLcdCentered(DrawContext ctx, TextRenderer tr, String text, int centerX, int y, int color) {
        int w = tr.getWidth(text);
        ctx.drawText(tr, Text.literal(text), centerX - w / 2, y, color, false);
    }

    private static void drawLcdCenteredOrdered(DrawContext ctx, TextRenderer tr, OrderedText text, int centerX, int y, int color) {
        int w = tr.getWidth(text);
        ctx.drawText(tr, text, centerX - w / 2, y, color, false);
    }

    private static void drawInvertedLcdTag(DrawContext ctx, TextRenderer tr, String text, int centerX, int y, int inkColor, int lcdColor) {
        int w = tr.getWidth(text) + 8;
        int h = 10;
        ctx.fill(centerX - w / 2, y - 1, centerX + w / 2, y + h - 1, inkColor);
        ctx.drawText(tr, Text.literal(text), centerX - tr.getWidth(text) / 2, y, lcdColor, false);
    }

    private static String stripFormattingCodes(String s) {
        if (s == null) return "";
        return s.replaceAll("§.", "");
    }

    private static void renderBattleHud(DrawContext ctx) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.player == null) return;
        TextRenderer tr = client.textRenderer;
        int screenW = client.getWindow().getScaledWidth();
        int screenH = client.getWindow().getScaledHeight();
        int centerX = screenW / 2;
        int centerY = screenH / 2;
        long now = System.currentTimeMillis();

        if (phase != BattlePhase.NONE && now > phaseEndMs && phase != BattlePhase.VS_INTRO && phase != BattlePhase.MOB_ROUND) {
            phase = BattlePhase.NONE;
        }

        // =========================================================================
        // 1. NOKIA 3310 RETRO "VS" CLASH INTRO SPLASH
        // =========================================================================
        if (phase == BattlePhase.VS_INTRO) {
            double totalMs = Math.max(1.0, (double) (phaseEndMs - phaseStartMs));
            double t = Math.max(0.0, Math.min(1.0, (now - phaseStartMs) / totalMs));

            double slideProg = Math.min(1.0, t / 0.24);
            double easeOut = 1.0 - Math.pow(1.0 - slideProg, 3.0);
            double fadeOut = t > 0.85 ? Math.max(0.0, 1.0 - (t - 0.85) / 0.15) : 1.0;

            int alphaBg = (int) (0xE8 * fadeOut);
            int alphaSolid = (int) (0xFF * fadeOut);
            if (alphaSolid <= 4) return;

            int leftEdge = (int) (-centerX * (1.0 - easeOut));
            int rightEdge = (int) (centerX + centerX * (1.0 - easeOut));

            // Dual dark-slate curtain slam
            ctx.fill(leftEdge, 0, leftEdge + centerX, screenH, (alphaBg << 24) | 0x161B24);
            ctx.fill(rightEdge, 0, rightEdge + centerX + 2, screenH, (alphaBg << 24) | 0x1E222B);

            // Retro green LCD flash on impact
            if (t >= 0.22 && t <= 0.34) {
                double flashAlpha = (1.0 - (t - 0.22) / 0.12) * 0.38;
                int fa = (int) (255 * flashAlpha);
                ctx.fill(0, 0, screenW, screenH, (fa << 24) | 0x9BBC0F);
            }

            // Full Nokia 3310 Handset Frame
            int phoneW = Math.min(screenW - 36, 412);
            int phoneH = Math.min(screenH - 46, 182);
            int px = centerX - phoneW / 2;
            int py = centerY - phoneH / 2 - 2;

            int lcdColor = (alphaSolid << 24) | 0x9BBC0F;
            int lcdAltColor = (alphaSolid << 24) | 0x8BAC0F;
            int inkColor = (alphaSolid << 24) | 0x0F380F;
            int midInkColor = (alphaSolid << 24) | 0x306230;

            drawNokiaFullHandset(ctx, tr, px, py, phoneW, phoneH, lcdColor, alphaSolid);

            // LCD Top Status Bar (Signal + BAZAR-GSM + Live Clock + Battery)
            int lcdTop = py + 3;
            drawNokiaSignalBars(ctx, px + 6, lcdTop + 2, inkColor);
            drawLcdText(ctx, tr, "BAZAR-GSM", px + 23, lcdTop + 2, inkColor);
            String clockStr = getLiveClock();
            drawLcdText(ctx, tr, clockStr, px + phoneW - 22 - tr.getWidth(clockStr), lcdTop + 2, inkColor);
            drawNokiaBatteryIcon(ctx, px + phoneW - 19, lcdTop + 2, 4, inkColor);
            ctx.fill(px + 3, lcdTop + 12, px + phoneW - 3, lcdTop + 13, inkColor);

            // Incoming Call Header Banner
            boolean ringBlink = ((now / 220L) % 2L) == 0L;
            String ringBanner = (ringBlink ? "(( ☎ )) " : "   ☎    ") + "ВХОДЯЩАЯ СТРЕЛКА • РАУНДОВ: " + maxRounds;
            drawLcdCentered(ctx, tr, ringBanner, centerX, lcdTop + 16, inkColor);
            ctx.fill(px + 3, lcdTop + 26, px + phoneW - 3, lcdTop + 27, midInkColor);

            // Fighter Cards sliding in from left & right
            int slideOffsetLeft = (int) (-85 * (1.0 - easeOut));
            int slideOffsetRight = (int) (85 * (1.0 - easeOut));

            int cardW = (phoneW - 58) / 2;
            int cardH = phoneH - 48;
            int leftCardX = px + 8 + slideOffsetLeft;
            int rightCardX = px + phoneW - 8 - cardW + slideOffsetRight;
            int cardsY = lcdTop + 30;

            // --- LEFT FIGHTER (PLAYER) ---
            ctx.fill(leftCardX, cardsY, leftCardX + cardW, cardsY + cardH, lcdAltColor);
            ctx.drawBorder(leftCardX, cardsY, cardW, cardH, inkColor);
            // Inverted dark LCD header bar on card
            ctx.fill(leftCardX, cardsY, leftCardX + cardW, cardsY + 10, inkColor);
            drawLcdCentered(ctx, tr, isDuo ? "1. ДУО-БРАТВА" : "1. ТЫ НА РАЙОНЕ", leftCardX + cardW / 2, cardsY + 1, lcdColor);

            int pPortSize = Math.min(48, cardH - 38);
            int pPortX = leftCardX + (cardW - pPortSize) / 2;
            int pPortY = cardsY + 13;
            ctx.fill(pPortX, pPortY, pPortX + pPortSize, pPortY + pPortSize, lcdColor);
            ctx.drawBorder(pPortX - 1, pPortY - 1, pPortSize + 2, pPortSize + 2, inkColor);
            if (fadeOut > 0.5) {
                renderEntityPortrait(ctx, pPortX, pPortY, pPortX + pPortSize, pPortY + pPortSize, client.player, true);
            }

            String playerName = client.player.getName().getString();
            String teamLabel = isDuo ? (playerName + " + " + partnerName) : playerName;
            if (tr.getWidth(teamLabel) > cardW - 6) {
                teamLabel = playerName + " [ДУО]";
            }
            drawLcdCentered(ctx, tr, teamLabel, leftCardX + cardW / 2, pPortY + pPortSize + 3, inkColor);
            String subTeam = isDuo ? "ВПИСКА x2" : stripFormattingCodes(playerRank);
            drawLcdCentered(ctx, tr, subTeam, leftCardX + cardW / 2, pPortY + pPortSize + 13, midInkColor);

            // --- RIGHT FIGHTER (MOB) ---
            ctx.fill(rightCardX, cardsY, rightCardX + cardW, cardsY + cardH, lcdAltColor);
            ctx.drawBorder(rightCardX, cardsY, cardW, cardH, inkColor);
            // Inverted dark LCD header bar on card
            ctx.fill(rightCardX, cardsY, rightCardX + cardW, cardsY + 10, inkColor);
            drawLcdCentered(ctx, tr, "2. " + stripFormattingCodes(currentTierBadge), rightCardX + cardW / 2, cardsY + 1, lcdColor);

            int mPortSize = Math.min(48, cardH - 38);
            int mPortX = rightCardX + (cardW - mPortSize) / 2;
            int mPortY = cardsY + 13;
            ctx.fill(mPortX, mPortY, mPortX + mPortSize, mPortY + mPortSize, lcdColor);
            ctx.drawBorder(mPortX - 1, mPortY - 1, mPortSize + 2, mPortSize + 2, inkColor);
            if (fadeOut > 0.5 && client.world != null && activeMobEntityId >= 0) {
                Entity ent = client.world.getEntityById(activeMobEntityId);
                if (ent instanceof LivingEntity living) {
                    renderEntityPortrait(ctx, mPortX, mPortY, mPortX + mPortSize, mPortY + mPortSize, living, false);
                }
            }

            String mobNickClean = stripFormattingCodes(currentMobNickname);
            if (tr.getWidth(mobNickClean) > cardW - 6) {
                mobNickClean = mobNickClean.substring(0, Math.max(6, Math.min(mobNickClean.length(), 16))) + "..";
            }
            drawLcdCentered(ctx, tr, mobNickClean, rightCardX + cardW / 2, mPortY + mPortSize + 3, inkColor);
            String vsCountLabel = "Доминация: " + Math.min(mobCurWins + 1, mobReqWins) + "/" + mobReqWins;
            drawLcdCentered(ctx, tr, vsCountLabel, rightCardX + cardW / 2, mPortY + mPortSize + 13, midInkColor);

            // Center Pixel VS Emblem + Nokia Call Signal Blocks
            if (t >= 0.16) {
                double vsProg = Math.min(1.0, (t - 0.16) / 0.16);
                float vsScale = (float) (2.0 + 1.3 * Math.pow(1.0 - vsProg, 2.0));
                int vsBoxW = 30;
                ctx.fill(centerX - vsBoxW / 2, cardsY + cardH / 2 - 14, centerX + vsBoxW / 2, cardsY + cardH / 2 + 4, inkColor);
                ctx.drawBorder(centerX - vsBoxW / 2 - 1, cardsY + cardH / 2 - 15, vsBoxW + 2, 20, midInkColor);

                ctx.getMatrices().push();
                ctx.getMatrices().scale(vsScale, vsScale, 1.0f);
                int scaledCenterX = (int) (centerX / vsScale);
                int scaledCenterY = (int) ((cardsY + cardH / 2 - 9) / vsScale);
                drawLcdCentered(ctx, tr, "VS", scaledCenterX, scaledCenterY, lcdColor);
                ctx.getMatrices().pop();

                // 4 Nokia call-connecting LCD squares
                int activeDot = Math.min(3, (int) (t * 4.5));
                int dotSize = 5;
                int dotGap = 3;
                int totalDotsW = 4 * dotSize + 3 * dotGap;
                int dotsStartX = centerX - totalDotsW / 2;
                int dotsY = cardsY + cardH / 2 + 10;
                for (int d = 0; d < 4; d++) {
                    int dx = dotsStartX + d * (dotSize + dotGap);
                    int c = (d <= activeDot) ? inkColor : midInkColor;
                    ctx.fill(dx, dotsY, dx + dotSize, dotsY + dotSize, c);
                }
            }

            // Bottom Nokia Soft-Keys Bar
            int softY = py + phoneH - 12;
            ctx.fill(px + 3, softY - 2, px + phoneW - 3, softY - 1, inkColor);
            String toneTag = "♪" + BattleMusicSoundInstance.getOption(BazarConfig.get().ringtoneId).shortTag() + " [M]";
            drawLcdText(ctx, tr, toneTag, px + 8, softY, inkColor);
            drawLcdCentered(ctx, tr, "[ ОТВЕТИТЬ ]", centerX, softY, inkColor);
            String rightSoft = "Сброс";
            drawLcdText(ctx, tr, rightSoft, px + phoneW - 8 - tr.getWidth(rightSoft), softY, inkColor);
            return;
        }

        // =========================================================================
        // 2 & 3. NOKIA 3310 IN-BATTLE HUD + SPECTATOR SIGNAL TOWER
        // =========================================================================
        if (phase == BattlePhase.MOB_ROUND || phase == BattlePhase.PLAYER_ROUND) {
            boolean isMobTurn = (phase == BattlePhase.MOB_ROUND);
            long totalPhaseMs = Math.max(1L, phaseEndMs - phaseStartMs);
            double remainingSec = Math.max(0.0, (phaseEndMs - now) / 1000.0);
            double progressRatio = Math.max(0.0, Math.min(1.0, (double) (phaseEndMs - now) / totalPhaseMs));

            // --- TOP: NOKIA MINI-LCD STATUS DISPLAY ---
            int topW = Math.min(screenW - 84, 370);
            int topX = centerX - topW / 2;

            boolean hasRule = !currentRuleTitle.isEmpty();
            boolean hasState = !playerStateLabel.isEmpty();
            boolean hasJudgeNote = !interRoundJudgeNote.isEmpty();
            boolean hasNudge = !nudgeBannerText.isEmpty() && now < nudgeBannerExpireMs;
            int extraLines = (hasRule ? 1 : 0) + (hasState ? 1 : 0) + (hasJudgeNote ? 1 : 0) + (hasNudge ? 1 : 0);
            int topH = 26 + extraLines * 11;

            int topAccent = isMobTurn ? 0xFFFF5252 : ("BLITZ".equals(currentRuleId) ? 0xFFFFD54F : NOKIA_SILVER_PLATE);
            drawNokiaCompactFrame(ctx, topX, 6, topW, topH, NOKIA_LCD_BG, topAccent);

            // Top row: Signal bars | Round & Fighters | Timer & Battery
            drawNokiaSignalBars(ctx, topX + 5, 8, NOKIA_INK);
            String pName = client.player.getName().getString();
            String leftSideTitle = isDuo ? (pName + "+" + partnerName) : pName;
            String headerText = String.format(Locale.US, "Р.%d/%d | %s vs %s",
                    currentRound, maxRounds, stripFormattingCodes(leftSideTitle), stripFormattingCodes(currentMobNickname));
            drawLcdCentered(ctx, tr, headerText, centerX - 6, 8, NOKIA_INK);

            String secStr = String.format(Locale.US, "%.1fс", remainingSec);
            int secW = tr.getWidth(secStr);
            drawLcdText(ctx, tr, secStr, topX + topW - 22 - secW, 8, NOKIA_INK);
            int batBars = Math.max(1, (int) Math.ceil(progressRatio * 4.0));
            drawNokiaBatteryIcon(ctx, topX + topW - 19, 8, batBars, NOKIA_INK);

            // Segmented LCD Timer Bar (20 crisp pixel cells)
            int barX = topX + 6;
            int barY = 19;
            int barW = topW - 12;
            ctx.drawBorder(barX, barY, barW, 5, NOKIA_INK);
            int totalCells = 24;
            int litCells = (int) Math.ceil(totalCells * progressRatio);
            int cellW = Math.max(2, (barW - 4) / totalCells);
            for (int c = 0; c < litCells; c++) {
                int cx = barX + 2 + c * cellW;
                if (cx + cellW - 1 <= barX + barW - 2) {
                    ctx.fill(cx, barY + 1, cx + Math.max(1, cellW - 1), barY + 4, NOKIA_INK);
                }
            }

            int nextTopY = 27;
            if (hasRule) {
                drawInvertedLcdTag(ctx, tr, stripFormattingCodes(currentRuleTitle), centerX, nextTopY, NOKIA_INK, NOKIA_LCD_SOLID);
                nextTopY += 11;
            }
            if (hasState) {
                drawLcdCentered(ctx, tr, stripFormattingCodes(playerStateLabel), centerX, nextTopY, NOKIA_INK_MID);
                nextTopY += 11;
            }
            if (hasJudgeNote) {
                String cleanNote = stripFormattingCodes(interRoundJudgeNote);
                String shortNote = cleanNote.length() > 64 ? cleanNote.substring(0, 61) + "..." : cleanNote;
                drawLcdCentered(ctx, tr, shortNote, centerX, nextTopY, NOKIA_INK);
                nextTopY += 11;
            }
            if (hasNudge) {
                drawLcdCentered(ctx, tr, stripFormattingCodes(nudgeBannerText), centerX, nextTopY, NOKIA_INK);
            }

            // --- RIGHT SIDE: NOKIA SIGNAL / RESPECT TOWER ---
            updateAndRenderSpectatorSupportGauge(ctx, tr, screenW, screenH, now, isMobTurn);

            // --- PROMINENT NOKIA EVENT POPUP CARD (RULES, RAIDS, BRIBES, KRYSHA, CROWD) ---
            if (!incomingCallActive && !eventToastTitle.isEmpty() && now < eventToastExpireMs) {
                long elapsed = now - eventToastStartMs;
                long left = eventToastExpireMs - now;
                double slideIn = Math.min(1.0, elapsed / 220.0);
                double slideOut = left < 260L ? Math.max(0.0, left / 260.0) : 1.0;
                double ease = (1.0 - Math.pow(1.0 - slideIn, 3.0)) * slideOut;

                int toastW = Math.min(screenW - 88, 340);
                List<OrderedText> bodyLines = tr.wrapLines(Text.literal(eventToastBody), toastW - 18);
                int lineCount = Math.min(2, Math.max(1, bodyLines.size()));
                int toastH = 20 + lineCount * 10;

                int targetY = 6 + topH + 6;
                int animY = (int) (targetY - (1.0 - ease) * 14);
                int tx = centerX - toastW / 2;

                boolean flashHeader = elapsed < 650L && ((now / 110L) % 2L == 0L);
                drawNokiaCompactFrame(ctx, tx, animY, toastW, toastH, NOKIA_LCD_SOLID, eventToastAccent);

                int hdrBg = flashHeader ? eventToastAccent : NOKIA_INK;
                int hdrFg = flashHeader ? NOKIA_INK : NOKIA_LCD_SOLID;
                ctx.fill(tx, animY, tx + toastW, animY + 11, hdrBg);
                drawLcdCentered(ctx, tr, eventToastTitle, centerX, animY + 2, hdrFg);

                int by = animY + 14;
                for (int i = 0; i < lineCount; i++) {
                    drawLcdCenteredOrdered(ctx, tr, bodyLines.get(i), centerX, by, NOKIA_INK);
                    by += 10;
                }
            }

            // --- CENTER ALERT: INCOMING CALL ON NOKIA ("Мама / Брательник звонит!") ---
            if (incomingCallActive) {
                double secLeft = Math.max(0.0, (incomingCallDeadlineMs - now) / 1000.0);
                boolean blink = ((now / 160L) % 2L) == 0L;
                int callW = 248;
                int callH = 44;
                int cx = centerX - callW / 2;
                int cy = centerY - 26;

                drawNokiaCompactFrame(ctx, cx, cy, callW, callH, blink ? NOKIA_LCD_SOLID : NOKIA_INK, 0xFFFF5252);
                int fg = blink ? NOKIA_INK : NOKIA_LCD_SOLID;
                int subFg = blink ? NOKIA_INK_MID : NOKIA_LCD_ALT;

                drawLcdCentered(ctx, tr, "(( ☎ )) ВХОДЯЩИЙ ВЫЗОВ: " + incomingCallCaller.toUpperCase(Locale.ROOT), centerX, cy + 5, fg);
                drawLcdCentered(ctx, tr, String.format(Locale.US, "НАЖМИ [N] СБРОСИТЬ! (%.1fс)", secLeft), centerX, cy + 18, fg);
                drawLcdCentered(ctx, tr, "Иначе звонок перебьёт микрофон (-10%)", centerX, cy + 30, subFg);
            }

            // --- BOTTOM: NOKIA SMS / T9 VOICE RECORDER LCD ---
            int botW = Math.min(screenW - 92, 404);
            int botX = centerX - botW / 2;
            int bottomLift = (client.currentScreen != null) ? 26 : 8;

            if (isMobTurn) {
                double mobProg = Math.min(0.999, (double) (now - phaseStartMs) / totalPhaseMs);
                int lineIdx = Math.min(currentMobDissLines.size() - 1, (int) (mobProg * currentMobDissLines.size()));
                // Wrap clean text without the blinking cursor so text position and line breaks never jump!
                String currentLine = "«" + stripFormattingCodes(currentMobDissLines.get(lineIdx)) + "»";

                List<OrderedText> subLines = tr.wrapLines(Text.literal(currentLine), botW - 24);
                int subCount = Math.min(3, Math.max(1, subLines.size()));
                int botH = 31 + subCount * 11;
                int botY = screenH - botH - bottomLift;

                drawNokiaCompactFrame(ctx, botX, botY, botW, botH, NOKIA_LCD_BG, 0xFFFF5252);

                // Inverted dark LCD header strip for incoming SMS
                ctx.fill(botX, botY, botX + botW, botY + 11, NOKIA_INK);
                String speakerTag = "✉ СМС: " + stripFormattingCodes(currentMobNickname);
                String pageTag = "[" + (lineIdx + 1) + "/" + currentMobDissLines.size() + "]";
                drawLcdText(ctx, tr, speakerTag, botX + 5, botY + 2, NOKIA_LCD_SOLID);
                drawLcdText(ctx, tr, pageTag, botX + botW - 5 - tr.getWidth(pageTag), botY + 2, NOKIA_LCD_SOLID);

                int subY = botY + 15;
                int lastLineY = subY;
                int lastLineW = 0;
                for (int i = 0; i < subCount; i++) {
                    OrderedText ot = subLines.get(i);
                    drawLcdCenteredOrdered(ctx, tr, ot, centerX, subY, NOKIA_INK);
                    lastLineY = subY;
                    lastLineW = tr.getWidth(ot);
                    subY += 11;
                }

                // Draw blinking Nokia cursor block independently after the static text end
                if ((now / 260L) % 2L == 0L) {
                    int cursorX = Math.min(botX + botW - 9, centerX + lastLineW / 2 + 3);
                    ctx.fill(cursorX, lastLineY, cursorX + 5, lastLineY + 8, NOKIA_INK);
                }

                int softY = botY + botH - 10;
                ctx.fill(botX + 3, softY - 2, botX + botW - 3, softY - 1, NOKIA_INK_MID);
                drawLcdCentered(ctx, tr, "Слушай предъяву • Готовь ответ", centerX, softY, NOKIA_INK_MID);
            } else {
                int botH = 56;
                int botY = screenH - botH - bottomLift;
                drawNokiaCompactFrame(ctx, botX, botY, botW, botH, NOKIA_LCD_BG, isMyTurn ? NOKIA_SILVER_PLATE : 0xFF69F0AE);

                // Top SMS quote strip
                String lastMobLine = stripFormattingCodes(currentMobDissLines.get(currentMobDissLines.size() - 1));
                String shortMobLine = lastMobLine.length() > 56 ? lastMobLine.substring(0, 53) + "..." : lastMobLine;
                drawLcdCentered(ctx, tr, "Наезд: «" + shortMobLine + "»", centerX, botY + 3, NOKIA_INK_MID);
                ctx.fill(botX + 3, botY + 13, botX + botW - 3, botY + 14, NOKIA_INK_MID);

                if ("FREESTYLE".equals(currentRuleId) || currentWords.isEmpty()) {
                    drawInvertedLcdTag(ctx, tr, "★ ФРИСТАЙЛ БЕЗ СЛОВ — ОТВЕЧАЙ ПО СМЫСЛУ ★", centerX, botY + 19, NOKIA_INK, NOKIA_LCD_SOLID);
                } else {
                    boolean isDrunk = "DRUNK".equals(playerStateTag);
                    renderNokiaWordKeysRow(ctx, tr, centerX, botY + 16, botW - 10, currentWords, isDrunk, now);
                }

                if (isMyTurn) {
                    float level = MicrophoneRecorder.getCurrentLevel();
                    int eqBlocks = 18;
                    int eqW = 8;
                    int eqGap = 2;
                    int totalEqW = eqBlocks * eqW + (eqBlocks - 1) * eqGap;
                    int eqStartX = centerX - totalEqW / 2;
                    int eqY = botY + 35;
                    int litBlocks = Math.round(eqBlocks * Math.min(1.0f, level * 1.25f));
                    for (int b = 0; b < eqBlocks; b++) {
                        int bx = eqStartX + b * (eqW + eqGap);
                        ctx.fill(bx, eqY, bx + eqW, eqY + 4, b < litBlocks ? NOKIA_INK : NOKIA_LCD_ALT);
                        ctx.drawBorder(bx, eqY, eqW, 4, NOKIA_INK_MID);
                    }

                    String micPrompt = level > 0.08f
                            ? "● ЗАПИСЬ ИДЁТ — ДАВИ!  |  [X] Перекур"
                            : "● МИКРОФОН / ЧАТ [T]  |  [X] Перекур";
                    drawLcdCentered(ctx, tr, micPrompt, centerX, botY + 43, NOKIA_INK);
                } else {
                    drawLcdCentered(ctx, tr, "ОЧЕРЕДЬ НАПАРНИКА (" + partnerName + ") — ПОДДЕРЖИ КЕНТА!", centerX, botY + 39, NOKIA_INK);
                }
            }
            return;
        }

        // =========================================================================
        // 4. NOKIA EVALUATING DIALOG ("БРАТКИ ДУМАЮТ, ПОКА ЖДЁШЬ")
        // =========================================================================
        if (phase == BattlePhase.EVALUATING) {
            int boxW = Math.min(screenW - 36, 336);
            int boxH = 46;
            int bx = centerX - boxW / 2;
            int by = centerY - boxH / 2;
            drawNokiaCompactFrame(ctx, bx, by, boxW, boxH, NOKIA_LCD_SOLID, 0xFFFFD54F);

            ctx.fill(bx, by, bx + boxW, by + 11, NOKIA_INK);
            drawLcdCentered(ctx, tr, "⌛ БРАТКИ ДУМАЮТ, ПОКА ЖДЁШЬ (" + currentRound + "/" + maxRounds + ")", centerX, by + 2, NOKIA_LCD_SOLID);

            int blocks = 12;
            int bW = 14;
            int gap = 3;
            int totalB = blocks * bW + (blocks - 1) * gap;
            int startBX = centerX - totalB / 2;
            int animPos = (int) ((now / 150L) % blocks);
            for (int i = 0; i < blocks; i++) {
                int xPos = startBX + i * (bW + gap);
                boolean lit = (i == animPos || i == (animPos + 1) % blocks || i == (animPos + 2) % blocks);
                ctx.fill(xPos, by + 17, xPos + bW, by + 23, lit ? NOKIA_INK : NOKIA_LCD_ALT);
                ctx.drawBorder(xPos, by + 17, bW, 6, NOKIA_INK_MID);
            }

            List<String> waitPhrases = List.of(
                    "Смотрящий перетирает с пацанами за твой базар...",
                    "Братки чешут репу — прикидывают расклад...",
                    "Пацаны на районе решают, кто тут вывез...",
                    "Смотрящий сверяет твои слова по понятиям..."
            );
            String waitLine = waitPhrases.get((int) ((now / 1400L) % waitPhrases.size()));
            drawLcdCentered(ctx, tr, waitLine, centerX, by + 29, NOKIA_INK_MID);
            return;
        }

        // =========================================================================
        // 5. NOKIA 3310 POST-BATTLE SMS REPORT HANDSET
        // =========================================================================
        if (phase == BattlePhase.VERDICT && lastVerdict != null) {
            int boxW = Math.min(screenW - 32, 428);
            int boxH = 178;
            int x1 = centerX - boxW / 2;
            int y1 = centerY - boxH / 2 - 2;

            boolean isDraw = !lastVerdict.win()
                    && lastVerdict.finalSupportGauge() >= 0.47f
                    && lastVerdict.finalSupportGauge() <= 0.53f;
            int borderColor = lastVerdict.win() ? 0xFF55FF55 : (isDraw ? 0xFFFFD700 : 0xFFFF5555);

            drawNokiaFullHandset(ctx, tr, x1, y1, boxW, boxH, NOKIA_LCD_SOLID, 0xFF);
            ctx.drawBorder(x1, y1 + 3, boxW, boxH - 3, borderColor);

            int lcdTop = y1 + 3;
            drawNokiaSignalBars(ctx, x1 + 6, lcdTop + 2, NOKIA_INK);
            String statusLabel = lastVerdict.win()
                    ? "ПОБЕДА • ВЫВЕЗ БАЗАР"
                    : (isDraw ? "НИЧЬЯ • РАЗОШЛИСЬ МИРОМ" : "СЛИВ • ТЕБЯ ПЕРЕБАЗАРИЛИ");
            String header = statusLabel + " | " + lastVerdict.score() + "/100 (+" + lastVerdict.xpGained() + " XP)";
            drawLcdCentered(ctx, tr, header, centerX, lcdTop + 2, NOKIA_INK);
            drawNokiaBatteryIcon(ctx, x1 + boxW - 20, lcdTop + 2, 4, NOKIA_INK);
            ctx.fill(x1 + 3, lcdTop + 12, x1 + boxW - 3, lcdTop + 13, NOKIA_INK);

            // Bold street verdict banner strip
            String streetStamp = lastVerdict.win()
                    ? (lastVerdict.score() >= 80
                        ? "★ КРАСАВА! РАЗНЁС ПО ПОНЯТИЯМ — РАЙОН АПЛОДИРУЕТ ★"
                        : "★ БАЗАР ВЫВЕЗЕН! МОБ СДУЛСЯ И СЪЁБЫВАЕТ С ТОЧКИ ★")
                    : (isDraw
                        ? "🤝 РОВНЫЙ БАЗАР — ОБА НЕ СДАЛИСЬ, РАЗОШЛИСЬ НА УВАЖЕНИИ"
                        : (lastVerdict.score() <= 25
                            ? "💀 ПОЛНЫЙ ЗАШКВАР! НЕ ВЫВЕЗ ДАЖЕ ЗА ДВОР ПОЯСНИТЬ"
                            : "✖ НЕ ДОЖАЛ! БАЗАР НЕ ВЫВЕЗЕН — ЛОВИ ОТВЕТКУ"));
            drawInvertedLcdTag(ctx, tr, streetStamp, centerX, lcdTop + 16, NOKIA_INK, NOKIA_LCD_SOLID);

            String progLine = "Ранг: " + stripFormattingCodes(lastVerdict.rankTitle())
                    + " | Против " + stripFormattingCodes(currentMobName) + ": " + lastVerdict.mobWinsAfter() + "/" + lastVerdict.mobWinsRequired()
                    + (lastVerdict.newlyDominated() ? " [БОИТСЯ!]" : "");
            drawLcdCentered(ctx, tr, progLine, centerX, lcdTop + 28, NOKIA_INK);

            Set<String> usedLower = new HashSet<>();
            for (String w : lastVerdict.usedWords()) {
                usedLower.add(w.toLowerCase(Locale.ROOT).trim());
            }
            StringBuilder wordStatus = new StringBuilder("Слова: ");
            for (String pw : lastVerdict.promptWords()) {
                boolean hit = usedLower.stream().anyMatch(u -> u.contains(pw.toLowerCase(Locale.ROOT)) || pw.toLowerCase(Locale.ROOT).contains(u));
                wordStatus.append(hit ? "[+" + pw + "] " : "[-" + pw + "] ");
            }
            drawLcdCentered(ctx, tr, wordStatus.toString().trim(), centerX, lcdTop + 39, NOKIA_INK_MID);
            ctx.fill(x1 + 3, lcdTop + 50, x1 + boxW - 3, lcdTop + 51, NOKIA_INK_MID);

            int curY = lcdTop + 54;
            List<OrderedText> punchLines = tr.wrapLines(Text.literal("Панч: " + stripFormattingCodes(lastVerdict.bestPunch())), boxW - 16);
            for (int i = 0; i < Math.min(2, punchLines.size()); i++) {
                drawLcdCenteredOrdered(ctx, tr, punchLines.get(i), centerX, curY, NOKIA_INK);
                curY += 11;
            }
            curY += 2;

            List<OrderedText> judgeLines = tr.wrapLines(Text.literal("Смотрящий: " + stripFormattingCodes(lastVerdict.judgeComment())), boxW - 16);
            for (int i = 0; i < Math.min(3, judgeLines.size()); i++) {
                drawLcdCenteredOrdered(ctx, tr, judgeLines.get(i), centerX, curY, NOKIA_INK);
                curY += 11;
            }
            curY += 2;

            List<OrderedText> mobLines = tr.wrapLines(Text.literal(stripFormattingCodes(currentMobNickname) + ": «" + stripFormattingCodes(lastVerdict.mobReaction()) + "»"), boxW - 16);
            for (int i = 0; i < Math.min(2, mobLines.size()); i++) {
                drawLcdCenteredOrdered(ctx, tr, mobLines.get(i), centerX, curY, NOKIA_INK_MID);
                curY += 11;
            }

            int softY = y1 + boxH - 12;
            ctx.fill(x1 + 3, softY - 2, x1 + boxW - 3, softY - 1, NOKIA_INK);
            drawLcdCentered(ctx, tr, "[H] Открыть СМС-архив и расшифровку", centerX, softY, NOKIA_INK);
            return;
        }

        // =========================================================================
        // 6. NOKIA INCOMING FRIEND INVITE SMS
        // =========================================================================
        if (pendingInviteId != null && now < inviteExpireMs) {
            int boxW = Math.min(screenW - 28, 376);
            int x1 = centerX - boxW / 2;
            drawNokiaCompactFrame(ctx, x1, 10, boxW, 22, NOKIA_LCD_BG, 0xFF55FFFF);
            drawLcdCentered(ctx, tr, "✉ " + stripFormattingCodes(pendingInviteText), centerX, 17, NOKIA_INK);
        }
    }

    private static void updateAndRenderSpectatorSupportGauge(DrawContext ctx, TextRenderer tr, int screenW, int screenH, long now, boolean isMobTurn) {
        long dtMs = Math.min(100L, Math.max(1L, now - lastSupportTickMs));
        lastSupportTickMs = now;
        float dt = dtMs / 1000.0f;

        if (!isMobTurn && isMyTurn) {
            float mic = MicrophoneRecorder.getCurrentLevel();
            if (mic > 0.14f) {
                spectatorSupportBase = Math.min(0.92f, spectatorSupportBase + (0.08f * mic * dt));
            }
        }

        double sec = now / 1000.0;
        float wobble = (float) (Math.sin(sec * 5.2) * 0.045 + Math.sin(sec * 11.7) * 0.02);
        float displayedSupport = Math.max(0.05f, Math.min(0.95f, spectatorSupportBase + wobble));

        int gaugeW = 16;
        int gaugeH = Math.min(116, screenH - 124);
        int gx = screenW - 32;
        int gy = (screenH / 2) - (gaugeH / 2);

        drawNokiaCompactFrame(ctx, gx - 4, gy - 16, gaugeW + 8, gaugeH + 37, NOKIA_LCD_BG, NOKIA_SILVER_PLATE);

        // Inverted dark label for MOB
        ctx.fill(gx - 2, gy - 14, gx + gaugeW + 2, gy - 4, NOKIA_INK);
        drawLcdCentered(ctx, tr, "МОБ", gx + gaugeW / 2, gy - 13, NOKIA_LCD_SOLID);

        ctx.drawBorder(gx - 1, gy - 1, gaugeW + 2, gaugeH + 2, NOKIA_INK);

        int playerHeight = (int) (gaugeH * displayedSupport);
        int mobHeight = gaugeH - playerHeight;

        if (mobHeight > 0) {
            ctx.fill(gx, gy, gx + gaugeW, gy + mobHeight, NOKIA_LCD_ALT);
        }
        if (playerHeight > 0) {
            ctx.fill(gx, gy + mobHeight, gx + gaugeW, gy + gaugeH, NOKIA_INK);
        }

        // Segmented horizontal LCD signal ticks
        for (int sy = gy + 6; sy < gy + gaugeH; sy += 6) {
            ctx.fill(gx, sy, gx + gaugeW, sy + 1, NOKIA_LCD_SOLID);
        }

        // Center 50% marker & needle
        int midY = gy + gaugeH / 2;
        ctx.fill(gx - 3, midY, gx + gaugeW + 3, midY + 1, NOKIA_INK);

        int needleY = gy + mobHeight;
        ctx.fill(gx - 3, needleY - 1, gx + gaugeW + 3, needleY + 2, NOKIA_INK);

        int playerPct = Math.round(displayedSupport * 100.0f);
        drawLcdCentered(ctx, tr, playerPct + "%", gx + gaugeW / 2, gy + gaugeH + 3, NOKIA_INK);
        ctx.fill(gx - 2, gy + gaugeH + 12, gx + gaugeW + 2, gy + gaugeH + 20, NOKIA_INK);
        drawLcdCentered(ctx, tr, isDuo ? "ДУО" : "ТЫ", gx + gaugeW / 2, gy + gaugeH + 12, NOKIA_LCD_SOLID);
    }

    private static void renderNokiaWordKeysRow(DrawContext ctx, TextRenderer tr, int centerX, int y, int maxRowWidth, List<String> words, boolean isDrunk, long nowMs) {
        if (words.isEmpty()) return;

        int padX = 5;
        int gap = 4;
        int pillH = 15;

        int totalW = 0;
        for (int i = 0; i < words.size(); i++) {
            String label = (i + 1) + "." + words.get(i).toUpperCase(Locale.ROOT);
            totalW += tr.getWidth(label) + padX * 2 + gap;
        }
        totalW -= gap;

        if (totalW > maxRowWidth) {
            padX = 3;
            gap = 3;
            totalW = 0;
            for (int i = 0; i < words.size(); i++) {
                String label = (i + 1) + "." + words.get(i).toUpperCase(Locale.ROOT);
                totalW += tr.getWidth(label) + padX * 2 + gap;
            }
            totalW -= gap;
        }

        int curX = centerX - totalW / 2;
        double sec = nowMs / 1000.0;
        for (int i = 0; i < words.size(); i++) {
            String label = (i + 1) + "." + words.get(i).toUpperCase(Locale.ROOT);
            int wText = tr.getWidth(label);
            int pillW = wText + padX * 2;

            int offsetX = isDrunk ? (int) Math.round(Math.sin(sec * 3.8 + i * 1.4) * 3.0) : 0;
            int offsetY = isDrunk ? (int) Math.round(Math.cos(sec * 4.5 + i * 1.9) * 2.0) : 0;

            int px = curX + offsetX;
            int py = y + offsetY;

            // Beveled Nokia T9 physical key look
            ctx.fill(px, py, px + pillW, py + pillH, NOKIA_LCD_ALT);
            ctx.fill(px + 1, py + 1, px + pillW - 1, py + 2, NOKIA_LCD_SOLID);
            ctx.drawBorder(px, py, pillW, pillH, NOKIA_INK);
            ctx.fill(px + 1, py + pillH, px + pillW + 1, py + pillH + 1, NOKIA_INK);
            ctx.drawText(tr, Text.literal(label), px + padX, py + 4, NOKIA_INK, false);

            curX += pillW + gap;
        }
    }

    private static void renderEntityPortrait(DrawContext ctx, int x1, int y1, int x2, int y2, LivingEntity entity, boolean isPlayer) {
        try {
            float height = Math.max(0.6f, entity.getHeight());
            int scale = isPlayer ? 22 : (int) Math.max(15, Math.min(30, 44.0f / height));
            float lookX = isPlayer ? (x1 + x2) / 2.0f + 16.0f : (x1 + x2) / 2.0f - 16.0f;
            float lookY = (y1 + y2) / 2.0f - 5.0f;
            InventoryScreen.drawEntity(ctx, x1, y1, x2, y2, scale, 0.0625f, lookX, lookY, entity);
        } catch (Throwable ignored) {
        }
    }
}
