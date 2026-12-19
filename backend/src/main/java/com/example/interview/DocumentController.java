package com.example.interview;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.security.Principal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/documents")
class DocumentController {
    private final JdbcClient db;

    DocumentController(JdbcClient db) {
        this.db = db;
    }

    enum Kind { RESUME, JOB_DESCRIPTION }

    record Draft(@NotNull Kind kind, @NotBlank @Size(max = 100) String name,
            @NotBlank @Size(min = 30, max = 16_000) String content) {
        Draft {
            if (name != null) name = name.strip();
            if (content != null) content = content.strip();
        }
    }

    record Summary(UUID id, Kind kind, String name, Instant updatedAt) {}
    record Detail(UUID id, Kind kind, String name, Instant updatedAt, String content) {}

    @GetMapping
    List<Summary> list(Principal user) {
        return db.sql("""
                SELECT id, kind, name, updated_at FROM saved_documents
                WHERE account_id = ? ORDER BY updated_at DESC, id
                """)
                .param(accountId(user))
                .query((rs, index) -> new Summary(rs.getObject("id", UUID.class), Kind.valueOf(rs.getString("kind")),
                        rs.getString("name"), rs.getObject("updated_at", OffsetDateTime.class).toInstant()))
                .list();
    }

    @GetMapping("/{id}")
    Detail get(Principal user, @PathVariable UUID id) {
        return db.sql("""
                SELECT kind, name, updated_at, content FROM saved_documents
                WHERE id = ? AND account_id = ?
                """)
                .params(id, accountId(user))
                .query((rs, index) -> new Detail(id, Kind.valueOf(rs.getString("kind")), rs.getString("name"),
                        rs.getObject("updated_at", OffsetDateTime.class).toInstant(), rs.getString("content")))
                .optional().orElseThrow(DocumentController::notFound);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    Detail create(Principal user, @Valid @RequestBody Draft draft) {
        UUID id = UUID.randomUUID();
        db.sql("INSERT INTO saved_documents (id, account_id, kind, name, content) VALUES (?, ?, ?, ?, ?)")
                .params(id, accountId(user), draft.kind().name(), draft.name(), draft.content()).update();
        return get(user, id);
    }

    @PutMapping("/{id}")
    @Transactional
    Detail update(Principal user, @PathVariable UUID id, @Valid @RequestBody Draft draft) {
        db.sql("""
                UPDATE saved_documents SET name = ?, content = ?, updated_at = CURRENT_TIMESTAMP
                WHERE id = ? AND account_id = ? AND kind = ?
                """)
                .params(draft.name(), draft.content(), id, accountId(user), draft.kind().name()).update();
        Detail saved = get(user, id);
        if (saved.kind() != draft.kind()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The document type cannot be changed.");
        }
        return saved;
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(Principal user, @PathVariable UUID id) {
        int deleted = db.sql("DELETE FROM saved_documents WHERE id = ? AND account_id = ?")
                .params(id, accountId(user)).update();
        if (deleted == 0) throw notFound();
    }

    private static UUID accountId(Principal user) {
        return UUID.fromString(user.getName());
    }

    private static ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Saved document not found.");
    }
}
