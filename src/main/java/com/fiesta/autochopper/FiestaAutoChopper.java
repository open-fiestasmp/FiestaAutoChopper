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
    private int maxHorizontalRadius;
    private int maxVerticalRadius;
    private int logsPerTick;
    private int leafCheckRadius;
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
        maxHorizontalRadius = bounded("max-horizontal-radius", 24, 4, 48);
        maxVerticalRadius = bounded("max-vertical-radius", 48, 8, 96);
        logsPerTick = bounded("logs-per-tick", 12, 1, 32);
        leafCheckRadius = bounded("leaf-check-radius", 4, 1, 6);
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
        if (scan.status() != ScanStatus.TREE || scan.logs().isEmpty()) {
            activePlayers.remove(id);
            return;
        }

        List<Block> logs = new ArrayList<>(scan.logs());
        logs.sort(Comparator.comparingInt(Block::getY).reversed()
            .thenComparingInt(Block::getX)
            .thenComparingInt(Block::getZ));
        new ChopTask(player, origin, origin.type(), logs).runTaskTimer(this, 1L, 1L);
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

        if (incomplete || found.isEmpty()) {
            return ScanResult.notTree();
        }
        if (requireNaturalSoilRoot && !hasNaturalRoot(world, found, virtualOrigin)) {
            return ScanResult.notTree();
        }
        if (requireNaturalLeaves && !hasNaturalLeaves(world, found, virtualOrigin)) {
            return ScanResult.notTree();
        }

        List<Block> logs = found.stream()
            .map(pos -> world.getBlockAt(pos.x(), pos.y(), pos.z()))
            .toList();
        return ScanResult.tree(logs);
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

    private boolean hasNaturalLeaves(World world, Set<BlockPos> logs, BlockPos origin) {
        int minX = origin.x();
        int minY = origin.y();
        int minZ = origin.z();
        int maxX = origin.x();
        int maxY = origin.y();
        int maxZ = origin.z();
        for (BlockPos pos : logs) {
            minX = Math.min(minX, pos.x());
            minY = Math.min(minY, pos.y());
            minZ = Math.min(minZ, pos.z());
            maxX = Math.max(maxX, pos.x());
            maxY = Math.max(maxY, pos.y());
            maxZ = Math.max(maxZ, pos.z());
        }

        minX -= leafCheckRadius;
        minY = Math.max(world.getMinHeight(), minY - leafCheckRadius);
        minZ -= leafCheckRadius;
        maxX += leafCheckRadius;
        maxY = Math.min(world.getMaxHeight() - 1, maxY + leafCheckRadius);
        maxZ += leafCheckRadius;
        long volume = (long) (maxX - minX + 1) * (maxY - minY + 1) * (maxZ - minZ + 1);
        if (volume > 50_000L) {
            return false;
        }

        for (int chunkX = minX >> 4; chunkX <= maxX >> 4; chunkX++) {
            for (int chunkZ = minZ >> 4; chunkZ <= maxZ >> 4; chunkZ++) {
                if (!world.isChunkLoaded(chunkX, chunkZ)) {
                    return false;
                }
            }
        }

        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                for (int y = minY; y <= maxY; y++) {
                    Block block = world.getBlockAt(x, y, z);
                    if (Tag.LEAVES.isTagged(block.getType())
                        && block.getBlockData() instanceof Leaves leaves
                        && !leaves.isPersistent()
                        && leaves.getDistance() <= 6) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private enum ScanStatus {
        TREE,
        NOT_TREE,
        TOO_LARGE
    }

    private record TreeOrigin(World world, int x, int y, int z, Material type) { }

    private record BlockPos(int x, int y, int z) { }

    private record ScanResult(ScanStatus status, List<Block> logs) {
        private static ScanResult tree(List<Block> logs) {
            return new ScanResult(ScanStatus.TREE, logs);
        }

        private static ScanResult notTree() {
            return new ScanResult(ScanStatus.NOT_TREE, List.of());
        }

        private static ScanResult tooLarge() {
            return new ScanResult(ScanStatus.TOO_LARGE, List.of());
        }
    }

    private final class ChopTask extends BukkitRunnable {
        private final Player player;
        private final TreeOrigin origin;
        private final Material expectedType;
        private final List<Block> logs;
        private int index;

        private ChopTask(Player player, TreeOrigin origin, Material expectedType, List<Block> logs) {
            this.player = player;
            this.origin = origin;
            this.expectedType = expectedType;
            this.logs = logs;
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
            while (index < logs.size() && processed < logsPerTick) {
                Block block = logs.get(index++);
                processed++;
                if (!block.getWorld().isChunkLoaded(block.getX() >> 4, block.getZ() >> 4)) {
                    finish();
                    return;
                }
                if (block.getType() != expectedType) {
                    continue;
                }
                if (!player.breakBlock(block)) {
                    finish();
                    return;
                }
            }

            if (index >= logs.size()) {
                finish();
            }
        }

        private void finish() {
            activePlayers.remove(player.getUniqueId());
            cancel();
        }
    }
}
