package tw527e.termsgate.gate;

import com.akselglyholt.velocitylimbohandler.api.LimboController;
import com.akselglyholt.velocitylimbohandler.api.VelocityLimboApi;
import com.akselglyholt.velocitylimbohandler.api.events.PlayerEnteredLimboEvent;
import com.akselglyholt.velocitylimbohandler.api.hold.HoldLease;
import com.akselglyholt.velocitylimbohandler.api.hold.HoldRequest;
import com.akselglyholt.velocitylimbohandler.api.hold.HoldResult;
import com.akselglyholt.velocitylimbohandler.api.player.RetargetStatus;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import java.util.Map;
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
    private final Map<UUID, HoldLease> leases = new ConcurrentHashMap<>();

    VlhBridge(ProxyServer proxy, Object plugin, Logger logger, Consumer<Player> onEnteredLimbo) {
        this.api = VelocityLimboApi.get(proxy);
        this.controller = api.controllerFor(plugin);
        this.logger = logger;
        this.onEnteredLimbo = onEnteredLimbo;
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

    /** 同步執行：VLH 事件與 limbo 流程可能同時呼叫，避免重複下 hold。 */
    @Override
    public synchronized boolean hold(Player player) {
        if (leases.containsKey(player.getUniqueId())) {
            return true;
        }
        HoldResult result = controller.holdPlayer(player.getUniqueId(), HOLD);
        if (result.lease().isPresent()) {
            HoldLease previous = leases.put(player.getUniqueId(), result.lease().get());
            if (previous != null) {
                controller.releaseHold(previous);
            }
            return true;
        }
        logger.debug("無法對 {} 下 hold：{}", player.getUsername(), result.status());
        return false;
    }

    @Override
    public void retarget(UUID player, String server) {
        RetargetStatus status = controller.retargetPlayer(player, server);
        if (status != RetargetStatus.SUCCESS) {
            logger.debug("無法把 {} 的目的地改為 {}：{}", player, server, status);
        }
    }

    @Override
    public synchronized void release(UUID player) {
        HoldLease lease = leases.remove(player);
        if (lease != null) {
            controller.releaseHold(lease);
        }
    }

    @Override
    public void forget(UUID player) {
        release(player);
    }

    @Override
    public void shutdown() {
        leases.clear();
        controller.releaseAllHolds();
    }
}
