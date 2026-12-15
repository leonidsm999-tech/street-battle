package com.bazarmod;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.AttackEntityCallback;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.block.ChestBlock;
import net.minecraft.command.argument.EntityAnchorArgumentType;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.passive.IronGolemEntity;
import net.minecraft.entity.projectile.FireworkRocketEntity;
import net.minecraft.entity.projectile.thrown.EggEntity;
import net.minecraft.entity.projectile.thrown.SnowballEntity;
import net.minecraft.entity.ItemEntity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.attribute.EntityAttributes;
import net.minecraft.entity.boss.dragon.EnderDragonEntity;
import net.minecraft.entity.boss.dragon.EnderDragonPart;
import net.minecraft.entity.boss.dragon.phase.PhaseType;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.entity.mob.SkeletonEntity;
import net.minecraft.entity.mob.ZombieEntity;
import net.minecraft.entity.passive.VillagerEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.registry.Registries;
import net.minecraft.registry.Registry;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvent;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.Text;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Formatting;
import net.minecraft.util.Hand;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.GameRules;
import net.minecraft.world.Heightmap;
import net.minecraft.world.World;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

public class BazarMod implements ModInitializer {
    public static final String MOD_ID = "bazarmod";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    public static final Identifier BATTLE_THEME_ID = Identifier.of(MOD_ID, "battle_theme");
    public static final SoundEvent BATTLE_THEME_EVENT = SoundEvent.of(BATTLE_THEME_ID);
    public static final Identifier TRACK_2_ID = Identifier.of(MOD_ID, "track_2");
    public static final SoundEvent TRACK_2_EVENT = SoundEvent.of(TRACK_2_ID);
    public static final Identifier TRACK_3_ID = Identifier.of(MOD_ID, "track_3");
    public static final SoundEvent TRACK_3_EVENT = SoundEvent.of(TRACK_3_ID);
    public static final Identifier TRACK_4_ID = Identifier.of(MOD_ID, "track_4");
    public static final SoundEvent TRACK_4_EVENT = SoundEvent.of(TRACK_4_ID);
    public static final Identifier TRACK_5_ID = Identifier.of(MOD_ID, "track_5");
    public static final SoundEvent TRACK_5_EVENT = SoundEvent.of(TRACK_5_ID);

    private static final Map<UUID, ShowdownSession> ACTIVE_SHOWDOWNS = new ConcurrentHashMap<>();
    private static final Map<UUID, Long> IMMUNE_UNTIL_TICK = new ConcurrentHashMap<>();
    private static final Set<UUID> SOLO_PREFERENCE = ConcurrentHashMap.newKeySet();

    private static Boolean savedDaylightCycleRule = null;
    private static long lastStoryBossSpawnCheckTick = 0L;
    private static long lastRoadPatrolCheckTick = 0L;
    private static long lastBattleRaidTick = -20000L;

    private static final List<String> SPECTATOR_NAMES = List.of(
            "§6Смотрящий",
            "§eПацан с района",
            "§eБраток",
            "§eСвидетель базара",
            "§6Авторитет",
            "§eКент"
    );

    private static final List<String> TABOO_CANDIDATES = List.of(
            "братан", "извини", "пожалуйста", "не знаю", "короче", "блин", "прости", "нормально"
    );

    private record RoundRuleSpec(String ruleId, String ruleTitle, String tabooWord, int durationSec) {}

    public static class ShowdownSession {
        public final UUID id = UUID.randomUUID();
        public final UUID primaryPlayerId;
        public UUID helperPlayerId = null;
        public final String hiredKryshaTag; // Non-null if an NPC boss was hired as backup!

        public UUID targetMobId;
        public int targetEntityId;
        public final String mobTypeKey;
        public final String bossTag;
        public int tier;
        public String mobName;
        public String mobStreetNickname;
        public String tierBadge;
        public final int effectiveWinThreshold;
        public final long createdTick;

        // Player Psychedelicraft state & inventory context
        public final PsychedelicraftIntegration.PlayerBattleContext playerContext;

        // Multi-round & Street Rule state
        public int currentRound = 1;
        public int maxRounds;
        public float supportGauge = 0.50f;
        public String currentRuleId = "NORMAL";
        public String currentRuleTitle = "";
        public String currentTabooWord = "";
        public int currentRoundDurationSec;
        public boolean backupCalled = false;
        public boolean raidTriggered = false;
        public int smokeBreaksUsed = 0;
        public int incomingCallRoundTriggered = -1;
        public String bribeContext = "";
        public long lastCrowdReactionTick = 0L;

        public List<String> mobDissLines;
        public List<String> promptWords;
        public final List<String> conversationHistory = new ArrayList<>();
        public final List<String> allPromptWords = new ArrayList<>();
        public final List<String> allUsedWords = new ArrayList<>();
        public int totalScoreSum = 0;
        public int roundsCompleted = 0;
        public String lastTranscript = "";
        public String bestPunchOverall = "";

        public final List<UUID> spectatorIds = new ArrayList<>();
        public final Map<UUID, Boolean> frozenBystanders = new ConcurrentHashMap<>();
        public boolean targetOriginalAiDisabled = false;
        public boolean evaluating = false;

        public ShowdownSession(
                UUID primaryPlayerId,
                LivingEntity target,
                BazarDictionary.PromptBundle bundle,
                PsychedelicraftIntegration.PlayerBattleContext playerContext,
                String hiredKryshaTag,
                int effectiveWinThreshold,
                int baseDurationSec,
                long createdTick
        ) {
            this.primaryPlayerId = primaryPlayerId;
            this.targetMobId = target.getUuid();
            this.targetEntityId = target.getId();
            this.mobTypeKey = bundle.mobTypeKey();
            this.bossTag = bundle.bossTag();
            this.tier = bundle.tier();
            this.maxRounds = bundle.maxRounds();
            this.mobName = target.getName().getString();
            this.mobStreetNickname = bundle.mobStreetNickname();
            this.tierBadge = bundle.tierBadge();
            this.playerContext = playerContext;
            this.hiredKryshaTag = hiredKryshaTag;
            this.mobDissLines = new ArrayList<>(bundle.mobDissLines());
            this.promptWords = new ArrayList<>(bundle.words());
            this.allPromptWords.addAll(bundle.words());
            this.effectiveWinThreshold = effectiveWinThreshold;
            this.currentRoundDurationSec = baseDurationSec + playerContext.extraDurationSec();
            this.createdTick = createdTick;

            this.supportGauge = switch (bundle.tier()) {
                case 1 -> 0.48f;
                case 2 -> 0.45f;
                case 3 -> 0.42f;
                case 4 -> 0.38f;
                default -> 0.46f;
            };
            if ("SMOKER".equals(playerContext.stateTag())) {
                this.supportGauge = Math.min(0.54f, this.supportGauge + 0.05f);
            }
            if (target instanceof MobEntity mob) {
                this.targetOriginalAiDisabled = mob.isAiDisabled();
            }
        }

        public boolean isDuo() {
            return helperPlayerId != null;
        }

        public UUID getActiveSpeakerId() {
            if (!isDuo()) return primaryPlayerId;
            return (currentRound % 2 == 1) ? primaryPlayerId : helperPlayerId;
        }
    }

