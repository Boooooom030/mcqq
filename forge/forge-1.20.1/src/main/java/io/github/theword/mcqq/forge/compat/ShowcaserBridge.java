package io.github.theword.mcqq.forge.compat;

import io.github.lolens.showcaser.api.sharecontext.ShareContext;
import io.github.theword.mcqq.core.Log;
import io.github.theword.mcqq.forge.McQqApi;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.nbt.TagParser;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.registries.ForgeRegistries;

/**
 * 解析 Showcaser 的服务端 ShareContext 并通过 McQqApi 转发到 QQ。
 * 注意：刻意不直接引用 com.google.gson.*，避免 Shadow relocate 后与 Showcaser API 签名不匹配。
 */
public final class ShowcaserBridge {
    private static volatile boolean ftbServerChecked = false;
    private static volatile Field ftbServerInstanceField;
    private static volatile Method ftbServerGetQuestMethod;
    private static volatile Method ftbServerGetRawTitleMethod;

    private ShowcaserBridge() {
    }

    public static void onShareDisplay(ShareContext context, String senderName) {
        if (context == null) {
            return;
        }
        try {
            String player = stripFormatting(senderName);
            if (player.isEmpty()) {
                player = "未知玩家";
            }
            FormattedShowcase formatted = formatContextWithEnchants(context);
            if (formatted != null && !formatted.summary.isBlank()) {
                McQqApi.forwardShowcase(player, formatted.summary, formatted.enchantSuffix);
            }
        } catch (Throwable t) {
            Log.warn("处理 Showcaser 展示事件失败", t);
        }
    }

    private record FormattedShowcase(String summary, String enchantSuffix) {
    }

    static String formatContext(ShareContext context) {
        FormattedShowcase formatted = formatContextWithEnchants(context);
        return formatted == null ? "" : formatted.summary;
    }

    private static FormattedShowcase formatContextWithEnchants(ShareContext context) {
        ResourceLocation id = context.getId();
        String idStr = id == null ? "" : id.toString();

        // 1. 背包 / 创造背包 / 通用容器物品展示
        if ("showcaser:player_inventory".equals(idStr)
            || "showcaser:creative_inventory".equals(idStr)
            || "showcaser:fallback".equals(idStr)) {
            if (context.hasItemStack()) {
                return formatItemStackResult("", context.getItemStack());
            }
        }

        // 2. JEI 配方 / 流体展示
        if ("showcaser:jei".equals(idStr)) {
            return formatJei(context);
        }

        // 3. EMI 配方展示
        if ("showcaser:emi".equals(idStr)) {
            return formatEmi(context);
        }

        // 4. REI 配方 / 流体展示
        if ("showcaser:rei".equals(idStr)) {
            return formatRei(context);
        }

        // 5. AE2 ME 终端库存展示
        if ("showcaser:ae2".equals(idStr)) {
            return formatAe2(context);
        }

        // 6. FTB Quests 任务展示
        if ("showcaser:ftbquests".equals(idStr)) {
            long questId = context.getLong("questId");
            return new FormattedShowcase(formatFtbQuest(questId), "");
        }

        // 7. Patchouli 手册 / 条目展示
        if ("showcaser:patchouli".equals(idStr)) {
            return new FormattedShowcase(formatPatchouli(context), "");
        }

        // 8. 任意其他自定义 Handler 兜底
        if (context.hasItemStack()) {
            return formatItemStackResult("", context.getItemStack());
        }
        if (context.hasIdentifier()) {
            return new FormattedShowcase("[" + prettyId(context.getIdentifier()) + "]", "");
        }
        return new FormattedShowcase(idStr.isEmpty() ? "[展示内容]" : "[" + idStr + "]", "");
    }

