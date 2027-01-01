package icey.laneassist;

import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Clean two-column settings screen built purely from vanilla widgets so it
 * works both from Mod Menu and from the in-game Open Settings keybind (O).
 *
 * <p>Every setting sits inside a scrollable card panel with its title and a
 * short description on the left, its control neatly aligned on the right, a
 * gold dot when changed from default, and an inline reset button. Edits happen
 * on a draft copy: Done applies and saves, Cancel/Esc discards.</p>
 */
public final class LaneAssistForIcysConfigScreen extends Screen {

    private static final String PREFIX = "config.lane-assist-for-icys-better-horses.";
    private static final int WHITE = 0xFFFFFFFF;
    private static final int MUTED = 0xFFB0B6C0;
    private static final int DESC = 0xFF8E96A4;
    private static final int ACCENT = 0xFF7AD7F0;
    private static final int GREEN = 0xFF8CE28C;
    private static final int GOLD = 0xFFFFD866;
    private static final int PANEL_BG = 0xB8101318;
    private static final int PANEL_BORDER = 0xCC2C333F;
    private static final int ROW_ALT = 0x26FFFFFF;
    private static final int ROW_HOVER = 0x1A7AD7F0;
    private static final int SCROLL_TRACK = 0x40FFFFFF;
    private static final int SCROLL_THUMB = 0xB07AD7F0;
    private static final int ROW_HEIGHT = 34;
    private static final int CONTROL_HEIGHT = 20;
    private static final int RESET_BTN_WIDTH = 22;

    /** Crisp 11x10 counter-clockwise reset arrow (avoids tiny Unicode glyph). */
    private static final String[] RESET_ICON = {
            "   #####   ",
            "  ##   ##  ",
            " ###    ## ",
            "#####    # ",
            " ##      ##",
            "         ##",
            " ##      # ",
            "  ##   ##  ",
            "   #####   ",
    };

    private enum Category {
        OVERVIEW,
        LANE_KEEPING,
        INTERSECTIONS,
        CARTS,
        GEARS,
        FEEDBACK;

        private String key() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    private record RenderedRow(int x, int y, int width, int height, String labelKey,
                               String descKey, Category category, String tooltipKey, boolean modified,
                               int resetX, int resetY) {}

    @FunctionalInterface
    private interface ControlFactory {
        AbstractWidget create(int x, int y, int width, int height);
    }

    private record OptionRow(Category category, String labelKey, String descKey, String tooltipKey,
                             BooleanSupplier isModified, Runnable resetOne, ControlFactory factory) {}

    private record ActionButton(Component label, String tooltipKey, Runnable action) {}

    private final Screen parent;
    private LaneAssistConfig.Data draft;
    private final LaneAssistConfig.Data defaults = new LaneAssistConfig.Data();
    private Category category = Category.OVERVIEW;
    private final List<RenderedRow> renderedRows = new ArrayList<>();

    private String searchText = "";
    private String searchQuery = "";
    private EditBox searchBox;
    private boolean focusSearch;
    private int searchCursor;
    private int scrollOffset;
    private int visibleRowCount;
    private int matchedRowCount;
    private Component statusMessage;
    private int statusX;
    private int statusY;

    private int contentLeft;
    private int contentRight;
    private int contentWidth;
    private int panelTop;
    private int panelBottom;
    private int footerY;
    private int searchWidth;

    public LaneAssistForIcysConfigScreen(Screen parent) {
        super(Component.translatable(PREFIX + "title"));
        this.parent = parent;
        this.draft = LaneAssistConfig.copyOf(LaneAssistConfig.get());
        if (this.draft.straightJunctions == null) {
            this.draft.straightJunctions = new ArrayList<>();
        }
        if (this.draft.nudges == null) {
            this.draft.nudges = new ArrayList<>();
        }
    }

    @Override
    protected void init() {
        renderedRows.clear();
        contentWidth = Math.min(540, Math.max(220, width - 28));
        contentLeft = (width - contentWidth) / 2;
        contentRight = contentLeft + contentWidth;
        int tabsY = 30;
        int searchY = 54;
        panelTop = 74;
        footerY = height - 26;

        List<ActionButton> actions = searchQuery.isEmpty() ? actionsFor(category) : List.of();
        int actionReserve = actions.isEmpty() ? 0 : 24;
        panelBottom = footerY - 6 - actionReserve;

        // Category tabs.
        Category[] categories = Category.values();
        int tabGap = 3;
        int tabWidth = (contentWidth - tabGap * (categories.length - 1)) / categories.length;
        int tabX = contentLeft;
        for (Category option : categories) {
            boolean active = option == category && searchQuery.isEmpty();
            Component text = Component.translatable(PREFIX + "category." + option.key());
            if (active) {
                text = text.copy().withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD);
            }
            Category target = option;
            addRenderableWidget(Button.builder(text, button -> minecraft.execute(() -> {
                if (category != target || !searchQuery.isEmpty()) {
                    category = target;
                    searchText = "";
                    searchQuery = "";
                    scrollOffset = 0;
                    statusMessage = null;
                    focusSearch = false;
                    searchCursor = 0;
                    rebuildWidgets();
                }
            })).bounds(tabX, tabsY, tabWidth, 20).build());
            tabX += tabWidth + tabGap;
        }

