package com.bazarmod;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.boss.WitherEntity;
import net.minecraft.entity.boss.dragon.EnderDragonEntity;
import net.minecraft.entity.mob.*;
import net.minecraft.entity.passive.PassiveEntity;
import net.minecraft.registry.Registries;
import net.minecraft.util.Identifier;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

public class BazarDictionary {
    public record PromptBundle(
            int tier,
            int maxRounds,
            String tierBadge,
            String mobTypeKey,
            String mobStreetNickname,
            List<String> mobDissLines,
            List<String> words,
            String bossTag
    ) {}

    private record BossProfile(String nickname, String badge, List<List<String>> disses, List<String> words) {}

    private static final Map<String, BossProfile> BOSS_PROFILES = new HashMap<>();
    private static final Map<String, String> MOB_NICKNAMES = new HashMap<>();
    private static final Map<String, List<List<String>>> MOB_DISSES = new HashMap<>();
    private static final Map<String, String> BABY_NICKNAMES = new HashMap<>();
    private static final Map<String, List<List<String>>> BABY_DISSES = new HashMap<>();
    private static final List<List<String>> BABY_GENERAL_DISSES = new ArrayList<>();
    private static final Map<Integer, String> TIER_BADGES = new HashMap<>();
    private static final Map<Integer, List<List<String>>> TIER_DISSES = new HashMap<>();
    private static final Map<Integer, List<String>> TIER_WORDS = new HashMap<>();

    private static final Map<String, Deque<String>> RECENT_DISS_SIGNATURES = new ConcurrentHashMap<>();
    private static final Deque<String> GLOBAL_RECENT_SIGNATURES = new ArrayDeque<>();
    private static final Deque<String> GLOBAL_RECENT_WORDS = new ArrayDeque<>();
    private static final Random RANDOM = new Random();

    private static List<String> pickNonRepeatingWords(List<String> rawPool, Collection<String> extraExclude, int count) {
        List<String> uniquePool = new ArrayList<>(new LinkedHashSet<>(rawPool));
        Set<String> excl = new HashSet<>();
        if (extraExclude != null) {
            for (String w : extraExclude) {
                if (w != null) excl.add(w.toLowerCase(Locale.ROOT).trim());
            }
        }

        List<String> fresh = new ArrayList<>();
        synchronized (GLOBAL_RECENT_WORDS) {
            for (String w : uniquePool) {
                String low = w.toLowerCase(Locale.ROOT).trim();
                if (!excl.contains(low) && !GLOBAL_RECENT_WORDS.contains(low)) {
                    fresh.add(w);
                }
            }
            if (fresh.size() < count) {
                for (String w : uniquePool) {
                    String low = w.toLowerCase(Locale.ROOT).trim();
                    if (!excl.contains(low) && !fresh.contains(w)) {
                        fresh.add(w);
                    }
                }
            }
            if (fresh.size() < count) {
                fresh = new ArrayList<>(uniquePool);
            }

            Collections.shuffle(fresh, RANDOM);
            List<String> picked = new ArrayList<>(fresh.subList(0, Math.min(count, fresh.size())));
            for (String p : picked) {
                String low = p.toLowerCase(Locale.ROOT).trim();
                GLOBAL_RECENT_WORDS.remove(low);
                GLOBAL_RECENT_WORDS.addLast(low);
                while (GLOBAL_RECENT_WORDS.size() > 36) {
                    GLOBAL_RECENT_WORDS.removeFirst();
                }
            }
            return picked;
        }
    }
    private static boolean loaded = false;

