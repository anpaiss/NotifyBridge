package com.anpaiss.notifybridge.phone

import org.junit.Assert.assertEquals
import org.junit.Test

class ChatNameTest {
    @Test fun dropsDirectionMarkAndCount() =
        assertEquals("Il gruppo famiglia", Listener.cleanName("‎Il gruppo famiglia (2 messaggi)"))

    @Test fun dropsCountInEnglish() = assertEquals("Team", Listener.cleanName("Team (12 messages)"))

    @Test fun keepsPlainName() = assertEquals("Vitor Iliad", Listener.cleanName("Vitor Iliad"))

    @Test fun keepsBracketsWithoutCount() = assertEquals("Bici (MTB)", Listener.cleanName("Bici (MTB)"))
}
