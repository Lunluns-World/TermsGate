package tw527e.termsgate.terms;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;

/** 條款資料的本機快取（plugin data folder 中的 terms-cache.json）。 */
public final class TermsCache {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    /** 2：新增 release（修改紀錄）。仍可讀取格式 1，只是沒有修改紀錄。 */
    private static final int FORMAT = 2;

    private final Path file;
    private final Logger logger;

    public TermsCache(Path file, Logger logger) {
        this.file = file;
        this.logger = logger;
    }

    /** 寫入快取；先寫暫存檔再取代，避免寫到一半留下壞檔。 */
    public synchronized void save(TermsSnapshot snapshot) {
        List<Entry> entries = new ArrayList<>();
        for (LoadedDocument doc : snapshot.documents().values()) {
            entries.add(new Entry(doc.repo(), doc.tag(), doc.document().document(), doc.rawJson()));
        }
        Release release = snapshot.release()
                .map(r -> new Release(r.repo(), r.tag(), r.body(), r.htmlUrl()))
                .orElse(null);
        String json = GSON.toJson(new CacheFile(FORMAT, entries, release));
        try {
            Files.createDirectories(file.getParent());
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.writeString(tmp, json, StandardCharsets.UTF_8);
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            logger.warn("無法寫入條款快取 {}：{}", file, e.getMessage());
        }
    }

    /**
     * 讀取快取中屬於該倉庫、且在清單中的條款。每份條款重新以 {@link TermsParser} 驗證，
     * 無效的項目略過；快取不存在或損壞時回傳空的資料。
     */
    public synchronized TermsSnapshot load(String repo, List<String> documents) {
        if (Files.notExists(file)) {
            return TermsSnapshot.EMPTY;
        }
        CacheFile cache;
        try {
            cache = GSON.fromJson(Files.readString(file, StandardCharsets.UTF_8), CacheFile.class);
        } catch (IOException | JsonParseException e) {
            logger.warn("條款快取損壞，略過：{}", e.getMessage());
            return TermsSnapshot.EMPTY;
        }
        if (cache == null || (cache.format != 1 && cache.format != FORMAT) || cache.documents == null) {
            logger.warn("條款快取格式不符，略過");
            return TermsSnapshot.EMPTY;
        }
        Map<String, LoadedDocument> found = new LinkedHashMap<>();
        for (Entry entry : cache.documents) {
            if (entry == null || !repo.equals(entry.repo) || !documents.contains(entry.document)
                    || entry.tag == null || entry.json == null) {
                continue;
            }
            try {
                TermsDocument parsed = TermsParser.parse(entry.json, entry.document);
                found.put(entry.document, new LoadedDocument(entry.repo, entry.tag, parsed, entry.json));
            } catch (TermsParseException e) {
                logger.warn("快取中的條款 {} 無效，略過：{}", entry.document, e.getMessage());
            }
        }
        Map<String, LoadedDocument> ordered = new LinkedHashMap<>();
        for (String document : documents) {
            if (found.containsKey(document)) {
                ordered.put(document, found.get(document));
            }
        }
        Optional<ReleaseInfo> release = Optional.ofNullable(cache.release)
                .filter(r -> repo.equals(r.repo) && r.tag != null)
                .map(r -> new ReleaseInfo(r.repo, r.tag, r.body, r.htmlUrl));
        return new TermsSnapshot(ordered, release);
    }

    private record CacheFile(int format, List<Entry> documents, Release release) {
    }

    private record Release(String repo, String tag, String body, String htmlUrl) {
    }

    private record Entry(String repo, String tag, String document, String json) {
    }
}
