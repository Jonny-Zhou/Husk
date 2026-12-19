package android.icu.text;
/** Display context for locale-sensitive formatting (capitalization, dialect handling). */
public enum DisplayContext {
    CAPITALIZATION_NONE(0),
    CAPITALIZATION_FOR_MIDDLE_OF_SENTENCE(1),
    CAPITALIZATION_FOR_BEGINNING_OF_SENTENCE(2),
    CAPITALIZATION_FOR_UI_LIST_OR_MENU(3),
    CAPITALIZATION_FOR_STANDALONE(4),
    DIALECT_HANDLING_STANDARD_NAMES(5),
    DIALECT_HANDLING_DIALECT_NAMES(6),
    LENGTH_FULL(7),
    LENGTH_SHORT(8),
    LENGTH_NARROW(9);
    private final int value;
    DisplayContext(int value) { this.value = value; }
    public int getValue() { return value; }
}
