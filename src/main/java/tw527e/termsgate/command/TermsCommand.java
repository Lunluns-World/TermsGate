package tw527e.termsgate.command;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.velocitypowered.api.command.BrigadierCommand;
import com.velocitypowered.api.command.CommandManager;
import com.velocitypowered.api.command.CommandMeta;
import com.velocitypowered.api.command.CommandSource;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.slf4j.Logger;
import tw527e.termsgate.config.ConfigException;
import tw527e.termsgate.config.ConfigManager;

/** /terms（別名 /rules）指令。 */
public final class TermsCommand {

    public static final String ADMIN_PERMISSION = "termsgate.admin";

    private final ConfigManager configs;
    private final Logger logger;

    public TermsCommand(ConfigManager configs, Logger logger) {
        this.configs = configs;
        this.logger = logger;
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
                .then(BrigadierCommand.literalArgumentBuilder("reload")
                        .requires(source -> source.hasPermission(ADMIN_PERMISSION))
                        .executes(ctx -> {
                            reload(ctx.getSource());
                            return Command.SINGLE_SUCCESS;
                        }));
    }

    /** 顯示各條款目前版本與連結。條款資料在階段二接上，目前只顯示尚未載入。 */
    private void showOverview(CommandSource source) {
        source.sendMessage(configs.messages().get("terms.not_loaded"));
    }

    private void reload(CommandSource source) {
        try {
            configs.reload();
            logger.info("已重新讀取設定檔與訊息檔");
            source.sendMessage(configs.messages().get("reload.success"));
        } catch (ConfigException e) {
            logger.warn("重新讀取失敗，沿用原本的設定：{}", e.getMessage());
            source.sendMessage(configs.messages().get("reload.failed",
                    Placeholder.unparsed("error", e.getMessage())));
        }
    }
}
