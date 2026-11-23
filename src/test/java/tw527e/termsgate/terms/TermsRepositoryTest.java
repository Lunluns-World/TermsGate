package tw527e.termsgate.terms;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static tw527e.termsgate.terms.Fixtures.json;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.helpers.NOPLogger;

class TermsRepositoryTest {

    private static final String REPO = "Lunluns-World/Rules-Terms";
    private static final List<String> DOCS = List.of("general", "minecraft");

    @TempDir
    Path dir;

    private FakeSource source;
    private TermsCache cache;
    private TermsRepository repository;

    /** 可控制回應的假來源。 */
    static final class FakeSource implements TermsSource {
        String tag = "v1";
        String body = "";
        boolean tagFails;
        CompletableFuture<ReleaseInfo> pendingTag;
        final Map<String, String> files = new HashMap<>();
        final AtomicInteger tagRequests = new AtomicInteger();

        @Override
        public CompletableFuture<ReleaseInfo> latestRelease(String repo) {
            tagRequests.incrementAndGet();
            if (pendingTag != null) {
                return pendingTag;
            }
            if (tagFails) {
                return CompletableFuture.failedFuture(new TermsFetchException("無法連線"));
            }
            return CompletableFuture.completedFuture(new ReleaseInfo(repo, tag, body,
                    "https://github.com/" + repo + "/releases/tag/" + tag));
        }

        @Override
        public CompletableFuture<Optional<String>> document(String repo, String tag, String document) {
            return CompletableFuture.completedFuture(Optional.ofNullable(files.get(tag + "/" + document)));
        }
    }

    @BeforeEach
    void setUp() {
        source = new FakeSource();
        cache = new TermsCache(dir.resolve("terms-cache.json"), NOPLogger.NOP_LOGGER);
        repository = new TermsRepository(source, cache, NOPLogger.NOP_LOGGER);
        source.files.put("v1/general", json("general", "2026.12.01"));
        source.files.put("v1/minecraft", json("minecraft", "2026.12.01"));
    }

    @Test
    void 讀取成功() {
        RefreshResult result = repository.refresh(REPO, DOCS).join();
        assertEquals("v1", result.tag());
        assertTrue(result.fullySucceeded());
        assertEquals(DOCS, List.copyOf(repository.snapshot().documents().keySet()));
        LoadedDocument mc = repository.snapshot().get("minecraft").orElseThrow();
        assertEquals("https://github.com/Lunluns-World/Rules-Terms/blob/v1/minecraft.md", mc.fullTextUrl());
        assertTrue(Files.exists(dir.resolve("terms-cache.json")));
    }

    @Test
    void json格式錯誤時該份沿用舊資料並保留舊tag() {
        repository.refresh(REPO, DOCS).join();
        source.tag = "v2";
        source.files.put("v2/general", json("general", "2027.01.01"));
        source.files.put("v2/minecraft", "{ broken");

        RefreshResult result = repository.refresh(REPO, DOCS).join();
        assertEquals(List.of("general"), result.updated());
        assertTrue(result.failures().containsKey("minecraft"));
        assertEquals("v2", repository.snapshot().get("general").orElseThrow().tag());
        assertEquals("v1", repository.snapshot().get("minecraft").orElseThrow().tag());
        assertTrue(result.missing().isEmpty());
    }

    @Test
    void 找不到json且沒有舊資料時該份沒有資料() {
        source.files.remove("v1/minecraft");
        RefreshResult result = repository.refresh(REPO, DOCS).join();
        assertEquals(List.of("minecraft"), result.missing());
        assertTrue(repository.snapshot().get("minecraft").isEmpty());
        assertTrue(repository.snapshot().get("general").isPresent());
    }

    @Test
    void tag讀不到時全部沿用() {
        repository.refresh(REPO, DOCS).join();
        TermsSnapshot before = repository.snapshot();
        source.tagFails = true;

        RefreshResult result = repository.refresh(REPO, DOCS).join();
        assertNull(result.tag());
        assertEquals("無法連線", result.failures().get("*"));
        assertEquals(before.documents(), repository.snapshot().documents());
    }

