package tw527e.termsgate.gate;

import com.velocitypowered.api.event.EventTask;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.player.KickedFromServerEvent;
import com.velocitypowered.api.event.player.ServerPostConnectEvent;
import com.velocitypowered.api.event.player.ServerPreConnectEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.ServerConnection;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.scheduler.ScheduledTask;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.slf4j.Logger;
import tw527e.termsgate.config.ConfigManager;
import tw527e.termsgate.config.Messages;
import tw527e.termsgate.config.PluginConfig;
import tw527e.termsgate.storage.AcceptanceMethod;
import tw527e.termsgate.storage.AcceptanceRecord;
import tw527e.termsgate.storage.Storage;
import tw527e.termsgate.terms.TermsDates;
import tw527e.termsgate.terms.TermsRepository;
import tw527e.termsgate.terms.TermsVersion;

/**
 * 玩家流程：送往 limbo、提示、同意／拒絕、逾時，以及確保未同意的玩家不會進入 limbo 以外的伺服器。
 * 資料庫與網路操作皆非同步；事件中需要等待時回傳 {@link EventTask}。
 */
public final class GateService {

    private static final long PING_CACHE_MILLIS = 10_000;
    private static final long PROMPT_REPEAT_SECONDS = 60;

    private final Object plugin;
    private final ProxyServer proxy;
    private final Logger logger;
    private final ConfigManager configs;
    private final TermsRepository repository;
    private final Storage storage;
    private final Clock clock;

    private volatile LimboBridge bridge = LimboBridge.NONE;

    /** 線上玩家各條款的最大版本（登入後第一次需要時從資料庫載入）。 */
    private final Map<UUID, Map<String, String>> versions = new ConcurrentHashMap<>();
    /** 這次顯示給玩家的提示（accept 時比對用）。 */
    private final Map<UUID, Prompt> prompts = new ConcurrentHashMap<>();
    private final Map<UUID, LimboSession> sessions = new ConcurrentHashMap<>();

    private ScheduledTask reminderTask;
    private int reminderInterval;

    private volatile long lastPingAt;
    private volatile boolean lastPingOk;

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

    // ---------------------------------------------------------------- 判斷

    private PluginConfig config() {
        return configs.config();
    }

    private Messages messages() {
        return configs.messages();
    }

    /** 取得玩家紀錄；資料庫讀取失敗時為空（依 fail_open 處理）。 */
    CompletableFuture<Optional<Map<String, String>>> loadVersions(Player player) {
        Map<String, String> cached = versions.get(player.getUniqueId());
        if (cached != null) {
            return CompletableFuture.completedFuture(Optional.of(cached));
        }
        CompletableFuture<Map<String, String>> query;
        try {
            query = storage.store().latestVersions(player.getUniqueId());
        } catch (IllegalStateException e) {
            query = CompletableFuture.failedFuture(e);
        }
        return query.handle((result, error) -> {
            if (error != null) {
                logger.warn("無法讀取 {} 的同意紀錄（fail_open={}）：{}",
                        player.getUsername(), config().failOpen(), Storage.rootMessage(error));
                return Optional.empty();
            }
            Map<String, String> map = new ConcurrentHashMap<>(result);
            if (player.isActive()) {
                versions.put(player.getUniqueId(), map);
            }
            return Optional.of(map);
        });
    }

    private Evaluation evaluate(Optional<Map<String, String>> playerVersions) {
        PluginConfig config = config();
        return GateEvaluator.evaluate(repository.snapshot(), config.requiredDocuments(), playerVersions,
                config.failOpen(), TermsDates.today(clock));
    }

    private boolean isLimbo(RegisteredServer server) {
        return server.getServerInfo().getName().equalsIgnoreCase(config().limboServer());
    }

    private boolean isInLimbo(Player player) {
        return player.getCurrentServer().map(ServerConnection::getServer).map(this::isLimbo).orElse(false);
    }

    private Optional<RegisteredServer> limbo() {
        return proxy.getServer(config().limboServer());
    }

