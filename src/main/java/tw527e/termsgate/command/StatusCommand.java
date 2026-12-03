package tw527e.termsgate.command;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.slf4j.Logger;
import tw527e.termsgate.config.ConfigManager;
import tw527e.termsgate.gate.StatusReport;
import tw527e.termsgate.storage.AcceptanceStore;
import tw527e.termsgate.storage.Storage;
import tw527e.termsgate.terms.TermsDates;
import tw527e.termsgate.terms.TermsRepository;

/** /terms status &lt;玩家&gt;：線上玩家直接查；離線玩家以紀錄中的名稱查 UUID；也可以直接輸入 UUID。 */
final class StatusCommand {

    private final ProxyServer proxy;
    private final ConfigManager configs;
    private final TermsRepository repository;
    private final Storage storage;
    private final Clock clock;
    private final Logger logger;

    StatusCommand(ProxyServer proxy, ConfigManager configs, TermsRepository repository, Storage storage,
                  Clock clock, Logger logger) {
        this.proxy = proxy;
        this.configs = configs;
        this.repository = repository;
        this.storage = storage;
        this.clock = clock;
        this.logger = logger;
    }

    List<String> onlineNames() {
        return proxy.getAllPlayers().stream().map(Player::getUsername).sorted().toList();
    }

    void execute(CommandSource source, String query) {
        AcceptanceStore store;
        try {
            store = storage.store();
        } catch (IllegalStateException e) {
            fail(source, e);
            return;
        }
        resolve(store, query).thenCompose(found -> {
            if (found.isEmpty()) {
                source.sendMessage(configs.messages().get("status.not_found", Placeholder.unparsed("name", query)));
                return CompletableFuture.completedFuture(null);
            }
            UUID uuid = found.get();
            String fallback = proxy.getPlayer(uuid).map(Player::getUsername).orElse(query);
            return store.history(uuid).thenAccept(history -> {
                var config = configs.config();
                StatusReport report = StatusReport.build(uuid, fallback, history, repository.snapshot(),
                        config.requiredDocuments(), TermsDates.today(clock, config.timezone()));
                source.sendMessage(StatusRenderer.render(configs.messages(), report, config.timezone()));
            });
        }).exceptionally(error -> {
            fail(source, error);
            return null;
        });
    }

    private CompletableFuture<Optional<UUID>> resolve(AcceptanceStore store, String query) {
        try {
            return CompletableFuture.completedFuture(Optional.of(UUID.fromString(query)));
        } catch (IllegalArgumentException notUuid) {
            // 不是 UUID，當作玩家名稱
        }
        Optional<Player> online = proxy.getPlayer(query);
        if (online.isPresent()) {
            return CompletableFuture.completedFuture(Optional.of(online.get().getUniqueId()));
        }
        return store.findUuidByName(query);
    }

    private void fail(CommandSource source, Throwable error) {
        String message = Storage.rootMessage(error);
        logger.warn("查詢同意紀錄失敗：{}", message);
        source.sendMessage(configs.messages().get("status.failed", Placeholder.unparsed("error", message)));
    }
}
