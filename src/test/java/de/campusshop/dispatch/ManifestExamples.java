package de.campusshop.dispatch;

import java.time.Instant;
import java.util.UUID;

final class ManifestExamples {
    static final Instant FIXED_TIME = Instant.parse("2026-11-20T09:16:00Z");
    static final String KNOWN_AND_UNKNOWN = """
            [{"tariffCode":"TRF-1","weightKg":2.5},{"tariffCode":"TRF-999","weightKg":1}]
            """.strip();
    static final String STANDARD_PARCEL = """
            [{"tariffCode":"TRF-1","weightKg":2.5}]
            """.strip();

    private ManifestExamples() {
    }

    static String freshId() {
        return UUID.randomUUID().toString();
    }

    static String manifest(String manifestNo, String carrierId, String date, String parcels) {
        return """
                {
                  "manifestNo": "%s",
                  "carrier": {"carrierId":"%s", "contactEmail":"dispatch@example.test"},
                  "dispatchDate": "%s",
                  "parcels": %s,
                  "carrierInternalNotes": "Livraison à Édimbourg"
                }
                """.formatted(manifestNo, carrierId, date, parcels);
    }
}
