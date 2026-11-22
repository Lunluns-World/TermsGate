package tw527e.termsgate.terms;

/** 讀取條款資料失敗（網路錯誤、HTTP 錯誤、次數限制等）。 */
public final class TermsFetchException extends RuntimeException {

    public TermsFetchException(String message) {
        super(message);
    }

    public TermsFetchException(String message, Throwable cause) {
        super(message, cause);
    }
}
