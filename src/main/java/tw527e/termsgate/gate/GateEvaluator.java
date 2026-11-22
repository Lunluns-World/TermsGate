package tw527e.termsgate.gate;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import tw527e.termsgate.terms.LoadedDocument;
import tw527e.termsgate.terms.TermsSnapshot;
import tw527e.termsgate.terms.TermsStatus;
import tw527e.termsgate.terms.VersionEvaluator;

/** 依條款資料、玩家紀錄與 fail_open 判斷是否放行。不依賴 Velocity。 */
public final class GateEvaluator {

    private GateEvaluator() {
    }

    /**
     * @param versions 玩家各條款的最大版本；資料庫讀取失敗時為空
     */
    public static Evaluation evaluate(TermsSnapshot snapshot, List<String> required,
                                      Optional<Map<String, String>> versions, boolean failOpen, LocalDate today) {
        if (versions.isEmpty()) {
            return new Evaluation(failOpen ? Evaluation.Kind.ALLOW : Evaluation.Kind.UNVERIFIABLE, List.of());
        }
        Map<String, String> player = versions.get();
        List<DocumentState> states = new ArrayList<>();
        boolean unverifiable = false;
        for (String document : required) {
            Optional<LoadedDocument> loaded = snapshot.get(document);
            if (loaded.isEmpty()) {
                // 沒有條款資料（GitHub 與快取都沒有）
                unverifiable |= !failOpen;
                continue;
            }
            Optional<String> version = Optional.ofNullable(player.get(document));
            var doc = loaded.get().document();
            TermsStatus status = VersionEvaluator.status(doc, version, today);
            states.add(new DocumentState(document, loaded.get(), status,
                    VersionEvaluator.latestPublished(doc, today),
                    VersionEvaluator.requiresConsent(doc, version, today)));
        }
        if (unverifiable) {
            return new Evaluation(Evaluation.Kind.UNVERIFIABLE, states);
        }
        boolean required1 = states.stream().anyMatch(s -> s.status() == TermsStatus.REQUIRED);
        return new Evaluation(required1 ? Evaluation.Kind.REQUIRE_ACCEPT : Evaluation.Kind.ALLOW, states);
    }
}
