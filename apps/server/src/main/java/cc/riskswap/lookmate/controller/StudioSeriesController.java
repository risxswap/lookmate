package cc.riskswap.lookmate.controller;

import cc.riskswap.lookmate.common.api.*;
import cc.riskswap.lookmate.common.model.param.GenerationRequestBody;
import cc.riskswap.lookmate.common.util.CurrentUser;
import cc.riskswap.lookmate.service.StudioSeriesService;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/design-series/{id}")
@RequiredArgsConstructor
public class StudioSeriesController {
    private final StudioSeriesService series;

    @GetMapping("/shots")
    public ApiResponse<Map<String, Object>> shots(
            @PathVariable String id,
            @RequestParam(required = false) String page,
            @RequestParam(required = false) String pageSize,
            HttpServletRequest request) {
        return ApiResponses.ok(series.pageOf(CurrentUser.id(request), id, page, pageSize), request);
    }

    @PutMapping(value = "/cover", consumes = "application/json")
    public ApiResponse<Map<String, String>> cover(
            @PathVariable String id, HttpServletRequest request) throws IOException {
        return ApiResponses.ok(
                series.cover(
                        CurrentUser.id(request),
                        id,
                        GenerationRequestBody.parse(request.getInputStream())),
                request);
    }
}
