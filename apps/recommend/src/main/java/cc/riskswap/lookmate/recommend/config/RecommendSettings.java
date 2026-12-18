package cc.riskswap.lookmate.recommend.config;

import java.nio.file.Path;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("lookmate.recommend")
public record RecommendSettings(
        @DefaultValue("lm1") String release,
        @DefaultValue("daemon") Mode mode,
        @DefaultValue("../server/src/main/resources") Path root,
        @DefaultValue("20") int pageSize,
        @DefaultValue("30") int historyDays,
        @DefaultValue("30") int batchMinutes,
        @DefaultValue("60") int retrySeconds,
        @DefaultValue("5000") long pollMs) {

    public enum Mode {
        PUBLISH,
        ONCE,
        DAEMON
    }

    public RecommendSettings {
        if (!release.matches("[a-zA-Z0-9_-]{1,64}")
                || pageSize < 1
                || pageSize > 100
                || historyDays < 1
                || batchMinutes < 1
                || retrySeconds < 1
                || pollMs < 100) {
            throw new IllegalArgumentException("Invalid recommendation configuration");
        }
    }
}
