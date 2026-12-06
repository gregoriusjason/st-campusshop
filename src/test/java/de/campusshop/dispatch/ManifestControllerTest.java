package de.campusshop.dispatch;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.campusshop.dispatch.controller.ManifestController;
import de.campusshop.dispatch.exception.DuplicateManifestException;
import de.campusshop.dispatch.service.ManifestReader;
import de.campusshop.dispatch.service.ShipmentRegistrationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Clock;
import java.util.function.Consumer;
import java.util.stream.Stream;

import static de.campusshop.dispatch.ManifestExamples.FIXED_TIME;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.startsWith;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(ManifestController.class)
@Import(ManifestReader.class)
class ManifestControllerTest {
    private static final String PATH = "/dispatch/manifests";
    private static final String MANIFEST_NO = "f74a78d5-6984-4ebf-9744-2491c2c2e75f";
    private static final String VALID = ManifestExamples.manifest(MANIFEST_NO,
            "b901b315-042f-4b98-8a46-c48bb47426d4", "2026-11-20", ManifestExamples.STANDARD_PARCEL);

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @MockitoBean private Clock clock;
    @MockitoBean private ShipmentRegistrationService registration;

    @BeforeEach
    void fixTime() {
        when(clock.instant()).thenReturn(FIXED_TIME);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidFields")
    void validatesFieldBeforeRegistration(String scenario, Consumer<ObjectNode> change, String field)
            throws Exception {
        var payload = (ObjectNode) json.readTree(VALID);
        change.accept(payload);

        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON).content(payload.toString()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.path").value(PATH))
                .andExpect(jsonPath("$.occurredAt").value(FIXED_TIME.toString()))
                .andExpect(jsonPath("$.violations").value(hasItem(startsWith(field + ":"))));

        verifyNoInteractions(registration);
    }

    static Stream<Arguments> invalidFields() {
        return Stream.of(
                invalid("missing manifest identifier", m -> m.remove("manifestNo"), "manifestNo"),
                invalid("blank manifest identifier", m -> m.put("manifestNo", " "), "manifestNo"),
                invalid("missing carrier", m -> m.remove("carrier"), "carrier"),
                invalid("blank carrier identifier", m -> carrier(m).put("carrierId", " "), "carrier.carrierId"),
                invalid("bad contact email", m -> carrier(m).put("contactEmail", "bad-email"), "carrier.contactEmail"),
                invalid("missing date", m -> m.remove("dispatchDate"), "dispatchDate"),
                invalid("empty parcel list", m -> m.putArray("parcels"), "parcels"),
                invalid("null parcel", m -> m.putArray("parcels").addNull(), "parcels[0].<list element>"),
                invalid("blank tariff code", m -> parcel(m).put("tariffCode", " "), "parcels[0].tariffCode"),
                invalid("missing parcel weight", m -> parcel(m).remove("weightKg"), "parcels[0].weightKg"),
                invalid("weight just below zero", m -> parcel(m).put("weightKg", -0.001), "parcels[0].weightKg"),
                invalid("zero weight", m -> parcel(m).put("weightKg", 0), "parcels[0].weightKg")
        );
    }

    @Test
    void distinguishesTruncatedJsonFromInvalidFieldType() throws Exception {
        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON).content("{"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("MALFORMED_MANIFEST"))
                .andExpect(jsonPath("$.violations").doesNotExist());

        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON)
                        .content(VALID.replace("2026-11-20", "2026-02-30")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.violations[0]").isString());

        verifyNoInteractions(registration);
    }

    @Test
    void forwardsTheSmallPositiveWeightBoundary() throws Exception {
        String payload = VALID.replace("2.5", "0.001");

        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON).content(payload))
                .andExpect(status().isCreated());

        verify(registration).register(org.mockito.ArgumentMatchers.argThat(manifest ->
                manifest.parcels().getFirst().weightKg().toPlainString().equals("0.001")), any());
    }

    @Test
    void mapsDuplicateAndUnexpectedWriteFailuresToStableProblems() throws Exception {
        when(registration.register(any(), any()))
                .thenThrow(new DuplicateManifestException(MANIFEST_NO))
                .thenThrow(new IllegalStateException("internal index diagnostic"));

        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON).content(VALID))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("DUPLICATE_MANIFEST"))
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString(MANIFEST_NO)));

        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON).content(VALID))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.errorCode").value("INTERNAL_ERROR"))
                .andExpect(jsonPath("$.detail").value("Unexpected server error"));
    }

    @Test
    void reportsIncorrectMethodAndContentTypeBeforeRegistration() throws Exception {
        mvc.perform(get(PATH))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(jsonPath("$.errorCode").value("REQUEST_REJECTED"));

        mvc.perform(post(PATH).contentType(MediaType.TEXT_PLAIN).content(VALID))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.errorCode").value("REQUEST_REJECTED"));

        verifyNoInteractions(registration);
    }

    private static Arguments invalid(String scenario, Consumer<ObjectNode> change, String field) {
        return Arguments.of(scenario, change, field);
    }

    private static ObjectNode carrier(ObjectNode manifest) {
        return (ObjectNode) manifest.get("carrier");
    }

    private static ObjectNode parcel(ObjectNode manifest) {
        return (ObjectNode) manifest.get("parcels").get(0);
    }
}
