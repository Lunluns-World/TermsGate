package tw527e.termsgate.gate;

import com.velocitypowered.api.event.EventTask;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.player.KickedFromServerEvent;
import com.velocitypowered.api.event.player.PlayerChatEvent;
import com.velocitypowered.api.event.player.ServerPostConnectEvent;
import com.velocitypowered.api.event.player.ServerPreConnectEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.ServerConnection;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.scheduler.ScheduledTask;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.sound.SoundStop;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.kyori.adventure.title.Title;
import org.slf4j.Logger;
import tw527e.termsgate.config.ChatAcceptConfig;
import tw527e.termsgate.config.ConfigManager;
import tw527e.termsgate.config.Messages;
import tw527e.termsgate.config.NotificationConfig;
import tw527e.termsgate.config.PluginConfig;
import tw527e.termsgate.storage.AcceptanceMethod;
import tw527e.termsgate.storage.AcceptanceRecord;
import tw527e.termsgate.storage.Storage;
import tw527e.termsgate.terms.TermsDates;
import tw527e.termsgate.terms.TermsRepository;
import tw527e.termsgate.terms.TermsVersion;

/**
 * 玩家流程：送往 limbo、提示、同意／拒絕、逾時，以及確保未同意的玩家不會進入 limbo 以外的伺服器。
 * 所有記憶體狀態皆綁定實際的 {@link Player} 連線實例、設定世代與 {@link Storage} 連線池世代，
 * 避免同 UUID 重登或重載造成的交叉污染。
 */
public final class GateService {

    /** 遮罩 IPv4、方括號 IPv6 與裸 IPv6（含可選埠號）。 */
    private static final Pattern IP_PATTERN = Pattern.compile(
            "(?:\\d{1,3}\\.){3}\\d{1,3}(?::\\d{1,5})?"
                    + "|\\[[0-9a-fA-F:]+\\](?::\\d{1,5})?"
                    + "|(?<![0-9a-fA-F:])(?:[0-9a-fA-F]{0,4}:){2,7}[0-9a-fA-F]{0,4}(?![0-9a-fA-F:])");

    private static final int MAX_TRACKED_SOUNDS = 8;

    private record VersionEntry(Player owner, long storageGen, Map<String, String> versions) {
    }

    private record PromptEntry(Player owner, Prompt prompt) {
    }

    private record HudState(Player owner, BossBar bossBar, Set<Key> playedSounds) {
    }

    private record PingCache(String server, long atMillis, boolean ok) {
    }

    private final Object plugin;
    private final ProxyServer proxy;
    private final Logger logger;
    private final ConfigManager configs;
    private final TermsRepository repository;
    private final Storage storage;
    private final Clock clock;

    private volatile LimboBridge bridge = LimboBridge.NONE;
    private final AtomicLong configGen = new AtomicLong();

    /** 線上玩家各條款的最大版本（綁定連線實例與 Storage 世代）。 */
    private final Map<UUID, VersionEntry> versions = new ConcurrentHashMap<>();
    /** 目前顯示給玩家的提示（綁定連線實例，accept 時比對用）。 */
    private final Map<UUID, PromptEntry> prompts = new ConcurrentHashMap<>();
    private final Map<UUID, LimboSession> sessions = new ConcurrentHashMap<>();
    private final Map<UUID, HudState> huds = new ConcurrentHashMap<>();
    /** 每位玩家同時只允許一筆進行中的同意寫入，避免重複送出與交錯覆蓋。 */
    private final Map<UUID, Player> recording = new ConcurrentHashMap<>();

    private ScheduledTask reminderTask;
    private int reminderInterval;

    private volatile PingCache pingCache;

    public GateService(Object plugin, ProxyServer proxy, Logger logger, ConfigManager configs,
                       TermsRepository repository, Storage storage, Clock clock) {
        this.plugin = plugin;
        this.proxy = proxy;
        this.logger = logger;
        this.configs = configs;
        this.repository = repository;
        this.storage = storage;
        this.clock = clock;
    }

    public void setBridge(LimboBridge bridge) {
        this.bridge = bridge;
    }

    // ---------------------------------------------------------------- 狀態與判斷

    private PluginConfig config() {
        return configs.config();
    }

    private Messages messages() {
        return configs.messages();
    }

    /** 確認此 Player 實例仍為該 UUID 目前在線且未被新連線取代的實例。 */
    private boolean isCurrentConnection(Player player) {
        return player.isActive()
                && proxy.getPlayer(player.getUniqueId()).map(live -> live == player).orElse(false);
    }

    private Optional<Prompt> currentPrompt(Player player) {
        PromptEntry entry = prompts.get(player.getUniqueId());
        return (entry != null && entry.owner() == player) ? Optional.of(entry.prompt()) : Optional.empty();
    }

    private Optional<Map<String, String>> cachedVersions(Player player) {
        long gen = storage.generation();
        VersionEntry entry = versions.get(player.getUniqueId());
        if (entry != null && entry.owner() == player && entry.storageGen() == gen) {
            return Optional.of(Map.copyOf(entry.versions()));
        }
        return Optional.empty();
    }

    /** 取得玩家紀錄；資料庫讀取失敗時為空（依 fail_open 處理）。 */
    CompletableFuture<Optional<Map<String, String>>> loadVersions(Player player) {
        return loadVersions(player, 0);
    }

    private CompletableFuture<Optional<Map<String, String>>> loadVersions(Player player, int attempt) {
        Storage.StoreHandle handle;
        try {
            handle = storage.current();
        } catch (IllegalStateException e) {
            return CompletableFuture.completedFuture(Optional.empty());
        }
        long gen = handle.generation();
        VersionEntry cached = versions.get(player.getUniqueId());
        if (cached != null && cached.owner() == player && cached.storageGen() == gen) {
            return CompletableFuture.completedFuture(Optional.of(Map.copyOf(cached.versions())));
        }
        return handle.store().latestVersions(player.getUniqueId()).handle((result, error) -> {
            if (error != null) {
                logger.warn("無法讀取 {} 的同意紀錄（fail_open={}）：{}",
                        player.getUsername(), config().failOpen(), Storage.rootMessage(error));
                return null;
            }
            return result;
        }).thenCompose(result -> {
            if (storage.generation() != gen) {
                // 查詢期間資料庫已切換：捨棄舊池結果並重查新池一次
                if (attempt < 1 && isCurrentConnection(player)) {
                    return loadVersions(player, attempt + 1);
                }
                return CompletableFuture.completedFuture(Optional.empty());
            }
            if (result == null) {
                return CompletableFuture.completedFuture(Optional.empty());
            }
            Map<String, String> merged = new ConcurrentHashMap<>(result);
            versions.compute(player.getUniqueId(), (uuid, old) -> {
                if (!isCurrentConnection(player) || storage.generation() != gen) {
                    return old;
                }
                if (old != null && old.owner() == player && old.storageGen() == gen) {
                    // 保護同連線剛寫入的較新版本，避免晚回來的並行讀取覆蓋
                    for (Map.Entry<String, String> e : old.versions().entrySet()) {
                        merged.merge(e.getKey(), e.getValue(),
                                (a, b) -> TermsVersion.compare(a, b) >= 0 ? a : b);
                    }
                }
                return new VersionEntry(player, gen, merged);
            });
            return CompletableFuture.completedFuture(Optional.of(Map.copyOf(merged)));
        });
    }

