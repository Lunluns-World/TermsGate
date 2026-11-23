package tw527e.termsgate.gate;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import tw527e.termsgate.storage.AcceptanceRecord;
import tw527e.termsgate.terms.LoadedDocument;
import tw527e.termsgate.terms.TermsSnapshot;
import tw527e.termsgate.terms.TermsStatus;
import tw527e.termsgate.terms.TermsVersion;
import tw527e.termsgate.terms.VersionEvaluator;

/** /terms status 的內容：玩家各條款的同意紀錄與目前狀態。不依賴 Velocity。 */
public record StatusReport(UUID uuid, String name, List<Entry> entries) {

    /**
     * @param title 條款名稱；沒有條款資料時為代號
     * @param status 目前狀態；沒有條款資料，或不在 required_documents 中時為空
     * @param records 該條款的紀錄，依版本排序
     */
    public record Entry(String document, String title, Optional<TermsStatus> status, List<AcceptanceRecord> records) {
    }

    public StatusReport {
        entries = List.copyOf(entries);
    }

    /**
     * @param fallbackName 沒有任何紀錄時顯示的名稱（例如線上玩家的名稱或查詢時輸入的文字）
     */
    public static StatusReport build(UUID uuid, String fallbackName, List<AcceptanceRecord> history,
                                     TermsSnapshot snapshot, List<String> required, LocalDate today) {
        String name = history.stream()
                .max(Comparator.comparing(AcceptanceRecord::acceptedAt))
                .map(AcceptanceRecord::name)
                .orElse(fallbackName);

        // 必要條款依設定順序，其後是只出現在紀錄中的舊條款
        Set<String> documents = new LinkedHashSet<>(required);
        history.forEach(r -> documents.add(r.document()));

        List<Entry> entries = new ArrayList<>();
        for (String document : documents) {
            List<AcceptanceRecord> records = history.stream()
                    .filter(r -> r.document().equals(document))
                    .sorted(Comparator.comparing(AcceptanceRecord::version, TermsVersion::compare))
                    .toList();
            Optional<LoadedDocument> loaded = snapshot.get(document);
            String title = loaded.map(d -> d.document().title()).orElse(document);
            Optional<TermsStatus> status = Optional.empty();
            if (loaded.isPresent() && required.contains(document)) {
                Optional<String> max = records.isEmpty()
                        ? Optional.empty() : Optional.of(records.getLast().version());
                status = Optional.of(VersionEvaluator.status(loaded.get().document(), max, today));
            }
            entries.add(new Entry(document, title, status, records));
        }
        return new StatusReport(uuid, name, entries);
    }
}
