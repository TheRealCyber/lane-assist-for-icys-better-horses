package icey.laneassist;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Saved nudges view, opened from the settings screen's Junctions tab:
 * the 3 nearest nudges (by coordinates, when a survival world is loaded) on
 * top, then every nudge below. Junction nudges show their learned decision
 * ("Go left at 751, 213"); Edit cycles the decision through the stored arm
 * headings for that entry (junctions) or toggles use (bridges). Everything
 * edits the settings draft - nothing is saved until Done there.
 */
public final class JunctionListScreen extends Screen {

    private static final String PREFIX = "config.lane-assist-for-icys-better-horses.junctions.";
    private static final int WHITE = 0xFFFFFFFF;
    private static final int GREY = 0xFFA0A0A0;
    private static final int GREEN = 0xFF8CE28C;
    private static final int ROW_HEIGHT = 24;
    private static final int NEAREST_COUNT = 3;

    private final Screen parent;
    private final LaneAssistConfig.Data draft;

    private int scrollOffset;
    private int visibleCount;
    private Component statusMessage;

    private int contentLeft;
    private int contentRight;
    private int contentWidth;
    private int rowsTop;
    private int footerY;

    private final List<LaneAssistConfig.Nudge> rowNudges = new ArrayList<>();
    private final List<Integer> rowYs = new ArrayList<>();
    private final List<Boolean> rowNearest = new ArrayList<>();

    public JunctionListScreen(Screen parent, LaneAssistConfig.Data draft) {
        super(Component.translatable(PREFIX + "title"));
        this.parent = parent;
        this.draft = draft;
        if (draft.nudges == null) {
            draft.nudges = new ArrayList<>();
        }
    }

    private List<LaneAssistConfig.Nudge> allNudges() {
        return draft.nudges == null ? List.of() : draft.nudges;
    }