    /** limbo 是否可以連線（ping 結果快取 10 秒）。 */
    private CompletableFuture<Boolean> limboReachable(RegisteredServer limbo) {
        long now = System.currentTimeMillis();
        if (now - lastPingAt < PING_CACHE_MILLIS) {
            return CompletableFuture.completedFuture(lastPingOk);
        }
        return limbo.ping().orTimeout(3, TimeUnit.SECONDS).handle((ping, error) -> {
            lastPingOk = error == null;
            lastPingAt = System.currentTimeMillis();
            return lastPingOk;
        });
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
        LimboSession existing = sessions.get(player.getUniqueId());
        if (existing != null && existing.limboUnreachable) {
            // limbo 已無法連線：若有插件（例如 VLH 因佇列）把玩家改送回 limbo，改回原本的目的地，不讓玩家卡住
            if (isLimbo(target.get()) && !isLimbo(event.getOriginalServer())) {
                event.setResult(ServerPreConnectEvent.ServerResult.allowed(event.getOriginalServer()));
            }
            return null;
        }
        String intended = resolveIntendedServer(target.get(), event.getOriginalServer(), config().limboServer());
        return EventTask.resumeWhenComplete(loadVersions(player).thenCompose(loaded -> {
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
        Optional<RegisteredServer> limbo = limbo();
        if (limbo.isEmpty()) {
            logger.error("limbo_server「{}」不存在，放行未同意條款的 {}", config().limboServer(), player.getUsername());
            return CompletableFuture.completedFuture(null);
        }
        return limboReachable(limbo.get()).thenAccept(reachable -> {
            if (!reachable) {
                logger.error("limbo_server「{}」無法連線，放行未同意條款的 {}", config().limboServer(), player.getUsername());
                return;
            }
            boolean alreadyInLimbo = isInLimbo(player);
            LimboSession session = sessions.compute(player.getUniqueId(), (uuid, old) -> {
                if (old == null || old.released) {
                    return new LimboSession(uuid, intended);
                }
                // 已在 limbo 且由 VLH 管理時，不讓 VLH 預設目標覆寫原本記住的目的地
                if (intended != null && (old.destination == null || !alreadyInLimbo || !bridge.manages(uuid))) {
                    old.destination = intended;
                }
                return old;
            });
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

    /** VLH 在把玩家排進佇列前呼叫；有條款流程的玩家在此下 hold。 */
    public void onEnteredVlhLimbo(Player player) {
        LimboSession session = sessions.get(player.getUniqueId());
        if (session == null || session.released) {
            return;
        }
        if (bridge.hold(player)) {
            if (session.released || sessions.get(player.getUniqueId()) != session) {
                bridge.release(player.getUniqueId());
                return;
            }
            if (session.destination != null) {
                bridge.retarget(player.getUniqueId(), session.destination);
            }
        }
    }

    public void onPostConnect(ServerPostConnectEvent event) {
        Player player = event.getPlayer();
        Optional<RegisteredServer> current = player.getCurrentServer().map(ServerConnection::getServer);
        if (current.isEmpty()) {
            return;
        }
        LimboSession session = sessions.get(player.getUniqueId());
        if (isLimbo(current.get())) {
            if (session != null && !session.released) {
                startLimboFlow(player, session);
            }
            return;
        }
        if (session != null) {
            endSession(player.getUniqueId());
        }
        if (event.getPreviousServer() == null) {
            // 登入後第一次進入伺服器：有一般更新就顯示提示
            loadVersions(player).thenAccept(loaded -> {
                if (loaded.isPresent()) {
                    showPrompt(player, evaluate(loaded), false);
                }
            });
        }
    }

    public void onKicked(KickedFromServerEvent event) {
        LimboSession session = sessions.get(event.getPlayer().getUniqueId());
        if (session == null || !isLimbo(event.getServer())) {
            return;
        }
        // limbo 無法連線或當機 → 放行，不讓玩家卡住
        session.limboUnreachable = true;
        session.cancelTasks();
        // 必須放開 VLH 的 hold，否則 VLH 會把有 hold 的玩家改送回（已經連不上的）limbo
        bridge.release(event.getPlayer().getUniqueId());
        lastPingAt = 0;
        logger.error("{} 無法留在 limbo_server「{}」，放行：{}", event.getPlayer().getUsername(), config().limboServer(),
                event.getServerKickReason().map(r -> net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
                        .plainText().serialize(r)).orElse("連線失敗"));
    }

    public void onDisconnect(DisconnectEvent event) {
        UUID uuid = event.getPlayer().getUniqueId();
        endSession(uuid);
        prompts.remove(uuid);
        versions.remove(uuid);
        bridge.forget(uuid);
    }

    // ---------------------------------------------------------------- limbo 流程

    /** 在 limbo 中：顯示提示、每分鐘重發、逾時踢出。重複呼叫不會重複排程。 */
    private void startLimboFlow(Player player, LimboSession session) {
        if (bridge.manages(player.getUniqueId())) {
            ensureHold(player, session, 0);
        }
        synchronized (session) {
            if (session.hasTasks() || session.released) {
                return;
            }
            session.inLimbo = true;
            int timeout = config().limboTimeoutMinutes();
            var repeat = proxy.getScheduler().buildTask(plugin, () -> {
                        if (player.isActive() && !session.released) {
                            refreshAndShowLimboPrompt(player);
                        }
                    })
                    .repeat(PROMPT_REPEAT_SECONDS, TimeUnit.SECONDS)
                    .schedule();
            var kick = proxy.getScheduler().buildTask(plugin, () -> {
                        if (player.isActive() && !session.released && sessions.get(player.getUniqueId()) == session) {
                            logger.info("{} 在 limbo 中逾時未回應條款，踢出", player.getUsername());
                            player.disconnect(messages().get("kick.timeout",
                                    Placeholder.unparsed("minutes", Integer.toString(timeout))));
                        }
                    })
                    .delay(timeout, TimeUnit.MINUTES)
                    .schedule();
            session.setTasks(repeat, kick);
        }
    }

    /** VLH 正在連線時 hold 會失敗，稍後重試。 */
    private void ensureHold(Player player, LimboSession session, int attempt) {
        if (!player.isActive() || session.released || sessions.get(player.getUniqueId()) != session) {
            return;
        }
        if (bridge.hold(player)) {
            if (session.released || sessions.get(player.getUniqueId()) != session) {
                bridge.release(player.getUniqueId());
                return;
            }
            if (session.destination != null) {
                bridge.retarget(player.getUniqueId(), session.destination);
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

    private void refreshAndShowLimboPrompt(Player player) {
        loadVersions(player).thenAccept(loaded -> showPrompt(player, evaluate(loaded), true));
    }

    private void endSession(UUID uuid) {
        LimboSession session = sessions.remove(uuid);
        if (session != null) {
            session.cancelTasks();
            bridge.release(uuid);
        }
    }

    /** 同意完所有必要條款 → 送往原本要去的伺服器。 */
    private void release(Player player, LimboSession session) {
        synchronized (session) {
            if (session.released) {
                return;
            }
            session.released = true;
            session.cancelTasks();
        }
        player.sendMessage(messages().get("accept.released"));
        UUID uuid = player.getUniqueId();
        if (bridge.manages(uuid)) {
            // 交給 VLH 依佇列送人；若 VLH 未就緒或已不再管理該玩家，改由 TermsGate 自行轉送
            if (session.destination != null) {
                bridge.retarget(uuid, session.destination);
            }
            if (bridge.release(uuid) && bridge.manages(uuid)) {
                return;
            }
        }
        Optional<RegisteredServer> target = Optional.ofNullable(session.destination).flatMap(proxy::getServer)
                .or(() -> proxy.getConfiguration().getAttemptConnectionOrder().stream()
                        .filter(name -> !name.equalsIgnoreCase(config().limboServer()))
                        .findFirst().flatMap(proxy::getServer));
        if (target.isEmpty()) {
            player.sendMessage(messages().get("release.no_target"));
            return;
        }
        player.createConnectionRequest(target.get()).connect().whenComplete((result, error) -> {
            if (error != null || result == null || !result.isSuccessful()) {
                player.sendMessage(messages().get("release.failed",
                        Placeholder.unparsed("server", target.get().getServerInfo().getName())));
            }
        });
    }

    // ---------------------------------------------------------------- 提示

    /** 顯示提示並暫存；沒有要顯示的條款時回傳 false。 */
    private boolean showPrompt(Player player, Evaluation evaluation, boolean inLimbo) {
        Prompt prompt = Prompt.of(evaluation);
        if (prompt.isEmpty()) {
            prompts.remove(player.getUniqueId());
            return false;
        }
        prompts.put(player.getUniqueId(), prompt);
        player.sendMessage(PromptRenderer.render(messages(), evaluation, inLimbo,
                repository.snapshot().release(), config().changelogMaxLines()));
        return true;
    }

    /** 比對暫存用的判斷：資料庫讀不到時當作沒有紀錄（只用來確認最新版本）。 */
    private CompletableFuture<Evaluation> currentEvaluation(Player player) {
        return loadVersions(player).thenApply(loaded -> evaluate(Optional.of(loaded.orElse(Map.of()))));
    }

    private boolean inLimboSession(Player player) {
        LimboSession session = sessions.get(player.getUniqueId());
        return session != null && !session.released && isInLimbo(player);
    }

    // ---------------------------------------------------------------- 指令

    public List<String> promptDocuments(Player player) {
        Prompt prompt = prompts.get(player.getUniqueId());
        return prompt == null ? List.of() : List.copyOf(prompt.lines().keySet());
    }

    public void accept(Player player, Optional<String> document) {
        currentEvaluation(player).thenAccept(current -> {
            PromptCheck.Result result = PromptCheck.accept(
                    Optional.ofNullable(prompts.get(player.getUniqueId())), document, current);
            handleCheck(player, result, current,
                    inLimboSession(player) ? AcceptanceMethod.LIMBO : AcceptanceMethod.IN_GAME);
        });
    }

    public void acknowledge(Player player, String document) {
        currentEvaluation(player).thenAccept(current -> handleCheck(player,
                PromptCheck.acknowledge(Optional.ofNullable(prompts.get(player.getUniqueId())), document, current),
                current, AcceptanceMethod.ACKNOWLEDGED));
    }

    public void decline(Player player) {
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

    /** 顯示用的判斷（使用快取的玩家紀錄）。 */
    private Evaluation displayEvaluation(Player player) {
        return evaluate(Optional.ofNullable(versions.get(player.getUniqueId())).map(Map::copyOf)
                .or(() -> Optional.of(Map.of())));
    }

    private void record(Player player, List<Prompt.Line> lines, Evaluation current, AcceptanceMethod method) {
        List<AcceptanceRecord> records = new ArrayList<>();
        for (Prompt.Line line : lines) {
            records.add(new AcceptanceRecord(player.getUniqueId(), player.getUsername(), line.document(),
                    line.version(), clock.instant(), method));
        }
        CompletableFuture<Void> write;
        try {
            write = storage.store().record(records);
        } catch (IllegalStateException e) {
            write = CompletableFuture.failedFuture(e);
        }
        write.whenComplete((ignored, error) -> {
            if (error != null) {
                logger.warn("寫入 {} 的同意紀錄失敗，仍然放行：{}", player.getUsername(), Storage.rootMessage(error));
                player.sendMessage(messages().get("accept.write_failed"));
            }
            // 寫入失敗也更新記憶體中的紀錄：這次放行，下次登入可能需要再同意
            Map<String, String> map = versions.computeIfAbsent(player.getUniqueId(), k -> new ConcurrentHashMap<>());
            for (Prompt.Line line : lines) {
                map.merge(line.document(), line.version(),
                        (a, b) -> TermsVersion.compare(a, b) >= 0 ? a : b);
            }
            prompts.computeIfPresent(player.getUniqueId(),
                    (uuid, prompt) -> prompt.without(lines.stream().map(Prompt.Line::document).toList()));
            if (error == null) {
                String titles = lines.stream()
                        .map(line -> current.document(line.document())
                                .map(s -> s.loaded().document().title()).orElse(line.document()) + " " + line.version())
                        .collect(Collectors.joining("、"));
                player.sendMessage(messages().get(
                        method == AcceptanceMethod.ACKNOWLEDGED ? "acknowledge.success" : "accept.success",
                        Placeholder.unparsed("documents", titles)));
            }
            afterRecorded(player);
        });
    }

    private void afterRecorded(Player player) {
        LimboSession session = sessions.get(player.getUniqueId());
        if (session == null || session.released) {
            return;
        }
        Evaluation evaluation = evaluate(Optional.of(Map.copyOf(versions.getOrDefault(player.getUniqueId(), Map.of()))));
        if (evaluation.kind() == Evaluation.Kind.REQUIRE_ACCEPT) {
            if (session.inLimbo) {
                showPrompt(player, evaluation, true);
            }
            return;
        }
        if (session.inLimbo && isInLimbo(player)) {
            release(player, session);
        } else {
            // 還沒進 limbo 就同意完了
            endSession(player.getUniqueId());
        }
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

    /** 提醒遊玩中有條款必須同意的玩家（不強制傳送）。 */
    void remindPlayers() {
        for (Player player : proxy.getAllPlayers()) {
            Map<String, String> loaded = versions.get(player.getUniqueId());
            if (loaded == null || player.getCurrentServer().isEmpty()) {
                // 紀錄沒有載入（資料庫讀取失敗、依 fail_open 放行）時不提醒
                continue;
            }
            Evaluation evaluation = evaluate(Optional.of(Map.copyOf(loaded)));
            if (GateEvaluator.shouldRemind(evaluation, isInLimbo(player))) {
                showPrompt(player, evaluation, false);
            }
        }
    }

    /** 關閉插件時放開所有 hold，並停止排程。 */
    public void shutdown() {
        synchronized (this) {
            if (reminderTask != null) {
                reminderTask.cancel();
                reminderTask = null;
            }
        }
        sessions.values().forEach(LimboSession::cancelTasks);
        sessions.clear();
        bridge.shutdown();
    }

}