    private Evaluation evaluate(Optional<Map<String, String>> playerVersions) {
        PluginConfig config = config();
        return GateEvaluator.evaluate(repository.snapshot(), config.requiredDocuments(), playerVersions,
                config.failOpen(), TermsDates.today(clock, config.timezone()));
    }

    private boolean isLimbo(RegisteredServer server) {
        PluginConfig config = config();
        return config.hasLimbo() && server.getServerInfo().getName().equalsIgnoreCase(config.limboServer());
    }

    private boolean isLimboServer(RegisteredServer server, LimboSession session) {
        if (isLimbo(server)) {
            return true;
        }
        String sessionLimbo = session == null ? null : session.limboServerName;
        return sessionLimbo != null && !sessionLimbo.isBlank()
                && server.getServerInfo().getName().equalsIgnoreCase(sessionLimbo);
    }

    private boolean isInLimbo(Player player) {
        return player.getCurrentServer().map(ServerConnection::getServer).map(this::isLimbo).orElse(false);
    }

    private Optional<RegisteredServer> limbo() {
        PluginConfig config = config();
        return config.hasLimbo() ? proxy.getServer(config.limboServer()) : Optional.empty();
    }

    /** limbo 是否可以連線（以單一不可變物件快取，避免多欄位競態）。 */
    private CompletableFuture<Boolean> limboReachable(RegisteredServer limbo) {
        PluginConfig config = config();
        String serverName = limbo.getServerInfo().getName();
        long cacheMillis = config.limboPingCacheSeconds() * 1_000L;
        long now = System.currentTimeMillis();
        PingCache cached = pingCache;
        if (cacheMillis > 0 && cached != null && serverName.equalsIgnoreCase(cached.server())
                && now - cached.atMillis() < cacheMillis) {
            return CompletableFuture.completedFuture(cached.ok());
        }
        return limbo.ping().orTimeout(config.limboPingTimeoutSeconds(), TimeUnit.SECONDS).handle((ping, error) -> {
            boolean ok = error == null;
            pingCache = new PingCache(serverName, System.currentTimeMillis(), ok);
            return ok;
        });
    }

    private Optional<RegisteredServer> fallbackTarget(LimboSession session) {
        String sessionLimbo = session == null ? null : session.limboServerName;
        String configuredLimbo = config().limboServer();
        return Optional.ofNullable(session == null ? null : session.destination)
                .flatMap(proxy::getServer)
                .filter(server -> !matchesLimboName(server, configuredLimbo, sessionLimbo))
                .or(() -> proxy.getConfiguration().getAttemptConnectionOrder().stream()
                        .filter(name -> !name.equalsIgnoreCase(configuredLimbo)
                                && (sessionLimbo == null || !name.equalsIgnoreCase(sessionLimbo)))
                        .findFirst()
                        .flatMap(proxy::getServer));
    }

    private static boolean matchesLimboName(RegisteredServer server, String configuredLimbo, String sessionLimbo) {
        String name = server.getServerInfo().getName();
        return (configuredLimbo != null && !configuredLimbo.isBlank() && name.equalsIgnoreCase(configuredLimbo))
                || (sessionLimbo != null && !sessionLimbo.isBlank() && name.equalsIgnoreCase(sessionLimbo));
    }

    /** 清理日誌用外部文字：移除控制字元、遮罩 IPv4／IPv6 位址並限制長度。 */
    static String sanitizeLogText(String raw) {
        if (raw == null || raw.isBlank()) {
            return "連線失敗";
        }
        String cleaned = raw.replaceAll("\\x1B\\[[;\\d]*[ -/]*[@-~]", "")
                .replaceAll("[\\p{Cntrl}]+", " ")
                .trim();
        cleaned = IP_PATTERN.matcher(cleaned).replaceAll("<redacted-ip>");
        if (cleaned.length() > 200) {
            cleaned = cleaned.substring(0, 200) + "...";
        }
        return cleaned.isEmpty() ? "連線失敗" : cleaned;
    }

    // ---------------------------------------------------------------- 重載與資料庫切換同步

    /** 資料庫連線池或資料表切換時呼叫：清空快取與提示並重新同步線上隔離狀態。 */
    public void onStorageChanged() {
        versions.clear();
        prompts.clear();
        reconcileActiveSessions();
    }

    /** 設定檔重載或條款快照變更時呼叫：推進設定世代、立即清理停用的 BossBar、失效過期聊天挑戰並重新檢查既有 session。 */
    public void onConfigOrTermsUpdated() {
        configGen.incrementAndGet();
        NotificationConfig notify = config().notifications();
        if (!notify.bossBarEnabled()) {
            for (UUID uuid : List.copyOf(huds.keySet())) {
                huds.computeIfPresent(uuid, (k, hud) -> {
                    if (hud.bossBar() != null && hud.owner().isActive()) {
                        hud.owner().hideBossBar(hud.bossBar());
                    }
                    return hud.playedSounds().isEmpty() ? null : new HudState(hud.owner(), null, hud.playedSounds());
                });
            }
        }
        ChatAcceptConfig chatCfg = config().chatAccept();
        prompts.replaceAll((uuid, entry) -> {
            Prompt p = entry.prompt();
            if (p.chatChallenge().isPresent() && (!chatCfg.enabled() || !p.chatChallenge().get().isValidFor(chatCfg))) {
                return new PromptEntry(entry.owner(), p.withoutChatChallenge());
            }
            return entry;
        });
        reconcileActiveSessions();
    }

    private void reconcileActiveSessions() {
        PluginConfig cfg = config();
        for (LimboSession session : List.copyOf(sessions.values())) {
            Player player = session.owner;
            if (!isCurrentConnection(player)) {
                endSession(session.uuid, player);
                continue;
            }
            if (session.released) {
                continue;
            }
            boolean limboChangedOrDisabled = !cfg.hasLimbo()
                    || (session.limboServerName != null && !session.limboServerName.equalsIgnoreCase(cfg.limboServer()));
            if (limboChangedOrDisabled) {
                Optional<RegisteredServer> currentServer = player.getCurrentServer().map(ServerConnection::getServer);
                if (currentServer.isPresent() && isLimboServer(currentServer.get(), session)) {
                    release(player, session, false);
                } else if (currentServer.isPresent()) {
                    // 已在一般遊戲分流上，直接結束舊隔離
                    endSession(session.uuid, player);
                }
                // 若玩家正處於轉往舊 limbo 的連線途中（currentServer 尚未就緒），保留 session 交由 onPostConnect 抵達後釋放
                continue;
            }
            loadVersions(player).thenAccept(loaded -> {
                if (!isCurrentConnection(player) || session.released || sessions.get(session.uuid) != session) {
                    return;
                }
                Evaluation evaluation = evaluate(loaded);
                if (evaluation.kind() == Evaluation.Kind.ALLOW) {
                    release(player, session, true);
                } else if (evaluation.kind() == Evaluation.Kind.REQUIRE_ACCEPT && session.inLimbo && isInLimbo(player)) {
                    showPrompt(player, evaluation, true);
                }
            });
        }
    }

