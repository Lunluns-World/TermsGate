package tw527e.termsgate.github;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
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
}
