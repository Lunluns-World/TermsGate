package tw527e.termsgate.storage;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** 一筆同意紀錄（terms_acceptance 的一列）。 */
public record AcceptanceRecord(
        UUID uuid,
        String name,
        String document,
        String version,
        Instant acceptedAt,
        AcceptanceMethod method) {

    public AcceptanceRecord {
        Objects.requireNonNull(uuid, "uuid");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(document, "document");
        Objects.requireNonNull(version, "version");
        Objects.requireNonNull(acceptedAt, "acceptedAt");
        Objects.requireNonNull(method, "method");
    }
}
