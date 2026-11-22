package tw527e.termsgate;

import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.scheduler.ScheduledTask;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import tw527e.termsgate.config.ConfigManager;
import tw527e.termsgate.config.PluginConfig;
import tw527e.termsgate.terms.RefreshResult;
import tw527e.termsgate.terms.TermsRepository;

/** 每 check_interval_minutes 分鐘重新讀取一次 GitHub。 */
final class TermsUpdater {

    private final Object plugin;
    private final ProxyServer proxy;
    private final ConfigManager configs;
    private final TermsRepository repository;

    private ScheduledTask task;
    private int scheduledInterval;

    TermsUpdater(Object plugin, ProxyServer proxy, ConfigManager configs, TermsRepository repository) {
        this.plugin = plugin;
        this.proxy = proxy;
        this.configs = configs;
        this.repository = repository;
    }

    /** 依目前設定排程；間隔沒變就保留原本的排程。 */
    synchronized void schedule() {
        int interval = configs.config().checkIntervalMinutes();
        if (task != null && interval == scheduledInterval) {
            return;
        }
        if (task != null) {
            task.cancel();
        }
        scheduledInterval = interval;
        task = proxy.getScheduler()
                .buildTask(plugin, this::refreshNow)
                .delay(interval, TimeUnit.MINUTES)
                .repeat(interval, TimeUnit.MINUTES)
                .schedule();
    }

    CompletableFuture<RefreshResult> refreshNow() {
        PluginConfig config = configs.config();
        return repository.refresh(config.githubRepo(), config.requiredDocuments());
    }

    synchronized void stop() {
        if (task != null) {
            task.cancel();
            task = null;
        }
    }
}
