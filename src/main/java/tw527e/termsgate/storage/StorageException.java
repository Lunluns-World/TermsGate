package tw527e.termsgate.storage;

/** 資料庫操作失敗。 */
public final class StorageException extends RuntimeException {

    public StorageException(String message, Throwable cause) {
        super(message, cause);
    }
}
