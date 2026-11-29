package com.dex.gentutorial;

/**
 * Code points of the tutorial pack (owner 29/11/2026, ItemsAdder): plane-15 private use U+F0000 + the old offset, so
 * they never meet the U+E000..U+F8FF characters ItemsAdder gives its font images in minecraft:default.
 * {@code of(0xE100)} = the glyph that was U+E100 (see tools/make_tutorial_pack.py).
 */
final class Glyphs {

    static final int BASE = 0xF0000;

    private Glyphs() {
    }

    /** The glyph of an old (U+E***) code point, as a string (a surrogate pair). */
    static String of(int old) {
        return new String(Character.toChars(BASE + (old - 0xE000)));
    }
}
