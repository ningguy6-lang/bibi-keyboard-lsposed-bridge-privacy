package com.brycewg.asrkb.imebridge;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.text.InputType;
import org.junit.Test;

public class BridgeEditorPolicyTest {
    @Test
    public void blocksTextWebAndNumericPasswords() {
        assertTrue(BridgeEditorPolicy.isSensitive(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD));
        assertTrue(BridgeEditorPolicy.isSensitive(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD));
        assertTrue(BridgeEditorPolicy.isSensitive(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD));
        assertTrue(BridgeEditorPolicy.isSensitive(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD));
        assertFalse(BridgeEditorPolicy.isSensitive(InputType.TYPE_CLASS_TEXT));
        assertFalse(BridgeEditorPolicy.isSensitive(InputType.TYPE_CLASS_NUMBER));
    }
}
