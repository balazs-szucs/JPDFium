package stirling.software.jpdfium;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.OptionalInt;

/**
 * Parses CSS color values into packed {@code 0xAARRGGBB} sRGB.
 *
 * <p>Supports the CSS Color 4 functional notations {@code rgb()}/{@code rgba()},
 * {@code hsl()}/{@code hsla()}, {@code hwb()}, {@code lab()}, {@code lch()},
 * {@code oklab()} and {@code oklch()}, plus the {@code #RGB}, {@code #RGBA},
 * {@code #RRGGBB} and {@code #RRGGBBAA} hex notations. Conversions use the exact
 * matrices from the CSS Color 4 sample code (section 19): Lab/LCH go through
 * D50 XYZ with Bradford adaptation to D65, Oklab/OkLCh through the LMS matrices,
 * and HWB through HSL. Out-of-gamut sRGB results are clipped to {@code [0, 1]}
 * (not CSS gamut mapped); in-gamut colors convert exactly.
 *
 * <p>Named colors and {@code currentcolor} are not resolved. A {@code none}
 * component behaves as zero, per spec section 4.4.
 */
public final class CssColor {

    private CssColor() {}

    // D50 white point from CIE x,y chromaticities (CSS Color 4 section 19).
    private static final double D50_X = 0.3457 / 0.3585;
    private static final double D50_Y = 1.0;
    private static final double D50_Z = (1.0 - 0.3457 - 0.3585) / 0.3585;

    private static final double EPSILON = 216.0 / 24389.0;
    private static final double KAPPA = 24389.0 / 27.0;

    // Bradford adaptation D50 -> D65 (CSS Color 4 section 19 sample code).
    private static final double[][] D50_TO_D65 = {
        {0.955473421488075, -0.02309845494876471, 0.06325924320057072},
        {-0.0283697093338637, 1.0099953980813041, 0.021041441191917323},
        {0.012314014864481998, -0.020507649298898964, 1.330365926242124}
    };

    // XYZ (D65) -> linear-light sRGB (CSS Color 4 section 19 sample code).
    private static final double[][] XYZ_TO_LIN_SRGB = {
        {12831.0 / 3959.0, -329.0 / 214.0, -1974.0 / 3959.0},
        {-851781.0 / 878810.0, 1648619.0 / 878810.0, 36519.0 / 878810.0},
        {705.0 / 12673.0, -2585.0 / 12673.0, 705.0 / 667.0}
    };

    // Oklab -> LMS (nonlinear) and LMS (linear) -> XYZ (D65); section 19 sample code.
    private static final double[][] OKLAB_TO_LMS = {
        {1.0, 0.3963377773761749, 0.2158037573099136},
        {1.0, -0.1055613458156586, -0.0638541728258133},
        {1.0, -0.0894841775298119, -1.2914855480194092}
    };
    private static final double[][] LMS_TO_XYZ = {
        {1.2268798758459243, -0.5578149944602171, 0.2813910456659647},
        {-0.0405757452148008, 1.1122868032803170, -0.0717110580655164},
        {-0.0763729366746601, -0.4214933324022432, 1.5869240198367816}
    };

    /**
     * Parses a CSS color into packed {@code 0xAARRGGBB}.
     *
     * @param css the color value, e.g. {@code "oklch(65% 0.15 270)"}
     * @return packed ARGB
     * @throws IllegalArgumentException if the value is not a supported, valid CSS color
     */
    public static int parse(String css) {
        return tryParse(css).orElseThrow(() ->
                new IllegalArgumentException("unsupported or invalid CSS color '" + css + "'"));
    }

    /** Like {@link #parse(String)} but empty instead of throwing. */
    public static OptionalInt tryParse(String css) {
        if (css == null) {
            return OptionalInt.empty();
        }
        try {
            return OptionalInt.of(parseOrThrow(css.trim().toLowerCase(Locale.ROOT)));
        } catch (IllegalArgumentException e) {
            return OptionalInt.empty();
        }
    }

