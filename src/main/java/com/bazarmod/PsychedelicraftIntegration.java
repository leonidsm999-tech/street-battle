package com.bazarmod;

import com.google.gson.JsonObject;
import com.mojang.serialization.Codec;
import com.mojang.serialization.JsonOps;
import net.minecraft.component.ComponentType;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.LoreComponent;
import net.minecraft.component.type.PotionContentsComponent;
import net.minecraft.enchantment.Enchantments;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.potion.Potions;
import net.minecraft.registry.Registries;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.registry.RegistryWrapper;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import net.minecraft.util.Identifier;

import java.lang.reflect.Method;
import java.util.*;

public class PsychedelicraftIntegration {
    private static final Random RANDOM = new Random();

    public record PlayerBattleContext(
            String stateTag,        // "NORMAL", "DRUNK", "CHILL", "SMOKER"
            String stateLabel,      // Human-readable HUD badge
            String aiContextNote,   // Context passed to Gemini
            int thresholdModifier,  // e.g. -10 when drunk ("Храбрая вода")
            int extraDurationSec,   // e.g. +5s when on chill
            String inventoryRoast   // Summary of player's held item/armor for mob roasts
    ) {}

    public static boolean isLoaded() {
        return Registries.ITEM.containsId(Identifier.of("psychedelicraft", "cigarette"));
    }

    /**
     * Inspects the player's Psychedelicraft drug/alcohol state (via reflection or held items/effects)
     * plus their equipped gear & hotbar so mobs and Смотрящий react to their real state and loot!
     */
    public static PlayerBattleContext inspectPlayerContext(ServerPlayerEntity player) {
        String stateTag = "NORMAL";
        String stateLabel = "";
        String aiStateNote = "";
        int thresholdMod = 0;
        int extraSec = 0;

        float alcoholLevel = getDrugLevelReflection(player, "ALCOHOL");
        float cannabisLevel = getDrugLevelReflection(player, "CANNABIS");
        float tobaccoLevel = getDrugLevelReflection(player, "TOBACCO");

        // Fallback detection via held items or nausea/hunger effects if reflection wasn't active
        ItemStack mainHand = player.getMainHandStack();
        ItemStack offHand = player.getOffHandStack();
        String heldIds = (Registries.ITEM.getId(mainHand.getItem()) + " " + Registries.ITEM.getId(offHand.getItem())).toLowerCase(Locale.ROOT);

        if (alcoholLevel > 0.08f || player.hasStatusEffect(StatusEffects.NAUSEA)
                || heldIds.contains("bottle") || heldIds.contains("wooden_mug")) {
            stateTag = "DRUNK";
            stateLabel = "🍺 ПОД ШАФЕ (-10 порог, слова плывут)";
            aiStateNote = "Игрок вышел на стрелку под градусом («храбрая вода»): он максимально дерзкий, за словом в карман не лезет, за это Смотрящий прощает мелкие оговорки.";
            thresholdMod = -10;
        } else if (cannabisLevel > 0.08f || heldIds.contains("joint") || heldIds.contains("bong")) {
            stateTag = "CHILL";
            stateLabel = "🌿 НА ЧИЛЛЕ (+5с на раунд)";
            aiStateNote = "Игрок на лютом чилле после косячка/бонга: говорит расслабленно, философски и с угаром, подкалывай его, если он тупит или зависает.";
            extraSec = 5;
        } else if (tobaccoLevel > 0.08f || heldIds.contains("cigarette") || heldIds.contains("cigar")) {
            stateTag = "SMOKER";
            stateLabel = "🚬 НА ПЕРЕКУРЕ (+5% поддержки)";
            aiStateNote = "Игрок стоит с сигареткой на спокойном перекуре, держит марку опытного дворового пацана.";
        }

        // Build inventory/equipment summary for targeted mob roasts!
        List<String> gearNotes = new ArrayList<>();
        if (mainHand.isEmpty()) {
            gearNotes.add("с пустыми руками как голодранец");
        } else {
            gearNotes.add("держит в руке «" + mainHand.getName().getString() + "»");
        }

        int armorPieces = 0;
        for (ItemStack armor : player.getArmorItems()) {
            if (!armor.isEmpty()) armorPieces++;
        }
        if (armorPieces == 0) {
            gearNotes.add("совсем без брони (в одних трусах)");
        } else if (armorPieces < 4) {
            gearNotes.add("в неполной броне (" + armorPieces + "/4 куска)");
        } else {
            gearNotes.add("в полном комплекте брони (" + player.getInventory().getArmorStack(2).getName().getString() + ")");
        }

        // Check for funny/trash items in hotbar
        for (int i = 0; i < 9; i++) {
            ItemStack st = player.getInventory().getStack(i);
            if (st.isEmpty()) continue;
            if (st.isOf(Items.ROTTEN_FLESH) || st.isOf(Items.DIRT) || st.isOf(Items.POISONOUS_POTATO) || st.isOf(Items.WOODEN_PICKAXE)) {
                gearNotes.add("таскает в кармане хлам («" + st.getName().getString() + "»)");
                break;
            }
        }

        String inventoryRoast = String.join(", ", gearNotes);
        return new PlayerBattleContext(stateTag, stateLabel, aiStateNote, thresholdMod, extraSec, inventoryRoast);
    }

