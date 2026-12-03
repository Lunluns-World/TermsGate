package tw527e.termsgate.storage;

import java.util.function.Function;
import org.slf4j.Logger;
import tw527e.termsgate.config.DatabaseConfig;

/** 保存目前使用的 {@link AcceptanceStore} 與世代號；資料庫設定變更時原子發布新的連線池與世代。 */
public final class Storage implements AutoCloseable {

    public record StoreHandle(long generation, AcceptanceStore store) {
    }

    private final Logger logger;
    private final Function<DatabaseConfig, AcceptanceStore> factory;

    private DatabaseConfig config;
    private long nextGeneration;
    private volatile StoreHandle current;

    public Storage(Logger logger, Function<DatabaseConfig, AcceptanceStore> factory) {
        this.logger = logger;
        this.factory = factory;
    }

    /** 套用資料庫設定；和目前相同時不做事。回傳是否換了新的連線。 */
    public synchronized boolean apply(DatabaseConfig next) {
        if (current != null && next.equals(config)) {
            return false;
        }
        StoreHandle old = current;
        AcceptanceStore nextStore = factory.apply(next);
        long gen = ++nextGeneration;
        // 原子發布新連線池與新世代號，消除切換與失效快取間的時間窗
        current = new StoreHandle(gen, nextStore);
        config = next;
        if (old != null) {
            old.store().close();
        }
        nextStore.initialize().whenComplete((ignored, error) -> {
            if (error == null) {
                logger.info("已連線到資料庫 {}:{}/{}", next.host(), next.port(), next.name());
            } else {
                logger.warn("無法連線到資料庫，之後會在每次操作時重試：{}", rootMessage(error));
            }
        });
        return true;
    }

    public StoreHandle current() {
        StoreHandle handle = current;
        if (handle == null) {
            throw new IllegalStateException("資料庫尚未設定");
        }
        return handle;
    }

    public long generation() {
        StoreHandle handle = current;
        return handle == null ? 0L : handle.generation();
    }

    public AcceptanceStore store() {
        return current().store();
    }

    @Override
    public synchronized void close() {
        StoreHandle old = current;
        current = null;
        if (old != null) {
            old.store().close();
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
