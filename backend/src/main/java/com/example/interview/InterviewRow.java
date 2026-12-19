package com.example.interview;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.LockModeType;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import tools.jackson.databind.ObjectMapper;

@Entity
@Table(name = "interviews")
class InterviewRow {
    @Id
    UUID id;
    UUID workspace;
    UUID accountId;
    Instant updatedAt;
    @Version
    Long version;
    @Column(columnDefinition = "TEXT", nullable = false)
    String payload;

    @Column(columnDefinition = "TEXT", nullable = false)
    String title;
    @Column(nullable = false, length = 20)
    String interviewType;
    @Column(length = 10)
    String difficulty;
    @Column(length = 16)
    String provider;
    @Column(nullable = false, length = 16)
    String status;
    Instant completedAt;
    @Column(precision = 16, scale = 12)
    BigDecimal overallScore;
    int questionCount;
    int answeredCount;

    protected InterviewRow() {
    }

    InterviewRow(UUID accountId, InterviewData.Session session, ObjectMapper json) {
        this.id = UUID.randomUUID();
        this.accountId = accountId;
        update(session, json);
    }

    // One versioned row write keeps the transcript and SQL reporting fields in sync.
    void update(InterviewData.Session session, ObjectMapper json) {
        payload = json.writeValueAsString(session);
        updatedAt = Instant.now();
        title = session.title();
        var design = session.design();
        interviewType = design != null ? "SYSTEM_DESIGN"
                : session.setup().focus() == null ? "BALANCED" : session.setup().focus().name();
        difficulty = design == null || design.difficulty() == null ? null : design.difficulty().name();
        provider = session.mode() == null ? null : session.mode().name();
        questionCount = session.plan().size();
        answeredCount = (int) session.turns().stream().filter(t -> !t.followUp() && t.answer() != null).count();
        var feedback = session.feedback();
        status = feedback == null ? "IN_PROGRESS" : "COMPLETED";
        if (feedback == null) completedAt = null;
        else if (completedAt == null) completedAt = updatedAt;
        var score = feedback == null ? null : feedback.overallScore();
        overallScore = score != null && score >= 0 && score <= 10 ? BigDecimal.valueOf(score) : null;
    }
}

interface InterviewRepository extends JpaRepository<InterviewRow, UUID> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select i from InterviewRow i where i.id = :id and i.accountId = :owner")
    Optional<InterviewRow> lockForUpdate(@Param("id") UUID id, @Param("owner") UUID owner);

    Optional<InterviewRow> findByIdAndAccountId(UUID id, UUID accountId);
    long countByWorkspaceAndAccountIdIsNull(UUID workspace);

    // Claim only unowned rows in a single conditional write. Retain the exact payload and timestamp.
    @Modifying
    @Query("""
            update InterviewRow i set i.accountId = :accountId, i.workspace = null, i.version = i.version + 1
            where i.workspace = :workspace and i.accountId is null
            """)
    int claim(@Param("workspace") UUID workspace, @Param("accountId") UUID accountId);
}
