package tw527e.termsgate.terms;

/** 玩家對某份條款的狀態。 */
public enum TermsStatus {
    /** 必須同意：玩家沒有紀錄，或玩家版本小於最低必要版本 → 進入 limbo 流程。 */
    REQUIRED,
    /** 顯示通知：玩家版本小於最新已公告版本，但不需強制。 */
    NOTICE,
    /** 正常：不處理。 */
    UP_TO_DATE
}
