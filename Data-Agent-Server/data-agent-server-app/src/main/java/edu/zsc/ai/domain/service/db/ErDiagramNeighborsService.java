package edu.zsc.ai.domain.service.db;

import edu.zsc.ai.domain.model.dto.request.db.ErDiagramNeighborsRequest;
import edu.zsc.ai.domain.model.dto.response.db.ErDiagramNeighborsResponse;

public interface ErDiagramNeighborsService {
    ErDiagramNeighborsResponse load(ErDiagramNeighborsRequest request);
}
