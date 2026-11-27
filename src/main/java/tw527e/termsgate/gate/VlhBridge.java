package tw527e.termsgate.gate;

import com.akselglyholt.velocitylimbohandler.api.LimboController;
import com.akselglyholt.velocitylimbohandler.api.VelocityLimboApi;
import com.akselglyholt.velocitylimbohandler.api.events.PlayerEnteredLimboEvent;
import com.akselglyholt.velocitylimbohandler.api.hold.HoldLease;
import com.akselglyholt.velocitylimbohandler.api.hold.HoldReleaseStatus;
import com.akselglyholt.velocitylimbohandler.api.hold.HoldRequest;
import com.akselglyholt.velocitylimbohandler.api.hold.HoldResult;
import com.akselglyholt.velocitylimbohandler.api.hold.HoldSnapshot;
import com.akselglyholt.velocitylimbohandler.api.player.ManagedPlayerSnapshot;
import com.akselglyholt.velocitylimbohandler.api.player.RetargetStatus;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import org.slf4j.Logger;

/** 透過 VLH 2.0 Developer API 協調：待同意的玩家下 hold，同意後改目的地並放開。 */
final class VlhBridge implements LimboBridge {

    private static final HoldRequest HOLD = new HoldRequest("TermsGate：等待玩家同意條款");

    private final VelocityLimboApi api;
    private final LimboController controller;
    private final Logger logger;
    private final Consumer<Player> onEnteredLimbo;
    private final Consumer<VlhBridge> onShutdown;
    private final Map<UUID, HoldLease> leases = new ConcurrentHashMap<>();

    VlhBridge(ProxyServer proxy, Object plugin, Logger logger, Consumer<Player> onEnteredLimbo) {
        this(VelocityLimboApi.get(proxy), plugin, proxy, logger, onEnteredLimbo);
    }

    private VlhBridge(VelocityLimboApi api, Object plugin, ProxyServer proxy, Logger logger,
                      Consumer<Player> onEnteredLimbo) {
        this(api, api.controllerFor(plugin), logger, onEnteredLimbo, bridge -> {
            try {
                proxy.getEventManager().unregisterListener(plugin, bridge);
            } catch (RuntimeException ignored) {
                // 熱重載或關閉時若插件已先被反註冊，略過即可
            }
        });
    }

    VlhBridge(VelocityLimboApi api, LimboController controller, Logger logger,
              Consumer<Player> onEnteredLimbo, Consumer<VlhBridge> onShutdown) {
        this.api = api;
        this.controller = controller;
        this.logger = logger;
        this.onEnteredLimbo = onEnteredLimbo;
        this.onShutdown = onShutdown;
    }

    /** VLH 把玩家排進佇列前會等這個事件處理完，在這裡下 hold 就不會被送走。 */
    @Subscribe
    public void onEnteredLimbo(PlayerEnteredLimboEvent event) {
        onEnteredLimbo.accept(event.player());
    }

    @Override
    public boolean manages(UUID player) {
        return api.player(player).isPresent();
    }

    /** 同步執行並以 VLH 實際狀態為準，避免重複下 hold（包含熱重載殘留舊監聽器的情況）。 */
    @Override
    public synchronized boolean hold(Player player) {
        UUID uuid = player.getUniqueId();
        if (hasOwnedHold(uuid)) {
            return true;
        }
        leases.remove(uuid);
        HoldResult result = controller.holdPlayer(uuid, HOLD);
        if (result.lease().isPresent()) {
            HoldLease previous = leases.put(uuid, result.lease().get());
            if (previous != null) {
                controller.releaseHold(previous);
            }
            return true;
        }
        logger.debug("無法對 {} 下 hold：{}", player.getUsername(), result.status());
        return false;
    }

    @Override
    public boolean retarget(UUID player, String server) {
        RetargetStatus status = controller.retargetPlayer(player, server);
        if (status == RetargetStatus.SUCCESS) {
            return true;
        }
        if (status == RetargetStatus.INACTIVE_OR_UNMANAGED_PLAYER) {
            logger.debug("無法把 {} 的目的地改為 {}：{}", player, server, status);
        } else {
            logger.warn("無法把 {} 的目的地改為 {}：{}", player, server, status);
        }
        return false;
    }

    @Override
    public synchronized boolean release(UUID player) {
        boolean ready = true;
        HoldLease tracked = leases.remove(player);
        if (tracked != null) {
            HoldReleaseStatus status = controller.releaseHold(tracked);
            if (status == HoldReleaseStatus.NOT_READY) {
                logger.warn("無法釋放 {} 的 VLH hold：{}", player, status);
                ready = false;
            }
        }
        // 一併清掉 VLH 中屬於 TermsGate 的其餘 hold，避免殘留 hold 把玩家鎖在 limbo
        Optional<ManagedPlayerSnapshot> snapshot = api.player(player);
        if (snapshot.isPresent()) {
            for (HoldSnapshot hold : snapshot.get().playerHolds()) {
                if (!hold.ownerId().equals(controller.ownerId())) {
                    continue;
                }
                if (tracked != null && hold.leaseId().equals(tracked.id())) {
                    continue;
                }
                HoldReleaseStatus status = controller.releaseHold(hold.leaseId());
                if (status == HoldReleaseStatus.NOT_READY) {
                    logger.warn("無法釋放 {} 的 VLH hold（{}）：{}", player, hold.leaseId(), status);
                    ready = false;
                }
            }
        }
        return ready;
    }

    @Override
    public void forget(UUID player) {
        release(player);
    }

    @Override
    public synchronized void shutdown() {
        onShutdown.accept(this);
        leases.clear();
        controller.releaseAllHolds();
    }

    private boolean hasOwnedHold(UUID player) {
        return api.player(player)
                .map(snapshot -> snapshot.playerHolds().stream()
                        .anyMatch(hold -> hold.ownerId().equals(controller.ownerId())))
                .orElse(false);
    }
}
