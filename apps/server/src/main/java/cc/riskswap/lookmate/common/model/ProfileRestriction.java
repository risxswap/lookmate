package cc.riskswap.lookmate.common.model;

import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

/** Stable profile codes and the constraints carried into design generation. */
public enum ProfileRestriction {
    NO_TIGHT("不穿紧身款", Scope.OUTFIT),
    NO_MIDRIFF("不露腰腹", Scope.OUTFIT),
    NO_SHORTENING("不剪短头发", Scope.HAIRSTYLE),
    NO_LARGE_LOGOS("不穿大 Logo 款", Scope.OUTFIT),
    NO_SHORTS("不穿短裤", Scope.OUTFIT),
    NO_TANK_TOPS("不穿无袖背心", Scope.OUTFIT),
    NO_RIPPED_JEANS("不穿破洞牛仔裤", Scope.OUTFIT),
    NO_SLIPPERS("不穿拖鞋", Scope.OUTFIT),
    NO_SHAVED_SIDES("两侧不剃光", Scope.HAIRSTYLE),
    NO_HIGH_HEELS("不穿高跟鞋", Scope.OUTFIT),
    NO_SHORT_SKIRTS("不穿短裙", Scope.OUTFIT),
    NO_LOW_NECKLINES("不穿低领款", Scope.OUTFIT),
    NO_OPEN_BACK("不穿露背款", Scope.OUTFIT),
    NO_BANGS("不剪刘海", Scope.HAIRSTYLE);

    private static final Set<String> CODES =
            Arrays.stream(values()).map(Enum::name).collect(Collectors.toUnmodifiableSet());

    private enum Scope {
        OUTFIT,
        HAIRSTYLE
    }

    private final String generationText;
    private final Scope scope;

    ProfileRestriction(String generationText, Scope scope) {
        this.generationText = generationText;
        this.scope = scope;
    }

    public static Set<String> codes() {
        return CODES;
    }

    public boolean appliesTo(String designType) {
        return "OVERALL".equals(designType) || scope.name().equals(designType);
    }

    public String generationText() {
        return generationText;
    }
}
