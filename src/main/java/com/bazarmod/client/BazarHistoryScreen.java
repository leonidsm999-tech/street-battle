package com.bazarmod.client;

import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.text.OrderedText;
import net.minecraft.text.Text;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

public class BazarHistoryScreen extends Screen {
    private static final int NOKIA_CASING_DARK  = 0xFF1E2430;
    private static final int NOKIA_CASING_EDGE  = 0xFF5C6B80;
    private static final int NOKIA_SILVER_PLATE = 0xFFA7B3C2;
    private static final int NOKIA_LCD_BG       = 0xF29BBC0F;
    private static final int NOKIA_LCD_ALT      = 0xFF8BAC0F;
    private static final int NOKIA_INK          = 0xFF0F380F;
    private static final int NOKIA_INK_MID      = 0xFF306230;

    private final Screen parent;
    private int selectedIndex = 0;
    private int listScrollOffset = 0;
    private int detailScrollOffset = 0;

    public BazarHistoryScreen(Screen parent) {
        super(Text.literal("Журнал вызовов и СМС-архив (Nokia 3310)"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        BattleHistoryManager.ensureLoaded();

        int bottomY = this.height - 28;
        this.addDrawableChild(ButtonWidget.builder(Text.literal("⚙ Меню Nokia"), btn -> {
            if (this.client != null) {
                this.client.setScreen(new BazarConfigScreen(this));
            }
        }).dimensions(20, bottomY, 118, 20).build());

        this.addDrawableChild(ButtonWidget.builder(Text.literal("🗑 Очистить СМС"), btn -> {
            BattleHistoryManager.clearHistory();
            selectedIndex = 0;
            listScrollOffset = 0;
            detailScrollOffset = 0;
        }).dimensions(144, bottomY, 122, 20).build());

        this.addDrawableChild(ButtonWidget.builder(Text.literal("Назад"), btn -> close())
                .dimensions(this.width - 100, bottomY, 80, 20)
                .build());
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (super.mouseClicked(mouseX, mouseY, button)) {
            return true;
        }
        List<BattleHistoryManager.BattleRecord> records = BattleHistoryManager.getRecords();
        int leftPanelX = 20;
        int leftPanelW = Math.min(185, this.width / 3);
        int topY = 34;
        int panelH = this.height - 70;

        if (mouseX >= leftPanelX && mouseX <= leftPanelX + leftPanelW && mouseY >= topY && mouseY <= topY + panelH) {
            int rowH = 30;
            int relY = (int) (mouseY - topY);
            int clickedIdx = listScrollOffset + (relY / rowH);
            if (clickedIdx >= 0 && clickedIdx < records.size()) {
                selectedIndex = clickedIdx;
                detailScrollOffset = 0;
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
        List<BattleHistoryManager.BattleRecord> records = BattleHistoryManager.getRecords();
        int leftPanelW = Math.min(185, this.width / 3);
        int delta = verticalAmount > 0 ? -1 : 1;

        if (mouseX <= 20 + leftPanelW) {
            int maxScroll = Math.max(0, records.size() - 6);
            listScrollOffset = Math.max(0, Math.min(maxScroll, listScrollOffset + delta));
        } else {
            detailScrollOffset = Math.max(0, detailScrollOffset + delta * 14);
        }
        return true;
    }

    private String clean(String s) {
        return s == null ? "" : s.replaceAll("§.", "");
    }

    @Override
    public void renderBackground(DrawContext ctx, int mouseX, int mouseY, float delta) {
        // Override default 1.21.1 Gaussian menu blur so the Nokia 3310 SMS Archive stays 100% crisp!
        ctx.fill(0, 0, this.width, this.height, 0x7A080A0F);

        // Outer Nokia phone casing + silver faceplate
        ctx.fill(10, 5, this.width - 10, this.height - 4, NOKIA_CASING_DARK);
        ctx.drawBorder(10, 5, this.width - 20, this.height - 9, NOKIA_CASING_EDGE);
        ctx.fill(15, 22, this.width - 15, this.height - 32, NOKIA_SILVER_PLATE);
    }

    @Override
    public void render(DrawContext ctx, int mouseX, int mouseY, float delta) {
        int centerX = this.width / 2;
        super.render(ctx, mouseX, mouseY, delta);

        String clock = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm"));
        ctx.drawText(this.textRenderer, Text.literal("BAZAR-GSM"), 20, 10, 0xFF9BBC0F, false);
        ctx.drawCenteredTextWithShadow(this.textRenderer,
                Text.literal("NOKIA 3310  •  ЖУРНАЛ СТРЕЛОК И СМС-АРХИВ"),
                centerX, 10, 0xFF9BBC0F);
        ctx.drawText(this.textRenderer, Text.literal(clock), this.width - 20 - this.textRenderer.getWidth(clock), 10, 0xFF9BBC0F, false);

        List<BattleHistoryManager.BattleRecord> records = BattleHistoryManager.getRecords();

        int leftX = 20;
        int leftW = Math.min(185, this.width / 3);
        int topY = 34;
        int panelH = this.height - 70;

        // Left LCD Panel: Call Log
        ctx.fill(leftX, topY, leftX + leftW, topY + panelH, NOKIA_LCD_BG);
        ctx.drawBorder(leftX, topY, leftW, panelH, NOKIA_INK);

        // Right LCD Panel: SMS Breakdown
        int rightX = leftX + leftW + 8;
        int rightW = this.width - rightX - 20;
        ctx.fill(rightX, topY, rightX + rightW, topY + panelH, NOKIA_LCD_BG);
        ctx.drawBorder(rightX, topY, rightW, panelH, NOKIA_INK);

        if (records.isEmpty()) {
            String empty1 = "Журнал вызовов пуст!";
            String empty2 = "Ударь моба или введи /bazar test";
            ctx.drawText(this.textRenderer, Text.literal(empty1), rightX + rightW / 2 - this.textRenderer.getWidth(empty1) / 2, topY + panelH / 2 - 10, NOKIA_INK, false);
            ctx.drawText(this.textRenderer, Text.literal(empty2), rightX + rightW / 2 - this.textRenderer.getWidth(empty2) / 2, topY + panelH / 2 + 6, NOKIA_INK_MID, false);
            return;
        }

        if (selectedIndex >= records.size()) selectedIndex = 0;

        // Render Left Call List
        int rowH = 30;
        int maxVisibleRows = panelH / rowH;
        for (int i = 0; i < maxVisibleRows; i++) {
            int idx = listScrollOffset + i;
            if (idx >= records.size()) break;

            BattleHistoryManager.BattleRecord rec = records.get(idx);
            int ry = topY + i * rowH;
            boolean isSelected = (idx == selectedIndex);

            int bg = isSelected ? NOKIA_INK : ((i % 2 == 0) ? NOKIA_LCD_ALT : NOKIA_LCD_BG);
            int fgMain = isSelected ? 0xFF9BBC0F : NOKIA_INK;
            int fgSub = isSelected ? 0xFF8BAC0F : NOKIA_INK_MID;

            ctx.fill(leftX + 1, ry + 1, leftX + leftW - 1, ry + rowH - 1, bg);
            ctx.fill(leftX + 1, ry + rowH - 1, leftX + leftW - 1, ry + rowH, NOKIA_INK_MID);

            String badge = rec.win ? "[+] " : "[-] ";
            String mobTitle = badge + clean(rec.mobName);
            if (this.textRenderer.getWidth(mobTitle) > leftW - 10) {
                mobTitle = mobTitle.substring(0, Math.max(6, Math.min(mobTitle.length(), 20))) + "..";
            }
            ctx.drawText(this.textRenderer, Text.literal(mobTitle), leftX + 6, ry + 5, fgMain, false);

            String sub = (rec.timestamp != null ? rec.timestamp : "") + " | " + rec.score + "/100";
            ctx.drawText(this.textRenderer, Text.literal(sub), leftX + 6, ry + 17, fgSub, false);
        }

        // Render Right SMS Breakdown
        BattleHistoryManager.BattleRecord sel = records.get(selectedIndex);
        int innerX = rightX + 10;
        int innerW = rightW - 20;
        int curY = topY + 10 - detailScrollOffset;
        int maxY = topY + panelH - 8;

        curY = drawHeaderLine(ctx, innerX, curY, topY, maxY,
                (sel.win ? "ПОБЕДА: " : "СЛИВ: ") + clean(sel.mobName).toUpperCase(Locale.ROOT)
                        + " | " + sel.score + "/100 (+" + sel.xpGained + " XP)",
                NOKIA_INK);

        if (sel.rankTitle != null && !sel.rankTitle.isBlank()) {
            curY = drawHeaderLine(ctx, innerX, curY, topY, maxY,
                    "Ранг после стрелки: " + clean(sel.rankTitle), NOKIA_INK_MID);
        }
        curY += 4;

        curY = drawHeaderLine(ctx, innerX, curY, topY, maxY, "1. ПРЕДЪЯВА МОБА:", NOKIA_INK);
        if (sel.mobDissLines != null) {
            for (String line : sel.mobDissLines) {
                curY = drawWrappedBlock(ctx, innerX + 6, curY, innerW - 6, topY, maxY, "• " + clean(line), NOKIA_INK);
            }
        }
        curY += 5;

        curY = drawHeaderLine(ctx, innerX, curY, topY, maxY, "2. ТВОЙ ОТВЕТ В МИКРОФОН:", NOKIA_INK);
        String transcript = (sel.playerTranscript == null || sel.playerTranscript.isBlank())
                ? "[Нет расшифровки]"
                : "«" + clean(sel.playerTranscript) + "»";
        curY = drawWrappedBlock(ctx, innerX + 6, curY, innerW - 6, topY, maxY, transcript, NOKIA_INK);
        curY += 5;

        curY = drawHeaderLine(ctx, innerX, curY, topY, maxY, "3. СЛОВА СУФЛЕРА:", NOKIA_INK);
        Set<String> usedLower = new HashSet<>();
        if (sel.usedWords != null) {
            for (String u : sel.usedWords) usedLower.add(u.toLowerCase(Locale.ROOT).trim());
        }
        StringBuilder sb = new StringBuilder();
        if (sel.promptWords != null) {
            for (String pw : sel.promptWords) {
                boolean hit = usedLower.stream().anyMatch(u -> u.contains(pw.toLowerCase(Locale.ROOT)) || pw.toLowerCase(Locale.ROOT).contains(u));
                sb.append(hit ? "[+" + pw + "] " : "[-" + pw + "] ");
            }
        }
        curY = drawWrappedBlock(ctx, innerX + 6, curY, innerW - 6, topY, maxY, sb.toString().trim(), NOKIA_INK_MID);
        curY += 5;

        curY = drawHeaderLine(ctx, innerX, curY, topY, maxY, "4. РАЗБОР ОТ СМОТРЯЩЕГО:", NOKIA_INK);
        if (sel.bestPunch != null && !sel.bestPunch.isBlank()) {
            curY = drawWrappedBlock(ctx, innerX + 6, curY, innerW - 6, topY, maxY,
                    "Панч: " + clean(sel.bestPunch), NOKIA_INK);
        }
        if (sel.judgeComment != null && !sel.judgeComment.isBlank()) {
            curY = drawWrappedBlock(ctx, innerX + 6, curY, innerW - 6, topY, maxY,
                    clean(sel.judgeComment), NOKIA_INK);
        }
        curY += 5;

        if (sel.mobReaction != null && !sel.mobReaction.isBlank()) {
            curY = drawHeaderLine(ctx, innerX, curY, topY, maxY, "5. ОТВЕТКА МОБА:", NOKIA_INK);
            drawWrappedBlock(ctx, innerX + 6, curY, innerW - 6, topY, maxY,
                    "«" + clean(sel.mobReaction) + "»", NOKIA_INK_MID);
        }
    }

    private int drawHeaderLine(DrawContext ctx, int x, int y, int minY, int maxY, String text, int color) {
        if (y >= minY + 4 && y + 10 <= maxY) {
            ctx.drawText(this.textRenderer, Text.literal(text), x, y, color, false);
        }
        return y + 12;
    }

    private int drawWrappedBlock(DrawContext ctx, int x, int y, int maxW, int minY, int maxY, String text, int color) {
        List<OrderedText> lines = this.textRenderer.wrapLines(Text.literal(text), Math.max(40, maxW));
        for (OrderedText line : lines) {
            if (y >= minY + 4 && y + 10 <= maxY) {
                ctx.drawText(this.textRenderer, line, x, y, color, false);
            }
            y += 11;
        }
        return y + 2;
    }

    @Override
    public boolean shouldPause() {
        return false;
    }

    @Override
    public void close() {
        if (this.client != null) {
            this.client.setScreen(this.parent);
        }
    }
}
