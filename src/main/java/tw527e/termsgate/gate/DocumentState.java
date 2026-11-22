package tw527e.termsgate.gate;

import java.util.Optional;
import tw527e.termsgate.terms.LoadedDocument;
import tw527e.termsgate.terms.TermsStatus;
import tw527e.termsgate.terms.TermsVersion;

/**
 * 某位玩家對某份條款的判斷結果。
 *
 * @param latest 最新已公告版本（同意時記錄的版本）
 * @param consent 提示中要放「同意」（true）還是「知道了」（false）
 */
public record DocumentState(
        String document,
        LoadedDocument loaded,
        TermsStatus status,
        Optional<TermsVersion> latest,
        boolean consent) {

    public boolean needsPrompt() {
        return status != TermsStatus.UP_TO_DATE && latest.isPresent();
    }
}
