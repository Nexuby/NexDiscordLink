package net.nex.discordlink.commands;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConnectAliasesTest {

    @Test
    void theBotConnectionHasTurkishNames() {
        for (String name : new String[]{"connect", "bağla", "BAĞLA", "bagla"}) assertTrue(CommandAliases.isConnect(name), name);
        for (String name : new String[]{"disconnect", "ayır", "ayir"}) assertTrue(CommandAliases.isDisconnect(name), name);
        assertFalse(CommandAliases.isConnect("disconnect"));
    }
}
