package cc.riskswap.lookmate.controller;

import cc.riskswap.lookmate.common.api.*;
import cc.riskswap.lookmate.common.exception.ApiException;
import cc.riskswap.lookmate.common.model.dto.CatalogFavoriteDto;
import cc.riskswap.lookmate.common.model.dto.PageDto;
import cc.riskswap.lookmate.common.model.param.CatalogQuery;
import cc.riskswap.lookmate.common.util.CurrentUser;
import cc.riskswap.lookmate.service.CatalogService;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/catalog-favorites")
public class CatalogFavoriteController {
    private final CatalogService catalogs;

    @GetMapping
    public ApiResponse<PageDto<Map<String, Object>>> list(
            @RequestParam(required = false) String kind,
            @ModelAttribute CatalogQuery query,
            HttpServletRequest request) {
        return ApiResponses.ok(catalogs.list(CurrentUser.id(request), kind, query, true), request);
    }

    @PutMapping("/{kind}/{key}")
    public ResponseEntity<ApiResponse<CatalogFavoriteDto>> favorite(
            @PathVariable String kind,
            @PathVariable String key,
            @RequestBody(required = false) String body,
            HttpServletRequest request) {
        rejectBody(body);
        var result = catalogs.favorite(CurrentUser.id(request), kind, key);
        return ResponseEntity.status(result.created() ? HttpStatus.CREATED : HttpStatus.OK)
                .body(ApiResponses.ok(result.data(), request));
    }

    @DeleteMapping("/{kind}/{key}")
    public ApiResponse<Void> unfavorite(
            @PathVariable String kind,
            @PathVariable String key,
            @RequestBody(required = false) String body,
            HttpServletRequest request) {
        rejectBody(body);
        catalogs.unfavorite(CurrentUser.id(request), kind, key);
        return ApiResponses.ok(null, request);
    }

    private static void rejectBody(String body) {
        if (body != null) throw new ApiException(400, "VALIDATION_ERROR", "此操作不接受请求字段");
    }
}