    /** Display order: nearest (up to 3, same dimension) first, then the rest in config order. */
    private List<LaneAssistConfig.Nudge> orderedNudges() {
        List<LaneAssistConfig.Nudge> all = allNudges();
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null || all.isEmpty()) {
            return all;
        }
        String dimension = mc.level.dimension().identifier().toString();
        double px = mc.player.getX();
        double pz = mc.player.getZ();
        List<LaneAssistConfig.Nudge> sameDimension = new ArrayList<>();
        for (LaneAssistConfig.Nudge nudge : all) {
            if (nudge != null && dimension.equals(nudge.dimension)) {
                sameDimension.add(nudge);
            }
        }
        sameDimension.sort(Comparator.comparingDouble(n -> {
            double dx = n.x + 0.5D - px;
            double dz = n.z + 0.5D - pz;
            return dx * dx + dz * dz;
        }));
        List<LaneAssistConfig.Nudge> ordered = new ArrayList<>();
        for (int i = 0; i < Math.min(NEAREST_COUNT, sameDimension.size()); i++) {
            ordered.add(sameDimension.get(i));
        }
        for (LaneAssistConfig.Nudge nudge : all) {
            if (!ordered.contains(nudge)) {
                ordered.add(nudge);
            }
        }
        return ordered;
    }

    @Override
    protected void init() {
        rowNudges.clear();
        rowYs.clear();
        rowNearest.clear();
        contentWidth = Math.min(460, Math.max(160, width - 24));
        contentLeft = (width - contentWidth) / 2;
        contentRight = contentLeft + contentWidth;
        rowsTop = 64;
        footerY = height - 26;

        List<LaneAssistConfig.Nudge> ordered = orderedNudges();
        int available = Math.max(ROW_HEIGHT, footerY - 16 - rowsTop);
        visibleCount = Math.max(1, available / ROW_HEIGHT);
        scrollOffset = Math.clamp(scrollOffset, 0, Math.max(0, ordered.size() - visibleCount));

        int end = Math.min(ordered.size(), scrollOffset + visibleCount);
        int y = rowsTop;
        for (int i = scrollOffset; i < end; i++) {
            LaneAssistConfig.Nudge nudge = ordered.get(i);
            rowNudges.add(nudge);
            rowYs.add(y);
            rowNearest.add(i < NEAREST_COUNT && isNear(i, ordered));
            Button edit = Button.builder(Component.translatable(PREFIX + "btn_edit"), button -> minecraft.execute(() -> cycleDecision(nudge)))
                    .bounds(contentRight - 176, y + 2, 88, 20).build();
            addRenderableWidget(edit);
            Button remove = Button.builder(CommonComponents.GUI_REMOVE, button -> minecraft.execute(() -> {
                if (draft.nudges != null) {
                    draft.nudges.remove(nudge);
                }
                statusMessage = Component.translatable(PREFIX + "removed");
                rebuildWidgets();
            })).bounds(contentRight - 82, y + 2, 80, 20).build();
            addRenderableWidget(remove);
            y += ROW_HEIGHT;
        }

        addRenderableWidget(Button.builder(Component.translatable(PREFIX + "btn_clear_all"), button -> minecraft.execute(() -> {
            draft.nudges = new ArrayList<>();
            statusMessage = Component.translatable(PREFIX + "cleared_all");
            scrollOffset = 0;
            rebuildWidgets();
        })).bounds(contentLeft, footerY, 150, 20).build());
        addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, button -> onClose())
                .bounds(contentRight - 100, footerY, 100, 20).build());
    }

    private boolean isNear(int index, List<LaneAssistConfig.Nudge> ordered) {
        Minecraft mc = Minecraft.getInstance();
        return mc.player != null && mc.level != null && index < ordered.size()
                && mc.level.dimension().identifier().toString().equals(ordered.get(index).dimension);
    }

    private void cycleDecision(LaneAssistConfig.Nudge nudge) {
        if (LaneAssistConfig.NUDGE_BRIDGE.equals(nudge.kind)) {
            nudge.enabled = !nudge.enabled;
            statusMessage = Component.translatable(nudge.enabled ? PREFIX + "bridge_enabled" : PREFIX + "bridge_disabled");
            rebuildWidgets();
            return;
        }
        if (nudge.armYaws == null || nudge.armYaws.isEmpty()) {
            statusMessage = Component.translatable(PREFIX + "no_arms");
            return;
        }
        // Cycle: straight -> arm 1 -> arm 2 -> ... -> straight, per entry.
        List<Float> choices = new ArrayList<>();
        choices.add(null);
        choices.addAll(nudge.armYaws);
        int index = 0;
        if (nudge.preferredYaw != null) {
            for (int i = 1; i < choices.size(); i++) {
                if (Math.abs(LaneAssistConfig.wrapDeg(choices.get(i) - nudge.preferredYaw)) <= 1.0) {
                    index = i;
                    break;
                }
            }
        }
        nudge.preferredYaw = choices.get((index + 1) % choices.size());
        statusMessage = Component.translatable(nudge.preferredYaw == null ? PREFIX + "now_straight" : PREFIX + "now_yaw",
                formatYaw(nudge.preferredYaw));
        rebuildWidgets();
    }

    private static String formatYaw(Float yaw) {
        return yaw == null ? "0" : String.format(Locale.ROOT, "%.0f", yaw.doubleValue());
    }

    private Component rowLabel(LaneAssistConfig.Nudge nudge, boolean nearest) {
        String prefix = nearest ? PREFIX + "near." : PREFIX;
        if (LaneAssistConfig.NUDGE_BRIDGE.equals(nudge.kind)) {
            int[] ends = LaneAssistConfig.bridgeEnds(nudge.points);
            String from = ends == null ? nudge.x + ", " + nudge.z : ends[0] + ", " + ends[1];
            String to = ends == null ? "" : ends[2] + ", " + ends[3];
            Component state = Component.translatable(prefix + (nudge.enabled ? "bridge_on" : "bridge_off"));
            return Component.translatable(prefix + "bridge_label", from, to).append(" — ").append(state);
        }
        String decision;
        if (nudge.preferredYaw == null) {
            decision = "straight";
        } else if (nudge.entryYaw != null) {
            double turn = LaneAssistConfig.wrapDeg(nudge.preferredYaw - nudge.entryYaw);
            double abs = Math.abs(turn);
            decision = abs <= 45.0 ? "straight" : abs >= 135.0 ? "back" : (turn > 0 ? "right" : "left");
        } else {
            decision = "yaw " + formatYaw(nudge.preferredYaw) + "°";
        }
        return Component.translatable(prefix + "junction_label", decision, nudge.x + ", " + nudge.z);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        int max = Math.max(0, allNudges().size() - visibleCount);
        if (max > 0 && scrollY != 0.0D) {
            int next = Math.clamp(scrollOffset + (scrollY > 0.0D ? -1 : 1), 0, max);
            if (next != scrollOffset) {
                scrollOffset = next;
                rebuildWidgets();
                return true;
            }
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor extractor, int mouseX, int mouseY, float partialTick) {
        super.extractRenderState(extractor, mouseX, mouseY, partialTick);
        extractor.centeredText(font, title, width / 2, 7, WHITE);
        extractor.centeredText(font, Component.translatable(PREFIX + "desc"), width / 2, 18, GREY);

        List<LaneAssistConfig.Nudge> all = allNudges();
        if (all.isEmpty()) {
            extractor.centeredText(font, Component.translatable(PREFIX + "empty"), width / 2, rowsTop + 8, GREY);
        } else {
            int maxTextWidth = Math.max(40, contentRight - 186 - contentLeft);
            for (int i = 0; i < rowNudges.size(); i++) {
                String plain = rowLabel(rowNudges.get(i), rowNearest.get(i)).getString();
                String shown = font.plainSubstrByWidth(plain, maxTextWidth);
                extractor.text(font, Component.literal(shown), contentLeft, rowYs.get(i) + 8,
                        rowNearest.get(i) ? GREEN : WHITE);
            }
            if (all.size() > visibleCount) {
                extractor.text(font, Component.literal((scrollOffset + 1) + "-" + Math.min(all.size(), scrollOffset + visibleCount) + " / " + all.size()),
                        contentLeft, footerY - 14, GREY);
            }
        }
        if (statusMessage != null) {
            extractor.text(font, statusMessage, contentLeft, footerY - 14, GREEN);
        }
    }

    /** Esc and Done both return to the settings screen (the draft is kept; Done there saves). */
    @Override
    public void onClose() {
        minecraft.gui.setScreen(parent);
    }
}
