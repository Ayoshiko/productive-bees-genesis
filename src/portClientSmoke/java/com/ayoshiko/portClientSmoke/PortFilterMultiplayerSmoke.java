package com.ayoshiko.portClientSmoke;

import com.ayoshiko.productivebeesgenesis.client.screen.GuiMekCentrifuge;
import com.ayoshiko.productivebeesgenesis.mek.TileEntityMekCentrifuge;
import com.ayoshiko.productivebeesgenesis.mek.ae2.Ae2InputFilter;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.DisconnectedScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.phys.BlockHitResult;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static com.ayoshiko.portClientSmoke.PortFilterFixture.ADDRESS;
import static com.ayoshiko.portClientSmoke.PortFilterFixture.LAST;
import static com.ayoshiko.portClientSmoke.PortFilterFixture.POS;
import static com.ayoshiko.portClientSmoke.PortFilterFixture.ROWS;

/** Only the dedicated -PportFilterSmoke profile creates a world and starts a second Forge client. */
final class PortFilterMultiplayerSmoke {
    private enum Stage {
        TITLE, JOIN, LISTEN, VIEWER, POSITION, MACHINE, MENU, FILL, OPEN, LARGE, LAST_PAGE, FIRST_PAGE,
        SEND, EDITS, CHECK_EDITS, CLEAR, EMPTY, SINGLE, VERIFY_SERVER, CHECK_SINGLE, FINISH, EXIT
    }

    private final Map<String, Object> evidence = new LinkedHashMap<>();
    private final int port = Integer.getInteger("genesis.smoke.filterPeerPort", 0);
    private final boolean remote = port > 0;
    private final PortFilterPeer peer = new PortFilterPeer();
    private final PortFilterPackets packets = new PortFilterPackets();
    private final PortFilterWindow gui = new PortFilterWindow();
    private Stage stage = Stage.TITLE;
    private String world;
    private long deadline;
    private long phaseDeadline;
    private int stableTicks;
    private int emptyTicks;
    private CompletableFuture<Integer> listener;
    private CompletableFuture<Void> pending;

    boolean advance(Minecraft client, Map<String, Object> report) throws IOException {
        if (stage == Stage.TITLE) {
            if (!(client.screen instanceof TitleScreen) || client.getOverlay() != null) return false;
            report.put("filterMultiplayer", evidence);
            start(client);
            return false;
        }
        if (client.screen instanceof DisconnectedScreen disconnected) {
            throw new AssertionError("Disconnected at " + stage + ": " + disconnected.getNarrationMessage().getString());
        }
        check(Util.getMillis() < deadline && Util.getMillis() < phaseDeadline, "Timed out at " + stage + " " + evidence);
        if (remote) packets.verify(evidence);
        else if (peer.finished(evidence)) {
            check(stage == Stage.EXIT, "Viewer finished too early at " + stage);
            return complete();
        }
        if (pending != null) {
            if (!pending.isDone()) return false;
            pending.join();
            if (stage == Stage.OPEN) evidence.put("serverRows", ROWS);
            if (stage == Stage.CHECK_SINGLE) evidence.put("serverVerifiedAddition", true);
            pending = null;
        }
        if (client.player == null || client.level == null || client.getConnection() == null || client.getOverlay() != null) {
            check(stage == Stage.JOIN, "Lost world at " + stage);
            return false;
        }
        MinecraftServer server = client.getSingleplayerServer();
        switch (stage) {
            case JOIN -> {
                if (client.screen != null) return false;
                var connection = client.getConnection().getConnection();
                check(connection.isMemoryConnection() != remote && (server == null) == remote, "Wrong connection kind");
                evidence.put("tcp", remote);
                if (remote) {
                    check(connection.getRemoteAddress() instanceof InetSocketAddress target
                            && target.getAddress().isLoopbackAddress() && target.getPort() == port, "Wrong TCP endpoint");
                    packets.observe(connection);
                    peer.mark("viewer-connected");
                    next(Stage.MACHINE);
                } else {
                    listener = server.submit(() -> PortFilterFixture.prepare(server, world));
                    next(Stage.LISTEN);
                }
            }
            case LISTEN -> {
                if (!listener.isDone()) return false;
                peer.start(listener.join(), evidence);
                next(Stage.VIEWER);
            }
            case VIEWER -> {
                if (!peer.marked("viewer-connected")) return false;
                pending = server.submit(() -> PortFilterFixture.positionViewer(server));
                next(Stage.POSITION);
            }
            case POSITION -> {
                evidence.put("players", 2);
                next(Stage.MACHINE);
            }
            case MACHINE -> {
                if (client.screen != null || client.gameMode == null || client.player.distanceToSqr(8.5, POS.getY(),
                        remote ? 10.5 : 6.5) > 0.05 || !(client.level.getBlockEntity(POS) instanceof TileEntityMekCentrifuge)) {
                    stableTicks = 0;
                    return false;
                }
                // Wait for the teleport acknowledgement and any position correction before one real click.
                if (++stableTicks < 5) return false;
                var face = remote ? Direction.SOUTH : Direction.NORTH;
                var hit = new BlockHitResult(POS.getCenter().relative(face, 0.5), face, POS, false);
                var result = client.gameMode.useItemOn(client.player, InteractionHand.MAIN_HAND, hit);
                evidence.put("machineInteraction", result.name());
                next(Stage.MENU);
            }
            case MENU -> {
                if (!(client.screen instanceof GuiMekCentrifuge machine)) return false;
                evidence.put("menuId", machine.getMenu().containerId);
                if (remote) peer.mark("viewer-menu");
                next(Stage.FILL);
            }
            case FILL -> {
                if (!remote) {
                    if (!peer.marked("viewer-menu")) return false;
                    pending = server.submit(() -> PortFilterFixture.fill(server));
                }
                next(Stage.OPEN);
            }
            case OPEN -> {
                if (remote) {
                    if (!peer.marked("machine-ready")) return false;
                } else {
                    peer.mark("machine-ready");
                }
                gui.open((GuiMekCentrifuge) client.screen);
                next(Stage.LARGE);
            }
            case EXIT -> { /* Host stays connected until the peer's fresh JSON and exit status are verified. */ }
            default -> { return advanceMenu(client, server, gui.filter(client)); }
        }
        return false;
    }

