# Changelog

## Unreleased

### Added

- `DbTreeCollector` traverses an Alfresco folder hierarchy from a root node UUID using a recursive PostgreSQL query and a read-only JDBC connection.
- `TrashcanNodeCollector` collects deleted node IDs. `TrashcanNodeProcessor` permanently deletes them by default (`op: delete`) or restores them to their original location (`op: restore`).
- `QueryNodeCollector` can resume an interrupted run from a file configured through `CHECKPOINT_FILE` or `application.checkpoint-file`. The checkpoint must match the collector configuration. Some nodes may be processed again after an interruption.
- The query collector logs a thread stack trace after a configurable period without progress (`application.collector-watchdog-seconds` or `COLLECTOR_WATCHDOG_SECONDS`, 60 seconds by default). Set it to `0` to disable the watchdog.

### Changed

- `QueryNodeCollector` pages by ascending `cm:created`, with an offset for nodes sharing the boundary timestamp. This avoids growing the offset across the entire result set.
- Collectors, processors and the statistics logger use a dedicated executor to avoid starving one another on hosts with few CPUs.
- `DownloadNodeProcessor` explicitly requests the fields it needs and includes creator and modifier display names and creation and modification dates for current nodes, and modifier and modification date for historical versions.
- `NormalizeMetadataProcessor` logs and skips non-string inputs for operations that require strings.
- Upgraded the Spring Boot parent to 4.2.0 and the Alfresco REST API starter to 7.3.3, configured Lombok explicitly as a Maven annotation processor, and switched the Docker scripts to Compose V2.

[Compare v0.9.0 with main](https://github.com/saidone75/alfresco-node-processor/compare/v0.9.0...main)

## [0.9.0](https://github.com/saidone75/alfresco-node-processor/releases/tag/v0.9.0) (2026-03-12)

### Added

- `NormalizeMetadataProcessor` applies ordered operations to node properties. It supports `trim`, `collapse-whitespace`, `case`, `regex`, `copy-to`, `delete` and `parse-date-to`.
- `AspectsAndPropertiesProcessor` supports removing aspects through `!aspects` and clearing properties by setting their values to JSON `null`.
- `DownloadNodeProcessor` exports prior versions of content and metadata with numbered `.vN` suffixes. Metadata uses the Java Properties XML format, with comma-separated values for multi-valued properties.
- `application.rate-limit-ms` (`RATE_LIMIT_MS`, default `0`) controls the pause after processing each node. The pause per worker is multiplied by the number of consumer threads.
- Added an OWASP Dependency-Check workflow.

### Changed

- Renamed `AddAspectsAndSetPropertiesProcessor` to `AspectsAndPropertiesProcessor`. Update processor names in job configurations, including chains.
- Replaced `processor.readOnly` in the job JSON with global `application.read-only` (`READ_ONLY`), which defaults to `true`. Set `READ_ONLY=false` for jobs that should modify repository nodes.
- Renamed the `NodeListCollector` argument from `nodeListFile` to `node-list-file`.
- `MoveNodeProcessor` takes `target-parent` in place of `target-parent-id` or `target-path`. It accepts a node UUID or repository path and logs destination name conflicts.
- Renamed the Maven artifact to `anp`, adopted the Spring Boot 3.5.11 parent, and updated the Alfresco REST API starter to 7.2.0.

### Fixed

- Startup reports an unreadable or invalid job configuration and exits through the application shutdown path.

[Compare v0.3.0 with v0.9.0](https://github.com/saidone75/alfresco-node-processor/compare/v0.3.0...v0.9.0)

## [0.3.0](https://github.com/saidone75/alfresco-node-processor/releases/tag/v0.3.0) (2025-06-18)

### Added

- `NodeTreeCollector` walks an Alfresco folder tree using paginated child listing, starting from a `node-id` or repository `path`.
- `MoveNodeProcessor` moves nodes to a parent selected by `target-parent-id` or `target-path`.
- `ChainingNodeProcessor` executes configured processors in sequence for each node. `VoidProcessor` provides a no-op step.
- `DownloadNodeProcessor` exports node content and XML metadata for Alfresco Bulk Import, including node type, aspects and creation date.
- Added a periodic statistics logger, published API Javadoc and extended the integration tests for the new collectors and processors.

### Changed

- Set the Java target to 17 and adopted the Alfresco Java SDK 7.1.0 parent and REST API starter.
- The documented CLI entry point is `java -jar anp.jar -c <config.json>`.
- `QueryNodeCollector` takes `batch-size` in its arguments in place of the global `SEARCH_BATCH_SIZE` setting. `NodeTreeCollector` also accepts `batch-size`. Both default to 100.
- Updated the Docker-based Alfresco test environment and removed the Commons IO dependency.

### Fixed

- Collectors use blocking queue insertion to apply backpressure when the queue fills.
- Preserved existing node aspects when adding configured aspects.

[Compare v0.2.0 with v0.3.0](https://github.com/saidone75/alfresco-node-processor/compare/v0.2.0...v0.3.0)

## [0.2.0](https://github.com/saidone75/alfresco-node-processor/releases/tag/v0.2.0) (2023-05-02)

### Added

- Introduced extensible node collectors. `QueryNodeCollector` runs an Alfresco FTS query and feeds the processing queue. `NodeListCollector` reads one node ID per line from the file specified by `nodeListFile`. [#7](https://github.com/saidone75/alfresco-node-processor/pull/7), [#9](https://github.com/saidone75/alfresco-node-processor/pull/9)
- `DeleteNodeProcessor` accepts `permanent: true` to bypass the trashcan.

### Changed

- Split job JSON into `collector` and `processor` objects, each with a component `name` and an `args` map for component-specific settings. Move the `readOnly` flag into the `processor` object. [#8](https://github.com/saidone75/alfresco-node-processor/pull/8), [#10](https://github.com/saidone75/alfresco-node-processor/pull/10)
- Distribution builds include all configuration examples. The Maven version at this tag is `0.2.0-SNAPSHOT`.

### Fixed

- Corrected read-only flag handling and permission argument casting.

[Compare v0.1.0 with v0.2.0](https://github.com/saidone75/alfresco-node-processor/compare/v0.1.0...v0.2.0)

## [0.1.0](https://github.com/saidone75/alfresco-node-processor/releases/tag/v0.1.0) (2023-04-29)

- First tagged release of the command-line Alfresco batch processor. It takes a JSON job configuration and processes nodes selected by an Alfresco query or a list of node UUIDs read from a file.
- Built-in processors log node names, delete nodes, add aspects and set properties, or configure permissions and inheritance. Custom processors can extend `AbstractNodeProcessor`.
- Uses a bounded queue and configurable consumer threads. Job configuration supports read-only mode, enabled by default.
- Targets Java 11 with Spring Boot 2.5.14 and the Alfresco REST API starter 5.2.2. Includes distribution scripts and a Docker-based Alfresco setup for integration tests.

[Commit history through v0.1.0](https://github.com/saidone75/alfresco-node-processor/commits/v0.1.0/)
