package de.campusshop.dispatch;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.campusshop.dispatch.repository.ManifestArchive;
import de.campusshop.dispatch.repository.ShipmentRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;

import static de.campusshop.dispatch.ManifestExamples.KNOWN_AND_UNKNOWN;
import static de.campusshop.dispatch.ManifestExamples.STANDARD_PARCEL;
import static de.campusshop.dispatch.ManifestExamples.freshId;
import static de.campusshop.dispatch.ManifestExamples.manifest;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "tariff-service.mode=simulation")
@ActiveProfiles("inmemory")
class DispatchHttpTest {
    @Autowired private TestRestTemplate http;
    @Autowired private ManifestArchive archive;
    @Autowired private ShipmentRepository shipments;

    @Test
    void registersMixedParcelsAndReadsExactOriginalBytes() {
        String carrier = freshId();
        String number = freshId();
        String body = manifest(number, carrier, "2026-11-20", KNOWN_AND_UNKNOWN);
        var registered = register(body);
        String ref = registered.path("shipmentRef").asText();
        String key = "manifests/" + carrier + "/" + ref + ".json";

        assertThat(registered.path("manifestKey").asText()).isEqualTo(key);
        assertThat(registered.path("state").asText()).isEqualTo("REGISTERED");
        assertThat(registered.path("parcelCount").asInt()).isEqualTo(2);
        assertThat(registered.path("totalCharge").decimalValue()).isEqualByComparingTo("8.25");
        var rated = registered.path("parcels").get(0);
        assertThat(rated.path("rating").asText()).isEqualTo("RATED");
        assertThat(rated.path("charge").decimalValue()).isEqualByComparingTo("8.25");
        var unrated = registered.path("parcels").get(1);
        assertThat(unrated.path("rating").asText()).isEqualTo("UNRATED");
        assertThat(unrated.path("charge").isNull()).isTrue();

        var stored = http.getForEntity(shipment(ref), JsonNode.class);
        assertThat(stored.getStatusCode()).isEqualTo(HttpStatus.OK);
        ObjectNode expectedSummary = registered.deepCopy();
        expectedSummary.remove("parcels");
        assertThat(stored.getBody()).isEqualTo(expectedSummary);
        assertThat(shipments.get(ref)).hasValueSatisfying(item -> {
            assertThat(item.manifestNo()).isEqualTo(number);
            assertThat(item.manifestKey()).isEqualTo(key);
            assertThat(item.totalCharge()).isEqualByComparingTo("8.25");
        });

        var evidence = http.getForEntity(shipment(ref) + "/manifest", byte[].class);
        assertThat(evidence.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(evidence.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_JSON);
        assertThat(evidence.getBody()).isEqualTo(body.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void twoKnownTariffsProduceThePublishedWorkedTotal() {
        var result = register(manifest(freshId(), freshId(), "2026-11-20", """
                [{"tariffCode":"TRF-1","weightKg":2.5},{"tariffCode":"TRF-2","weightKg":0.8}]
                """));

        assertThat(result.path("totalCharge").decimalValue()).isEqualByComparingTo("16.99");
        assertThat(result.path("parcels").get(1).path("charge").decimalValue()).isEqualByComparingTo("8.74");
    }

    @Test
    void allUnratedParcelsStillRegisterWithZeroTotal() {
        var result = register(manifest(freshId(), freshId(), "2026-11-20", """
                [{"tariffCode":"TRF-0","weightKg":1},{"tariffCode":"TRF-501","weightKg":2}]
                """));

        assertThat(result.path("totalCharge").decimalValue()).isEqualByComparingTo(BigDecimal.ZERO);
        assertThat(result.path("parcelCount").asInt()).isEqualTo(2);
        assertThat(result.path("parcels")).allSatisfy(parcel -> {
            assertThat(parcel.path("rating").asText()).isEqualTo("UNRATED");
            assertThat(parcel.path("charge").isNull()).isTrue();
        });
    }

    @Test
    void duplicateLeavesOriginalEvidenceAndListingUnchanged() {
        String carrier = freshId();
        String number = freshId();
        String original = manifest(number, carrier, "2026-11-20", STANDARD_PARCEL);
        var registered = register(original);
        String ref = registered.path("shipmentRef").asText();

        var duplicate = post(manifest(number, carrier, "2026-11-21", KNOWN_AND_UNKNOWN));
        assertProblem(duplicate, HttpStatus.CONFLICT, "DUPLICATE_MANIFEST", "/dispatch/manifests");

        assertThat(http.getForObject(carrierShipments(carrier), JsonNode.class))
                .extracting(node -> node.path("shipmentRef").asText()).containsExactly(ref);
        assertThat(http.getForObject(shipment(ref) + "/manifest", byte[].class))
                .isEqualTo(original.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void listsOldestFirstForOnlyTheRequestedCarrier() {
        String carrier = freshId();
        var newer = register(manifest(freshId(), carrier, "2026-11-24", STANDARD_PARCEL));
        var older = register(manifest(freshId(), carrier, "2026-11-19", STANDARD_PARCEL));
        register(manifest(freshId(), freshId(), "2026-11-18", STANDARD_PARCEL));

        var listing = http.getForEntity(carrierShipments(carrier), JsonNode.class);
        assertThat(listing.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(listing.getBody()).extracting(node -> node.path("shipmentRef").asText())
                .containsExactly(older.path("shipmentRef").asText(), newer.path("shipmentRef").asText());
        assertThat(http.getForObject(carrierShipments(freshId()), JsonNode.class)).isEmpty();
    }

    @Test
    void deleteRemovesIndexAndArchiveAndReturnsMissingOnRepeat() {
        String carrier = freshId();
        var registered = register(manifest(freshId(), carrier, "2026-11-20", STANDARD_PARCEL));
        String ref = registered.path("shipmentRef").asText();
        String path = shipment(ref);
        String key = registered.path("manifestKey").asText();

        var deletion = http.exchange(path, HttpMethod.DELETE, HttpEntity.EMPTY, Void.class);
        assertThat(deletion.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(deletion.getBody()).isNull();
        assertThat(archive.fetch(key)).isEmpty();
        assertThat(shipments.get(ref)).isEmpty();
        assertThat(http.getForObject(carrierShipments(carrier), JsonNode.class)).isEmpty();
        assertProblem(http.getForEntity(path, JsonNode.class), HttpStatus.NOT_FOUND, "SHIPMENT_NOT_FOUND", path);
        assertProblem(http.getForEntity(path + "/manifest", JsonNode.class),
                HttpStatus.NOT_FOUND, "SHIPMENT_NOT_FOUND", path + "/manifest");
        assertProblem(http.exchange(path, HttpMethod.DELETE, HttpEntity.EMPTY, JsonNode.class),
                HttpStatus.NOT_FOUND, "SHIPMENT_NOT_FOUND", path);
    }

    @Test
    void missingArchiveReportsNotFoundWhileIndexRemainsReadable() {
        var registered = register(manifest(freshId(), freshId(), "2026-11-20", STANDARD_PARCEL));
        String path = shipment(registered.path("shipmentRef").asText());
        archive.remove(registered.path("manifestKey").asText());

        assertProblem(http.getForEntity(path + "/manifest", JsonNode.class),
                HttpStatus.NOT_FOUND, "SHIPMENT_NOT_FOUND", path + "/manifest");
        assertThat(http.getForEntity(path, JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void exposesHealthAndAStableProblemForUnknownRoutes() {
        var health = http.getForEntity("/actuator/health", JsonNode.class);
        assertThat(health.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(health.getBody().path("status").asText()).isEqualTo("UP");
        assertProblem(http.getForEntity("/unmapped", JsonNode.class),
                HttpStatus.NOT_FOUND, "REQUEST_REJECTED", "/unmapped");
    }

    private JsonNode register(String body) {
        var response = post(body);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return response.getBody();
    }

    private ResponseEntity<JsonNode> post(String body) {
        var headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        return http.postForEntity("/dispatch/manifests",
                new HttpEntity<>(body.getBytes(StandardCharsets.UTF_8), headers), JsonNode.class);
    }

    private static void assertProblem(ResponseEntity<JsonNode> response, HttpStatus status,
                                      String code, String path) {
        assertThat(response.getStatusCode()).isEqualTo(status);
        assertThat(response.getBody().path("errorCode").asText()).isEqualTo(code);
        assertThat(response.getBody().path("path").asText()).isEqualTo(path);
    }

    private static String shipment(String ref) {
        return "/shipments/" + ref;
    }

    private static String carrierShipments(String carrierId) {
        return "/carriers/" + carrierId + "/shipments";
    }
}
