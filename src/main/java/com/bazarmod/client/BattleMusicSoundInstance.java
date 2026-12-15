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
            new RingtoneOption("battle_theme", "1. battle_theme.mp3", "ТРЕК 1"),
            new RingtoneOption("track_2", "2. track_2.mp3", "ТРЕК 2"),
            new RingtoneOption("track_3", "3. track_3.mp3", "ТРЕК 3"),
            new RingtoneOption("track_4", "4. track_4.mp3", "ТРЕК 4"),
            new RingtoneOption("track_5", "5. track_5.mp3", "ТРЕК 5"),
            new RingtoneOption("nokia_tune", "6. Nokia Tune (3310)", "NOKIA"),
            new RingtoneOption("silent", "7. Без музыки (Тихо)", "ТИХО")
    );

    private static float nbPitch(int semitone) {
        int clamped = Math.max(0, Math.min(24, semitone));
        return (float) Math.pow(2.0, (clamped - 12) / 12.0);
    }

    private static final int[][] MELODY_NOKIA_TUNE = {
            {22, 3}, {20, 3}, {12, 6}, {14, 6},
            {19, 3}, {17, 3}, {9, 6},  {11, 6},
            {17, 3}, {15, 3}, {7, 6},  {11, 6},
            {15, 12}, {-1, 10}
    };

    private static BattleMusicSoundInstance previewInstance = null;
    private static BattleMusicSoundInstance incomingCallRingtoneInstance = null;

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
        this.isChiptune = "nokia_tune".equals(this.ringtoneId);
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
        if (id == null) return BazarMod.BATTLE_THEME_EVENT;
        return switch (id) {
            case "track_2" -> BazarMod.TRACK_2_EVENT;
            case "track_3" -> BazarMod.TRACK_3_EVENT;
            case "track_4" -> BazarMod.TRACK_4_EVENT;
            case "track_5" -> BazarMod.TRACK_5_EVENT;
            default -> BazarMod.BATTLE_THEME_EVENT;
        };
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
        previewInstance = new BattleMusicSoundInstance(ringtoneId, 100); // 5.0 sec preview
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

    public static void playIncomingCallRingtone(MinecraftClient client) {
        stopIncomingCallRingtone(client);
        if (client == null || client.getSoundManager() == null) return;
        incomingCallRingtoneInstance = new BattleMusicSoundInstance("nokia_tune", 70); // ~3.5 sec classic Nokia ringtone
        client.getSoundManager().play(incomingCallRingtoneInstance);
    }

    public static void stopIncomingCallRingtone(MinecraftClient client) {
        if (incomingCallRingtoneInstance != null) {
            incomingCallRingtoneInstance.stopMusic();
            if (client != null && client.getSoundManager() != null) {
                client.getSoundManager().stop(incomingCallRingtoneInstance);
            }
            incomingCallRingtoneInstance = null;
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

        int[] note = MELODY_NOKIA_TUNE[stepIndex % MELODY_NOKIA_TUNE.length];
        stepIndex = (stepIndex + 1) % MELODY_NOKIA_TUNE.length;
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
