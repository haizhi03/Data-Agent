package edu.zsc.ai.api.controller.db;

import edu.zsc.ai.domain.model.dto.request.db.ErDiagramNeighborsRequest;
import edu.zsc.ai.domain.model.dto.response.db.ErDiagramNeighborsResponse;
import edu.zsc.ai.domain.model.dto.response.db.ErDiagramResponse.ErTable;
import edu.zsc.ai.domain.service.db.ErDiagramNeighborsService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;
import java.util.List;

import static org.mockito.Mockito.*;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class TableErDiagramNeighborsControllerTest {
    private static final String PATH = "/api/tables/er-diagram/neighbors";
    private final ErDiagramNeighborsService service = mock(ErDiagramNeighborsService.class);
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(new TableController(null, null, service, null, null)).build();
    }

    @Test
    void exposesWrappedContractWithNullableScopeAndSeparateFlags() throws Exception {
        var request = new ErDiagramNeighborsRequest(14L,
                new ErDiagramNeighborsRequest.Table(null, "APP", "THE_SEED"), "both", BigDecimal.ZERO);
        when(service.load(request)).thenReturn(new ErDiagramNeighborsResponse(
                List.of(ErTable.builder().schema("APP").name("THE_SEED").columns(List.of()).build()),
                List.of(), false, true));

        mvc.perform(post(PATH).contentType(APPLICATION_JSON).content("""
                {"connectionId":14,"table":{"catalog":null,"schema":"APP","name":"THE_SEED"},"direction":"both","depth":0}
                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.tables[0].name").value("THE_SEED"))
                .andExpect(jsonPath("$.data.relations").isEmpty())
                .andExpect(jsonPath("$.data.truncated").value(false))
                .andExpect(jsonPath("$.data.metadataIncomplete").value(true))
                .andExpect(jsonPath("$.data.tableCount").doesNotExist());
        verify(service).load(request);
    }

    @Test
    void rejectsUnsupportedDepthDirectionAndBlankNameWithoutCallingService() throws Exception {
        String table = """
                {"connectionId":14,"table":{"name":"%s"},"direction":"%s","depth":%s}
                """;
        for (String request : List.of(table.formatted("T", "both", "3"), table.formatted("T", "both", "1.5"),
                table.formatted("T", "unspecified", "1"), table.formatted(" ", "outgoing", "1"))) {
            mvc.perform(post(PATH).contentType(APPLICATION_JSON).content(request))
                    .andExpect(status().isBadRequest());
        }
        verifyNoInteractions(service);
    }
}
