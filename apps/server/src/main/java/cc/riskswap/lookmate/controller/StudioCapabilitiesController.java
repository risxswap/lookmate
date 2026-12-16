package cc.riskswap.lookmate.controller;

import cc.riskswap.lookmate.common.api.*;
import cc.riskswap.lookmate.common.util.CurrentUser;
import cc.riskswap.lookmate.service.StudioPreviewService;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/studio")
public class StudioCapabilitiesController {
    private final StudioPreviewService preview;

    @GetMapping("/capabilities")
    public ApiResponse<Map<String, Object>> capabilities(HttpServletRequest request) {
        CurrentUser.id(request);
        return ApiResponses.ok(preview.capabilities(), request);
    }
}
