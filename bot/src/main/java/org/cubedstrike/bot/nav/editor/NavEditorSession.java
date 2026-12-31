// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.nav.editor;

import net.minecraft.core.BlockPos;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Per-admin interactive NavMesh editing state (selection, multi-select mode, pos1/pos2,
 * and active client-only virtual display entity IDs).
 */
public final class NavEditorSession {
    private boolean showEnabled;
    private boolean debugEnabled;
    private boolean memoryEnabled;
    private String memoryTeam = "AUTO";
    private int showMaxDepth;
    private int glowMaxDepth = 999;
    private boolean showConnections = true;
    private boolean multiSelectMode;
    private final LinkedHashSet<Integer> selectedAreaIds = new LinkedHashSet<>();
    private int focusedAreaId = -1;
    private String currentArena = "";
    private BlockPos pos1;
    private BlockPos pos2;
    private final List<Integer> spawnedEntityIds = new ArrayList<>();
    private final List<Integer> showTextIds = new ArrayList<>();
    private final List<Integer> debugSegmentIds = new ArrayList<>();
    private final List<Integer> debugCubeIds = new ArrayList<>();
    private final List<Integer> debugTextIds = new ArrayList<>();
    private final List<Integer> memoryPlateIds = new ArrayList<>();
    private final List<Integer> memoryTextIds = new ArrayList<>();
    private final List<Integer> splitPreviewIds = new ArrayList<>();
    final List<Integer> queryIds = new ArrayList<>(1);
    int queryArea = -1;
    PointCursor querySelection;
    final List<Integer> markerIds = new ArrayList<>(2);
    org.cubedstrike.bot.nav.TacticalPoint markerPoint;
    net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> markerWorld;
    int markerStart;
    long queryRevision = -1;
    List<String> queryPanels = List.of();
    net.minecraft.world.phys.Vec3 queryPosition;
    net.minecraft.world.phys.Vec3 queryUp;
    private int splitTargetAreaId = -1;
    private boolean hasSplitCorner1;
    private int splitCorner1X;
    private int splitCorner1Z;
    private String lastRenderSignature = "";
    private long lastEditRevision;
    private int lastRightClickTick = -100;
    private int lastLeftClickTick = -100;

    public boolean showEnabled() {
        return this.showEnabled;
    }

    public void setShowEnabled(final boolean showEnabled) {
        this.showEnabled = showEnabled;
    }

    public boolean debugEnabled() {
        return this.debugEnabled;
    }

    public void setDebugEnabled(final boolean debugEnabled) {
        this.debugEnabled = debugEnabled;
    }

    public boolean memoryEnabled() {
        return this.memoryEnabled;
    }

    public void setMemoryEnabled(final boolean memoryEnabled) {
        this.memoryEnabled = memoryEnabled;
    }

    public String memoryTeam() {
        return this.memoryTeam;
    }

    public void setMemoryTeam(final String memoryTeam) {
        this.memoryTeam = memoryTeam == null || memoryTeam.isBlank() ? "AUTO" : memoryTeam;
    }

    public int showMaxDepth() {
        return this.showMaxDepth;
    }

    public void setShowMaxDepth(final int depth) {
        this.showMaxDepth = Math.max(0, Math.min(7, depth));
    }

    public int glowMaxDepth() {
        return this.glowMaxDepth;
    }

    public void setGlowMaxDepth(final int depth) {
        this.glowMaxDepth = Math.max(0, Math.min(999, depth));
    }

    public boolean showConnections() {
        return this.showConnections;
    }

    public void setShowConnections(final boolean showConnections) {
        this.showConnections = showConnections;
    }

    public boolean multiSelectMode() {
        return this.multiSelectMode;
    }

    public void setMultiSelectMode(final boolean multiSelectMode) {
        this.multiSelectMode = multiSelectMode;
    }

    public boolean toggleMultiSelectMode() {
        this.multiSelectMode = !this.multiSelectMode;
        return this.multiSelectMode;
    }