    public static void ensureLoaded() {
        if (loaded) return;
        try (InputStream is = BazarDictionary.class.getResourceAsStream("/data/bazarmod/bazar_data.json")) {
            if (is == null) {
                BazarMod.LOGGER.error("bazar_data.json not found in resources!");
                return;
            }
            JsonObject root = new Gson().fromJson(new InputStreamReader(is, StandardCharsets.UTF_8), JsonObject.class);

            if (root.has("boss_specific")) {
                JsonObject bossSpec = root.getAsJsonObject("boss_specific");
                for (Map.Entry<String, JsonElement> entry : bossSpec.entrySet()) {
                    JsonObject obj = entry.getValue().getAsJsonObject();
                    String nick = obj.has("nickname") ? obj.get("nickname").getAsString() : "Босс Точки";
                    String badge = obj.has("badge") ? obj.get("badge").getAsString() : "БОСС ТОЧКИ";
                    List<List<String>> disses = obj.has("disses") ? parseDissList(obj.getAsJsonArray("disses")) : List.of();
                    List<String> words = new ArrayList<>();
                    if (obj.has("words")) {
                        obj.getAsJsonArray("words").forEach(w -> words.add(w.getAsString()));
                    }
                    BOSS_PROFILES.put(entry.getKey(), new BossProfile(nick, badge, disses, words));
                }
            }

            if (root.has("mob_specific")) {
                JsonObject mobSpec = root.getAsJsonObject("mob_specific");
                for (Map.Entry<String, JsonElement> entry : mobSpec.entrySet()) {
                    JsonObject obj = entry.getValue().getAsJsonObject();
                    if (obj.has("nickname")) {
                        MOB_NICKNAMES.put(entry.getKey(), obj.get("nickname").getAsString());
                    }
                    if (obj.has("disses")) {
                        MOB_DISSES.put(entry.getKey(), parseDissList(obj.getAsJsonArray("disses")));
                    }
                }
            }

            if (root.has("baby_specific")) {
                JsonObject babySpec = root.getAsJsonObject("baby_specific");
                for (Map.Entry<String, JsonElement> entry : babySpec.entrySet()) {
                    JsonObject obj = entry.getValue().getAsJsonObject();
                    if (obj.has("nickname")) {
                        BABY_NICKNAMES.put(entry.getKey(), obj.get("nickname").getAsString());
                    }
                    if (obj.has("disses")) {
                        BABY_DISSES.put(entry.getKey(), parseDissList(obj.getAsJsonArray("disses")));
                    }
                }
            }

            if (root.has("baby_general")) {
                BABY_GENERAL_DISSES.addAll(parseDissList(root.getAsJsonArray("baby_general")));
            }

            JsonObject tiers = root.getAsJsonObject("tiers");
            for (int t = 1; t <= 4; t++) {
                JsonObject tierObj = tiers.getAsJsonObject(String.valueOf(t));
                if (tierObj.has("badge")) {
                    TIER_BADGES.put(t, tierObj.get("badge").getAsString());
                }
                if (tierObj.has("disses")) {
                    TIER_DISSES.put(t, parseDissList(tierObj.getAsJsonArray("disses")));
                }
                List<String> wordList = new ArrayList<>();
                JsonArray wArr = tierObj.getAsJsonArray("words");
                wArr.forEach(el -> wordList.add(el.getAsString()));
                TIER_WORDS.put(t, wordList);
            }
            loaded = true;
        } catch (Exception e) {
            BazarMod.LOGGER.error("Error loading bazar_data.json", e);
        }
    }

    private static List<List<String>> parseDissList(JsonArray outer) {
        List<List<String>> result = new ArrayList<>();
        for (JsonElement el : outer) {
            if (el.isJsonArray()) {
                List<String> lines = new ArrayList<>();
                el.getAsJsonArray().forEach(line -> lines.add(line.getAsString()));
                if (!lines.isEmpty()) result.add(lines);
            }
        }
        return result;
    }

    public static String getSpotBossTag(LivingEntity entity) {
        for (String tag : entity.getCommandTags()) {
            if (tag.startsWith("bazar_boss_")) {
                return tag;
            }
        }
        return null;
    }

    public static int resolveTier(LivingEntity entity) {
        String bossTag = getSpotBossTag(entity);
        if (bossTag != null) {
            if ("bazar_boss_ender".equals(bossTag) || "bazar_boss_nether".equals(bossTag)) {
                return 4;
            }
            return 3;
        }
        if (entity instanceof EnderDragonEntity || entity instanceof WitherEntity
                || entity instanceof WardenEntity || entity instanceof ElderGuardianEntity) {
            return 4;
        }
        if (entity instanceof CreeperEntity || entity instanceof EndermanEntity
                || entity instanceof BlazeEntity || entity instanceof WitchEntity
                || entity instanceof GhastEntity || entity instanceof RavagerEntity
                || entity instanceof PiglinBruteEntity || entity instanceof BreezeEntity) {
            return 3;
        }
        if (entity instanceof HostileEntity) {
            return 2;
        }
        if (entity instanceof PassiveEntity) {
            return 1;
        }
        return 2;
    }

