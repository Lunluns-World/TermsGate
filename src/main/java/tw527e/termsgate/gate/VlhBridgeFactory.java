package tw527e.termsgate.gate;

import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import java.util.function.Consumer;
import org.slf4j.Logger;

/** 只有在 VLH 已載入時才建立 {@link VlhBridge}，否則回傳 {@link LimboBridge#NONE}。 */
public final class VlhBridgeFactory {

    private static final String VLH_ID = "velocity-limbo-handler";

    private VlhBridgeFactory() {
    }

    public static LimboBridge create(ProxyServer proxy, Object plugin, Logger logger, Consumer<Player> onEnteredLimbo) {
        if (proxy.getPluginManager().getPlugin(VLH_ID).isEmpty()) {
            logger.info("未安裝 velocity-limbo-handler，由 TermsGate 自行處理 limbo 轉送");
            return LimboBridge.NONE;
        }
        try {
            VlhBridge bridge = new VlhBridge(proxy, plugin, logger, onEnteredLimbo);
            proxy.getEventManager().register(plugin, bridge);
            logger.info("已連接 velocity-limbo-handler API");
            return bridge;
        } catch (LinkageError | RuntimeException e) {
            logger.warn("無法使用 velocity-limbo-handler API（需要 2.0.0 以上），由 TermsGate 自行處理：{}", e.toString());
            return LimboBridge.NONE;
        }
    }
}