    private static FormattedShowcase formatItemStackResult(String prefix, ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return new FormattedShowcase(prefix + "[空物品]", "");
        }
        String displayName = stripFormatting(stack.getHoverName().getString());
        if (displayName.isEmpty()) {
            ResourceLocation key = ForgeRegistries.ITEMS.getKey(stack.getItem());
            displayName = key == null ? "物品" : prettyId(key);
        }
        StringBuilder sb = new StringBuilder(prefix);
        sb.append('[').append(displayName);
        if (stack.getCount() > 1) {
            sb.append(" x").append(stack.getCount());
        }
        String enchantSuffix = buildEnchantSuffix(stack);
        if (!enchantSuffix.isEmpty()) {
            sb.append(enchantSuffix);
        }
        sb.append(']');
        return new FormattedShowcase(sb.toString(), enchantSuffix);
    }

    private static String buildEnchantSuffix(ItemStack stack) {
        Map<Enchantment, Integer> enchants = EnchantmentHelper.getEnchantments(stack);
        if (enchants.isEmpty()) {
            return "";
        }
        List<String> enchantNames = new ArrayList<>(enchants.size());
        for (Map.Entry<Enchantment, Integer> entry : enchants.entrySet()) {
            Enchantment ench = entry.getKey();
            Integer level = entry.getValue();
            if (ench != null && level != null) {
                String formatted = stripFormatting(ench.getFullname(level).getString());
                if (!formatted.isEmpty()) {
                    enchantNames.add(formatted);
                }
            }
        }
        return enchantNames.isEmpty() ? "" : " (" + String.join(", ", enchantNames) + ")";
    }

    private static FormattedShowcase formatJei(ShareContext context) {
        String type = context.getString("type");
        CompoundTag entry = context.getCompound("entry");
        if ("minecraft:fluid".equals(type)) {
            String fluidId = firstNonEmpty(entry.getString("FluidName"), entry.getString("id"));
            return new FormattedShowcase("流体 [" + resolveFluidName(fluidId) + "]", "");
        }
        ItemStack stack = ItemStack.of(entry);
        if (!stack.isEmpty()) {
            return formatItemStackResult("配方 ", stack);
        }
        String itemId = entry.getString("id");
        if (!itemId.isEmpty()) {
            return new FormattedShowcase("配方 [" + resolveItemName(itemId) + "]", "");
        }
        return new FormattedShowcase("配方 [JEI]", "");
    }

    private static FormattedShowcase formatEmi(ShareContext context) {
        // ShareContextImpl 将 JsonElement 通过 NbtOps 存在 "json" 键里（StringTag 或 CompoundTag）
        String rawString = context.getString("json");
        if (!rawString.isEmpty()) {
            return formatEmiToken(rawString);
        }
        CompoundTag jsonCompound = context.getCompound("json");
        if (!jsonCompound.isEmpty()) {
            String type = jsonCompound.getString("type");
            String id = jsonCompound.getString("id");
            if (!id.isEmpty()) {
                if ("fluid".equalsIgnoreCase(type) || "emi:fluid".equalsIgnoreCase(type)) {
                    return new FormattedShowcase("流体 [" + resolveFluidName(id) + "]", "");
                }
                String nbtRaw = jsonCompound.getString("nbt");
                ItemStack withNbt = tryBuildItemStack(id, nbtRaw);
                if (withNbt != null && !withNbt.isEmpty()) {
                    return formatItemStackResult("配方 ", withNbt);
                }
                return new FormattedShowcase("配方 [" + resolveItemName(id) + "]", "");
            }
        }
        if (context.hasIdentifier()) {
            return new FormattedShowcase("配方 [" + prettyId(context.getIdentifier()) + "]", "");
        }
        return new FormattedShowcase("配方 [EMI]", "");
    }

    private static FormattedShowcase formatEmiToken(String token) {
        String trimmed = token.trim();
        if (trimmed.startsWith("item:")) {
            String rest = trimmed.substring("item:".length());
            int brace = rest.indexOf('{');
            String id = brace > 0 ? rest.substring(0, brace) : rest;
            String snbt = brace > 0 ? rest.substring(brace) : "";
            ItemStack withNbt = tryBuildItemStack(id, snbt);
            if (withNbt != null && !withNbt.isEmpty()) {
                return formatItemStackResult("配方 ", withNbt);
            }
            return new FormattedShowcase("配方 [" + resolveItemName(id) + "]", "");
        }
        if (trimmed.startsWith("fluid:")) {
            String id = trimmed.substring("fluid:".length());
            int brace = id.indexOf('{');
            if (brace > 0) {
                id = id.substring(0, brace);
            }
            return new FormattedShowcase("流体 [" + resolveFluidName(id) + "]", "");
        }
        return new FormattedShowcase("配方 [" + trimmed + "]", "");
    }

    private static FormattedShowcase formatRei(ShareContext context) {
        CompoundTag entry = context.getCompound("entry");
        String type = entry.getString("type");
        if ("minecraft:fluid".equals(type)) {
            String fluidId = firstNonEmpty(entry.getString("FluidName"), entry.getString("id"), entry.getString("fluid"));
            return new FormattedShowcase("流体 [" + resolveFluidName(fluidId) + "]", "");
        }
        ItemStack stack = ItemStack.of(entry);
        if (!stack.isEmpty()) {
            return formatItemStackResult("配方 ", stack);
        }
        String itemId = entry.getString("id");
        if (!itemId.isEmpty()) {
            return new FormattedShowcase("配方 [" + resolveItemName(itemId) + "]", "");
        }
        return new FormattedShowcase("配方 [REI]", "");
    }

    private static FormattedShowcase formatAe2(ShareContext context) {
        CompoundTag key = context.getCompound("key");
        long amount = context.hasAmount() ? context.getAmount() : 0L;
        String id = key.getString("id");
        String channel = key.getString("#c");
        if (id.isEmpty()) {
            return new FormattedShowcase("AE2库存 [未知物品]", "");
        }
        boolean isFluid = channel.endsWith(":f") || channel.contains("fluid");
        if (isFluid) {
            String name = resolveFluidName(id);
            return new FormattedShowcase(
                amount > 0
                    ? "AE2库存 [" + name + " " + formatFluidAmount(amount) + "]"
                    : "AE2库存 [" + name + "]",
                ""
            );
        }
        if (key.contains("tag", Tag.TAG_COMPOUND)) {
            ResourceLocation loc = ResourceLocation.tryParse(id);
            Item item = loc == null ? null : ForgeRegistries.ITEMS.getValue(loc);
            if (item != null && item != Items.AIR) {
                ItemStack stack = new ItemStack(item);
                stack.setTag(key.getCompound("tag").copy());
                String displayName = stripFormatting(stack.getHoverName().getString());
                String enchants = buildEnchantSuffix(stack);
                String text = "AE2库存 [" + displayName
                    + (amount > 0 ? " x" + amount : "")
                    + enchants + "]";
                return new FormattedShowcase(text, enchants);
            }
        }
        String name = resolveItemName(id);
        return new FormattedShowcase(
            amount > 0 ? "AE2库存 [" + name + " x" + amount + "]" : "AE2库存 [" + name + "]",
            ""
        );
    }

    /**
     * 仅使用服务端安全的 {@code ServerQuestFile.INSTANCE.getQuest(questId).getRawTitle()}，
     * 绝不调用依赖客户端 {@code I18n}/{@code Font} 的 {@code getTitle()}。
     */
    private static String formatFtbQuest(long questId) {
        String rawTitle = tryResolveFtbRawTitle(questId);
        if (!rawTitle.isEmpty()) {
            return "任务 [" + rawTitle + "]";
        }
        return "任务 [#" + String.format("%016X", questId) + "]";
    }

    private static String tryResolveFtbRawTitle(long questId) {
        try {
            if (!ftbServerChecked) {
                synchronized (ShowcaserBridge.class) {
                    if (!ftbServerChecked) {
                        try {
                            Class<?> serverFileClass = Class.forName("dev.ftb.mods.ftbquests.quest.ServerQuestFile");
                            ftbServerInstanceField = serverFileClass.getField("INSTANCE");
                            ftbServerGetQuestMethod = serverFileClass.getMethod("getQuest", long.class);
                            Class<?> baseClass = Class.forName("dev.ftb.mods.ftbquests.quest.QuestObjectBase");
                            ftbServerGetRawTitleMethod = baseClass.getMethod("getRawTitle");
                        } catch (Throwable ignored) {
                            ftbServerInstanceField = null;
                        } finally {
                            ftbServerChecked = true;
                        }
                    }
                }
            }
            if (ftbServerInstanceField == null || ftbServerGetQuestMethod == null || ftbServerGetRawTitleMethod == null) {
                return "";
            }
            Object serverFile = ftbServerInstanceField.get(null);
            if (serverFile == null) {
                return "";
            }
            Object quest = ftbServerGetQuestMethod.invoke(serverFile, questId);
            if (quest == null) {
                return "";
            }
            Object raw = ftbServerGetRawTitleMethod.invoke(quest);
            if (!(raw instanceof String text)) {
                return "";
            }
            String trimmed = text.trim();
            // 忽略 FTB 翻译键占位（"{...}"）或 JSON 文本组件（留给客户端翻译结果覆盖）
            if (trimmed.isEmpty() || (trimmed.startsWith("{") && trimmed.endsWith("}"))) {
                return "";
            }
            return stripFormatting(trimmed.replaceAll("&[0-9a-fk-orA-FK-OR]", ""));
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static ItemStack tryBuildItemStack(String rawId, String snbt) {
        if (snbt == null || snbt.isBlank()) {
            return null;
        }
        ResourceLocation loc = ResourceLocation.tryParse(rawId);
        if (loc == null) {
            return null;
        }
        Item item = ForgeRegistries.ITEMS.getValue(loc);
        if (item == null || item == Items.AIR) {
            return null;
        }
        try {
            CompoundTag parsed = TagParser.parseTag(snbt);
            ItemStack stack = new ItemStack(item);
            stack.setTag(parsed);
            return stack;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String formatFluidAmount(long mb) {
        if (mb >= 1000L && mb % 1000L == 0L) {
            return (mb / 1000L) + " B";
        }
        return mb + " mB";
    }

    private static String formatPatchouli(ShareContext context) {
        ResourceLocation book = context.hasIdentifier("book") ? context.getIdentifier("book") : null;
        ResourceLocation entry = context.hasIdentifier("entry") ? context.getIdentifier("entry") : null;
        if (book != null && entry != null) {
            return "手册 [" + prettyId(book) + " / " + prettyId(entry) + "]";
        }
        if (book != null) {
            return "手册 [" + prettyId(book) + "]";
        }
        if (entry != null) {
            return "手册 [" + prettyId(entry) + "]";
        }
        return "手册 [Patchouli]";
    }

    private static String resolveItemName(String rawId) {
        ResourceLocation loc = ResourceLocation.tryParse(rawId);
        if (loc != null) {
            Item item = ForgeRegistries.ITEMS.getValue(loc);
            if (item != null && item != Items.AIR) {
                String name = stripFormatting(item.getDescription().getString());
                if (!name.isEmpty()) {
                    return name;
                }
            }
            return prettyId(loc);
        }
        return rawId == null || rawId.isBlank() ? "未知物品" : rawId;
    }

    private static String resolveFluidName(String rawId) {
        ResourceLocation loc = ResourceLocation.tryParse(rawId);
        if (loc != null) {
            Fluid fluid = ForgeRegistries.FLUIDS.getValue(loc);
            if (fluid != null && fluid != Fluids.EMPTY) {
                String name = stripFormatting(fluid.getFluidType().getDescription().getString());
                if (!name.isEmpty()) {
                    return name;
                }
            }
            return prettyId(loc);
        }
        return rawId == null || rawId.isBlank() ? "未知流体" : rawId;
    }

    private static String prettyId(ResourceLocation loc) {
        return loc == null ? "" : loc.toString();
    }

    private static String firstNonEmpty(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v.trim();
            }
        }
        return "";
    }

    private static String stripFormatting(String raw) {
        if (raw == null) {
            return "";
        }
        return raw.replaceAll("§.", "").replace("§", "").trim();
    }
}
