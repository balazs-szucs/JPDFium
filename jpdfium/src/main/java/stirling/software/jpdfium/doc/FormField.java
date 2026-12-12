package stirling.software.jpdfium.doc;

import stirling.software.jpdfium.model.Rect;
import java.util.List;

/**
 * A form field read from a PDF widget annotation.
 *
 * <p>{@link #fieldFlags()} is the raw field {@code /Ff} integer (ISO 32000-1
 * Tables 220-222). Bits are <b>reused per field type</b>: the same mask means
 * different things for text ({@link FormFieldType#TEXT}), button
 * (checkbox/radio/pushbutton) and choice (combo/listbox) fields, so every
 * accessor below documents which type it applies to. {@link #readOnly()} and
 * {@link #required()} are the two common bits (1 and 2), kept as components
 * for existing callers and always derived from {@code fieldFlags}.
 */
public record FormField(
        int pageIndex,
        String name,
        FormFieldType type,
        String value,
        String exportValue,
        boolean checked,
        boolean readOnly,
        boolean required,
        String tooltip,
        List<String> options,
        List<Integer> selectedOptionIndices,
        Rect rect,
        int fieldFlags
) {
    // ISO 32000-1 field-flag masks. Spec bit numbers are 1-based; mask = 1 << (bit - 1).
    // Common (all types): bit 1 ReadOnly, bit 2 Required, bit 3 NoExport.
    private static final int FF_NO_EXPORT = 1 << 2;
    // Text fields: bit 13 Multiline, bit 14 Password, bit 21 FileSelect,
    // bit 23 DoNotSpellCheck, bit 24 DoNotScroll, bit 25 Comb, bit 26 RichText.
    private static final int FF_MULTILINE = 1 << 12;
    private static final int FF_PASSWORD = 1 << 13;
    private static final int FF_FILE_SELECT = 1 << 20;
    private static final int FF_DO_NOT_SPELL_CHECK = 1 << 22;
    private static final int FF_DO_NOT_SCROLL = 1 << 23;
    private static final int FF_COMB = 1 << 24;
    private static final int FF_RICH_TEXT = 1 << 25;
    // Button fields: bit 15 NoToggleToOff, bit 16 Radio, bit 17 PushButton,
    // bit 26 RadiosInUnison (same mask as Tx RichText, bits are per-type).
    private static final int FF_NO_TOGGLE_TO_OFF = 1 << 14;
    private static final int FF_RADIO = 1 << 15;
    private static final int FF_PUSH_BUTTON = 1 << 16;
    private static final int FF_RADIOS_IN_UNISON = 1 << 25;
    // Choice fields: bit 18 Combo, bit 19 Edit, bit 20 Sort, bit 22 MultiSelect,
    // bit 23 DoNotSpellCheck, bit 27 CommitOnSelChange.
    private static final int FF_COMBO = 1 << 17;
    private static final int FF_EDIT = 1 << 18;
    private static final int FF_SORT = 1 << 19;
    private static final int FF_MULTI_SELECT = 1 << 21;
    private static final int FF_COMMIT_ON_SEL_CHANGE = 1 << 26;

    public FormField {
        // readOnly/required are bits 1-2 of fieldFlags; normalise so the
        // components can never disagree with the raw value.
        readOnly = (fieldFlags & 1) != 0;
        required = (fieldFlags & 2) != 0;
    }

    /**
     * Legacy constructor without the raw {@code /Ff} value; recomposes it from
     * {@code readOnly}/{@code required} (every other bit reads as clear).
     * Prefer the canonical constructor when the raw flags are known.
     */
    public FormField(
            int pageIndex,
            String name,
            FormFieldType type,
            String value,
            String exportValue,
            boolean checked,
            boolean readOnly,
            boolean required,
            String tooltip,
            List<String> options,
            List<Integer> selectedOptionIndices,
            Rect rect
    ) {
        this(pageIndex, name, type, value, exportValue, checked, readOnly, required,
                tooltip, options, selectedOptionIndices, rect,
                (readOnly ? 1 : 0) | (required ? 2 : 0));
    }

    /** Whether any of the given raw {@code /Ff} mask bits is set. */
    public boolean hasFieldFlag(int mask) {
        return (fieldFlags & mask) != 0;
    }

    /** Common bit 3: the field must not be exported by a submit action. */
    public boolean noExport() {
        return hasFieldFlag(FF_NO_EXPORT);
    }

    /** Text fields, bit 13: multiline editing allowed. */
    public boolean multiline() {
        return hasFieldFlag(FF_MULTILINE);
    }

    /** Text fields, bit 14: the value is a password (echo masked). */
    public boolean password() {
        return hasFieldFlag(FF_PASSWORD);
    }

    /** Text fields, bit 21: combo/text field also accepts a file path. */
    public boolean fileSelect() {
        return hasFieldFlag(FF_FILE_SELECT);
    }

    /** Text and choice fields, bit 23: spell checking is not required. */
    public boolean doNotSpellCheck() {
        return hasFieldFlag(FF_DO_NOT_SPELL_CHECK);
    }

    /** Text fields, bit 24: the field does not scroll to show long text. */
    public boolean doNotScroll() {
        return hasFieldFlag(FF_DO_NOT_SCROLL);
    }

    /** Text fields, bit 25: max-length text is split into equal-width comb cells. */
    public boolean comb() {
        return hasFieldFlag(FF_COMB);
    }

    /** Text fields, bit 26: rich-text (mixed styling) editing. */
    public boolean richText() {
        return hasFieldFlag(FF_RICH_TEXT);
    }

    /** Button fields, bit 15: a radio/checkbox selection cannot be toggled off by clicking. */
    public boolean noToggleToOff() {
        return hasFieldFlag(FF_NO_TOGGLE_TO_OFF);
    }

    /** Button fields, bit 16: the field is one of a radio group. */
    public boolean radio() {
        return hasFieldFlag(FF_RADIO);
    }

    /** Button fields, bit 17: the field is a pushbutton (no stored value semantics). */
    public boolean pushButton() {
        return hasFieldFlag(FF_PUSH_BUTTON);
    }

    /** Button fields, bit 26: all selected radio widgets in the group show selected. */
    public boolean radiosInUnison() {
        return hasFieldFlag(FF_RADIOS_IN_UNISON);
    }

    /** Choice fields, bit 18: combo box (editable text + list) rather than list box. */
    public boolean combo() {
        return hasFieldFlag(FF_COMBO);
    }

    /** Choice fields, bit 19: combo allows free-text editing (see PdfFormFiller). */
    public boolean edit() {
        return hasFieldFlag(FF_EDIT);
    }

    /** Choice fields, bit 20: options are sorted alphabetically. */
    public boolean sort() {
        return hasFieldFlag(FF_SORT);
    }

    /** Choice fields, bit 22: more than one option may be selected. */
    public boolean multiSelect() {
        return hasFieldFlag(FF_MULTI_SELECT);
    }

    /** Choice fields, bit 27: commit the value as soon as the selection changes. */
    public boolean commitOnSelChange() {
        return hasFieldFlag(FF_COMMIT_ON_SEL_CHANGE);
    }
}
