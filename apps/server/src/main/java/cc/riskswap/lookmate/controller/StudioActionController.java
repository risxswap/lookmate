package cc.riskswap.lookmate.controller;

import cc.riskswap.lookmate.common.api.ApiResponse;
import cc.riskswap.lookmate.common.api.ApiResponses;
import cc.riskswap.lookmate.common.exception.ApiException;
import cc.riskswap.lookmate.common.model.param.GenerationRequestBody;
import cc.riskswap.lookmate.common.util.CurrentUser;
import cc.riskswap.lookmate.service.StudioActionService;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/designs/{groupId}")
public class StudioActionController {
    private final StudioActionService actions;

    @PostMapping(value = "/retry", consumes = "application/json")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ApiResponse<Map<String, Object>> retry(
            @PathVariable String groupId,
            @RequestHeader("Idempotency-Key") String key,
            HttpServletRequest request)
            throws IOException {
        return ApiResponses.ok(
                actions.retry(
                        CurrentUser.id(request),
                        groupId,
                        key,
                        GenerationRequestBody.parse(request.getInputStream())),
                request);
    }

    @PostMapping("/resume")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ApiResponse<Map<String, Object>> resume(
            @PathVariable String groupId,
            @RequestHeader("Idempotency-Key") String key,
            HttpServletRequest request)
            throws IOException {
        if (request.getInputStream().read() != -1)
            throw new ApiException(400, "INVALID_ARGUMENT", "继续生成不接受请求正文");
        return ApiResponses.ok(actions.resume(CurrentUser.id(request), groupId, key), request);
    }
}
