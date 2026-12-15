package com.bazarmod.client;

import com.bazarmod.BazarConfig;
import com.bazarmod.BazarNetworking;
import com.bazarmod.GeminiJudgeClient;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.text.OrderedText;
import net.minecraft.text.Style;
import net.minecraft.text.Text;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;

public class BazarConfigScreen extends Screen {
    private static final int NOKIA_CASING_DARK  = 0xFF1E2430;
    private static final int NOKIA_CASING_EDGE  = 0xFF5C6B80;
    private static final int NOKIA_SILVER_PLATE = 0xFFA7B3C2;
    private static final int NOKIA_SILVER_SHINE = 0xFFD5DFEB;
    private static final int NOKIA_LCD_BG       = 0xF59BBC0F;
    private static final int NOKIA_INK          = 0xFF0F380F;
    private static final int NOKIA_INK_MID      = 0xFF306230;

    private final Screen parent;

    private TextFieldWidget apiKeyField;
    private TextFieldWidget modelField;
    private TextFieldWidget proxyHostField;
    private TextFieldWidget proxyPortField;
    private TextFieldWidget durationField;
    private TextFieldWidget minScoreField;
    private ButtonWidget ringtoneButton;
    private ButtonWidget testApiButton;

    private boolean maskApiKey = true;
    private boolean mockMode;
    private String selectedRingtoneId;
    private boolean testingApi = false;
    private String apiTestStatus = "";
    private int apiTestStatusColor = NOKIA_INK;