    private static int parseOrThrow(String s) {
        if (s.startsWith("#")) {
            return parseHex(s.substring(1));
        }
        int open = s.indexOf('(');
        if (open <= 0 || !s.endsWith(")")) {
            throw new IllegalArgumentException(s);
        }
        String fn = s.substring(0, open).trim();
        String body = s.substring(open + 1, s.length() - 1).trim();
        return switch (fn) {
            case "rgb", "rgba" -> parseRgbLike(body, false);
            case "hsl", "hsla" -> parseRgbLike(body, true);
            case "hwb" -> parseHwb(body);
            case "lab" -> parseLabLike(body, false);
            case "lch" -> parseLabLike(body, true);
            case "oklab" -> parseOkLike(body, false);
            case "oklch" -> parseOkLike(body, true);
            default -> throw new IllegalArgumentException(fn);
        };
    }

    private record Parts(List<String> components, double alpha) {}

    /**
     * Splits a function body into component tokens and alpha. Modern syntax separates
     * components with whitespace and alpha with {@code /}; legacy comma syntax (rgb/hsl
     * only, per spec) separates alpha with a comma as the fourth component.
     */
    private static Parts split(String body, boolean legacyCommasAllowed) {
        double alpha = 1.0;
        String main = body;
        int slash = body.indexOf('/');
        if (slash >= 0) {
            if (body.indexOf('/', slash + 1) >= 0) {
                throw new IllegalArgumentException(body);
            }
            main = body.substring(0, slash).trim();
            String alphaToken = body.substring(slash + 1).trim();
            if (alphaToken.contains(" ") || alphaToken.contains(",")) {
                throw new IllegalArgumentException(body);
            }
            alpha = alphaValue(alphaToken);
        }
        List<String> tokens = new ArrayList<>();
        if (main.contains(",")) {
            if (!legacyCommasAllowed || slash >= 0) {
                throw new IllegalArgumentException(body);
            }
            for (String part : main.split(",", -1)) {
                String token = part.trim();
                if (token.isEmpty()) {
                    throw new IllegalArgumentException(body);
                }
                tokens.add(token);
            }
            if (tokens.size() == 4) {
                if (legacyCommasAllowed) {
                    alpha = alphaValue(tokens.remove(3));
                } else {
                    throw new IllegalArgumentException(body);
                }
            }
        } else {
            for (String token : main.split("\\s+")) {
                if (!token.isEmpty()) {
                    tokens.add(token);
                }
            }
        }
        if (tokens.size() != 3) {
            throw new IllegalArgumentException(body);
        }
        return new Parts(tokens, alpha);
    }

    private static int parseRgbLike(String body, boolean hsl) {
        Parts parts = split(body, true);
        List<String> c = parts.components();
        double alpha = parts.alpha();
        if (hsl) {
            double h = hue(c.get(0));
            double s = clamp(percentOrNumber(c.get(1)), 0, 100);
            double l = clamp(percentOrNumber(c.get(2)), 0, 100);
            return pack(hslToRgb(h, s / 100.0, l / 100.0), alpha);
        }
        double[] rgb = new double[3];
        for (int i = 0; i < 3; i++) {
            rgb[i] = rgbComponent(c.get(i));
        }
        return pack(rgb, alpha);
    }

    private static int parseHwb(String body) {
        Parts parts = split(body, false);
        List<String> c = parts.components();
        double h = hue(c.get(0));
        double white = percentOrNumber(c.get(1));
        double black = percentOrNumber(c.get(2));
        return pack(hwbToRgb(h, white, black), parts.alpha());
    }

    private static int parseLabLike(String body, boolean polar) {
        Parts parts = split(body, false);
        List<String> c = parts.components();
        double lightness = clamp(scaled(c.get(0), 100.0), 0, 100);
        double x;
        double y;
        if (polar) {
            double chroma = Math.max(0.0, scaled(c.get(1), 150.0));
            double h = hue(c.get(2));
            x = chroma * Math.cos(Math.toRadians(h));
            y = chroma * Math.sin(Math.toRadians(h));
        } else {
            x = scaled(c.get(1), 125.0);
            y = scaled(c.get(2), 125.0);
        }
        return pack(labToSrgb(lightness, x, y), parts.alpha());
    }

    private static int parseOkLike(String body, boolean polar) {
        Parts parts = split(body, false);
        List<String> c = parts.components();
        double lightness = clamp(scaled(c.get(0), 1.0), 0, 1);
        double a;
        double b;
        if (polar) {
            double chroma = Math.max(0.0, scaled(c.get(1), 0.4));
            double h = hue(c.get(2));
            a = chroma * Math.cos(Math.toRadians(h));
            b = chroma * Math.sin(Math.toRadians(h));
        } else {
            a = scaled(c.get(1), 0.4);
            b = scaled(c.get(2), 0.4);
        }
        return pack(oklabToSrgb(lightness, a, b), parts.alpha());
    }

