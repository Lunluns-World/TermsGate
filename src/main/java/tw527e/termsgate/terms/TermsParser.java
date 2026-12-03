package tw527e.termsgate.terms;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/** 解析並驗證 terms/{document}.json。任何一處不符合格式就整份拒絕。 */
public final class TermsParser {

    private static final Pattern VERSION = Pattern.compile("\\d{4}\\.\\d{2}\\.\\d{2}");
    /** 倉庫內的相對路徑，不允許跳出倉庫或使用網址特殊字元。 */
    private static final Pattern FILE = Pattern.compile("[A-Za-z0-9._\\-/]{1,200}");
    private static final int MAX_VERSIONS = 500;
    private static final int MAX_TITLE_LENGTH = 200;
    private static final int MAX_SUMMARY_LENGTH = 1000;

    private TermsParser() {
    }

    /**
     * @param expectedDocument 預期的條款代號，必須和 json 中的 {@code document} 相同
     */
    public static TermsDocument parse(String json, String expectedDocument) throws TermsParseException {
        JsonObject root;
        try {
            JsonElement element = JsonParser.parseString(json);
            if (!element.isJsonObject()) {
                throw new TermsParseException("最外層必須是物件");
            }
            root = element.getAsJsonObject();
        } catch (JsonParseException e) {
            throw new TermsParseException("不是有效的 json：" + e.getMessage(), e);
        }

        String document = string(root, "document");
        if (!document.equals(expectedDocument)) {
            throw new TermsParseException("document 應為 " + expectedDocument + "，實際為 " + document);
        }
        String title = string(root, "title");
        if (title.isBlank() || title.length() > MAX_TITLE_LENGTH) {
            throw new TermsParseException("title 不可為空白且長度不可超過 " + MAX_TITLE_LENGTH);
        }
        String file = string(root, "file");
        if (!isSafeRelativePath(file)) {
            throw new TermsParseException("file 不是安全的相對路徑：" + file);
        }

        JsonElement versionsElement = root.get("versions");
        if (versionsElement == null || !versionsElement.isJsonArray()) {
            throw new TermsParseException("versions 必須是陣列");
        }
        JsonArray array = versionsElement.getAsJsonArray();
        if (array.size() > MAX_VERSIONS) {
            throw new TermsParseException("versions 數量超過上限（" + MAX_VERSIONS + "）");
        }
        List<TermsVersion> versions = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < array.size(); i++) {
            if (!array.get(i).isJsonObject()) {
                throw new TermsParseException("versions[" + i + "] 必須是物件");
            }
            TermsVersion version = version(array.get(i).getAsJsonObject(), "versions[" + i + "]");
            if (!seen.add(version.version())) {
                throw new TermsParseException("版本重複：" + version.version());
            }
            versions.add(version);
        }
        return new TermsDocument(document, title, file, versions);
    }

    static boolean isSafeRelativePath(String file) {
        if (file == null || !FILE.matcher(file).matches()
                || file.startsWith("/") || file.endsWith("/") || file.contains("//")) {
            return false;
        }
        for (String segment : file.split("/")) {
            if (segment.isEmpty() || ".".equals(segment) || "..".equals(segment)) {
                return false;
            }
        }
        return true;
    }

    private static TermsVersion version(JsonObject obj, String where) throws TermsParseException {
        String version = string(obj, "version", where);
        if (!VERSION.matcher(version).matches()) {
            throw new TermsParseException(where + ".version 必須是 YYYY.MM.DD：" + version);
        }
        date(version.replace('.', '-'), where + ".version");
        LocalDate published = date(string(obj, "published_at", where), where + ".published_at");
        LocalDate effective = date(string(obj, "effective_at", where), where + ".effective_at");
        if (effective.isBefore(published)) {
            throw new TermsParseException(where + " 的 effective_at 早於 published_at");
        }
        JsonElement require = obj.get("require_accept");
        if (!(require instanceof JsonPrimitive p) || !p.isBoolean()) {
            throw new TermsParseException(where + ".require_accept 必須是 true 或 false");
        }
        String summary = string(obj, "summary", where);
        if (summary.length() > MAX_SUMMARY_LENGTH) {
            throw new TermsParseException(where + ".summary 長度不可超過 " + MAX_SUMMARY_LENGTH);
        }
        Optional<String> versionFile = Optional.empty();
        JsonElement fileElement = obj.get("file");
        if (fileElement != null && !fileElement.isJsonNull()) {
            if (!(fileElement instanceof JsonPrimitive fp) || !fp.isString()) {
                throw new TermsParseException(where + ".file 必須是字串");
            }
            String vFile = fp.getAsString();
            if (!isSafeRelativePath(vFile)) {
                throw new TermsParseException(where + ".file 不是安全的相對路徑：" + vFile);
            }
            versionFile = Optional.of(vFile);
        }
        return new TermsVersion(version, published, effective, require.getAsBoolean(), summary, versionFile);
    }

    private static LocalDate date(String value, String where) throws TermsParseException {
        try {
            return LocalDate.parse(value);
        } catch (DateTimeParseException e) {
            throw new TermsParseException(where + " 不是有效的日期：" + value, e);
        }
    }

    private static String string(JsonObject obj, String key) throws TermsParseException {
        return string(obj, key, null);
    }

    private static String string(JsonObject obj, String key, String where) throws TermsParseException {
        JsonElement value = obj.get(key);
        if (!(value instanceof JsonPrimitive p) || !p.isString()) {
            throw new TermsParseException((where == null ? "" : where + ".") + key + " 必須是字串");
        }
        return p.getAsString();
    }
}