    // ---------------------------------------------------------------- 事件

    /**
     * 所有連線（登入、切換分流、VLH 重連、被踢後轉送）都會經過這裡，
     * 以最後順序執行，保證未同意的玩家只能進入 limbo_server。
     */
    public EventTask onPreConnect(ServerPreConnectEvent event) {
        Optional<RegisteredServer> target = event.getResult().getServer();
        if (target.isEmpty()) {
            return null;
        }
        Player player = event.getPlayer();
        if (!isCurrentConnection(player)) {
            return null;
        }
        LimboSession existing = sessions.get(player.getUniqueId());
        if (existing != null && existing.owner == player) {
            String bypass = existing.bypassTarget.getAndSet(null);
            if (bypass != null) {
                // 單次 limbo 故障放行：原子消費並僅放行對應目標（若前置插件又送回壞 limbo 則改導向備援）
                if (isLimboServer(target.get(), existing)) {
                    Optional<RegisteredServer> dest = (!"*".equals(bypass) ? proxy.getServer(bypass) : Optional.<RegisteredServer>empty())
                            .filter(s -> !isLimboServer(s, existing))
                            .or(() -> isLimboServer(event.getOriginalServer(), existing)
                                    ? fallbackTarget(existing) : Optional.of(event.getOriginalServer()));
                    dest.ifPresent(s -> event.setResult(ServerPreConnectEvent.ServerResult.allowed(s)));
                    return null;
                }
                if ("*".equals(bypass) || target.get().getServerInfo().getName().equalsIgnoreCase(bypass)) {
                    return null;
                }
                // 不是原本放行目標，退回正常條款檢查
            }
        }
        String intended = config().hasLimbo()
                ? resolveIntendedServer(target.get(), event.getOriginalServer(), config().limboServer())
                : target.get().getServerInfo().getName();
        return EventTask.resumeWhenComplete(loadVersions(player).thenCompose(loaded -> {
            if (!isCurrentConnection(player)) {
                return CompletableFuture.completedFuture(null);
            }
            Evaluation evaluation = evaluate(loaded);
            switch (evaluation.kind()) {
                case ALLOW -> {
                    return CompletableFuture.completedFuture(null);
                }
                case UNVERIFIABLE -> {
                    if (isLimbo(target.get())) {
                        return CompletableFuture.completedFuture(null);
                    }
                    logger.warn("無法驗證 {} 的條款狀態（fail_open=false），拒絕連線", player.getUsername());
                    event.setResult(ServerPreConnectEvent.ServerResult.denied());
                    if (player.getCurrentServer().isEmpty()) {
                        player.disconnect(messages().get("kick.unverifiable"));
                    } else {
                        player.sendMessage(messages().get("switch.unverifiable"));
                    }
                    return CompletableFuture.completedFuture(null);
                }
                default -> {
                    if (!config().hasLimbo()) {
                        // 無 limbo 模式：放行連線，進服後由 onPostConnect 顯示條款提示
                        return CompletableFuture.completedFuture(null);
                    }
                    return routeToLimbo(event, player, target.get(), intended);
                }
            }
        }));
    }

    /**
     * 決定玩家原本要前往的伺服器：優先採用目前結果（其他插件可能已改寫目的地），
     * 若目前結果已是 limbo（例如 VLH 因佇列先改導向 limbo），再退回原始目標。
     */
    static String resolveIntendedServer(RegisteredServer target, RegisteredServer original, String limboServer) {
        String targetName = target.getServerInfo().getName();
        if (!targetName.equalsIgnoreCase(limboServer)) {
            return targetName;
        }
        String originalName = original.getServerInfo().getName();
        return originalName.equalsIgnoreCase(limboServer) ? null : originalName;
    }

    private CompletableFuture<Void> routeToLimbo(ServerPreConnectEvent event, Player player,
                                                 RegisteredServer target, String intended) {
        long cfgGen = configGen.get();
        Optional<RegisteredServer> limbo = limbo();
        if (limbo.isEmpty()) {
            logger.error("limbo_server「{}」不存在，放行未同意條款的 {}", config().limboServer(), player.getUsername());
            redirectAwayFromBrokenLimbo(event, target, intended);
            return CompletableFuture.completedFuture(null);
        }
        String limboName = limbo.get().getServerInfo().getName();
        return limboReachable(limbo.get()).thenAccept(reachable -> {
            if (!isCurrentConnection(player)) {
                return;
            }
            PluginConfig currentCfg = config();
            if (!currentCfg.hasLimbo() || !limboName.equalsIgnoreCase(currentCfg.limboServer())) {
                // ping 期間 limbo 已停用或改名：不可把玩家送進已停用／舊的 limbo
                if (target.getServerInfo().getName().equalsIgnoreCase(limboName)) {
                    redirectAwayFromBrokenLimbo(event, target, intended);
                }
                return;
            }
            if (!reachable) {
                logger.error("limbo_server「{}」無法連線，放行未同意條款的 {}", currentCfg.limboServer(), player.getUsername());
                redirectAwayFromBrokenLimbo(event, target, intended);
                return;
            }
            if (configGen.get() != cfgGen) {
                // ping 期間條款或設定更新，重新確認是否仍需進 limbo
                Optional<Map<String, String>> latestVersions = cachedVersions(player);
                if (latestVersions.isPresent() && evaluate(latestVersions).kind() == Evaluation.Kind.ALLOW) {
                    if (isLimbo(target)) {
                        redirectAwayFromBrokenLimbo(event, target, intended);
                    }
                    return;
                }
            }
            boolean alreadyInLimbo = isInLimbo(player);
            LimboSession session = sessions.compute(player.getUniqueId(), (uuid, old) -> {
                if (!isCurrentConnection(player)) {
                    return old;
                }
                if (old == null || old.owner != player || old.released) {
                    if (old != null && old.owner != player) {
                        old.cancelTasks();
                    }
                    return new LimboSession(player, limboName, intended);
                }
                old.limboServerName = limboName;
                // 已在 limbo 且由 VLH 管理時，不讓 VLH 預設目標覆寫原本記住的目的地
                if (intended != null && (old.destination == null || !alreadyInLimbo || !bridge.manages(uuid))) {
                    old.destination = intended;
                }
                return old;
            });
            if (session == null || session.owner != player) {
                return;
            }
            if (isLimbo(target)) {
                return;
            }
            if (alreadyInLimbo) {
                // 已經在 limbo（例如 VLH 要送他回去）→ 擋下，留在 limbo 同意
                event.setResult(ServerPreConnectEvent.ServerResult.denied());
                if (!bridge.manages(player.getUniqueId())) {
                    player.sendMessage(messages().get("switch.need_accept"));
                }
                startLimboFlow(player, session);
                return;
            }
            event.setResult(ServerPreConnectEvent.ServerResult.allowed(limbo.get()));
        });
    }

