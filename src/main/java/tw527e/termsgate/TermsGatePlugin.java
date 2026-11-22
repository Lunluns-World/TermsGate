package tw527e.termsgate;

import com.google.inject.Inject;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.plugin.Plugin;
import com.velocitypowered.api.plugin.annotation.DataDirectory;
import com.velocitypowered.api.proxy.ProxyServer;
import java.nio.file.Path;
import org.slf4j.Logger;
import tw527e.termsgate.command.TermsCommand;
import tw527e.termsgate.config.ConfigException;
import tw527e.termsgate.config.ConfigManager;

@Plugin(
        id = "termsgate",
        name = "TermsGate",
        version = "0.1.0",
        description = "讀取 GitHub 上的條款版本，未同意者送往 limbo 同意後才放行",
        authors = {"TW527E"})
public final class TermsGatePlugin {

    private final ProxyServer proxy;
    private final Logger logger;
    private final ConfigManager configs;

    @Inject
    public TermsGatePlugin(ProxyServer proxy, Logger logger, @DataDirectory Path dataDirectory) {
        this.proxy = proxy;
        this.logger = logger;
        this.configs = new ConfigManager(dataDirectory);
    }

    @Subscribe
    public void onProxyInitialize(ProxyInitializeEvent event) {
        try {
            configs.reload();
        } catch (ConfigException e) {
            logger.error("設定檔有誤，TermsGate 不會啟用：{}", e.getMessage());
            return;
        }
        new TermsCommand(configs, logger).register(proxy.getCommandManager(), this);
        logger.info("TermsGate 已啟用，必要條款：{}", configs.config().requiredDocuments());
    }
}
