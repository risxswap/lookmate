package cc.riskswap.lookmate.controller;

import cc.riskswap.lookmate.common.api.ApiResponse;
import cc.riskswap.lookmate.common.api.ApiResponses;
import cc.riskswap.lookmate.common.exception.ApiException;
import cc.riskswap.lookmate.common.model.dto.*;
import cc.riskswap.lookmate.common.model.param.RecordParameters;
import cc.riskswap.lookmate.common.model.param.StrictRequestBody;
import cc.riskswap.lookmate.common.util.CurrentUser;
import cc.riskswap.lookmate.service.WardrobeService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/people/{personId}/dresses")
public class WardrobeController {
    private final WardrobeService wardrobe;

    @GetMapping
    public ApiResponse<PageDto<DressDto>> list(
            @PathVariable String personId,
            @RequestParam(required = false) String page,
            @RequestParam(required = false) String pageSize,
            @RequestParam(required = false) String categoryId,
            HttpServletRequest r) {
        return ApiResponses.ok(
                wardrobe.list(
                        CurrentUser.id(r),
                        RecordParameters.id(personId),
                        page,
                        pageSize,
                        categoryId),
                r);
    }

    @GetMapping("/{id}")
    public ApiResponse<DressDto> detail(
            @PathVariable String personId, @PathVariable String id, HttpServletRequest r) {
        return ApiResponses.ok(
                wardrobe.detail(CurrentUser.id(r), RecordParameters.id(personId), id), r);
    }

    @PostMapping
    public ApiResponse<DressDto> create(
            @PathVariable String personId, @RequestBody String body, HttpServletRequest r) {
        return ApiResponses.ok(
                wardrobe.create(
                        CurrentUser.id(r),
                        RecordParameters.id(personId),
                        StrictRequestBody.parse(
                                body, "name", "categoryId", "color", "seasons", "notes", "images")),
                r);
    }

    @PatchMapping("/{id}")
    public ApiResponse<DressDto> patch(
            @PathVariable String personId,
            @PathVariable String id,
            @RequestBody String body,
            HttpServletRequest r) {
        return ApiResponses.ok(
                wardrobe.patch(
                        CurrentUser.id(r),
                        RecordParameters.id(personId),
                        id,
                        StrictRequestBody.parse(
                                body,
                                "name",
                                "categoryId",
                                "color",
                                "seasons",
                                "notes",
                                "images",
                                "version")),
                r);
    }

    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(
            @PathVariable String personId,
            @PathVariable String id,
            @RequestParam String version,
            @RequestBody(required = false) byte[] body,
            HttpServletRequest r) {
        if (body != null && body.length > 0)
            throw new ApiException(400, "VALIDATION_ERROR", "此操作不接受请求正文");
        wardrobe.delete(CurrentUser.id(r), RecordParameters.id(personId), id, version);
        return ApiResponses.ok(null, r);
    }

    @PatchMapping("/{id}/images/{imageId}")
    public ApiResponse<DressDto> manual(
            @PathVariable String personId,
            @PathVariable String id,
            @PathVariable String imageId,
            @RequestBody String body,
            HttpServletRequest r) {
        return ApiResponses.ok(
                wardrobe.manual(
                        CurrentUser.id(r),
                        RecordParameters.id(personId),
                        id,
                        imageId,
                        StrictRequestBody.parse(
                                body, "version", "manualFeatures", "resetFeatureKeys")),
                r);
    }

    @PostMapping("/{id}/recognition-retry")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ApiResponse<DressRecognitionDto> retry(
            @PathVariable String personId,
            @PathVariable String id,
            @RequestBody String body,
            HttpServletRequest r) {
        return ApiResponses.ok(
                wardrobe.retry(
                        CurrentUser.id(r),
                        RecordParameters.id(personId),
                        id,
                        StrictRequestBody.parse(body, "recognitionId", "confirmUnknown")),
                r);
    }
}