    private void redirectAwayFromBrokenLimbo(ServerPreConnectEvent event, RegisteredServer target, String intended) {
        Optional<RegisteredServer> fallback = Optional.ofNullable(intended)
                .flatMap(proxy::getServer)
                .filter(server -> !server.equals(target) && !isLimbo(server))
                .or(() -> fallbackTarget(null));
        fallback.ifPresent(server -> event.setResult(ServerPreConnectEvent.ServerResult.allowed(server)));
    }

    /** VLH 在把玩家排進佇列前呼叫；有條款流程的玩家在此下 hold。 */
    public void onEnteredVlhLimbo(Player player) {
        if (!config().hasLimbo() || !isCurrentConnection(player)) {
            return;
        }
        LimboSession session = sessions.get(player.getUniqueId());
        if (session == null || session.owner != player || session.released) {
            return;
        }
        if (bridge.hold(player)) {
            if (!isCurrentConnection(player) || session.released || sessions.get(player.getUniqueId()) != session) {
                if (isCurrentConnection(player)) {
                    bridge.release(player.getUniqueId());
                }
                return;
            }
            if (session.destination != null && !bridge.retarget(player.getUniqueId(), session.destination)) {
                fallbackTarget(session).ifPresent(dest ->
                        bridge.retarget(player.getUniqueId(), dest.getServerInfo().getName()));
            }
        }
    }

    public void onPostConnect(ServerPostConnectEvent event) {
        Player player = event.getPlayer();
        if (!isCurrentConnection(player)) {
            return;
        }
        Optional<RegisteredServer> current = player.getCurrentServer().map(ServerConnection::getServer);
        if (current.isEmpty()) {
            return;
        }
        UUID uuid = player.getUniqueId();
        LimboSession session = sessions.get(uuid);
        if (isLimbo(current.get())) {
            if (session != null && session.owner == player && !session.released) {
                startLimboFlow(player, session);
            }
            return;
        }
        if (session != null && session.owner == player) {
            // 若玩家在連線途中 limbo 被停用或改名而落地在「舊 limbo」，不可放任滯留，立即轉送往原目的地
            if (!session.released && isLimboServer(current.get(), session)) {
                session.inLimbo = true;
                release(player, session, false);
                return;
            }
            endSession(uuid, player);
        } else {
            clearNotifications(player);
        }
        // 離開 limbo 後立即失效先前的 limbo 提示，避免在一般伺服器誤用 limbo 聊天挑戰
        prompts.computeIfPresent(uuid, (k, entry) ->
                entry.owner() == player && entry.prompt().inLimbo() ? null : entry);

        if (event.getPreviousServer() == null) {
            // 登入後第一次進入伺服器：無 limbo 模式下顯示必要條款提示，否則有一般更新時顯示通知
            loadVersions(player).thenAccept(loaded -> {
                if (loaded.isPresent() && isCurrentConnection(player) && !isInLimbo(player)) {
                    showPrompt(player, evaluate(loaded), false);
                }
            });
        } else if (!config().hasLimbo()) {
            // 無 limbo 模式下切換分流若仍有必須同意的條款，再次提醒
            loadVersions(player).thenAccept(loaded -> {
                if (loaded.isPresent() && isCurrentConnection(player) && !isInLimbo(player)) {
                    Evaluation evaluation = evaluate(loaded);
                    if (evaluation.kind() == Evaluation.Kind.REQUIRE_ACCEPT) {
                        showPrompt(player, evaluation, false);
                    }
                }
            });
        }
    }

    /**
     * 監聽聊天訊息以支援直接輸入文字同意所有條款。
     * 注意：Minecraft 1.19.1+ 簽章聊天不可於 Velocity 端取消（會導致客戶端斷線），因此僅觀察最終允許的訊息而不呼叫 denied()。
     */
    public void onChat(PlayerChatEvent event) {
        if (!event.getResult().isAllowed()) {
            return;
        }
        PluginConfig config = config();
        if (!config.chatAccept().enabled()) {
            return;
        }
        Player player = event.getPlayer();
        if (!isCurrentConnection(player)) {
            return;
        }
        PromptEntry entry = prompts.get(player.getUniqueId());
        if (entry == null || entry.owner() != player) {
            return;
        }
        Prompt prompt = entry.prompt();
        if (prompt.chatChallenge().isEmpty()) {
            return;
        }
        boolean inLimbo = inLimboSession(player);
        if (prompt.inLimbo() && !inLimbo) {
            prompts.computeIfPresent(player.getUniqueId(),
                    (k, cur) -> cur == entry ? null : cur);
            return;
        }
        if (!ChatChallenge.applies(config.chatAccept(), inLimbo, config.hasLimbo(), prompt.hasConsent())) {
            return;
        }
        ChatChallenge challenge = prompt.chatChallenge().get();
        if (!challenge.isValidFor(config.chatAccept())) {
            // 設定重載後模式或候選句已變更：立即失效舊挑戰並重新顯示最新提示，不可用舊輸入同意
            prompts.computeIfPresent(player.getUniqueId(),
                    (k, cur) -> cur == entry ? new PromptEntry(player, prompt.withoutChatChallenge()) : cur);
            if (inLimbo) {
                LimboSession session = sessions.get(player.getUniqueId());
                if (session != null && session.owner == player && !session.released) {
                    refreshAndShowLimboPrompt(player, session);
                }
            }
            return;
        }
        if (challenge.matches(event.getMessage())) {
            acceptInternal(player, Optional.empty(), Optional.of(prompt.id()), Optional.of(challenge));
        }
    }

    public void onKicked(KickedFromServerEvent event) {
        Player player = event.getPlayer();
        LimboSession session = sessions.get(player.getUniqueId());
        if (session == null || session.owner != player || !isLimboServer(event.getServer(), session)) {
            return;
        }
        // 僅在無後端明確踢出原因（典型為連線失敗或後端當機斷線）時才授予單次故障放行；
        // 後端回傳明確踢出原因（含連線期間白名單／封鎖／滿人拒絕）不得繞過條款閘門
        boolean connectionFailure = event.getServerKickReason().isEmpty();
        String reason = event.getServerKickReason()
                .map(r -> sanitizeLogText(PlainTextComponentSerializer.plainText().serialize(r)))
                .orElse("連線失敗");
        session.cancelTasks();
        clearNotifications(player);
        if (!connectionFailure) {
            logger.warn("{} 被 limbo_server「{}」明確拒絕或踢出，不繞過條款閘門：{}",
                    player.getUsername(), session.limboServerName, reason);
            return;
        }
        // limbo 無法連線或當機 → 授予綁定目標的單次故障放行，不讓玩家卡住
        Optional<RegisteredServer> dest = fallbackTarget(session);
        session.bypassTarget.set(dest.map(s -> s.getServerInfo().getName()).orElse("*"));
        if (isCurrentConnection(player)) {
            bridge.release(player.getUniqueId());
        }
        pingCache = null;
        if (event.getResult() instanceof KickedFromServerEvent.DisconnectPlayer
                || (event.getResult() instanceof KickedFromServerEvent.RedirectPlayer rp
                        && isLimboServer(rp.getServer(), session))) {
            dest.ifPresent(server -> event.setResult(KickedFromServerEvent.RedirectPlayer.create(server)));
        }
        logger.error("{} 無法連線至 limbo_server「{}」，放行一次轉送：{}",
                player.getUsername(), session.limboServerName, reason);
    }