        // Compact search bar.
        searchWidth = Math.min(240, Math.max(120, contentWidth - 130));
        EditBox box = new EditBox(font, contentLeft, searchY, searchWidth, 16,
                Component.translatable(PREFIX + "search"));
        this.searchBox = box;
        box.setHint(Component.translatable(PREFIX + "search.hint"));
        box.setMaxLength(60);
        box.setValue(searchText);
        if (focusSearch) {
            box.setCursorPosition(Math.min(searchCursor, searchText.length()));
        }
        box.setResponder(value -> {
            searchText = value;
            searchQuery = value.trim().toLowerCase(Locale.ROOT);
            scrollOffset = 0;
            statusMessage = null;
            if (this.searchBox != null) {
                focusSearch = true;
                searchCursor = this.searchBox.getCursorPosition();
            }
            if (minecraft != null && minecraft.gui.screen() == this) {
                minecraft.execute(() -> {
                    if (minecraft.gui.screen() == this) {
                        rebuildWidgets();
                    }
                });
            }
        });
        addRenderableWidget(box);

        // Two-column scrollable rows inside the inset card.
        List<OptionRow> rows = rowsMatchingSearch();
        matchedRowCount = rows.size();
        int available = Math.max(ROW_HEIGHT, panelBottom - panelTop - 6);
        int maxVisible = Math.max(1, available / ROW_HEIGHT);
        scrollOffset = Math.clamp(scrollOffset, 0, Math.max(0, rows.size() - maxVisible));
        visibleRowCount = Math.min(rows.size(), maxVisible);

        boolean needsScroll = rows.size() > maxVisible;
        int innerLeft = contentLeft + 6;
        int innerRight = contentRight - (needsScroll ? 12 : 6);
        int innerWidth = Math.max(160, innerRight - innerLeft);
        int controlWidth = Math.min(168, Math.max(100, innerWidth / 3));
        int resetSlot = RESET_BTN_WIDTH + 4;
        int controlX = innerRight - resetSlot - controlWidth;
        int resetX = innerRight - RESET_BTN_WIDTH;
        int labelWidth = Math.max(60, controlX - innerLeft - 10);

        int y = panelTop + 3;
        int end = Math.min(rows.size(), scrollOffset + visibleRowCount);
        for (int i = scrollOffset; i < end; i++) {
            OptionRow row = rows.get(i);
            boolean modified = row.isModified().getAsBoolean();
            int controlY = y + (ROW_HEIGHT - CONTROL_HEIGHT) / 2;

            AbstractWidget control = row.factory().create(controlX, controlY, controlWidth, CONTROL_HEIGHT);
            control.setTooltip(Tooltip.create(Component.translatable(row.tooltipKey())));
            addRenderableWidget(control);

            Button resetOne = Button.builder(Component.empty(), b ->
                    minecraft.execute(() -> {
                        row.resetOne().run();
                        statusMessage = null;
                        rebuildWidgets();
                    })).bounds(resetX, controlY, RESET_BTN_WIDTH, CONTROL_HEIGHT).build();
            resetOne.active = modified;
            resetOne.setTooltip(Tooltip.create(Component.translatable(PREFIX + "btn.reset_one.tooltip")));
            addRenderableWidget(resetOne);

            renderedRows.add(new RenderedRow(innerLeft, y, labelWidth, ROW_HEIGHT,
                    row.labelKey(), row.descKey(), row.category(), row.tooltipKey(), modified,
                    resetX, controlY));
            y += ROW_HEIGHT;
        }

        // Category action buttons (Saved nudges, Clear, Road blocks, Copy last scan).
        int actionY = panelBottom + 4;
        statusX = contentLeft;
        statusY = actionY + 6;
        int actionX = contentLeft;
        for (ActionButton action : actions) {
            int btnW = Math.min(190, Math.max(100, (contentWidth - 8) / Math.max(1, actions.size())));
            Button button = Button.builder(action.label(), b -> action.action().run())
                    .bounds(actionX, actionY, btnW, 18).build();
            button.setTooltip(Tooltip.create(Component.translatable(action.tooltipKey())));
            addRenderableWidget(button);
            actionX += btnW + 6;
            statusX = actionX;
        }

        // Footer: Reset Tab | Reset All | Cancel | Done.
        int gap = 5;
        int buttonWidth = (contentWidth - gap * 3) / 4;
        int footerX = contentLeft;
        Button resetTab = Button.builder(Component.translatable(PREFIX + "reset_tab"), button ->
                minecraft.execute(() -> {
                    resetCategoryToDefaults(category);
                    statusMessage = null;
                    scrollOffset = 0;
                    rebuildWidgets();
                })).bounds(footerX, footerY, buttonWidth, 20).build();
        resetTab.setTooltip(Tooltip.create(Component.translatable(PREFIX + "reset_tab.tooltip")));
        addRenderableWidget(resetTab);
        footerX += buttonWidth + gap;

