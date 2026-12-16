package cc.riskswap.lookmate.common.exception;

import lombok.Getter;

@Getter
public class ApiException extends RuntimeException {
    private final int status;
    private final String code;
    private final Long retryAfterSeconds;
    private final String field;

    public ApiException(int status, String code, String message) {
        this(status, code, message, null);
    }

    public ApiException(int status, String code, String message, Long retryAfterSeconds) {
        this(status, code, message, retryAfterSeconds, null);
    }

    public static ApiException invalidField(String field, String message) {
        return new ApiException(400, "INVALID_ARGUMENT", message, null, field);
    }

    private ApiException(
            int status, String code, String message, Long retryAfterSeconds, String field) {
        super(message);
        this.field = field;
        this.status = status;
        this.code = code;
        this.retryAfterSeconds = retryAfterSeconds;
    }
}
