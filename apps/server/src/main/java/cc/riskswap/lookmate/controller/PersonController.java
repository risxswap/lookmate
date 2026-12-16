package cc.riskswap.lookmate.controller;

import cc.riskswap.lookmate.common.api.ApiResponse;
import cc.riskswap.lookmate.common.api.ApiResponses;
import cc.riskswap.lookmate.common.model.dto.PageDto;
import cc.riskswap.lookmate.common.model.dto.PersonDto;
import cc.riskswap.lookmate.common.model.param.RecordParameters;
import cc.riskswap.lookmate.common.util.CurrentUser;
import cc.riskswap.lookmate.service.PersonService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/people")
public class PersonController {
    private final PersonService service;

    @GetMapping
    public ApiResponse<PageDto<PersonDto>> list(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String page,
            @RequestParam(required = false) String pageSize,
            HttpServletRequest r) {
        return ApiResponses.ok(service.list(CurrentUser.id(r), status, page, pageSize), r);
    }

    @GetMapping("/{id}")
    public ApiResponse<PersonDto> get(@PathVariable String id, HttpServletRequest r) {
        return ApiResponses.ok(service.get(CurrentUser.id(r), RecordParameters.id(id)), r);
    }

    @PostMapping
    public ApiResponse<PersonDto> create(@RequestBody String body, HttpServletRequest r) {
        return ApiResponses.ok(service.create(CurrentUser.id(r), body), r);
    }

    @PatchMapping("/{id}")
    public ApiResponse<PersonDto> patch(
            @PathVariable String id, @RequestBody String body, HttpServletRequest r) {
        return ApiResponses.ok(service.patch(CurrentUser.id(r), RecordParameters.id(id), body), r);
    }

    @PostMapping("/{id}/archive")
    public ApiResponse<PersonDto> archive(
            @PathVariable String id, @RequestBody String body, HttpServletRequest r) {
        return ApiResponses.ok(
                service.archive(CurrentUser.id(r), RecordParameters.id(id), body), r);
    }

    @PostMapping("/{id}/restore")
    public ApiResponse<PersonDto> restore(
            @PathVariable String id, @RequestBody String body, HttpServletRequest r) {
        return ApiResponses.ok(
                service.restore(CurrentUser.id(r), RecordParameters.id(id), body), r);
    }

    @PostMapping("/{id}/photo-consent")
    public ApiResponse<PersonDto> consent(
            @PathVariable String id, @RequestBody String body, HttpServletRequest r) {
        return ApiResponses.ok(
                service.consent(CurrentUser.id(r), RecordParameters.id(id), body), r);
    }
}