    public static int resolveMaxRounds(int tier, String bossTag, boolean isDuo) {
        int base;
        if (bossTag != null) {
            base = ("bazar_boss_ender".equals(bossTag) || "bazar_boss_garage".equals(bossTag) || "bazar_boss_trap".equals(bossTag)) ? 3 : 2;
        } else {
            base = switch (tier) {
                case 1 -> 1; // Passive mobs: 1 quick round (or 2 if duo!)
                case 2 -> 2; // Regular mobs: 2-round back-and-forth
                case 3 -> 2; // Tough mobs: 2 rounds
                case 4 -> 3; // Major bosses (Dragon, Wither, Warden): 3 epic rounds
                default -> 2;
            };
        }
        return isDuo ? Math.max(2, base) : base;
    }

    public static List<String> pickFreshWords(String bossTag, int tier, Collection<String> excludeWords, int count) {
        ensureLoaded();
        List<String> pool = new ArrayList<>();
        if (bossTag != null && BOSS_PROFILES.containsKey(bossTag)) {
            pool.addAll(BOSS_PROFILES.get(bossTag).words());
        }
        pool.addAll(TIER_WORDS.getOrDefault(tier, List.of("поясни", "уважение", "базар", "авторитет", "расклад")));
        if (tier < 4 && TIER_WORDS.containsKey(tier + 1)) {
            pool.addAll(TIER_WORDS.get(tier + 1));
        }
        if (tier > 1 && TIER_WORDS.containsKey(tier - 1)) {
            pool.addAll(TIER_WORDS.get(tier - 1));
        }
        return pickNonRepeatingWords(pool, excludeWords, count);
    }