    private static int parseHex(String hex) {
        if (hex.isEmpty() || hex.length() > 8) {
            throw new IllegalArgumentException(hex);
        }
        try {
            return switch (hex.length()) {
                case 3 -> {
                    int r = digit2(hex.charAt(0));
                    int g = digit2(hex.charAt(1));
                    int b = digit2(hex.charAt(2));
                    yield (0xFF << 24) | (r << 16) | (g << 8) | b;
                }
                case 4 -> {
                    int r = digit2(hex.charAt(0));
                    int g = digit2(hex.charAt(1));
                    int b = digit2(hex.charAt(2));
                    int a = digit2(hex.charAt(3));
                    yield (a << 24) | (r << 16) | (g << 8) | b;
                }
                case 6 -> (0xFF << 24) | Integer.parseInt(hex, 16);
                case 8 -> {
                    int v = Integer.parseInt(hex, 16);
                    yield ((v & 0xFF) << 24) | (v >>> 8);
                }
                default -> throw new IllegalArgumentException(hex);
            };
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(hex, e);
        }
    }

    private static int digit2(char c) {
        int d = Character.digit(c, 16);
        if (d < 0) {
            throw new IllegalArgumentException("hex digit " + c);
        }
        return d * 17;
    }

    // ---- Conversions (CSS Color 4 section 19 sample code) ----

    private static double[] labToSrgb(double l, double a, double b) {
        double[] xyz50 = labToXyz(l, a, b);
        double[] xyz65 = multiply(D50_TO_D65, xyz50);
        return gammaEncode(multiply(XYZ_TO_LIN_SRGB, xyz65));
    }

    private static double[] labToXyz(double l, double a, double b) {
        double fy = (l + 16.0) / 116.0;
        double fx = fy + a / 500.0;
        double fz = fy - b / 200.0;
        double xr = fx * fx * fx > EPSILON ? fx * fx * fx : (l / 116.0 + a / 500.0) * (116.0 / KAPPA);
        double yr = l > KAPPA * EPSILON ? fy * fy * fy : l / KAPPA;
        double zr = fz * fz * fz > EPSILON ? fz * fz * fz : (l / 116.0 - b / 200.0) * (116.0 / KAPPA);
        return new double[] {xr * D50_X, yr * D50_Y, zr * D50_Z};
    }

    private static double[] oklabToSrgb(double l, double a, double b) {
        double[] lmsNl = multiply(OKLAB_TO_LMS, new double[] {l, a, b});
        double[] lms = {lmsNl[0] * lmsNl[0] * lmsNl[0], lmsNl[1] * lmsNl[1] * lmsNl[1],
                lmsNl[2] * lmsNl[2] * lmsNl[2]};
        double[] xyz = multiply(LMS_TO_XYZ, lms);
        return gammaEncode(multiply(XYZ_TO_LIN_SRGB, xyz));
    }

    private static double[] hwbToRgb(double hueDeg, double whitePct, double blackPct) {
        double white = whitePct / 100.0;
        double black = blackPct / 100.0;
        if (white + black >= 1.0) {
            double gray = white / (white + black);
            return new double[] {gray, gray, gray};
        }
        double[] rgb = hslToRgb(hueDeg, 1.0, 0.5);
        for (int i = 0; i < 3; i++) {
            rgb[i] = rgb[i] * (1.0 - white - black) + white;
        }
        return rgb;
    }

    private static double[] hslToRgb(double hueDeg, double saturation, double lightness) {
        double h = (((hueDeg % 360.0) + 360.0) % 360.0) / 360.0;
        if (saturation == 0.0) {
            return new double[] {lightness, lightness, lightness};
        }
        double q = lightness < 0.5
                ? lightness * (1.0 + saturation)
                : lightness + saturation - lightness * saturation;
        double p = 2.0 * lightness - q;
        return new double[] {
            hueToRgb(p, q, h + 1.0 / 3.0),
            hueToRgb(p, q, h),
            hueToRgb(p, q, h - 1.0 / 3.0)
        };
    }