        Button resetAll = Button.builder(Component.translatable(PREFIX + "reset"), button ->
                minecraft.execute(() -> {
                    List<LaneAssistConfig.JunctionMark> savedJunctions = draft.straightJunctions;
                    List<LaneAssistConfig.Nudge> savedNudges = draft.nudges;
                    draft = new LaneAssistConfig.Data();
                    draft.straightJunctions = savedJunctions == null ? new ArrayList<>() : savedJunctions;
                    draft.nudges = savedNudges == null ? new ArrayList<>() : savedNudges;
                    statusMessage = null;
                    scrollOffset = 0;
                    rebuildWidgets();
                })).bounds(footerX, footerY, buttonWidth, 20).build();
        resetAll.setTooltip(Tooltip.create(Component.translatable(PREFIX + "reset.tooltip")));
        addRenderableWidget(resetAll);
        footerX += buttonWidth + gap;

        addRenderableWidget(Button.builder(CommonComponents.GUI_CANCEL, button -> onClose())
                .bounds(footerX, footerY, buttonWidth, 20).build());
        footerX += buttonWidth + gap;

        addRenderableWidget(Button.builder(Component.translatable(PREFIX + "save_and_done"), button -> {
            LaneAssistConfig.apply(draft);
            minecraft.gui.setScreen(parent);
        }).bounds(footerX, footerY, buttonWidth, 20).build());
    }

