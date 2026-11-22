package tw527e.termsgate.gate;

import com.velocitypowered.api.proxy.Player;
import java.util.UUID;

/**
 * 與 velocity-limbo-handler 協調的介面。VLH 未安裝時使用 {@link #NONE}。
 * 實作類別才會碰到 VLH 的 API，避免沒裝 VLH 時載入失敗。
 */
public interface LimboBridge {

    /** VLH 是否正在管理這位玩家（他在 VLH 的 limbo 中）。 */
    boolean manages(UUID player);

    /** 讓 VLH 不要送走這位玩家；回傳是否成功。 */
    boolean hold(Player player);

    /** 設定 VLH 之後要把玩家送去的伺服器。 */
    void retarget(UUID player, String server);

    /** 放開 hold，由 VLH 依佇列送走玩家。 */
    void release(UUID player);

    /** 玩家離線時清除紀錄。 */
    void forget(UUID player);

    void shutdown();

    LimboBridge NONE = new LimboBridge() {
        @Override public boolean manages(UUID player) { return false; }
        @Override public boolean hold(Player player) { return false; }
        @Override public void retarget(UUID player, String server) { }
        @Override public void release(UUID player) { }
        @Override public void forget(UUID player) { }
        @Override public void shutdown() { }
    };
}
