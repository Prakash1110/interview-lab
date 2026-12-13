package com.example.interview;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

@Entity
@Table(name = "interviews")
class InterviewRow {
    @Id
    UUID id;
    UUID workspace;
    Instant updatedAt;
    @Version
    Long version;
    @Column(columnDefinition = "TEXT", nullable = false)
    String payload;

    protected InterviewRow() {
    }

    InterviewRow(UUID workspace, String payload) {
        this.id = UUID.randomUUID();
        this.workspace = workspace;
        update(payload);
    }

    void update(String newPayload) {
        payload = newPayload;
        updatedAt = Instant.now();
    }
}

interface InterviewRepository extends JpaRepository<InterviewRow, UUID> {
    Optional<InterviewRow> findByIdAndWorkspace(UUID id, UUID workspace);
    List<InterviewRow> findByWorkspaceOrderByUpdatedAtDesc(UUID workspace, Pageable pageable);
}
