package tw527e.termsgate.gate;

import com.velocitypowered.api.scheduler.ScheduledTask;
import java.util.UUID;

/** 一位因未同意條款而被送進（或留在）limbo 的玩家。 */
final class LimboSession {

    final UUID uuid;
    /** 原本要去的伺服器；不知道時為 null（交給 VLH 或 Velocity 的預設順序）。 */
    volatile String destination;
    /** 已經在 limbo 中，提示與逾時已開始。 */
    volatile boolean inLimbo;
    /** 已同意所有必要條款，正在送往原本的伺服器。 */
    volatile boolean released;
    /** limbo 無法連線，這位玩家這次放行。 */
    volatile boolean limboUnreachable;

    private ScheduledTask repeatTask;
    private ScheduledTask timeoutTask;

    LimboSession(UUID uuid, String destination) {
        this.uuid = uuid;
        this.destination = destination;
    }

    synchronized boolean hasTasks() {
        return repeatTask != null;
    }

    synchronized void setTasks(ScheduledTask repeat, ScheduledTask timeout) {
        cancelTasks();
        this.repeatTask = repeat;
        this.timeoutTask = timeout;
    }

    synchronized void cancelTasks() {
        if (repeatTask != null) {
            repeatTask.cancel();
            repeatTask = null;
        }
        if (timeoutTask != null) {
            timeoutTask.cancel();
            timeoutTask = null;
        }
    }
}
