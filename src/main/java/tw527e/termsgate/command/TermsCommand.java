package tw527e.termsgate.command;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.velocitypowered.api.proxy.Player;
import java.util.Optional;
import java.util.function.Consumer;
import tw527e.termsgate.gate.GateService;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.velocitypowered.api.command.BrigadierCommand;
import com.velocitypowered.api.command.CommandManager;
import com.velocitypowered.api.command.CommandMeta;
import com.velocitypowered.api.command.CommandSource;
import java.time.Clock;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.slf4j.Logger;
import tw527e.termsgate.config.ConfigException;
import tw527e.termsgate.config.ConfigManager;
import tw527e.termsgate.config.Messages;
import tw527e.termsgate.terms.RefreshResult;
import tw527e.termsgate.terms.TermsDates;
import tw527e.termsgate.terms.TermsRepository;

/** /terms（別名 /rules）指令。 */
public final class TermsCommand {

    public static final String ADMIN_PERMISSION = "termsgate.admin";

    private final ConfigManager configs;
    private final TermsRepository repository;
    private final Clock clock;
    private final Logger logger;
    /** 設定檔重新讀取後要做的事（重新排程並讀取 GitHub）。 */
    private final Supplier<CompletableFuture<RefreshResult>> afterReload;
    private final GateService gate;
    private final StatusCommand status;

    public TermsCommand(ConfigManager configs, TermsRepository repository, Clock clock, Logger logger,
                        Supplier<CompletableFuture<RefreshResult>> afterReload, GateService gate,
                        com.velocitypowered.api.proxy.ProxyServer proxy, tw527e.termsgate.storage.Storage storage) {
        this.gate = gate;
        this.status = new StatusCommand(proxy, configs, repository, storage, clock, logger);
        this.configs = configs;
        this.repository = repository;
        this.clock = clock;
        this.logger = logger;
        this.afterReload = afterReload;
    }

    public void register(CommandManager manager, Object plugin) {
        BrigadierCommand command = new BrigadierCommand(build());
        CommandMeta meta = manager.metaBuilder(command).aliases("rules").plugin(plugin).build();
        manager.register(meta, command);
    }

    private LiteralArgumentBuilder<CommandSource> build() {
        return BrigadierCommand.literalArgumentBuilder("terms")
                .executes(ctx -> {
                    showOverview(ctx.getSource());
                    return Command.SINGLE_SUCCESS;
                })
                .then(BrigadierCommand.literalArgumentBuilder("accept")
                        .executes(ctx -> asPlayer(ctx, player -> gate.accept(player, Optional.empty())))
                        .then(documentArgument()
                                .executes(ctx -> asPlayer(ctx, player -> gate.accept(player,
                                        Optional.of(StringArgumentType.getString(ctx, "document")))))))
                .then(BrigadierCommand.literalArgumentBuilder("acknowledge")
                        .then(documentArgument()
                                .executes(ctx -> asPlayer(ctx, player -> gate.acknowledge(player,
                                        StringArgumentType.getString(ctx, "document"))))))
                .then(BrigadierCommand.literalArgumentBuilder("decline")
                        .executes(ctx -> asPlayer(ctx, gate::decline)))
                .then(BrigadierCommand.literalArgumentBuilder("status")
                        .requires(source -> source.hasPermission(ADMIN_PERMISSION))
                        .then(BrigadierCommand.<String>requiredArgumentBuilder("player", StringArgumentType.word())
                                .suggests((ctx, builder) -> {
                                    status.onlineNames().forEach(builder::suggest);
                                    return builder.buildFuture();
                                })
                                .executes(ctx -> {
                                    status.execute(ctx.getSource(), StringArgumentType.getString(ctx, "player"));
                                    return Command.SINGLE_SUCCESS;
                                })))
                .then(BrigadierCommand.literalArgumentBuilder("reload")
                        .requires(source -> source.hasPermission(ADMIN_PERMISSION))
                        .executes(ctx -> {
                            reload(ctx.getSource());
                            return Command.SINGLE_SUCCESS;
                        }));
    }

    private com.mojang.brigadier.builder.RequiredArgumentBuilder<CommandSource, String> documentArgument() {
        return BrigadierCommand.<String>requiredArgumentBuilder("document", StringArgumentType.word())
                .suggests((ctx, builder) -> {
                    if (ctx.getSource() instanceof Player player) {
                        gate.promptDocuments(player).forEach(builder::suggest);
                    }
                    return builder.buildFuture();
                });
    }

    private int asPlayer(CommandContext<CommandSource> ctx, Consumer<Player> action) {
        if (ctx.getSource() instanceof Player player) {
            action.accept(player);
        } else {
            ctx.getSource().sendMessage(configs.messages().get("general.players_only"));
        }
        return Command.SINGLE_SUCCESS;
    }

    private void showOverview(CommandSource source) {
        source.sendMessage(TermsOverview.render(configs.messages(), repository.snapshot(),
                configs.config().requiredDocuments(), TermsDates.today(clock)));
    }

    private void reload(CommandSource source) {
        try {
            configs.reload().forEach(warning -> logger.warn("設定檔：{}", warning));
            logger.info("已重新讀取設定檔與訊息檔");
            source.sendMessage(configs.messages().get("reload.success"));
        } catch (ConfigException e) {
            logger.warn("重新讀取失敗，沿用原本的設定：{}", e.getMessage());
            source.sendMessage(configs.messages().get("reload.failed",
                    Placeholder.unparsed("error", e.getMessage())));
        }
        afterReload.get().thenAccept(result -> source.sendMessage(describe(configs.messages(), result)));
    }

    private static net.kyori.adventure.text.Component describe(Messages messages, RefreshResult result) {
        if (result.tag() == null) {
            return messages.get("reload.github_failed",
                    Placeholder.unparsed("error", result.failures().getOrDefault("*", "")));
        }
        if (!result.fullySucceeded()) {
            String failures = result.failures().entrySet().stream()
                    .map(e -> e.getKey() + "（" + e.getValue() + "）")
                    .collect(Collectors.joining("、"));
            return messages.get("reload.github_partial", Placeholder.unparsed("failures", failures));
        }
        return messages.get("reload.github_success", Placeholder.unparsed("tag", result.tag()));
    }
}