    @Test
    void 從快取載入() {
        repository.refresh(REPO, DOCS).join();

        TermsRepository restarted = new TermsRepository(source, cache, NOPLogger.NOP_LOGGER);
        restarted.loadCache(REPO, DOCS);
        assertEquals(repository.snapshot().documents(), restarted.snapshot().documents());
    }

    @Test
    void 快取只載入同一倉庫且仍在清單中的條款() {
        repository.refresh(REPO, DOCS).join();

        TermsRepository other = new TermsRepository(source, cache, NOPLogger.NOP_LOGGER);
        other.loadCache("Someone/Else", DOCS);
        assertTrue(other.snapshot().documents().isEmpty());

        other.loadCache(REPO, List.of("minecraft"));
        assertEquals(List.of("minecraft"), List.copyOf(other.snapshot().documents().keySet()));
    }

    @Test
    void 損壞的快取視為沒有快取() throws Exception {
        Files.writeString(dir.resolve("terms-cache.json"), "garbage{");
        repository.loadCache(REPO, DOCS);
        assertTrue(repository.snapshot().documents().isEmpty());
    }

    @Test
    void 快取中無效的條款會被略過() throws Exception {
        repository.refresh(REPO, DOCS).join();
        String text = Files.readString(dir.resolve("terms-cache.json"));
        // 把 minecraft 的內容改壞（document 不符）
        Files.writeString(dir.resolve("terms-cache.json"),
                text.replace("\\\"document\\\": \\\"minecraft\\\"", "\\\"document\\\": \\\"oops\\\""));

        TermsRepository restarted = new TermsRepository(source, cache, NOPLogger.NOP_LOGGER);
        restarted.loadCache(REPO, DOCS);
        assertEquals(List.of("general"), List.copyOf(restarted.snapshot().documents().keySet()));
    }

    @Test
    void 條款清單改變後只保留清單中的條款() {
        repository.refresh(REPO, DOCS).join();
        source.tagFails = true;
        repository.refresh(REPO, List.of("general")).join();
        assertEquals(List.of("general"), List.copyOf(repository.snapshot().documents().keySet()));
    }

    @Test
    void release資訊會存入快取並在tag讀不到時沿用() {
        source.body = "## Minecraft\n<!-- minecraft -->\n- 修正 (abc1234)";
        repository.refresh(REPO, DOCS).join();
        ReleaseInfo release = repository.snapshot().release().orElseThrow();
        assertEquals("v1", release.tag());
        assertEquals(source.body, release.body());

        source.tagFails = true;
        repository.refresh(REPO, DOCS).join();
        assertEquals(Optional.of(release), repository.snapshot().release());

        TermsRepository restarted = new TermsRepository(source, cache, NOPLogger.NOP_LOGGER);
        restarted.loadCache(REPO, DOCS);
        assertEquals(Optional.of(release), restarted.snapshot().release());
        restarted.loadCache("Someone/Else", DOCS);
        assertTrue(restarted.snapshot().release().isEmpty());
    }

    @Test
    void 舊格式快取仍可讀取但沒有release() throws Exception {
        Files.writeString(dir.resolve("terms-cache.json"), """
                {"format": 1, "documents": [{"repo": "%s", "tag": "v0", "document": "general", "json": %s}]}
                """.formatted(REPO, new com.google.gson.Gson().toJson(json("general", "2026.12.01"))));
        repository.loadCache(REPO, DOCS);
        assertEquals(List.of("general"), List.copyOf(repository.snapshot().documents().keySet()));
        assertTrue(repository.snapshot().release().isEmpty());
    }

    @Test
    void 讀取進行中不會重複送出請求() {
        source.pendingTag = new CompletableFuture<>();
        CompletableFuture<RefreshResult> first = repository.refresh(REPO, DOCS);
        CompletableFuture<RefreshResult> second = repository.refresh(REPO, DOCS);
        assertSame(first, second);
        assertEquals(1, source.tagRequests.get());

        source.pendingTag.complete(new ReleaseInfo(REPO, "v1", "", ""));
        assertEquals("v1", first.join().tag());
        source.pendingTag = null;
        repository.refresh(REPO, DOCS).join();
        assertEquals(2, source.tagRequests.get());
    }
}
