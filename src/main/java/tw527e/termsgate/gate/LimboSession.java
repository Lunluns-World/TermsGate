package tw527e.termsgate.gate;

import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.scheduler.ScheduledTask;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

/** 一位因未同意條款而被送進（或留在）limbo 的玩家連線。 */
final class LimboSession {

    final UUID uuid;
    /** 對應的實際連線實例，避免同 UUID 重登後舊連線回呼污染新連線。 */
    final Player owner;
    /** 進入隔離時所對應的 limbo 伺服器名稱（供 reload 改名或停用 limbo 時比對）。 */
    volatile String limboServerName;
    /** 原本要去的伺服器；不知道時為 null（交給 VLH 或 Velocity 的預設順序）。 */
    volatile String destination;
    /** 已經在 limbo 中，提示與逾時已開始。 */
    volatile boolean inLimbo;
    /** 已同意所有必要條款，正在送往原本的伺服器。 */
    volatile boolean released;
    /** limbo 連線故障時的單次放行目標（由 onKicked 原子設定、onPreConnect 原子消費）。 */
    final AtomicReference<String> bypassTarget = new AtomicReference<>();
    /** 進入 limbo 開始倒數的時間（epoch 毫秒）與逾時分鐘數（用於 BossBar 倒數進度）。 */
    volatile long enteredAtMillis;
    volatile int timeoutMinutes;

    private ScheduledTask repeatTask;
    private ScheduledTask timeoutTask;
    private ScheduledTask hudTask;

    LimboSession(Player owner, String limboServerName, String destination) {
        this.uuid = owner.getUniqueId();
        this.owner = owner;
        this.limboServerName = limboServerName;
        this.destination = destination;
    }

    synchronized boolean hasTasks() {
        return repeatTask != null;
    }

    synchronized void setTasks(ScheduledTask repeat, ScheduledTask timeout, ScheduledTask hud) {
        cancelTasks();
        this.repeatTask = repeat;
        this.timeoutTask = timeout;
        this.hudTask = hud;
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
        if (hudTask != null) {
            hudTask.cancel();
            hudTask = null;
        }
    }

    /** 計算 limbo 剩餘時間比例（0.0f 到 1.0f）。 */
    float remainingProgress(long nowMillis) {
        long totalMillis = timeoutMinutes * 60_000L;
        if (totalMillis <= 0 || enteredAtMillis <= 0) {
            return 1.0f;
        }
        long elapsed = Math.max(0L, nowMillis - enteredAtMillis);
        return Math.clamp(1.0f - ((float) elapsed / (float) totalMillis), 0.0f, 1.0f);
    }
}
