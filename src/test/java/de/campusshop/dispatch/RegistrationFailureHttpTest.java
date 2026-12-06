package de.campusshop.dispatch;

import com.fasterxml.jackson.databind.JsonNode;
import de.campusshop.dispatch.model.ShipmentItem;
import de.campusshop.dispatch.repository.ManifestArchive;
import de.campusshop.dispatch.repository.ShipmentRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.nio.charset.StandardCharsets;

import static de.campusshop.dispatch.ManifestExamples.STANDARD_PARCEL;
import static de.campusshop.dispatch.ManifestExamples.freshId;
import static de.campusshop.dispatch.ManifestExamples.manifest;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "tariff-service.mode=simulation")
@ActiveProfiles("inmemory")
class RegistrationFailureHttpTest {
    @Autowired private TestRestTemplate http;
    @Autowired private ManifestArchive archive;
    @MockitoBean private ShipmentRepository shipments;

    @Test
    void returnsStableProblemAndRemovesStagedManifestIfIndexWriteFails() {
        doThrow(new IllegalStateException("test index unavailable")).when(shipments).put(any(ShipmentItem.class));
        String payload = manifest(freshId(), freshId(), "2026-11-20", STANDARD_PARCEL);
        var headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);

        var response = http.postForEntity("/dispatch/manifests",
                new HttpEntity<>(payload.getBytes(StandardCharsets.UTF_8), headers), JsonNode.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        assertThat(response.getBody().path("errorCode").asText()).isEqualTo("INTERNAL_ERROR");
        var attemptedWrite = ArgumentCaptor.forClass(ShipmentItem.class);
        verify(shipments).put(attemptedWrite.capture());
        assertThat(archive.fetch(attemptedWrite.getValue().manifestKey())).isEmpty();
    }
}
