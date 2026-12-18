package cc.riskswap.lookmate.recommend.service;

import cc.riskswap.lookmate.recommend.config.RecommendSettings;
import cc.riskswap.lookmate.recommend.dao.mapper.RankMapper;
import cc.riskswap.lookmate.recommend.dao.mapper.RankMapper.*;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class RankService {
    private static final Logger LOG = LoggerFactory.getLogger(RankService.class);
    private final RecommendSettings config;
    private final TransactionTemplate transaction;
    private final CatalogService catalogs;
    private final RankMapper mapper;
    // The release is immutable for this single-instance worker.
    private CatalogService.Catalog catalog;
    private boolean checkRelease = true;

    public RankService(
            RecommendSettings config,
            TransactionTemplate transaction,
            CatalogService catalogs,
            RankMapper mapper) {
        this.config = config;
        this.transaction = transaction;
        this.catalogs = catalogs;
        this.mapper = mapper;
    }

    public int poll() {
        if (catalog == null) catalog = catalogs.load();
        int limit = config.pageSize();
        if (checkRelease) {
            List<Owner> old = mapper.outdated(config.release(), limit);
            for (Owner owner : old)
                locked(owner, () -> mapper.queueRelease(owner, config.release()));
            checkRelease = old.size() == limit;
        }
        int completed = 0;
        int failed = 0;
        for (Profile input : mapper.due(limit)) {
            try {
                if (recompute(input)) completed++;
            } catch (RuntimeException failure) {
                LOG.error("Unable to publish ranking: {}", failure.getClass().getSimpleName());
                locked(input.owner(), () -> mapper.retry(input, config.retrySeconds()));
                failed++;
            }
        }
        if (failed > 0) throw new IllegalStateException("Failed ranking count: " + failed);
        return completed;
    }

    private boolean recompute(Profile input) {
        var owner = input.owner();
        var followed =
                input.channels() == null
                        ? List.<Channel>of()
                        : List.of(CatalogService.JSON.readValue(input.channels(), Channel[].class));
        var history =
                mapper.history(owner, config.historyDays()).stream()
                        .map(x -> new Material.Ref(x.kind(), x.key()))
                        .toList();
        var rows =
                Selection.rank(catalog.items(), followed, history).stream()
                        .map(
                                x ->
                                        new Rank(
                                                catalog.ids().get(x.item().ref()),
                                                x.position(),
                                                x.featured()))
                        .toList();
        return Boolean.TRUE.equals(
                transaction.execute(
                        tx -> {
                            if (mapper.lockUser(owner) == null
                                    || !"ACTIVE".equals(mapper.lockPerson(owner))) return false;
                            var current = mapper.lockProfile(owner);
                            if (current == null
                                    || current.revision() != input.revision()
                                    || current.batch() != input.batch()) return false;
                            long batch = Math.incrementExact(input.batch());
                            if (mapper.insert(owner, batch, rows) != rows.size())
                                throw new IllegalStateException("Incomplete rank write");
                            mapper.retire(owner, input.batch(), config.batchMinutes());
                            if (mapper.publish(input, config.release()) != 1)
                                throw new IllegalStateException("Rank revision changed");
                            return true;
                        }));
    }

    public boolean cleanup() {
        int limit = config.pageSize();
        var old = mapper.expiredRanks(limit);
        for (Owner owner : old) locked(owner, () -> mapper.deleteRanks(owner));
        var history = mapper.expiredHistory(config.historyDays(), limit);
        for (Owner owner : history) {
            locked(
                    owner,
                    () -> {
                        if (mapper.deleteHistory(owner, config.historyDays()) > 0)
                            mapper.queue(owner);
                    });
        }
        return old.size() == limit || history.size() == limit;
    }

    private void locked(Owner owner, Runnable work) {
        transaction.executeWithoutResult(
                tx -> {
                    if (mapper.lockUser(owner) == null) return;
                    mapper.lockPerson(owner);
                    mapper.lockProfile(owner);
                    work.run();
                });
    }
}
