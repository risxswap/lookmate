package cc.riskswap.lookmate.controller;

import cc.riskswap.lookmate.common.api.*;
import cc.riskswap.lookmate.common.model.dto.RecommendationDto;
import cc.riskswap.lookmate.common.model.param.RecordParameters;
import cc.riskswap.lookmate.common.util.CurrentUser;
import cc.riskswap.lookmate.service.RecommendationService;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/people/{personId}")
public class RecommendationController {
    private final RecommendationService service;

    @GetMapping("/recommendation")
    public ApiResponse<RecommendationDto> get(@PathVariable String personId, HttpServletRequest r) {
        return ApiResponses.ok(service.get(CurrentUser.id(r), RecordParameters.id(personId)), r);
    }

    @PutMapping("/recommendation")
    public ApiResponse<RecommendationDto> save(
            @PathVariable String personId, @RequestBody String body, HttpServletRequest r) {
        return ApiResponses.ok(
                service.save(CurrentUser.id(r), RecordParameters.id(personId), body), r);
    }

    @PostMapping("/material-uses")
    public ApiResponse<Map<String, Boolean>> recordUse(
            @PathVariable String personId, @RequestBody String body, HttpServletRequest r) {
        service.recordUse(CurrentUser.id(r), RecordParameters.id(personId), body);
        return ApiResponses.ok(Map.of("recorded", true), r);
    }

    @DeleteMapping("/material-uses")
    public ApiResponse<Map<String, Boolean>> clear(
            @PathVariable String personId, HttpServletRequest r) {
        service.clear(CurrentUser.id(r), RecordParameters.id(personId));
        return ApiResponses.ok(Map.of("cleared", true), r);
    }
}
