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


    // =========================================================================
    // NOKIA 3310 RETRO LCD THEME PALETTE & HELPERS
    // =========================================================================
    private static final int NOKIA_BEZEL_DARK   = 0xFF222630;
    private static final int NOKIA_BEZEL_RIM    = 0xFF8B95A5;
    private static final int NOKIA_INNER_FRAME  = 0xFF14181E;
    private static final int NOKIA_LCD_BG       = 0xEB9BBC0F;
    private static final int NOKIA_LCD_SOLID    = 0xFF9BBC0F;
    private static final int NOKIA_LCD_ALT      = 0xFF8BAC0F;
    private static final int NOKIA_INK          = 0xFF0F380F;
    private static final int NOKIA_INK_MID      = 0xFF306230;

    private static void drawNokiaFrame(DrawContext ctx, int x, int y, int w, int h, int lcdBgColor, int outerAccentColor) {
        // Outer metallic/accent border + dark slate phone casing
        ctx.fill(x - 3, y - 3, x + w + 3, y + h + 3, NOKIA_BEZEL_DARK);
        ctx.drawBorder(x - 3, y - 3, w + 6, h + 6, outerAccentColor);
        ctx.drawBorder(x - 1, y - 1, w + 2, h + 2, NOKIA_INNER_FRAME);
        // Monochrome green-yellow LCD screen
        ctx.fill(x, y, x + w, y + h, lcdBgColor);
    }

    private static void drawNokiaSignalBars(DrawContext ctx, int x, int y, int inkColor) {
        // 4 ascending signal bars like Nokia 3310 top-left indicator
        for (int b = 0; b < 4; b++) {
            int barH = 2 + b * 2;
            int bx = x + b * 3;
            int by = y + (8 - barH);
            ctx.fill(bx, by, bx + 2, by + barH, inkColor);
        }
    }

    private static void drawNokiaBatteryIcon(DrawContext ctx, int x, int y, int levelBars, int inkColor) {
        // Classic Nokia battery icon on top-right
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

            int alphaBg = (int) (0xEE * fadeOut);
            int alphaSolid = (int) (0xFF * fadeOut);
            if (alphaSolid <= 4) return;

            int leftEdge = (int) (-centerX * (1.0 - easeOut));
            int rightEdge = (int) (centerX + centerX * (1.0 - easeOut));

            // Dual dark-slate Nokia phone halves slamming together
            ctx.fill(leftEdge, 0, leftEdge + centerX, screenH, (alphaBg << 24) | 0x1A1E26);
            ctx.fill(rightEdge, 0, rightEdge + centerX + 2, screenH, (alphaBg << 24) | 0x242024);

            // Retro LCD flash on impact
            if (t >= 0.22 && t <= 0.34) {
                double flashAlpha = (1.0 - (t - 0.22) / 0.12) * 0.40;
                int fa = (int) (255 * flashAlpha);
                ctx.fill(0, 0, screenW, screenH, (fa << 24) | 0x9BBC0F);
            }

            // Central Nokia 3310 Wide Screen Frame
            int phoneW = Math.min(screenW - 24, 410);
            int phoneH = Math.min(screenH - 24, 186);
            int px = centerX - phoneW / 2;
            int py = centerY - phoneH / 2;

            int bezelColor = (alphaSolid << 24) | 0x222630;
            int rimColor = (alphaSolid << 24) | 0x8B95A5;
            int lcdColor = (alphaSolid << 24) | 0x9BBC0F;
            int lcdAltColor = (alphaSolid << 24) | 0x8BAC0F;
            int inkColor = (alphaSolid << 24) | 0x0F380F;
            int midInkColor = (alphaSolid << 24) | 0x306230;

            // Phone outer casing & speaker grille
            ctx.fill(px - 8, py - 14, px + phoneW + 8, py + phoneH + 14, bezelColor);
            ctx.drawBorder(px - 8, py - 14, phoneW + 16, phoneH + 28, rimColor);
            // Earpiece dots
            for (int d = -2; d <= 2; d++) {
                ctx.fill(centerX + d * 6 - 1, py - 9, centerX + d * 6 + 1, py - 7, rimColor);
            }
            // LCD Screen
            ctx.fill(px, py, px + phoneW, py + phoneH, lcdColor);
            ctx.drawBorder(px, py, phoneW, phoneH, inkColor);

            // Nokia Top Status Bar (Signal + NOKIA + BAZAR-GSM + Battery)
            drawNokiaSignalBars(ctx, px + 6, py + 4, inkColor);
            drawLcdText(ctx, tr, "BAZAR-GSM", px + 21, py + 4, inkColor);
            drawLcdCentered(ctx, tr, "NOKIA 3310", centerX, py + 4, inkColor);
            drawNokiaBatteryIcon(ctx, px + phoneW - 21, py + 4, 4, inkColor);
            ctx.fill(px + 4, py + 15, px + phoneW - 4, py + 16, inkColor);

            // Incoming Call Banner
            drawLcdCentered(ctx, tr, "☎ ВХОДЯЩАЯ СТРЕЛКА  •  РАУНДОВ: " + maxRounds, centerX, py + 19, inkColor);
            ctx.fill(px + 4, py + 29, px + phoneW - 4, py + 30, midInkColor);

            // Left Fighter Card (Player) sliding with leftEdge offset
            int slideOffsetLeft = (int) (-90 * (1.0 - easeOut));
            int slideOffsetRight = (int) (90 * (1.0 - easeOut));

            int cardW = (phoneW - 56) / 2;
            int cardH = phoneH - 64;
            int leftCardX = px + 8 + slideOffsetLeft;
            int rightCardX = px + phoneW - 8 - cardW + slideOffsetRight;
            int cardsY = py + 34;

            // Player LCD Box
            ctx.fill(leftCardX, cardsY, leftCardX + cardW, cardsY + cardH, lcdAltColor);
            ctx.drawBorder(leftCardX, cardsY, cardW, cardH, inkColor);
            int pPortSize = Math.min(50, cardH - 36);
            int pPortX = leftCardX + (cardW - pPortSize) / 2;
            int pPortY = cardsY + 5;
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
            drawLcdCentered(ctx, tr, teamLabel, leftCardX + cardW / 2, pPortY + pPortSize + 5, inkColor);
            String subTeam = isDuo ? "ДУО-ВПИСКА" : stripFormattingCodes(playerRank);
            drawLcdCentered(ctx, tr, subTeam, leftCardX + cardW / 2, pPortY + pPortSize + 16, midInkColor);

            // Right Fighter Card (Mob)
            ctx.fill(rightCardX, cardsY, rightCardX + cardW, cardsY + cardH, lcdAltColor);
            ctx.drawBorder(rightCardX, cardsY, cardW, cardH, inkColor);
            int mPortSize = Math.min(50, cardH - 36);
            int mPortX = rightCardX + (cardW - mPortSize) / 2;
            int mPortY = cardsY + 5;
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
            drawLcdCentered(ctx, tr, mobNickClean, rightCardX + cardW / 2, mPortY + mPortSize + 5, inkColor);
            String vsCountLabel = "(" + Math.min(mobCurWins + 1, mobReqWins) + "/" + mobReqWins + ") " + stripFormattingCodes(currentTierBadge);
            drawLcdCentered(ctx, tr, vsCountLabel, rightCardX + cardW / 2, mPortY + mPortSize + 16, midInkColor);

            // Center Pixel VS Emblem + Nokia Connecting Blocks
            if (t >= 0.16) {
                double vsProg = Math.min(1.0, (t - 0.16) / 0.16);
                float vsScale = (float) (2.0 + 1.4 * Math.pow(1.0 - vsProg, 2.0));
                int vsBoxW = 28;
                int vsBoxH = 18;
                ctx.fill(centerX - vsBoxW / 2, cardsY + cardH / 2 - 16, centerX + vsBoxW / 2, cardsY + cardH / 2 + 2, inkColor);

                ctx.getMatrices().push();
                ctx.getMatrices().scale(vsScale, vsScale, 1.0f);
                int scaledCenterX = (int) (centerX / vsScale);
                int scaledCenterY = (int) ((cardsY + cardH / 2 - 11) / vsScale);
                drawLcdCentered(ctx, tr, "VS", scaledCenterX, scaledCenterY, lcdColor);
                ctx.getMatrices().pop();

                // 4 Nokia call-connecting LCD squares
                int activeDot = Math.min(3, (int) (t * 4.5));
                int dotSize = 5;
                int dotGap = 3;
                int totalDotsW = 4 * dotSize + 3 * dotGap;
                int dotsStartX = centerX - totalDotsW / 2;
                int dotsY = cardsY + cardH / 2 + 8;
                for (int d = 0; d < 4; d++) {
                    int dx = dotsStartX + d * (dotSize + dotGap);
                    int c = (d <= activeDot) ? inkColor : midInkColor;
                    ctx.fill(dx, dotsY, dx + dotSize, dotsY + dotSize, c);
                }
            }

            // Bottom Nokia Soft-Keys Bar
            int softY = py + phoneH - 14;
            ctx.fill(px + 4, softY - 2, px + phoneW - 4, softY - 1, inkColor);
            drawLcdText(ctx, tr, "Опции", px + 8, softY + 1, inkColor);
            drawLcdCentered(ctx, tr, "[ ОТВЕТИТЬ ]", centerX, softY + 1, inkColor);
            String rightSoft = "Сброс";
            drawLcdText(ctx, tr, rightSoft, px + phoneW - 8 - tr.getWidth(rightSoft), softY + 1, inkColor);
            return;
        }

        // =========================================================================
        // 2 & 3. NOKIA 3310 IN-BATTLE HUD + SPECTATOR SIGNAL GAUGE
        // =========================================================================
        if (phase == BattlePhase.MOB_ROUND || phase == BattlePhase.PLAYER_ROUND) {
            boolean isMobTurn = (phase == BattlePhase.MOB_ROUND);
            long totalPhaseMs = Math.max(1L, phaseEndMs - phaseStartMs);
            double remainingSec = Math.max(0.0, (phaseEndMs - now) / 1000.0);
            double progressRatio = Math.max(0.0, Math.min(1.0, (double) (phaseEndMs - now) / totalPhaseMs));

            // --- TOP: NOKIA MINI-LCD STATUS DISPLAY ---
            int topW = Math.min(screenW - 76, 360);
            int topX = centerX - topW / 2;

            boolean hasRule = !currentRuleTitle.isEmpty();
            boolean hasState = !playerStateLabel.isEmpty();
            boolean hasJudgeNote = !interRoundJudgeNote.isEmpty();
            boolean hasNudge = !nudgeBannerText.isEmpty() && now < nudgeBannerExpireMs;
            int extraLines = (hasRule ? 1 : 0) + (hasState ? 1 : 0) + (hasJudgeNote ? 1 : 0) + (hasNudge ? 1 : 0);
            int topH = 26 + extraLines * 10;

            int topAccent = isMobTurn ? 0xFFFF5252 : ("BLITZ".equals(currentRuleId) ? 0xFFFFD54F : NOKIA_BEZEL_RIM);
            drawNokiaFrame(ctx, topX, 6, topW, topH, NOKIA_LCD_BG, topAccent);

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

            // Segmented LCD Timer Bar
            int barX = topX + 6;
            int barY = 19;
            int barW = topW - 12;
            ctx.drawBorder(barX, barY, barW, 5, NOKIA_INK);
            int fillW = (int) ((barW - 2) * progressRatio);
            if (fillW > 0) {
                ctx.fill(barX + 1, barY + 1, barX + 1 + fillW, barY + 4, NOKIA_INK);
            }

            int nextTopY = 27;
            if (hasRule) {
                drawLcdCentered(ctx, tr, stripFormattingCodes(currentRuleTitle), centerX, nextTopY, NOKIA_INK);
                nextTopY += 10;
            }
            if (hasState) {
                drawLcdCentered(ctx, tr, stripFormattingCodes(playerStateLabel), centerX, nextTopY, NOKIA_INK_MID);
                nextTopY += 10;
            }
            if (hasJudgeNote) {
                String cleanNote = stripFormattingCodes(interRoundJudgeNote);
                String shortNote = cleanNote.length() > 64 ? cleanNote.substring(0, 61) + "..." : cleanNote;
                drawLcdCentered(ctx, tr, shortNote, centerX, nextTopY, NOKIA_INK);
                nextTopY += 10;
            }
            if (hasNudge) {
                drawLcdCentered(ctx, tr, stripFormattingCodes(nudgeBannerText), centerX, nextTopY, NOKIA_INK);
            }

            // --- RIGHT SIDE: NOKIA SIGNAL / RESPECT METER ---
            updateAndRenderSpectatorSupportGauge(ctx, tr, screenW, screenH, now, isMobTurn);

            // --- BOTTOM: NOKIA SMS / VOICE RECORDER LCD ---
            int botW = Math.min(screenW - 86, 390);
            int botX = centerX - botW / 2;

            if (isMobTurn) {
                double mobProg = Math.min(0.999, (double) (now - phaseStartMs) / totalPhaseMs);
                int lineIdx = Math.min(currentMobDissLines.size() - 1, (int) (mobProg * currentMobDissLines.size()));
                String currentLine = stripFormattingCodes(currentMobDissLines.get(lineIdx));

                List<OrderedText> subLines = tr.wrapLines(Text.literal("«" + currentLine + "»"), botW - 16);
                int subCount = Math.min(2, Math.max(1, subLines.size()));
                int botH = 34 + subCount * 11;
                int botY = screenH - botH - 6;

                drawNokiaFrame(ctx, botX, botY, botW, botH, NOKIA_LCD_BG, 0xFFFF5252);

                String speakerTag = "✉ СМС: " + stripFormattingCodes(currentMobNickname) + " [" + (lineIdx + 1) + "/" + currentMobDissLines.size() + "]";
                drawLcdText(ctx, tr, speakerTag, botX + 6, botY + 4, NOKIA_INK);
                ctx.fill(botX + 4, botY + 14, botX + botW - 4, botY + 15, NOKIA_INK);

                int subY = botY + 18;
                for (int i = 0; i < subCount; i++) {
                    drawLcdCenteredOrdered(ctx, tr, subLines.get(i), centerX, subY, NOKIA_INK);
                    subY += 11;
                }

                // Bottom softkey line
                int softY = botY + botH - 11;
                ctx.fill(botX + 4, softY - 2, botX + botW - 4, softY - 1, NOKIA_INK_MID);
                drawLcdCentered(ctx, tr, "Слушай предъяву • Готовь ответ", centerX, softY, NOKIA_INK_MID);
            } else {
                int botH = 54;
                int botY = screenH - botH - 6;
                drawNokiaFrame(ctx, botX, botY, botW, botH, NOKIA_LCD_BG, isMyTurn ? NOKIA_BEZEL_RIM : 0xFF69F0AE);

                String lastMobLine = stripFormattingCodes(currentMobDissLines.get(currentMobDissLines.size() - 1));
                String shortMobLine = lastMobLine.length() > 56 ? lastMobLine.substring(0, 53) + "..." : lastMobLine;
                drawLcdCentered(ctx, tr, "Наезд: «" + shortMobLine + "»", centerX, botY + 4, NOKIA_INK_MID);
                ctx.fill(botX + 4, botY + 14, botX + botW - 4, botY + 15, NOKIA_INK_MID);

                if ("FREESTYLE".equals(currentRuleId) || currentWords.isEmpty()) {
                    drawLcdCentered(ctx, tr, "★ ФРИСТАЙЛ БЕЗ СЛОВ — ОТВЕЧАЙ ПО СМЫСЛУ ★", centerX, botY + 20, NOKIA_INK);
                } else {
                    boolean isDrunk = "DRUNK".equals(playerStateTag);
                    renderNokiaWordKeysRow(ctx, tr, centerX, botY + 17, botW - 12, currentWords, isDrunk, now);
                }

                if (isMyTurn) {
                    float level = MicrophoneRecorder.getCurrentLevel();
                    int micLineW = botW - 24;
                    int micX = centerX - micLineW / 2;
                    int micY = botY + 35;
                    ctx.drawBorder(micX, micY, micLineW, 5, NOKIA_INK);
                    int activeW = (int) ((micLineW - 2) * level);
                    if (activeW > 0) {
                        ctx.fill(micX + 1, micY + 1, micX + 1 + activeW, micY + 4, NOKIA_INK);
                    }

                    String micPrompt = level > 0.08f
                            ? "● ЗАПИСЬ ИДЁТ — ДАВИ!   [X] Перекур"
                            : "● МИКРОФОН / ЧАТ [T]   [X] Перекур";
                    drawLcdCentered(ctx, tr, micPrompt, centerX, botY + 43, NOKIA_INK);
                } else {
                    drawLcdCentered(ctx, tr, "ОЧЕРЕДЬ НАПАРНИКА (" + partnerName + ") — ПОДДЕРЖИ КЕНТА!", centerX, botY + 39, NOKIA_INK);
                }
            }
            return;
        }

        // =========================================================================
        // 4. NOKIA EVALUATING DIALOG
        // =========================================================================
        if (phase == BattlePhase.EVALUATING) {
            int boxW = 290;
            int boxH = 38;
            int bx = centerX - boxW / 2;
            int by = screenH - boxH - 12;
            drawNokiaFrame(ctx, bx, by, boxW, boxH, NOKIA_LCD_BG, 0xFFFFD54F);

            drawLcdCentered(ctx, tr, "⌛ СМОТРЯЩИЙ СЧИТАЕТ БАЛЛЫ (" + currentRound + "/" + maxRounds + ")", centerX, by + 5, NOKIA_INK);

            // Animated 10-block Nokia progress bar
            int blocks = 10;
            int bW = 14;
            int gap = 3;
            int totalB = blocks * bW + (blocks - 1) * gap;
            int startBX = centerX - totalB / 2;
            int animPos = (int) ((now / 180L) % blocks);
            for (int i = 0; i < blocks; i++) {
                int xPos = startBX + i * (bW + gap);
                boolean lit = (i == animPos || i == (animPos + 1) % blocks);
                ctx.fill(xPos, by + 18, xPos + bW, by + 23, lit ? NOKIA_INK : NOKIA_INK_MID);
            }
            drawLcdCentered(ctx, tr, "Обработка ответа и реакции моба...", centerX, by + 27, NOKIA_INK_MID);
            return;
        }

        // =========================================================================
        // 5. NOKIA 3310 POST-BATTLE SMS REPORT CARD
        // =========================================================================
        if (phase == BattlePhase.VERDICT && lastVerdict != null) {
            int boxW = Math.min(screenW - 24, 420);
            int boxH = 168;
            int x1 = centerX - boxW / 2;
            int y1 = centerY - boxH / 2;

            boolean isDraw = !lastVerdict.win()
                    && lastVerdict.finalSupportGauge() >= 0.47f
                    && lastVerdict.finalSupportGauge() <= 0.53f;
            int borderColor = lastVerdict.win() ? 0xFF55FF55 : (isDraw ? 0xFFFFD700 : 0xFFFF5555);

            drawNokiaFrame(ctx, x1, y1, boxW, boxH, NOKIA_LCD_SOLID, borderColor);

            // Nokia top bar
            drawNokiaSignalBars(ctx, x1 + 6, y1 + 4, NOKIA_INK);
            String statusLabel = lastVerdict.win()
                    ? "ПОБЕДА В БАЗАРЕ"
                    : (isDraw ? "НИЧЬЯ • РОВНЫЙ БАЗАР" : "ТЕБЯ ПЕРЕБАЗАРИЛИ");
            String header = statusLabel + " | " + lastVerdict.score() + "/100 (+" + lastVerdict.xpGained() + " XP)";
            drawLcdCentered(ctx, tr, header, centerX, y1 + 5, NOKIA_INK);
            drawNokiaBatteryIcon(ctx, x1 + boxW - 20, y1 + 4, 4, NOKIA_INK);
            ctx.fill(x1 + 4, y1 + 15, x1 + boxW - 4, y1 + 16, NOKIA_INK);

            String progLine = "Ранг: " + stripFormattingCodes(lastVerdict.rankTitle())
                    + " | Против " + stripFormattingCodes(currentMobName) + ": " + lastVerdict.mobWinsAfter() + "/" + lastVerdict.mobWinsRequired()
                    + (lastVerdict.newlyDominated() ? " [БОИТСЯ!]" : "");
            drawLcdCentered(ctx, tr, progLine, centerX, y1 + 19, NOKIA_INK);

            Set<String> usedLower = new HashSet<>();
            for (String w : lastVerdict.usedWords()) {
                usedLower.add(w.toLowerCase(Locale.ROOT).trim());
            }
            StringBuilder wordStatus = new StringBuilder("Слова: ");
            for (String pw : lastVerdict.promptWords()) {
                boolean hit = usedLower.stream().anyMatch(u -> u.contains(pw.toLowerCase(Locale.ROOT)) || pw.toLowerCase(Locale.ROOT).contains(u));
                wordStatus.append(hit ? "[+" + pw + "] " : "[-" + pw + "] ");
            }
            drawLcdCentered(ctx, tr, wordStatus.toString().trim(), centerX, y1 + 31, NOKIA_INK_MID);
            ctx.fill(x1 + 4, y1 + 42, x1 + boxW - 4, y1 + 43, NOKIA_INK_MID);

            int curY = y1 + 46;
            List<OrderedText> punchLines = tr.wrapLines(Text.literal("Панч: " + stripFormattingCodes(lastVerdict.bestPunch())), boxW - 18);
            for (int i = 0; i < Math.min(2, punchLines.size()); i++) {
                drawLcdCenteredOrdered(ctx, tr, punchLines.get(i), centerX, curY, NOKIA_INK);
                curY += 11;
            }
            curY += 2;

            List<OrderedText> judgeLines = tr.wrapLines(Text.literal("Смотрящий: " + stripFormattingCodes(lastVerdict.judgeComment())), boxW - 18);
            for (int i = 0; i < Math.min(3, judgeLines.size()); i++) {
                drawLcdCenteredOrdered(ctx, tr, judgeLines.get(i), centerX, curY, NOKIA_INK);
                curY += 11;
            }
            curY += 2;

            List<OrderedText> mobLines = tr.wrapLines(Text.literal(stripFormattingCodes(currentMobNickname) + ": «" + stripFormattingCodes(lastVerdict.mobReaction()) + "»"), boxW - 18);
            for (int i = 0; i < Math.min(2, mobLines.size()); i++) {
                drawLcdCenteredOrdered(ctx, tr, mobLines.get(i), centerX, curY, NOKIA_INK_MID);
                curY += 11;
            }

            int softY = y1 + boxH - 12;
            ctx.fill(x1 + 4, softY - 2, x1 + boxW - 4, softY - 1, NOKIA_INK);
            drawLcdCentered(ctx, tr, "[H] Открыть СМС-архив и расшифровку", centerX, softY, NOKIA_INK);
            return;
        }

        // =========================================================================
        // 6. NOKIA INCOMING FRIEND INVITE SMS
        // =========================================================================
        if (pendingInviteId != null && now < inviteExpireMs) {
            int boxW = Math.min(screenW - 24, 370);
            int x1 = centerX - boxW / 2;
            drawNokiaFrame(ctx, x1, 10, boxW, 22, NOKIA_LCD_BG, 0xFF55FFFF);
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

        int gaugeW = 14;
        int gaugeH = Math.min(118, screenH - 120);
        int gx = screenW - 30;
        int gy = (screenH / 2) - (gaugeH / 2);

        // Nokia signal tower frame
        drawNokiaFrame(ctx, gx - 4, gy - 14, gaugeW + 8, gaugeH + 34, NOKIA_LCD_BG, NOKIA_BEZEL_RIM);

        drawLcdCentered(ctx, tr, "МОБ", gx + gaugeW / 2, gy - 11, NOKIA_INK_MID);
        ctx.drawBorder(gx - 1, gy - 1, gaugeW + 2, gaugeH + 2, NOKIA_INK);

        int playerHeight = (int) (gaugeH * displayedSupport);
        int mobHeight = gaugeH - playerHeight;

        if (mobHeight > 0) {
            ctx.fill(gx, gy, gx + gaugeW, gy + mobHeight, NOKIA_LCD_ALT);
        }
        if (playerHeight > 0) {
            ctx.fill(gx, gy + mobHeight, gx + gaugeW, gy + gaugeH, NOKIA_INK);
        }

        // Segmented LCD horizontal lines across the tower
        for (int sy = gy + 6; sy < gy + gaugeH; sy += 6) {
            ctx.fill(gx, sy, gx + gaugeW, sy + 1, NOKIA_LCD_SOLID);
        }

        // Center 50% marker & needle
        int midY = gy + gaugeH / 2;
        ctx.fill(gx - 3, midY, gx + gaugeW + 3, midY + 1, NOKIA_INK);

        int needleY = gy + mobHeight;
        ctx.fill(gx - 3, needleY - 1, gx + gaugeW + 3, needleY + 2, NOKIA_INK);

        int playerPct = Math.round(displayedSupport * 100.0f);
        drawLcdCentered(ctx, tr, playerPct + "%", gx + gaugeW / 2, gy + gaugeH + 4, NOKIA_INK);
        drawLcdCentered(ctx, tr, isDuo ? "ДУО" : "ТЫ", gx + gaugeW / 2, gy + gaugeH + 12, NOKIA_INK_MID);
    }

    private static void renderNokiaWordKeysRow(DrawContext ctx, TextRenderer tr, int centerX, int y, int maxRowWidth, List<String> words, boolean isDrunk, long nowMs) {
        if (words.isEmpty()) return;

        int padX = 5;
        int gap = 4;
        int pillH = 14;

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

            // Nokia keypad button look
            ctx.fill(px, py, px + pillW, py + pillH, NOKIA_LCD_ALT);
            ctx.drawBorder(px, py, pillW, pillH, NOKIA_INK);
            ctx.fill(px + 1, py + pillH - 1, px + pillW, py + pillH, NOKIA_INK);
            ctx.drawText(tr, Text.literal(label), px + padX, py + 3, NOKIA_INK, false);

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