    private void start(Minecraft client) throws IOException {
        check(Boolean.getBoolean("genesis.smoke.filters") && client.level == null && client.getConnection() == null
                && !client.hasSingleplayerServer(), "Expected a fresh filter smoke session");
        peer.initialize(client, remote);
        evidence.put("player", client.getUser().getName());
        evidence.put("guiScale", client.getWindow().getGuiScale());
        evidence.put("framebuffer", client.getWindow().getWidth() + "x" + client.getWindow().getHeight());
        evidence.put("language", client.getLanguageManager().getSelected());
        client.options.pauseOnLostFocus = false;
        client.options.hideGui = false;
        deadline = Util.getMillis() + (remote ? 90_000L : 200_000L);
        next(Stage.JOIN);
        if (remote) {
            var data = new ServerData("Filter smoke", ADDRESS + ":" + port, false);
            ConnectScreen.startConnecting(client.screen, client, new ServerAddress(ADDRESS, port), data, false);
        } else {
            world = "genesis-filters-" + UUID.randomUUID();
            evidence.put("world", world);
            check(!client.getLevelSource().levelExists(world), "Refusing to reuse world " + world);
            var settings = new LevelSettings(world, GameType.CREATIVE, false, Difficulty.PEACEFUL, false,
                    new GameRules(), WorldDataConfiguration.DEFAULT);
            client.createWorldOpenFlows().createFreshLevel(world, settings, new WorldOptions(20261226L, false, false),
                    access -> access.registryOrThrow(Registries.WORLD_PRESET).getOrThrow(WorldPresets.FLAT)
                            .createWorldDimensions());
            check(client.hasSingleplayerServer(), "Flat world creation failed");
        }
    }

