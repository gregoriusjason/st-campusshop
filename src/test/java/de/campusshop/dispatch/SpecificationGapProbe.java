package de.campusshop.dispatch;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static de.campusshop.dispatch.ManifestExamples.STANDARD_PARCEL;
import static de.campusshop.dispatch.ManifestExamples.freshId;
import static de.campusshop.dispatch.ManifestExamples.manifest;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Opt-in specification checks that expose current gaps in the existing service. */
@SpringBootTest(properties = "tariff-service.mode=simulation")
@AutoConfigureMockMvc
@ActiveProfiles("inmemory")
class SpecificationGapProbe {
    private static final String PATH = "/dispatch/manifests";
    @Autowired private MockMvc mvc;

    @Test
    void nullJsonRequiresAClientErrorForMissingManifestFields() throws Exception {
        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON).content("null"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void manifestNumberMustUseTheCanonicalIdentifierFormat() throws Exception {
        String payload = manifest("non-uuid-manifest", freshId(), "2026-11-20", STANDARD_PARCEL);
        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON).content(payload))
                .andExpect(status().isBadRequest());
    }
}
