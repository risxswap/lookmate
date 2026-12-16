package cc.riskswap.lookmate.controller;

import cc.riskswap.lookmate.common.api.ApiResponse;
import cc.riskswap.lookmate.common.api.ApiResponses;
import cc.riskswap.lookmate.common.model.dto.*;
import cc.riskswap.lookmate.common.model.param.ProfileParameters;
import cc.riskswap.lookmate.common.model.param.RecordParameters;
import cc.riskswap.lookmate.common.util.CurrentUser;
import cc.riskswap.lookmate.service.PersonProfileService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/people/{personId}")
public class PersonProfileController {
    private final PersonProfileService service;

    @GetMapping("/profile")
    public ApiResponse<ProfileDto> get(@PathVariable String personId, HttpServletRequest request) {
        return ApiResponses.ok(
                service.get(CurrentUser.id(request), RecordParameters.id(personId)), request);
    }

    @PutMapping(value = "/profile/form", consumes = "application/json")
    public ApiResponse<ProfileDto> saveForm(
            @PathVariable String personId, @RequestBody String body, HttpServletRequest request) {
        return ApiResponses.ok(
                service.saveForm(
                        CurrentUser.id(request),
                        RecordParameters.id(personId),
                        ProfileParameters.parse(body)),
                request);
    }

    @GetMapping("/measurements")
    public ApiResponse<PageDto<MeasurementDto>> measurements(
            @PathVariable String personId,
            @RequestParam(required = false) String page,
            @RequestParam(required = false) String pageSize,
            HttpServletRequest request) {
        return ApiResponses.ok(
                service.measurements(
                        CurrentUser.id(request), RecordParameters.id(personId), page, pageSize),
                request);
    }

    @PostMapping(value = "/measurements", consumes = "application/json")
    public ApiResponse<MeasurementSaveDto> createMeasurement(
            @PathVariable String personId, @RequestBody String body, HttpServletRequest request) {
        return ApiResponses.ok(
                service.createMeasurement(
                        CurrentUser.id(request),
                        RecordParameters.id(personId),
                        ProfileParameters.parse(body)),
                request);
    }

    @PatchMapping(value = "/current-measurement", consumes = "application/json")
    public ApiResponse<ProfileDto> saveCurrentMeasurement(
            @PathVariable String personId, @RequestBody String body, HttpServletRequest request) {
        return ApiResponses.ok(
                service.saveCurrentMeasurement(
                        CurrentUser.id(request),
                        RecordParameters.id(personId),
                        ProfileParameters.parse(body)),
                request);
    }

    @PutMapping(value = "/current-measurement", consumes = "application/json")
    public ApiResponse<ProfileDto> currentMeasurement(
            @PathVariable String personId, @RequestBody String body, HttpServletRequest request) {
        return ApiResponses.ok(
                service.currentMeasurement(
                        CurrentUser.id(request),
                        RecordParameters.id(personId),
                        ProfileParameters.parse(body)),
                request);
    }

    @DeleteMapping(value = "/measurements/{id}", consumes = "application/json")
    public ApiResponse<Void> deleteMeasurement(
            @PathVariable String personId,
            @PathVariable String id,
            @RequestBody String body,
            HttpServletRequest request) {
        service.deleteMeasurement(
                CurrentUser.id(request),
                RecordParameters.id(personId),
                id,
                ProfileParameters.parse(body));
        return ApiResponses.ok(null, request);
    }
}