    public void onDisconnect(DisconnectEvent event) {
        Player player = event.getPlayer();
        UUID uuid = player.getUniqueId();
        endSession(uuid, player);
        prompts.computeIfPresent(uuid, (k, entry) -> entry.owner() == player ? null : entry);
        versions.computeIfPresent(uuid, (k, entry) -> entry.owner() == player ? null : entry);
        huds.computeIfPresent(uuid, (k, hud) -> hud.owner() == player ? null : hud);
        if (proxy.getPlayer(uuid).map(live -> live == player).orElse(true)) {
            bridge.forget(uuid);
        }
    }

    // ---------------------------------------------------------------- limbo 流程

    /** 在 limbo 中：顯示提示、定期重發、逾時踢出。重複呼叫不會重複排程。 */
    private void startLimboFlow(Player player, LimboSession session) {
        if (!isCurrentConnection(player) || session.owner != player || session.released) {
            return;
        }
        if (bridge.manages(player.getUniqueId())) {
            ensureHold(player, session, 0);
        }
        synchronized (session) {
            if (session.hasTasks() || session.released) {
                return;
            }
            session.inLimbo = true;
            PluginConfig cfg = config();
            int timeout = cfg.limboTimeoutMinutes();
            int repeatSeconds = cfg.limboPromptRepeatSeconds();
            session.enteredAtMillis = clock.millis();
            session.timeoutMinutes = timeout;
            var repeat = proxy.getScheduler().buildTask(plugin, () -> {
                        if (isCurrentConnection(player) && !session.released
                                && sessions.get(player.getUniqueId()) == session) {
                            refreshAndShowLimboPrompt(player, session);
                        }
                    })
                    .repeat(repeatSeconds, TimeUnit.SECONDS)
                    .schedule();
            var kick = proxy.getScheduler().buildTask(plugin, () -> {
                        if (isCurrentConnection(player) && !session.released
                                && sessions.get(player.getUniqueId()) == session
                                && config().hasLimbo() && isInLimbo(player)) {
                            logger.info("{} 在 limbo 中逾時未回應條款，踢出", player.getUsername());
                            player.disconnect(messages().get("kick.timeout",
                                    Placeholder.unparsed("minutes", Integer.toString(timeout))));
                        }
                    })
                    .delay(timeout, TimeUnit.MINUTES)
                    .schedule();
            var hud = proxy.getScheduler().buildTask(plugin, () -> {
                        if (isCurrentConnection(player) && !session.released
                                && sessions.get(player.getUniqueId()) == session
                                && config().hasLimbo() && isInLimbo(player)) {
                            refreshLimboHud(player, session);
                        }
                    })
                    .delay(2, TimeUnit.SECONDS)
                    .repeat(2, TimeUnit.SECONDS)
                    .schedule();
            session.setTasks(repeat, kick, hud);
        }
    }

    /** VLH 正在連線時 hold 會失敗，稍後重試。 */
    private void ensureHold(Player player, LimboSession session, int attempt) {
        if (!isCurrentConnection(player) || session.released || sessions.get(player.getUniqueId()) != session) {
            return;
        }
        if (bridge.hold(player)) {
            if (!isCurrentConnection(player) || session.released || sessions.get(player.getUniqueId()) != session) {
                if (isCurrentConnection(player)) {
                    bridge.release(player.getUniqueId());
                }
                return;
            }
            if (session.destination != null && !bridge.retarget(player.getUniqueId(), session.destination)) {
                fallbackTarget(session).ifPresent(dest ->
                        bridge.retarget(player.getUniqueId(), dest.getServerInfo().getName()));
            }
            return;
        }
        if (attempt < 20) {
            proxy.getScheduler().buildTask(plugin, () -> ensureHold(player, session, attempt + 1))
                    .delay(500, TimeUnit.MILLISECONDS).schedule();
        } else {
            logger.warn("無法對 {} 下 VLH hold，改由連線攔截阻擋", player.getUsername());
        }
    }

    private void refreshAndShowLimboPrompt(Player player, LimboSession session) {
        loadVersions(player).thenAccept(loaded -> {
            if (!isCurrentConnection(player) || session.released
                    || sessions.get(player.getUniqueId()) != session || !isInLimbo(player)) {
                return;
            }
            Evaluation evaluation = evaluate(loaded);
            if (evaluation.kind() == Evaluation.Kind.ALLOW) {
                release(player, session, true);
            } else if (evaluation.kind() == Evaluation.Kind.REQUIRE_ACCEPT) {
                showPrompt(player, evaluation, true);
            }
        });
    }

    private void endSession(UUID uuid, Player owner) {
        LimboSession[] removed = new LimboSession[1];
        sessions.computeIfPresent(uuid, (k, session) -> {
            if (session.owner == owner) {
                removed[0] = session;
                return null;
            }
            return session;
        });
        if (removed[0] != null) {
            removed[0].cancelTasks();
            clearNotifications(owner);
            if (proxy.getPlayer(uuid).map(live -> live == owner).orElse(true)) {
                bridge.release(uuid);
            }
        }
    }

    /** 同意完所有必要條款（或 limbo 停用／改名）→ 送往原本要去的伺服器。 */
    private void release(Player player, LimboSession session, boolean notifyReleased) {
        if (!isCurrentConnection(player)) {
            endSession(session.uuid, player);
            return;
        }
        synchronized (session) {
            if (session.released) {
                return;
            }
            session.released = true;
            session.cancelTasks();
        }
        clearNotifications(player);
        if (notifyReleased) {
            player.sendMessage(messages().get("accept.released"));
        }
        UUID uuid = player.getUniqueId();
        if (bridge.manages(uuid)) {
            boolean retargeted = true;
            if (session.destination != null) {
                retargeted = bridge.retarget(uuid, session.destination);
                if (!retargeted) {
                    Optional<RegisteredServer> fallback = fallbackTarget(session);
                    if (fallback.isPresent()) {
                        retargeted = bridge.retarget(uuid, fallback.get().getServerInfo().getName());
                    }
                }
            }
            if (retargeted && bridge.release(uuid) && bridge.manages(uuid)) {
                return;
            }
            // retarget 失敗或 VLH 無法接手時，仍須釋放我們持有的 hold 再改由 TermsGate 自行轉送
            bridge.release(uuid);
        }
        Optional<RegisteredServer> target = fallbackTarget(session);
        if (target.isEmpty()) {
            keepOrRemoveSessionAfterFailedRelease(player, session);
            player.sendMessage(messages().get("release.no_target"));
            return;
        }
        player.createConnectionRequest(target.get()).connect().whenComplete((result, error) -> {
            if (!isCurrentConnection(player)) {
                return;
            }
            if (error != null || result == null || !result.isSuccessful()) {
                keepOrRemoveSessionAfterFailedRelease(player, session);
                player.sendMessage(messages().get("release.failed",
                        Placeholder.unparsed("server", target.get().getServerInfo().getName())));
            }
        });
    }

