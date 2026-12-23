package net.nex.discordlink.utils;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class GameTextTest {

    @Test
    void discordTextCannotColourOrBreakTheChat() {
        assertEquals("cselam millet", GameText.sanitize("§cselam\nmillet\u0007", 50));
        assertEquals("abc", GameText.sanitize("abcdef", 3));
    }

    @Test
    void aNameThatLooksLikeAPlaceholderStaysAsItIs() {
        assertEquals("[{message}] selam {user} {x}", GameText.fill("[{user}] {message} {x}", "user", "{message}", "message", "selam {user}"));
    }

    @Test
    void advancementKeysBecomeReadable() {
        assertEquals("Mine stone", GameText.advancementName("story/mine_stone"));
        assertEquals("Custom", GameText.advancementName("custom"));
    }
}
