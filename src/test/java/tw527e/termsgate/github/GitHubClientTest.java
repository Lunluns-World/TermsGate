package tw527e.termsgate.github;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import tw527e.termsgate.config.GitHubConfig;
import tw527e.termsgate.terms.ReleaseInfo;
import tw527e.termsgate.terms.TermsFetchException;

class GitHubClientTest {

    @Test
    void 解析release的tag_body_html_url() {
        ReleaseInfo r = GitHubClient.parseRelease("o/r", """
                {"tag_name": "v2026.12.15", "body": "## A\\n<!-- a -->\\n- x", "html_url": "https://github.com/o/r/releases/tag/v2026.12.15"}
                """);
        assertEquals("v2026.12.15", r.tag());
        assertEquals("## A\n<!-- a -->\n- x", r.body());
        assertEquals("https://github.com/o/r/releases/tag/v2026.12.15", r.htmlUrl());
    }

    @Test
    void 沒有body或html_url時當作空字串() {
        ReleaseInfo r = GitHubClient.parseRelease("o/r", "{\"tag_name\": \"v1\", \"body\": null, \"html_url\": 3}");
        assertEquals("", r.body());
        assertEquals("", r.htmlUrl());
    }

    @Test
    void 缺少tag_name時失敗() {
        assertThrows(TermsFetchException.class, () -> GitHubClient.parseRelease("o/r", "{\"body\": \"x\"}"));
        assertThrows(TermsFetchException.class, () -> GitHubClient.parseRelease("o/r", "not json{"));
    }

    @Test
    void 回應大小上限與重導向白名單與tag驗證() {
        GitHubClient.BoundedBodySubscriber okSub = new GitHubClient.BoundedBodySubscriber(5, "/x");
        AtomicBoolean okCancelled = new AtomicBoolean();
        okSub.onSubscribe(fakeSub(okCancelled));
        okSub.onNext(List.of(ByteBuffer.wrap("hello".getBytes(StandardCharsets.UTF_8))));
        okSub.onComplete();
        assertEquals("hello", new String(okSub.getBody().toCompletableFuture().join(), StandardCharsets.UTF_8));
        assertFalse(okCancelled.get());

        GitHubClient.BoundedBodySubscriber overSub = new GitHubClient.BoundedBodySubscriber(5, "/x");
        AtomicBoolean overCancelled = new AtomicBoolean();
        overSub.onSubscribe(fakeSub(overCancelled));
        overSub.onNext(List.of(ByteBuffer.wrap("123456".getBytes(StandardCharsets.UTF_8))));
        assertTrue(overCancelled.get());
        CompletionException ex = assertThrows(CompletionException.class,
                () -> overSub.getBody().toCompletableFuture().join());
        assertTrue(ex.getCause() instanceof TermsFetchException);

        assertTrue(GitHubClient.sameOrigin(
                URI.create("https://api.github.com/a"),
                URI.create("https://api.github.com:443/b")));
        assertFalse(GitHubClient.sameOrigin(
                URI.create("https://api.github.com/a"),
                URI.create("https://evil.example/b")));
        assertFalse(GitHubClient.sameOrigin(
                URI.create("https://api.github.com/a"),
                URI.create("http://api.github.com/b")));

        GitHubConfig cfg = GitHubConfig.DEFAULT;
        assertTrue(GitHubClient.isAllowedRedirect(
                URI.create("https://api.github.com/a"),
                URI.create("https://raw.githubusercontent.com/b"), cfg));
        assertTrue(GitHubClient.isAllowedRedirect(
                URI.create("https://api.github.com/a"),
                URI.create("https://objects.githubusercontent.com/b"), cfg));
        assertFalse(GitHubClient.isAllowedRedirect(
                URI.create("https://api.github.com/a"),
                URI.create("https://internal.corp/secret"), cfg));
        assertFalse(GitHubClient.isAllowedRedirect(
                URI.create("https://api.github.com/a"),
                URI.create("http://raw.githubusercontent.com/b"), cfg));

        assertTrue(GitHubClient.isValidTag("v2026.12.15"));
        assertFalse(GitHubClient.isValidTag("../evil"));
        assertFalse(GitHubClient.isValidTag("a/./b"));
        assertFalse(GitHubClient.isValidTag("a//b"));
        assertFalse(GitHubClient.isValidTag("/leading"));
        assertFalse(GitHubClient.isValidTag("trailing/"));
        assertFalse(GitHubClient.isValidTag(null));
    }

    private static Flow.Subscription fakeSub(AtomicBoolean cancelled) {
        return new Flow.Subscription() {
            @Override public void request(long n) { }
            @Override public void cancel() { cancelled.set(true); }
        };
    }
}