    public BazarConfigScreen(Screen parent) {
        super(Text.literal("Настройки Дворовой Стрелки (Bazar Battle)"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        BazarConfig cfg = BazarConfig.get();
        this.mockMode = cfg.mockMode;
        this.selectedRingtoneId = (cfg.ringtoneId == null || cfg.ringtoneId.isBlank()) ? "battle_theme" : cfg.ringtoneId;

        int centerX = this.width / 2;
        int fieldW = 244;
        int leftX = centerX - fieldW / 2;
        int y = 33;
        int rowStep = 28;

        // 1. API Key + Eye toggle button
        this.apiKeyField = new TextFieldWidget(this.textRenderer, leftX, y, fieldW - 26, 16, Text.literal("API Ключ Gemini"));
        this.apiKeyField.setMaxLength(256);
        this.apiKeyField.setText(cfg.apiKey);
        this.apiKeyField.setPlaceholder(Text.literal("AIzaSy... (ключ Google AI Studio)"));
        this.apiKeyField.setRenderTextProvider((text, firstIdx) -> {
            if (maskApiKey && !text.isEmpty()) {
                return OrderedText.styledForwardsVisitedString("•".repeat(text.length()), Style.EMPTY);
            }
            return OrderedText.styledForwardsVisitedString(text, Style.EMPTY);
        });
        this.addDrawableChild(this.apiKeyField);

        this.addDrawableChild(ButtonWidget.builder(Text.literal("👁"), btn -> maskApiKey = !maskApiKey)
                .dimensions(leftX + fieldW - 22, y - 1, 22, 18)
                .build());
        y += rowStep;

        // 2. Gemini Model + Quick Preset Switcher [↻]
        this.modelField = new TextFieldWidget(this.textRenderer, leftX, y, fieldW - 26, 16, Text.literal("Модель Gemini"));
        this.modelField.setMaxLength(100);
        this.modelField.setText(cfg.model);
        this.modelField.setPlaceholder(Text.literal("auto (автовыбор свободной модели)"));
        this.addDrawableChild(this.modelField);

        this.addDrawableChild(ButtonWidget.builder(Text.literal("↻"), btn -> {
            java.util.List<String> presets = java.util.List.of(
                    "auto",
                    "gemini-3.5-flash-lite",
                    "gemini-3.8-flash",
                    "gemini-3.6-flash",
                    "gemini-3.1-flash-lite",
                    "gemini-2.5-flash-lite"
            );
            String cur = this.modelField.getText().trim();
            int idx = presets.indexOf(cur);
            String next = presets.get((idx + 1) % presets.size());
            this.modelField.setText(next);
        }).dimensions(leftX + fieldW - 22, y - 1, 22, 18).build());
        y += rowStep;

        // 3. Proxy Host & Port
        this.proxyHostField = new TextFieldWidget(this.textRenderer, leftX, y, 168, 16, Text.literal("Прокси Хост"));
        this.proxyHostField.setMaxLength(120);
        this.proxyHostField.setText(cfg.proxyHost);
        this.proxyHostField.setPlaceholder(Text.literal("127.0.0.1 (пусто = без прокси)"));
        this.addDrawableChild(this.proxyHostField);

        this.proxyPortField = new TextFieldWidget(this.textRenderer, leftX + 174, y, fieldW - 174, 16, Text.literal("Порт"));
        this.proxyPortField.setMaxLength(6);
        this.proxyPortField.setText(cfg.proxyPort > 0 ? String.valueOf(cfg.proxyPort) : "");
        this.proxyPortField.setPlaceholder(Text.literal("Порт"));
        this.addDrawableChild(this.proxyPortField);
        y += rowStep;

        // 4. Duration (sec) & Min Score & Mock Mode
        this.durationField = new TextFieldWidget(this.textRenderer, leftX, y, 66, 16, Text.literal("Секунды"));
        this.durationField.setMaxLength(3);
        this.durationField.setText(String.valueOf(cfg.battleDurationSec));
        this.addDrawableChild(this.durationField);

        this.minScoreField = new TextFieldWidget(this.textRenderer, leftX + 72, y, 66, 16, Text.literal("Порог"));
        this.minScoreField.setMaxLength(3);
        this.minScoreField.setText(String.valueOf(cfg.minWinScore));
        this.addDrawableChild(this.minScoreField);

        this.addDrawableChild(ButtonWidget.builder(getMockLabel(), btn -> {
            mockMode = !mockMode;
            btn.setMessage(getMockLabel());
        }).dimensions(leftX + 144, y - 1, fieldW - 144, 18).build());
        y += rowStep;

        // 5. Nokia 3310 Ringtone Switcher + Preview button
        this.ringtoneButton = ButtonWidget.builder(getRingtoneLabel(), btn -> {
            this.selectedRingtoneId = BattleMusicSoundInstance.getNextRingtoneId(this.selectedRingtoneId);
            btn.setMessage(getRingtoneLabel());
            BattleMusicSoundInstance.playPreview(this.client, this.selectedRingtoneId);
        }).dimensions(leftX, y - 1, fieldW - 30, 18).build();
        this.addDrawableChild(this.ringtoneButton);

        this.addDrawableChild(ButtonWidget.builder(Text.literal("▶"), btn -> {
            BattleMusicSoundInstance.playPreview(this.client, this.selectedRingtoneId);
        }).dimensions(leftX + fieldW - 26, y - 1, 26, 18).build());
        y += 23;

        // 6. Test API Connection + Save & Cancel
        this.testApiButton = ButtonWidget.builder(Text.literal("🔌 Тест API"), btn -> runApiTest())
                .dimensions(leftX, y, 78, 19)
                .build();
        this.addDrawableChild(this.testApiButton);

        this.addDrawableChild(ButtonWidget.builder(Text.literal("✅ Сохранить"), btn -> saveAndClose())
                .dimensions(leftX + 82, y, 102, 19)
                .build());

        this.addDrawableChild(ButtonWidget.builder(Text.literal("Отмена"), btn -> close())
                .dimensions(leftX + 188, y, fieldW - 188, 19)
                .build());
        y += 22;

        // 7. Open Battle History & Breakdowns button
        this.addDrawableChild(ButtonWidget.builder(Text.literal("📜 СМС-архив и разборы баттлов [H]"), btn -> {
            BattleMusicSoundInstance.stopPreview(this.client);
            if (this.client != null) {
                this.client.setScreen(new BazarHistoryScreen(this));
            }
        }).dimensions(leftX, y, fieldW, 18).build());
    }

    private Text getRingtoneLabel() {
        BattleMusicSoundInstance.RingtoneOption opt = BattleMusicSoundInstance.getOption(this.selectedRingtoneId);
        return Text.literal("♪ Мелодия: " + opt.displayName());
    }

    private void runApiTest() {
        if (testingApi) return;
        testingApi = true;
        apiTestStatus = "⏳ Проверяем связь с Gemini...";
        apiTestStatusColor = NOKIA_INK_MID;
        if (this.testApiButton != null) {
            this.testApiButton.active = false;
        }

        String key = this.apiKeyField.getText().trim();
        String mdl = this.modelField.getText().trim();
        String host = this.proxyHostField.getText().trim();
        int port = parseSafeInt(this.proxyPortField.getText(), 0, 0, 65535);

        GeminiJudgeClient.testConnectionAsync(key, mdl, host, port).thenAccept(res -> {
            if (this.client != null) {
                this.client.execute(() -> {
                    testingApi = false;
                    apiTestStatus = res.message();
                    apiTestStatusColor = NOKIA_INK;
                    if (this.testApiButton != null) {
                        this.testApiButton.active = true;
                    }
                });
            }
        });
    }

    private Text getMockLabel() {
        return Text.literal("Без API: " + (mockMode ? "§eДА" : "§7НЕТ"));
    }

    private void saveAndClose() {
        BattleMusicSoundInstance.stopPreview(this.client);
        BazarConfig cfg = BazarConfig.get();
        cfg.apiKey = this.apiKeyField.getText().trim();
        cfg.model = this.modelField.getText().trim().isEmpty() ? "auto" : this.modelField.getText().trim();
        GeminiJudgeClient.resetModelCooldowns();
        cfg.proxyHost = this.proxyHostField.getText().trim();
        cfg.proxyPort = parseSafeInt(this.proxyPortField.getText(), 0, 0, 65535);
        cfg.battleDurationSec = parseSafeInt(this.durationField.getText(), 15, 5, 30);
        cfg.minWinScore = parseSafeInt(this.minScoreField.getText(), 50, 1, 100);
        cfg.ringtoneId = this.selectedRingtoneId;
        cfg.mockMode = this.mockMode;
        cfg.save();

        if (this.client != null && this.client.getNetworkHandler() != null) {
            ClientPlayNetworking.send(new BazarNetworking.SyncConfigPayload(
                    cfg.apiKey,
                    cfg.model,
                    cfg.proxyHost,
                    cfg.proxyPort,
                    cfg.battleDurationSec,
                    cfg.minWinScore,
                    cfg.mockMode
            ));
        }
        close();
    }

    private int parseSafeInt(String raw, int def, int min, int max) {
        try {
            int val = Integer.parseInt(raw.trim());
            return Math.max(min, Math.min(max, val));
        } catch (Exception e) {
            return def;
        }
    }

    @Override
    public void renderBackground(DrawContext context, int mouseX, int mouseY, float delta) {
        // Override default 1.21.1 Gaussian menu blur so the Nokia 3310 LCD stays 100% crisp!
        context.fill(0, 0, this.width, this.height, 0x7A080A0F);

        int centerX = this.width / 2;
        int leftX = centerX - 122;

        // Outer Nokia 3310 casing
        context.fill(leftX - 16, 4, leftX + 260, 232, NOKIA_CASING_DARK);
        context.drawBorder(leftX - 16, 4, 276, 228, NOKIA_CASING_EDGE);

        // Silver faceplate frame
        context.fill(leftX - 11, 17, leftX + 255, 226, NOKIA_SILVER_PLATE);
        context.fill(leftX - 11, 17, leftX + 255, 18, NOKIA_SILVER_SHINE);

        // Crisp Green-Yellow Nokia LCD Panel
        context.fill(leftX - 8, 19, leftX + 252, 223, NOKIA_LCD_BG);
        context.drawBorder(leftX - 8, 19, 260, 204, NOKIA_INK);
    }

    @Override
    public void render(DrawContext context, int mouseX, int mouseY, float delta) {
        super.render(context, mouseX, mouseY, delta);

        int centerX = this.width / 2;
        int leftX = centerX - 122;
        int y = 23;
        int rowStep = 28;

        String clock = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm"));
        context.drawText(this.textRenderer, Text.literal("BAZAR-GSM"), leftX - 8, 7, 0xFF9BBC0F, false);
        context.drawCenteredTextWithShadow(this.textRenderer, Text.literal("NOKIA 3310 • НАСТРОЙКИ"), centerX, 7, 0xFF9BBC0F);
        context.drawText(this.textRenderer, Text.literal(clock), leftX + 252 - this.textRenderer.getWidth(clock), 7, 0xFF9BBC0F, false);

        context.drawText(this.textRenderer, Text.literal("API Ключ Gemini (Google AI Studio):"), leftX, y, NOKIA_INK, false);
        y += rowStep;

        context.drawText(this.textRenderer, Text.literal("Модель нейросети:"), leftX, y, NOKIA_INK, false);
        y += rowStep;

        context.drawText(this.textRenderer, Text.literal("HTTP Прокси (Хост и Порт):"), leftX, y, NOKIA_INK, false);
        y += rowStep;

        context.drawText(this.textRenderer, Text.literal("Сек. баттла  |  Порог  |  Режим:"), leftX, y, NOKIA_INK, false);
        y += rowStep;

        context.drawText(this.textRenderer, Text.literal("Звонок при старте стрелки [M]:"), leftX, y, NOKIA_INK, false);

        if (!apiTestStatus.isEmpty()) {
            int statusY = 211;
            String cleanStatus = apiTestStatus.replaceAll("§.", "");
            int sw = this.textRenderer.getWidth(cleanStatus);
            context.drawText(this.textRenderer, Text.literal(cleanStatus), centerX - sw / 2, statusY, apiTestStatusColor, false);
        }
    }

    @Override
    public boolean shouldPause() {
        return false;
    }

    @Override
    public void close() {
        BattleMusicSoundInstance.stopPreview(this.client);
        if (this.client != null) {
            this.client.setScreen(this.parent);
        }
    }
}
