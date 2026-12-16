package cc.riskswap.lookmate.controller;

import cc.riskswap.lookmate.common.api.ApiResponse;
import cc.riskswap.lookmate.common.api.ApiResponses;
import cc.riskswap.lookmate.common.exception.ApiException;
import cc.riskswap.lookmate.common.util.CurrentUser;
import cc.riskswap.lookmate.service.DesignLifecycleService;
import cc.riskswap.lookmate.service.RecordsService;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/designs/{group}")
@RequiredArgsConstructor
public class DesignLifecycleController {
    private final RecordsService records;
    private final DesignLifecycleService lifecycle;

    @RequestMapping(
            value = {"/favorite", "/shots/{shot}/favorite"},
            method = {RequestMethod.PUT, RequestMethod.DELETE})
    public ApiResponse<Map<String, Boolean>> favorite(
            @PathVariable String group,
            @PathVariable(required = false) String shot,
            @RequestBody(required = false) byte[] body,
            HttpServletRequest request) {
        noBody(body);
        boolean add = "PUT".equals(request.getMethod());
        records.setFavorite(CurrentUser.id(request), group, shot, add);
        return ApiResponses.ok(Map.of("favorited", add), request);
    }

    @DeleteMapping
    public ApiResponse<Void> remove(
            @PathVariable String group,
            @RequestBody(required = false) byte[] body,
            HttpServletRequest request) {
        noBody(body);
        lifecycle.remove(CurrentUser.id(request), group);
        return ApiResponses.ok(null, request);
    }

    @DeleteMapping("/shots/{shot}")
    public ApiResponse<Object> removeShot(
            @PathVariable String group,
            @PathVariable String shot,
            @RequestBody(required = false) byte[] body,
            HttpServletRequest request) {
        noBody(body);
        return ApiResponses.ok(lifecycle.removeShot(CurrentUser.id(request), group, shot), request);
    }

    @PostMapping("/hide")
    public ApiResponse<Void> hide(
            @PathVariable String group,
            @RequestBody(required = false) byte[] body,
            HttpServletRequest request) {
        noBody(body);
        lifecycle.hide(CurrentUser.id(request), group);
        return ApiResponses.ok(null, request);
    }

    private static void noBody(byte[] body) {
        if (body != null && body.length > 0)
            throw new ApiException(400, "VALIDATION_ERROR", "此操作不接受请求正文");
    }
}
