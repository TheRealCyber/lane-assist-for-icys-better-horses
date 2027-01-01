package icey.laneassist;

import icy.betterhorses.net.BhGears;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElement;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.minecraft.client.AttackIndicatorStatus;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.animal.equine.AbstractHorse;
import net.minecraft.world.entity.player.Inventory;

import java.util.ArrayList;
import java.util.List;

/**
 * Small badges flanking the hotbar while riding a horse:
 * <ul>
 *   <li>Right side: lane assist state (Armed, Active, Manual, Freecam, Vanilla, Cart, Gallop, Capped).</li>
 *   <li>Left side: timed Nudge Learnt / Nudge Followed notices (independent toggle & duration).</li>
 * </ul>
 * Both positions adapt dynamically to hotbar slot count, offhand slot, hotbar
 * attack indicator, narrow windows, and optional manual X/Y offsets.
 */
public final class LaneAssistHud {

    private static final Identifier ID = Identifier.fromNamespaceAndPath(
            LaneAssistForIcys.MOD_ID, "lane_badge");

    private static final int GREEN = 0xFF8CE28C;
    private static final int AQUA = 0xFF7AD7F0;
    private static final int WHITE = 0xFFE8E8E8;
    private static final int GOLD = 0xFFFFD866;
    private static final int GREY = 0xFFC8C8C8;
    private static final int BACKGROUND = 0xB0101010;
    private static final int BORDER = 0xE0202020;
    private static final int LINE_HEIGHT = 10;
    private static final int GAP = 6;

    private LaneAssistHud() {}

    public static void register() {
        // Both extractRenderState overloads (no @Override): HudElement changed
        // from (extractor, delta) on MC 26.3 to (extractor) on 26.4, and a
        // class defining both compiles - and works - on either version.
        HudElement element = new HudElement() {
            public void extractRenderState(GuiGraphicsExtractor extractor, DeltaTracker delta) {
                render(extractor);
            }

            public void extractRenderState(GuiGraphicsExtractor extractor) {
                render(extractor);
            }
        };
        HudElementRegistry.attachElementAfter(VanillaHudElements.HOTBAR, ID, element);
    }

