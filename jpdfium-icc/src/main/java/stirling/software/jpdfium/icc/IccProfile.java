package stirling.software.jpdfium.icc;

import java.awt.color.ICC_Profile;
import java.util.Arrays;
import java.util.Objects;

/**
 * One ICC profile available to JPDFium.
 *
 * <p>Instances are immutable. {@link #data()} returns a defensive copy so a
 * caller cannot corrupt the profile retained by the registry.
 */
public final class IccProfile {

    /** Where the profile came from. */
    public enum Source {
        /** Built into the JDK or the JPDFium compact-CMYK fallback. */
        BUNDLED,
        /** Discovered in an operating-system colour-profile directory. */
        SYSTEM
    }

    private final String name;
    private final String description;
    private final Source source;
    private final byte[] data;
    private final ICC_Profile profile;

    private IccProfile(String name, String description, Source source, byte[] data,
                       ICC_Profile profile) {
        this.name = name;
        this.description = description;
        this.source = source;
        this.data = data;
        this.profile = profile;
    }

    static IccProfile fromBytes(String name, String description, Source source, byte[] data) {
        Objects.requireNonNull(data, "data");
        byte[] copy = data.clone();
        return new IccProfile(name, description, source, copy, ICC_Profile.getInstance(copy));
    }

    /** Short display name, normally the file name without its extension. */
    public String name() {
        return name;
    }

    /** Human-readable description, normally the file name. */
    public String description() {
        return description;
    }

    /** Origin of this profile. */
    public Source source() {
        return source;
    }

    /** ICC colour-space type, for example {@code TYPE_CMYK}. */
    public int colorSpaceType() {
        return profile.getColorSpaceType();
    }

    /** Number of device channels: 1 gray, 3 RGB, 4 CMYK. */
    public int components() {
        return profile.getNumComponents();
    }

    /** True when this is a four-channel CMYK profile. */
    public boolean isCmyk() {
        return components() == 4 && colorSpaceType() == java.awt.color.ColorSpace.TYPE_CMYK;
    }

    /** Defensive copy of the raw ICC bytes. */
    public byte[] data() {
        return data.clone();
    }

    @Override
    public String toString() {
        return name + " [" + source + ", " + components() + " components]";
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof IccProfile profile
                && name.equals(profile.name)
                && source == profile.source
                && Arrays.equals(data, profile.data);
    }

    @Override
    public int hashCode() {
        return 31 * Objects.hash(name, source) + Arrays.hashCode(data);
    }
}