    @Override
    public void onInitialize() {
        Registry.register(Registries.SOUND_EVENT, BATTLE_THEME_ID, BATTLE_THEME_EVENT);
        Registry.register(Registries.SOUND_EVENT, TRACK_2_ID, TRACK_2_EVENT);
        Registry.register(Registries.SOUND_EVENT, TRACK_3_ID, TRACK_3_EVENT);
        Registry.register(Registries.SOUND_EVENT, TRACK_4_ID, TRACK_4_EVENT);
        Registry.register(Registries.SOUND_EVENT, TRACK_5_ID, TRACK_5_EVENT);
        BazarConfig.get();
        BazarDictionary.ensureLoaded();
        BazarProgressionManager.ensureLoaded();
        BazarNetworking.registerPayloads();
        BazarStructures.register();

        // Guard structure chests while the local Spot Boss is still undefeated!
        UseBlockCallback.EVENT.register((player, world, hand, hitResult) -> {
            if (world.isClient || hand != Hand.MAIN_HAND) {
                return ActionResult.PASS;
            }
            BlockPos pos = hitResult.getBlockPos();
            if (world.getBlockState(pos).getBlock() instanceof ChestBlock) {
                Box guardBox = new Box(pos).expand(9.0);
                List<LivingEntity> guardians = world.getEntitiesByClass(LivingEntity.class, guardBox,
                        e -> e.isAlive() && BazarDictionary.getSpotBossTag(e) != null);
                if (!guardians.isEmpty()) {
                    LivingEntity boss = guardians.get(0);
                    player.sendMessage(Text.literal("🚫 ")
                            .formatted(Formatting.RED)
                            .append(boss.getName().copy().formatted(Formatting.GOLD, Formatting.BOLD))
                            .append(Text.literal(": «Куда руки тянешь, фраер?! Сначала базар вывези, потом в общак лезь!»").formatted(Formatting.YELLOW)), true);
                    return ActionResult.FAIL;
                }
            }
            return ActionResult.PASS;
        });

        // Full damage immunity for players and combatants during an active showdown!
        ServerLivingEntityEvents.ALLOW_DAMAGE.register((entity, source, amount) -> {
            if (entity instanceof PlayerEntity player && isPlayerInShowdown(player.getUuid())) {
                return false;
            }
            if (isMobInShowdown(entity.getUuid()) || isSpectatorEntity(entity.getUuid())) {
                return false;
            }
            return true;
        });

        // Intercept mob attacks to launch a street showdown
        AttackEntityCallback.EVENT.register((player, world, hand, entity, hitResult) -> {
            if (world.isClient || hand != Hand.MAIN_HAND) {
                return ActionResult.PASS;
            }
            if (!(player instanceof ServerPlayerEntity serverPlayer)) {
                return ActionResult.PASS;
            }
            LivingEntity target;
            if (entity instanceof EnderDragonPart dragonPart) {
                target = dragonPart.owner;
            } else if (entity instanceof LivingEntity living) {
                target = living;
            } else {
                return ActionResult.PASS;
            }
            if (target == null || target instanceof PlayerEntity) {
                return ActionResult.PASS;
            }

            if (isSpectatorEntity(target.getUuid())) {
                return ActionResult.FAIL;
            }

            long now = world.getTime();
            Long immuneUntil = IMMUNE_UNTIL_TICK.get(target.getUuid());
            if (immuneUntil != null && now < immuneUntil) {
                return ActionResult.PASS;
            }

            if (isPlayerInShowdown(serverPlayer.getUuid()) || isMobInShowdown(target.getUuid())) {
                return ActionResult.FAIL;
            }

            if (BazarDictionary.getSpotBossTag(target) == null) {
                int tier = BazarDictionary.resolveTier(target);
                String mobKey = Registries.ENTITY_TYPE.getId(target.getType()).getPath();
                if (BazarProgressionManager.isMobTypeDominated(serverPlayer.getUuid(), mobKey, tier)) {
                    IMMUNE_UNTIL_TICK.put(target.getUuid(), now + 200L);
                    serverPlayer.sendMessage(Text.literal("😱 " + target.getName().getString() + " в ужасе от твоего авторитета и откупается без базара!")
                            .formatted(Formatting.AQUA), true);
                    if (world instanceof ServerWorld sw) {
                        sw.spawnParticles(ParticleTypes.SMOKE, target.getX(), target.getY() + 1.0, target.getZ(), 15, 0.4, 0.4, 0.4, 0.05);
                        if (new Random().nextFloat() < 0.35f) {
                            sw.spawnEntity(new ItemEntity(sw, target.getX(), target.getY() + 0.5, target.getZ(), new ItemStack(Items.EMERALD, 1)));
                        }
                    }
                    Vec3d flee = target.getPos().subtract(serverPlayer.getPos()).normalize().multiply(1.3);
                    target.addVelocity(flee.x, 0.35, flee.z);
                    target.velocityModified = true;
                    return ActionResult.PASS;
                }
            }

            startShowdown(serverPlayer, target);
            return ActionResult.FAIL;
        });

        // Receive audio from active speaker
        ServerPlayNetworking.registerGlobalReceiver(BazarNetworking.SubmitAudioPayload.ID, (payload, context) -> {
            ServerPlayerEntity sender = context.player();
            MinecraftServer server = sender.getServer();
            if (server == null) return;

            server.execute(() -> {
                ShowdownSession session = ACTIVE_SHOWDOWNS.get(payload.showdownId());
                if (session == null || session.evaluating) return;
                if (!session.getActiveSpeakerId().equals(sender.getUuid())) return;

                handleRoundSubmission(server, session, sender, payload.wavData(), null);
            });
        });

        // Receive typed chat response from active speaker
        ServerPlayNetworking.registerGlobalReceiver(BazarNetworking.SubmitTextPayload.ID, (payload, context) -> {
            ServerPlayerEntity sender = context.player();
            MinecraftServer server = sender.getServer();
            if (server == null) return;

            server.execute(() -> {
                ShowdownSession session = ACTIVE_SHOWDOWNS.get(payload.showdownId());
                if (session == null || session.evaluating) return;
                if (!session.getActiveSpeakerId().equals(sender.getUuid())) return;

                String text = payload.textResponse() == null ? "" : payload.textResponse().trim();
                if (text.isEmpty()) return;

                handleRoundSubmission(server, session, sender, null, text);
            });
        });

        // Cigarette / Joint Smoke Break ([X] key during battle -> consumes 1 smokeable item for +8% support!)
        ServerPlayNetworking.registerGlobalReceiver(BazarNetworking.SmokeBreakPayload.ID, (payload, context) -> {
            ServerPlayerEntity player = context.player();
            MinecraftServer server = player.getServer();
            if (server == null) return;

            server.execute(() -> {
                ShowdownSession session = ACTIVE_SHOWDOWNS.get(payload.showdownId());
                if (session == null || session.evaluating) return;
                if (!session.primaryPlayerId.equals(player.getUuid()) && !player.getUuid().equals(session.helperPlayerId)) {
                    return;
                }
                if (session.smokeBreaksUsed >= 2) {
                    player.sendMessage(Text.literal("🚭 Хватит смолить на одной стрелке (лимит 2 перекура)!").formatted(Formatting.RED), true);
                    return;
                }

                ItemStack smokeItem = findAndConsumeSmokeable(player);
                if (smokeItem.isEmpty()) {
                    player.sendMessage(Text.literal("❌ В инвентаре нет сигареток или косячков для перекура!").formatted(Formatting.YELLOW), true);
                    return;
                }

                session.smokeBreaksUsed++;
                session.supportGauge = Math.min(0.95f, session.supportGauge + 0.08f);

                ServerWorld world = player.getServerWorld();
                world.spawnParticles(ParticleTypes.CAMPFIRE_COSY_SMOKE, player.getX(), player.getEyeY(), player.getZ(), 18, 0.3, 0.3, 0.3, 0.02);
                world.playSound(null, player.getBlockPos(), SoundEvents.BLOCK_FIRE_EXTINGUISH, SoundCategory.PLAYERS, 0.6f, 1.4f);

                String banner = "🚬 " + player.getName().getString() + " сделал перекур (+8% поддержки зрителей)!";
                ServerPlayerEntity primary = server.getPlayerManager().getPlayer(session.primaryPlayerId);
                ServerPlayerEntity helper = session.helperPlayerId != null ? server.getPlayerManager().getPlayer(session.helperPlayerId) : null;
                if (primary != null) {
                    ServerPlayNetworking.send(primary, new BazarNetworking.SupportNudgePayload(session.id, session.supportGauge, banner));
                }
                if (helper != null) {
                    ServerPlayNetworking.send(helper, new BazarNetworking.SupportNudgePayload(session.id, session.supportGauge, banner));
                }
            });
        });

        // Player failed to reject an incoming Nokia call in time (-10% crowd support!)
        ServerPlayNetworking.registerGlobalReceiver(BazarNetworking.CallMissedPayload.ID, (payload, context) -> {
            ServerPlayerEntity player = context.player();
            MinecraftServer server = player.getServer();
            if (server == null) return;

            server.execute(() -> {
                ShowdownSession session = ACTIVE_SHOWDOWNS.get(payload.showdownId());
                if (session == null || session.evaluating) return;
                if (!session.primaryPlayerId.equals(player.getUuid()) && !player.getUuid().equals(session.helperPlayerId)) {
                    return;
                }

                session.supportGauge = Math.max(0.05f, session.supportGauge - 0.10f);
                String caller = (payload.callerName() == null || payload.callerName().isBlank()) ? "Мама" : payload.callerName();
                session.conversationHistory.add("Событие: Игроку позвонила «" + caller + "» прямо во время стрелки, и он не успел сбросить трубку!");

                ServerWorld world = player.getServerWorld();
                world.playSound(null, player.getBlockPos(), SoundEvents.BLOCK_NOTE_BLOCK_BASS.value(), SoundCategory.PLAYERS, 0.9f, 0.7f);

                String banner = "📵 Звонок от «" + caller + "» перебил тебя (-10% поддержки)!";
                ServerPlayerEntity primary = server.getPlayerManager().getPlayer(session.primaryPlayerId);
                ServerPlayerEntity helper = session.helperPlayerId != null ? server.getPlayerManager().getPlayer(session.helperPlayerId) : null;
                if (primary != null) {
                    ServerPlayNetworking.send(primary, new BazarNetworking.SupportNudgePayload(session.id, session.supportGauge, banner));
                }
                if (helper != null) {
                    ServerPlayNetworking.send(helper, new BazarNetworking.SupportNudgePayload(session.id, session.supportGauge, banner));
                }
            });
        });

        // Friend joins showdown mid-fight via [G]
        ServerPlayNetworking.registerGlobalReceiver(BazarNetworking.JoinShowdownPayload.ID, (payload, context) -> {
            ServerPlayerEntity helper = context.player();
            MinecraftServer server = helper.getServer();
            if (server == null) return;

            server.execute(() -> {
                ShowdownSession session = ACTIVE_SHOWDOWNS.get(payload.showdownId());
                if (session == null || session.evaluating || session.helperPlayerId != null) return;
                if (session.primaryPlayerId.equals(helper.getUuid())) return;

                session.helperPlayerId = helper.getUuid();
                session.maxRounds = Math.max(2, session.maxRounds);

                ServerPlayerEntity primary = server.getPlayerManager().getPlayer(session.primaryPlayerId);
                String primaryName = primary != null ? primary.getName().getString() : "Кент";

                BazarProgressionManager.PlayerProgress hp = BazarProgressionManager.get(helper.getUuid());
                int curWins = BazarProgressionManager.getMobWins(helper.getUuid(), session.mobTypeKey);
                int reqWins = session.bossTag != null ? 1 : BazarProgressionManager.getRequiredWinsForTier(session.tier);

                ServerPlayNetworking.send(helper, new BazarNetworking.StartShowdownPayload(
                        session.id,
                        session.targetEntityId,
                        session.mobName,
                        session.mobStreetNickname,
                        session.tierBadge,
                        session.mobDissLines,
                        session.promptWords,
                        session.currentRoundDurationSec,
                        session.currentRound,
                        session.maxRounds,
                        session.supportGauge,
                        true,
                        primaryName,
                        session.getActiveSpeakerId().equals(helper.getUuid()),
                        session.currentRuleId,
                        session.currentRuleTitle,
                        session.currentTabooWord,
                        session.playerContext.stateTag(),
                        session.playerContext.stateLabel(),
                        curWins,
                        reqWins,
                        BazarProgressionManager.getRankTitle(hp.respectXp),
                        hp.respectXp
                ));

                if (primary != null) {
                    primary.sendMessage(Text.literal("🤝 Браток " + helper.getName().getString() + " вписался за тебя в ДУО-баттл!").formatted(Formatting.AQUA), false);
                }
            });
        });

        // Receive updated config from client GUI
        ServerPlayNetworking.registerGlobalReceiver(BazarNetworking.SyncConfigPayload.ID, (payload, context) -> {
            ServerPlayerEntity player = context.player();
            MinecraftServer server = player.getServer();
            if (server == null) return;

            server.execute(() -> {
                if (!server.isSingleplayer() && !player.hasPermissionLevel(2)) {
                    player.sendMessage(Text.literal("⚠ Настройки сохранены локально (на сервере нужны права OP для смены API ключа).").formatted(Formatting.YELLOW), false);
                    return;
                }
                BazarConfig cfg = BazarConfig.get();
                cfg.apiKey = payload.apiKey();
                cfg.model = payload.model();
                cfg.proxyHost = payload.proxyHost();
                cfg.proxyPort = payload.proxyPort();
                cfg.battleDurationSec = payload.battleDurationSec();
                cfg.minWinScore = payload.minWinScore();
                cfg.mockMode = payload.mockMode();
                cfg.save();
                player.sendMessage(Text.literal("✅ Настройки Дворовой Стрелки применены!").formatted(Formatting.GREEN), false);
            });
        });

        // Main server tick
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            BazarStructures.tickMainThread(server);
            long now = server.getOverworld().getTime();

            if (now - lastStoryBossSpawnCheckTick >= 20L * 25) {
                lastStoryBossSpawnCheckTick = now;
                trySpawnNaturalStoryBosses(server);
            }

            // Road Patrol ("Облава на районе") check every 12 minutes if player is walking outside in Overworld
            if (now - lastRoadPatrolCheckTick >= 20L * 720) {
                lastRoadPatrolCheckTick = now;
                trySpawnRoadPatrol(server);
            }

            Iterator<Map.Entry<UUID, ShowdownSession>> it = ACTIVE_SHOWDOWNS.entrySet().iterator();
            while (it.hasNext()) {
                ShowdownSession session = it.next().getValue();
                ServerPlayerEntity player = server.getPlayerManager().getPlayer(session.primaryPlayerId);
                if (player == null || now - session.createdTick > 20L * 240) {
                    if (player != null) {
                        cleanupSessionEntities(player.getServerWorld(), session);
                    }
                    it.remove();
                    restoreWorldTimeIfIdle(server);
                    continue;
                }

                ServerWorld world = player.getServerWorld();
                Vec3d midPoint = player.getEyePos();

                if (world.getEntity(session.targetMobId) instanceof LivingEntity mob && mob.isAlive()) {
                    if (mob instanceof EnderDragonEntity dragon) {
                        dragon.getPhaseManager().setPhase(PhaseType.HOVER);
                    } else if (mob instanceof MobEntity mobEnt) {
                        mobEnt.setAiDisabled(true);
                        mobEnt.setTarget(null);
                    }
                    mob.setVelocity(Vec3d.ZERO);
                    mob.addStatusEffect(new StatusEffectInstance(StatusEffects.SLOWNESS, 10, 255, false, false));
                    mob.addStatusEffect(new StatusEffectInstance(StatusEffects.RESISTANCE, 10, 255, false, false));
                    mob.lookAt(EntityAnchorArgumentType.EntityAnchor.EYES, player.getEyePos());
                    midPoint = player.getEyePos().add(mob.getEyePos()).multiply(0.5);
                }

                Box freezeBox = player.getBoundingBox().expand(40.0);
                List<MobEntity> nearbyMobs = world.getEntitiesByClass(MobEntity.class, freezeBox,
                        m -> m.isAlive() && !m.getUuid().equals(session.targetMobId) && !session.spectatorIds.contains(m.getUuid()));
                for (MobEntity bystander : nearbyMobs) {
                    session.frozenBystanders.putIfAbsent(bystander.getUuid(), bystander.isAiDisabled());
                    bystander.setAiDisabled(true);
                    bystander.setTarget(null);
                    bystander.setVelocity(Vec3d.ZERO);
                }

                for (UUID specId : session.spectatorIds) {
                    Entity spec = world.getEntity(specId);
                    if (spec instanceof LivingEntity livingSpec && livingSpec.isAlive()) {
                        livingSpec.setVelocity(Vec3d.ZERO);
                        livingSpec.lookAt(EntityAnchorArgumentType.EntityAnchor.EYES, midPoint);
                    }
                }

                // 1) Check if player threw a Bribe item ("Занести в общак") during this round!
                if (!session.evaluating && session.bribeContext.isEmpty()) {
                    Box bribeBox = new Box(midPoint.subtract(4.5, 2.5, 4.5), midPoint.add(4.5, 3.0, 4.5));
                    List<ItemEntity> droppedItems = world.getEntitiesByClass(ItemEntity.class, bribeBox,
                            ie -> ie.isAlive() && ie.getItemAge() <= 80 && !ie.getStack().isEmpty());
                    for (ItemEntity ie : droppedItems) {
                        ItemStack stack = ie.getStack();
                        String itemName = stack.getName().getString();
                        int bribeKind = classifyBribeItem(stack);
                        if (bribeKind != 0) {
                            ie.discard();
                            ServerPlayerEntity helper = session.helperPlayerId != null ? server.getPlayerManager().getPlayer(session.helperPlayerId) : null;
                            if (bribeKind > 0) {
                                session.bribeContext = "GOOD: Игрок публично занёс в общак «" + itemName + "» (+15 баллов уважения)";
                                session.supportGauge = Math.min(0.95f, session.supportGauge + 0.08f);
                                world.spawnParticles(ParticleTypes.HAPPY_VILLAGER, ie.getX(), ie.getY() + 0.5, ie.getZ(), 18, 0.4, 0.4, 0.4, 0.05);
                                world.playSound(null, player.getBlockPos(), SoundEvents.ENTITY_EXPERIENCE_ORB_PICKUP, SoundCategory.PLAYERS, 1.0f, 1.2f);
                                String banner = "💰 Занос в общак («" + itemName + "»): Смотрящий оценил (+15 баллов)!";
                                ServerPlayNetworking.send(player, new BazarNetworking.SupportNudgePayload(session.id, session.supportGauge, banner));
                                if (helper != null) ServerPlayNetworking.send(helper, new BazarNetworking.SupportNudgePayload(session.id, session.supportGauge, banner));
                            } else {
                                session.bribeContext = "TRASH: Игрок попытался подкупить Смотрящего мусором («" + itemName + "») — публичный зашквар (-15 баллов)";
                                session.supportGauge = Math.max(0.05f, session.supportGauge - 0.10f);
                                world.spawnParticles(ParticleTypes.ANGRY_VILLAGER, ie.getX(), ie.getY() + 0.5, ie.getZ(), 16, 0.4, 0.4, 0.4, 0.05);
                                world.playSound(null, player.getBlockPos(), SoundEvents.ENTITY_VILLAGER_NO, SoundCategory.PLAYERS, 1.1f, 0.8f);
                                String banner = "💩 Позорная взятка («" + itemName + "»): Смотрящий в ярости (-15 баллов)!";
                                ServerPlayNetworking.send(player, new BazarNetworking.SupportNudgePayload(session.id, session.supportGauge, banner));
                                if (helper != null) ServerPlayNetworking.send(helper, new BazarNetworking.SupportNudgePayload(session.id, session.supportGauge, banner));
                            }
                            break;
                        }
                    }
                }

                // 2) Live Crowd Defectors ("Зрители-перебежчики") reacting every ~4.5 seconds!
                if (!session.evaluating && !session.spectatorIds.isEmpty() && now - session.lastCrowdReactionTick >= 90L) {
                    session.lastCrowdReactionTick = now;
                    Random rng = new Random();
                    UUID randomSpecId = session.spectatorIds.get(rng.nextInt(session.spectatorIds.size()));
                    Entity specEnt = world.getEntity(randomSpecId);
                    if (specEnt instanceof LivingEntity specLiving && specLiving.isAlive()) {
                        if (session.supportGauge >= 0.68f) {
                            // Spectator defects to player's side, steps closer, tosses snacks & cheers!
                            Vec3d toPlayer = player.getPos().subtract(specLiving.getPos());
                            if (toPlayer.lengthSquared() > 2.25) {
                                Vec3d step = toPlayer.normalize().multiply(0.9);
                                specLiving.refreshPositionAndAngles(specLiving.getX() + step.x, specLiving.getY(), specLiving.getZ() + step.z, specLiving.getYaw(), specLiving.getPitch());
                            }
                            ItemStack gift = switch (rng.nextInt(3)) {
                                case 0 -> new ItemStack(Items.WHEAT_SEEDS, 2);
                                case 1 -> new ItemStack(Items.BREAD, 1);
                                default -> new ItemStack(Items.APPLE, 1);
                            };
                            ItemEntity giftEntity = new ItemEntity(world, specLiving.getX(), specLiving.getEyeY(), specLiving.getZ(), gift);
                            Vec3d throwVec = player.getPos().subtract(specLiving.getPos()).normalize().multiply(0.35);
                            giftEntity.setVelocity(throwVec.x, 0.25, throwVec.z);
                            giftEntity.setPickupDelay(5);
                            world.spawnEntity(giftEntity);
                            world.spawnParticles(ParticleTypes.HAPPY_VILLAGER, specLiving.getX(), specLiving.getEyeY() + 0.3, specLiving.getZ(), 8, 0.3, 0.3, 0.3, 0.02);

                            List<String> cheers = List.of(
                                    "«Красава, чисто по фактам уделал! Держи семки!»",
                                    "«Вот это базар! Весь район за тебя топит!»",
                                    "«Ооо, жёстко разложил, моб аж поплыл!»"
                            );
                            player.sendMessage(Text.literal("🗣 ")
                                    .append(specLiving.getName().copy())
                                    .append(Text.literal(": " + cheers.get(rng.nextInt(cheers.size()))).formatted(Formatting.GREEN)), false);
                        } else if (session.supportGauge <= 0.34f) {
                            // Spectator boos and throws snowballs/eggs at the losing player!
                            Vec3d dir = player.getEyePos().subtract(specLiving.getEyePos()).normalize();
                            if (rng.nextBoolean()) {
                                SnowballEntity sb = new SnowballEntity(world, specLiving);
                                sb.setVelocity(dir.x, dir.y + 0.12, dir.z, 1.1f, 4.0f);
                                world.spawnEntity(sb);
                            } else {
                                EggEntity egg = new EggEntity(world, specLiving);
                                egg.setVelocity(dir.x, dir.y + 0.12, dir.z, 1.1f, 4.0f);
                                world.spawnEntity(egg);
                            }
                            world.spawnParticles(ParticleTypes.ANGRY_VILLAGER, specLiving.getX(), specLiving.getEyeY() + 0.3, specLiving.getZ(), 8, 0.3, 0.3, 0.3, 0.02);

                            List<String> boos = List.of(
                                    "«Фууу, порожняк гонишь! Сливайся!»",
                                    "«Слабовато, фраер, толпа не верит!»",
                                    "«Тебя моб по фактам закапывает, проснись!»"
                            );
                            player.sendMessage(Text.literal("🗣 ")
                                    .append(specLiving.getName().copy())
                                    .append(Text.literal(": " + boos.get(rng.nextInt(boos.size()))).formatted(Formatting.RED)), false);
                        }
                    }
                }
            }
        });

        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) -> registerCommands(dispatcher));
    }

    private ItemStack findAndConsumeSmokeable(ServerPlayerEntity player) {
        Identifier cigId = Identifier.of("psychedelicraft", "cigarette");
        Identifier jointId = Identifier.of("psychedelicraft", "joint");
        Identifier cigarId = Identifier.of("psychedelicraft", "cigar");

        for (int i = 0; i < player.getInventory().size(); i++) {
            ItemStack st = player.getInventory().getStack(i);
            if (st.isEmpty()) continue;
            Identifier id = Registries.ITEM.getId(st.getItem());
            if (id.equals(cigId) || id.equals(jointId) || id.equals(cigarId) || st.isOf(Items.PAPER)) {
                ItemStack copy = st.copyWithCount(1);
                st.decrement(1);
                return copy;
            }
        }
        return ItemStack.EMPTY;
    }

    private RoundRuleSpec rollStreetRule(int roundNumber, int tier, boolean hasPrompterWords) {
        Random rng = new Random();
        // Round 1 uses standard rules most of the time (or GEAR_ROAST 15% of the time)
        if (roundNumber == 1) {
            if (rng.nextFloat() < 0.15f) {
                return new RoundRuleSpec("GEAR_ROAST", "👕 СПРОС ЗА ШМОТ (Моб стебёт твой лут)", "", BazarConfig.get().battleDurationSec);
            }
            return new RoundRuleSpec("NORMAL", "", "", BazarConfig.get().battleDurationSec);
        }

        // Rounds 2 & 3 can trigger special Street Rules!
        float roll = rng.nextFloat();
        if (roll < 0.24f) {
            return new RoundRuleSpec("BLITZ", "⚡ БЛИЦ-РАУНД (7 сек • x1.5 к шкале!)", "", 7);
        } else if (roll < 0.48f) {
            String taboo = TABOO_CANDIDATES.get(rng.nextInt(TABOO_CANDIDATES.size()));
            return new RoundRuleSpec("TABOO", "🚫 ТАБУ: НЕ ГОВОРИ «" + taboo.toUpperCase(Locale.ROOT) + "»!", taboo, BazarConfig.get().battleDurationSec);
        } else if (roll < 0.68f) {
            return new RoundRuleSpec("T9_GLITCH", "📱 ГЛЮК T9 НА NOKIA (Автозамена коверкает слова!)", "", BazarConfig.get().battleDurationSec);
        } else if (roll < 0.85f && tier >= 2) {
            return new RoundRuleSpec("FREESTYLE", "🎤 ФРИСТАЙЛ БЕЗ СУФЛЁРА (Чистый импровиз)", "", BazarConfig.get().battleDurationSec);
        } else {
            return new RoundRuleSpec("GEAR_ROAST", "👕 СПРОС ЗА ШМОТ (Отбей наезд на свой инвентарь)", "", BazarConfig.get().battleDurationSec);
        }
    }

    private void trySpawnRoadPatrol(MinecraftServer server) {
        Random rng = new Random();
        for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
            if (isPlayerInShowdown(player.getUuid())) continue;
            ServerWorld world = player.getServerWorld();
            if (world.getRegistryKey() != World.OVERWORLD) continue;
            if (!world.isSkyVisible(player.getBlockPos())) continue;
            if (rng.nextFloat() > 0.15f) continue;

            Box box = player.getBoundingBox().expand(32.0);
            boolean hasPatrol = !world.getEntitiesByClass(LivingEntity.class, box,
                    e -> e.isAlive() && e.getCommandTags().contains("bazar_road_patrol")).isEmpty();
            if (hasPatrol) continue;

            Vec3d look = player.getRotationVec(1.0f);
            int sx = (int) (player.getX() + look.x * 11.0);
            int sz = (int) (player.getZ() + look.z * 11.0);
            int sy = world.getTopY(Heightmap.Type.MOTION_BLOCKING_NO_LEAVES, sx, sz);
            BlockPos pos = new BlockPos(sx, sy, sz);
            if (!world.isAir(pos)) continue;

            ZombieEntity thug1 = new ZombieEntity(EntityType.ZOMBIE, world);
            thug1.refreshPositionAndAngles(sx + 0.5, sy, sz + 0.5, 0, 0);
            thug1.setBaby(false);
            thug1.addCommandTag("bazar_road_patrol");
            thug1.setCustomName(Text.literal("Патрульный с района").formatted(Formatting.YELLOW));
            thug1.setCustomNameVisible(true);
            thug1.equipStack(EquipmentSlot.MAINHAND, PsychedelicraftIntegration.createCigarette(1));
            world.spawnEntity(thug1);

            SkeletonEntity thug2 = new SkeletonEntity(EntityType.SKELETON, world);
            thug2.refreshPositionAndAngles(sx + 2.0, sy, sz + 0.5, 0, 0);
            thug2.addCommandTag("bazar_road_patrol");
            thug2.setCustomName(Text.literal("Напарник патруля").formatted(Formatting.GOLD));
            thug2.setCustomNameVisible(true);
            world.spawnEntity(thug2);

            player.sendMessage(Text.literal("🚨 ОБЛАВА НА РАЙОНЕ! Двое пацанов перекрыли дорогу — ударь любого, чтобы разрулить базаром!")
                    .formatted(Formatting.GOLD, Formatting.BOLD), true);
        }
    }

    private void trySpawnNaturalStoryBosses(MinecraftServer server) {
        Random rng = new Random();
        for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
            if (isPlayerInShowdown(player.getUuid())) continue;
            ServerWorld world = player.getServerWorld();

            if (world.getRegistryKey() == World.NETHER && rng.nextFloat() < 0.35f) {
                Box checkBox = player.getBoundingBox().expand(56.0);
                boolean hasBoss = !world.getEntitiesByClass(LivingEntity.class, checkBox,
                        e -> e.isAlive() && "bazar_boss_nether".equals(BazarDictionary.getSpotBossTag(e))).isEmpty();
                if (!hasBoss) {
                    double angle = rng.nextDouble() * Math.PI * 2;
                    int sx = (int) (player.getX() + Math.cos(angle) * 18);
                    int sz = (int) (player.getZ() + Math.sin(angle) * 18);
                    BlockPos candidate = new BlockPos(sx, (int) player.getY(), sz);
                    if (world.isAir(candidate) && world.isAir(candidate.up()) && !world.isAir(candidate.down())) {
                        BazarStructures.spawnStoryBoss(world, candidate, "bazar_boss_nether");
                        player.sendMessage(Text.literal("🔥 Рядом в Незере объявился ")
                                .formatted(Formatting.GOLD)
                                .append(Text.literal("Пахан Незера").formatted(Formatting.RED, Formatting.BOLD))
                                .append(Text.literal(" (с него падают огненные стержни)!").formatted(Formatting.YELLOW)), true);
                    }
                }
            }

            boolean isNightOverworld = (world.getRegistryKey() == World.OVERWORLD && world.isNight());
            boolean isEnd = (world.getRegistryKey() == World.END);
            if ((isNightOverworld || isEnd) && rng.nextFloat() < 0.25f) {
                Box checkBox = player.getBoundingBox().expand(64.0);
                boolean hasBoss = !world.getEntitiesByClass(LivingEntity.class, checkBox,
                        e -> e.isAlive() && "bazar_boss_ender".equals(BazarDictionary.getSpotBossTag(e))).isEmpty();
                if (!hasBoss) {
                    double angle = rng.nextDouble() * Math.PI * 2;
                    int sx = (int) (player.getX() + Math.cos(angle) * 20);
                    int sz = (int) (player.getZ() + Math.sin(angle) * 20);
                    int sy = isEnd ? (int) player.getY() : world.getTopY(Heightmap.Type.MOTION_BLOCKING_NO_LEAVES, sx, sz);
                    BlockPos candidate = new BlockPos(sx, sy, sz);
                    if (world.isAir(candidate) && world.isAir(candidate.up())) {
                        BazarStructures.spawnStoryBoss(world, candidate, "bazar_boss_ender");
                        player.sendMessage(Text.literal("👁 Неподалёку появился ")
                                .formatted(Formatting.LIGHT_PURPLE)
                                .append(Text.literal("Хранитель Очей").formatted(Formatting.AQUA, Formatting.BOLD))
                                .append(Text.literal(" (перебазарь его за Очи Края)!").formatted(Formatting.GRAY)), true);
                    }
                }
            }
        }
    }

    private void handleRoundSubmission(MinecraftServer server, ShowdownSession session, ServerPlayerEntity speaker, byte[] wavOrNull, String chatTextOrNull) {
        session.evaluating = true;

        ServerPlayerEntity primary = server.getPlayerManager().getPlayer(session.primaryPlayerId);
        ServerPlayerEntity helper = session.helperPlayerId != null ? server.getPlayerManager().getPlayer(session.helperPlayerId) : null;

        if (primary != null) {
            ServerPlayNetworking.send(primary, new BazarNetworking.StopMusicPayload(true));
            primary.sendMessage(Text.literal("⏳ Смотрящий оценивает раунд " + session.currentRound + "/" + session.maxRounds + "...").formatted(Formatting.GOLD), true);
        }
        if (helper != null) {
            ServerPlayNetworking.send(helper, new BazarNetworking.StopMusicPayload(true));
            helper.sendMessage(Text.literal("⏳ Смотрящий оценивает раунд " + session.currentRound + "/" + session.maxRounds + "...").formatted(Formatting.GOLD), true);
        }

        String fullDiss = String.join(" ", session.mobDissLines);
        String speakerName = speaker.getName().getString();
        String envCtx = buildEnvironmentContext(speaker.getServerWorld(), speaker);
        String roundBribe = session.bribeContext;
        session.bribeContext = "";

        GeminiJudgeClient.evaluateRoundAsync(
                session.mobTypeKey,
                session.mobStreetNickname,
                fullDiss,
                session.promptWords,
                session.effectiveWinThreshold,
                session.currentRound,
                session.maxRounds,
                session.isDuo(),
                speakerName,
                session.currentRuleId,
                session.currentTabooWord,
                session.playerContext.aiContextNote(),
                session.playerContext.inventoryRoast(),
                envCtx,
                roundBribe,
                session.raidTriggered,
                new ArrayList<>(session.conversationHistory),
                wavOrNull,
                chatTextOrNull
        ).thenAccept(verdict -> server.execute(() -> processRoundVerdict(server, session, speakerName, verdict)));
    }

    private void processRoundVerdict(MinecraftServer server, ShowdownSession session, String speakerName, GeminiJudgeClient.JudgeVerdict verdict) {
        session.evaluating = false;
        session.roundsCompleted++;
        session.totalScoreSum += verdict.score();
        session.lastTranscript = verdict.playerTranscript();
        session.allUsedWords.addAll(verdict.usedWords());
        if (verdict.bestPunch() != null && !verdict.bestPunch().isBlank()) {
            session.bestPunchOverall = verdict.bestPunch();
        }

        float diff = (verdict.score() - session.effectiveWinThreshold) / 100.0f;
        float multiplier = "BLITZ".equals(session.currentRuleId) ? 1.05f : 0.68f;
        float delta = Math.max(-0.32f, Math.min(0.30f, diff * multiplier));
        if (verdict.tabooViolated()) {
            delta = Math.min(delta, -0.22f);
        } else if (Math.abs(delta) < 0.05f) {
            delta = verdict.score() >= session.effectiveWinThreshold ? 0.06f : -0.07f;
        }
        session.supportGauge = Math.max(0.02f, Math.min(0.98f, session.supportGauge + delta));

        session.conversationHistory.add(String.format(
                "Раунд %d | Моб: «%s» -> %s ответил: «%s» (Балл: %d/100)",
                session.currentRound,
                String.join(" ", session.mobDissLines),
                speakerName,
                verdict.playerTranscript(),
                verdict.score()
        ));

        boolean knockoutWin = session.supportGauge >= 0.90f;
        boolean knockoutLoss = session.supportGauge <= 0.14f;
        boolean outOfRounds = session.currentRound >= session.maxRounds;

        if (!knockoutWin && !knockoutLoss && !outOfRounds) {
            session.currentRound++;

            List<String> nextDiss = new ArrayList<>(verdict.nextMobDiss());
            List<String> nextWords = new ArrayList<>(verdict.nextPromptWords());

            ServerPlayerEntity primaryForRaid = server.getPlayerManager().getPlayer(session.primaryPlayerId);

            // 1) Raid / Iron Golem ("Облава / Голем на районе") — rare event in final round only near a real village/golem at night (10 min cooldown)
            if (!session.raidTriggered && session.bossTag == null && session.currentRound == session.maxRounds && primaryForRaid != null) {
                ServerWorld rw = primaryForRaid.getServerWorld();
                long nowTick = rw.getTime();
                Box villageCheckBox = primaryForRaid.getBoundingBox().expand(36.0);
                boolean nearVillageOrGolem = !rw.getEntitiesByClass(VillagerEntity.class, villageCheckBox,
                        v -> v.isAlive() && !session.spectatorIds.contains(v.getUuid())).isEmpty()
                        || !rw.getEntitiesByClass(IronGolemEntity.class, villageCheckBox,
                        g -> g.isAlive() && !session.spectatorIds.contains(g.getUuid())).isEmpty();
                boolean onCooldown = (nowTick - lastBattleRaidTick) < 20L * 600;
                float raidChance = (!onCooldown && nearVillageOrGolem && rw.isNight()) ? 0.22f : 0.0f;

                if (raidChance > 0.0f && new Random().nextFloat() < raidChance) {
                    lastBattleRaidTick = nowTick;
                    session.raidTriggered = true;
                    session.tier = Math.max(session.tier, 3);
                    session.mobStreetNickname = "ОБЛАВА: Голем и " + session.mobStreetNickname;
                    session.tierBadge = "ОБЛАВА 2v1";

                    Vec3d pPos = primaryForRaid.getPos();
                    IronGolemEntity golem = new IronGolemEntity(EntityType.IRON_GOLEM, rw);
                    golem.refreshPositionAndAngles(pPos.x + 2.8, pPos.y, pPos.z + 2.2, 0, 0);
                    golem.setAiDisabled(true);
                    golem.setInvulnerable(true);
                    golem.setCustomName(Text.literal("Железный Вышибала (Облава)").formatted(Formatting.RED, Formatting.BOLD));
                    golem.setCustomNameVisible(true);
                    if (rw.spawnEntity(golem)) {
                        session.spectatorIds.add(golem.getUuid());
                    }
                    rw.playSound(null, primaryForRaid.getBlockPos(), SoundEvents.BLOCK_BELL_USE, SoundCategory.HOSTILE, 1.4f, 0.85f);
                    String raidBanner = "🚨 ОБЛАВА НА РАЙОНЕ! Ворвался Железный Вышибала — отмазывайся от двоих!";
                    ServerPlayNetworking.send(primaryForRaid, new BazarNetworking.SupportNudgePayload(session.id, session.supportGauge, raidBanner));
                    ServerPlayerEntity raidHelper = session.helperPlayerId != null ? server.getPlayerManager().getPlayer(session.helperPlayerId) : null;
                    if (raidHelper != null) {
                        ServerPlayNetworking.send(raidHelper, new BazarNetworking.SupportNudgePayload(session.id, session.supportGauge, raidBanner));
                    }

                    nextDiss = List.of(
                            "🚨 СТОЯТЬ, ОБЛАВА! Чё за ночной шум и крики на весь район?!",
                            "Вы тут вдвоём беспредел устроили — щас оба пояснять будете!",
                            "Отмазывайся сразу перед районом и патрулём, фраер!"
                    );
                }
            }

            // 2) Mob Backup ("Позвать старших") if player crushed a regular mob in Round 1 (score >= 80)!
            if (!session.raidTriggered && !session.backupCalled && session.bossTag == null && session.tier <= 2 && verdict.score() >= 80) {
                session.backupCalled = true;
                session.tier = 3;
                session.mobStreetNickname = "Старший Брат (" + session.mobName + ")";
                session.tierBadge = "ПОДМОГА";
                nextDiss = List.of(
                        "Слышь, фраер, ты хули моего младшего братишку тут прессуешь?!",
                        "Он свистнул — и теперь базарить будешь со мной по всей строгости!",
                        "Поясни за свой беспредел, пока я тебя не закопал!"
                );
            }

            // 2) Hired "Крыша" steps in on Round 2 to back up the player!
            String kryshaPrefix = "";
            if (session.currentRound == 2 && session.hiredKryshaTag != null) {
                session.supportGauge = Math.min(0.90f, session.supportGauge + 0.15f);
                String kryshaName = getKryshaDisplayName(session.hiredKryshaTag);
                kryshaPrefix = "🛡 Твоя крыша (" + kryshaName + ") вписалась (+15% поддержки)! ";
                String kryshaBanner = "🛡 Твоя крыша (" + kryshaName + ") вписалась за тебя (+15% поддержки)!";
                if (primaryForRaid != null) {
                    ServerPlayNetworking.send(primaryForRaid, new BazarNetworking.SupportNudgePayload(session.id, session.supportGauge, kryshaBanner));
                }
                ServerPlayerEntity kryshaHelper = session.helperPlayerId != null ? server.getPlayerManager().getPlayer(session.helperPlayerId) : null;
                if (kryshaHelper != null) {
                    ServerPlayNetworking.send(kryshaHelper, new BazarNetworking.SupportNudgePayload(session.id, session.supportGauge, kryshaBanner));
                }
            }

            // Roll a Street Rule modifier for the new round!
            RoundRuleSpec nextRule = rollStreetRule(session.currentRound, session.tier, true);
            session.currentRuleId = nextRule.ruleId();
            session.currentRuleTitle = nextRule.ruleTitle();
            session.currentTabooWord = nextRule.tabooWord();
            session.currentRoundDurationSec = nextRule.durationSec() + session.playerContext.extraDurationSec();

            if ("FREESTYLE".equals(nextRule.ruleId())) {
                nextWords = List.of();
            }

            session.mobDissLines = nextDiss;
            session.promptWords = nextWords;
            session.allPromptWords.addAll(nextWords);

            UUID activeSpeaker = session.getActiveSpeakerId();
            String judgeNote = kryshaPrefix + verdict.judgeComment();

            ServerPlayerEntity primary = server.getPlayerManager().getPlayer(session.primaryPlayerId);
            ServerPlayerEntity helper = session.helperPlayerId != null ? server.getPlayerManager().getPlayer(session.helperPlayerId) : null;

            if (primary != null) {
                ServerPlayNetworking.send(primary, new BazarNetworking.RoundUpdatePayload(
                        session.id,
                        session.currentRound,
                        session.maxRounds,
                        verdict.score(),
                        session.supportGauge,
                        speakerName,
                        verdict.playerTranscript(),
                        judgeNote,
                        session.mobStreetNickname,
                        session.tierBadge,
                        session.mobDissLines,
                        session.promptWords,
                        session.currentRoundDurationSec,
                        activeSpeaker.equals(primary.getUuid()),
                        session.currentRuleId,
                        session.currentRuleTitle,
                        session.currentTabooWord
                ));
            }
            if (session.incomingCallRoundTriggered < 0 && new Random().nextFloat() < 0.22f) {
                session.incomingCallRoundTriggered = session.currentRound;
                List<String> callers = List.of("Мама", "Брательник", "Дядя Витя", "Военкомат");
                String caller = callers.get(new Random().nextInt(callers.size()));
                ServerPlayerEntity targetSpeaker = server.getPlayerManager().getPlayer(activeSpeaker);
                if (targetSpeaker != null) {
                    ServerPlayNetworking.send(targetSpeaker, new BazarNetworking.IncomingCallPayload(session.id, caller));
                }
            }

            if (helper != null) {
                ServerPlayNetworking.send(helper, new BazarNetworking.RoundUpdatePayload(
                        session.id,
                        session.currentRound,
                        session.maxRounds,
                        verdict.score(),
                        session.supportGauge,
                        speakerName,
                        verdict.playerTranscript(),
                        judgeNote,
                        session.mobStreetNickname,
                        session.tierBadge,
                        session.mobDissLines,
                        session.promptWords,
                        session.currentRoundDurationSec,
                        activeSpeaker.equals(helper.getUuid()),
                        session.currentRuleId,
                        session.currentRuleTitle,
                        session.currentTabooWord
                ));
            }
            return;
        }

        int avgScore = Math.max(0, Math.min(100, session.totalScoreSum / Math.max(1, session.roundsCompleted)));
        boolean isDraw = !knockoutWin && !knockoutLoss && session.supportGauge >= 0.48f && session.supportGauge <= 0.54f;
        boolean finalWin = !isDraw && session.supportGauge >= 0.55f;

        GeminiJudgeClient.JudgeVerdict finalVerdict = new GeminiJudgeClient.JudgeVerdict(
                finalWin,
                avgScore,
                false,
                new ArrayList<>(new LinkedHashSet<>(session.allUsedWords)),
                String.join(" | ", session.conversationHistory),
                session.bestPunchOverall,
                isDraw ? "Базар ровный — оба вывезли достойно, расходимся миром!" : verdict.judgeComment(),
                verdict.mobReaction(),
                List.of(),
                List.of()
        );
        finishShowdown(server, session, finalVerdict, isDraw);
    }

    private int classifyBribeItem(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return 0;
        Identifier id = Registries.ITEM.getId(stack.getItem());
        if ("psychedelicraft".equals(id.getNamespace())) {
            return 1; // Alcohol / cigarettes / joints are respected bribes!
        }
        if (stack.isOf(Items.EMERALD) || stack.isOf(Items.EMERALD_BLOCK)
                || stack.isOf(Items.DIAMOND) || stack.isOf(Items.DIAMOND_BLOCK)
                || stack.isOf(Items.GOLD_INGOT) || stack.isOf(Items.GOLD_BLOCK)
                || stack.isOf(Items.GOLDEN_APPLE) || stack.isOf(Items.ENCHANTED_GOLDEN_APPLE)
                || stack.isOf(Items.CAKE) || stack.isOf(Items.COOKED_BEEF)) {
            return 1;
        }
        if (stack.isOf(Items.DIRT) || stack.isOf(Items.COBBLESTONE)
                || stack.isOf(Items.ROTTEN_FLESH) || stack.isOf(Items.POISONOUS_POTATO)
                || stack.isOf(Items.SAND) || stack.isOf(Items.GRAVEL)
                || stack.isOf(Items.STICK) || stack.isOf(Items.DEAD_BUSH)) {
            return -1;
        }
        return 0;
    }

    private String buildEnvironmentContext(ServerWorld world, ServerPlayerEntity player) {
        List<String> notes = new ArrayList<>();
        if (world.isThundering()) {
            notes.add("на улице гремит гроза и льёт ливень");
        } else if (world.isRaining()) {
            notes.add("идёт дождь, игрок мокнет под дождём");
        }
        if (world.isNight()) {
            notes.add("глубокая ночь на районе");
        }
        if (player.isOnFire()) {
            notes.add("игрок прямо сейчас горит в огне");
        }
        if (player.isTouchingWater()) {
            notes.add("игрок стоит по пояс в воде");
        }
        if (player.getHealth() <= 6.0f) {
            notes.add("игрок еле живой (осталось меньше 3 сердечек HP)");
        }
        return String.join(", ", notes);
    }

    private String getKryshaDisplayName(String bossTag) {
        return switch (bossTag) {
            case "bazar_boss_padik" -> "Старший по падику";
            case "bazar_boss_kiosk" -> "Дядя Витя";
            case "bazar_boss_garage" -> "Батя с карбюратором";
            case "bazar_boss_trap" -> "Барыга-Химик";
            default -> "Местный Авторитет";
        };
    }

    private void freezeWorldTime(MinecraftServer server) {
        GameRules.BooleanRule rule = server.getGameRules().get(GameRules.DO_DAYLIGHT_CYCLE);
        if (savedDaylightCycleRule == null) {
            savedDaylightCycleRule = rule.get();
        }
        rule.set(false, server);
    }

    private void restoreWorldTimeIfIdle(MinecraftServer server) {
        if (ACTIVE_SHOWDOWNS.isEmpty() && savedDaylightCycleRule != null) {
            server.getGameRules().get(GameRules.DO_DAYLIGHT_CYCLE).set(savedDaylightCycleRule, server);
            savedDaylightCycleRule = null;
        }
    }

    private void registerCommands(CommandDispatcher<ServerCommandSource> dispatcher) {
        dispatcher.register(CommandManager.literal("bazar")
                .then(CommandManager.literal("test").executes(ctx -> {
                    ServerPlayerEntity player = ctx.getSource().getPlayerOrThrow();
                    ServerWorld world = player.getServerWorld();
                    Box box = player.getBoundingBox().expand(24.0);
                    List<LivingEntity> nearby = world.getEntitiesByClass(LivingEntity.class, box,
                            e -> e != player && !(e instanceof PlayerEntity) && !isSpectatorEntity(e.getUuid()) && e.isAlive());

                    LivingEntity target;
                    if (!nearby.isEmpty()) {
                        target = nearby.get(0);
                    } else {
                        ZombieEntity gopnik = new ZombieEntity(EntityType.ZOMBIE, world);
                        Vec3d look = player.getRotationVec(1.0f);
                        gopnik.refreshPositionAndAngles(player.getX() + look.x * 3.2, player.getY(), player.getZ() + look.z * 3.2, 0, 0);
                        gopnik.setCustomName(Text.literal("Гнилой Пахан").formatted(Formatting.RED));
                        gopnik.setCustomNameVisible(true);
                        world.spawnEntity(gopnik);
                        target = gopnik;
                    }
                    startShowdown(player, target);
                    return 1;
                }))
                .then(CommandManager.literal("duo").executes(ctx -> {
                    ServerPlayerEntity player = ctx.getSource().getPlayerOrThrow();
                    if (SOLO_PREFERENCE.remove(player.getUuid())) {
                        player.sendMessage(Text.literal("🤝 Режим ДУО включён: ближайший кент автоматически вписывается в твою стрелку!").formatted(Formatting.GREEN), false);
                    } else {
                        SOLO_PREFERENCE.add(player.getUuid());
                        player.sendMessage(Text.literal("🧍 Режим СОЛО включён: кенты не будут подтягиваться автоматически (но могут зайти по [G]).").formatted(Formatting.YELLOW), false);
                    }
                    return 1;
                }))
                .then(CommandManager.literal("krysha").executes(ctx -> {
                    ServerPlayerEntity player = ctx.getSource().getPlayerOrThrow();
                    BazarProgressionManager.PlayerProgress prog = BazarProgressionManager.get(player.getUuid());

                    // Find any spot boss the player has already defeated
                    List<String> defeatedBosses = new ArrayList<>();
                    for (String tag : List.of("bazar_boss_padik", "bazar_boss_kiosk", "bazar_boss_garage", "bazar_boss_trap")) {
                        if (prog.mobWins.getOrDefault(tag, 0) > 0) {
                            defeatedBosses.add(tag);
                        }
                    }

                    if (defeatedBosses.isEmpty()) {
                        player.sendMessage(Text.literal("❌ Сначала перебазарь хотя бы одного босса точки (Падик, Ларёк, Гараж или Притон), чтобы нанять его в крышу!").formatted(Formatting.RED), false);
                        return 0;
                    }
                    if (prog.hiredKryshaTag != null && !prog.hiredKryshaTag.isBlank()) {
                        player.sendMessage(Text.literal("🛡 У тебя уже нанята крыша (" + getKryshaDisplayName(prog.hiredKryshaTag) + ") на следующую стрелку!").formatted(Formatting.AQUA), false);
                        return 1;
                    }

                    int emeraldCount = player.getInventory().count(Items.EMERALD);
                    if (emeraldCount < 8) {
                        player.sendMessage(Text.literal("❌ Для найма крыши нужно 8 изумрудов (у тебя: " + emeraldCount + ").").formatted(Formatting.RED), false);
                        return 0;
                    }

                    // Consume 8 emeralds
                    int toRemove = 8;
                    for (int i = 0; i < player.getInventory().size() && toRemove > 0; i++) {
                        ItemStack st = player.getInventory().getStack(i);
                        if (st.isOf(Items.EMERALD)) {
                            int take = Math.min(toRemove, st.getCount());
                            st.decrement(take);
                            toRemove -= take;
                        }
                    }

                    String chosenTag = defeatedBosses.get(new Random().nextInt(defeatedBosses.size()));
                    BazarProgressionManager.setHiredKrysha(player.getUuid(), chosenTag);
                    player.sendMessage(Text.literal("🛡 Ты нанял крышу: ")
                            .formatted(Formatting.GOLD)
                            .append(Text.literal(getKryshaDisplayName(chosenTag)).formatted(Formatting.AQUA, Formatting.BOLD))
                            .append(Text.literal("! Он впишется за тебя во 2-м раунде следующей стрелки (+15% поддержки)!").formatted(Formatting.GREEN)), false);
                    return 1;
                }))
                .then(CommandManager.literal("spot")
                        .then(CommandManager.argument("type", StringArgumentType.word())
                                .suggests((ctx, builder) -> {
                                    builder.suggest("padik");
                                    builder.suggest("kiosk");
                                    builder.suggest("garage");
                                    builder.suggest("trap");
                                    builder.suggest("rift");
                                    return builder.buildFuture();
                                })
                                .executes(ctx -> {
                                    ServerPlayerEntity player = ctx.getSource().getPlayerOrThrow();
                                    String rawType = StringArgumentType.getString(ctx, "type").toLowerCase(Locale.ROOT);
                                    String kind = switch (rawType) {
                                        case "padik" -> BazarStructures.SPOT_PADIK;
                                        case "kiosk", "beer_kiosk" -> BazarStructures.SPOT_KIOSK;
                                        case "garage" -> BazarStructures.SPOT_GARAGE;
                                        case "trap", "trap_house" -> BazarStructures.SPOT_TRAP;
                                        case "rift", "nether_rift" -> BazarStructures.SPOT_RIFT;
                                        default -> null;
                                    };
                                    if (kind == null) {
                                        player.sendMessage(Text.literal("❌ Укажи тип постройки: padik, kiosk, garage, trap или rift").formatted(Formatting.RED), false);
                                        return 0;
                                    }
                                    ServerWorld world = player.getServerWorld();
                                    Vec3d look = player.getRotationVec(1.0f);
                                    BlockPos origin = BlockPos.ofFloored(
                                            player.getX() + look.x * 6.0,
                                            player.getY(),
                                            player.getZ() + look.z * 6.0
                                    );
                                    BazarStructures.buildSpotImmediate(world, origin, kind);
                                    player.sendMessage(Text.literal("🏗 Постройка [" + kind + "] заспавнена рядом! Подойди к хозяину точки и ударь его для стрелки.")
                                            .formatted(Formatting.GREEN), false);
                                    return 1;
                                })
                        )
                )
                .then(CommandManager.literal("boss")
                        .then(CommandManager.argument("type", StringArgumentType.word())
                                .suggests((ctx, builder) -> {
                                    builder.suggest("rift");
                                    builder.suggest("nether");
                                    builder.suggest("ender");
                                    builder.suggest("trap");
                                    return builder.buildFuture();
                                })
                                .executes(ctx -> {
                                    ServerPlayerEntity player = ctx.getSource().getPlayerOrThrow();
                                    String rawType = StringArgumentType.getString(ctx, "type").toLowerCase(Locale.ROOT);
                                    String bossTag = switch (rawType) {
                                        case "rift" -> "bazar_boss_rift";
                                        case "nether" -> "bazar_boss_nether";
                                        case "ender" -> "bazar_boss_ender";
                                        case "trap" -> "bazar_boss_trap";
                                        default -> null;
                                    };
                                    if (bossTag == null) {
                                        player.sendMessage(Text.literal("❌ Укажи босса: rift, nether, ender или trap").formatted(Formatting.RED), false);
                                        return 0;
                                    }
                                    ServerWorld world = player.getServerWorld();
                                    Vec3d look = player.getRotationVec(1.0f);
                                    BlockPos pos = BlockPos.ofFloored(player.getX() + look.x * 3.5, player.getY(), player.getZ() + look.z * 3.5);
                                    BazarStructures.spawnStoryBoss(world, pos, bossTag);
                                    player.sendMessage(Text.literal("👑 Босс прохождения призван! Ударь его, чтобы начать стрелку.").formatted(Formatting.GOLD), false);
                                    return 1;
                                })
                        )
                )
                .then(CommandManager.literal("config").executes(ctx -> {
                    ServerPlayerEntity player = ctx.getSource().getPlayerOrThrow();
                    ServerPlayNetworking.send(player, new BazarNetworking.OpenScreenPayload("config"));
                    return 1;
                }))
                .then(CommandManager.literal("history").executes(ctx -> {
                    ServerPlayerEntity player = ctx.getSource().getPlayerOrThrow();
                    ServerPlayNetworking.send(player, new BazarNetworking.OpenScreenPayload("history"));
                    return 1;
                }))
                .then(CommandManager.literal("rank").executes(ctx -> {
                    ServerPlayerEntity player = ctx.getSource().getPlayerOrThrow();
                    BazarProgressionManager.PlayerProgress prog = BazarProgressionManager.get(player.getUuid());
                    String rank = BazarProgressionManager.getRankTitle(prog.respectXp);
                    player.sendMessage(Text.literal("👑 Твой уличный ранг: ")
                            .formatted(Formatting.GOLD)
                            .append(Text.literal(rank).formatted(Formatting.AQUA, Formatting.BOLD))
                            .append(Text.literal(" (" + prog.respectXp + " XP | Побед: " + prog.totalWins + ", Поражений: " + prog.totalLosses + ")").formatted(Formatting.GRAY)), false);
                    return 1;
                }))
                .then(CommandManager.literal("reload").executes(ctx -> {
                    BazarConfig.reload();
                    ctx.getSource().sendFeedback(() -> Text.literal("✅ Конфиг bazar_mod.properties перезагружен!").formatted(Formatting.GREEN), false);
                    return 1;
                }))
        );
    }

    private void startShowdown(ServerPlayerEntity player, LivingEntity target) {
        BazarConfig cfg = BazarConfig.get();
        ServerWorld world = player.getServerWorld();
        MinecraftServer server = world.getServer();

        ServerPlayerEntity duoPartner = null;
        if (!SOLO_PREFERENCE.contains(player.getUuid())) {
            List<ServerPlayerEntity> nearbyFriends = world.getPlayers(p -> p != player
                    && !isPlayerInShowdown(p.getUuid())
                    && !SOLO_PREFERENCE.contains(p.getUuid())
                    && p.squaredDistanceTo(player) <= 225.0);
            if (!nearbyFriends.isEmpty()) {
                duoPartner = nearbyFriends.get(0);
            }
        }
        boolean isDuo = (duoPartner != null);

        PsychedelicraftIntegration.PlayerBattleContext pCtx = PsychedelicraftIntegration.inspectPlayerContext(player);
        String hiredKrysha = BazarProgressionManager.consumeHiredKrysha(player.getUuid());

        String bossTag = BazarDictionary.getSpotBossTag(target);
        String mobKey = bossTag != null ? bossTag : Registries.ENTITY_TYPE.getId(target.getType()).getPath();
        int curWins = BazarProgressionManager.getMobWins(player.getUuid(), mobKey);
        BazarDictionary.PromptBundle bundle = BazarDictionary.generateFor(target, curWins, isDuo);
        int reqWins = bossTag != null ? 1 : BazarProgressionManager.getRequiredWinsForTier(bundle.tier());

        int tierDifficultyAdd = switch (bundle.tier()) {
            case 2 -> 5;
            case 3 -> 10;
            case 4 -> 15;
            default -> 0;
        };
        int baseThreshold = bossTag != null ? Math.max(cfg.minWinScore, 62) : cfg.minWinScore;
        int effectiveThreshold = Math.max(35, Math.min(90, baseThreshold + tierDifficultyAdd + (curWins * 4) + pCtx.thresholdModifier()));

        ShowdownSession session = new ShowdownSession(
                player.getUuid(),
                target,
                bundle,
                pCtx,
                hiredKrysha,
                effectiveThreshold,
                cfg.battleDurationSec,
                world.getTime()
        );
        if (new Random().nextFloat() < 0.20f) {
            session.incomingCallRoundTriggered = 1;
            List<String> callers = List.of("Мама", "Брательник", "Дядя Витя", "Неизвестный");
            String caller = callers.get(new Random().nextInt(callers.size()));
            ServerPlayNetworking.send(player, new BazarNetworking.IncomingCallPayload(session.id, caller));
        }

        if (duoPartner != null) {
            session.helperPlayerId = duoPartner.getUuid();
        }

        // Roll Round 1 Street Rule
        RoundRuleSpec r1Rule = rollStreetRule(1, bundle.tier(), true);
        session.currentRuleId = r1Rule.ruleId();
        session.currentRuleTitle = r1Rule.ruleTitle();
        session.currentTabooWord = r1Rule.tabooWord();
        session.currentRoundDurationSec = r1Rule.durationSec() + pCtx.extraDurationSec();

        ACTIVE_SHOWDOWNS.put(session.id, session);

        freezeWorldTime(server);

        int freezeTicks = (cfg.battleDurationSec + 25) * 20;
        if (target instanceof MobEntity mobEnt) {
            mobEnt.setAiDisabled(true);
            mobEnt.setTarget(null);
        }
        target.setVelocity(Vec3d.ZERO);
        target.addStatusEffect(new StatusEffectInstance(StatusEffects.SLOWNESS, freezeTicks, 255, false, false));
        target.addStatusEffect(new StatusEffectInstance(StatusEffects.RESISTANCE, freezeTicks, 255, false, false));
        world.spawnParticles(ParticleTypes.CAMPFIRE_COSY_SMOKE, target.getX(), target.getY() + 1.0, target.getZ(), 30, 0.8, 0.5, 0.8, 0.02);

        spawnSpectatorsAroundArena(world, player, target, session);

        BazarProgressionManager.PlayerProgress prog = BazarProgressionManager.get(player.getUuid());
        String partnerName = duoPartner != null ? duoPartner.getName().getString() : "";

        ServerPlayNetworking.send(player, new BazarNetworking.StartShowdownPayload(
                session.id,
                session.targetEntityId,
                session.mobName,
                session.mobStreetNickname,
                session.tierBadge,
                session.mobDissLines,
                session.promptWords,
                session.currentRoundDurationSec,
                session.currentRound,
                session.maxRounds,
                session.supportGauge,
                isDuo,
                partnerName,
                true,
                session.currentRuleId,
                session.currentRuleTitle,
                session.currentTabooWord,
                pCtx.stateTag(),
                pCtx.stateLabel(),
                curWins,
                reqWins,
                BazarProgressionManager.getRankTitle(prog.respectXp),
                prog.respectXp
        ));

        if (duoPartner != null) {
            BazarProgressionManager.PlayerProgress pProg = BazarProgressionManager.get(duoPartner.getUuid());
            int pWins = BazarProgressionManager.getMobWins(duoPartner.getUuid(), mobKey);
            ServerPlayNetworking.send(duoPartner, new BazarNetworking.StartShowdownPayload(
                    session.id,
                    session.targetEntityId,
                    session.mobName,
                    session.mobStreetNickname,
                    session.tierBadge,
                    session.mobDissLines,
                    session.promptWords,
                    session.currentRoundDurationSec,
                    session.currentRound,
                    session.maxRounds,
                    session.supportGauge,
                    true,
                    player.getName().getString(),
                    false,
                    session.currentRuleId,
                    session.currentRuleTitle,
                    session.currentTabooWord,
                    pCtx.stateTag(),
                    pCtx.stateLabel(),
                    pWins,
                    reqWins,
                    BazarProgressionManager.getRankTitle(pProg.respectXp),
                    pProg.respectXp
            ));
            player.sendMessage(Text.literal("🤝 ДУО-СТРЕЛКА! Вы с кентом ")
                    .formatted(Formatting.AQUA)
                    .append(Text.literal(partnerName).formatted(Formatting.GOLD, Formatting.BOLD))
                    .append(Text.literal(" зачитаете по очереди!").formatted(Formatting.AQUA)), false);
        } else {
            List<ServerPlayerEntity> friends = world.getPlayers(p -> p != player && p.squaredDistanceTo(player) <= 576.0);
            for (ServerPlayerEntity friend : friends) {
                if (!isPlayerInShowdown(friend.getUuid())) {
                    ServerPlayNetworking.send(friend, new BazarNetworking.InviteFriendPayload(
                            session.id,
                            player.getName().getString(),
                            session.mobStreetNickname
                    ));
                }
            }
        }
    }

    private void spawnSpectatorsAroundArena(ServerWorld world, ServerPlayerEntity player, LivingEntity target, ShowdownSession session) {
        Vec3d pPos = player.getPos();
        Vec3d mPos = target.getPos();
        Vec3d mid = pPos.add(mPos).multiply(0.5);
        Vec3d dir = mPos.subtract(pPos);
        if (dir.lengthSquared() < 0.01) {
            dir = player.getRotationVec(1.0f);
        }
        dir = new Vec3d(dir.x, 0, dir.z).normalize();
        Vec3d side = new Vec3d(-dir.z, 0, dir.x);

        Vec3d[] offsets = new Vec3d[] {
                mid.add(side.multiply(2.8)).add(dir.multiply(-0.8)),
                mid.add(side.multiply(3.2)).add(dir.multiply(0.9)),
                mid.add(side.multiply(-2.8)).add(dir.multiply(-0.8)),
                mid.add(side.multiply(-3.2)).add(dir.multiply(0.9))
        };

        List<String> names = new ArrayList<>(SPECTATOR_NAMES);
        Collections.shuffle(names);

        for (int i = 0; i < offsets.length; i++) {
            Vec3d spot = offsets[i];
            BlockPos topPos = world.getTopPosition(Heightmap.Type.MOTION_BLOCKING_NO_LEAVES, BlockPos.ofFloored(spot.x, mid.y, spot.z));
            double spawnY = Math.abs(topPos.getY() - mid.y) <= 3.0 ? topPos.getY() : mid.y;

            VillagerEntity spectator = new VillagerEntity(EntityType.VILLAGER, world);
            spectator.refreshPositionAndAngles(spot.x, spawnY, spot.z, 0, 0);
            spectator.setAiDisabled(true);
            spectator.setInvulnerable(true);
            spectator.setSilent(true);
            spectator.setCustomName(Text.literal(names.get(i % names.size())));
            spectator.setCustomNameVisible(true);
            spectator.lookAt(EntityAnchorArgumentType.EntityAnchor.EYES, mid.add(0, 1.2, 0));

            if (world.spawnEntity(spectator)) {
                session.spectatorIds.add(spectator.getUuid());
                world.spawnParticles(ParticleTypes.POOF, spot.x, spawnY + 0.8, spot.z, 10, 0.3, 0.4, 0.3, 0.02);
            }
        }
    }

    private void cleanupSessionEntities(ServerWorld world, ShowdownSession session) {
        for (UUID specId : session.spectatorIds) {
            Entity spec = world.getEntity(specId);
            if (spec != null) {
                world.spawnParticles(ParticleTypes.POOF, spec.getX(), spec.getY() + 0.8, spec.getZ(), 8, 0.25, 0.4, 0.25, 0.02);
                spec.discard();
            }
        }
        session.spectatorIds.clear();

        for (Map.Entry<UUID, Boolean> entry : session.frozenBystanders.entrySet()) {
            Entity ent = world.getEntity(entry.getKey());
            if (ent instanceof MobEntity mob && mob.isAlive()) {
                mob.setAiDisabled(entry.getValue());
            }
        }
        session.frozenBystanders.clear();

        if (world.getEntity(session.targetMobId) instanceof LivingEntity mob && mob.isAlive()) {
            if (mob instanceof MobEntity mobEnt) {
                mobEnt.setAiDisabled(session.targetOriginalAiDisabled);
            }
            mob.removeStatusEffect(StatusEffects.SLOWNESS);
            mob.removeStatusEffect(StatusEffects.RESISTANCE);
        }
    }

    private void finishShowdown(MinecraftServer server, ShowdownSession session, GeminiJudgeClient.JudgeVerdict verdict) {
        finishShowdown(server, session, verdict, false);
    }

    private void finishShowdown(MinecraftServer server, ShowdownSession session, GeminiJudgeClient.JudgeVerdict verdict, boolean isDraw) {
        ACTIVE_SHOWDOWNS.remove(session.id);
        restoreWorldTimeIfIdle(server);

        ServerPlayerEntity primary = server.getPlayerManager().getPlayer(session.primaryPlayerId);
        if (primary == null) return;

        ServerWorld world = primary.getServerWorld();
        cleanupSessionEntities(world, session);

        LivingEntity mob = (world.getEntity(session.targetMobId) instanceof LivingEntity le && le.isAlive()) ? le : null;
        if (mob != null) {
            IMMUNE_UNTIL_TICK.put(mob.getUuid(), world.getTime() + (isDraw ? 140L : 100L));
        }

        List<ServerPlayerEntity> participants = new ArrayList<>();
        participants.add(primary);
        ServerPlayerEntity helper = session.helperPlayerId != null ? server.getPlayerManager().getPlayer(session.helperPlayerId) : null;
        if (helper != null) {
            participants.add(helper);
        }

        List<String> distinctPromptWords = new ArrayList<>(new LinkedHashSet<>(session.allPromptWords));

        for (ServerPlayerEntity participant : participants) {
            BazarProgressionManager.BattleOutcomeUpdate progUpdate = isDraw
                    ? BazarProgressionManager.recordDraw(participant.getUuid(), session.mobTypeKey, session.tier)
                    : BazarProgressionManager.recordBattle(
                            participant.getUuid(),
                            session.mobTypeKey,
                            session.tier,
                            verdict.win(),
                            verdict.score()
                    );

            BazarNetworking.ShowdownResultPayload resultPayload = new BazarNetworking.ShowdownResultPayload(
                    verdict.win(),
                    verdict.score(),
                    session.supportGauge,
                    distinctPromptWords,
                    verdict.usedWords(),
                    verdict.playerTranscript(),
                    verdict.bestPunch(),
                    verdict.judgeComment(),
                    verdict.mobReaction(),
                    progUpdate.xpGained(),
                    progUpdate.totalXp(),
                    progUpdate.newRank(),
                    progUpdate.rankUp(),
                    progUpdate.mobWinsAfter(),
                    progUpdate.mobWinsRequired(),
                    progUpdate.newlyDominated()
            );
            ServerPlayNetworking.send(participant, resultPayload);

            if (progUpdate.rankUp()) {
                participant.sendMessage(Text.literal("👑 ПОВЫШЕНИЕ РАНГА! Теперь ты: ").formatted(Formatting.GOLD, Formatting.BOLD)
                        .append(Text.literal(progUpdate.newRank()).formatted(Formatting.AQUA, Formatting.BOLD)), false);
                world.playSound(null, participant.getBlockPos(), SoundEvents.ENTITY_PLAYER_LEVELUP, SoundCategory.PLAYERS, 1.0f, 1.0f);
            }

            if (progUpdate.newlyDominated() && session.bossTag == null) {
                participant.sendMessage(Text.literal("🔥 ДОМИНАЦИЯ! Все мобы типа [" + session.mobName + "] теперь боятся тебя и будут съёбывать без боя!")
                        .formatted(Formatting.LIGHT_PURPLE, Formatting.BOLD), false);
            }
        }

        if (isDraw) {
            for (ServerPlayerEntity p : participants) {
                p.sendMessage(Text.literal("🤝 НИЧЬЯ! Базар ровный — разошлись миром с взаимным уважением (+8 XP).")
                        .formatted(Formatting.GOLD, Formatting.BOLD), false);
            }
            world.playSound(null, primary.getBlockPos(), SoundEvents.ENTITY_EXPERIENCE_ORB_PICKUP, SoundCategory.PLAYERS, 1.0f, 1.0f);
            return;
        }

        if (verdict.win()) {
            for (ServerPlayerEntity p : participants) {
                BazarProgressionManager.PlayerProgress pp = BazarProgressionManager.get(p.getUuid());
                int rankLvl = BazarProgressionManager.getRankLevel(pp.respectXp);
                p.addStatusEffect(new StatusEffectInstance(StatusEffects.SPEED, 600 + rankLvl * 100, rankLvl >= 2 ? 1 : 0));
                p.addStatusEffect(new StatusEffectInstance(StatusEffects.STRENGTH, 600 + rankLvl * 100, rankLvl >= 4 ? 1 : 0));
                if (rankLvl >= 4) {
                    p.addStatusEffect(new StatusEffectInstance(StatusEffects.LUCK, 1200, 0));
                }
            }
            world.playSound(null, primary.getBlockPos(), SoundEvents.UI_TOAST_CHALLENGE_COMPLETE, SoundCategory.PLAYERS, 1.0f, 1.0f);

            if (mob != null) {
                world.spawnParticles(ParticleTypes.TOTEM_OF_UNDYING, mob.getX(), mob.getY() + 1.0, mob.getZ(), 50, 0.6, 0.8, 0.6, 0.2);

                for (int idx = 0; idx < participants.size(); idx++) {
                    int emeraldBonus = (session.bossTag != null ? 5 : 2) + new Random().nextInt(3);
                    world.spawnEntity(new ItemEntity(world, mob.getX(), mob.getY() + 0.5, mob.getZ(), new ItemStack(Items.EMERALD, emeraldBonus)));

                    for (ItemStack drop : PsychedelicraftIntegration.generateBossOrTierLoot(world, session.bossTag, session.tier)) {
                        world.spawnEntity(new ItemEntity(world, mob.getX(), mob.getY() + 0.5, mob.getZ(), drop));
                    }
                }

                if ("bazar_boss_rift".equals(session.bossTag)) {
                    BlockPos portalSpot = mob.getBlockPos();
                    BazarStructures.buildAndIgniteNetherPortal(world, portalSpot);
                    for (ServerPlayerEntity p : participants) {
                        p.sendMessage(Text.literal("🌀 ВРАТА В АД ОТКРЫТЫ! Портал построен и зажжён прямо рядом с вами!")
                                .formatted(Formatting.LIGHT_PURPLE, Formatting.BOLD), false);
                    }
                } else if ("bazar_boss_nether".equals(session.bossTag)) {
                    for (ServerPlayerEntity p : participants) {
                        p.sendMessage(Text.literal("🔥 ПАХАН НЕЗЕРА ПОВЕРЖЕН! Забирай огненные стержни для Очей Края!")
                                .formatted(Formatting.GOLD, Formatting.BOLD), false);
                    }
                } else if ("bazar_boss_ender".equals(session.bossTag)) {
                    for (ServerPlayerEntity p : participants) {
                        p.sendMessage(Text.literal("👁 ХРАНИТЕЛЬ ОЧЕЙ СЛОМЛЕН! Очи Края твои — пора искать крепость Энда!")
                                .formatted(Formatting.AQUA, Formatting.BOLD), false);
                    }
                } else if (mob instanceof EnderDragonEntity dragon) {
                    server.getPlayerManager().broadcast(Text.literal("🏆 ")
                            .formatted(Formatting.GOLD)
                            .append(primary.getName().copy().formatted(Formatting.AQUA, Formatting.BOLD))
                            .append(Text.literal(" ПЕРЕБАЗАРИЛ ПАХАНШУ КРАЯ И ПРОШЁЛ ИГРУ ПО ПОНЯТИЯМ!").formatted(Formatting.GOLD, Formatting.BOLD)), false);
                    for (int f = 0; f < 5; f++) {
                        FireworkRocketEntity rocket = new FireworkRocketEntity(world,
                                primary.getX() + (f - 2) * 2.0, primary.getY() + 2.0, primary.getZ(),
                                new ItemStack(Items.FIREWORK_ROCKET));
                        world.spawnEntity(rocket);
                    }
                    dragon.getPhaseManager().setPhase(PhaseType.DYING);
                    dragon.setHealth(0.0f);
                } else if (session.bossTag != null) {
                    for (ServerPlayerEntity p : participants) {
                        p.sendMessage(Text.literal("🔓 ТОЧКА ЗАХВАЧЕНА! Общак в сундуке открыт, а с хозяина выпали ништяки!")
                                .formatted(Formatting.GREEN, Formatting.BOLD), false);
                    }
                }

                if (!(mob instanceof EnderDragonEntity)) {
                    mob.damage(world.getDamageSources().playerAttack(primary), 9999.0f);
                }
            }
        } else {
            for (ServerPlayerEntity p : participants) {
                p.addStatusEffect(new StatusEffectInstance(StatusEffects.GLOWING, 900, 0));
                p.addStatusEffect(new StatusEffectInstance(StatusEffects.WEAKNESS, 600, 0));
                if (mob != null) {
                    Vec3d knock = p.getPos().subtract(mob.getPos()).normalize().multiply(1.4);
                    p.addVelocity(knock.x, 0.45, knock.z);
                    p.velocityModified = true;
                    p.damage(world.getDamageSources().mobAttack(mob), 5.0f);
                }
            }
            world.playSound(null, primary.getBlockPos(), SoundEvents.ENTITY_VILLAGER_NO, SoundCategory.PLAYERS, 1.2f, 0.8f);
        }
    }

    private boolean isPlayerInShowdown(UUID playerId) {
        return ACTIVE_SHOWDOWNS.values().stream()
                .anyMatch(s -> s.primaryPlayerId.equals(playerId) || playerId.equals(s.helperPlayerId));
    }

    private boolean isMobInShowdown(UUID mobId) {
        return ACTIVE_SHOWDOWNS.values().stream()
                .anyMatch(s -> s.targetMobId.equals(mobId));
    }

    static boolean isBossInShowdown(UUID mobId) {
        return ACTIVE_SHOWDOWNS.values().stream()
                .anyMatch(s -> s.targetMobId.equals(mobId));
    }

    private boolean isSpectatorEntity(UUID entityId) {
        return ACTIVE_SHOWDOWNS.values().stream()
                .anyMatch(s -> s.spectatorIds.contains(entityId));
    }
}
