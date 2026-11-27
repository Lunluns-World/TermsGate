package tw527e.termsgate.gate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.akselglyholt.velocitylimbohandler.api.LimboController;
import com.akselglyholt.velocitylimbohandler.api.VelocityLimboApi;
import com.akselglyholt.velocitylimbohandler.api.entry.EnterRequest;
import com.akselglyholt.velocitylimbohandler.api.entry.EnterResult;
import com.akselglyholt.velocitylimbohandler.api.entry.EnterStatus;
import com.akselglyholt.velocitylimbohandler.api.hold.HoldLease;
import com.akselglyholt.velocitylimbohandler.api.hold.HoldReleaseStatus;
import com.akselglyholt.velocitylimbohandler.api.hold.HoldRequest;
import com.akselglyholt.velocitylimbohandler.api.hold.HoldResult;
import com.akselglyholt.velocitylimbohandler.api.hold.HoldSnapshot;
import com.akselglyholt.velocitylimbohandler.api.hold.HoldStatus;
import com.akselglyholt.velocitylimbohandler.api.hold.HoldTarget;
import com.akselglyholt.velocitylimbohandler.api.hold.ReleaseAllHoldsResult;
import com.akselglyholt.velocitylimbohandler.api.lifecycle.Availability;
import com.akselglyholt.velocitylimbohandler.api.lifecycle.LimboPhase;
import com.akselglyholt.velocitylimbohandler.api.player.ManagedPlayerSnapshot;
import com.akselglyholt.velocitylimbohandler.api.player.RetargetStatus;
import com.akselglyholt.velocitylimbohandler.api.queue.QueueSnapshot;
import com.akselglyholt.velocitylimbohandler.api.queue.QueueSummary;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.proxy.server.ServerInfo;
import java.lang.reflect.Proxy;
import java.net.InetSocketAddress;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

class VlhBridgeTest {

    private static final UUID PLAYER_ID = UUID.fromString("cd4a0e65-82bb-4cd7-b98f-143ba652719d");

    @Test
    void 多個VlhBridge實例不會對同一玩家重複下hold() {
        FakeVlh vlh = new FakeVlh(PLAYER_ID, "server-1");
        VlhBridge first = newBridge(vlh, b -> { });
        VlhBridge second = newBridge(vlh, b -> { });
        Player player = fakePlayer(PLAYER_ID, "Xiaoyuan3101");

        assertTrue(first.hold(player));
        assertTrue(second.hold(player));
        assertTrue(first.hold(player));

        assertEquals(1, vlh.ownedHolds("termsgate").size());
    }

    @Test
    void release會釋放所有屬於termsgate的hold並保留其他插件的hold() {
        FakeVlh vlh = new FakeVlh(PLAYER_ID, "server-1");
        // 模擬殘留的舊 hold 與其他插件（例如驗證插件）的 hold
        vlh.addHold("termsgate", "舊實例 1");
        vlh.addHold("termsgate", "舊實例 2");
        UUID otherHold = vlh.addHold("velocity-limbo-handler:authentication", "auth");

        VlhBridge bridge = newBridge(vlh, b -> { });
        assertTrue(bridge.release(PLAYER_ID));

        assertTrue(vlh.ownedHolds("termsgate").isEmpty());
        assertEquals(List.of(otherHold), vlh.ownedHolds("velocity-limbo-handler:authentication"));
    }

    @Test
    void VLH端hold已失效時會重新下hold() {
        FakeVlh vlh = new FakeVlh(PLAYER_ID, "server-1");
        VlhBridge bridge = newBridge(vlh, b -> { });
        Player player = fakePlayer(PLAYER_ID, "Xiaoyuan3101");

        assertTrue(bridge.hold(player));
        assertEquals(1, vlh.ownedHolds("termsgate").size());

        // 模擬玩家離開再重進 limbo，VLH 內部清除舊 hold
        vlh.clearHolds();
        assertTrue(bridge.hold(player));
        assertEquals(1, vlh.ownedHolds("termsgate").size());
    }

    @Test
    void VLH未就緒時release回傳false讓TermsGate自行轉送() {
        FakeVlh vlh = new FakeVlh(PLAYER_ID, "server-1");
        vlh.addHold("termsgate", "hold");
        vlh.availability = Availability.STOPPING;

        VlhBridge bridge = newBridge(vlh, b -> { });
        assertFalse(bridge.release(PLAYER_ID));
    }

    @Test
    void shutdown會反註冊並釋放所有hold() {
        FakeVlh vlh = new FakeVlh(PLAYER_ID, "server-1");
        AtomicBoolean unregistered = new AtomicBoolean();
        VlhBridge bridge = newBridge(vlh, b -> unregistered.set(true));
        Player player = fakePlayer(PLAYER_ID, "Xiaoyuan3101");

        assertTrue(bridge.hold(player));
        bridge.shutdown();

        assertTrue(unregistered.get());
        assertTrue(vlh.ownedHolds("termsgate").isEmpty());
    }

    @Test
    void 目標分流判斷優先採用改寫後的結果並於被VLH導向limbo時退回原始目標() {
        RegisteredServer server1 = fakeServer("server-1");
        RegisteredServer server2 = fakeServer("server-2");
        RegisteredServer limbo = fakeServer("limbo");

        assertEquals("server-2", GateService.resolveIntendedServer(server2, server1, "limbo"));
        assertEquals("server-2", GateService.resolveIntendedServer(server2, limbo, "limbo"));
        assertEquals("server-2", GateService.resolveIntendedServer(limbo, server2, "limbo"));
        assertNull(GateService.resolveIntendedServer(limbo, limbo, "limbo"));
    }

