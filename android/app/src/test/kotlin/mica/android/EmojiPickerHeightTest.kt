package mica.android

import org.junit.Assert.*
import org.junit.Test

class EmojiPickerHeightTest {
    @Test fun portraitIsRoughlyOneThirdAndTallWindowsCapAt244() {
        assertEquals(217, emojiPickerHeightDp(640))
        assertEquals(244, emojiPickerHeightDp(800))
        assertEquals(244, emojiPickerHeightDp(1440))
    }

    @Test fun landscapeAndLimitedParentSpaceShrinkThePanel() {
        assertEquals(124, emojiPickerHeightDp(360))
        assertEquals(136, emojiPickerHeightDp(800, availableHeightDp = 400))
        assertEquals(217, emojiPickerHeightDp(640, availableHeightDp = 900))
    }

    @Test fun neverExceedsVeryShortPhysicalViewport() {
        assertEquals(76, emojiPickerHeightDp(800, availableHeightDp = 76))
        assertEquals(112, emojiPickerHeightDp(800, availableHeightDp = 180))
        assertEquals(120, emojiPickerHeightDp(800, availableHeightDp = 240))
        assertEquals(0, emojiPickerHeightDp(720, availableHeightDp = 0))
        assertEquals(0, emojiPickerHeightDp(-1))
    }
}
