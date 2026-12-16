package cc.riskswap.lookmate.controller;

import cc.riskswap.lookmate.common.api.ApiResponse;
import cc.riskswap.lookmate.common.api.ApiResponses;
import cc.riskswap.lookmate.common.model.dto.PersonPhotosDto;
import cc.riskswap.lookmate.common.model.param.PersonParameters;
import cc.riskswap.lookmate.common.model.param.RecordParameters;
import cc.riskswap.lookmate.common.util.CurrentUser;
import cc.riskswap.lookmate.service.PersonPhotoService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/people/{personId}/photos")
public class PersonPhotoController {
    private final PersonPhotoService service;

    @GetMapping
    public ApiResponse<PersonPhotosDto> list(
            @PathVariable String personId, HttpServletRequest request) {
        return ApiResponses.ok(
                service.list(CurrentUser.id(request), RecordParameters.id(personId)), request);
    }

    @PostMapping
    public ApiResponse<PersonPhotosDto> save(
            @PathVariable String personId, @RequestBody String body, HttpServletRequest request) {
        return ApiResponses.ok(
                service.save(CurrentUser.id(request), RecordParameters.id(personId), body),
                request);
    }

    @DeleteMapping("/{photoId}")
    public ApiResponse<PersonPhotosDto> delete(
            @PathVariable String personId,
            @PathVariable String photoId,
            HttpServletRequest request) {
        var versions = request.getParameterValues("version");
        if (versions == null || versions.length != 1 || request.getParameterMap().size() != 1)
            throw PersonParameters.invalid();
        return ApiResponses.ok(
                service.delete(
                        CurrentUser.id(request),
                        RecordParameters.id(personId),
                        RecordParameters.id(photoId),
                        PersonParameters.version(versions[0])),
                request);
    }
}