    /** 放行直連失敗時若玩家仍在 limbo，保留可重試的 session 狀態以便後續重載或重試處理。 */
    private void keepOrRemoveSessionAfterFailedRelease(Player player, LimboSession session) {
        boolean stillOnLimbo = player.getCurrentServer()
                .map(ServerConnection::getServer)
                .map(server -> isLimboServer(server, session))
                .orElse(false);
        if (stillOnLimbo) {
            synchronized (session) {
                session.released = false;
            }
        } else {
            sessions.remove(player.getUniqueId(), session);
        }
    }

    // ---------------------------------------------------------------- 提示

    /** 顯示提示並暫存；沒有要顯示的條款時回傳 false。 */
    private boolean showPrompt(Player player, Evaluation evaluation, boolean inLimbo) {
        if (!isCurrentConnection(player)) {
            return false;
        }
        if (inLimbo) {
            LimboSession session = sessions.get(player.getUniqueId());
            if (session == null || session.owner != player || session.released) {
                return false;
            }
        }
        Prompt base = Prompt.of(evaluation);
        if (base.isEmpty()) {
            prompts.computeIfPresent(player.getUniqueId(), (k, entry) -> entry.owner() == player ? null : entry);
            return false;
        }
        PluginConfig config = config();
        Prompt[] created = new Prompt[1];
        prompts.compute(player.getUniqueId(), (uuid, prevEntry) -> {
            if (!isCurrentConnection(player)) {
                return prevEntry;
            }
            Prompt previous = (prevEntry != null && prevEntry.owner() == player) ? prevEntry.prompt() : null;
            boolean sameLines = previous != null && previous.inLimbo() == inLimbo
                    && previous.lines().equals(base.lines());
            // 僅在提示內容完全相同（含條款修訂指紋）或為已顯示版本的嚴格子集時才沿用聊天挑戰
            boolean subsetOfShown = previous != null && previous.inLimbo() == inLimbo && isVersionSubset(base, previous);
            String promptId = sameLines ? previous.id() : Prompt.newId();
            Optional<ChatChallenge> reuse = subsetOfShown
                    ? previous.chatChallenge().filter(c -> c.isValidFor(config.chatAccept()))
                    : Optional.empty();
            Optional<ChatChallenge> challenge = ChatChallenge.applies(
                    config.chatAccept(), inLimbo, config.hasLimbo(), base.hasConsent())
                    ? ChatChallenge.forConfig(config.chatAccept(), reuse)
                    : Optional.empty();
            Prompt prompt = Prompt.of(promptId, evaluation, challenge, inLimbo);
            created[0] = prompt;
            return new PromptEntry(player, prompt);
        });
        if (created[0] == null) {
            return false;
        }
        Prompt prompt = created[0];
        player.sendMessage(PromptRenderer.render(messages(), evaluation, inLimbo, config.hasLimbo(),
                repository.snapshot().release(), config.changelogMaxLines(), config.github().webBaseUrl(),
                prompt.chatChallenge(), Optional.of(prompt.id())));
        showAttentionNotifications(player, evaluation, inLimbo, prompt.chatChallenge());
        return true;
    }

    private static boolean isVersionSubset(Prompt candidate, Prompt previous) {
        for (Prompt.Line line : candidate.lines().values()) {
            Prompt.Line prev = previous.lines().get(line.document());
            if (prev == null || !prev.equals(line)) {
                return false;
            }
        }
        return true;
    }

    /** 透過 Title、ActionBar、BossBar、音效加強視覺與聽覺提醒。 */
    private void showAttentionNotifications(Player player, Evaluation evaluation, boolean inLimbo,
                                            Optional<ChatChallenge> challenge) {
        if (!isCurrentConnection(player)) {
            return;
        }
        LimboSession session = null;
        if (inLimbo) {
            session = sessions.get(player.getUniqueId());
            if (session == null || session.owner != player || session.released) {
                return;
            }
        }
        NotificationConfig notify = config().notifications();
        if (notify.soundEnabled()) {
            playAttentionSound(player, notify);
        }
        if (!evaluation.hasRequired()) {
            return;
        }
        if (notify.titleEnabled()) {
            Component title = messages().get("notifications.title");
            Component subtitle = notificationMessage("notifications.subtitle", challenge);
            Title.Times times = Title.Times.times(
                    Duration.ofMillis(notify.titleFadeInMs()),
                    Duration.ofMillis(notify.titleStayMs()),
                    Duration.ofMillis(notify.titleFadeOutMs()));
            player.showTitle(Title.title(title, subtitle, times));
        }
        if (notify.actionBarEnabled()) {
            player.sendActionBar(notificationMessage("notifications.action_bar", challenge));
        }
        if (notify.bossBarEnabled()) {
            Component name = notificationMessage("notifications.boss_bar", challenge);
            float progress = session == null ? 1.0f : session.remainingProgress(clock.millis());
            LimboSession activeSession = session;
            huds.compute(player.getUniqueId(), (uuid, existing) -> {
                NotificationConfig latestNotify = config().notifications();
                if (!latestNotify.bossBarEnabled() || !isCurrentConnection(player)
                        || (activeSession != null && activeSession.released)) {
                    return existing;
                }
                if (existing != null && existing.owner() == player && existing.bossBar() != null) {
                    BossBar bar = existing.bossBar();
                    bar.name(name);
                    bar.color(latestNotify.bossBarColor());
                    bar.overlay(latestNotify.bossBarOverlay());
                    bar.progress(progress);
                    return existing;
                }
                BossBar created = BossBar.bossBar(name, progress, latestNotify.bossBarColor(), latestNotify.bossBarOverlay());
                player.showBossBar(created);
                Set<Key> sounds = (existing != null && existing.owner() == player) ? existing.playedSounds() : Set.of();
                return new HudState(player, created, sounds);
            });
        }
    }

