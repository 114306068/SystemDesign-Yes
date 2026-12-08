package tw.consent;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

import tw.consent.tools.Evaluate;

/**
 * 「同意前十秒」後端服務（Java / Spring Boot 版）。
 *
 * <ul>
 *   <li>/api/...   給瀏覽器擴充功能使用的 API</li>
 *   <li>/admin     管理後台（審核回報、校正結果、維護參考資料）</li>
 *   <li>/try       網頁版：貼上條款文字直接產生卡片</li>
 *   <li>/demo/     示範網站（虛構的訂票、信用卡、購物頁面）</li>
 * </ul>
 *
 * <p>啟動：在 backend-java 資料夾執行 {@code mvnw spring-boot:run}。
 * <br>評估準確率：{@code mvnw -q spring-boot:run -Dspring-boot.run.arguments=evaluate}（見 README）。
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class ConsentApplication {

    public static void main(String[] args) throws java.io.IOException {
        if (args.length > 0 && "evaluate".equals(args[0])) {
            // 評估工具不需要啟動網站與資料庫
            Evaluate.main(java.util.Arrays.copyOfRange(args, 1, args.length));
            return;
        }
        useProjectSocketDirOnWindows();
        SpringApplication.run(ConsentApplication.class, args);
    }

    /**
     * Windows 上 Java 的網路模組會在暫存資料夾建立內部連線用的 socket 檔；
     * 部分電腦的暫存資料夾不允許這樣做，Tomcat 會無法啟動（Unable to establish loopback connection）。
     * 沒有特別指定時，改用目前資料夾底下的 target/tmp。
     */
    private static void useProjectSocketDirOnWindows() {
        String key = "jdk.net.unixdomain.tmpdir";
        if (!System.getProperty("os.name", "").startsWith("Windows") || System.getProperty(key) != null) {
            return;
        }
        try {
            java.nio.file.Path dir = java.nio.file.Files.createDirectories(
                    java.nio.file.Path.of(System.getProperty("user.dir"), "target", "tmp"));
            System.setProperty(key, dir.toString());
        } catch (java.io.IOException | RuntimeException e) {
            // 建不出資料夾就維持 Java 的預設值
        }
    }
}
