package cc.riskswap.lookmate.controller;

import cc.riskswap.lookmate.common.api.*;
import cc.riskswap.lookmate.common.model.dto.PageDto;
import cc.riskswap.lookmate.common.model.dto.RecommendedPageDto;
import cc.riskswap.lookmate.common.model.param.CatalogQuery;
import cc.riskswap.lookmate.common.model.param.RecommendationQuery;
import cc.riskswap.lookmate.common.util.CurrentUser;
import cc.riskswap.lookmate.service.CatalogService;
import cc.riskswap.lookmate.service.RecommendedCatalogService;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/catalogs/{kind}")
public class CatalogController {
    private final CatalogService catalogs;
    private final RecommendedCatalogService recommendations;

    @GetMapping(params = "scope=recommended")
    public ApiResponse<RecommendedPageDto> recommendations(
            @PathVariable String kind,
            @ModelAttribute CatalogQuery query,
            @ModelAttribute RecommendationQuery selection,
            HttpServletRequest request) {
        return ApiResponses.ok(
                recommendations.list(CurrentUser.id(request), kind, query, selection), request);
    }

    @GetMapping
    public ApiResponse<PageDto<Map<String, Object>>> list(
            @PathVariable String kind,
            @ModelAttribute CatalogQuery query,
            HttpServletRequest request) {
        return ApiResponses.ok(catalogs.list(CurrentUser.id(request), kind, query, false), request);
    }

    @GetMapping("/categories")
    public ApiResponse<List<String>> categories(
            @PathVariable String kind, HttpServletRequest request) {
        CurrentUser.id(request);
        return ApiResponses.ok(catalogs.categories(kind), request);
    }

    @GetMapping("/{key}")
    public ApiResponse<Map<String, Object>> detail(
            @PathVariable String kind, @PathVariable String key, HttpServletRequest request) {
        return ApiResponses.ok(catalogs.detail(CurrentUser.id(request), kind, key), request);
    }

    @GetMapping("/assets/{version}/{filename}/access")
    public ApiResponse<Map<String, Object>> access(
            @PathVariable String kind,
            @PathVariable String version,
            @PathVariable String filename,
            @RequestParam(defaultValue = "THUMBNAIL") String variant,
            HttpServletRequest request) {
        CurrentUser.id(request);
        return ApiResponses.ok(catalogs.access(kind, version, filename, variant), request);
    }
}