    private boolean advanceMenu(Minecraft client, MinecraftServer server, Ae2InputFilter filter) throws IOException {
        int count = filter.getNonEmptyEntries().size();
        evidence.put("visibleRows", count);
        check(count == 0 || count == ROWS || (stage.ordinal() >= Stage.SINGLE.ordinal() && count == 1),
                "Partially applied snapshot of " + count + " entries at " + stage);
        switch (stage) {
            case LARGE -> {
                if (count == 0 || !gui.atFirstPage()) return false;
                PortFilterFixture.verifyLarge(filter, client.level.registryAccess(), false, true);
                evidence.put("verifiedRows", count);
                gui.control("◀");
                next(Stage.LAST_PAGE);
            }
            case LAST_PAGE -> {
                if (!gui.atLastPage() || ++stableTicks < 5) return false;
                gui.capture(client, "filter-last-page");
                evidence.put("lastSlot", LAST);
                gui.control("▶");
                next(Stage.FIRST_PAGE);
            }
            case FIRST_PAGE -> {
                if (!gui.atFirstPage() || ++stableTicks < 5) return false;
                gui.capture(client, "filter-first-page");
                gui.checkGlobalGear();
                evidence.put("globalGearOpened", true);
                if (remote) gui.control("◀");
                peer.mark(remote ? "viewer-ready" : "host-ready");
                next(Stage.SEND);
            }
            case SEND -> {
                if (!peer.marked(remote ? "host-ready" : "viewer-ready")) return false;
                if (remote && !gui.atLastPage()) return false;
                gui.editAmount(remote ? 15 : 0, remote ? ROWS : 1,
                        remote ? PortFilterFixture.VIEWER_AMOUNT : PortFilterFixture.HOST_AMOUNT);
                evidence.put("slotGearEdited", remote ? LAST : 0);
                if (remote) gui.control("▶");
                next(Stage.EDITS);
            }
            case EDITS -> {
                if (filter.getDirectAmountAt(0) != PortFilterFixture.HOST_AMOUNT
                        || filter.getDirectAmountAt(LAST) != PortFilterFixture.VIEWER_AMOUNT) return false;
                PortFilterFixture.verifyLarge(filter, client.level.registryAccess(), true, true);
                evidence.put("firstAmount", filter.getDirectAmountAt(0));
                evidence.put("lastAmount", filter.getDirectAmountAt(LAST));
                if (remote) peer.mark("viewer-edits");
                next(Stage.CHECK_EDITS);
            }
            case CHECK_EDITS -> {
                if (!remote) {
                    if (!peer.marked("viewer-edits")) return false;
                    pending = server.submit(() -> PortFilterFixture.verifyEdits(server));
                }
                next(Stage.CLEAR);
            }
            case CLEAR -> {
                if (!remote) gui.control("C");
                next(Stage.EMPTY);
            }
            case EMPTY -> {
                if (count != 0 || !gui.empty()) return false;
                check(PortFilterFixture.hasSettings(filter), "Clear lost global settings");
                evidence.put("emptySettings", true);
                evidence.put("cleared", true);
                if (!remote) peer.mark("host-cleared");
                next(Stage.SINGLE);
            }
            case SINGLE -> {
                if (remote) {
                    if (!peer.marked("host-cleared") || ++stableTicks < 15) return false;
                    gui.addEntry();
                }
                next(remote ? Stage.CHECK_SINGLE : Stage.VERIFY_SERVER);
            }
            case VERIFY_SERVER -> {
                if (!peer.marked("viewer-verified")) return false;
                pending = server.submit(() -> PortFilterFixture.verifyNewEntry(server));
                next(Stage.CHECK_SINGLE);
            }
            case CHECK_SINGLE -> {
                if (!remote && count == 0 && ++emptyTicks == 100) {
                    gui.capture(client, "filter-stale");
                    throw new AssertionError("Server and TCP player have the first new entry, but the original host window is still empty after 100 ticks");
                }
                if (count != 1 || !gui.newEntryVisible() || ++stableTicks < 5) return false;
                PortFilterFixture.verifyNewEntry(filter, client.level.registryAccess());
                evidence.put("firstAdditionAfterClear", PortFilterFixture.NEW_SLOT);
                if (!remote) evidence.put("emptyTicksAfterServerVerified", emptyTicks);
                gui.capture(client, "filter-repopulated");
                if (remote) peer.mark("viewer-verified");
                next(Stage.FINISH);
            }
            case FINISH -> {
                if (remote) {
                    if (!peer.marked("host-verified")) return false;
                    check((int) evidence.get("snapshots") >= 2, "Expected original and edited multipart snapshots over TCP");
                    return complete();
                }
                peer.mark("host-verified");
                next(Stage.EXIT);
            }
            default -> throw new AssertionError("Unexpected menu phase " + stage);
        }
        return false;
    }

    private void next(Stage next) {
        stage = next;
        evidence.put("stage", stage.name());
        phaseDeadline = Util.getMillis() + (stage == Stage.JOIN || stage == Stage.VIEWER ? 120_000L : 25_000L);
        stableTicks = 0;
        System.out.println("PBG_FILTER_SMOKE " + evidence.get("player") + " " + stage);
    }

    private boolean complete() {
        evidence.put("stage", "complete");
        return true;
    }

    void close() {
        peer.close();
    }

    static void check(boolean condition, String reason) {
        if (!condition) throw new AssertionError(reason);
    }
}