    /** 在 limbo 中每 2 秒刷新 ActionBar 與 BossBar 倒數進度，避免 ActionBar 淡出。 */
    private void refreshLimboHud(Player player, LimboSession session) {
        if (!isCurrentConnection(player) || session.released || sessions.get(player.getUniqueId()) != session) {
            return;
        }
        NotificationConfig notify = config().notifications();
        Optional<ChatChallenge> challenge = currentPrompt(player).flatMap(Prompt::chatChallenge);
        if (notify.actionBarEnabled()) {
            player.sendActionBar(notificationMessage("notifications.action_bar", challenge));
        }
        if (notify.bossBarEnabled()) {
            HudState hud = huds.get(player.getUniqueId());
            if (hud != null && hud.owner() == player && hud.bossBar() != null) {
                hud.bossBar().progress(session.remainingProgress(clock.millis()));
            }
        }
    }

    private Component notificationMessage(String baseKey, Optional<ChatChallenge> challenge) {
        if (challenge.isEmpty()) {
            return messages().get(baseKey);
        }
        ChatChallenge c = challenge.get();
        if (c.mode() == ChatAcceptConfig.Mode.ANY) {
            return messages().get(baseKey + "_chat_any");
        }
        return messages().get(baseKey + "_chat_text",
                Placeholder.unparsed("text", c.expectedText().orElse("")));
    }

    private void playAttentionSound(Player player, NotificationConfig notify) {
        try {
            Key key = Key.key(notify.soundName());
            Sound sound = Sound.sound(key, Sound.Source.MASTER, notify.soundVolume(), notify.soundPitch());
            player.playSound(sound, Sound.Emitter.self());
            huds.compute(player.getUniqueId(), (uuid, existing) -> {
                if (!isCurrentConnection(player)) {
                    return existing;
                }
                BossBar bar = (existing != null && existing.owner() == player) ? existing.bossBar() : null;
                Set<Key> sounds = new LinkedHashSet<>();
                if (existing != null && existing.owner() == player) {
                    sounds.addAll(existing.playedSounds());
                }
                if (sounds.size() < MAX_TRACKED_SOUNDS) {
                    sounds.add(key);
                }
                return new HudState(player, bar, Set.copyOf(sounds));
            });
        } catch (RuntimeException ignored) {
            // 舊版客戶端或無效音效名稱不應影響條款流程
        }
    }

    private void clearNotifications(Player player) {
        HudState[] removed = new HudState[1];
        huds.computeIfPresent(player.getUniqueId(), (k, hud) -> {
            if (hud.owner() == player) {
                removed[0] = hud;
                return null;
            }
            return hud;
        });
        if (!player.isActive()) {
            return;
        }
        if (removed[0] != null) {
            if (removed[0].bossBar() != null) {
                player.hideBossBar(removed[0].bossBar());
            }
            for (Key soundKey : removed[0].playedSounds()) {
                try {
                    player.stopSound(SoundStop.named(soundKey));
                } catch (RuntimeException ignored) {
                    // 舊版客戶端略過
                }
            }
        }
        player.clearTitle();
        player.sendActionBar(Component.empty());
    }

    /** 比對暫存用的判斷：資料庫讀不到時當作沒有紀錄（只用來確認最新版本）。 */
    private CompletableFuture<Evaluation> currentEvaluation(Player player) {
        return loadVersions(player).thenApply(loaded -> evaluate(Optional.of(loaded.orElse(Map.of()))));
    }

    private boolean inLimboSession(Player player) {
        LimboSession session = sessions.get(player.getUniqueId());
        return session != null && session.owner == player && !session.released && isInLimbo(player);
    }

    // ---------------------------------------------------------------- 指令

    public List<String> promptDocuments(Player player) {
        return currentPrompt(player).map(p -> List.copyOf(p.lines().keySet())).orElse(List.of());
    }

    public void accept(Player player, Optional<String> document) {
        accept(player, document, Optional.empty());
    }

    public void accept(Player player, Optional<String> document, Optional<String> expectedPromptId) {
        acceptInternal(player, document, expectedPromptId, Optional.empty());
    }

    private void acceptInternal(Player player, Optional<String> document,
                                Optional<String> expectedPromptId, Optional<ChatChallenge> requiredChallenge) {
        if (!isCurrentConnection(player)) {
            return;
        }
        // 同步鎖定提交當下玩家所看到的提示識別碼，避免非同步查詢期間提示被換成新版仍通過驗證
        Optional<Prompt> capturedAtInvoke = currentPrompt(player);
        Optional<String> effectiveId = expectedPromptId.or(() -> capturedAtInvoke.map(Prompt::id));
        currentEvaluation(player).thenAccept(current -> {
            if (!isCurrentConnection(player)) {
                return;
            }
            Optional<Prompt> livePrompt = currentPrompt(player);
            if (requiredChallenge.isPresent()) {
                ChatAcceptConfig chatCfg = config().chatAccept();
                boolean challengeStillValid = chatCfg.enabled()
                        && livePrompt.isPresent()
                        && livePrompt.get().chatChallenge()
                                .filter(c -> c.equals(requiredChallenge.get()) && c.isValidFor(chatCfg))
                                .isPresent();
                if (!challengeStillValid) {
                    handleCheck(player, new PromptCheck.Stale(), current,
                            inLimboSession(player) ? AcceptanceMethod.LIMBO : AcceptanceMethod.IN_GAME);
                    return;
                }
            }
            PromptCheck.Result result = PromptCheck.accept(livePrompt, document, effectiveId, current);
            handleCheck(player, result, current,
                    inLimboSession(player) ? AcceptanceMethod.LIMBO : AcceptanceMethod.IN_GAME);
        });
    }

    public void acknowledge(Player player, String document) {
        acknowledge(player, document, Optional.empty());
    }

    public void acknowledge(Player player, String document, Optional<String> expectedPromptId) {
        if (!isCurrentConnection(player)) {
            return;
        }
        Optional<Prompt> capturedAtInvoke = currentPrompt(player);
        Optional<String> effectiveId = expectedPromptId.or(() -> capturedAtInvoke.map(Prompt::id));
        currentEvaluation(player).thenAccept(current -> {
            if (!isCurrentConnection(player)) {
                return;
            }
            PromptCheck.Result result = PromptCheck.acknowledge(
                    currentPrompt(player), document, effectiveId, current);
            handleCheck(player, result, current, AcceptanceMethod.ACKNOWLEDGED);
        });
    }

    public void decline(Player player) {
        if (!isCurrentConnection(player)) {
            return;
        }
        if (inLimboSession(player)) {
            logger.info("{} 不同意條款，踢出", player.getUsername());
            player.disconnect(messages().get("kick.declined"));
            return;
        }
        // 不清除暫存提示：聊天欄上的 [同意] 仍然有效，玩家之後改變心意可以直接同意
        player.sendMessage(messages().get("decline.in_game"));
    }

