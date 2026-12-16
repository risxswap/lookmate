package cc.riskswap.lookmate.controller;

import cc.riskswap.lookmate.common.api.*;
import cc.riskswap.lookmate.common.model.dto.*;
import cc.riskswap.lookmate.common.model.param.OutfitParameters;
import cc.riskswap.lookmate.common.model.param.StrictRequestBody;
import cc.riskswap.lookmate.common.util.CurrentUser;
import cc.riskswap.lookmate.service.OutfitService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/people/{personId}/outfits")
public class OutfitController {
    private final OutfitService service;

    @GetMapping
    public ApiResponse<PageDto<OutfitDto>> list(
            @PathVariable String personId,
            @RequestParam(required = false) String page,
            @RequestParam(required = false) String pageSize,
            @RequestParam(required = false) String groupId,
            @RequestParam(required = false) String scene,
            HttpServletRequest r) {
        return ApiResponses.ok(
                service.list(
                        CurrentUser.id(r),
                        OutfitParameters.id(personId),
                        page,
                        pageSize,
                        groupId,
                        scene),
                r);
    }

    @PostMapping
    public ApiResponse<OutfitDto> create(
            @PathVariable String personId, @RequestBody String body, HttpServletRequest r) {
        return ApiResponses.ok(
                service.create(
                        CurrentUser.id(r),
                        OutfitParameters.id(personId),
                        StrictRequestBody.parse(
                                body, "name", "note", "pinned", "dressIds", "groupIds")),
                r);
    }

    @PatchMapping("/{id}")
    public ApiResponse<OutfitDto> patch(
            @PathVariable String personId,
            @PathVariable String id,
            @RequestBody String body,
            HttpServletRequest r) {
        return ApiResponses.ok(
                service.patch(
                        CurrentUser.id(r),
                        OutfitParameters.id(personId),
                        id,
                        StrictRequestBody.parse(
                                body, "version", "name", "note", "pinned", "dressIds", "groupIds")),
                r);
    }

    @PutMapping("/{id}/scenes")
    public ApiResponse<OutfitDto> scenes(
            @PathVariable String personId,
            @PathVariable String id,
            @RequestBody String body,
            HttpServletRequest r) {
        return ApiResponses.ok(
                service.setScenes(
                        CurrentUser.id(r),
                        OutfitParameters.id(personId),
                        id,
                        StrictRequestBody.parse(body, "version", "scenes")),
                r);
    }

    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(
            @PathVariable String personId,
            @PathVariable String id,
            @RequestParam String version,
            @RequestBody(required = false) byte[] body,
            HttpServletRequest r) {
        if (body != null && body.length > 0) throw OutfitParameters.invalid();
        service.delete(CurrentUser.id(r), OutfitParameters.id(personId), id, version);
        return ApiResponses.ok(null, r);
    }

    @GetMapping("/{id}")
    public ApiResponse<OutfitDto> detail(
            @PathVariable String personId, @PathVariable String id, HttpServletRequest r) {
        return ApiResponses.ok(
                service.detail(CurrentUser.id(r), OutfitParameters.id(personId), id), r);
    }

    @PostMapping("/from-design/{groupId}")
    public ApiResponse<OutfitDto> fromDesign(
            @PathVariable String personId,
            @PathVariable String groupId,
            @RequestBody String body,
            HttpServletRequest r) {
        return ApiResponses.ok(
                service.fromDesign(
                        CurrentUser.id(r),
                        OutfitParameters.id(personId),
                        groupId,
                        StrictRequestBody.parse(body, "shotId", "name", "pinned", "groupIds")),
                r);
    }
}
