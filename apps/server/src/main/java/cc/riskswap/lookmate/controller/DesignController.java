package cc.riskswap.lookmate.controller;

import cc.riskswap.lookmate.common.api.ApiResponse;
import cc.riskswap.lookmate.common.api.ApiResponses;
import cc.riskswap.lookmate.common.model.dto.*;
import cc.riskswap.lookmate.common.model.param.GenerationRequestBody;
import cc.riskswap.lookmate.common.util.CurrentUser;
import cc.riskswap.lookmate.service.StudioPreviewService;
import cc.riskswap.lookmate.service.StudioRecordsService;
import cc.riskswap.lookmate.service.StudioSubmissionService;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/designs")
public class DesignController {
    private final StudioPreviewService previews;
    private final StudioSubmissionService submissions;
    private final StudioRecordsService records;

    @GetMapping
    public ApiResponse<PageDto<StudioRecordDto>> designs(
            @RequestParam(required = false) String page,
            @RequestParam(required = false) String pageSize,
            @RequestParam(required = false) String personId,
            @RequestParam(required = false) String kind,
            HttpServletRequest request) {
        return ApiResponses.ok(
                records.designs(CurrentUser.id(request), page, pageSize, personId, kind), request);
    }

    @GetMapping("/tasks")
    public ApiResponse<PageDto<StudioRecordDto>> tasks(
            @RequestParam(required = false) String page,
            @RequestParam(required = false) String pageSize,
            HttpServletRequest request) {
        return ApiResponses.ok(records.tasks(CurrentUser.id(request), page, pageSize), request);
    }

    @GetMapping("/{id}/rounds")
    public ApiResponse<PageDto<StudioRecordDto>> rounds(
            @PathVariable String id,
            @RequestParam(required = false) String page,
            @RequestParam(required = false) String pageSize,
            HttpServletRequest request) {
        return ApiResponses.ok(
                records.rounds(CurrentUser.id(request), id, page, pageSize), request);
    }

    @GetMapping("/{id}")
    public ApiResponse<StudioRecordDto> detail(
            @PathVariable String id, HttpServletRequest request) {
        return ApiResponses.ok(records.detail(CurrentUser.id(request), id), request);
    }

    @PostMapping(value = "/preview", consumes = "application/json")
    public ApiResponse<Map<String, Object>> preview(HttpServletRequest request) throws IOException {
        return ApiResponses.ok(
                previews.preview(
                        CurrentUser.id(request),
                        GenerationRequestBody.parse(request.getInputStream())),
                request);
    }

    @PostMapping(consumes = "application/json")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ApiResponse<Map<String, Object>> submit(
            @RequestHeader("Idempotency-Key") String key, HttpServletRequest request)
            throws IOException {
        return ApiResponses.ok(
                submissions.submit(
                        CurrentUser.id(request),
                        key,
                        GenerationRequestBody.parse(request.getInputStream())),
                request);
    }

    @GetMapping("/by-request/{key}")
    public ApiResponse<Map<String, Object>> byKey(
            @PathVariable String key, HttpServletRequest request) {
        return ApiResponses.ok(submissions.byKey(CurrentUser.id(request), key), request);
    }
}
