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
    private boolean multiSelectMode;
    private final LinkedHashSet<Integer> selectedAreaIds = new LinkedHashSet<>();
    private int focusedAreaId = -1;
    private String currentArena = "";
    private BlockPos pos1;
    private BlockPos pos2;
    private final List<Integer> spawnedEntityIds = new ArrayList<>();
    private final List<Integer> debugSegmentIds = new ArrayList<>();
    private final List<Integer> debugCubeIds = new ArrayList<>();
    private final List<Integer> debugTextIds = new ArrayList<>();
    private final List<Integer> memoryPlateIds = new ArrayList<>();
    private final List<Integer> memoryTextIds = new ArrayList<>();
    private String lastRenderSignature = "";
    private long lastEditRevision;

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
        this.showMaxDepth = Math.max(0, Math.min(4, depth));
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
}