    private static float getDrugLevelReflection(ServerPlayerEntity player, String drugEnumName) {
        try {
            Class<?> drugPropsClass = Class.forName("ivorius.psychedelicraft.entity.drug.DrugProperties");
            Method ofMethod = drugPropsClass.getMethod("of", net.minecraft.entity.Entity.class);
            Object props = ofMethod.invoke(null, player);
            if (props == null) return 0.0f;

            Class<?> drugTypeClass = Class.forName("ivorius.psychedelicraft.entity.drug.DrugType");
            Object drugType = drugTypeClass.getField(drugEnumName).get(null);

            Method getDrugValue = drugPropsClass.getMethod("getDrugValue", drugTypeClass);
            Object val = getDrugValue.invoke(props, drugType);
            if (val instanceof Number num) {
                return num.floatValue();
            }
        } catch (Throwable ignored) {
        }
        return 0.0f;
    }

    public static ItemStack createCigarette(int count) {
        return getItemStack("psychedelicraft", "cigarette", count, Items.PAPER);
    }

    public static ItemStack createJoint(int count) {
        return getItemStack("psychedelicraft", "joint", count, Items.KELP);
    }

    public static ItemStack createCigar(int count) {
        return getItemStack("psychedelicraft", "cigar", count, Items.STICK);
    }

    public static ItemStack createBong() {
        return getItemStack("psychedelicraft", "bong", 1, Items.GLASS_BOTTLE);
    }

    public static ItemStack createVodkaBottle() {
        ItemStack bottle = getItemStack("psychedelicraft", "bottle", 1, Items.POTION);
        if (!isLoaded()) {
            bottle.set(DataComponentTypes.CUSTOM_NAME, Text.literal("Беленькая (Водка)").formatted(Formatting.AQUA));
            return bottle;
        }
        JsonObject attrs = new JsonObject();
        attrs.addProperty("fermentation", 2);
        attrs.addProperty("distillation", 3);
        applyFluidComponent(bottle, "psychedelicraft:potato", 40500, attrs);
        bottle.set(DataComponentTypes.LORE, new LoreComponent(List.of(
                Text.literal("«Дворовая Столичная» — 40 оборотов").formatted(Formatting.GRAY)
        )));
        return bottle;
    }

    public static ItemStack createBeerMug() {
        ItemStack mug = getItemStack("psychedelicraft", "wooden_mug", 1, Items.HONEY_BOTTLE);
        if (!isLoaded()) {
            mug.set(DataComponentTypes.CUSTOM_NAME, Text.literal("Живое Пенное").formatted(Formatting.GOLD));
            return mug;
        }
        JsonObject attrs = new JsonObject();
        attrs.addProperty("fermentation", 2);
        attrs.addProperty("maturation", 2);
        applyFluidComponent(mug, "psychedelicraft:wheat_hop", 40500, attrs);
        mug.set(DataComponentTypes.LORE, new LoreComponent(List.of(
                Text.literal("«Разливное из ларька у дома»").formatted(Formatting.YELLOW)
        )));
        return mug;
    }

