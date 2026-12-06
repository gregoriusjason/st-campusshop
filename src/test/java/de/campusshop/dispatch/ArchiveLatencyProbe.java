package de.campusshop.dispatch;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static de.campusshop.dispatch.ManifestExamples.STANDARD_PARCEL;
import static de.campusshop.dispatch.ManifestExamples.freshId;
import static de.campusshop.dispatch.ManifestExamples.manifest;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "tariff-service.mode=simulation")
@ActiveProfiles("inmemory")
class ArchiveLatencyProbe {
    private static final int WARMUP = 50;
    private static final int BATCHES = 5;
    private static final int REQUESTS_PER_BATCH = 100;

    @LocalServerPort private int port;
    @Autowired private TestRestTemplate setupHttp;

    @Test
    void recordsWarmSequentialArchiveReadLatencies() throws Exception {
        byte[] original = manifest(freshId(), freshId(), "2026-11-20", STANDARD_PARCEL)
                .getBytes(StandardCharsets.UTF_8);
        var headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        var setup = setupHttp.postForEntity("/dispatch/manifests", new HttpEntity<>(original, headers), JsonNode.class);
        assertThat(setup.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        String reference = setup.getBody().path("shipmentRef").asText();

        URI uri = URI.create("http://127.0.0.1:" + port + "/shipments/" + reference + "/manifest");
        var request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(3)).GET().build();
        List<String> csv = new ArrayList<>();
        csv.add("batch,request,status,elapsed_ns");
        try (var client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(2)).build()) {
            for (int i = 0; i < WARMUP; i++) {
                assertArchive(client.send(request, HttpResponse.BodyHandlers.ofByteArray()), original);
            }
            for (int batch = 1; batch <= BATCHES; batch++) {
                for (int i = 1; i <= REQUESTS_PER_BATCH; i++) {
                    long start = System.nanoTime();
                    var response = client.send(request, HttpResponse.BodyHandlers.ofByteArray());
                    long elapsed = System.nanoTime() - start;
                    csv.add(batch + "," + i + "," + response.statusCode() + "," + elapsed);
                    assertArchive(response, original);
                }
            }
        } finally {
            Files.write(Path.of("target", "archive-read-latency.csv"), csv);
        }
    }

    private static void assertArchive(HttpResponse<byte[]> response, byte[] original) {
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).isEqualTo(original);
    }
}
