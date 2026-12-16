package cc.riskswap.lookmate.controller;

import cc.riskswap.lookmate.common.api.ApiResponse;
import cc.riskswap.lookmate.common.api.ApiResponses;
import cc.riskswap.lookmate.common.model.dto.DressCategoryDto;
import cc.riskswap.lookmate.service.WardrobeService;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/dresses/categories")
public class DressCategoryController {
    private final WardrobeService wardrobe;

    @GetMapping
    public ApiResponse<List<DressCategoryDto>> categories(HttpServletRequest r) {
        return ApiResponses.ok(wardrobe.categories(), r);
    }
}
