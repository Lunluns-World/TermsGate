package tw527e.termsgate.storage;

import java.util.function.Function;
import org.slf4j.Logger;
import tw527e.termsgate.config.DatabaseConfig;

/** 保存目前使用的 {@link AcceptanceStore}；資料庫設定變更時換成新的連線池。 */
public final class Storage implements AutoCloseable {

    private final Logger logger;
    private final Function<DatabaseConfig, AcceptanceStore> factory;

    private DatabaseConfig config;
    private volatile AcceptanceStore store;

    public Storage(Logger logger, Function<DatabaseConfig, AcceptanceStore> factory) {
        this.logger = logger;
        this.factory = factory;
    }

    /** 套用資料庫設定；和目前相同時不做事。回傳是否換了新的連線。 */
    public synchronized boolean apply(DatabaseConfig next) {
        if (store != null && next.equals(config)) {
            return false;
        }
        AcceptanceStore old = store;
        store = factory.apply(next);
        config = next;
        if (old != null) {
            old.close();
        }
        store.initialize().whenComplete((ignored, error) -> {
            if (error == null) {
                logger.info("已連線到資料庫 {}:{}/{}", next.host(), next.port(), next.name());
            } else {
                logger.warn("無法連線到資料庫，之後會在每次操作時重試：{}", rootMessage(error));
            }
        });
        return true;
    }

    public AcceptanceStore store() {
        AcceptanceStore current = store;
        if (current == null) {
            throw new IllegalStateException("資料庫尚未設定");
        }
        return current;
    }

    @Override
    public synchronized void close() {
        if (store != null) {
            store.close();
            store = null;
        }
    }

    public static String rootMessage(Throwable error) {
        Throwable cause = error;
        while (cause.getCause() != null && !(cause instanceof StorageException)) {
            cause = cause.getCause();
        }
        return cause.getMessage() == null ? cause.getClass().getSimpleName() : cause.getMessage();
    }
}
