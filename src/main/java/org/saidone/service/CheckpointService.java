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

package org.saidone.service;

import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.saidone.component.BaseComponent;
import org.saidone.model.config.CollectorConfig;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.*;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Persists the position reached by a collector so that an interrupted run can
 * be resumed.
 * <p>
 * The service is enabled by the {@code application.checkpoint-file} property.
 * The collector decides what its position is (a set of key/value pairs) and
 * marks it with {@link #mark(Map, long)} after enqueuing nodes; the service
 * writes a position to the file only once all the nodes enqueued before it have
 * left the queue and can no longer be in flight in a consumer thread. After a
 * crash some nodes may therefore be processed again, but none is skipped.
 * <p>
 * The file also records the collector name and arguments: resuming a run with
 * a different collector configuration is refused.
 */
@Service
@Slf4j
public class CheckpointService extends BaseComponent {

    private static final String RUN_KEY = "run";
    private static final String STATE_PREFIX = "state.";

    @Autowired
    private LinkedBlockingQueue<String> queue;

    @Value("${application.consumer-threads}")
    private int consumerThreads;

    @Value("${application.checkpoint-file:}")
    private String checkpointFileName;

    private record Pending(Map<String, String> state, long enqueued) {
    }

    private final ArrayDeque<Pending> pending = new ArrayDeque<>();

    private String runId;

    /**
     * @return {@code true} if a checkpoint file is configured
     */
    public boolean isEnabled() {
        return checkpointFileName != null && !checkpointFileName.isBlank();
    }

    private Path checkpointFile() {
        return Path.of(checkpointFileName);
    }

    private static String runId(CollectorConfig config) {
        return String.format("%s%s", config.getName(), new TreeMap<>(config.getArgs()));
    }

    /**
     * Starts a run for the given collector configuration and returns the state
     * saved by a previous interrupted run, if any.
     *
     * @param config collector configuration identifying the run
     * @return saved state, or {@code null} if disabled or there is no checkpoint
     * @throws IllegalStateException if the checkpoint belongs to a different run
     */
    public synchronized Map<String, String> start(CollectorConfig config) throws IOException {
        runId = runId(config);
        pending.clear();
        if (!isEnabled()) {
            log.info("checkpoint disabled");
            return null;
        }
        log.info("checkpoint file --> {}", checkpointFile().toAbsolutePath());
        if (!Files.exists(checkpointFile())) {
            log.info("no checkpoint found, starting from the beginning");
            return null;
        }
        val properties = new Properties();
        try (Reader reader = Files.newBufferedReader(checkpointFile(), StandardCharsets.UTF_8)) {
            properties.load(reader);
        }
        if (!runId.equals(properties.getProperty(RUN_KEY))) {
            throw new IllegalStateException(String.format(
                    "Checkpoint file %s belongs to a different run (%s): delete it to start a new run",
                    checkpointFile(), properties.getProperty(RUN_KEY)));
        }
        val state = new HashMap<String, String>();
        for (val name : properties.stringPropertyNames()) {
            if (name.startsWith(STATE_PREFIX)) state.put(name.substring(STATE_PREFIX.length()), properties.getProperty(name));
        }
        log.info("resuming from checkpoint {} --> {}", checkpointFile(), state);
        return state;
    }

    /**
     * Records the state reached after {@code enqueued} nodes have been put in the
     * queue, then saves the most advanced state that is safe to persist.
     *
     * @param state    collector state needed to resume after these nodes
     * @param enqueued total number of nodes enqueued so far in this run
     */
    public synchronized void mark(Map<String, String> state, long enqueued) throws IOException {
        if (!isEnabled()) return;
        pending.addLast(new Pending(Map.copyOf(state), enqueued));
        flush(enqueued);
    }

    /**
     * Saves the most advanced pending state whose nodes have all been taken from
     * the queue. Up to {@code consumerThreads} nodes taken from the queue are
     * conservatively considered still in flight.
     *
     * @param enqueued total number of nodes enqueued so far in this run
     */
    public synchronized void flush(long enqueued) throws IOException {
        if (!isEnabled()) return;
        val done = enqueued - queue.size() - consumerThreads;
        Pending safe = null;
        while (!pending.isEmpty() && pending.peekFirst().enqueued() <= done) {
            safe = pending.pollFirst();
        }
        if (safe != null) save(safe.state());
    }

    /**
     * Keeps the checkpoint moving while the consumers drain the queue; to be
     * called by the collector once it has enqueued all its nodes.
     *
     * @param enqueued total number of nodes enqueued in this run
     */
    public void awaitDrain(long enqueued) throws IOException, InterruptedException {
        if (!isEnabled()) return;
        while (!queue.isEmpty()) {
            flush(enqueued);
            TimeUnit.SECONDS.sleep(1);
        }
        flush(enqueued);
        log.info("queue drained, checkpoint file {} can be deleted to start a new run", checkpointFile());
    }

    private void save(Map<String, String> state) throws IOException {
        val properties = new Properties();
        properties.setProperty(RUN_KEY, runId);
        state.forEach((k, v) -> properties.setProperty(String.format("%s%s", STATE_PREFIX, k), v));
        val file = checkpointFile();
        val tmpFile = file.resolveSibling(String.format("%s.tmp", file.getFileName()));
        try (Writer writer = Files.newBufferedWriter(tmpFile, StandardCharsets.UTF_8)) {
            properties.store(writer, "Alfresco Node Processor checkpoint");
        }
        Files.move(tmpFile, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        log.debug("checkpoint saved --> {}", state);
    }

}
