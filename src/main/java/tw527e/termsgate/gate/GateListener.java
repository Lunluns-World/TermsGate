package tw527e.termsgate.gate;

import com.velocitypowered.api.event.EventTask;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.player.KickedFromServerEvent;
import com.velocitypowered.api.event.player.PlayerChatEvent;
import com.velocitypowered.api.event.player.ServerPostConnectEvent;
import com.velocitypowered.api.event.player.ServerPreConnectEvent;

/** 把 Velocity 事件轉給 {@link GateService}。 */
public final class GateListener {

    private final GateService gate;

    public GateListener(GateService gate) {
        this.gate = gate;
    }

    /** 最後執行，其他插件（包括 VLH）改過的目的地也會被檢查。 */
    @Subscribe(priority = Short.MIN_VALUE)
    public EventTask onPreConnect(ServerPreConnectEvent event) {
        return gate.onPreConnect(event);
    }

    @Subscribe
    public void onPostConnect(ServerPostConnectEvent event) {
        gate.onPostConnect(event);
    }

    /** 最後執行，確保其他插件已決定是否拒絕聊天（不修改簽章聊天結果）。 */
    @Subscribe(priority = Short.MIN_VALUE)
    public void onChat(PlayerChatEvent event) {
        gate.onChat(event);
    }

    @Subscribe(priority = Short.MIN_VALUE)
    public void onKicked(KickedFromServerEvent event) {
        gate.onKicked(event);
    }

    @Subscribe
    public void onDisconnect(DisconnectEvent event) {
        gate.onDisconnect(event);
    }
}
