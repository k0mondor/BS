package com.bs.approval;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class BootstrapSmokeTest {
    @Autowired
    private MockMvc mvc;

    @Test
    void defaultProfileStartsWithoutDatabaseAndExposesStatus() throws Exception {
        mvc.perform(get("/api/v1/system/status"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("OK"))
                .andExpect(jsonPath("$.data.database").value("NOT_CONFIGURED"))
                .andExpect(jsonPath("$.requestId").isNotEmpty());
        mvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));
    }

    @Test
    void unknownEndpointsAreNotPublic() throws Exception {
        mvc.perform(get("/api/v1/applications")).andExpect(status().isUnauthorized());
    }
}
