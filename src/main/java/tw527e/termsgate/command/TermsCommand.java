package tw527e.termsgate.command;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.velocitypowered.api.command.BrigadierCommand;
import com.velocitypowered.api.command.CommandManager;
import com.velocitypowered.api.command.CommandMeta;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.slf4j.Logger;
import tw527e.termsgate.config.ConfigException;
import tw527e.termsgate.config.ConfigManager;
import tw527e.termsgate.config.Messages;
import tw527e.termsgate.gate.GateService;
import tw527e.termsgate.storage.Storage;
import tw527e.termsgate.terms.RefreshResult;
import tw527e.termsgate.terms.TermsDates;
import tw527e.termsgate.terms.TermsRepository;

/** /terms（以及設定的自訂別名）指令。 */
public final class TermsCommand {

    public static final String ADMIN_PERMISSION = "termsgate.admin";

    private final ConfigManager configs;
    private final TermsRepository repository;
    private final Clock clock;
    private final Logger logger;
    /** 設定檔重新讀取後要做的事（重新套用資料庫、排程、既有 session 與讀取 GitHub）。 */
    private final Supplier<CompletableFuture<RefreshResult>> afterReload;
    private final GateService gate;
    private final StatusCommand status;
    private CommandMeta registeredMeta;
    private List<String> registeredAliases = List.of();

    public TermsCommand(ConfigManager configs, TermsRepository repository, Clock clock, Logger logger,
                        Supplier<CompletableFuture<RefreshResult>> afterReload, GateService gate,
                        ProxyServer proxy, Storage storage) {
        this.gate = gate;
        this.status = new StatusCommand(proxy, configs, repository, storage, clock, logger);
        this.configs = configs;
        this.repository = repository;
        this.clock = clock;
        this.logger = logger;
        this.afterReload = afterReload;
    }

    /** 註冊 /terms 與不與既有指令衝突的自訂別名；重載時僅透過自身的 CommandMeta 解除註冊，避免誤刪他插件指令。 */
    public synchronized void register(CommandManager manager, Object plugin) {
        if (registeredMeta == null && manager.hasCommand("terms")) {
            logger.warn("主指令 /terms 已被其他插件註冊，將以 TermsGate 覆蓋註冊（建議移除衝突插件）");
        }
        List<String> desired = configs.config().commandAliases();
        List<String> safeAliases = new ArrayList<>();
        for (String alias : desired) {
            if (!registeredAliases.contains(alias) && manager.hasCommand(alias)) {
                logger.warn("指令別名 /{} 已被其他插件或系統註冊，已略過以避免覆蓋", alias);
                continue;
            }
            safeAliases.add(alias);
        }
        if (registeredMeta != null) {
            manager.unregister(registeredMeta);
            registeredMeta = null;
        }
        BrigadierCommand command = new BrigadierCommand(build());
        CommandMeta.Builder metaBuilder = manager.metaBuilder(command).plugin(plugin);
        if (!safeAliases.isEmpty()) {
            metaBuilder.aliases(safeAliases.toArray(String[]::new));
        }
        CommandMeta meta = metaBuilder.build();
        manager.register(meta, command);
        registeredMeta = meta;
        registeredAliases = List.copyOf(safeAliases);
    }

    public synchronized void unregister(CommandManager manager) {
        if (registeredMeta != null) {
            manager.unregister(registeredMeta);
            registeredMeta = null;
        }
        registeredAliases = List.of();
    }

    private LiteralArgumentBuilder<CommandSource> build() {
        return BrigadierCommand.literalArgumentBuilder("terms")
                .executes(ctx -> {
                    showOverview(ctx.getSource());
                    return Command.SINGLE_SUCCESS;
                })
                .then(BrigadierCommand.literalArgumentBuilder("accept")
                        .executes(ctx -> asPlayer(ctx, player -> gate.accept(player, Optional.empty(), Optional.empty())))
                        .then(documentArgument()
                                .executes(ctx -> asPlayer(ctx, player -> gate.accept(player,
                                        Optional.of(StringArgumentType.getString(ctx, "document")),
                                        Optional.empty())))
                                .then(BrigadierCommand.<String>requiredArgumentBuilder("token", StringArgumentType.word())
                                        .executes(ctx -> asPlayer(ctx, player -> gate.accept(player,
                                                Optional.of(StringArgumentType.getString(ctx, "document")),
                                                Optional.of(StringArgumentType.getString(ctx, "token"))))))))
                .then(BrigadierCommand.literalArgumentBuilder("acknowledge")
                        .then(documentArgument()
                                .executes(ctx -> asPlayer(ctx, player -> gate.acknowledge(player,
                                        StringArgumentType.getString(ctx, "document"),
                                        Optional.empty())))
                                .then(BrigadierCommand.<String>requiredArgumentBuilder("token", StringArgumentType.word())
                                        .executes(ctx -> asPlayer(ctx, player -> gate.acknowledge(player,
                                                StringArgumentType.getString(ctx, "document"),
                                                Optional.of(StringArgumentType.getString(ctx, "token"))))))))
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

    private RequiredArgumentBuilder<CommandSource, String> documentArgument() {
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
        var config = configs.config();
        source.sendMessage(TermsOverview.render(configs.messages(), repository.snapshot(),
                config.requiredDocuments(), TermsDates.today(clock, config.timezone()), config.github().webBaseUrl()));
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

    private static Component describe(Messages messages, RefreshResult result) {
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
