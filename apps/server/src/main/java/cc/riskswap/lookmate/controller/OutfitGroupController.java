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
@RequestMapping("/api/people/{personId}/outfit-groups")
public class OutfitGroupController {
    private final OutfitService service;

    @GetMapping
    public ApiResponse<PageDto<OutfitGroupDto>> list(
            @PathVariable String personId,
            @RequestParam(required = false) String page,
            @RequestParam(required = false) String pageSize,
            HttpServletRequest r) {
        return ApiResponses.ok(
                service.groups(CurrentUser.id(r), OutfitParameters.id(personId), page, pageSize),
                r);
    }

    @PostMapping
    public ApiResponse<OutfitGroupDto> create(
            @PathVariable String personId, @RequestBody String body, HttpServletRequest r) {
        return ApiResponses.ok(
                service.createGroup(
                        CurrentUser.id(r),
                        OutfitParameters.id(personId),
                        StrictRequestBody.parse(body, "name")),
                r);
    }

    @PatchMapping("/{id}")
    public ApiResponse<OutfitGroupDto> patch(
            @PathVariable String personId,
            @PathVariable String id,
            @RequestBody String body,
            HttpServletRequest r) {
        return ApiResponses.ok(
                service.patchGroup(
                        CurrentUser.id(r),
                        OutfitParameters.id(personId),
                        id,
                        StrictRequestBody.parse(body, "version", "name")),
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
        service.deleteGroup(CurrentUser.id(r), OutfitParameters.id(personId), id, version);
        return ApiResponses.ok(null, r);
    }
}
