package edu.zsc.ai.config.ai.model;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ProtocolErrorsTest {
    @Test void distinguishesAuthenticationPermissionAndMissingModelsWithoutLeakingProviderMessages() {
        int[] statuses={401,403,404};
        String[] types={"incorrect_api_key_error","permission_denied_error","resource_not_found_error"};
        String[] reasons={"MODEL_AUTH_FAILED","MODEL_ACCESS_DENIED","MODEL_UPSTREAM_NOT_FOUND"};
        for(int i=0;i<statuses.length;i++) {
            var error=ProtocolErrors.http(statuses[i],"{\"error\":{\"type\":\""+types[i]+"\",\"message\":\"secret-fixture-key\"}}");
            assertEquals(reasons[i],error.getReason());assertEquals(statuses[i],error.getUpstreamStatus());
            assertEquals(types[i],error.getUpstreamCode());assertNull(error.getCause());
            assertFalse(error.toString().contains("secret-fixture-key"));
        }
    }
    @Test void onlyKnownErrorTypesAreRetainedAndMalformedBodiesStillPreserveStatus() {
        for(var body:new String[]{"<html>secret-fixture-key</html>","{\"error\":{\"type\":\"secret-fixture-key\"}}","{broken"}) {
            var error=ProtocolErrors.http(403,body);
            assertEquals("MODEL_ACCESS_DENIED",error.getReason());assertEquals(403,error.getUpstreamStatus());
            assertNull(error.getUpstreamCode());assertFalse(error.toString().contains("secret-fixture-key"));
        }
    }
}
