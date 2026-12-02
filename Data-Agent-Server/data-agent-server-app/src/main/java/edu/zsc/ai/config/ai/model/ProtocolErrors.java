package edu.zsc.ai.config.ai.model;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.http.HttpStatus;

final class ProtocolErrors {
    private static final java.util.Set<String> SAFE_UPSTREAM_CODES = java.util.Set.of(
            "authentication_error","invalid_api_key","invalid_authentication_error","incorrect_api_key_error",
            "permission_error","permission_denied_error","resource_not_found_error","not_found_error",
            "invalid_request_error","rate_limit_error","rate_limit_exceeded","overloaded_error",
            "engine_overloaded_error","exceeded_current_quota_error","rate_limit_reached_error",
            "timeout_error","request_timeout","refusal","content_filter","content_policy_violation");
    private ProtocolErrors() {}
    static ModelIntegrationException safe(Throwable error) {
        for (int depth = 0; error != null && depth < 8; depth++, error = error.getCause()) {
            if (error instanceof ModelIntegrationException known) return known;
            if (error instanceof java.io.InterruptedIOException || error instanceof dev.langchain4j.exception.TimeoutException)
                return new ModelIntegrationException("MODEL_UPSTREAM_TIMEOUT", HttpStatus.GATEWAY_TIMEOUT);
        }
        return ProtocolJson.invalid();
    }
    static ModelIntegrationException incomplete(JsonNode details) {
        return new ModelIntegrationException(switch (details.path("reason").asText()) {
            case "max_output_tokens" -> "MODEL_OUTPUT_TRUNCATED";
            case "content_filter" -> "MODEL_REFUSED";
            default -> "MODEL_PROTOCOL_ERROR";
        }, HttpStatus.BAD_GATEWAY);
    }
    static ModelIntegrationException from(JsonNode error) {
        String type = error.path("code").asText(error.path("type").asText());
        String code = switch (type) {
            case "authentication_error", "invalid_api_key", "invalid_authentication_error", "incorrect_api_key_error" -> "MODEL_AUTH_FAILED";
            case "permission_error", "permission_denied_error" -> "MODEL_ACCESS_DENIED";
            case "resource_not_found_error", "not_found_error" -> "MODEL_UPSTREAM_NOT_FOUND";
            case "rate_limit_error", "rate_limit_exceeded", "overloaded_error" -> "MODEL_RATE_LIMITED";
            case "timeout_error", "request_timeout" -> "MODEL_UPSTREAM_TIMEOUT";
            case "refusal", "content_filter", "content_policy_violation" -> "MODEL_REFUSED";
            default -> "MODEL_PROTOCOL_ERROR";
        };
        return new ModelIntegrationException(code, HttpStatus.BAD_GATEWAY);
    }
    /** Never retain free-form provider messages: many echo credentials or request payloads. */
    static ModelIntegrationException http(int status,String body) {
        String type=null;
        if(body!=null)try {
            var error=ProtocolJson.parse(body).path("error");
            for(var field:java.util.List.of("code","type")) {
                String value=error.path(field).asText();
                if(SAFE_UPSTREAM_CODES.contains(value)){type=value;break;}
            }
        }catch(RuntimeException ignored) { /* Preserve HTTP classification for HTML/malformed errors. */ }
        String code=switch(status) {
            case 401 -> "MODEL_AUTH_FAILED";
            case 403 -> "MODEL_ACCESS_DENIED";
            case 404 -> "MODEL_UPSTREAM_NOT_FOUND";
            case 429 -> "MODEL_RATE_LIMITED";
            case 408,504 -> "MODEL_UPSTREAM_TIMEOUT";
            default -> "MODEL_PROTOCOL_ERROR";
        };
        return new ModelIntegrationException(code,HttpStatus.BAD_GATEWAY,status,type);
    }
}
