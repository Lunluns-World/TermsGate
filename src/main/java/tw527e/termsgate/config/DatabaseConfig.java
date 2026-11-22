package tw527e.termsgate.config;

/** 資料庫連線設定。 */
public record DatabaseConfig(String host, int port, String name, String user, String password) {

    @Override
    public String toString() {
        // 避免密碼被印到日誌
        return "DatabaseConfig[host=" + host + ", port=" + port + ", name=" + name + ", user=" + user + "]";
    }
}