    private static void render(GuiGraphicsExtractor extractor) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null || mc.options == null) {
            return;
        }
        LaneAssistConfig.Data cfg = LaneAssistConfig.get();
        if (!cfg.showHudBadge && !cfg.showNudgeHud) {
            return;
        }
        Entity vehicle = mc.player.getControlledVehicle();
        if (!(vehicle instanceof AbstractHorse horse)
                || horse.getControllingPassenger() != mc.player) {
            return;
        }

        LaneAssistController controller = LaneAssistController.INSTANCE;
        boolean armed = controller.isArmed();
        boolean steering = controller.isSteering();
        boolean manual = controller.isManualMode() || controller.isRiderControl();
        boolean freecam = controller.isFreecamDriving();
        boolean vanilla = controller.isVanillaMode();
        CartPolicy.CartKind cart = controller.activeCartKind();
        boolean keysDown = mc.gui.screen() == null
                && LaneAssistController.manualInputDown(mc);
        int gaitGear = vanilla ? 0 : controller.selectedGear(horse);
        int capGear = vanilla ? 0 : GaitPolicy.manualSpeedCapGear(cfg.capManualSpeedToGear,
                gaitGear, BhGears.TOP_GEAR);
        boolean topSelected = !vanilla && gaitGear >= BhGears.TOP_GEAR;
        boolean capActive = !vanilla && capGear > 0 && capGear < BhGears.TOP_GEAR && keysDown;
        boolean showStatus = cfg.showHudBadge && (armed || manual || capActive || (topSelected && keysDown));

        LaneAssistController.NudgeNotice notice = cfg.showNudgeHud ? controller.activeNudgeNotice() : null;
        if (!showStatus && notice == null) {
            return;
        }

        int guiWidth = extractor.guiWidth();
        int guiHeight = extractor.guiHeight();
        int halfHotbar = HudLayoutPolicy.hotbarHalfWidth(Inventory.getSelectionSize());
        boolean hasOffhand = !mc.player.getOffhandItem().isEmpty();
        boolean hotbarAttack = mc.options.attackIndicator().get() == AttackIndicatorStatus.HOTBAR;
        HumanoidArm mainArm = mc.player.getMainArm();
        int leftReserve = 0;
        int rightReserve = 0;
        if (hasOffhand) {
            if (mainArm == HumanoidArm.RIGHT) {
                leftReserve = Math.max(leftReserve, HudLayoutPolicy.OFFHAND_RESERVE);
            } else {
                rightReserve = Math.max(rightReserve, HudLayoutPolicy.OFFHAND_RESERVE);
            }
        }
        if (hotbarAttack) {
            if (mainArm == HumanoidArm.RIGHT) {
                rightReserve = Math.max(rightReserve, HudLayoutPolicy.ATTACK_INDICATOR_RESERVE);
            } else {
                leftReserve = Math.max(leftReserve, HudLayoutPolicy.ATTACK_INDICATOR_RESERVE);
            }
        }

        int offsetX = cfg.hudOffsetX;
        int offsetY = cfg.hudOffsetY;
        Font font = mc.font;
        HudLayoutPolicy.Box rightBoxPos = null;
        int rightW = 0;
        int rightH = 0;

        if (showStatus) {
            List<Component> lines = new ArrayList<>();
            List<Integer> colors = new ArrayList<>();
            String modeSuffix = modeSuffix(vanilla, freecam, cart);
            if (manual) {
                Component header = Component.literal(Component.translatable(
                        "hud.lane-assist-for-icys-better-horses.manual").getString() + modeSuffix);
                addLine(lines, colors, header, GOLD);
                if (vanilla) {
                    addLine(lines, colors, Component.translatable("hud.lane-assist-for-icys-better-horses.off"), GREY);
                } else if (capActive) {
                    addLine(lines, colors, cappedGear(capGear), GOLD);
                } else if (topSelected && keysDown) {
                    addLine(lines, colors, Component.translatable("hud.lane-assist-for-icys-better-horses.gallop"), GREEN);
                } else {
                    addLine(lines, colors, Component.translatable("hud.lane-assist-for-icys-better-horses.off"), GREY);
                }
            } else if (steering) {
                Component header = Component.literal(Component.translatable(
                        "hud.lane-assist-for-icys-better-horses.active").getString() + modeSuffix);
                addLine(lines, colors, header, GREEN);
                if (vanilla) {
                    addLine(lines, colors, Component.translatable("hud.lane-assist-for-icys-better-horses.vanilla_auto"), WHITE);
                } else if (topSelected) {
                    addLine(lines, colors, Component.translatable("hud.lane-assist-for-icys-better-horses.gallop"), GREEN);
                } else {
                    addLine(lines, colors, gearName(gaitGear), WHITE);
                }
            } else if (armed) {
                Component header = Component.literal(Component.translatable(
                        "hud.lane-assist-for-icys-better-horses.armed").getString() + modeSuffix);
                addLine(lines, colors, header, WHITE);
                if (topSelected) {
                    addLine(lines, colors, Component.translatable("hud.lane-assist-for-icys-better-horses.gallop"), GREEN);
                }
            } else if (capActive) {
                addLine(lines, colors, cappedGear(capGear), GOLD);
            } else {
                addLine(lines, colors, Component.translatable("hud.lane-assist-for-icys-better-horses.gallop"), GREEN);
            }

            rightW = measureWidth(font, lines);
            rightH = measureHeight(lines);
            HudLayoutPolicy.Box base = HudLayoutPolicy.placeRightBadge(guiWidth, guiHeight, halfHotbar,
                    rightReserve, rightW, rightH, GAP);
            rightBoxPos = clampBox(base.x() + offsetX, base.y() - offsetY, rightW, rightH, guiWidth, guiHeight);
            int accent = colors.contains(GREEN) ? GREEN : GOLD;
            drawBadge(extractor, font, rightBoxPos.x(), rightBoxPos.y(), rightW, rightH, lines, colors, accent);
        }

        if (notice != null) {
            List<Component> lines = new ArrayList<>();
            List<Integer> colors = new ArrayList<>();
            int accent = notice.learnt() ? GREEN : AQUA;
            Component header = Component.translatable(notice.learnt()
                    ? "hud.lane-assist-for-icys-better-horses.nudge_learnt"
                    : "hud.lane-assist-for-icys-better-horses.nudge_followed");
            Component detail = Component.translatable(notice.detailKey(), notice.detailArgs());
            addLine(lines, colors, header, accent);
            addLine(lines, colors, detail, WHITE);

            int leftW = measureWidth(font, lines);
            int leftH = measureHeight(lines);
            HudLayoutPolicy.Box base = HudLayoutPolicy.placeLeftBadge(guiWidth, guiHeight, halfHotbar,
                    leftReserve, leftW, leftH, GAP);
            HudLayoutPolicy.Box leftBoxPos = clampBox(base.x() + offsetX, base.y() - offsetY,
                    leftW, leftH, guiWidth, guiHeight);
            if (rightBoxPos != null) {
                leftBoxPos = HudLayoutPolicy.avoidOverlap(leftBoxPos, leftW, leftH,
                        rightBoxPos, rightW, rightH, GAP);
            }
            drawBadge(extractor, font, leftBoxPos.x(), leftBoxPos.y(), leftW, leftH, lines, colors, accent);
        }
    }

    private static HudLayoutPolicy.Box clampBox(int x, int y, int w, int h, int guiW, int guiH) {
        int cx = Math.clamp(x, 2, Math.max(2, guiW - w - 2));
        int cy = Math.clamp(y, 2, Math.max(2, guiH - h - 2));
        return new HudLayoutPolicy.Box(cx, cy);
    }

    private static String modeSuffix(boolean vanilla, boolean freecam, CartPolicy.CartKind cart) {
        StringBuilder sb = new StringBuilder();
        if (vanilla) {
            sb.append(" · Vanilla");
        } else if (cart != CartPolicy.CartKind.NONE) {
            sb.append(" · ").append(CartPolicy.hudLabel(cart));
        }
        if (freecam) {
            sb.append(" · Freecam");
        }
        return sb.toString();
    }

    private static int measureWidth(Font font, List<Component> lines) {
        int width = 0;
        for (Component line : lines) {
            width = Math.max(width, font.width(line));
        }
        return width + 10;
    }

    private static int measureHeight(List<Component> lines) {
        return lines.size() * LINE_HEIGHT + 4;
    }

    private static void drawBadge(GuiGraphicsExtractor extractor, Font font, int x, int y,
                                  int boxWidth, int boxHeight, List<Component> lines,
                                  List<Integer> colors, int accent) {
        extractor.fill(x - 1, y - 1, x + boxWidth + 1, y + boxHeight + 1, BORDER);
        extractor.fill(x, y, x + boxWidth, y + boxHeight, BACKGROUND);
        extractor.fill(x, y, x + 2, y + boxHeight, accent);
        for (int i = 0; i < lines.size(); i++) {
            extractor.text(font, lines.get(i), x + 6, y + 2 + i * LINE_HEIGHT, colors.get(i), true);
        }
    }

    private static void addLine(List<Component> lines, List<Integer> colors,
                                Component text, int color) {
        lines.add(text);
        colors.add(color);
    }

    private static Component gearName(int gear) {
        return Component.translatable("message.icys-better-horses.gait."
                + GaitPolicy.gaitName(gear));
    }

    private static Component cappedGear(int gear) {
        return Component.translatable("hud.lane-assist-for-icys-better-horses.capped_gear", gearName(gear));
    }
}