    private static VlhBridge newBridge(FakeVlh vlh, java.util.function.Consumer<VlhBridge> onShutdown) {
        return new VlhBridge(vlh, vlh.controller("termsgate"), LoggerFactory.getLogger(VlhBridgeTest.class),
                p -> { }, onShutdown);
    }

    private static Player fakePlayer(UUID uuid, String name) {
        return (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> uuid;
                    case "getUsername" -> name;
                    case "toString" -> name;
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    private static RegisteredServer fakeServer(String name) {
        ServerInfo info = new ServerInfo(name, InetSocketAddress.createUnresolved("127.0.0.1", 25565));
        return (RegisteredServer) Proxy.newProxyInstance(
                RegisteredServer.class.getClassLoader(), new Class<?>[]{RegisteredServer.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getServerInfo" -> info;
                    case "toString" -> name;
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    /** 簡化的記憶體 VLH API 實作，用於測試 hold／release 互動。 */
    private static final class FakeVlh implements VelocityLimboApi {

        private final UUID playerId;
        private String destination;
        private final Map<UUID, HoldSnapshot> holds = new LinkedHashMap<>();
        Availability availability = Availability.READY;

        FakeVlh(UUID playerId, String destination) {
            this.playerId = playerId;
            this.destination = destination;
        }

        UUID addHold(String ownerId, String reason) {
            UUID leaseId = UUID.randomUUID();
            holds.put(leaseId, new HoldSnapshot(leaseId, ownerId, HoldTarget.PLAYER,
                    playerId.toString(), reason, Instant.now(), Optional.empty()));
            return leaseId;
        }

        List<UUID> ownedHolds(String ownerId) {
            return holds.values().stream()
                    .filter(h -> h.ownerId().equals(ownerId))
                    .map(HoldSnapshot::leaseId)
                    .toList();
        }

        void clearHolds() {
            holds.clear();
        }

        LimboController controller(String ownerId) {
            return new LimboController() {
                @Override public String ownerId() { return ownerId; }

                @Override
                public CompletionStage<EnterResult> enterLimbo(Player player, EnterRequest request) {
                    return CompletableFuture.completedFuture(EnterResult.failed(EnterStatus.ALREADY_MANAGED));
                }

                @Override
                public HoldResult holdPlayer(UUID target, HoldRequest request) {
                    if (availability != Availability.READY) {
                        return HoldResult.failed(HoldStatus.NOT_READY);
                    }
                    if (!target.equals(playerId)) {
                        return HoldResult.failed(HoldStatus.INACTIVE_OR_UNMANAGED_PLAYER);
                    }
                    UUID leaseId = addHold(ownerId, request.reason());
                    return HoldResult.acquired(() -> leaseId);
                }

                @Override
                public HoldResult holdServer(String serverName, HoldRequest request) {
                    return HoldResult.failed(HoldStatus.INVALID_TARGET);
                }

                @Override
                public HoldReleaseStatus releaseHold(UUID leaseId) {
                    if (availability != Availability.READY) {
                        return HoldReleaseStatus.NOT_READY;
                    }
                    HoldSnapshot hold = holds.get(leaseId);
                    if (hold == null) {
                        return HoldReleaseStatus.NOT_FOUND;
                    }
                    if (!hold.ownerId().equals(ownerId)) {
                        return HoldReleaseStatus.NOT_OWNER;
                    }
                    holds.remove(leaseId);
                    return HoldReleaseStatus.RELEASED;
                }

                @Override
                public ReleaseAllHoldsResult releaseAllHolds() {
                    if (availability != Availability.READY) {
                        return ReleaseAllHoldsResult.notReady();
                    }
                    List<UUID> owned = new ArrayList<>(ownedHolds(ownerId));
                    owned.forEach(holds::remove);
                    return ReleaseAllHoldsResult.completed(owned.size());
                }

                @Override
                public RetargetStatus retargetPlayer(UUID target, String serverName) {
                    if (availability != Availability.READY) {
                        return RetargetStatus.NOT_READY;
                    }
                    if (!target.equals(playerId)) {
                        return RetargetStatus.INACTIVE_OR_UNMANAGED_PLAYER;
                    }
                    destination = serverName;
                    return RetargetStatus.SUCCESS;
                }
            };
        }

        @Override public Availability availability() { return availability; }
        @Override public LimboController controllerFor(Object plugin) { return controller("termsgate"); }

        @Override
        public Optional<ManagedPlayerSnapshot> player(UUID id) {
            if (!id.equals(playerId)) {
                return Optional.empty();
            }
            LimboPhase phase = holds.isEmpty() ? LimboPhase.WAITING : LimboPhase.HELD;
            return Optional.of(new ManagedPlayerSnapshot(playerId, "Xiaoyuan3101", phase, destination,
                    OptionalInt.empty(), Optional.empty(), Optional.empty(),
                    List.copyOf(holds.values()), List.of(), 1L));
        }

        @Override public QueueSnapshot queue(String serverName) { throw new UnsupportedOperationException(); }
        @Override public List<QueueSummary> queues() { return List.of(); }
    }
}
