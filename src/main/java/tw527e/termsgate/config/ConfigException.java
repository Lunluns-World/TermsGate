package tw527e.termsgate.config;

import java.util.List;

/** 設定檔或訊息檔讀取失敗；{@link #problems()} 列出所有發現的問題。 */
public final class ConfigException extends Exception {

    private final List<String> problems;

    public ConfigException(String fileName, List<String> problems) {
        super(fileName + "：" + String.join("；", problems));
        this.problems = List.copyOf(problems);
    }

    public ConfigException(String fileName, String problem, Throwable cause) {
        super(fileName + "：" + problem, cause);
        this.problems = List.of(problem);
    }

    public List<String> problems() {
        return problems;
    }
}
