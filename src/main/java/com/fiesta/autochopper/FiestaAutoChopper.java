package com.fiesta.autochopper;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.type.Leaves;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;

public final class FiestaAutoChopper extends JavaPlugin implements Listener, CommandExecutor {
    private static final Set<String> NATURAL_SOIL = Set.of(
        "DIRT", "GRASS_BLOCK", "COARSE_DIRT", "ROOTED_DIRT", "PODZOL",
        "MYCELIUM", "MUD", "MOSS_BLOCK", "FARMLAND", "MUDDY_MANGROVE_ROOTS"
    );

    private final Set<UUID> disabledPlayers = new HashSet<>();
    private final Set<UUID> activePlayers = new HashSet<>();
    private int maxTreeLogs;
    private int maxTreeLeaves;
    private int maxHorizontalRadius;
    private int maxVerticalRadius;
    private int blocksPerTick;
    private boolean requireNaturalLeaves;
    private boolean requireNaturalSoilRoot;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        loadSettings();
        loadDisabledPlayers();
        getServer().getPluginManager().registerEvents(this, this);
        if (getCommand("autochopper") == null) {
            getLogger().severe("The autochopper command is missing from plugin.yml; disabling plugin.");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        getCommand("autochopper").setExecutor(this);
        getLogger().info("AutoChopper enabled; players opt out with /autochopper off.");
    }

    private void loadSettings() {
        maxTreeLogs = bounded("max-tree-logs", 256, 16, 512);
        maxTreeLeaves = bounded("max-tree-leaves", 1024, 16, 4096);
        maxHorizontalRadius = bounded("max-horizontal-radius", 24, 4, 48);
        maxVerticalRadius = bounded("max-vertical-radius", 48, 8, 96);
        int configuredBlocksPerTick = getConfig().getInt("blocks-per-tick", getConfig().getInt("logs-per-tick", 12));
        blocksPerTick = configuredBlocksPerTick < 1 || configuredBlocksPerTick > 32 ? 12 : configuredBlocksPerTick;
        if (blocksPerTick != configuredBlocksPerTick) {
            getLogger().warning("blocks-per-tick is outside the safe range; using 12.");
        }
        requireNaturalLeaves = getConfig().getBoolean("require-natural-leaves", true);
        requireNaturalSoilRoot = getConfig().getBoolean("require-natural-soil-root", true);
    }

    private int bounded(String path, int fallback, int minimum, int maximum) {
        int value = getConfig().getInt(path, fallback);
        if (value < minimum || value > maximum) {
            getLogger().warning(path + " is outside the safe range; using " + fallback + ".");
            return fallback;
        }
        return value;
    }

    private void loadDisabledPlayers() {
        disabledPlayers.clear();
        for (String value : getConfig().getStringList("disabled-player-uuids")) {
            try {
                disabledPlayers.add(UUID.fromString(value));
            } catch (IllegalArgumentException exception) {
                getLogger().warning("Ignoring an invalid UUID in disabled-player-uuids.");
            }
        }
    }

    private void saveDisabledPlayers() {
        List<String> values = disabledPlayers.stream()
            .map(UUID::toString)
            .sorted()
            .toList();
        getConfig().set("disabled-player-uuids", values);
        saveConfig();
    }

    private boolean isEnabled(Player player) {
        boolean defaultEnabled = getConfig().getBoolean("default-enabled", true);
        return defaultEnabled != disabledPlayers.contains(player.getUniqueId());
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("Only players can change their AutoChopper setting.");
            return true;
        }
        if (args.length > 1) {
            sendUsage(player, label);
            return true;
        }