    public static List<ItemStack> generateBossOrTierLoot(ServerWorld world, String bossTag, int tier) {
        List<ItemStack> loot = new ArrayList<>();
        if ("bazar_boss_padik".equals(bossTag)) {
            loot.add(createCigarette(6 + RANDOM.nextInt(6)));
            loot.add(createJoint(2 + RANDOM.nextInt(3)));
            loot.add(createBeerMug());
            loot.add(new ItemStack(Items.COOKED_BEEF, 4 + RANDOM.nextInt(5)));
            ItemStack boots = new ItemStack(Items.CHAINMAIL_BOOTS);
            enchantProtection(world, boots, 2);
            loot.add(boots);
        } else if ("bazar_boss_kiosk".equals(bossTag)) {
            loot.add(createBeerMug());
            loot.add(createBeerMug());
            loot.add(createVodkaBottle());
            loot.add(createCigarette(4 + RANDOM.nextInt(5)));
            loot.add(new ItemStack(Items.COOKED_COD, 6 + RANDOM.nextInt(6)));
            loot.add(new ItemStack(Items.COOKED_PORKCHOP, 3 + RANDOM.nextInt(4)));
        } else if ("bazar_boss_garage".equals(bossTag)) {
            loot.add(createVodkaBottle());
            loot.add(createVodkaBottle());
            loot.add(createCigar(2 + RANDOM.nextInt(3)));
            loot.add(createJoint(1 + RANDOM.nextInt(2)));
            ItemStack chest = new ItemStack(Items.IRON_CHESTPLATE);
            enchantProtection(world, chest, 2);
            loot.add(chest);
            loot.add(new ItemStack(Items.IRON_PICKAXE));
        } else if ("bazar_boss_trap".equals(bossTag)) {
            loot.add(createBong());
            loot.add(createJoint(3 + RANDOM.nextInt(4)));
            loot.add(createCigar(2 + RANDOM.nextInt(3)));
            loot.add(new ItemStack(Items.GOLDEN_APPLE, 1 + RANDOM.nextInt(2)));
            loot.add(PotionContentsComponent.createStack(Items.POTION, Potions.STRONG_HEALING));
            ItemStack helm = new ItemStack(Items.CHAINMAIL_HELMET);
            enchantProtection(world, helm, 2);
            loot.add(helm);
        } else if ("bazar_boss_rift".equals(bossTag)) {
            loot.add(createVodkaBottle());
            loot.add(createJoint(2));
            loot.add(new ItemStack(Items.OBSIDIAN, 4));
            loot.add(new ItemStack(Items.FIRE_CHARGE, 2));
            loot.add(new ItemStack(Items.COOKED_BEEF, 6));
            ItemStack legs = new ItemStack(Items.IRON_LEGGINGS);
            enchantProtection(world, legs, 2);
            loot.add(legs);
        } else if ("bazar_boss_nether".equals(bossTag)) {
            loot.add(new ItemStack(Items.BLAZE_ROD, 4 + RANDOM.nextInt(3)));
            loot.add(PotionContentsComponent.createStack(Items.POTION, Potions.LONG_FIRE_RESISTANCE));
            loot.add(createVodkaBottle());
            loot.add(new ItemStack(Items.GOLDEN_APPLE, 2));
            loot.add(new ItemStack(Items.DIAMOND_SWORD));
        } else if ("bazar_boss_ender".equals(bossTag)) {
            loot.add(new ItemStack(Items.ENDER_EYE, 5 + RANDOM.nextInt(3)));
            loot.add(new ItemStack(Items.ENDER_PEARL, 3 + RANDOM.nextInt(3)));
            loot.add(createJoint(3));
            ItemStack diaChest = new ItemStack(Items.DIAMOND_CHESTPLATE);
            enchantProtection(world, diaChest, 3);
            loot.add(diaChest);
        } else {
            if (tier == 1) {
                loot.add(new ItemStack(Items.BREAD, 2 + RANDOM.nextInt(3)));
                if (RANDOM.nextBoolean()) loot.add(createCigarette(1 + RANDOM.nextInt(2)));
            } else if (tier == 2) {
                loot.add(new ItemStack(Items.COOKED_BEEF, 2 + RANDOM.nextInt(2)));
                int roll = RANDOM.nextInt(3);
                if (roll == 0) loot.add(createCigarette(2 + RANDOM.nextInt(3)));
                else if (roll == 1) loot.add(createBeerMug());
                else loot.add(new ItemStack(Items.IRON_INGOT, 2 + RANDOM.nextInt(3)));
            } else {
                loot.add(createJoint(1 + RANDOM.nextInt(2)));
                loot.add(createVodkaBottle());
                loot.add(new ItemStack(Items.GOLDEN_APPLE, 1));
            }
        }
        return loot;
    }

    private static void enchantProtection(ServerWorld world, ItemStack stack, int level) {
        try {
            RegistryWrapper.Impl<net.minecraft.enchantment.Enchantment> reg = world.getRegistryManager().getWrapperOrThrow(RegistryKeys.ENCHANTMENT);
            reg.getOptional(Enchantments.PROTECTION).ifPresent(entry -> stack.addEnchantment(entry, level));
        } catch (Exception ignored) {}
    }

    private static ItemStack getItemStack(String namespace, String path, int count, Item fallback) {
        Identifier id = Identifier.of(namespace, path);
        if (Registries.ITEM.containsId(id)) {
            Item item = Registries.ITEM.get(id);
            return new ItemStack(item, count);
        }
        return new ItemStack(fallback, count);
    }

    @SuppressWarnings("unchecked")
    private static void applyFluidComponent(ItemStack stack, String fluidId, int amount, JsonObject attributes) {
        try {
            Identifier compId = Identifier.of("psychedelicraft", "fluids");
            ComponentType<?> rawType = Registries.DATA_COMPONENT_TYPE.get(compId);
            if (rawType == null || rawType.getCodec() == null) return;

            JsonObject root = new JsonObject();
            root.addProperty("fluid", fluidId);
            root.addProperty("amount", amount);
            if (attributes != null) {
                root.add("attributes", attributes);
            }

            Codec<Object> codec = (Codec<Object>) rawType.getCodec();
            Optional<Object> parsed = codec.parse(JsonOps.INSTANCE, root).result();
            parsed.ifPresent(val -> stack.set((ComponentType<Object>) rawType, val));
        } catch (Exception e) {
            BazarMod.LOGGER.debug("Could not apply psychedelicraft fluid component: {}", e.getMessage());
        }
    }
}