    public static PromptBundle generateFor(LivingEntity entity, int mobWinsCount, boolean isDuo) {
        ensureLoaded();
        int tier = resolveTier(entity);
        Identifier typeId = Registries.ENTITY_TYPE.getId(entity.getType());
        String pathKey = typeId.getPath();

        String bossTag = getSpotBossTag(entity);
        int maxRounds = resolveMaxRounds(tier, bossTag, isDuo);

        if (bossTag != null && BOSS_PROFILES.containsKey(bossTag)) {
            BossProfile bp = BOSS_PROFILES.get(bossTag);
            List<List<String>> pool = bp.disses().isEmpty()
                    ? List.of(List.of("Поясни за свой визит на мою точку, фраер!"))
                    : bp.disses();
            List<String> chosenDiss = pickNonRepeatingDiss(bossTag, pool);

            List<String> wordPool = new ArrayList<>(bp.words());
            wordPool.addAll(TIER_WORDS.getOrDefault(tier, List.of()));
            List<String> chosenWords = pickNonRepeatingWords(wordPool, List.of(), 4);
            return new PromptBundle(tier, maxRounds, bp.badge(), bossTag, bp.nickname(), chosenDiss, chosenWords, bossTag);
        }

        // Dedicated Baby Mob handling ("Шпана" / "Мелкий")
        if (entity.isBaby()) {
            String babyNick;
            if (entity.hasCustomName() && entity.getCustomName() != null) {
                babyNick = entity.getCustomName().getString();
            } else if (BABY_NICKNAMES.containsKey(pathKey)) {
                babyNick = BABY_NICKNAMES.get(pathKey);
            } else {
                babyNick = "Мелкий (" + entity.getName().getString() + ")";
            }

            List<List<String>> babyPool = new ArrayList<>();
            if (BABY_DISSES.containsKey(pathKey)) {
                babyPool.addAll(BABY_DISSES.get(pathKey));
            }
            babyPool.addAll(BABY_GENERAL_DISSES);
            if (babyPool.isEmpty()) {
                babyPool.add(List.of("Дядя, ты чё такой здоровый, а базар не вывозишь?!", "Поясни мелочи, хули ты тут ходишь!"));
            }

            List<String> chosenDiss = pickNonRepeatingDiss("baby_" + pathKey, babyPool);
            List<String> wordPool = new ArrayList<>(TIER_WORDS.getOrDefault(tier, List.of("поясни", "уважение", "базар", "шпана", "мелочь")));
            if (TIER_WORDS.containsKey(2)) wordPool.addAll(TIER_WORDS.get(2));
            int wordCount = 2 + tier;
            List<String> chosenWords = pickNonRepeatingWords(wordPool, List.of(), wordCount);
            return new PromptBundle(tier, maxRounds, "ШПАНА", pathKey, babyNick, chosenDiss, chosenWords, null);
        }

        String nickname = entity.hasCustomName() && entity.getCustomName() != null
                ? entity.getCustomName().getString()
                : MOB_NICKNAMES.getOrDefault(pathKey, entity.getName().getString());

        String tierBadge = TIER_BADGES.getOrDefault(tier, "ДВОРОВЫЙ");

        List<List<String>> dissPool = new ArrayList<>();
        if (MOB_DISSES.containsKey(pathKey)) {
            dissPool.addAll(MOB_DISSES.get(pathKey));
        }
        if (TIER_DISSES.containsKey(tier)) {
            dissPool.addAll(TIER_DISSES.get(tier));
        }
        if (dissPool.isEmpty()) {
            dissPool.add(List.of("Слышь, фраер, ты с какого биома сюда забрёл?", "Поясни за свой базар, пока не поздно!"));
        }

        List<String> chosenDiss = pickNonRepeatingDiss(pathKey, dissPool);

        List<String> wordPool = new ArrayList<>(TIER_WORDS.getOrDefault(tier, List.of("поясни", "уважение", "базар")));
        if (tier < 4 && TIER_WORDS.containsKey(tier + 1)) {
            wordPool.addAll(TIER_WORDS.get(tier + 1));
        }
        if (tier > 1 && TIER_WORDS.containsKey(tier - 1)) {
            wordPool.addAll(TIER_WORDS.get(tier - 1));
        }
        int wordCount = Math.min(5, 2 + tier + Math.min(1, mobWinsCount));
        List<String> chosenWords = pickNonRepeatingWords(wordPool, List.of(), wordCount);
        return new PromptBundle(tier, maxRounds, tierBadge, pathKey, nickname, chosenDiss, chosenWords, null);
    }

    private static List<String> pickNonRepeatingDiss(String key, List<List<String>> pool) {
        if (pool.isEmpty()) {
            return List.of("Поясни за базар!");
        }
        if (pool.size() == 1) {
            return new ArrayList<>(pool.get(0));
        }

        Deque<String> recentForKey = RECENT_DISS_SIGNATURES.computeIfAbsent(key, k -> new ArrayDeque<>());
        List<List<String>> candidates = new ArrayList<>();

        synchronized (GLOBAL_RECENT_SIGNATURES) {
            for (List<String> diss : pool) {
                String sig = diss.get(0);
                if (!recentForKey.contains(sig) && !GLOBAL_RECENT_SIGNATURES.contains(sig)) {
                    candidates.add(diss);
                }
            }
            if (candidates.isEmpty()) {
                for (List<String> diss : pool) {
                    String sig = diss.get(0);
                    if (!recentForKey.contains(sig)) {
                        candidates.add(diss);
                    }
                }
            }
            if (candidates.isEmpty()) {
                recentForKey.clear();
                candidates.addAll(pool);
            }

            List<String> picked = candidates.get(RANDOM.nextInt(candidates.size()));
            String pickedSig = picked.get(0);

            recentForKey.addLast(pickedSig);
            while (recentForKey.size() >= Math.max(1, pool.size() - 1)) {
                recentForKey.removeFirst();
            }

            GLOBAL_RECENT_SIGNATURES.addLast(pickedSig);
            while (GLOBAL_RECENT_SIGNATURES.size() > 14) {
                GLOBAL_RECENT_SIGNATURES.removeFirst();
            }

            return new ArrayList<>(picked);
        }
    }
}
