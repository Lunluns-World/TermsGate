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
     * 遊玩中提醒：不在 limbo 中、且有條款必須同意（例如遊玩中新版本生效）的玩家。不強制傳送，
     * 下次登入或切換分流時才送 limbo。
     */
    public static boolean shouldRemind(Evaluation evaluation, boolean inLimbo) {
        return !inLimbo && evaluation.kind() == Evaluation.Kind.REQUIRE_ACCEPT;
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
