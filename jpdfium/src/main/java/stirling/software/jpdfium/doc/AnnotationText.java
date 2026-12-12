package stirling.software.jpdfium.doc;

import stirling.software.jpdfium.model.Rect;

/* Text carried by an annotation that has no appearance stream: the {@code /Contents} of a FreeText annotation, or the {@code /V} value of a text-field widget. Viewers synthesise such annotations' visible text from these entries, so text extraction that only reads page content (and appearance streams) drops them. @param type the annotation subtype the text came from @param rect the annotation bounding rectangle in PDF page coordinates @param text the annotation text */
public record AnnotationText(
        AnnotationType type,
        Rect rect,
        String text
) {}
