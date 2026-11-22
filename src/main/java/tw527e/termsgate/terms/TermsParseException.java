package tw527e.termsgate.terms;

/** 條款 json 格式錯誤。 */
public final class TermsParseException extends Exception {

    public TermsParseException(String message) {
        super(message);
    }

    public TermsParseException(String message, Throwable cause) {
        super(message, cause);
    }
}