    private void handleCheck(Player player, PromptCheck.Result result, Evaluation current, AcceptanceMethod method) {
        switch (result) {
            case PromptCheck.NoPrompt ignored -> {
                if (!showPrompt(player, displayEvaluation(player), inLimboSession(player))) {
                    player.sendMessage(messages().get("accept.nothing"));
                }
            }
            case PromptCheck.NotInPrompt notIn -> player.sendMessage(messages().get("accept.not_in_prompt",
                    Placeholder.unparsed("document", notIn.document())));
            case PromptCheck.Stale ignored -> {
                player.sendMessage(messages().get("accept.stale"));
                showPrompt(player, displayEvaluation(player), inLimboSession(player));
            }
            case PromptCheck.Accepted accepted -> record(player, accepted.lines(), current, method);
        }
    }

    /** 顯示用的判斷（使用同一連線與儲存世代的快取紀錄）。 */
    private Evaluation displayEvaluation(Player player) {
        return evaluate(Optional.of(cachedVersions(player).orElse(Map.of())));
    }

    private void record(Player player, List<Prompt.Line> lines, Evaluation current, AcceptanceMethod method) {
        UUID uuid = player.getUniqueId();
        if (recording.putIfAbsent(uuid, player) != null) {
            return;
        }
        Storage.StoreHandle handle;
        CompletableFuture<Void> write;
        try {
            handle = storage.current();
            List<AcceptanceRecord> records = new ArrayList<>();
            for (Prompt.Line line : lines) {
                records.add(new AcceptanceRecord(uuid, player.getUsername(), line.document(),
                        line.version(), clock.instant(), method));
            }
            write = handle.store().record(records);
        } catch (IllegalStateException e) {
            handle = null;
            write = CompletableFuture.failedFuture(e);
        }
        long gen = handle == null ? -1L : handle.generation();
        write.whenComplete((ignored, error) -> {
            try {
                if (error != null) {
                    logger.warn("寫入 {} 的同意紀錄失敗，仍然放行：{}", player.getUsername(), Storage.rootMessage(error));
                    if (isCurrentConnection(player)) {
                        player.sendMessage(messages().get("accept.write_failed"));
                    }
                }
                if (!isCurrentConnection(player)) {
                    return;
                }
                if (gen < 0 || storage.generation() != gen) {
                    // 寫入期間資料庫已切換：不污染新資料庫世代的快取與提示，交由後續重新查核新庫
                    return;
                }
                versions.compute(uuid, (k, old) -> {
                    if (!isCurrentConnection(player) || storage.generation() != gen) {
                        return old;
                    }
                    Map<String, String> map = (old != null && old.owner() == player && old.storageGen() == gen)
                            ? old.versions() : new ConcurrentHashMap<>();
                    for (Prompt.Line line : lines) {
                        map.merge(line.document(), line.version(),
                                (a, b) -> TermsVersion.compare(a, b) >= 0 ? a : b);
                    }
                    return new VersionEntry(player, gen, map);
                });
                // 僅移除本次確已處理的相同版本與修訂指紋，避免寫入期間顯示的新版提示被誤刪
                prompts.computeIfPresent(uuid, (k, entry) ->
                        entry.owner() == player ? new PromptEntry(player, entry.prompt().withoutAccepted(lines)) : entry);
                if (error == null) {
                    String titles = lines.stream()
                            .map(line -> current.document(line.document())
                                    .map(s -> s.loaded().document().title()).orElse(line.document()) + " " + line.version())
                            .collect(Collectors.joining("、"));
                    player.sendMessage(messages().get(
                            method == AcceptanceMethod.ACKNOWLEDGED ? "acknowledge.success" : "accept.success",
                            Placeholder.unparsed("documents", titles)));
                }
            } finally {
                recording.remove(uuid, player);
            }
            if (isCurrentConnection(player)) {
                afterRecorded(player);
            }
        });
    }

    private void afterRecorded(Player player) {
        loadVersions(player).thenAccept(loaded -> {
            if (!isCurrentConnection(player)) {
                return;
            }
            Evaluation evaluation = evaluate(loaded);
            LimboSession session = sessions.get(player.getUniqueId());
            if (evaluation.kind() == Evaluation.Kind.REQUIRE_ACCEPT) {
                if (session != null && session.owner == player && !session.released && session.inLimbo && isInLimbo(player)) {
                    showPrompt(player, evaluation, true);
                } else if (!isInLimbo(player) && !evaluation.promptDocuments().isEmpty()) {
                    showPrompt(player, evaluation, false);
                }
                return;
            }
            if (evaluation.kind() != Evaluation.Kind.ALLOW) {
                // UNVERIFIABLE 不可進入放行流程，亦不清除 limbo 狀態
                return;
            }
            clearNotifications(player);
            if (session == null || session.owner != player || session.released) {
                return;
            }
            if (session.inLimbo && isInLimbo(player)) {
                release(player, session, true);
            } else {
                // 還沒進 limbo 就同意完了
                endSession(player.getUniqueId(), player);
            }
        });
    }

    // ---------------------------------------------------------------- 遊玩中提醒

    /** 依 reminder_interval_minutes 排程；間隔沒變就保留原本的排程。 */
    public synchronized void scheduleReminders() {
        int interval = config().reminderIntervalMinutes();
        if (reminderTask != null && interval == reminderInterval) {
            return;
        }
        if (reminderTask != null) {
            reminderTask.cancel();
        }
        reminderInterval = interval;
        reminderTask = proxy.getScheduler().buildTask(plugin, this::remindPlayers)
                .delay(interval, TimeUnit.MINUTES)
                .repeat(interval, TimeUnit.MINUTES)
                .schedule();
    }

    /** 提醒遊玩中有條款必須同意的玩家（不強制傳送）；快取缺失（例如換庫或先前 DB 暫斷）時自動補載。 */
    void remindPlayers() {
        for (Player player : proxy.getAllPlayers()) {
            if (!isCurrentConnection(player) || player.getCurrentServer().isEmpty() || isInLimbo(player)) {
                continue;
            }
            Optional<Map<String, String>> cached = cachedVersions(player);
            if (cached.isPresent()) {
                Evaluation evaluation = evaluate(cached);
                if (GateEvaluator.shouldRemind(evaluation, false)) {
                    showPrompt(player, evaluation, false);
                }
            } else {
                loadVersions(player).thenAccept(loaded -> {
                    if (loaded.isPresent() && isCurrentConnection(player)
                            && player.getCurrentServer().isPresent() && !isInLimbo(player)) {
                        Evaluation evaluation = evaluate(loaded);
                        if (GateEvaluator.shouldRemind(evaluation, false)) {
                            showPrompt(player, evaluation, false);
                        }
                    }
                });
            }
        }
    }

    /** 關閉插件時放開所有 hold，清理提醒並停止排程。 */
    public void shutdown() {
        synchronized (this) {
            if (reminderTask != null) {
                reminderTask.cancel();
                reminderTask = null;
            }
        }
        sessions.values().forEach(LimboSession::cancelTasks);
        sessions.clear();
        for (HudState hud : List.copyOf(huds.values())) {
            clearNotifications(hud.owner());
        }
        huds.clear();
        prompts.clear();
        versions.clear();
        recording.clear();
        bridge.shutdown();
    }
}
