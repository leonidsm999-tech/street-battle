package com.bazarmod.client;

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

    public static boolean isBattleHudActive() {
        return phase == BattlePhase.VS_INTRO
                || phase == BattlePhase.MOB_ROUND
                || phase == BattlePhase.PLAYER_ROUND
                || phase == BattlePhase.EVALUATING;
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

            long now = System.currentTimeMillis();

            if (phase == BattlePhase.VS_INTRO && now >= phaseEndMs) {
                startMobRoundPhase();
            }

            if (phase == BattlePhase.MOB_ROUND && now >= phaseEndMs && !micRecordingStarted) {
                startPlayerRoundPhase(client);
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
                playerStateTag = payload.playerStateTag();
                playerStateLabel = payload.playerStateLabel();
                interRoundJudgeNote = "";
                nudgeBannerText = "";

                mobCurWins = payload.mobCurrentWins();
                mobReqWins = payload.mobRequiredWins();
                playerRank = payload.playerRank();
                playerXp = payload.playerXp();

                lastVerdict = null;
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
            client.execute(() -> stopBattleMusic(client));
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
        activeMusic = new BattleMusicSoundInstance();
        client.getSoundManager().play(activeMusic);
    }

    private static void stopBattleMusic(MinecraftClient client) {
        if (activeMusic != null) {
            activeMusic.stopMusic();
            client.getSoundManager().stop(activeMusic);
            activeMusic = null;
        }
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
        // 1. ANIMATED VS INTRO SPLASH
        // =========================================================================
        if (phase == BattlePhase.VS_INTRO) {
            double totalMs = Math.max(1.0, (double) (phaseEndMs - phaseStartMs));
            double t = Math.max(0.0, Math.min(1.0, (now - phaseStartMs) / totalMs));

            double slideProg = Math.min(1.0, t / 0.24);
            double easeOut = 1.0 - Math.pow(1.0 - slideProg, 3.0);
            double fadeOut = t > 0.85 ? Math.max(0.0, 1.0 - (t - 0.85) / 0.15) : 1.0;

            int alphaBg = (int) (0xF2 * fadeOut);
            int alphaSolid = (int) (0xFF * fadeOut);
            if (alphaSolid <= 4) return;

            int leftEdge = (int) (-centerX * (1.0 - easeOut));
            int rightEdge = (int) (centerX + centerX * (1.0 - easeOut));

            ctx.fill(leftEdge, 0, leftEdge + centerX, screenH, (alphaBg << 24) | 0x0B1938);
            ctx.fill(rightEdge, 0, rightEdge + centerX + 2, screenH, (alphaBg << 24) | 0x3B0B0B);

            if (easeOut > 0.92) {
                ctx.fill(centerX - 2, 0, centerX, screenH, (alphaSolid << 24) | 0x29B6F6);
                ctx.fill(centerX, 0, centerX + 2, screenH, (alphaSolid << 24) | 0xFF5722);
            }

            if (t >= 0.22 && t <= 0.34) {
                double flashAlpha = (1.0 - (t - 0.22) / 0.12) * 0.45;
                int fa = (int) (255 * flashAlpha);
                ctx.fill(0, 0, screenW, screenH, (fa << 24) | 0xFFFFFF);
            }

            int leftCenterX = leftEdge + (screenW / 4);
            int boxSize = 56;
            int pBoxX = leftCenterX - boxSize / 2;
            int pBoxY = centerY - 38;

            ctx.fill(pBoxX, pBoxY, pBoxX + boxSize, pBoxY + boxSize, (alphaSolid << 24) | 0x152A55);
            ctx.drawBorder(pBoxX - 2, pBoxY - 2, boxSize + 4, boxSize + 4, (alphaSolid << 24) | 0x29B6F6);
            if (fadeOut > 0.5) {
                renderEntityPortrait(ctx, pBoxX, pBoxY, pBoxX + boxSize, pBoxY + boxSize, client.player, true);
            }

            String playerName = client.player.getName().getString();
            String teamLabel = isDuo ? (playerName + " + " + partnerName) : playerName;
            ctx.drawCenteredTextWithShadow(tr, Text.literal(teamLabel), leftCenterX, pBoxY + boxSize + 8, (alphaSolid << 24) | 0x4FC3F7);
            String subTeam = isDuo ? "🤝 ДУО-СТРЕЛКА (" + maxRounds + " раунда)" : "(" + playerRank + ")";
            ctx.drawCenteredTextWithShadow(tr, Text.literal(subTeam), leftCenterX, pBoxY + boxSize + 20, (alphaSolid << 24) | 0xBBBBCC);

            int rightCenterX = rightEdge + (screenW / 4);
            int mBoxY = centerY - 46;
            if (fadeOut > 0.5 && client.world != null && activeMobEntityId >= 0) {
                Entity ent = client.world.getEntityById(activeMobEntityId);
                if (ent instanceof LivingEntity living) {
                    renderEntityPortrait(ctx, rightCenterX - 40, mBoxY, rightCenterX + 40, mBoxY + 66, living, false);
                }
            }

            int textStartY = centerY + 24;
            ctx.drawCenteredTextWithShadow(tr, Text.literal(currentMobNickname), rightCenterX, textStartY, (alphaSolid << 24) | 0xFF9800);
            String vsCountLabel = currentMobNickname.equalsIgnoreCase(currentMobName)
                    ? "(" + Math.min(mobCurWins + 1, mobReqWins) + "/" + mobReqWins + " | " + maxRounds + " раунда)"
                    : "(" + currentMobName + " " + Math.min(mobCurWins + 1, mobReqWins) + "/" + mobReqWins + ")";
            ctx.drawCenteredTextWithShadow(tr,
                    Text.literal(vsCountLabel),
                    rightCenterX, textStartY + 12, (alphaSolid << 24) | 0xFFFFFF);

            int badgeW = tr.getWidth(currentTierBadge) + 14;
            int badgeX = rightCenterX - badgeW / 2;
            int badgeY = textStartY + 25;
            ctx.fill(badgeX, badgeY, badgeX + badgeW, badgeY + 13, (alphaSolid << 24) | 0xE67E22);
            ctx.drawBorder(badgeX, badgeY, badgeW, 13, (alphaSolid << 24) | 0x000000);
            ctx.drawCenteredTextWithShadow(tr, Text.literal(currentTierBadge), rightCenterX, badgeY + 3, (alphaSolid << 24) | 0xFFFFFF);

            if (t >= 0.18) {
                double vsProg = Math.min(1.0, (t - 0.18) / 0.16);
                float vsScale = (float) (3.0 + 2.2 * Math.pow(1.0 - vsProg, 2.0));
                ctx.getMatrices().push();
                ctx.getMatrices().scale(vsScale, vsScale, 1.0f);
                int scaledCenterX = (int) (centerX / vsScale);
                int scaledCenterY = (int) ((centerY - 16) / vsScale);
                ctx.drawCenteredTextWithShadow(tr, Text.literal("VS"), scaledCenterX, scaledCenterY, (alphaSolid << 24) | 0xFFD54F);
                ctx.getMatrices().pop();

                int activeDot = Math.min(3, (int) (t * 4.5));
                int dotSize = 6;
                int dotGap = 5;
                int totalDotsW = 4 * dotSize + 3 * dotGap;
                int dotsStartX = centerX - totalDotsW / 2;
                int dotsY = centerY + 18;
                for (int d = 0; d < 4; d++) {
                    int dx = dotsStartX + d * (dotSize + dotGap);
                    int color = (d <= activeDot) ? ((alphaSolid << 24) | 0xFFD54F) : ((alphaSolid << 24) | 0x424242);
                    ctx.fill(dx, dotsY, dx + dotSize, dotsY + dotSize, color);
                    ctx.drawBorder(dx, dotsY, dotSize, dotSize, (alphaSolid << 24) | 0x111111);
                }
            }
            return;
        }

        // =========================================================================
        // 2 & 3. CINEMATIC SUBTITLES HUD + STREET RULES + SPECTATOR SUPPORT GAUGE
        // =========================================================================
        if (phase == BattlePhase.MOB_ROUND || phase == BattlePhase.PLAYER_ROUND) {
            boolean isMobTurn = (phase == BattlePhase.MOB_ROUND);
            long totalPhaseMs = Math.max(1L, phaseEndMs - phaseStartMs);
            double remainingSec = Math.max(0.0, (phaseEndMs - now) / 1000.0);
            double progressRatio = Math.max(0.0, Math.min(1.0, (double) (phaseEndMs - now) / totalPhaseMs));

            // --- TOP: SHRINKING TIMER BAR & ROUND HEADER ---
            int topBarW = Math.min(screenW - 80, 340);
            int topBarX = centerX - topBarW / 2;
            ctx.fill(topBarX, 8, topBarX + topBarW, 12, 0x88111118);
            int filledTimerW = (int) (topBarW * progressRatio);
            int timerColor = isMobTurn ? 0xFFFF5252 : ("BLITZ".equals(currentRuleId) ? 0xFFFFD54F : (isMyTurn ? 0xFF00E5FF : 0xFF69F0AE));
            ctx.fill(centerX - filledTimerW / 2, 8, centerX + filledTimerW / 2, 12, timerColor);

            String pName = client.player.getName().getString();
            String leftSideTitle = isDuo ? (pName + " + " + partnerName) : pName;
            String headerText = String.format(Locale.US, "§eРАУНД %d/%d  §8|  §b%s §7VS §6%s  §8|  §f%.1fс",
                    currentRound, maxRounds, leftSideTitle, currentMobNickname, remainingSec);
            ctx.drawCenteredTextWithShadow(tr, Text.literal(headerText), centerX, 16, 0xFFFFFFFF);

            int nextTopY = 28;
            // Street Rule Banner (e.g., BLITZ, TABOO, FREESTYLE, GEAR_ROAST)
            if (!currentRuleTitle.isEmpty()) {
                int ruleColor = "TABOO".equals(currentRuleId) ? 0xFFFF5252 : ("BLITZ".equals(currentRuleId) ? 0xFFFFD54F : 0xFF40C4FF);
                ctx.drawCenteredTextWithShadow(tr, Text.literal(currentRuleTitle), centerX, nextTopY, ruleColor);
                nextTopY += 11;
            }
            // Player Psychedelicraft State Badge (e.g., 🍺 ПОД ШАФЕ / 🌿 НА ЧИЛЛЕ)
            if (!playerStateLabel.isEmpty()) {
                ctx.drawCenteredTextWithShadow(tr, Text.literal(playerStateLabel), centerX, nextTopY, 0xFFCE93D8);
                nextTopY += 11;
            }
            // Inter-round Смотрящий comment
            if (!interRoundJudgeNote.isEmpty()) {
                String shortNote = interRoundJudgeNote.length() > 74 ? interRoundJudgeNote.substring(0, 71) + "..." : interRoundJudgeNote;
                ctx.drawCenteredTextWithShadow(tr, Text.literal(shortNote), centerX, nextTopY, 0xFFFFE082);
                nextTopY += 11;
            }
            // Smoke break nudge banner
            if (!nudgeBannerText.isEmpty() && now < nudgeBannerExpireMs) {
                ctx.drawCenteredTextWithShadow(tr, Text.literal(nudgeBannerText), centerX, nextTopY, 0xFF69F0AE);
            }

            // --- RIGHT SIDE: SWAYING SPECTATOR SUPPORT METER ---
            updateAndRenderSpectatorSupportGauge(ctx, tr, screenW, screenH, now, isMobTurn);

            // --- BOTTOM: CINEMATIC SUBTITLES ---
            if (isMobTurn) {
                double mobProg = Math.min(0.999, (double) (now - phaseStartMs) / totalPhaseMs);
                int lineIdx = Math.min(currentMobDissLines.size() - 1, (int) (mobProg * currentMobDissLines.size()));
                String currentLine = currentMobDissLines.get(lineIdx);

                String speakerTag = "§6" + currentMobNickname + " §7(Раунд " + currentRound + " • " + (lineIdx + 1) + "/" + currentMobDissLines.size() + "):";
                ctx.drawCenteredTextWithShadow(tr, Text.literal(speakerTag), centerX, screenH - 54, 0xFFFFAA00);

                List<OrderedText> subLines = tr.wrapLines(Text.literal("«" + currentLine + "»"), Math.min(screenW - 90, 420));
                int subY = screenH - 40;
                for (OrderedText ot : subLines) {
                    int lineW = tr.getWidth(ot);
                    ctx.fill(centerX - lineW / 2 - 8, subY - 2, centerX + lineW / 2 + 8, subY + 11, 0x990A0A10);
                    ctx.drawCenteredTextWithShadow(tr, ot, centerX, subY, 0xFFFFF176);
                    subY += 13;
                }
            } else {
                String lastMobLine = currentMobDissLines.get(currentMobDissLines.size() - 1);
                String shortMobLine = lastMobLine.length() > 64 ? lastMobLine.substring(0, 61) + "..." : lastMobLine;
                ctx.drawCenteredTextWithShadow(tr,
                        Text.literal("§7Наезд: §f«" + shortMobLine + "»"),
                        centerX, screenH - 58, 0xFFCCCCCC);

                if ("FREESTYLE".equals(currentRuleId) || currentWords.isEmpty()) {
                    ctx.drawCenteredTextWithShadow(tr,
                            Text.literal("🔥 СВОБОДНЫЙ ФРИСТАЙЛ БЕЗ СЛОВ — РАЗНЕСИ ЕГО ПО СМЫСЛУ!"),
                            centerX, screenH - 38, 0xFF40C4FF);
                } else {
                    boolean isDrunk = "DRUNK".equals(playerStateTag);
                    renderNeonWordPillsRow(ctx, tr, centerX, screenH - 42, screenW - 95, currentWords, isDrunk, now);
                }

                if (isMyTurn) {
                    float level = MicrophoneRecorder.getCurrentLevel();
                    int micLineW = Math.min(screenW - 110, 300);
                    int micX = centerX - micLineW / 2;
                    int micY = screenH - 18;
                    ctx.fill(micX, micY, micX + micLineW, micY + 4, 0x77181822);
                    int activeW = (int) (micLineW * level);
                    int pulseColor = level > 0.65f ? 0xFFFF5252 : (level > 0.12f ? 0xFF69F0AE : 0xFF40C4FF);
                    ctx.fill(centerX - activeW / 2, micY, centerX + activeW / 2, micY + 4, pulseColor);

                    String micPrompt = level > 0.08f
                            ? "🎙 МИКРОФОН ПИШЕТ — ДАВИ НАПОРОМ!  [X] Перекур"
                            : "🎙 ГОВОРИ В МИКРОФОН / ЧАТ [T]  |  [X] Перекур";
                    ctx.drawCenteredTextWithShadow(tr, Text.literal(micPrompt), centerX, screenH - 12, 0xFFDDDDDD);
                } else {
                    ctx.drawCenteredTextWithShadow(tr,
                            Text.literal("🤝 ОЧЕРЕДЬ НАПАРНИКА (" + partnerName + ") — ПОДДЕРЖИ КЕНТА!"),
                            centerX, screenH - 14, 0xFF69F0AE);
                }
            }
            return;
        }

        // =========================================================================
        // 4. EVALUATING
        // =========================================================================
        if (phase == BattlePhase.EVALUATING) {
            ctx.fill(centerX - 155, screenH - 44, centerX + 155, screenH - 14, 0xBB101018);
            ctx.drawCenteredTextWithShadow(tr,
                    Text.literal("⏳ СМОТРЯЩИЙ ОЦЕНИВАЕТ РАУНД " + currentRound + "/" + maxRounds + "..."),
                    centerX, screenH - 36, 0xFFFFD54F);
            ctx.drawCenteredTextWithShadow(tr,
                    Text.literal("Анализируем смысл ответа и готовим реакцию моба"),
                    centerX, screenH - 24, 0xFFBBBBBB);
            return;
        }

        // =========================================================================
        // 5. POST-BATTLE BREAKDOWN CARD
        // =========================================================================
        if (phase == BattlePhase.VERDICT && lastVerdict != null) {
            int boxW = Math.min(screenW - 20, 440);
            int boxH = 166;
            int x1 = centerX - boxW / 2;
            int y1 = centerY - boxH / 2;
            boolean isDraw = !lastVerdict.win()
                    && lastVerdict.finalSupportGauge() >= 0.47f
                    && lastVerdict.finalSupportGauge() <= 0.53f;
            int borderColor = lastVerdict.win() ? 0xFF55FF55 : (isDraw ? 0xFFFFD700 : 0xFFFF5555);

            ctx.fill(x1, y1, x1 + boxW, y1 + boxH, 0xE8101016);
            ctx.drawBorder(x1, y1, boxW, boxH, borderColor);

            String statusLabel = lastVerdict.win()
                    ? "✅ ПОБЕДА В БАЗАРЕ"
                    : (isDraw ? "🤝 НИЧЬЯ — БАЗАР РОВНЫЙ" : "❌ ТЕБЯ ПЕРЕБАЗАРИЛИ");
            String header = statusLabel
                    + "  |  СЧЁТ: " + lastVerdict.score() + "/100  (+" + lastVerdict.xpGained() + " XP)";
            ctx.drawCenteredTextWithShadow(tr, Text.literal(header), centerX, y1 + 7, borderColor);

            String progLine = "👑 Ранг: " + lastVerdict.rankTitle()
                    + "  |  Прогресс против " + currentMobName + ": " + lastVerdict.mobWinsAfter() + "/" + lastVerdict.mobWinsRequired()
                    + (lastVerdict.newlyDominated() ? " §d(БОИТСЯ ТЕБЯ!)" : "");
            ctx.drawCenteredTextWithShadow(tr, Text.literal(progLine), centerX, y1 + 20, 0xFF55FFFF);

            Set<String> usedLower = new HashSet<>();
            for (String w : lastVerdict.usedWords()) {
                usedLower.add(w.toLowerCase(Locale.ROOT).trim());
            }
            StringBuilder wordStatus = new StringBuilder("Слова: ");
            for (String pw : lastVerdict.promptWords()) {
                boolean hit = usedLower.stream().anyMatch(u -> u.contains(pw.toLowerCase(Locale.ROOT)) || pw.toLowerCase(Locale.ROOT).contains(u));
                wordStatus.append(hit ? "§a[✓ " + pw + "] " : "§7[✗ " + pw + "] ");
            }
            ctx.drawCenteredTextWithShadow(tr, Text.literal(wordStatus.toString().trim()), centerX, y1 + 34, 0xFFFFFFFF);

            int curY = y1 + 49;
            List<OrderedText> punchLines = tr.wrapLines(Text.literal("🎯 Ключевой момент: " + lastVerdict.bestPunch()), boxW - 22);
            for (int i = 0; i < Math.min(2, punchLines.size()); i++) {
                ctx.drawCenteredTextWithShadow(tr, punchLines.get(i), centerX, curY, 0xFF88FF88);
                curY += 11;
            }
            curY += 2;

            List<OrderedText> judgeLines = tr.wrapLines(Text.literal("⚖ Разбор Смотрящего: " + lastVerdict.judgeComment()), boxW - 22);
            for (int i = 0; i < Math.min(3, judgeLines.size()); i++) {
                ctx.drawCenteredTextWithShadow(tr, judgeLines.get(i), centerX, curY, 0xFFFFFFFF);
                curY += 11;
            }
            curY += 2;

            List<OrderedText> mobLines = tr.wrapLines(Text.literal(currentMobNickname + ": «" + lastVerdict.mobReaction() + "»"), boxW - 22);
            for (int i = 0; i < Math.min(2, mobLines.size()); i++) {
                ctx.drawCenteredTextWithShadow(tr, mobLines.get(i), centerX, curY, 0xFFFFD700);
                curY += 11;
            }

            ctx.drawCenteredTextWithShadow(tr,
                    Text.literal("Нажми [H] для полного разбора с расшифровкой и истории баттлов"),
                    centerX, y1 + boxH - 12, 0xFF9999AA);
            return;
        }

        // =========================================================================
        // 6. FRIEND INVITE BANNER
        // =========================================================================
        if (pendingInviteId != null && now < inviteExpireMs) {
            int boxW = Math.min(screenW - 20, 380);
            int x1 = centerX - boxW / 2;
            ctx.fill(x1, 12, x1 + boxW, 34, 0xCC181828);
            ctx.drawBorder(x1, 12, boxW, 22, 0xFF55FFFF);
            ctx.drawCenteredTextWithShadow(tr, Text.literal(pendingInviteText), centerX, 19, 0xFF55FFFF);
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

        int gaugeW = 14;
        int gaugeH = Math.min(130, screenH - 110);
        int gx = screenW - 28;
        int gy = (screenH / 2) - (gaugeH / 2);

        ctx.drawCenteredTextWithShadow(tr, Text.literal("ГОЛОСА"), gx + gaugeW / 2, gy - 21, 0xFFFFD54F);
        ctx.drawCenteredTextWithShadow(tr, Text.literal("МОБ"), gx + gaugeW / 2, gy - 10, 0xFFFF5252);

        ctx.fill(gx - 2, gy - 2, gx + gaugeW + 2, gy + gaugeH + 2, 0xCC0D0E14);
        ctx.drawBorder(gx - 2, gy - 2, gaugeW + 4, gaugeH + 4, 0xFF666677);

        int playerHeight = (int) (gaugeH * displayedSupport);
        int mobHeight = gaugeH - playerHeight;

        if (mobHeight > 0) {
            ctx.fill(gx, gy, gx + gaugeW, gy + mobHeight, 0xFFE53935);
        }
        if (playerHeight > 0) {
            ctx.fill(gx, gy + mobHeight, gx + gaugeW, gy + gaugeH, 0xFF00E676);
        }

        int midY = gy + gaugeH / 2;
        ctx.fill(gx - 3, midY, gx + gaugeW + 3, midY + 1, 0xAAFFFFFF);

        int needleY = gy + mobHeight;
        ctx.fill(gx - 5, needleY - 1, gx + gaugeW + 5, needleY + 2, 0xFFFFEB3B);

        int playerPct = Math.round(displayedSupport * 100.0f);
        ctx.drawCenteredTextWithShadow(tr, Text.literal(isDuo ? "ДУО" : "ТЫ"), gx + gaugeW / 2, gy + gaugeH + 5, 0xFF69F0AE);
        ctx.drawCenteredTextWithShadow(tr, Text.literal(playerPct + "%"), gx + gaugeW / 2, gy + gaugeH + 15, 0xFFFFFFFF);
    }

    private static void renderNeonWordPillsRow(DrawContext ctx, TextRenderer tr, int centerX, int y, int maxRowWidth, List<String> words, boolean isDrunk, long nowMs) {
        if (words.isEmpty()) return;

        int padX = 7;
        int gap = 6;
        int pillH = 16;

        int totalW = 0;
        for (String w : words) {
            totalW += tr.getWidth(w.toUpperCase(Locale.ROOT)) + padX * 2 + gap;
        }
        totalW -= gap;

        if (totalW > maxRowWidth) {
            padX = 4;
            gap = 4;
            totalW = 0;
            for (String w : words) {
                totalW += tr.getWidth(w.toUpperCase(Locale.ROOT)) + padX * 2 + gap;
            }
            totalW -= gap;
        }

        int curX = centerX - totalW / 2;
        double sec = nowMs / 1000.0;
        for (int i = 0; i < words.size(); i++) {
            String word = words.get(i);
            String upper = word.toUpperCase(Locale.ROOT);
            int wText = tr.getWidth(upper);
            int pillW = wText + padX * 2;

            // If player drank alcohol ("Храбрая вода"), word pills gently sway up/down & sideways!
            int offsetX = isDrunk ? (int) Math.round(Math.sin(sec * 3.8 + i * 1.4) * 4.0) : 0;
            int offsetY = isDrunk ? (int) Math.round(Math.cos(sec * 4.5 + i * 1.9) * 3.0) : 0;

            int px = curX + offsetX;
            int py = y + offsetY;

            ctx.fill(px, py, px + pillW, py + pillH, 0xCC0D1B2A);
            ctx.drawBorder(px, py, pillW, pillH, isDrunk ? 0xFFCE93D8 : 0xFF00E5FF);
            ctx.drawTextWithShadow(tr, Text.literal(upper), px + padX, py + 4, 0xFF69F0AE);

            curX += pillW + gap;
        }
    }

    private static void renderEntityPortrait(DrawContext ctx, int x1, int y1, int x2, int y2, LivingEntity entity, boolean isPlayer) {
        try {
            float height = Math.max(0.6f, entity.getHeight());
            int scale = isPlayer ? 26 : (int) Math.max(18, Math.min(36, 52.0f / height));
            float lookX = isPlayer ? (x1 + x2) / 2.0f + 18.0f : (x1 + x2) / 2.0f - 18.0f;
            float lookY = (y1 + y2) / 2.0f - 6.0f;
            InventoryScreen.drawEntity(ctx, x1, y1, x2, y2, scale, 0.0625f, lookX, lookY, entity);
        } catch (Throwable ignored) {
        }
    }
}
