Form field additional-action JavaScript fixture pair.

input.pdf has one text widget field "price" whose /AA dictionary carries two
JavaScript actions: /K with script "keystrokeMarker" and /C with script
"calculateMarker". expected.txt lists the two annotation scripts
PdfJavaScriptInspector should report (trigger, then script text). Before the
event-code fix the inspector passed native events 0..3 and reported none.

Open input.pdf in a viewer to see the filled field "999", then compare the
inspector output with expected.txt. The automated check is
PdfJavaScriptInspectorAaTest under jpdfium/src/test/java.