        String action = args.length == 0 ? "toggle" : args[0].toLowerCase(Locale.ROOT);
        switch (action) {
            case "on" -> setEnabled(player, true);
            case "off" -> setEnabled(player, false);
            case "status" -> sendState(player);
            case "toggle" -> setEnabled(player, !isEnabled(player));
            default -> sendUsage(player, label);
        }
        return true;
    }

    private void setEnabled(Player player, boolean enabled) {
        UUID id = player.getUniqueId();
        boolean defaultEnabled = getConfig().getBoolean("default-enabled", true);
        if (enabled == defaultEnabled) {
            disabledPlayers.remove(id);
        } else {
            disabledPlayers.add(id);
        }
        saveDisabledPlayers();
        player.sendMessage(Component.text("AutoChopper " + (enabled ? "enabled." : "disabled."), NamedTextColor.GREEN));
    }

    private void sendState(Player player) {
        boolean enabled = isEnabled(player);
        player.sendMessage(Component.text("AutoChopper is ", NamedTextColor.YELLOW)
            .append(Component.text(enabled ? "enabled." : "disabled.",
                enabled ? NamedTextColor.GREEN : NamedTextColor.RED)));
    }

    private void sendUsage(Player player, String label) {
        player.sendMessage(Component.text("Usage: /" + label + " [on|off|status|toggle]", NamedTextColor.YELLOW));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onNaturalLogBreak(BlockBreakEvent event) {
        Player player = event.getPlayer();
        UUID id = player.getUniqueId();
        Block block = event.getBlock();
        Material type = block.getType();
        if (!isEnabled(player) || activePlayers.contains(id) || !isNaturalTreeLog(type)) {
            return;
        }

        TreeOrigin origin = new TreeOrigin(block.getWorld(), block.getX(), block.getY(), block.getZ(), type);
        activePlayers.add(id);
        getServer().getScheduler().runTask(this, () -> beginChop(player, origin));
    }

    private boolean isNaturalTreeLog(Material material) {
        if (!Tag.LOGS.isTagged(material)) {
            return false;
        }
        String name = material.name();
        return !name.startsWith("STRIPPED_") && name.endsWith("_LOG");
    }

    private void beginChop(Player player, TreeOrigin origin) {
        UUID id = player.getUniqueId();
        if (!player.isOnline() || !isEnabled(player)) {
            activePlayers.remove(id);
            return;
        }

        ScanResult scan;
        try {
            scan = scanTree(origin);
        } catch (RuntimeException exception) {
            getLogger().warning("AutoChopper safely abandoned a tree scan after an API error.");
            activePlayers.remove(id);
            return;
        }
        if (scan.status() == ScanStatus.TOO_LARGE) {
            player.sendMessage(Component.text(
                "AutoChopper skipped this tree because it exceeded the safety limit.", NamedTextColor.RED));
            activePlayers.remove(id);
            return;
        }
        if (scan.status() != ScanStatus.TREE || (scan.logs().isEmpty() && scan.leaves().isEmpty())) {
            activePlayers.remove(id);
            return;
        }

        List<Block> logs = new ArrayList<>(scan.logs());
        logs.sort(Comparator.comparingInt(Block::getY).reversed()
            .thenComparingInt(Block::getX)
            .thenComparingInt(Block::getZ));
        List<Block> leaves = new ArrayList<>(scan.leaves());
        leaves.sort(Comparator.comparingInt(Block::getY).reversed()
            .thenComparingInt(Block::getX)
            .thenComparingInt(Block::getZ));
        List<BreakTarget> targets = new ArrayList<>(leaves.size() + logs.size());
        for (Block leaf : leaves) {
            targets.add(new BreakTarget(leaf, leaf.getType()));
        }
        for (Block log : logs) {
            targets.add(new BreakTarget(log, origin.type()));
        }
        new ChopTask(player, origin, targets).runTaskTimer(this, 1L, 1L);
    }

    private ScanResult scanTree(TreeOrigin origin) {
        World world = origin.world();
        Set<BlockPos> found = new HashSet<>();
        ArrayDeque<BlockPos> frontier = new ArrayDeque<>();
        BlockPos virtualOrigin = new BlockPos(origin.x(), origin.y(), origin.z());
        boolean incomplete = false;

        for (int dx = -1; dx <= 1; dx++) {
            for (int dy = -1; dy <= 1; dy++) {
                for (int dz = -1; dz <= 1; dz++) {
                    if (dx == 0 && dy == 0 && dz == 0) {
                        continue;
                    }
                    BlockPos neighbor = new BlockPos(origin.x() + dx, origin.y() + dy, origin.z() + dz);
                    if (!isChunkLoaded(world, neighbor)) {
                        incomplete = true;
                        continue;
                    }
                    if (matchesLog(world, neighbor, origin.type())) {
                        addLog(neighbor, found, frontier);
                    }
                }
            }
        }

        while (!frontier.isEmpty()) {
            BlockPos current = frontier.removeFirst();
            for (int dx = -1; dx <= 1; dx++) {
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        if (dx == 0 && dy == 0 && dz == 0) {
                            continue;
                        }
                        BlockPos neighbor = new BlockPos(current.x() + dx, current.y() + dy, current.z() + dz);
                        if (outsideBounds(neighbor, virtualOrigin)) {
                            if (!isChunkLoaded(world, neighbor)) {
                                incomplete = true;
                                continue;
                            }
                            if (matchesLog(world, neighbor, origin.type())) {
                                return ScanResult.tooLarge();
                            }
                            continue;
                        }
                        if (!isChunkLoaded(world, neighbor)) {
                            incomplete = true;
                            continue;
                        }
                        if (!found.contains(neighbor) && matchesLog(world, neighbor, origin.type())) {
                            addLog(neighbor, found, frontier);
                            if (found.size() + 1 > maxTreeLogs) {
                                return ScanResult.tooLarge();
                            }
                        }
                    }
                }
            }
        }

        if (incomplete) {
            return ScanResult.notTree();
        }
        if (requireNaturalSoilRoot && !hasNaturalRoot(world, found, virtualOrigin)) {
            return ScanResult.notTree();
        }
        LeafScanResult leafScan = collectNaturalLeaves(world, found, virtualOrigin, origin.type());
        if (leafScan.status() == ScanStatus.TOO_LARGE) {
            return ScanResult.tooLarge();
        }
        if (leafScan.status() == ScanStatus.NOT_TREE && requireNaturalLeaves) {
            return ScanResult.notTree();
        }

        List<Block> logs = found.stream()
            .map(pos -> world.getBlockAt(pos.x(), pos.y(), pos.z()))
            .toList();
        return ScanResult.tree(logs, leafScan.leaves());
    }

    private void addLog(BlockPos pos, Set<BlockPos> found, ArrayDeque<BlockPos> frontier) {
        if (found.add(pos)) {
            frontier.addLast(pos);
        }
    }

    private boolean matchesLog(World world, BlockPos pos, Material type) {
        if (pos.y() < world.getMinHeight() || pos.y() >= world.getMaxHeight()) {
            return false;
        }
        if (!isChunkLoaded(world, pos)) {
            return false;
        }
        return world.getBlockAt(pos.x(), pos.y(), pos.z()).getType() == type;
    }

    private boolean isChunkLoaded(World world, BlockPos pos) {
        return world.isChunkLoaded(pos.x() >> 4, pos.z() >> 4);
    }

    private boolean outsideBounds(BlockPos pos, BlockPos origin) {
        return Math.abs(pos.x() - origin.x()) > maxHorizontalRadius
            || Math.abs(pos.z() - origin.z()) > maxHorizontalRadius
            || Math.abs(pos.y() - origin.y()) > maxVerticalRadius;
    }

    private boolean hasNaturalRoot(World world, Set<BlockPos> logs, BlockPos origin) {
        int lowestY = origin.y();
        for (BlockPos pos : logs) {
            lowestY = Math.min(lowestY, pos.y());
        }

        List<BlockPos> lowest = new ArrayList<>();
        if (origin.y() == lowestY) {
            lowest.add(origin);
        }
        for (BlockPos pos : logs) {
            if (pos.y() == lowestY) {
                lowest.add(pos);
            }
        }
        for (BlockPos pos : lowest) {
            int belowY = pos.y() - 1;
            if (belowY < world.getMinHeight() || !world.isChunkLoaded(pos.x() >> 4, pos.z() >> 4)) {
                continue;
            }
            Material below = world.getBlockAt(pos.x(), belowY, pos.z()).getType();
            if (NATURAL_SOIL.contains(below.name())) {
                return true;
            }
        }
        return false;
    }

    private LeafScanResult collectNaturalLeaves(World world, Set<BlockPos> logs, BlockPos origin, Material logType) {
        Set<Material> allowedTypes = leafTypesFor(logType);
        if (allowedTypes.isEmpty()) {
            return LeafScanResult.notTree();
        }

        Set<BlockPos> leaves = new HashSet<>();
        ArrayDeque<BlockPos> frontier = new ArrayDeque<>();
        List<BlockPos> sources = new ArrayList<>(logs);
        sources.add(origin);
        for (BlockPos source : sources) {
            for (int dx = -1; dx <= 1; dx++) {
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        if (dx == 0 && dy == 0 && dz == 0) {
                            continue;
                        }
                        BlockPos neighbor = new BlockPos(source.x() + dx, source.y() + dy, source.z() + dz);
                        ScanStatus status = addNaturalLeaf(world, neighbor, origin, logs, allowedTypes, leaves, frontier);
                        if (status != ScanStatus.TREE) {
                            return status == ScanStatus.TOO_LARGE
                                ? LeafScanResult.tooLarge() : LeafScanResult.notTree();
                        }
                    }
                }
            }
        }

        while (!frontier.isEmpty()) {
            BlockPos current = frontier.removeFirst();
            for (int dx = -1; dx <= 1; dx++) {
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        if (dx == 0 && dy == 0 && dz == 0) {
                            continue;
                        }
                        BlockPos neighbor = new BlockPos(current.x() + dx, current.y() + dy, current.z() + dz);
                        ScanStatus status = addNaturalLeaf(world, neighbor, origin, logs, allowedTypes, leaves, frontier);
                        if (status != ScanStatus.TREE) {
                            return status == ScanStatus.TOO_LARGE
                                ? LeafScanResult.tooLarge() : LeafScanResult.notTree();
                        }
                    }
                }
            }
        }

        List<Block> leafBlocks = leaves.stream()
            .map(pos -> world.getBlockAt(pos.x(), pos.y(), pos.z()))
            .toList();
        return leafBlocks.isEmpty() ? LeafScanResult.notTree() : LeafScanResult.tree(leafBlocks);
    }

    private ScanStatus addNaturalLeaf(World world, BlockPos pos, BlockPos origin, Set<BlockPos> logs,
                                      Set<Material> allowedTypes, Set<BlockPos> leaves,
                                      ArrayDeque<BlockPos> frontier) {
        if (!isChunkLoaded(world, pos)) {
            return ScanStatus.NOT_TREE;
        }
        if (leaves.contains(pos) || !isNaturalLeaf(world, pos, allowedTypes)
            || !isNearScannedLog(pos, origin, logs)) {
            return ScanStatus.TREE;
        }
        if (outsideBounds(pos, origin)) {
            return ScanStatus.TOO_LARGE;
        }
        if (leaves.size() >= maxTreeLeaves) {
            return ScanStatus.TOO_LARGE;
        }
        leaves.add(pos);
        frontier.addLast(pos);
        return ScanStatus.TREE;
    }

    private boolean isNearScannedLog(BlockPos leaf, BlockPos origin, Set<BlockPos> logs) {
        if (isWithinLeafSupportRange(leaf, origin)) {
            return true;
        }
        for (BlockPos log : logs) {
            if (isWithinLeafSupportRange(leaf, log)) {
                return true;
            }
        }
        return false;
    }

    private boolean isWithinLeafSupportRange(BlockPos leaf, BlockPos log) {
        return Math.abs(leaf.x() - log.x()) <= 6
            && Math.abs(leaf.y() - log.y()) <= 6
            && Math.abs(leaf.z() - log.z()) <= 6;
    }

    private boolean isNaturalLeaf(World world, BlockPos pos, Set<Material> allowedTypes) {
        if (pos.y() < world.getMinHeight() || pos.y() >= world.getMaxHeight()) {
            return false;
        }
        Block block = world.getBlockAt(pos.x(), pos.y(), pos.z());
        return allowedTypes.contains(block.getType())
            && Tag.LEAVES.isTagged(block.getType())
            && block.getBlockData() instanceof Leaves leafData
            && !leafData.isPersistent()
            && leafData.getDistance() <= 6;
    }

    private Set<Material> leafTypesFor(Material logType) {
        Set<Material> leafTypes = new HashSet<>();
        String logName = logType.name();
        if (!logName.endsWith("_LOG")) {
            return leafTypes;
        }
        String leafName = logName.substring(0, logName.length() - "_LOG".length()) + "_LEAVES";
        addLeafMaterial(leafTypes, leafName);
        if (logType == Material.OAK_LOG) {
            addLeafMaterial(leafTypes, "AZALEA_LEAVES");
            addLeafMaterial(leafTypes, "FLOWERING_AZALEA_LEAVES");
        }
        return leafTypes;
    }

    private void addLeafMaterial(Set<Material> leafTypes, String name) {
        try {
            Material material = Material.valueOf(name);
            if (Tag.LEAVES.isTagged(material)) {
                leafTypes.add(material);
            }
        } catch (IllegalArgumentException ignored) {
            // The server version does not provide this leaf material.
        }
    }

    private enum ScanStatus {
        TREE,
        NOT_TREE,
        TOO_LARGE
    }

    private record TreeOrigin(World world, int x, int y, int z, Material type) { }

    private record BlockPos(int x, int y, int z) { }

    private record BreakTarget(Block block, Material expectedType) { }

    private record ScanResult(ScanStatus status, List<Block> logs, List<Block> leaves) {
        private static ScanResult tree(List<Block> logs, List<Block> leaves) {
            return new ScanResult(ScanStatus.TREE, logs, leaves);
        }

        private static ScanResult notTree() {
            return new ScanResult(ScanStatus.NOT_TREE, List.of(), List.of());
        }

        private static ScanResult tooLarge() {
            return new ScanResult(ScanStatus.TOO_LARGE, List.of(), List.of());
        }
    }

    private record LeafScanResult(ScanStatus status, List<Block> leaves) {
        private static LeafScanResult tree(List<Block> leaves) {
            return new LeafScanResult(ScanStatus.TREE, leaves);
        }

        private static LeafScanResult notTree() {
            return new LeafScanResult(ScanStatus.NOT_TREE, List.of());
        }

        private static LeafScanResult tooLarge() {
            return new LeafScanResult(ScanStatus.TOO_LARGE, List.of());
        }
    }

    private final class ChopTask extends BukkitRunnable {
        private final Player player;
        private final TreeOrigin origin;
        private final List<BreakTarget> targets;
        private int index;

        private ChopTask(Player player, TreeOrigin origin, List<BreakTarget> targets) {
            this.player = player;
            this.origin = origin;
            this.targets = targets;
        }

        @Override
        public void run() {
            UUID id = player.getUniqueId();
            if (!player.isOnline() || !isEnabled(player) || player.getWorld() != origin.world()
                || player.getLocation().distanceSquared(origin.world().getBlockAt(origin.x(), origin.y(), origin.z()).getLocation()) > 256.0) {
                finish();
                return;
            }

            int processed = 0;
            while (index < targets.size() && processed < blocksPerTick) {
                BreakTarget target = targets.get(index++);
                Block block = target.block();
                processed++;
                if (!block.getWorld().isChunkLoaded(block.getX() >> 4, block.getZ() >> 4)) {
                    finish();
                    return;
                }
                if (block.getType() != target.expectedType()) {
                    continue;
                }
                if (!player.breakBlock(block)) {
                    finish();
                    return;
                }
            }

            if (index >= targets.size()) {
                finish();
            }
        }

        private void finish() {
            activePlayers.remove(player.getUniqueId());
            cancel();
        }
    }
}
