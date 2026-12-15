package com.bazarmod.client;

import com.bazarmod.BazarMod;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.sound.MovingSoundInstance;
import net.minecraft.client.sound.PositionedSoundInstance;
import net.minecraft.client.sound.SoundInstance;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvent;
import net.minecraft.sound.SoundEvents;

import java.util.List;

public class BattleMusicSoundInstance extends MovingSoundInstance {
    public record RingtoneOption(String id, String displayName, String shortTag) {}

    public static final List<RingtoneOption> RINGTONES = List.of(
            new RingtoneOption("battle_theme", "1. Основной бит (MP3)", "БИТ"),
            new RingtoneOption("nokia_tune", "2. Nokia Tune (3310)", "NOKIA"),
            new RingtoneOption("bumer", "3. Мобильник (Бумер)", "БУМЕР"),
            new RingtoneOption("brigada", "4. Бригада (8-bit)", "БРИГАДА"),
            new RingtoneOption("pigstep", "5. Pigstep (Незер)", "PIGSTEP"),
            new RingtoneOption("silent", "6. Без мелодии (Тихо)", "ТИХО")
    );

    // Note Block pitch helper: semitones relative to F#3 (0..24), where 6 = C4, 18 = C5
    private static float nbPitch(int semitone) {
        int clamped = Math.max(0, Math.min(24, semitone));
        return (float) Math.pow(2.0, (clamped - 12) / 12.0);
    }

    // Classic Nokia Tune (Grande Valse) in semitones [semitone, durationTicks]
    private static final int[][] MELODY_NOKIA_TUNE = {
            {22, 3}, {20, 3}, {12, 6}, {14, 6},
            {19, 3}, {17, 3}, {9, 6},  {11, 6},
            {17, 3}, {15, 3}, {7, 6},  {11, 6},
            {15, 12}, {-1, 10}
    };

    // "Мобильник" (Бумер) 8-bit motif [semitone, durationTicks]
    private static final int[][] MELODY_BUMER = {
            {10, 4}, {13, 8}, {-1, 2},
            {13, 4}, {15, 4}, {13, 4}, {12, 4}, {10, 8}, {-1, 4},
            {10, 4}, {13, 8}, {-1, 2},
            {13, 4}, {17, 4}, {15, 4}, {13, 4}, {15, 10}, {-1, 8}
    };

    // "Бригада" 8-bit motif [semitone, durationTicks]
    private static final int[][] MELODY_BRIGADA = {
            {10, 6}, {13, 6}, {17, 8}, {15, 4}, {13, 6}, {12, 6},
            {10, 10}, {-1, 4},
            {10, 6}, {13, 6}, {18, 8}, {17, 4}, {15, 6}, {13, 6},
            {15, 10}, {-1, 8}
    };

    private static BattleMusicSoundInstance previewInstance = null;

    private final String ringtoneId;
    private final boolean isChiptune;
    private final int maxDurationTicks;
    private boolean stopped = false;
    private int ticksElapsed = 0;
    private int stepIndex = 0;
    private int stepTicksLeft = 0;

    public BattleMusicSoundInstance(String ringtoneId) {
        this(ringtoneId, -1);
    }

    public BattleMusicSoundInstance(String ringtoneId, int maxDurationTicks) {
        super(resolveBackingSound(ringtoneId), SoundCategory.RECORDS, SoundInstance.createRandom());
        this.ringtoneId = (ringtoneId == null || ringtoneId.isBlank()) ? "battle_theme" : ringtoneId;
        this.isChiptune = "nokia_tune".equals(this.ringtoneId)
                || "bumer".equals(this.ringtoneId)
                || "brigada".equals(this.ringtoneId);
        this.maxDurationTicks = maxDurationTicks;

        this.repeat = !this.isChiptune && !"silent".equals(this.ringtoneId);
        this.repeatDelay = 0;
        this.relative = true;
        this.attenuationType = AttenuationType.NONE;
        this.volume = (this.isChiptune || "silent".equals(this.ringtoneId)) ? 0.001f : 0.95f;
        this.pitch = 1.0f;
        this.x = 0.0;
        this.y = 0.0;
        this.z = 0.0;
    }

    private static SoundEvent resolveBackingSound(String id) {
        if ("pigstep".equals(id)) {
            return SoundEvents.MUSIC_DISC_PIGSTEP.value();
        }
        return BazarMod.BATTLE_THEME_EVENT;
    }

    public static RingtoneOption getOption(String id) {
        for (RingtoneOption opt : RINGTONES) {
            if (opt.id().equals(id)) return opt;
        }
        return RINGTONES.get(0);
    }

    public static String getNextRingtoneId(String currentId) {
        for (int i = 0; i < RINGTONES.size(); i++) {
            if (RINGTONES.get(i).id().equals(currentId)) {
                return RINGTONES.get((i + 1) % RINGTONES.size()).id();
            }
        }
        return RINGTONES.get(0).id();
    }

    public static void playPreview(MinecraftClient client, String ringtoneId) {
        stopPreview(client);
        if (client == null || "silent".equals(ringtoneId)) return;
        previewInstance = new BattleMusicSoundInstance(ringtoneId, 90); // 4.5 sec preview
        client.getSoundManager().play(previewInstance);
    }

    public static void stopPreview(MinecraftClient client) {
        if (previewInstance != null) {
            previewInstance.stopMusic();
            if (client != null) {
                client.getSoundManager().stop(previewInstance);
            }
            previewInstance = null;
        }
    }

    public void stopMusic() {
        this.stopped = true;
        this.setDone();
    }

    @Override
    public boolean isDone() {
        return this.stopped;
    }

    @Override
    public void tick() {
        if (this.stopped) return;

        ticksElapsed++;
        if (maxDurationTicks > 0 && ticksElapsed >= maxDurationTicks) {
            stopMusic();
            return;
        }

        if ("silent".equals(this.ringtoneId)) {
            stopMusic();
            return;
        }

        if (!this.isChiptune) {
            return;
        }

        if (stepTicksLeft > 0) {
            stepTicksLeft--;
            return;
        }

        int[][] seq = switch (this.ringtoneId) {
            case "bumer" -> MELODY_BUMER;
            case "brigada" -> MELODY_BRIGADA;
            default -> MELODY_NOKIA_TUNE;
        };

        int[] note = seq[stepIndex % seq.length];
        stepIndex = (stepIndex + 1) % seq.length;
        int semitone = note[0];
        stepTicksLeft = Math.max(1, note[1] - 1);

        if (semitone >= 0) {
            MinecraftClient mc = MinecraftClient.getInstance();
            if (mc != null && mc.getSoundManager() != null) {
                mc.getSoundManager().play(
                        PositionedSoundInstance.master(SoundEvents.BLOCK_NOTE_BLOCK_BIT.value(), nbPitch(semitone), 0.72f)
                );
            }
        }
    }
}
