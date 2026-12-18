package cc.riskswap.lookmate.recommend;

import cc.riskswap.lookmate.recommend.config.RecommendSettings;
import cc.riskswap.lookmate.recommend.service.CatalogService;
import cc.riskswap.lookmate.recommend.service.RankService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
@EnableConfigurationProperties(RecommendSettings.class)
public class RecommendApplication {
    private static final Logger LOG = LoggerFactory.getLogger(RecommendApplication.class);

    public static void main(String[] args) throws Exception {
        var context = SpringApplication.run(RecommendApplication.class, args);
        var settings = context.getBean(RecommendSettings.class);
        if (settings.mode() == RecommendSettings.Mode.DAEMON) return;
        try (context) {
            if (settings.mode() == RecommendSettings.Mode.PUBLISH) {
                int count = context.getBean(CatalogService.class).publish();
                LOG.info("Verified release {} with {} materials", settings.release(), count);
            } else {
                var service = context.getBean(RankService.class);
                service.cleanup();
                LOG.info("Published {} rankings", service.poll());
            }
        }
    }
}
