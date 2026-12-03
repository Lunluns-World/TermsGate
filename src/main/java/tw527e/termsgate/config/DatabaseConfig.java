package tw527e.termsgate.config;

/** 資料庫連線、TLS 與連線池設定。 */
public record DatabaseConfig(
        String host,
        int port,
        String name,
        String user,
        String password,
        String table,
        int poolSize,
        int connectionTimeoutMs,
        int socketTimeoutMs,
        String sslMode) {

    public static final String DEFAULT_TABLE = "terms_acceptance";
    public static final int DEFAULT_POOL_SIZE = 4;
    public static final int DEFAULT_CONNECTION_TIMEOUT_MS = 5_000;
    public static final int DEFAULT_SOCKET_TIMEOUT_MS = 10_000;
    public static final String DEFAULT_SSL_MODE = "disable";

    public DatabaseConfig(String host, int port, String name, String user, String password) {
        this(host, port, name, user, password,
                DEFAULT_TABLE, DEFAULT_POOL_SIZE, DEFAULT_CONNECTION_TIMEOUT_MS, DEFAULT_SOCKET_TIMEOUT_MS,
                DEFAULT_SSL_MODE);
    }

    public DatabaseConfig(String host, int port, String name, String user, String password,
                          String table, int poolSize, int connectionTimeoutMs, int socketTimeoutMs) {
        this(host, port, name, user, password, table, poolSize, connectionTimeoutMs, socketTimeoutMs,
                DEFAULT_SSL_MODE);
    }

    @Override
    public String toString() {
        // 避免密碼被印到日誌
        return "DatabaseConfig[host=" + host + ", port=" + port + ", name=" + name
                + ", user=" + user + ", table=" + table + ", poolSize=" + poolSize
                + ", sslMode=" + sslMode + "]";
    }
}
