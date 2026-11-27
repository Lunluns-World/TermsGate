package tw527e.termsgate;

import com.google.inject.Inject;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent;
import com.velocitypowered.api.plugin.Dependency;
import com.velocitypowered.api.plugin.Plugin;
import com.velocitypowered.api.plugin.annotation.DataDirectory;
import com.velocitypowered.api.proxy.ProxyServer;
import java.nio.file.Path;
import java.time.Clock;
import org.slf4j.Logger;
import tw527e.termsgate.command.TermsCommand;
import tw527e.termsgate.config.ConfigException;
import tw527e.termsgate.config.ConfigManager;
import tw527e.termsgate.config.PluginConfig;
import tw527e.termsgate.gate.GateListener;
import tw527e.termsgate.gate.GateService;
import tw527e.termsgate.gate.VlhBridgeFactory;
import tw527e.termsgate.github.GitHubClient;
import tw527e.termsgate.storage.MariaDbAcceptanceStore;
import tw527e.termsgate.storage.Storage;
import tw527e.termsgate.storage.StorageException;
import tw527e.termsgate.terms.TermsCache;
import tw527e.termsgate.terms.TermsRepository;

@Plugin(
        id = "termsgate",
        name = "TermsGate",
        version = TermsGatePlugin.VERSION,
        description = "讀取 GitHub 上的條款版本，未同意者送往 limbo 同意後才放行",
        authors = {"TW527E"},
        dependencies = {@Dependency(id = "velocity-limbo-handler", optional = true)})
public final class TermsGatePlugin {

    public static final String VERSION = "0.1.0";

    private final ProxyServer proxy;
    private final Logger logger;
    private final Path dataDirectory;
    private final ConfigManager configs;
    private final Clock clock = Clock.systemUTC();

    private TermsUpdater updater;
    private Storage storage;
    private GateService gate;
    private GateListener gateListener;

    @Inject
    public TermsGatePlugin(ProxyServer proxy, Logger logger, @DataDirectory Path dataDirectory) {
        this.proxy = proxy;
        this.logger = logger;
        this.dataDirectory = dataDirectory;
        this.configs = new ConfigManager(dataDirectory);
    }

    @Subscribe
    public void onProxyInitialize(ProxyInitializeEvent event) {
        cleanup();
        try {
            configs.reload().forEach(warning -> logger.warn("設定檔：{}", warning));
        } catch (ConfigException e) {
            logger.error("設定檔有誤，TermsGate 不會啟用：{}", e.getMessage());
            return;
        }
        PluginConfig config = configs.config();

        storage = new Storage(logger, MariaDbAcceptanceStore::new);
        applyDatabase();

        TermsRepository repository = new TermsRepository(
                new GitHubClient(VERSION), new TermsCache(dataDirectory.resolve("terms-cache.json"), logger), logger);
        repository.loadCache(config.githubRepo(), config.requiredDocuments());
        updater = new TermsUpdater(this, proxy, configs, repository);
        updater.schedule();
        updater.refreshNow();

        gate = new GateService(this, proxy, logger, configs, repository, storage, clock);
        gate.setBridge(VlhBridgeFactory.create(proxy, this, logger, gate::onEnteredVlhLimbo));
        gateListener = new GateListener(gate);
        proxy.getEventManager().register(this, gateListener);
        gate.scheduleReminders();

        new TermsCommand(configs, repository, clock, logger, () -> {
            applyDatabase();
            updater.schedule();
            gate.scheduleReminders();
            return updater.refreshNow();
        }, gate, proxy, storage).register(proxy.getCommandManager(), this);

        logger.info("TermsGate 已啟用，必要條款：{}", config.requiredDocuments());
    }

    /** 套用目前的資料庫設定；設定沒變時沿用原本的連線池。 */
    private void applyDatabase() {
        try {
            storage.apply(configs.config().database());
        } catch (StorageException e) {
            logger.warn("資料庫設定無效：{}", e.getMessage());
        }
    }

    @Subscribe
    public void onProxyShutdown(ProxyShutdownEvent event) {
        cleanup();
    }

    /** 反註冊事件監聽器並關閉排程、hold 與資料庫連線池（重複初始化或停用時皆適用）。 */
    private void cleanup() {
        if (gateListener != null) {
            try {
                proxy.getEventManager().unregisterListener(this, gateListener);
            } catch (RuntimeException ignored) {
                // 熱重載或關閉時若插件已先被反註冊，略過即可
            }
            gateListener = null;
        }
        if (updater != null) {
            updater.stop();
            updater = null;
        }
        if (gate != null) {
            gate.shutdown();
            gate = null;
        }
        if (storage != null) {
            storage.close();
            storage = null;
        }
    }
}
