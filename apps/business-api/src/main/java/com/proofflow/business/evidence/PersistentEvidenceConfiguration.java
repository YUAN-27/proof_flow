package com.proofflow.business.evidence;

import com.proofflow.business.db.DatabaseAccessException;
import com.proofflow.business.db.DatabaseService;
import com.proofflow.business.job.JobStore;
import io.minio.MinioClient;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

import java.util.List;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "proofflow.evidence.persistence", havingValue = "true")
class PersistentEvidenceConfiguration {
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
    EvidenceRepository persistentEvidenceRepository(DatabaseService database,
                                                    JobStore jobs,
                                                    MinioClient evidenceMinioClient,
                                                    Environment environment) {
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
        var objects = new MinioEvidenceObjectStore(evidenceMinioClient,
            environment.getProperty("proofflow.evidence.minio.bucket", "proofflow-evidence"));
        objects.ensureBucket();
        return new PersistentEvidenceRepository(new MySqlEvidenceMetadataRepository(database, jobs), objects);
    }
}
