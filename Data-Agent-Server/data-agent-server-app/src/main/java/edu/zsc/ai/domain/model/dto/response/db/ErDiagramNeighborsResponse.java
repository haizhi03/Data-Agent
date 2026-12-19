package edu.zsc.ai.domain.model.dto.response.db;

import edu.zsc.ai.domain.model.dto.response.db.ErDiagramResponse.ErRelation;
import edu.zsc.ai.domain.model.dto.response.db.ErDiagramResponse.ErTable;

import java.util.List;

public record ErDiagramNeighborsResponse(
        List<ErTable> tables,
        List<ErRelation> relations,
        boolean truncated,
        boolean metadataIncomplete) {
}
