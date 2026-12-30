package icey.laneassist;

import icy.betterhorses.net.BhGears;
import icy.betterhorses.net.BhHorseKind;
import icy.betterhorses.net.IHorseData;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElement;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.animal.equine.AbstractHorse;

/**
 * Small state badge next to the hotbar while riding a Better Horses horse:
 * Armed, Active (steering), Manual, Gallop and speed Capped. Drawn as a HUD
 * element after the hotbar.
 */
public final class LaneAssistHud {

    private static final Identifier ID = Identifier.fromNamespaceAndPath(
            LaneAssistForIcys.MOD_ID, "lane_badge");

    private static final int GREEN = 0xFF8CE28C;
    private static final int WHITE = 0xFFE8E8E8;
    private static final int GOLD = 0xFFFFD866;
    private static final int GREY = 0xFFC8C8C8;
    private static final int BACKGROUND = 0xB0101010;
    private static final int BORDER = 0xE0202020;

    private LaneAssistHud() {}

    public static void register() {
        // Both extractRenderState overloads (no @Override): HudElement changed
        // from (extractor, delta) on MC 26.3 to (extractor) on 26.4, and a
        // class defining both compiles - and works - on either version. The
        // version that is not the interface method is simply never called.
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
        if (!cfg.showHudBadge) {
            return;
        }
        Entity vehicle = mc.player.getControlledVehicle();
        if (!(vehicle instanceof AbstractHorse horse) || !BhHorseKind.managed(horse)
                || horse.getControllingPassenger() != mc.player) {
            return;
        }
        LaneAssistController controller = LaneAssistController.INSTANCE;
        boolean armed = controller.isArmed();
        boolean steering = controller.isSteering();
        boolean manual = controller.isManualMode() || controller.isRiderControl();
        boolean keysDown = mc.gui.screen() == null && (mc.options.keyUp.isDown()
                || mc.options.keyDown.isDown() || mc.options.keyLeft.isDown()
                || mc.options.keyRight.isDown());
        int gaitGear = IHorseData.of(horse).bh_getGaitGear();
        int capGear = GaitPolicy.manualSpeedCapGear(cfg.capManualSpeedToGear,
                gaitGear, BhGears.TOP_GEAR);
        // At the top gear nothing is capped - the horse is simply at full speed.
        boolean topSelected = gaitGear >= BhGears.TOP_GEAR;
        boolean capActive = capGear > 0 && capGear < BhGears.TOP_GEAR && keysDown;
        if (!armed && !manual && !capActive && !(topSelected && keysDown)) {
            return;
        }

        java.util.List<Component> lines = new java.util.ArrayList<>();
        java.util.List<Integer> colors = new java.util.ArrayList<>();
        if (manual) {
            addLine(lines, colors, Component.translatable("hud.lane-assist-for-icys-better-horses.manual"), GOLD);
            if (capActive) {
                addLine(lines, colors, cappedGear(capGear), GOLD);
            } else if (topSelected && keysDown) {
                addLine(lines, colors, Component.translatable("hud.lane-assist-for-icys-better-horses.gallop"), GREEN);
            } else {
                addLine(lines, colors, Component.translatable("hud.lane-assist-for-icys-better-horses.off"), GREY);
            }
        } else if (steering) {
            addLine(lines, colors, Component.translatable("hud.lane-assist-for-icys-better-horses.active"), GREEN);
            if (topSelected) {
                addLine(lines, colors, Component.translatable("hud.lane-assist-for-icys-better-horses.gallop"), GREEN);
            } else {
                // Current gait gear while steering (e.g. Active / Trot).
                addLine(lines, colors, gearName(gaitGear), WHITE);
                if (!cfg.dangerousMode) {
                    addLine(lines, colors,
                            Component.translatable("hud.lane-assist-for-icys-better-horses.gallop_blocked"), GOLD);
                }
            }
        } else if (armed) {
            addLine(lines, colors, Component.translatable("hud.lane-assist-for-icys-better-horses.armed"), WHITE);
            if (topSelected) {
                addLine(lines, colors, Component.translatable("hud.lane-assist-for-icys-better-horses.gallop"), GREEN);
            } else if (!cfg.dangerousMode) {
                addLine(lines, colors,
                        Component.translatable("hud.lane-assist-for-icys-better-horses.gallop_blocked"), GOLD);
            }
        } else if (capActive) {
            // Lane assist is off, but manual W/A/S/D speed is being capped to
            // the last selected gear.
            addLine(lines, colors, cappedGear(capGear), GOLD);
        } else {
            addLine(lines, colors, Component.translatable("hud.lane-assist-for-icys-better-horses.gallop"), GREEN);
        }

        Font font = mc.font;
        int boxWidth = 0;
        for (Component line : lines) {
            boxWidth = Math.max(boxWidth, font.width(line));
        }
        boxWidth += 10;
        int lineHeight = 10;
        int boxHeight = lines.size() * lineHeight + 4;

        int guiWidth = extractor.guiWidth();
        int hotbarLeft = guiWidth / 2 - 91;
        int hotbarRight = guiWidth / 2 + 91;
        int hotbarTop = extractor.guiHeight() - 22;
        // Prefer the free space to the right of the hotbar; the offhand slot
        // lives on the left. Fall back to the left, then above the hotbar.
        int x = hotbarRight + 6;
        int y = hotbarTop + 22 - boxHeight;
        if (x + boxWidth > guiWidth - 2) {
            x = hotbarLeft - 6 - boxWidth;
            if (x < 2) {
                x = Math.max(2, (guiWidth - boxWidth) / 2);
                y = Math.max(2, hotbarTop - boxHeight - 4);
            }
        }

        extractor.fill(x - 1, y - 1, x + boxWidth + 1, y + boxHeight + 1, BORDER);
        extractor.fill(x, y, x + boxWidth, y + boxHeight, BACKGROUND);
        int accent = colors.contains(GREEN) ? GREEN : GOLD;
        extractor.fill(x, y, x + 2, y + boxHeight, accent);
        for (int i = 0; i < lines.size(); i++) {
            extractor.text(font, lines.get(i), x + 6, y + 2 + i * lineHeight, colors.get(i), true);
        }
    }

    private static void addLine(java.util.List<Component> lines, java.util.List<Integer> colors,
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
