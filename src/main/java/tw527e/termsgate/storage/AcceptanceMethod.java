package tw527e.termsgate.storage;

/** 同意紀錄的方式（資料庫 method 欄位）。 */
public enum AcceptanceMethod {
    /** 在 limbo 中同意。 */
    LIMBO("limbo"),
    /** 在遊戲中同意。 */
    IN_GAME("in_game"),
    /** 一般更新按「知道了」。 */
    ACKNOWLEDGED("acknowledged");

    private final String id;

    AcceptanceMethod(String id) {
        this.id = id;
    }

    public String id() {
        return id;
    }

    public static AcceptanceMethod fromId(String id) {
        for (AcceptanceMethod method : values()) {
            if (method.id.equals(id)) {
                return method;
            }
        }
        throw new IllegalArgumentException("未知的同意方式：" + id);
    }
}