    public Set<Integer> selectedAreaIds() {
        return Collections.unmodifiableSet(this.selectedAreaIds);
    }

    public List<Integer> selectedAreaList() {
        return new ArrayList<>(this.selectedAreaIds);
    }

    /**
     * Selects an area according to the current mode:
     * in single-select mode replaces the selection; in multi-select mode toggles membership.
     */
    public boolean selectInteractive(final int areaId) {
        if (this.multiSelectMode) {
            if (this.selectedAreaIds.contains(areaId)) {
                this.selectedAreaIds.remove(areaId);
                return false;
            }
            this.selectedAreaIds.add(areaId);
            return true;
        }
        this.selectedAreaIds.clear();
        this.selectedAreaIds.add(areaId);
        return true;
    }

    public boolean addSelected(final int areaId) {
        return this.selectedAreaIds.add(areaId);
    }

    public boolean removeSelected(final int areaId) {
        return this.selectedAreaIds.remove(areaId);
    }

    public void clearSelection() {
        this.selectedAreaIds.clear();
    }

    public void pruneMissingAreas(final java.util.function.IntPredicate exists) {
        this.selectedAreaIds.removeIf(id -> !exists.test(id));
    }

    public int focusedAreaId() {
        return this.focusedAreaId;
    }

    public void setFocusedAreaId(final int focusedAreaId) {
        this.focusedAreaId = focusedAreaId;
    }

    public String currentArena() {
        return this.currentArena;
    }

    public void setCurrentArena(final String currentArena) {
        this.currentArena = currentArena == null ? "" : currentArena;
    }

    public BlockPos pos1() {
        return this.pos1;
    }

    public void setPos1(final BlockPos pos1) {
        this.pos1 = pos1 == null ? null : pos1.immutable();
    }

    public BlockPos pos2() {
        return this.pos2;
    }

    public void setPos2(final BlockPos pos2) {
        this.pos2 = pos2 == null ? null : pos2.immutable();
    }

    public List<Integer> spawnedEntityIds() {
        return this.spawnedEntityIds;
    }

    public List<Integer> showTextIds() {
        return this.showTextIds;
    }

    public List<Integer> debugSegmentIds() {
        return this.debugSegmentIds;
    }

    public List<Integer> debugCubeIds() {
        return this.debugCubeIds;
    }

    public List<Integer> debugTextIds() {
        return this.debugTextIds;
    }

    public List<Integer> memoryPlateIds() {
        return this.memoryPlateIds;
    }

    public List<Integer> memoryTextIds() {
        return this.memoryTextIds;
    }

    public List<Integer> splitPreviewIds() {
        return this.splitPreviewIds;
    }

    public boolean hasSplitCorner1() {
        return this.hasSplitCorner1;
    }

    public int splitTargetAreaId() {
        return this.splitTargetAreaId;
    }

    public int splitCorner1X() {
        return this.splitCorner1X;
    }

    public int splitCorner1Z() {
        return this.splitCorner1Z;
    }

    public void setSplitCorner1(final int areaId, final int cellX, final int cellZ) {
        this.splitTargetAreaId = areaId;
        this.splitCorner1X = cellX;
        this.splitCorner1Z = cellZ;
        this.hasSplitCorner1 = true;
    }

    public void clearSplitCorner1() {
        this.splitTargetAreaId = -1;
        this.hasSplitCorner1 = false;
    }

    public String lastRenderSignature() {
        return this.lastRenderSignature;
    }

    public void setLastRenderSignature(final String signature) {
        this.lastRenderSignature = signature == null ? "" : signature;
    }

    public long editRevision() {
        return this.lastEditRevision;
    }

    public void bumpRevision() {
        this.lastEditRevision++;
    }

    public int lastRightClickTick() {
        return this.lastRightClickTick;
    }

    public void setLastRightClickTick(final int tick) {
        this.lastRightClickTick = tick;
    }

    public int lastLeftClickTick() {
        return this.lastLeftClickTick;
    }

    public void setLastLeftClickTick(final int tick) {
        this.lastLeftClickTick = tick;
    }
}
