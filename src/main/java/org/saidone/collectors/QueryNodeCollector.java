/*
 *  Alfresco Node Processor - Do things with nodes
 *  Copyright (C) 2023-2026 Saidone
 *
 *  This program is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  This program is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *  along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */

package org.saidone.collectors;

import lombok.RequiredArgsConstructor;
import lombok.SneakyThrows;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.alfresco.search.handler.SearchApi;
import org.alfresco.search.model.*;
import org.saidone.model.config.CollectorConfig;
import org.saidone.service.CheckpointService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * Executes an Alfresco FTS query and enqueues the resulting node identifiers.
 * <p>
 * Results are paged with a keyset on {@code cm:created} instead of a growing
 * {@code skipCount}, so that the search engine result window (10000 hits on
 * Elasticsearch) is never exceeded and nodes modified by the processor while
 * the query is running are not skipped.
 * <p>
 * The keyset position is passed to {@link CheckpointService}, so an interrupted
 * run can be resumed when a checkpoint file is configured.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class QueryNodeCollector extends AbstractNodeCollector {

    private int batchSize = 100;
    private static final RequestFields REQUEST_FIELDS;
    static {
        REQUEST_FIELDS = new RequestFields();
        REQUEST_FIELDS.addAll(List.of("isLink", "parentId", "isFile", "versionComment", "search", "createdByUser", "name", "allowableOperations", "aspectNames", "properties", "isLocked", "archivedAt", "isFolder", "content", "id", "nodeType", "path", "isFavorite", "modifiedByUser", "createdAt", "modifiedAt", "archivedByUser", "versionLabel"));
    }

    private static final RequestSortDefinition SORT;
    static {
        val byCreated = new RequestSortDefinitionInner();
        byCreated.setType(RequestSortDefinitionInner.TypeEnum.FIELD);
        byCreated.setField("cm:created");
        byCreated.setAscending(true);
        SORT = new RequestSortDefinition();
        SORT.add(byCreated);
    }

    private static final DateTimeFormatter AFTS_DATE_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'");

    private static final String STATE_LAST_CREATED = "lastCreated";
    private static final String STATE_SAME_CREATED_COUNT = "sameCreatedCount";

    private final SearchApi searchApi;

    private final CheckpointService checkpointService;

    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    @Value("${content.service.url:}")
    private String alfrescoBasePath;

    /**
     * Seconds without progress after which the watchdog logs where the
     * collector thread is stuck. Non-positive values disable the watchdog.
     */
    @Value("${application.collector-watchdog-seconds:60}")
    private int watchdogSeconds;

    private volatile long lastProgressMillis;
    private volatile String lastActivity = "starting";

    private void progress(String activity) {
        lastActivity = activity;
        lastProgressMillis = System.currentTimeMillis();
    }

    /**
     * Periodically logs the stack trace of the collector thread when it makes no
     * progress, so that a hang can be diagnosed from the application log alone.
     */
    private void startWatchdog(ScheduledExecutorService watchdog, Thread collectorThread) {
        watchdog.scheduleAtFixedRate(() -> {
            val idleSeconds = (System.currentTimeMillis() - lastProgressMillis) / 1000;
            if (idleSeconds >= watchdogSeconds) {
                val stack = Arrays.stream(collectorThread.getStackTrace())
                        .map(e -> String.format("\tat %s", e))
                        .collect(Collectors.joining("\n"));
                log.warn("collector stuck for {}s while {}, thread {} state {}:\n{}",
                        idleSeconds, lastActivity, collectorThread.getName(), collectorThread.getState(), stack);
            }
        }, watchdogSeconds, watchdogSeconds, TimeUnit.SECONDS);
    }

    @SneakyThrows
    private ResultSetPaging search(String query, int skipCount) {
        val searchRequest = new SearchRequest();
        val requestQuery = new RequestQuery();
        requestQuery.setLanguage(RequestQuery.LanguageEnum.AFTS);
        requestQuery.setQuery(query);
        val paging = new RequestPagination();
        paging.setMaxItems(batchSize);
        paging.setSkipCount(skipCount);
        searchRequest.setQuery(requestQuery);
        searchRequest.setPaging(paging);
        searchRequest.setSort(SORT);
        searchRequest.setFields(REQUEST_FIELDS);
        return searchApi.search(searchRequest).getBody();
    }

    private static String toAftsDate(OffsetDateTime dateTime) {
        return dateTime.withOffsetSameInstant(ZoneOffset.UTC).format(AFTS_DATE_FORMAT);
    }

    /**
     * Runs the query page by page using {@code cm:created} as keyset.
     * <p>
     * Each page restarts from the {@code cm:created} of the last enqueued node
     * (inclusive bound), skipping only the nodes already enqueued with that same
     * timestamp: the skip count stays small regardless of the total number of
     * results.
     */
    private Void doQuery(CollectorConfig config) {
        val watchdog = watchdogSeconds > 0 ? Executors.newSingleThreadScheduledExecutor(r -> {
            val thread = new Thread(r, "query-collector-watchdog");
            thread.setDaemon(true);
            return thread;
        }) : null;
        try {
            progress("starting");
            if (watchdog != null) {
                startWatchdog(watchdog, Thread.currentThread());
            }
            val query = (String) config.getArg("query");
            log.info("query collector started --> base path: {}, batch size: {}, query: {}", alfrescoBasePath, batchSize, query);
            String lastCreated = null;
            var sameCreatedCount = 0;
            progress("loading checkpoint");
            val state = checkpointService.start(config);
            if (state != null) {
                lastCreated = state.get(STATE_LAST_CREATED);
                sameCreatedCount = Integer.parseInt(state.get(STATE_SAME_CREATED_COUNT));
            }
            long total = 0;
            while (true) {
                progress("saving checkpoint");
                checkpointService.flush(total);
                val pagedQuery = lastCreated == null
                        ? query
                        : String.format("(%s) AND cm:created:['%s' TO MAX]", query, lastCreated);
                log.debug("search --> {} skipCount --> {}", pagedQuery, sameCreatedCount);
                progress(String.format("searching from %s", lastCreated));
                val searchStart = System.currentTimeMillis();
                val resultSetPaging = search(pagedQuery, sameCreatedCount);
                val entries = resultSetPaging.getList().getEntries();
                log.debug("search returned {} nodes in {} ms, total items --> {}, has more items --> {}, queue size --> {}",
                        entries.size(),
                        System.currentTimeMillis() - searchStart,
                        resultSetPaging.getList().getPagination().getTotalItems(),
                        resultSetPaging.getList().getPagination().isHasMoreItems(),
                        queue.size());
                if (entries.isEmpty()) break;
                for (val e : entries) {
                    progress("waiting for room in the queue");
                    queue.put(e.getEntry().getId());
                    total++;
                    val created = toAftsDate(e.getEntry().getCreatedAt());
                    if (created.equals(lastCreated)) {
                        sameCreatedCount++;
                    } else {
                        lastCreated = created;
                        sameCreatedCount = 1;
                    }
                }
                checkpointService.mark(Map.of(
                        STATE_LAST_CREATED, lastCreated,
                        STATE_SAME_CREATED_COUNT, String.valueOf(sameCreatedCount)), total);
                log.debug("collected nodes --> {}, last created --> {}", total, lastCreated);
                if (!Boolean.TRUE.equals(resultSetPaging.getList().getPagination().isHasMoreItems())) break;
            }
            log.info("query completed, collected nodes --> {}", total);
            progress("waiting for the queue to drain");
            checkpointService.awaitDrain(total);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.error("query interrupted", e);
        } catch (Throwable e) {
            // Throwable: an Error (e.g. NoClassDefFoundError) would otherwise vanish in the executor
            log.error("query failed", e);
        } finally {
            if (watchdog != null) {
                watchdog.shutdownNow();
            }
        }
        return null;
    }

    /**
     * Executes the configured Alfresco FTS query and enqueues each returned
     * node identifier.
     *
     * @param config collector configuration
     */
    @Override
    public void collectNodes(CollectorConfig config) {
        if (config.getArg("batch-size") != null) this.batchSize = (int) config.getArg("batch-size");
        executor.submit(() -> doQuery(config));
    }

}
