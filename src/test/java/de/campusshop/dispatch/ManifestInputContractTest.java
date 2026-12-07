package de.campusshop.dispatch;

import de.campusshop.dispatch.service.ShipmentRegistrationService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;

import static de.campusshop.dispatch.ManifestExamples.STANDARD_PARCEL;
import static de.campusshop.dispatch.ManifestExamples.freshId;
import static de.campusshop.dispatch.ManifestExamples.manifest;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.startsWith;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "tariff-service.mode=simulation")
@AutoConfigureMockMvc
@ActiveProfiles("inmemory")
class ManifestInputContractTest {
    @Autowired private MockMvc mvc;
    @MockitoSpyBean private ShipmentRegistrationService registration;

    @Test
    void rejectsJsonNullBeforeRegistration() throws Exception {
        assertRejected("null", "manifest");
    }

    @ParameterizedTest
    @ValueSource(strings = {"non-uuid-manifest", "1-1-1-1-1"})
    void rejectsNoncanonicalManifestNumber(String number) throws Exception {
        assertRejected(manifest(number, freshId(), "2026-11-20", STANDARD_PARCEL), "manifestNo");
    }

    @Test
    void rejectsNoncanonicalCarrierIdentifier() throws Exception {
        assertRejected(manifest(freshId(), "non-uuid-carrier", "2026-11-20", STANDARD_PARCEL),
                "carrier.carrierId");
    }

    private void assertRejected(String payload, String field) throws Exception {
        mvc.perform(post("/dispatch/manifests").contentType(MediaType.APPLICATION_JSON).content(payload))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.violations").value(hasItem(startsWith(field + ":"))));
        verifyNoInteractions(registration);
    }
}
