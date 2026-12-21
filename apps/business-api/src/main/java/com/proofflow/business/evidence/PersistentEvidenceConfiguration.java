package com.proofflow.business.evidence;

import com.proofflow.business.db.DatabaseAccessException;
import com.proofflow.business.db.DatabaseService;
import com.proofflow.business.job.JobStore;
import io.minio.MinioClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "proofflow.evidence.persistence", havingValue = "true")
class PersistentEvidenceConfiguration {
    private static final Logger log = LoggerFactory.getLogger(PersistentEvidenceConfiguration.class);

    @Bean
    MinioClient evidenceMinioClient(Environment environment) {
        var client = MinioClient.builder()
            .endpoint(environment.getRequiredProperty("proofflow.evidence.minio.endpoint"))
            .credentials(environment.getRequiredProperty("proofflow.evidence.minio.access-key"),
                environment.getRequiredProperty("proofflow.evidence.minio.secret-key"))
            .build();
        client.setTimeout(3000, 15000, 15000);
        return client;
    }

    @Bean
    MinioEvidenceObjectStore evidenceObjectStore(MinioClient evidenceMinioClient, Environment environment) {
        var objects = new MinioEvidenceObjectStore(evidenceMinioClient,
            environment.getProperty("proofflow.evidence.minio.bucket", "proofflow-evidence"));
        objects.ensureBucket();
        return objects;
    }

    @Bean
    MySqlEvidenceMetadataRepository evidenceMetadataRepository(DatabaseService database, JobStore jobs) {
        try {
            database.verifyTableColumns("case_evidence", List.of(
                "tenant_id", "case_id", "evidence_id", "filename", "content_type",
                "size_bytes", "uploaded_at", "uploaded_by", "object_key"
            ));
        } catch (DatabaseAccessException error) {
            throw new IllegalStateException(
                "Could not open the evidence metadata table. Apply the V002 migration.",
                error.getCause() != null ? error.getCause() : error
            );
        }
        return new MySqlEvidenceMetadataRepository(database, jobs);
    }

    @Bean
    EvidenceRepository persistentEvidenceRepository(MySqlEvidenceMetadataRepository metadata,
                                                    MinioEvidenceObjectStore objects) {
        return new PersistentEvidenceRepository(metadata, objects);
    }

    @Bean
    OrphanEvidenceCleaner orphanEvidenceCleaner(MinioEvidenceObjectStore objects,
                                                MySqlEvidenceMetadataRepository metadata,
                                                Environment environment) {
        var gracePeriod = Duration.parse(
            environment.getProperty("proofflow.evidence.orphan-cleanup.grace-period", "PT24H"));
        int maxDeletes = Integer.parseInt(
            environment.getProperty("proofflow.evidence.orphan-cleanup.max-deletes-per-run",
                String.valueOf(OrphanEvidenceCleaner.DEFAULT_MAX_DELETES)));
        boolean dryRun = Boolean.parseBoolean(
            environment.getProperty("proofflow.evidence.orphan-cleanup.dry-run", "true"));
        return new OrphanEvidenceCleaner(objects, metadata, Clock.systemUTC(),
            OrphanEvidenceCleaner.DEFAULT_PREFIX, gracePeriod, maxDeletes, dryRun);
    }

    @Bean(destroyMethod = "shutdownNow")
    @ConditionalOnProperty(name = "proofflow.evidence.orphan-cleanup.enabled", havingValue = "true")
    ScheduledExecutorService orphanEvidenceCleanupScheduler(OrphanEvidenceCleaner cleaner, Environment environment) {
        var interval = Duration.parse(
            environment.getProperty("proofflow.evidence.orphan-cleanup.interval", "PT1H"));
        if (interval.isZero() || interval.isNegative()) {
            throw new IllegalArgumentException("proofflow.evidence.orphan-cleanup.interval must be positive");
        }
        ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(task -> {
            var thread = new Thread(task, "orphan-evidence-cleaner");
            thread.setDaemon(true);
            return thread;
        });
        executor.scheduleWithFixedDelay(() -> {
            try {
                cleaner.runOnce();
            } catch (RuntimeException error) {
                log.warn("Orphan evidence cleanup run aborted", error);
            }
        }, interval.toSeconds(), interval.toSeconds(), TimeUnit.SECONDS);
        return executor;
    }
}
