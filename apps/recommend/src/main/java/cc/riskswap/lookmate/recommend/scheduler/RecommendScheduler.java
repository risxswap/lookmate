package cc.riskswap.lookmate.recommend.scheduler;

import cc.riskswap.lookmate.recommend.config.RecommendSettings;
import cc.riskswap.lookmate.recommend.service.RankService;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class RecommendScheduler {
    private static final Logger LOG = LoggerFactory.getLogger(RecommendScheduler.class);
    private final RecommendSettings settings;
    private final RankService service;
    private Instant nextCleanup = Instant.MIN;

    public RecommendScheduler(RecommendSettings settings, RankService service) {
        this.settings = settings;
        this.service = service;
    }

    @Scheduled(fixedDelayString = "${lookmate.recommend.poll-ms:5000}")
    public void run() {
        if (settings.mode() != RecommendSettings.Mode.DAEMON) return;
        if (Instant.now().isAfter(nextCleanup) && !service.cleanup())
            nextCleanup = Instant.now().plusSeconds(60);
        int count = service.poll();
        if (count > 0) LOG.info("Published {} rankings", count);
    }
}