    @Override
    protected void setInitialFocus() {
        if (focusSearch && searchBox != null) {
            setInitialFocus(searchBox);
            searchBox.setCursorPosition(Math.min(searchCursor, searchBox.getValue().length()));
        } else {
            super.setInitialFocus();
        }
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        boolean handled = super.mouseClicked(event, doubleClick);
        focusSearch = searchBox != null && searchBox.isFocused();
        if (focusSearch) {
            searchCursor = searchBox.getCursorPosition();
        }
        return handled;
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (matchedRowCount > visibleRowCount && scrollY != 0.0D) {
            int max = matchedRowCount - visibleRowCount;
            int delta = scrollY > 0.0D ? -1 : 1;
            int next = Math.clamp(scrollOffset + delta, 0, Math.max(0, max));
            if (next != scrollOffset) {
                scrollOffset = next;
                if (searchBox != null) {
                    focusSearch = searchBox.isFocused();
                    searchCursor = searchBox.getCursorPosition();
                }
                minecraft.execute(() -> {
                    if (minecraft.gui.screen() == this) {
                        rebuildWidgets();
                    }
                });
                return true;
            }
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor extractor, int mouseX, int mouseY, float partialTick) {
        // Draw inset card background BEFORE widgets so controls sit crisply inside it.
        extractor.fill(contentLeft - 1, panelTop - 1, contentRight + 1, panelBottom + 1, PANEL_BORDER);
        extractor.fill(contentLeft, panelTop, contentRight, panelBottom, PANEL_BG);

        for (int i = 0; i < renderedRows.size(); i++) {
            RenderedRow row = renderedRows.get(i);
            int rowLeft = contentLeft + 2;
            int rowRight = contentRight - (matchedRowCount > visibleRowCount ? 10 : 2);
            boolean hovered = mouseX >= rowLeft && mouseX < rowRight
                    && mouseY >= row.y() && mouseY < row.y() + row.height();
            if (hovered) {
                extractor.fill(rowLeft, row.y(), rowRight, row.y() + row.height(), ROW_HOVER);
            } else if (i % 2 == 1) {
                extractor.fill(rowLeft, row.y(), rowRight, row.y() + row.height(), ROW_ALT);
            }
        }

        // Scrollbar thumb when list overflows.
        if (matchedRowCount > visibleRowCount) {
            int trackX = contentRight - 6;
            int trackTop = panelTop + 4;
            int trackBottom = panelBottom - 4;
            int trackH = Math.max(12, trackBottom - trackTop);
            extractor.fill(trackX, trackTop, trackX + 3, trackBottom, SCROLL_TRACK);
            int thumbH = Math.max(14, (trackH * visibleRowCount) / matchedRowCount);
            int maxOffset = Math.max(1, matchedRowCount - visibleRowCount);
            int thumbY = trackTop + ((trackH - thumbH) * scrollOffset) / maxOffset;
            extractor.fill(trackX, thumbY, trackX + 3, thumbY + thumbH, SCROLL_THUMB);
        }

        super.extractRenderState(extractor, mouseX, mouseY, partialTick);

        // Header title & active category description.
        extractor.centeredText(font, title.copy().withStyle(ChatFormatting.BOLD), width / 2, 7, WHITE);
        Component subtitle = searchQuery.isEmpty()
                ? Component.translatable(PREFIX + "category." + category.key() + ".desc")
                : Component.translatable(PREFIX + "search.count",
                        matchedRowCount == 0 ? 0 : scrollOffset + 1,
                        Math.min(matchedRowCount, scrollOffset + visibleRowCount),
                        matchedRowCount);
        extractor.centeredText(font, subtitle, width / 2, 18, MUTED);

        // Right-of-search count pill when browsing with results.
        if (matchedRowCount > visibleRowCount) {
            Component range = Component.translatable(PREFIX + "search.count",
                    scrollOffset + 1,
                    Math.min(matchedRowCount, scrollOffset + visibleRowCount),
                    matchedRowCount);
            int infoX = contentLeft + searchWidth + 8;
            if (infoX + font.width(range) <= contentRight) {
                extractor.text(font, range, infoX, 58, MUTED);
            }
        }

        // Row labels: title + short muted description underneath, plus crisp reset icon.
        for (RenderedRow row : renderedRows) {
            int iconColor;
            if (!row.modified()) {
                iconColor = 0xFF666C78;
            } else if (mouseX >= row.resetX() && mouseX < row.resetX() + RESET_BTN_WIDTH
                    && mouseY >= row.resetY() && mouseY < row.resetY() + CONTROL_HEIGHT) {
                iconColor = GOLD;
            } else {
                iconColor = WHITE;
            }
            drawResetIcon(extractor, row.resetX() + (RESET_BTN_WIDTH - RESET_ICON[0].length()) / 2,
                    row.resetY() + (CONTROL_HEIGHT - RESET_ICON.length) / 2, iconColor);

            int titleX = row.x();
            if (row.modified()) {
                extractor.text(font, Component.literal("•"), titleX, row.y() + 6, GOLD);
                titleX += 7;
            }
            Component label = Component.translatable(row.labelKey());
            if (!searchQuery.isEmpty()) {
                label = Component.translatable(PREFIX + "category." + row.category().key())
                        .copy().withStyle(ChatFormatting.AQUA)
                        .append(Component.literal(" · ").withStyle(ChatFormatting.DARK_GRAY))
                        .append(label);
            }
            String titleStr = font.plainSubstrByWidth(label.getString(), Math.max(30, row.width() - (row.modified() ? 7 : 0)));
            extractor.text(font, Component.literal(titleStr).withStyle(ChatFormatting.WHITE),
                    titleX, row.y() + 6, WHITE);

            String descRaw = Component.translatable(row.descKey()).getString();
            String descStr = font.plainSubstrByWidth(descRaw, Math.max(30, row.width()));
            extractor.text(font, Component.literal(descStr), row.x(), row.y() + 18, DESC);

            if (mouseX >= row.x() && mouseX < row.x() + row.width()
                    && mouseY >= row.y() && mouseY < row.y() + row.height()) {
                extractor.setTooltipForNextFrame(font,
                        Tooltip.splitTooltip(minecraft, Component.translatable(row.tooltipKey())),
                        mouseX, mouseY);
            }
        }

        if (matchedRowCount == 0) {
            extractor.centeredText(font, Component.translatable(PREFIX + "search.none"),
                    width / 2, panelTop + 22, MUTED);
        }
        if (statusMessage != null) {
            int maxWidth = Math.max(0, contentRight - statusX);
            if (maxWidth > 20) {
                extractor.text(font, statusMessage, statusX, statusY, GREEN);
            }
        }
    }

    @Override
    public void onClose() {
        minecraft.gui.setScreen(parent);
    }

    private List<OptionRow> rowsMatchingSearch() {
        if (searchQuery.isEmpty()) {
            return rowsFor(category);
        }
        List<OptionRow> matches = new ArrayList<>();
        for (Category option : Category.values()) {
            for (OptionRow row : rowsFor(option)) {
                if (matchesSearch(row, searchQuery)) {
                    matches.add(row);
                }
            }
        }
        return matches;
    }

    private static boolean matchesSearch(OptionRow row, String query) {
        String haystack = (row.labelKey() + " "
                + Component.translatable(row.labelKey()).getString() + " "
                + Component.translatable(row.tooltipKey()).getString() + " "
                + Component.translatable(PREFIX + "category." + row.category().key()).getString())
                .toLowerCase(Locale.ROOT);
        return haystack.contains(query);
    }

    private List<ActionButton> actionsFor(Category selected) {
        return switch (selected) {
            case INTERSECTIONS -> List.of(
                    new ActionButton(
                            Component.translatable(PREFIX + "action.manage_junctions",
                                    draft.nudges == null ? 0 : draft.nudges.size()),
                            PREFIX + "action.manage_junctions.tooltip",
                            () -> minecraft.execute(() -> minecraft.gui.setScreen(new JunctionListScreen(this, draft)))),
                    new ActionButton(
                            Component.translatable(PREFIX + "action.clear_junctions",
                                    (draft.nudges == null ? 0 : draft.nudges.size())
                                            + (draft.straightJunctions == null ? 0 : draft.straightJunctions.size())),
                            PREFIX + "action.clear_junctions.tooltip",
                            () -> minecraft.execute(() -> {
                                draft.straightJunctions = new ArrayList<>();
                                draft.nudges = new ArrayList<>();
                                statusMessage = Component.translatable(PREFIX + "action.junctions_cleared");
                                rebuildWidgets();
                            })));
            case FEEDBACK -> List.of(new ActionButton(
                    Component.translatable(PREFIX + "action.copy_scan"),
                    PREFIX + "action.copy_scan.tooltip",
                    this::copyLastScan));
            case LANE_KEEPING -> List.of(new ActionButton(
                    Component.translatable(PREFIX + "action.road_blocks",
                            draft.extraPathBlocks == null ? 0 : draft.extraPathBlocks.size()),
                    PREFIX + "action.road_blocks.tooltip",
                    () -> minecraft.execute(() -> minecraft.gui.setScreen(new BlockSelectorScreen(this, draft)))));
            default -> List.of();
        };
    }

    private void copyLastScan() {
        String line = LaneAssistController.INSTANCE.lastScanLine();
        if (line == null) {
            statusMessage = Component.translatable(PREFIX + "action.no_scan");
            return;
        }
        minecraft.keyboardHandler.setClipboard(line);
        statusMessage = Component.translatable(PREFIX + "action.scan_copied");
    }

    private void resetCategoryToDefaults(Category selected) {
        switch (selected) {
            case OVERVIEW -> {
                draft.dangerousMode = defaults.dangerousMode;
                draft.intersectionsEnabled = defaults.intersectionsEnabled;
                draft.requireCruise = defaults.requireCruise;
                draft.togglePersistent = defaults.togglePersistent;
                draft.autoWalkWithGear = defaults.autoWalkWithGear;
            }
            case LANE_KEEPING -> {
                draft.lookaheadBlocks = defaults.lookaheadBlocks;
                draft.scanLengthBlocks = defaults.scanLengthBlocks;
                draft.pathGraceTicks = defaults.pathGraceTicks;
                draft.gapBridgeBlocks = defaults.gapBridgeBlocks;
                draft.rampBudgetBlocks = defaults.rampBudgetBlocks;
                draft.maxStepUp = defaults.maxStepUp;
                draft.maxStepDown = defaults.maxStepDown;
                draft.stuckReleaseTicks = defaults.stuckReleaseTicks;
                draft.slabsAsRoad = defaults.slabsAsRoad;
                draft.smartGallop = defaults.smartGallop;
                draft.gallopOpenBlocks = defaults.gallopOpenBlocks;
                draft.gallopMaxBendAngle = defaults.gallopMaxBendAngle;
                draft.extraPathBlocks = new ArrayList<>();
                draft.excludedPathBlocks = new ArrayList<>();
            }
            case INTERSECTIONS -> {
                draft.nudgeFollowedGear = defaults.nudgeFollowedGear;
                draft.intersectionApproachBlocks = defaults.intersectionApproachBlocks;
                draft.intersectionScanBlocks = defaults.intersectionScanBlocks;
                draft.intersectionScanCells = defaults.intersectionScanCells;
                draft.intersectionDecisionMargin = defaults.intersectionDecisionMargin;
                draft.intersectionMinArmBlocks = defaults.intersectionMinArmBlocks;
                draft.intersectionClearBlocks = defaults.intersectionClearBlocks;
                draft.intersectionMergeBlocks = defaults.intersectionMergeBlocks;
                draft.manualPathMinBlocks = defaults.manualPathMinBlocks;
                draft.learnNudges = defaults.learnNudges;
            }
            case CARTS -> {
                draft.cartsEnabled = defaults.cartsEnabled;
                draft.cartBuggyMaxGear = defaults.cartBuggyMaxGear;
                draft.cartWagonMaxGear = defaults.cartWagonMaxGear;
                draft.cartCoachMaxGear = defaults.cartCoachMaxGear;
                draft.cartTurnScaleBuggy = defaults.cartTurnScaleBuggy;
                draft.cartTurnScaleWagon = defaults.cartTurnScaleWagon;
                draft.cartTurnScaleCoach = defaults.cartTurnScaleCoach;
            }
            case GEARS -> {
                draft.cornerGearDown = defaults.cornerGearDown;
                draft.cornerGearDownAngle = defaults.cornerGearDownAngle;
                draft.cornerStraightenAngle = defaults.cornerStraightenAngle;
                draft.cornerRestoreTicks = defaults.cornerRestoreTicks;
                draft.cornerShiftCooldownTicks = defaults.cornerShiftCooldownTicks;
                draft.capManualSpeedToGear = defaults.capManualSpeedToGear;
            }
            case FEEDBACK -> {
                draft.showHudBadge = defaults.showHudBadge;
                draft.showNudgeHud = defaults.showNudgeHud;
                draft.nudgeHudSeconds = defaults.nudgeHudSeconds;
                draft.hudOffsetX = defaults.hudOffsetX;
                draft.hudOffsetY = defaults.hudOffsetY;
                draft.showMessages = defaults.showMessages;
                draft.showJunctionMarkers = defaults.showJunctionMarkers;
                draft.debugLog = defaults.debugLog;
                draft.debugParticles = defaults.debugParticles;
            }
        }
    }

    private List<OptionRow> rowsFor(Category selected) {
        return switch (selected) {
            case OVERVIEW -> List.of(
                    toggle(selected, "dangerousMode", () -> draft.dangerousMode,
                            defaults.dangerousMode, v -> draft.dangerousMode = v),
                    toggle(selected, "intersectionsEnabled", () -> draft.intersectionsEnabled,
                            defaults.intersectionsEnabled, v -> draft.intersectionsEnabled = v),
                    toggle(selected, "requireCruise", () -> draft.requireCruise,
                            defaults.requireCruise, v -> draft.requireCruise = v),
                    toggle(selected, "togglePersistent", () -> draft.togglePersistent,
                            defaults.togglePersistent, v -> draft.togglePersistent = v),
                    toggle(selected, "autoWalkWithGear", () -> draft.autoWalkWithGear,
                            defaults.autoWalkWithGear, v -> draft.autoWalkWithGear = v));
            case LANE_KEEPING -> List.of(
                    toggle(selected, "smartGallop", () -> draft.smartGallop,
                            defaults.smartGallop, v -> draft.smartGallop = v),
                    intSlider(selected, "gallopOpenBlocks", 6, 32, 1, "unit.blocks",
                            () -> draft.gallopOpenBlocks, defaults.gallopOpenBlocks, v -> draft.gallopOpenBlocks = v),
                    doubleSlider(selected, "gallopMaxBendAngle", 4.0D, 30.0D, 1.0D, 0, "unit.degrees",
                            () -> draft.gallopMaxBendAngle, defaults.gallopMaxBendAngle, v -> draft.gallopMaxBendAngle = v),
                    intSlider(selected, "lookaheadBlocks", 2, 10, 1, "unit.blocks",
                            () -> draft.lookaheadBlocks, defaults.lookaheadBlocks, v -> draft.lookaheadBlocks = v),
                    intSlider(selected, "scanLengthBlocks", 6, 24, 1, "unit.blocks",
                            () -> draft.scanLengthBlocks, defaults.scanLengthBlocks, v -> draft.scanLengthBlocks = v),
                    intSlider(selected, "pathGraceTicks", 0, 60, 1, "unit.ticks",
                            () -> draft.pathGraceTicks, defaults.pathGraceTicks, v -> draft.pathGraceTicks = v),
                    intSlider(selected, "gapBridgeBlocks", 0, 16, 1, "unit.blocks",
                            () -> draft.gapBridgeBlocks, defaults.gapBridgeBlocks, v -> draft.gapBridgeBlocks = v),
                    intSlider(selected, "rampBudgetBlocks", 0, 8, 1, "unit.blocks",
                            () -> draft.rampBudgetBlocks, defaults.rampBudgetBlocks, v -> draft.rampBudgetBlocks = v),
                    doubleSlider(selected, "maxStepUp", 0.5D, 2.0D, 0.25D, 2, "unit.blocks",
                            () -> draft.maxStepUp, defaults.maxStepUp, v -> draft.maxStepUp = v),
                    doubleSlider(selected, "maxStepDown", 0.5D, 3.0D, 0.25D, 2, "unit.blocks",
                            () -> draft.maxStepDown, defaults.maxStepDown, v -> draft.maxStepDown = v),
                    intSlider(selected, "stuckReleaseTicks", 10, 120, 5, "unit.ticks",
                            () -> draft.stuckReleaseTicks, defaults.stuckReleaseTicks, v -> draft.stuckReleaseTicks = v),
                    toggle(selected, "slabsAsRoad", () -> draft.slabsAsRoad,
                            defaults.slabsAsRoad, v -> draft.slabsAsRoad = v));
            case INTERSECTIONS -> List.of(
                    gearChoice(selected, "nudgeFollowedGear", new int[]{0, 1, 2, 3},
                            () -> draft.nudgeFollowedGear, defaults.nudgeFollowedGear, v -> draft.nudgeFollowedGear = v),
                    toggle(selected, "learnNudges", () -> draft.learnNudges,
                            defaults.learnNudges, v -> draft.learnNudges = v),
                    intSlider(selected, "intersectionApproachBlocks", 2, 32, 1, "unit.blocks",
                            () -> draft.intersectionApproachBlocks, defaults.intersectionApproachBlocks, v -> draft.intersectionApproachBlocks = v),
                    intSlider(selected, "intersectionScanBlocks", 16, 128, 4, "unit.blocks",
                            () -> draft.intersectionScanBlocks, defaults.intersectionScanBlocks, v -> draft.intersectionScanBlocks = v),
                    intSlider(selected, "intersectionScanCells", 256, 8192, 128, "unit.cells",
                            () -> draft.intersectionScanCells, defaults.intersectionScanCells, v -> draft.intersectionScanCells = v),
                    doubleSlider(selected, "intersectionDecisionMargin", 0.0D, 20.0D, 0.5D, 1, "unit.blocks",
                            () -> draft.intersectionDecisionMargin, defaults.intersectionDecisionMargin, v -> draft.intersectionDecisionMargin = v),
                    intSlider(selected, "intersectionMinArmBlocks", 1, 8, 1, "unit.blocks",
                            () -> draft.intersectionMinArmBlocks, defaults.intersectionMinArmBlocks, v -> draft.intersectionMinArmBlocks = v),
                    doubleSlider(selected, "intersectionClearBlocks", 2.0D, 12.0D, 0.5D, 1, "unit.blocks",
                            () -> draft.intersectionClearBlocks, defaults.intersectionClearBlocks, v -> draft.intersectionClearBlocks = v),
                    intSlider(selected, "intersectionMergeBlocks", 0, 32, 1, "unit.blocks",
                            () -> draft.intersectionMergeBlocks, defaults.intersectionMergeBlocks, v -> draft.intersectionMergeBlocks = v),
                    intSlider(selected, "manualPathMinBlocks", 2, 10, 1, "unit.blocks",
                            () -> draft.manualPathMinBlocks, defaults.manualPathMinBlocks, v -> draft.manualPathMinBlocks = v));
            case CARTS -> List.of(
                    toggle(selected, "cartsEnabled", () -> draft.cartsEnabled,
                            defaults.cartsEnabled, v -> draft.cartsEnabled = v),
                    gearChoice(selected, "cartBuggyMaxGear", new int[]{1, 2, 3, 4},
                            () -> draft.cartBuggyMaxGear, defaults.cartBuggyMaxGear, v -> draft.cartBuggyMaxGear = v),
                    gearChoice(selected, "cartWagonMaxGear", new int[]{1, 2, 3, 4},
                            () -> draft.cartWagonMaxGear, defaults.cartWagonMaxGear, v -> draft.cartWagonMaxGear = v),
                    gearChoice(selected, "cartCoachMaxGear", new int[]{1, 2, 3, 4},
                            () -> draft.cartCoachMaxGear, defaults.cartCoachMaxGear, v -> draft.cartCoachMaxGear = v),
                    doubleSlider(selected, "cartTurnScaleBuggy", 0.25D, 1.0D, 0.05D, 2, "unit.mult",
                            () -> draft.cartTurnScaleBuggy, defaults.cartTurnScaleBuggy, v -> draft.cartTurnScaleBuggy = v),
                    doubleSlider(selected, "cartTurnScaleWagon", 0.25D, 1.0D, 0.05D, 2, "unit.mult",
                            () -> draft.cartTurnScaleWagon, defaults.cartTurnScaleWagon, v -> draft.cartTurnScaleWagon = v),
                    doubleSlider(selected, "cartTurnScaleCoach", 0.20D, 1.0D, 0.05D, 2, "unit.mult",
                            () -> draft.cartTurnScaleCoach, defaults.cartTurnScaleCoach, v -> draft.cartTurnScaleCoach = v));
            case GEARS -> List.of(
                    toggle(selected, "cornerGearDown", () -> draft.cornerGearDown,
                            defaults.cornerGearDown, v -> draft.cornerGearDown = v),
                    doubleSlider(selected, "cornerGearDownAngle", 5.0D, 45.0D, 1.0D, 0, "unit.degrees",
                            () -> draft.cornerGearDownAngle, defaults.cornerGearDownAngle, v -> draft.cornerGearDownAngle = v),
                    doubleSlider(selected, "cornerStraightenAngle", 2.0D, 30.0D, 1.0D, 0, "unit.degrees",
                            () -> draft.cornerStraightenAngle, defaults.cornerStraightenAngle, v -> draft.cornerStraightenAngle = v),
                    intSlider(selected, "cornerRestoreTicks", 5, 100, 5, "unit.ticks",
                            () -> draft.cornerRestoreTicks, defaults.cornerRestoreTicks, v -> draft.cornerRestoreTicks = v),
                    intSlider(selected, "cornerShiftCooldownTicks", 0, 40, 1, "unit.ticks",
                            () -> draft.cornerShiftCooldownTicks, defaults.cornerShiftCooldownTicks, v -> draft.cornerShiftCooldownTicks = v),
                    toggle(selected, "capManualSpeedToGear", () -> draft.capManualSpeedToGear,
                            defaults.capManualSpeedToGear, v -> draft.capManualSpeedToGear = v));
            case FEEDBACK -> List.of(
                    toggle(selected, "showHudBadge", () -> draft.showHudBadge,
                            defaults.showHudBadge, v -> draft.showHudBadge = v),
                    toggle(selected, "showNudgeHud", () -> draft.showNudgeHud,
                            defaults.showNudgeHud, v -> draft.showNudgeHud = v),
                    doubleSlider(selected, "nudgeHudSeconds", 2.0D, 10.0D, 0.5D, 1, "unit.seconds",
                            () -> draft.nudgeHudSeconds, defaults.nudgeHudSeconds, v -> draft.nudgeHudSeconds = v),
                    intSlider(selected, "hudOffsetX", -120, 120, 2, "unit.pixels",
                            () -> draft.hudOffsetX, defaults.hudOffsetX, v -> draft.hudOffsetX = v),
                    intSlider(selected, "hudOffsetY", -120, 120, 2, "unit.pixels",
                            () -> draft.hudOffsetY, defaults.hudOffsetY, v -> draft.hudOffsetY = v),
                    toggle(selected, "showMessages", () -> draft.showMessages,
                            defaults.showMessages, v -> draft.showMessages = v),
                    toggle(selected, "showJunctionMarkers", () -> draft.showJunctionMarkers,
                            defaults.showJunctionMarkers, v -> draft.showJunctionMarkers = v),
                    toggle(selected, "debugLog", () -> draft.debugLog,
                            defaults.debugLog, v -> draft.debugLog = v),
                    toggle(selected, "debugParticles", () -> draft.debugParticles,
                            defaults.debugParticles, v -> draft.debugParticles = v));
        };
    }

    private OptionRow toggle(Category selected, String name, BooleanSupplier getter,
                             boolean defVal, Consumer<Boolean> setter) {
        return new OptionRow(selected, optionLabel(name), optionDesc(name), optionTooltip(name),
                () -> getter.getAsBoolean() != defVal,
                () -> setter.accept(defVal),
                (x, y, width, height) -> {
                    boolean current = getter.getAsBoolean();
                    Component label = current
                            ? CommonComponents.OPTION_ON.copy().withStyle(ChatFormatting.GREEN)
                            : CommonComponents.OPTION_OFF.copy().withStyle(ChatFormatting.GRAY);
                    return Button.builder(label, button -> minecraft.execute(() -> {
                        setter.accept(!getter.getAsBoolean());
                        rebuildWidgets();
                    })).bounds(x, y, width, height).build();
                });
    }

    private OptionRow gearChoice(Category selected, String name, int[] choices,
                                 java.util.function.IntSupplier getter, int defVal, Consumer<Integer> setter) {
        return new OptionRow(selected, optionLabel(name), optionDesc(name), optionTooltip(name),
                () -> getter.getAsInt() != defVal,
                () -> setter.accept(defVal),
                (x, y, width, height) -> {
                    int current = getter.getAsInt();
                    Component label = gearLabel(current).copy().withStyle(ChatFormatting.AQUA);
                    return Button.builder(label, button -> minecraft.execute(() -> {
                        int idx = 0;
                        int val = getter.getAsInt();
                        for (int i = 0; i < choices.length; i++) {
                            if (choices[i] == val) {
                                idx = i;
                                break;
                            }
                        }
                        setter.accept(choices[(idx + 1) % choices.length]);
                        rebuildWidgets();
                    })).bounds(x, y, width, height).build();
                });
    }

    private static Component gearLabel(int gear) {
        return Component.translatable(switch (gear) {
            case 1 -> PREFIX + "gear.walk";
            case 2 -> PREFIX + "gear.trot";
            case 3 -> PREFIX + "gear.canter";
            case 4 -> PREFIX + "gear.gallop";
            default -> PREFIX + "gear.keep";
        });
    }

    private OptionRow intSlider(Category selected, String name, int min, int max, int step, String unit,
                                java.util.function.IntSupplier getter, int defVal, Consumer<Integer> setter) {
        return new OptionRow(selected, optionLabel(name), optionDesc(name), optionTooltip(name),
                () -> getter.getAsInt() != defVal,
                () -> setter.accept(defVal),
                (x, y, width, height) -> new OptionSlider(x, y, width, height, min, max, step, 0, unit,
                        getter.getAsInt(), value -> setter.accept((int) Math.round(value))));
    }

    private OptionRow doubleSlider(Category selected, String name, double min, double max, double step, int decimals,
                                   String unit, java.util.function.DoubleSupplier getter, double defVal,
                                   Consumer<Double> setter) {
        return new OptionRow(selected, optionLabel(name), optionDesc(name), optionTooltip(name),
                () -> Math.abs(getter.getAsDouble() - defVal) > 1.0E-4D,
                () -> setter.accept(defVal),
                (x, y, width, height) -> new OptionSlider(x, y, width, height, min, max, step, decimals, unit,
                        getter.getAsDouble(), setter));
    }

    private static void drawResetIcon(GuiGraphicsExtractor extractor, int x, int y, int color) {
        for (int row = 0; row < RESET_ICON.length; row++) {
            String line = RESET_ICON[row];
            for (int col = 0; col < line.length(); col++) {
                if (line.charAt(col) == '#') {
                    extractor.fill(x + col, y + row, x + col + 1, y + row + 1, color);
                }
            }
        }
    }

    private static String optionLabel(String name) {
        return PREFIX + "option." + name;
    }

    private static String optionDesc(String name) {
        return PREFIX + "option." + name + ".desc";
    }

    private static String optionTooltip(String name) {
        return PREFIX + "option." + name + ".tooltip";
    }

    private static final class OptionSlider extends AbstractSliderButton {
        private final double min;
        private final double max;
        private final double step;
        private final int decimals;
        private final String unitKey;
        private final Consumer<Double> setter;

        private OptionSlider(int x, int y, int width, int height, double min, double max, double step,
                             int decimals, String unitKey, double initial, Consumer<Double> setter) {
            super(x, y, width, height, Component.empty(), (Math.clamp(initial, min, max) - min) / (max - min));
            this.min = min;
            this.max = max;
            this.step = Math.max(1.0E-6D, step);
            this.decimals = Math.max(0, decimals);
            this.unitKey = unitKey;
            this.setter = setter;
            updateMessage();
        }

        private double snapped() {
            double raw = min + value * (max - min);
            double snapped = min + Math.round((raw - min) / step) * step;
            return Math.clamp(snapped, min, max);
        }

        @Override
        protected void updateMessage() {
            double current = snapped();
            String number = decimals == 0
                    ? Long.toString(Math.round(current))
                    : String.format(Locale.ROOT, "%." + decimals + "f", current);
            setMessage(Component.translatable(PREFIX + unitKey, number));
        }

        @Override
        protected void applyValue() {
            setter.accept(snapped());
        }
    }
}