    private static double hueToRgb(double p, double q, double t) {
        if (t < 0) {
            t += 1;
        }
        if (t > 1) {
            t -= 1;
        }
        if (t < 1.0 / 6.0) {
            return p + (q - p) * 6.0 * t;
        }
        if (t < 1.0 / 2.0) {
            return q;
        }
        if (t < 2.0 / 3.0) {
            return p + (q - p) * (2.0 / 3.0 - t) * 6.0;
        }
        return p;
    }

    private static double[] gammaEncode(double[] linear) {
        double[] out = new double[3];
        for (int i = 0; i < 3; i++) {
            double v = linear[i];
            double abs = Math.abs(v);
            out[i] = abs > 0.0031308
                    ? Math.signum(v) * (1.055 * Math.pow(abs, 1.0 / 2.4) - 0.055)
                    : 12.92 * v;
        }
        return out;
    }

    private static double[] multiply(double[][] m, double[] v) {
        return new double[] {
            m[0][0] * v[0] + m[0][1] * v[1] + m[0][2] * v[2],
            m[1][0] * v[0] + m[1][1] * v[1] + m[1][2] * v[2],
            m[2][0] * v[0] + m[2][1] * v[1] + m[2][2] * v[2]
        };
    }

    // ---- Token parsing ----

    /** A component that is either a number or a percentage of {@code percentReference}. */
    private static double scaled(String token, double percentReference) {
        if (token.equals("none")) {
            return 0.0;
        }
        if (token.endsWith("%")) {
            return number(token.substring(0, token.length() - 1)) / 100.0 * percentReference;
        }
        return number(token);
    }

    /** A percentage-points component: {@code 50%} and bare {@code 50} both mean 50. */
    private static double percentOrNumber(String token) {
        if (token.equals("none")) {
            return 0.0;
        }
        return number(token.endsWith("%") ? token.substring(0, token.length() - 1) : token);
    }

    /** An sRGB channel: number in [0, 255] or percentage of 255. */
    private static double rgbComponent(String token) {
        if (token.equals("none")) {
            return 0.0;
        }
        double v = token.endsWith("%")
                ? number(token.substring(0, token.length() - 1)) / 100.0 * 255.0
                : number(token);
        return clamp(v, 0, 255) / 255.0;
    }

    private static double alphaValue(String token) {
        if (token.equals("none")) {
            return 0.0;
        }
        double v = token.endsWith("%")
                ? number(token.substring(0, token.length() - 1)) / 100.0
                : number(token);
        return clamp(v, 0, 1);
    }

    /** Hue in degrees, normalized to [0, 360). Accepts deg/grad/rad/turn or a bare number. */
    private static double hue(String token) {
        if (token.equals("none")) {
            return 0.0;
        }
        double degrees;
        if (token.endsWith("deg")) {
            degrees = number(token.substring(0, token.length() - 3));
        } else if (token.endsWith("grad")) {
            degrees = number(token.substring(0, token.length() - 4)) * 0.9;
        } else if (token.endsWith("rad")) {
            degrees = Math.toDegrees(number(token.substring(0, token.length() - 3)));
        } else if (token.endsWith("turn")) {
            degrees = number(token.substring(0, token.length() - 4)) * 360.0;
        } else {
            degrees = number(token);
        }
        if (!Double.isFinite(degrees)) {
            throw new IllegalArgumentException(token);
        }
        double normalized = degrees % 360.0;
        return normalized < 0 ? normalized + 360.0 : normalized;
    }

    private static double number(String token) {
        try {
            double v = Double.parseDouble(token);
            if (!Double.isFinite(v)) {
                throw new IllegalArgumentException(token);
            }
            return v;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(token, e);
        }
    }

    private static double clamp(double v, double min, double max) {
        return Math.max(min, Math.min(max, v));
    }

    private static int pack(double[] srgb, double alpha) {
        int a = (int) Math.round(clamp(alpha, 0, 1) * 255.0);
        int r = (int) Math.round(clamp(srgb[0], 0, 1) * 255.0);
        int g = (int) Math.round(clamp(srgb[1], 0, 1) * 255.0);
        int b = (int) Math.round(clamp(srgb[2], 0, 1) * 255.0);
        return (a << 24) | (r << 16) | (g << 8) | b;
    }
}
