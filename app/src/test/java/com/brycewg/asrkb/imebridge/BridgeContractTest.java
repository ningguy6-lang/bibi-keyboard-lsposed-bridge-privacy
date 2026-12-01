package com.brycewg.asrkb.imebridge;

import static org.junit.Assert.assertEquals;

import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import org.junit.Test;

public class BridgeContractTest {
    @Test
    public void exposesOnlyVoiceSessionAndWindowActions() throws IllegalAccessException {
        String prefix = "com.brycewg.asrkb.imebridge.action.";
        Set<String> actions = new HashSet<>();
        for (Field field : BridgeContract.class.getDeclaredFields()) {
            if (field.getType() == String.class) {
                String value = (String) field.get(null);
                if (value != null && value.startsWith(prefix)) {
                    actions.add(value.substring(prefix.length()));
                }
            }
        }
        assertEquals(new HashSet<>(Arrays.asList(
            "QUERY_STATUS", "INSERT_TEXT", "BEGIN_SESSION", "CANCEL_SESSION",
            "SET_COMPOSING_TEXT", "FINISH_COMPOSING_TEXT", "IME_WINDOW_VISIBILITY_CHANGED",
            "BIND_PCM_SESSION_SERVICE"
        )), actions);
    }
}
