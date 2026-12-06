package de.campusshop.dispatch;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import de.campusshop.dispatch.client.RestTariffClient;
import de.campusshop.dispatch.client.SimulationTariffClient;
import de.campusshop.dispatch.mapper.ManifestMapper;
import de.campusshop.dispatch.model.Tariff;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class TariffHttpContractTest {
    private static final String KNOWN = """
            {"tariffCode":"TRF-1","serviceName":"Standard","baseFee":4.50,"pricePerKg":1.20,
             "fuelSurchargeRate":0.10,"transitDays":2,"catalogRevision":7}
            """;

    private final AtomicReference<String> request = new AtomicReference<>();
    private HttpServer server;

    @BeforeEach
    void startStub() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.start();
    }

    @AfterEach
    void stopStub() {
        server.stop(0);
    }

    @Test
    void requestsTheTariffPathAndMapsMoneyAndSurcharge() {
        respondWith(200, KNOWN);

        assertThat(client(2_000).findTariff("TRF-1")).hasValueSatisfying(tariff -> {
            assertThat(tariff.code()).isEqualTo("TRF-1");
            assertThat(tariff.serviceName()).isEqualTo("Standard");
            assertThat(tariff.baseFee()).isEqualByComparingTo("4.50");
            assertThat(tariff.pricePerKg()).isEqualByComparingTo("1.20");
            assertThat(tariff.fuelSurchargeRate()).isEqualByComparingTo("0.10");
        });
        assertThat(request.get()).isEqualTo("GET /tariffs/TRF-1");
    }

    @ParameterizedTest
    @ValueSource(ints = {404, 503, 204})
    void unavailableOrEmptyResponsesGiveNoTariff(int status) {
        respondWith(status, "");

        assertThat(client(2_000).findTariff("TRF-9")).isEmpty();
        assertThat(request.get()).isEqualTo("GET /tariffs/TRF-9");
    }

    @Test
    void invalidTariffJsonGivesNoTariff() {
        respondWith(200, "{");

        assertThat(client(2_000).findTariff("TRF-9")).isEmpty();
        assertThat(request.get()).isEqualTo("GET /tariffs/TRF-9");
    }

    @Test
    void readTimeoutGivesNoTariff() {
        var release = new CountDownLatch(1);
        server.createContext("/tariffs/", exchange -> {
            record(exchange);
            try (exchange) {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
            }
        });

        try {
            assertThat(client(400).findTariff("TRF-9")).isEmpty();
            assertThat(request.get()).isEqualTo("GET /tariffs/TRF-9");
        } finally {
            release.countDown();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"TRF-1", "TRF-500"})
    void simulationIncludesBothCatalogEdges(String code) {
        assertThat(new SimulationTariffClient().findTariff(code)).map(Tariff::code).contains(code);
    }

    @ParameterizedTest
    @ValueSource(strings = {"TRF-0", "TRF-501", "STANDARD"})
    void simulationExcludesOutOfRangeAndNonmatchingCodes(String code) {
        assertThat(new SimulationTariffClient().findTariff(code)).isEmpty();
    }

    private void respondWith(int status, String body) {
        server.createContext("/tariffs/", exchange -> {
            record(exchange);
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            try (exchange) {
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
                if (bytes.length > 0) {
                    exchange.getResponseBody().write(bytes);
                }
            }
        });
    }

    private void record(HttpExchange exchange) {
        request.set(exchange.getRequestMethod() + " " + exchange.getRequestURI());
    }

    private RestTariffClient client(int readTimeoutMs) {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(2));
        factory.setReadTimeout(Duration.ofMillis(readTimeoutMs));
        var restClient = RestClient.builder().requestFactory(factory)
                .baseUrl("http://127.0.0.1:" + server.getAddress().getPort()).build();
        return new RestTariffClient(restClient, new ManifestMapper());
    }
}
